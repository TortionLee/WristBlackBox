package app.wristblackbox.wear.sync

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import app.wristblackbox.core.model.ExportErrorPayload
import app.wristblackbox.core.model.ExportRequest
import app.wristblackbox.core.model.SettingsUpdatePayload
import app.wristblackbox.core.model.TransferAck
import app.wristblackbox.core.model.TransferManifest
import app.wristblackbox.core.protocol.DataLayerProtocol
import app.wristblackbox.core.slicing.TimeRangeSlicer
import app.wristblackbox.core.util.Sha256
import app.wristblackbox.wear.WristBlackBoxWearApp
import app.wristblackbox.wear.recording.AudioClipExtractor
import app.wristblackbox.wear.R
import app.wristblackbox.wear.recording.RecordingService
import app.wristblackbox.wear.recording.WristWearMonitor
import app.wristblackbox.wear.ui.WearMainActivity
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.serialization.encodeToString
import java.io.File

/**
 * Handles metadata-only sync, remote settings updates, and selective on-demand clip streaming.
 * - Always logs step-by-step sync events under tag "WBB_SYNC".
 * - Always replies to PATH_REQUEST_INDEX even when 0 segments exist.
 * - Immediately reports export errors via PATH_EXPORT_ERROR so the phone never hangs.
 */
