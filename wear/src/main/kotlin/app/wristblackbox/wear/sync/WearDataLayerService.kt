package app.wristblackbox.wear.sync

import app.wristblackbox.core.model.ExportRequest
import app.wristblackbox.core.model.SettingsUpdatePayload
import app.wristblackbox.core.model.TransferAck
import app.wristblackbox.core.model.TransferManifest
import app.wristblackbox.core.protocol.DataLayerProtocol
import app.wristblackbox.core.slicing.TimeRangeSlicer
import app.wristblackbox.core.util.Sha256
import app.wristblackbox.wear.WristBlackBoxWearApp
import app.wristblackbox.wear.recording.AudioClipExtractor
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.serialization.encodeToString
import java.io.File

/**
 * Handles metadata-only sync, remote settings updates, and selective on-demand clip streaming.
 * Uses persistent transfer locks inside SegmentRepository so original watch files remain locked
 * across service recreation until a SHA-256 VERIFIED_OK ACK arrives.
 */
class WearDataLayerService : WearableListenerService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val slicer = TimeRangeSlicer()

    override fun onMessageReceived(messageEvent: MessageEvent) {
        val app = application as WristBlackBoxWearApp
        val repo = app.segmentRepository
        val nodeId = messageEvent.sourceNodeId

        when (messageEvent.path) {
            DataLayerProtocol.PATH_REQUEST_INDEX -> {
                scope.launch {
                    sendIndexSnapshot(nodeId)
                }
            }

            DataLayerProtocol.PATH_REQUEST_EXPORT -> {
                scope.launch {
                    val request = runCatching {
                        DataLayerProtocol.json.decodeFromString<ExportRequest>(
                            messageEvent.data.decodeToString()
                        )
                    }.getOrNull() ?: return@launch
                    handleExportRequest(nodeId, request)
                }
            }

            DataLayerProtocol.PATH_EXPORT_ACK -> {
                val ack = runCatching {
                    DataLayerProtocol.json.decodeFromString<TransferAck>(
                        messageEvent.data.decodeToString()
                    )
                }.getOrNull() ?: return
                repo.completeTransferWithAck(ack)
            }

            DataLayerProtocol.PATH_TOGGLE_PIN -> {
                val parts = messageEvent.data.decodeToString().split("|")
                if (parts.size == 2) {
                    val pinned = parts[1].toBooleanStrictOrNull() ?: return
                    repo.setPinned(parts[0], pinned)
                    scope.launch { sendIndexSnapshot(nodeId) }
                }
            }

            DataLayerProtocol.PATH_REMOTE_BOOKMARK -> {
                val label = messageEvent.data.decodeToString().ifBlank { "Bookmark" }
                repo.addBookmark(label = label)
                scope.launch { sendIndexSnapshot(nodeId) }
            }

            DataLayerProtocol.PATH_UPDATE_SETTINGS -> {
                val payload = runCatching {
                    DataLayerProtocol.json.decodeFromString<SettingsUpdatePayload>(
                        messageEvent.data.decodeToString()
                    )
                }.getOrNull() ?: return
                repo.applySettingsUpdate(payload)
                scope.launch { sendIndexSnapshot(nodeId) }
            }
        }
    }

    private suspend fun sendIndexSnapshot(nodeId: String) {
        val repo = (application as WristBlackBoxWearApp).segmentRepository
        runCatching {
            val payload = DataLayerProtocol.json.encodeToString(repo.snapshot.value)
            Wearable.getMessageClient(this@WearDataLayerService)
                .sendMessage(nodeId, DataLayerProtocol.PATH_INDEX_SNAPSHOT, payload.toByteArray())
                .await()
        }
    }

    private suspend fun handleExportRequest(nodeId: String, request: ExportRequest) {
        val repo = (application as WristBlackBoxWearApp).segmentRepository
        val plan = runCatching {
            slicer.buildSlicePlan(
                segments = repo.snapshot.value.segments,
                requestedStartEpochMs = request.startEpochMs,
                requestedEndEpochMs = request.endEpochMs
            )
        }.getOrNull() ?: return
        if (plan.slices.isEmpty()) return

        val segmentIds = plan.slices.map { it.segment.id }.distinct()
        repo.beginTransfer(
            requestId = request.requestId,
            segmentIds = segmentIds,
            deleteSourceRequested = request.deleteSourceAfterVerifiedAck
        )

        val outFile = File(cacheDir, "export_${request.requestId}.m4a")
        val extracted = AudioClipExtractor(repo).extractClip(plan, outFile)
        if (!extracted) {
            repo.failTransfer(request.requestId)
            runCatching { outFile.delete() }
            return
        }

        val sha256 = runCatching { Sha256.hashFile(outFile) }.getOrNull()
        if (sha256 == null) {
            repo.failTransfer(request.requestId)
            runCatching { outFile.delete() }
            return
        }

        val manifest = TransferManifest(
            requestId = request.requestId,
            startEpochMs = request.startEpochMs,
            endEpochMs = request.endEpochMs,
            actualStartEpochMs = plan.actualStartEpochMs ?: request.startEpochMs,
            actualEndEpochMs = plan.actualEndEpochMs ?: request.endEpochMs,
            sizeBytes = outFile.length(),
            sha256Hex = sha256,
            sourceSegmentIds = segmentIds
        )

        try {
            repo.attachTransferManifest(manifest)
            val msgClient = Wearable.getMessageClient(this)
            msgClient.sendMessage(
                nodeId,
                DataLayerProtocol.PATH_EXPORT_MANIFEST,
                DataLayerProtocol.json.encodeToString(manifest).toByteArray()
            ).await()

            val channelClient = Wearable.getChannelClient(this)
            val channel = channelClient
                .openChannel(nodeId, "${DataLayerProtocol.PATH_EXPORT_CHANNEL}/${request.requestId}")
                .await()
            val outStream = channelClient.getOutputStream(channel).await()
            outFile.inputStream().buffered().use { input ->
                outStream.use { output -> input.copyTo(output) }
            }
        } catch (_: Exception) {
            repo.failTransfer(request.requestId)
        } finally {
            runCatching { outFile.delete() }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
