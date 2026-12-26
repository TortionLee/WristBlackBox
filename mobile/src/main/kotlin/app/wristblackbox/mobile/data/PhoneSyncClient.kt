package app.wristblackbox.mobile.data

import android.content.Context
import android.util.Log
import app.wristblackbox.core.model.AudioSegment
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.serialization.encodeToString
import java.util.UUID

/**
 * Companion-side Wear OS Data Layer client.
 * - Eliminates the manifest/channel arrival race condition using paired maps.
 * - Enforces 10s sync timeout and 30s export timeout so the UI never spins forever.
 * - Handles PATH_EXPORT_ERROR from the watch immediately.
 * - Logs all Data Layer steps under tag "WBB_SYNC".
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

    private val lock = Any()
    private val pendingManifests = mutableMapOf<String, TransferManifest>()
    private val pendingChannels = mutableMapOf<String, ChannelClient.Channel>()
    private val inFlightRequests = mutableMapOf<String, ExportRequest>()
    private val exportQueue = ArrayDeque<ExportRequest>()
    private var batchTotalParts = 0
    private var batchCompletedParts = 0

    private var indexTimeoutJob: Job? = null
    private var exportTimeoutJob: Job? = null

    private val channelCallback = object : ChannelClient.ChannelCallback() {
        override fun onChannelOpened(channel: ChannelClient.Channel) {
            if (!channel.path.startsWith(DataLayerProtocol.PATH_EXPORT_CHANNEL)) return
            val requestId = channel.path.substringAfterLast("/")
            Log.d(TAG, "onChannelOpened requestId=$requestId path=${channel.path}")
            val manifest = synchronized(lock) {
                val m = pendingManifests.remove(requestId)
                if (m == null) {
                    pendingChannels[requestId] = channel
                }
                m
            } ?: return
            exportTimeoutJob?.cancel()
            scope.launch { receiveAndVerifyStream(channel, channel.nodeId, manifest) }
        }
    }

    fun startListening() {
        Log.d(TAG, "startListening")
        messageClient.addListener(this)
        channelClient.registerChannelCallback(channelCallback)
        requestIndexRefresh()
    }

    fun stopListening() {
        Log.d(TAG, "stopListening")
        indexTimeoutJob?.cancel()
        exportTimeoutJob?.cancel()
        messageClient.removeListener(this)
        channelClient.unregisterChannelCallback(channelCallback)
    }

    fun requestIndexRefresh() {
        indexTimeoutJob?.cancel()
        scope.launch {
            runCatching {
                val node = nodeClient.connectedNodes.await().firstOrNull()
                if (node == null) {
                    _syncStatus.value = "연결된 워치 없음"
                    Log.w(TAG, "No connected watch node")
                    return@launch
                }
                Log.d(TAG, "Sending PATH_REQUEST_INDEX to node=${node.id} (${node.displayName})")
                messageClient.sendMessage(
                    node.id,
                    DataLayerProtocol.PATH_REQUEST_INDEX,
                    ByteArray(0)
                ).await()
                _syncStatus.value = "워치 응답 대기 중 (${node.displayName})..."
                indexTimeoutJob = scope.launch {
                    delay(INDEX_TIMEOUT_MS)
                    _syncStatus.value = "워치 응답 시간 초과 — 워치 앱을 연 뒤 새로고침을 눌러 주세요"
                    Log.w(TAG, "PATH_REQUEST_INDEX timed out after ${INDEX_TIMEOUT_MS}ms")
                }
            }.onFailure {
                _syncStatus.value = "동기화 오류: ${it.message ?: "알 수 없는 오류"}"
                Log.e(TAG, "requestIndexRefresh failed", it)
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

    fun requestEventExport(eventId: String, eventLabel: String, parts: List<AudioSegment>) {
        if (parts.isEmpty()) return
        val sorted = parts.sortedBy { it.partIndex ?: 1 }
        synchronized(lock) {
            exportQueue.clear()
            batchTotalParts = sorted.size
            batchCompletedParts = 0
            sorted.forEachIndexed { idx, seg ->
                val partLabel = if (sorted.size > 1) "$eventLabel-${idx + 1}" else eventLabel
                exportQueue.addLast(
                    ExportRequest(
                        requestId = UUID.randomUUID().toString(),
                        startEpochMs = seg.startEpochMs,
                        endEpochMs = seg.endEpochMs,
                        eventId = eventId,
                        eventLabel = partLabel
                    )
                )
            }
        }
        startNextQueuedExport()
    }

    private fun startNextQueuedExport() {
        val next = synchronized(lock) {
            if (exportQueue.isEmpty()) {
                batchTotalParts = 0
                batchCompletedParts = 0
                null
            } else {
                exportQueue.removeFirst()
            }
        } ?: return
        sendExportRequest(next)
    }

    fun retryLastExport() {
        val failed = _lastFailedRequest.value ?: return
        val retryRequest = failed.copy(requestId = UUID.randomUUID().toString())
        _lastFailedRequest.value = null
        sendExportRequest(retryRequest)
    }

    private fun sendExportRequest(request: ExportRequest) {
        exportTimeoutJob?.cancel()
        scope.launch {
            runCatching {
                val node = nodeClient.connectedNodes.await().firstOrNull() ?: run {
                    _isTransferring.value = false
                    _lastFailedRequest.value = request
                    _syncStatus.value = "워치 연결을 확인해 주세요"
                    return@launch
                }
                synchronized(lock) { inFlightRequests[request.requestId] = request }
                _isTransferring.value = true
                _lastFailedRequest.value = null
                Log.d(TAG, "Sending PATH_REQUEST_EXPORT requestId=${request.requestId} to=${node.id}")
                messageClient.sendMessage(
                    node.id,
                    DataLayerProtocol.PATH_REQUEST_EXPORT,
                    DataLayerProtocol.json.encodeToString(request).toByteArray()
                ).await()
                val batchNote = if (batchTotalParts > 1) " (${batchCompletedParts + 1}/$batchTotalParts 파트)" else ""
                _syncStatus.value = "워치에서 선택 구간을 추출하는 중$batchNote..."
                exportTimeoutJob = scope.launch {
                    delay(EXPORT_TIMEOUT_MS)
                    if (_isTransferring.value) {
                        _isTransferring.value = false
                        _lastFailedRequest.value = request
                        _syncStatus.value = "전송 응답 시간 초과 — 다시 시도해 주세요"
                        Log.w(TAG, "Export timed out requestId=${request.requestId}")
                    }
                }
            }.onFailure {
                _isTransferring.value = false
                _lastFailedRequest.value = request
                _syncStatus.value = "추출 요청 실패: ${it.message ?: "연결 확인 필요"}"
                Log.e(TAG, "sendExportRequest failed", it)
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
            }.onFailure {
                Log.e(TAG, "togglePin failed", it)
            }
        }
    }

    fun addRemoteBookmark(label: String = "북마크") {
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
                _syncStatus.value = "북마크 전송 실패"
                Log.e(TAG, "addRemoteBookmark failed", it)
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
                _syncStatus.value = "설정 동기화 실패"
                Log.e(TAG, "updateWatchSettings failed", it)
            }
        }
    }

    override fun onMessageReceived(event: MessageEvent) {
        Log.d(TAG, "onMessageReceived path=${event.path} bytes=${event.data.size}")
        when (event.path) {
            DataLayerProtocol.PATH_INDEX_SNAPSHOT -> {
                indexTimeoutJob?.cancel()
                runCatching {
                    val decoded = DataLayerProtocol.json.decodeFromString<WatchIndexSnapshot>(
                        event.data.decodeToString()
                    )
                    _snapshot.value = decoded
                    _syncStatus.value = if (decoded.segments.isEmpty()) {
                        "연결 완료 · 저장된 녹음 없음"
                    } else {
                        "동기화 완료 · 클립 ${decoded.segments.size}개"
                    }
                    Log.d(TAG, "Decoded snapshot segments=${decoded.segments.size} gaps=${decoded.gaps.size}")
                }.onFailure {
                    _syncStatus.value = "타임라인 데이터 해석 실패 — 앱 버전을 확인해 주세요"
                    Log.e(TAG, "Failed to decode WatchIndexSnapshot", it)
                }
            }

            DataLayerProtocol.PATH_EXPORT_MANIFEST -> {
                runCatching {
                    val manifest = DataLayerProtocol.json.decodeFromString<TransferManifest>(
                        event.data.decodeToString()
                    )
                    Log.d(TAG, "Received manifest requestId=${manifest.requestId} bytes=${manifest.sizeBytes}")
                    val earlyChannel = synchronized(lock) {
                        val ch = pendingChannels.remove(manifest.requestId)
                        if (ch == null) {
                            pendingManifests[manifest.requestId] = manifest
                        }
                        ch
                    }
                    _syncStatus.value = "오디오 수신 준비 중 (${formatBytes(manifest.sizeBytes)})..."
                    if (earlyChannel != null) {
                        exportTimeoutJob?.cancel()
                        scope.launch { receiveAndVerifyStream(earlyChannel, earlyChannel.nodeId, manifest) }
                    }
                }.onFailure {
                    exportTimeoutJob?.cancel()
                    _isTransferring.value = false
                    _syncStatus.value = "전송 정보 해석 실패"
                    Log.e(TAG, "Failed to decode TransferManifest", it)
                }
            }

            DataLayerProtocol.PATH_EXPORT_ERROR -> {
                exportTimeoutJob?.cancel()
                _isTransferring.value = false
                val msg = event.data.decodeToString().ifBlank { "워치에서 오디오 추출에 실패했습니다." }
                _syncStatus.value = msg
                Log.w(TAG, "Watch reported export error: $msg")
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
        val originalRequest = synchronized(lock) { inFlightRequests.remove(manifest.requestId) }
            ?: ExportRequest(manifest.requestId, manifest.startEpochMs, manifest.endEpochMs)

        try {
            val input = channelClient.getInputStream(channel).await()
            tempFile.outputStream().buffered().use { out ->
                input.use { src -> src.copyTo(out) }
            }
            val receivedBytes = tempFile.length()
            val receivedHash = Sha256.hashFile(tempFile)
            Log.d(TAG, "Stream received bytes=$receivedBytes expected=${manifest.sizeBytes}")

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
                    _syncStatus.value = "가져오기 완료 · 보관함에서 재생 가능"
                } else {
                    _lastFailedRequest.value = originalRequest
                    _syncStatus.value = "로컬 파일 저장 실패 — 다시 시도해 주세요"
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
            Log.e(TAG, "receiveAndVerifyStream failed", e)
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
            exportTimeoutJob?.cancel()
            val hasMore = synchronized(lock) {
                if (batchTotalParts > 0) batchCompletedParts += 1
                exportQueue.isNotEmpty()
            }
            if (hasMore) {
                startNextQueuedExport()
            } else {
                _isTransferring.value = false
            }
        }
    }

    private fun formatBytes(bytes: Long): String {
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1.0) String.format("%.1f MB", mb) else "${bytes / 1024} KB"
    }

    companion object {
        private const val TAG = "WBB_SYNC"
        private const val INDEX_TIMEOUT_MS = 10_000L
        private const val EXPORT_TIMEOUT_MS = 120_000L
    }
}
