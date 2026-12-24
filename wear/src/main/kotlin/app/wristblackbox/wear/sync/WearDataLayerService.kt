package app.wristblackbox.wear.sync

import app.wristblackbox.core.model.ExportRequest
import app.wristblackbox.core.model.TransferAck
import app.wristblackbox.core.model.TransferManifest
import app.wristblackbox.core.protocol.DataLayerProtocol
import app.wristblackbox.core.slicing.TimeRangeSlicer
import app.wristblackbox.core.transfer.TransferStateMachine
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
 * Handles metadata-only sync and selective on-demand clip streaming to the phone app.
 * Original watch files remain locked and undeleted until a SHA-256 VERIFIED_OK ACK arrives.
 */
class WearDataLayerService : WearableListenerService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val slicer = TimeRangeSlicer()
    private val stateMachine = TransferStateMachine()

    override fun onMessageReceived(messageEvent: MessageEvent) {
        val app = application as WristBlackBoxWearApp
        val repo = app.segmentRepository
        val nodeId = messageEvent.sourceNodeId

        when (messageEvent.path) {
            DataLayerProtocol.PATH_REQUEST_INDEX -> {
                scope.launch {
                    val payload = DataLayerProtocol.json.encodeToString(repo.snapshot.value)
                    Wearable.getMessageClient(this@WearDataLayerService)
                        .sendMessage(nodeId, DataLayerProtocol.PATH_INDEX_SNAPSHOT, payload.toByteArray())
                        .await()
                }
            }

            DataLayerProtocol.PATH_REQUEST_EXPORT -> {
                scope.launch {
                    val request = DataLayerProtocol.json.decodeFromString<ExportRequest>(
                        messageEvent.data.decodeToString()
                    )
                    handleExportRequest(nodeId, request)
                }
            }

            DataLayerProtocol.PATH_EXPORT_ACK -> {
                val ack = DataLayerProtocol.json.decodeFromString<TransferAck>(
                    messageEvent.data.decodeToString()
                )
                val lockedIds = stateMachine.lockedSegmentIds()
                val verified = stateMachine.handleAck(ack, deleteSourceRequested = false)
                repo.unlockAfterTransfer(lockedIds, deleteAfterVerifiedAck = false)
                if (!verified) {
                    // Intentionally preserve source segments on failure
                    return
                }
            }

            DataLayerProtocol.PATH_TOGGLE_PIN -> {
                val parts = messageEvent.data.decodeToString().split("|")
                if (parts.size == 2) {
                    repo.setPinned(parts[0], parts[1].toBooleanStrictOrNull() ?: false)
                }
            }

            DataLayerProtocol.PATH_REMOTE_BOOKMARK -> {
                val label = messageEvent.data.decodeToString().ifBlank { "Bookmark" }
                repo.addBookmark(label = label)
            }
        }
    }

    private suspend fun handleExportRequest(nodeId: String, request: ExportRequest) {
        val repo = (application as WristBlackBoxWearApp).segmentRepository
        val plan = slicer.buildSlicePlan(
            segments = repo.snapshot.value.segments,
            requestedStartEpochMs = request.startEpochMs,
            requestedEndEpochMs = request.endEpochMs
        )
        if (plan.slices.isEmpty()) return

        val segmentIds = plan.slices.map { it.segment.id }.distinct()
        repo.lockForTransfer(segmentIds)
        stateMachine.startPreparing(request.requestId, segmentIds)

        val outFile = File(cacheDir, "export_${request.requestId}.m4a")
        val extracted = AudioClipExtractor(repo).extractClip(plan, outFile)
        if (!extracted) {
            stateMachine.fail(request.requestId, "EXTRACTION_FAILED")
            repo.unlockAfterTransfer(segmentIds, deleteAfterVerifiedAck = false)
            outFile.delete()
            return
        }

        val manifest = TransferManifest(
            requestId = request.requestId,
            startEpochMs = request.startEpochMs,
            endEpochMs = request.endEpochMs,
            actualStartEpochMs = plan.actualStartEpochMs ?: request.startEpochMs,
            actualEndEpochMs = plan.actualEndEpochMs ?: request.endEpochMs,
            sizeBytes = outFile.length(),
            sha256Hex = Sha256.hashFile(outFile),
            sourceSegmentIds = segmentIds
        )

        try {
            stateMachine.startStreaming(manifest)
            val msgClient = Wearable.getMessageClient(this)
            msgClient.sendMessage(
                nodeId,
                DataLayerProtocol.PATH_EXPORT_MANIFEST,
                DataLayerProtocol.json.encodeToString(manifest).toByteArray()
            ).await()

            val channelClient = Wearable.getChannelClient(this)
            val channel = channelClient.openChannel(nodeId, "${DataLayerProtocol.PATH_EXPORT_CHANNEL}/${request.requestId}").await()
            val outStream = channelClient.getOutputStream(channel).await()
            outFile.inputStream().buffered().use { input ->
                outStream.use { output -> input.copyTo(output) }
            }
            stateMachine.markSentAwaitingAck()
        } catch (e: Exception) {
            stateMachine.fail(request.requestId, e.message ?: "CHANNEL_ERROR")
            repo.unlockAfterTransfer(segmentIds, deleteAfterVerifiedAck = false)
        } finally {
            outFile.delete()
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
