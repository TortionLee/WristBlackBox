package app.wristblackbox.mobile.data

import android.content.Context
import app.wristblackbox.core.model.ExportRequest
import app.wristblackbox.core.model.TransferAck
import app.wristblackbox.core.model.TransferAckStatus
import app.wristblackbox.core.model.TransferManifest
import app.wristblackbox.core.model.WatchIndexSnapshot
import app.wristblackbox.core.protocol.DataLayerProtocol
import app.wristblackbox.core.util.Sha256
import com.google.android.gms.wearable.ChannelClient
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.serialization.encodeToString
import java.util.UUID

/**
 * Companion-side Wear OS Data Layer client.
 * Requests metadata-only timeline snapshots, triggers selective range exports,
 * verifies SHA-256 + byte length before saving, and sends back VERIFIED_OK ACK.
 */
class PhoneSyncClient(
    private val context: Context,
    private val clipStore: LocalClipStore
) : MessageClient.OnMessageReceivedListener {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val messageClient = Wearable.getMessageClient(context)
    private val nodeClient = Wearable.getNodeClient(context)
    private val channelClient = Wearable.getChannelClient(context)

    private val _snapshot = MutableStateFlow<WatchIndexSnapshot?>(null)
    val snapshot: StateFlow<WatchIndexSnapshot?> = _snapshot.asStateFlow()

    private val _syncStatus = MutableStateFlow("워치 연결 대기 중")
    val syncStatus: StateFlow<String> = _syncStatus.asStateFlow()

    private var pendingManifest: TransferManifest? = null

    private val channelCallback = object : ChannelClient.ChannelCallback() {
        override fun onChannelOpened(channel: ChannelClient.Channel) {
            if (!channel.path.startsWith(DataLayerProtocol.PATH_EXPORT_CHANNEL)) return
            val requestId = channel.path.substringAfterLast("/")
            val manifest = pendingManifest?.takeIf { it.requestId == requestId } ?: return
            val nodeId = channel.nodeId
            scope.launch { receiveAndVerifyStream(channel, nodeId, manifest) }
        }
    }

    fun startListening() {
        messageClient.addListener(this)
        channelClient.registerChannelCallback(channelCallback)
        requestIndexRefresh()
    }

    fun stopListening() {
        messageClient.removeListener(this)
        channelClient.unregisterChannelCallback(channelCallback)
    }

    fun requestIndexRefresh() {
        scope.launch {
            runCatching {
                val node = nodeClient.connectedNodes.await().firstOrNull()
                if (node == null) {
                    _syncStatus.value = "연결된 워치 없음"
                    return@launch
                }
                messageClient.sendMessage(
                    node.id,
                    DataLayerProtocol.PATH_REQUEST_INDEX,
                    ByteArray(0)
                ).await()
                _syncStatus.value = "타임라인 동기화 요청됨 (${node.displayName})"
            }.onFailure {
                _syncStatus.value = "동기화 오류: ${it.message}"
            }
        }
    }

    fun requestSelectiveExport(startEpochMs: Long, endEpochMs: Long) {
        scope.launch {
            val node = nodeClient.connectedNodes.await().firstOrNull() ?: run {
                _syncStatus.value = "워치 연결을 확인해 주세요"
                return@launch
            }
            val request = ExportRequest(
                requestId = UUID.randomUUID().toString(),
                startEpochMs = startEpochMs,
                endEpochMs = endEpochMs
            )
            messageClient.sendMessage(
                node.id,
                DataLayerProtocol.PATH_REQUEST_EXPORT,
                DataLayerProtocol.json.encodeToString(request).toByteArray()
            ).await()
            _syncStatus.value = "선택 구간 추출 요청 중..."
        }
    }

    fun togglePin(segmentId: String, pinned: Boolean) {
        scope.launch {
            val node = nodeClient.connectedNodes.await().firstOrNull() ?: return@launch
            messageClient.sendMessage(
                node.id,
                DataLayerProtocol.PATH_TOGGLE_PIN,
                "$segmentId|$pinned".toByteArray()
            ).await()
            requestIndexRefresh()
        }
    }

    override fun onMessageReceived(event: MessageEvent) {
        when (event.path) {
            DataLayerProtocol.PATH_INDEX_SNAPSHOT -> {
                runCatching {
                    val decoded = DataLayerProtocol.json.decodeFromString<WatchIndexSnapshot>(
                        event.data.decodeToString()
                    )
                    _snapshot.value = decoded
                    _syncStatus.value = "동기화 완료 · 세그먼트 ${decoded.segments.size}개"
                }
            }
            DataLayerProtocol.PATH_EXPORT_MANIFEST -> {
                runCatching {
                    pendingManifest = DataLayerProtocol.json.decodeFromString<TransferManifest>(
                        event.data.decodeToString()
                    )
                    _syncStatus.value = "오디오 수신 준비 중..."
                }
            }
        }
    }

    private suspend fun receiveAndVerifyStream(
        channel: ChannelClient.Channel,
        nodeId: String,
        manifest: TransferManifest
    ) {
        val targetFile = clipStore.targetFileFor(manifest.requestId)
        try {
            val input = channelClient.getInputStream(channel).await()
            targetFile.outputStream().buffered().use { out ->
                input.use { src -> src.copyTo(out) }
            }
            val receivedBytes = targetFile.length()
            val receivedHash = Sha256.hashFile(targetFile)

            val ackStatus = when {
                receivedBytes != manifest.sizeBytes -> TransferAckStatus.SIZE_MISMATCH
                !receivedHash.equals(manifest.sha256Hex, ignoreCase = true) -> TransferAckStatus.CHECKSUM_MISMATCH
                else -> TransferAckStatus.VERIFIED_OK
            }

            if (ackStatus == TransferAckStatus.VERIFIED_OK) {
                clipStore.saveImportedClip(
                    ImportedClip(
                        requestId = manifest.requestId,
                        fileName = targetFile.name,
                        startEpochMs = manifest.actualStartEpochMs,
                        endEpochMs = manifest.actualEndEpochMs,
                        sizeBytes = receivedBytes,
                        sha256Hex = receivedHash,
                        importedAtEpochMs = System.currentTimeMillis()
                    )
                )
                _syncStatus.value = "가져오기 완료 (SHA-256 검증 통과)"
            } else {
                targetFile.delete()
                _syncStatus.value = "검증 실패 ($ackStatus) — 워치 원본 보존됨"
            }

            val ack = TransferAck(
                requestId = manifest.requestId,
                status = ackStatus,
                receivedSha256Hex = receivedHash,
                receivedBytes = receivedBytes
            )
            messageClient.sendMessage(
                nodeId,
                DataLayerProtocol.PATH_EXPORT_ACK,
                DataLayerProtocol.json.encodeToString(ack).toByteArray()
            ).await()
        } catch (e: Exception) {
            targetFile.delete()
            _syncStatus.value = "전송 중단 — 워치 원본 보존됨"
            val ack = TransferAck(
                requestId = manifest.requestId,
                status = TransferAckStatus.IO_ERROR,
                receivedSha256Hex = "",
                receivedBytes = 0L,
                errorMessage = e.message
            )
            runCatching {
                messageClient.sendMessage(
                    nodeId,
                    DataLayerProtocol.PATH_EXPORT_ACK,
                    DataLayerProtocol.json.encodeToString(ack).toByteArray()
                ).await()
            }
        }
    }
}
