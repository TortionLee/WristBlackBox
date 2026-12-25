package app.wristblackbox.mobile.data

import android.content.Context
import app.wristblackbox.core.model.ExportRequest
import app.wristblackbox.core.model.SettingsUpdatePayload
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
 * - Requests metadata-only timeline snapshots and selective range exports.
 * - Writes incoming audio to a .tmp file and verifies BOTH byte count and SHA-256
 *   before atomically renaming into LocalClipStore.
 * - Supports 1-tap retry on interrupted transfer, remote bookmarks, and remote settings sync.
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

    private val _isTransferring = MutableStateFlow(false)
    val isTransferring: StateFlow<Boolean> = _isTransferring.asStateFlow()

    private val _lastFailedRequest = MutableStateFlow<ExportRequest?>(null)
    val lastFailedRequest: StateFlow<ExportRequest?> = _lastFailedRequest.asStateFlow()

    private val pendingManifests = mutableMapOf<String, TransferManifest>()
    private val inFlightRequests = mutableMapOf<String, ExportRequest>()

    private val channelCallback = object : ChannelClient.ChannelCallback() {
        override fun onChannelOpened(channel: ChannelClient.Channel) {
            if (!channel.path.startsWith(DataLayerProtocol.PATH_EXPORT_CHANNEL)) return
            val requestId = channel.path.substringAfterLast("/")
            val manifest = synchronized(pendingManifests) { pendingManifests.remove(requestId) } ?: return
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
        val request = ExportRequest(
            requestId = UUID.randomUUID().toString(),
            startEpochMs = startEpochMs,
            endEpochMs = endEpochMs
        )
        sendExportRequest(request)
    }

    fun retryLastExport() {
        val failed = _lastFailedRequest.value ?: return
        val retryRequest = failed.copy(requestId = UUID.randomUUID().toString())
        _lastFailedRequest.value = null
        sendExportRequest(retryRequest)
    }

    private fun sendExportRequest(request: ExportRequest) {
        scope.launch {
            runCatching {
                val node = nodeClient.connectedNodes.await().firstOrNull() ?: run {
                    _lastFailedRequest.value = request
                    _syncStatus.value = "워치 연결을 확인해 주세요"
                    return@launch
                }
                synchronized(inFlightRequests) { inFlightRequests[request.requestId] = request }
                _isTransferring.value = true
                _lastFailedRequest.value = null
                messageClient.sendMessage(
                    node.id,
                    DataLayerProtocol.PATH_REQUEST_EXPORT,
                    DataLayerProtocol.json.encodeToString(request).toByteArray()
                ).await()
                _syncStatus.value = "선택 구간 추출 요청 중..."
            }.onFailure {
                _isTransferring.value = false
                _lastFailedRequest.value = request
                _syncStatus.value = "추출 요청 실패: ${it.message}"
            }
        }
    }

    fun togglePin(segmentId: String, pinned: Boolean) {
        scope.launch {
            runCatching {
                val node = nodeClient.connectedNodes.await().firstOrNull() ?: return@launch
                messageClient.sendMessage(
                    node.id,
                    DataLayerProtocol.PATH_TOGGLE_PIN,
                    "$segmentId|$pinned".toByteArray()
                ).await()
            }
        }
    }

    fun addRemoteBookmark(label: String = "Bookmark") {
        scope.launch {
            runCatching {
                val node = nodeClient.connectedNodes.await().firstOrNull() ?: run {
                    _syncStatus.value = "연결된 워치 없음"
                    return@launch
                }
                messageClient.sendMessage(
                    node.id,
                    DataLayerProtocol.PATH_REMOTE_BOOKMARK,
                    label.take(60).toByteArray()
                ).await()
                _syncStatus.value = "워치에 북마크 추가됨"
            }.onFailure {
                _syncStatus.value = "북마크 전송 실패: ${it.message}"
            }
        }
    }

    fun updateWatchSettings(payload: SettingsUpdatePayload) {
        scope.launch {
            runCatching {
                val node = nodeClient.connectedNodes.await().firstOrNull() ?: run {
                    _syncStatus.value = "워치 연결 시 설정이 반영됩니다"
                    return@launch
                }
                messageClient.sendMessage(
                    node.id,
                    DataLayerProtocol.PATH_UPDATE_SETTINGS,
                    DataLayerProtocol.json.encodeToString(payload).toByteArray()
                ).await()
                _syncStatus.value = "워치 설정 동기화 요청됨"
            }.onFailure {
                _syncStatus.value = "설정 동기화 실패: ${it.message}"
            }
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
                    val manifest = DataLayerProtocol.json.decodeFromString<TransferManifest>(
                        event.data.decodeToString()
                    )
                    synchronized(pendingManifests) { pendingManifests[manifest.requestId] = manifest }
                    _syncStatus.value = "오디오 수신 준비 중 (${formatBytes(manifest.sizeBytes)})..."
                }
            }
        }
    }

    private suspend fun receiveAndVerifyStream(
        channel: ChannelClient.Channel,
        nodeId: String,
        manifest: TransferManifest
    ) {
        val tempFile = clipStore.tempFileFor(manifest.requestId)
        val targetFile = clipStore.targetFileFor(manifest.requestId)
        val originalRequest = synchronized(inFlightRequests) { inFlightRequests.remove(manifest.requestId) }
            ?: ExportRequest(manifest.requestId, manifest.startEpochMs, manifest.endEpochMs)

        try {
            val input = channelClient.getInputStream(channel).await()
            tempFile.outputStream().buffered().use { out ->
                input.use { src -> src.copyTo(out) }
            }
            val receivedBytes = tempFile.length()
            val receivedHash = Sha256.hashFile(tempFile)

            val ackStatus = when {
                receivedBytes != manifest.sizeBytes -> TransferAckStatus.SIZE_MISMATCH
                !receivedHash.equals(manifest.sha256Hex, ignoreCase = true) -> TransferAckStatus.CHECKSUM_MISMATCH
                else -> TransferAckStatus.VERIFIED_OK
            }

            if (ackStatus == TransferAckStatus.VERIFIED_OK) {
                val committed = clipStore.commitTempFile(tempFile, targetFile)
                if (committed) {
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
                    _lastFailedRequest.value = null
                    _syncStatus.value = "가져오기 완료 (SHA-256 검증 통과)"
                } else {
                    _lastFailedRequest.value = originalRequest
                    _syncStatus.value = "로컬 파일 저장 실패 — 재시도 가능"
                }
            } else {
                tempFile.delete()
                _lastFailedRequest.value = originalRequest
                val reasonKo = when (ackStatus) {
                    TransferAckStatus.SIZE_MISMATCH -> "파일 크기 불일치"
                    TransferAckStatus.CHECKSUM_MISMATCH -> "파일 무결성 불일치"
                    TransferAckStatus.IO_ERROR -> "전송 오류"
                    TransferAckStatus.CANCELLED -> "전송 취소"
                    TransferAckStatus.VERIFIED_OK -> "검증 완료"
                }
                _syncStatus.value = "검증 실패 ($reasonKo) — 워치 원본은 안전하게 보존됨"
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
            tempFile.delete()
            _lastFailedRequest.value = originalRequest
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
        } finally {
            _isTransferring.value = false
        }
    }

    private fun formatBytes(bytes: Long): String {
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1.0) String.format("%.1f MB", mb) else "${bytes / 1024} KB"
    }
}