class WearDataLayerService : WearableListenerService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val slicer = TimeRangeSlicer()
    private val exportMutex = Mutex()

    override fun onMessageReceived(messageEvent: MessageEvent) {
        val app = application as WristBlackBoxWearApp
        val repo = app.segmentRepository
        val nodeId = messageEvent.sourceNodeId
        Log.d(TAG, "onMessageReceived path=${messageEvent.path} from=$nodeId bytes=${messageEvent.data.size}")

        when (messageEvent.path) {
            DataLayerProtocol.PATH_REQUEST_INDEX -> {
                scope.launch { sendIndexSnapshot(nodeId) }
            }

            DataLayerProtocol.PATH_REQUEST_EXPORT -> {
                scope.launch {
                    val request = runCatching {
                        DataLayerProtocol.json.decodeFromString<ExportRequest>(
                            messageEvent.data.decodeToString()
                        )
                    }.onFailure {
                        Log.e(TAG, "Failed to decode ExportRequest", it)
                    }.getOrNull() ?: run {
                        sendExportError(nodeId, "", "요청 형식을 읽지 못했습니다.")
                        return@launch
                    }
                    handleExportRequest(nodeId, request)
                }
            }

            DataLayerProtocol.PATH_EXPORT_ACK -> {
                val ack = runCatching {
                    DataLayerProtocol.json.decodeFromString<TransferAck>(
                        messageEvent.data.decodeToString()
                    )
                }.onFailure {
                    Log.e(TAG, "Failed to decode TransferAck", it)
                }.getOrNull() ?: return
                Log.d(TAG, "Received ACK requestId=${ack.requestId} status=${ack.status}")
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
                val label = messageEvent.data.decodeToString().ifBlank { "북마크" }
                repo.addBookmark(label = label)
                scope.launch { sendIndexSnapshot(nodeId) }
            }

            DataLayerProtocol.PATH_UPDATE_SETTINGS -> {
                scope.launch {
                    val payload = runCatching {
                        DataLayerProtocol.json.decodeFromString<SettingsUpdatePayload>(
                            messageEvent.data.decodeToString()
                        )
                    }.onFailure {
                        Log.e(TAG, "Failed to decode SettingsUpdatePayload", it)
                    }.getOrNull() ?: return@launch
                    repo.applySettingsUpdate(payload)
                    if (payload.wristDetectEnabled == true &&
                        WristWearMonitor.isSensorAvailable(this@WearDataLayerService) &&
                        ContextCompat.checkSelfPermission(
                            this@WearDataLayerService,
                            Manifest.permission.BODY_SENSORS
                        ) != PackageManager.PERMISSION_GRANTED
                    ) {
                        postBodySensorPermissionNotification(this@WearDataLayerService)
                    } else if (payload.wristDetectEnabled == false) {
                        cancelBodySensorNotification(this@WearDataLayerService)
                    }
                    if (repo.snapshot.value.isRecording) {
                        runCatching {
                            startService(
                                Intent(this@WearDataLayerService, RecordingService::class.java).apply {
                                    action = RecordingService.ACTION_RELOAD_SETTINGS
                                }
                            )
                        }.onFailure {
                            Log.w(TAG, "Failed to notify RecordingService of settings update", it)
                        }
                    }
                    sendIndexSnapshot(nodeId)
                }
            }
        }
    }

    private suspend fun sendIndexSnapshot(nodeId: String) {
        val repo = (application as WristBlackBoxWearApp).segmentRepository
        runCatching {
            val snap = repo.snapshot.value
            val bytes = DataLayerProtocol.json.encodeToString(snap).toByteArray()
            Log.d(TAG, "Sending index snapshot to=$nodeId segments=${snap.segments.size} bytes=${bytes.size}")
            if (bytes.size > 90_000) {
                Log.w(TAG, "Snapshot payload large (${bytes.size} bytes); approaching MessageClient limit")
            }
            Wearable.getMessageClient(this@WearDataLayerService)
                .sendMessage(nodeId, DataLayerProtocol.PATH_INDEX_SNAPSHOT, bytes)
                .await()
            Log.d(TAG, "Index snapshot sent OK")
        }.onFailure {
            Log.e(TAG, "Failed to send index snapshot to=$nodeId", it)
        }
    }

    private suspend fun sendExportError(nodeId: String, requestId: String, messageKo: String) {
        Log.w(TAG, "Sending export error to=$nodeId requestId=$requestId: $messageKo")
        val payload = DataLayerProtocol.json.encodeToString(
            ExportErrorPayload(requestId = requestId, message = messageKo)
        )
        runCatching {
            Wearable.getMessageClient(this@WearDataLayerService)
                .sendMessage(nodeId, DataLayerProtocol.PATH_EXPORT_ERROR, payload.toByteArray())
                .await()
        }.onFailure {
            Log.e(TAG, "Failed to send export error message", it)
        }
    }

    private suspend fun handleExportRequest(nodeId: String, request: ExportRequest): Unit = exportMutex.withLock {
        val repo = (application as WristBlackBoxWearApp).segmentRepository
        val plan = runCatching {
            slicer.buildSlicePlan(
                segments = repo.snapshot.value.segments,
                requestedStartEpochMs = request.startEpochMs,
                requestedEndEpochMs = request.endEpochMs
            )
        }.onFailure {
            Log.e(TAG, "buildSlicePlan failed", it)
        }.getOrNull()

        if (plan == null || plan.slices.isEmpty()) {
            sendExportError(nodeId, request.requestId, "선택한 구간에 저장된 녹음 파일이 없습니다.")
            return
        }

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
            sendExportError(nodeId, request.requestId, "오디오 구간을 추출하지 못했습니다. (파일 손상 또는 녹음 중)")
            return
        }

        val sha256 = runCatching { Sha256.hashFile(outFile) }.getOrNull()
        if (sha256 == null) {
            repo.failTransfer(request.requestId)
            runCatching { outFile.delete() }
            sendExportError(nodeId, request.requestId, "오디오 파일 무결성 값을 계산하지 못했습니다.")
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
            sourceSegmentIds = segmentIds,
            eventId = request.eventId,
            eventLabel = request.eventLabel
        )

        val channelClient = Wearable.getChannelClient(this)
        var openedChannel: com.google.android.gms.wearable.ChannelClient.Channel? = null
        val powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager
        val wakeLock = powerManager?.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "WristBlackBox:ExportWakeLock"
        )
        runCatching { wakeLock?.acquire(5 * 60_000L) }
        try {
            repo.attachTransferManifest(manifest)
            val msgClient = Wearable.getMessageClient(this)
            Log.d(TAG, "Sending manifest requestId=${request.requestId} bytes=${manifest.sizeBytes}")
            msgClient.sendMessage(
                nodeId,
                DataLayerProtocol.PATH_EXPORT_MANIFEST,
                DataLayerProtocol.json.encodeToString(manifest).toByteArray()
            ).await()

            val channel = channelClient
                .openChannel(nodeId, "${DataLayerProtocol.PATH_EXPORT_CHANNEL}/${request.requestId}")
                .await()
            openedChannel = channel
            val outStream = channelClient.getOutputStream(channel).await()
            outFile.inputStream().buffered(64 * 1024).use { input ->
                outStream.use { output ->
                    input.copyTo(output, bufferSize = 64 * 1024)
                    output.flush()
                }
            }
            Log.d(TAG, "Channel stream finished requestId=${request.requestId}")
        } catch (e: Exception) {
            Log.e(TAG, "Export channel failed requestId=${request.requestId}", e)
            repo.failTransfer(request.requestId)
            sendExportError(nodeId, request.requestId, "오디오 전송 중 연결이 끊어졌습니다. (워치 원본 보존됨)")
        } finally {
            openedChannel?.let { ch -> runCatching { channelClient.close(ch) } }
            runCatching { outFile.delete() }
            runCatching {
                if (wakeLock?.isHeld == true) wakeLock.release()
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "WBB_SYNC"
        const val CHANNEL_PERMISSION_ALERT = "wbb_permission_alert"
        const val NOTIF_ID_BODY_SENSOR_PERMISSION = 4102

        fun postBodySensorPermissionNotification(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                Log.w(TAG, "Skipping permission notification: POST_NOTIFICATIONS not granted")
                return
            }
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    CHANNEL_PERMISSION_ALERT,
                    "권한 안내",
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = "착용 감지 등 기능 사용에 필요한 권한 안내"
                }
                nm.createNotificationChannel(channel)
            }
            val launchIntent = Intent(context, WearMainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(WearMainActivity.EXTRA_REQUEST_BODY_SENSORS, true)
            }
            val pendingIntent = PendingIntent.getActivity(
                context,
                NOTIF_ID_BODY_SENSOR_PERMISSION,
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification = NotificationCompat.Builder(context, CHANNEL_PERMISSION_ALERT)
                .setSmallIcon(R.drawable.ic_stat_recording_dot)
                .setContentTitle("착용 감지 권한 필요")
                .setContentText("눌러서 신체 센서 권한을 허용해 주세요")
                .setContentIntent(pendingIntent)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .build()
            runCatching {
                nm.notify(NOTIF_ID_BODY_SENSOR_PERMISSION, notification)
            }.onFailure {
                Log.w(TAG, "Failed to post body sensor permission notification", it)
            }
        }

        fun cancelBodySensorNotification(context: Context) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            runCatching {
                nm.cancel(NOTIF_ID_BODY_SENSOR_PERMISSION)
            }
        }

        suspend fun pushSnapshotToConnectedPhones(context: Context) {
            runCatching {
                val repo = (context.applicationContext as WristBlackBoxWearApp).segmentRepository
                val bytes = DataLayerProtocol.json.encodeToString(repo.snapshot.value).toByteArray()
                val nodes = Wearable.getNodeClient(context).connectedNodes.await()
                val msgClient = Wearable.getMessageClient(context)
                nodes.forEach { node ->
                    runCatching {
                        msgClient.sendMessage(node.id, DataLayerProtocol.PATH_INDEX_SNAPSHOT, bytes).await()
                    }
                }
            }.onFailure {
                Log.w(TAG, "pushSnapshotToConnectedPhones failed", it)
            }
        }

        suspend fun sendBatteryHandoffToConnectedPhones(context: Context, batteryPercent: Int): Boolean {
            return runCatching {
                val nodes = Wearable.getNodeClient(context).connectedNodes.await()
                if (nodes.isEmpty()) return@runCatching false
                val msgClient = Wearable.getMessageClient(context)
                val payload = batteryPercent.toString().toByteArray()
                var sentAny = false
                nodes.forEach { node ->
                    runCatching {
                        msgClient.sendMessage(node.id, DataLayerProtocol.PATH_BATTERY_HANDOFF, payload).await()
                        sentAny = true
                    }
                }
                sentAny
            }.getOrDefault(false)
        }
    }
}
