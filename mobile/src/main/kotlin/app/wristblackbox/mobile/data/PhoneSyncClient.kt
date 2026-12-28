package app.wristblackbox.mobile.data

import android.content.Context
import android.util.Log
import app.wristblackbox.core.model.AudioSegment
import app.wristblackbox.core.model.ExportErrorPayload
import app.wristblackbox.core.model.ExportRequest
import app.wristblackbox.core.model.SettingsUpdatePayload
import app.wristblackbox.core.model.TransferAck
import app.wristblackbox.core.model.TransferAckStatus
import app.wristblackbox.core.model.TransferManifest
import app.wristblackbox.core.model.WatchIndexSnapshot
import app.wristblackbox.core.protocol.DataLayerProtocol
import app.wristblackbox.core.util.Sha256
import app.wristblackbox.mobile.recording.PhoneRecordingService
import app.wristblackbox.mobile.recording.PhoneStartReason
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
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.tasks.await
import kotlinx.serialization.encodeToString
import java.util.UUID

/**
 * Companion-side Wear OS Data Layer client.
 * - Eliminates the manifest/channel arrival race condition using paired maps.
 * - Enforces 10s sync timeout and 120s export timeout (including stream copy) so the UI never spins forever.
 * - Handles PATH_EXPORT_ERROR from the watch immediately.
 * - Logs all Data Layer steps under tag "WBB_SYNC".
 */
class PhoneSyncClient(
    private val context: Context,
    private val clipStore: LocalClipStore,
    private val safBackupStore: SafBackupStore? = null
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
    private val pendingManifests = mutableMapOf<String, Pair<TransferManifest, Long>>()
    private val pendingChannels = mutableMapOf<String, Pair<ChannelClient.Channel, Long>>()
    private val inFlightRequests = mutableMapOf<String, ExportRequest>()
    private val exportQueue = ArrayDeque<ExportRequest>()
    private var batchTotalParts = 0
    private var batchCompletedParts = 0
    private var lastSnapshotSeq = -1L
    private var lastSnapshotUpdatedAtMs = -1L
    private var activeExportRequestId: String? = null

    private var indexTimeoutJob: Job? = null
    private var exportTimeoutJob: Job? = null

    private val channelCallback = object : ChannelClient.ChannelCallback() {
        override fun onChannelOpened(channel: ChannelClient.Channel) {
            if (!channel.path.startsWith(DataLayerProtocol.PATH_EXPORT_CHANNEL)) return
            val requestId = channel.path.substringAfterLast("/")
            Log.d(TAG, "onChannelOpened requestId=$requestId path=${channel.path}")
            val now = System.currentTimeMillis()
            val manifest = synchronized(lock) {
                pruneStaleMapsLocked(now)
                val entry = pendingManifests.remove(requestId)
                if (entry == null) {
                    pendingChannels[requestId] = channel to now
                }
                entry?.first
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
        cleanupAllPending()
        messageClient.removeListener(this)
        channelClient.unregisterChannelCallback(channelCallback)
    }

    private fun pruneStaleMapsLocked(nowMs: Long) {
        val staleManifests = pendingManifests.entries.filter { nowMs - it.value.second > STALE_MAP_TTL_MS }.map { it.key }
        staleManifests.forEach { pendingManifests.remove(it) }
        val staleChannels = pendingChannels.entries.filter { nowMs - it.value.second > STALE_MAP_TTL_MS }.toList()
        staleChannels.forEach { (id, pair) ->
            pendingChannels.remove(id)
            runCatching { channelClient.close(pair.first) }
        }
    }

    private fun cleanupRequest(requestId: String) {
        val ch = synchronized(lock) {
            pendingManifests.remove(requestId)
            inFlightRequests.remove(requestId)
            if (activeExportRequestId == requestId) activeExportRequestId = null
            pendingChannels.remove(requestId)?.first
        }
        ch?.let { runCatching { channelClient.close(it) } }
    }

    private fun cleanupAllPending() {
        val channelsToClose = synchronized(lock) {
            val chs = pendingChannels.values.map { it.first }
            pendingChannels.clear()
            pendingManifests.clear()
            inFlightRequests.clear()
            exportQueue.clear()
            batchTotalParts = 0
            batchCompletedParts = 0
            activeExportRequestId = null
            chs
        }
        channelsToClose.forEach { ch -> runCatching { channelClient.close(ch) } }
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
                _syncStatus.value = "동기화 연결에 실패했습니다. 잠시 후 다시 시도해 주세요."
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
        val shouldStartNow = synchronized(lock) {
            exportQueue.addLast(request)
            if (!_isTransferring.value) {
                batchTotalParts = 1
                batchCompletedParts = 0
                true
            } else {
                batchTotalParts += 1
                false
            }
        }
        if (shouldStartNow) {
            startNextQueuedExport()
        }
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
        val shouldStartNow = synchronized(lock) {
            exportQueue.addLast(retryRequest)
            if (!_isTransferring.value) {
                batchTotalParts = 1
                batchCompletedParts = 0
                true
            } else {
                batchTotalParts += 1
                false
            }
        }
        if (shouldStartNow) {
            startNextQueuedExport()
        }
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
                synchronized(lock) {
                    inFlightRequests[request.requestId] = request
                    activeExportRequestId = request.requestId
                }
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
                    if (activeExportRequestId == request.requestId && _isTransferring.value) {
                        cleanupRequest(request.requestId)
                        synchronized(lock) { exportQueue.clear(); batchTotalParts = 0; batchCompletedParts = 0 }
                        _isTransferring.value = false
                        _lastFailedRequest.value = request
                        _syncStatus.value = "전송 응답 시간 초과 — 다시 시도해 주세요"
                        Log.w(TAG, "Export timed out requestId=${request.requestId}")
                    }
                }
            }.onFailure {
                _isTransferring.value = false
                _lastFailedRequest.value = request
                cleanupRequest(request.requestId)
                _syncStatus.value = "추출 요청에 실패했습니다. 워치 연결을 확인해 주세요."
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

    fun addRemoteBookmark(label: String = "중요 표시") {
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
                _syncStatus.value = "워치에 중요 표시 추가됨"
            }.onFailure {
                _syncStatus.value = "중요 표시 전송 실패"
                Log.e(TAG, "addRemoteBookmark failed", it)
            }
        }
    }

    fun updateWatchSettings(payload: SettingsUpdatePayload) {
        // Optimistic local state so chips respond immediately
        _snapshot.value?.let { current ->
            _snapshot.value = current.copy(
                retentionDays = payload.retentionDays ?: current.retentionDays,
                batteryGuardPercent = payload.batteryGuardPercent ?: current.batteryGuardPercent,
                qualityPreset = payload.qualityPreset ?: current.qualityPreset,
                recordingMode = payload.recordingMode ?: current.recordingMode,
                eventSensitivity = payload.eventSensitivity ?: current.eventSensitivity,
                wristDetectEnabled = payload.wristDetectEnabled ?: current.wristDetectEnabled
            )
        }
        scope.launch {
            runCatching {
                val node = nodeClient.connectedNodes.await().firstOrNull() ?: run {
                    _syncStatus.value = "워치 연결을 확인해 주세요"
                    return@launch
                }
                messageClient.sendMessage(
                    node.id,
                    DataLayerProtocol.PATH_UPDATE_SETTINGS,
                    DataLayerProtocol.json.encodeToString(payload).toByteArray()
                ).await()
                _syncStatus.value = "워치 설정 적용 요청됨"
            }.onFailure {
                _syncStatus.value = "설정 동기화 실패 — 워치 연결을 확인해 주세요"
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
                    val isNewerTimestamp = decoded.updatedAtEpochMs > lastSnapshotUpdatedAtMs
                    if (isNewerTimestamp) {
                        lastSnapshotSeq = -1L
                    }
                    val isStale = !isNewerTimestamp && decoded.snapshotSeq > 0L && decoded.snapshotSeq < lastSnapshotSeq
                    if (isStale) {
                        Log.d(TAG, "Ignoring stale snapshot seq=${decoded.snapshotSeq} < $lastSnapshotSeq")
                        return@runCatching
                    }
                    if (decoded.snapshotSeq > 0L) lastSnapshotSeq = decoded.snapshotSeq
                    if (decoded.updatedAtEpochMs > lastSnapshotUpdatedAtMs) {
                        lastSnapshotUpdatedAtMs = decoded.updatedAtEpochMs
                    }
                    _snapshot.value = decoded
                    // Watch-Master auto-stop rule: only stop BATTERY_HANDOFF sessions when Watch recovers on-wrist & active.
                    if (PhoneRecordingService.startReason.value == PhoneStartReason.BATTERY_HANDOFF &&
                        PhoneRecordingService.isActiveSession.value &&
                        decoded.isRecording &&
                        !decoded.isOffWristWaiting
                    ) {
                        Log.d(TAG, "Watch recovered on-wrist & active; auto-stopping BATTERY_HANDOFF phone session")
                        PhoneRecordingService.stop(context)
                    }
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

            DataLayerProtocol.PATH_BATTERY_HANDOFF -> {
                val prefs = context.getSharedPreferences("wbb_phone_rec", Context.MODE_PRIVATE)
                val handoffEnabled = prefs.getBoolean("battery_handoff_enabled", false)
                if (!handoffEnabled) {
                    Log.d(TAG, "PATH_BATTERY_HANDOFF ignored (battery_handoff_enabled=false)")
                    return
                }
                if (PhoneRecordingService.isActiveSession.value) {
                    Log.d(TAG, "PATH_BATTERY_HANDOFF ignored (phone session already active)")
                    return
                }
                Log.d(TAG, "PATH_BATTERY_HANDOFF received; starting BATTERY_HANDOFF phone session")
                PhoneRecordingService.start(context, PhoneStartReason.BATTERY_HANDOFF)
            }

            DataLayerProtocol.PATH_EXPORT_MANIFEST -> {
                runCatching {
                    val manifest = DataLayerProtocol.json.decodeFromString<TransferManifest>(
                        event.data.decodeToString()
                    )
                    Log.d(TAG, "Received manifest requestId=${manifest.requestId} bytes=${manifest.sizeBytes}")
                    val now = System.currentTimeMillis()
                    val earlyChannel = synchronized(lock) {
                        pruneStaleMapsLocked(now)
                        val entry = pendingChannels.remove(manifest.requestId)
                        if (entry == null) {
                            pendingManifests[manifest.requestId] = manifest to now
                        }
                        entry?.first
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
                val raw = event.data.decodeToString()
                val errPayload = runCatching {
                    DataLayerProtocol.json.decodeFromString<ExportErrorPayload>(raw)
                }.getOrNull()
                val errReqId = errPayload?.requestId.orEmpty()
                val msg = (errPayload?.message ?: raw).ifBlank { "워치에서 오디오 추출에 실패했습니다." }
                val currentReqId = activeExportRequestId
                if (errReqId.isNotBlank() && currentReqId != null && errReqId != currentReqId) {
                    cleanupRequest(errReqId)
                    Log.w(TAG, "Ignoring stale export error for requestId=$errReqId (active=$currentReqId)")
                    return
                }
                exportTimeoutJob?.cancel()
                if (errReqId.isNotBlank()) cleanupRequest(errReqId)
                else currentReqId?.let { cleanupRequest(it) }
                synchronized(lock) {
                    exportQueue.clear()
                    batchTotalParts = 0
                    batchCompletedParts = 0
                }
                _isTransferring.value = false
                _syncStatus.value = msg
                Log.w(TAG, "Watch reported export error requestId=$errReqId: $msg")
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
            withTimeout(EXPORT_TIMEOUT_MS) {
                val input = channelClient.getInputStream(channel).await()
                tempFile.outputStream().buffered(64 * 1024).use { out ->
                    input.use { src ->
                        val buffer = ByteArray(64 * 1024)
                        var totalRead = 0L
                        var lastProgressMs = 0L
                        while (true) {
                            val read = src.read(buffer)
                            if (read == -1) break
                            out.write(buffer, 0, read)
                            totalRead += read
                            val now = System.currentTimeMillis()
                            if (now - lastProgressMs >= 1_200L) {
                                lastProgressMs = now
                                val readMb = totalRead / (1024.0 * 1024.0)
                                _syncStatus.value = if (manifest.sizeBytes > 0L) {
                                    val expectedMb = manifest.sizeBytes / (1024.0 * 1024.0)
                                    String.format(java.util.Locale.KOREA, "오디오 수신 중 (%.1f / %.1f MB)", readMb, expectedMb)
                                } else {
                                    String.format(java.util.Locale.KOREA, "오디오 수신 중 (%.1f MB)", readMb)
                                }
                            }
                        }
                        out.flush()
                    }
                }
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
                            importedAtEpochMs = System.currentTimeMillis(),
                            eventId = manifest.eventId,
                            eventLabel = manifest.eventLabel
                        )
                    )
                    _lastFailedRequest.value = null
                    val saf = safBackupStore
                    if (saf != null && saf.autoSaveEnabled.value && saf.folderUri.value != null) {
                        val displayName = saf.buildClipDisplayName(manifest.actualStartEpochMs, manifest.eventLabel)
                        val safResult = saf.copyClipToFolder(targetFile, displayName)
                        _syncStatus.value = if (safResult.isSuccess) {
                            "가져오기 및 폴더 자동 저장 완료"
                        } else {
                            "가져오기 완료 · 폴더 자동 저장 실패"
                        }
                    } else {
                        _syncStatus.value = "가져오기 완료 · 보관함에서 재생 가능"
                    }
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
            runCatching { channelClient.close(channel) }
            synchronized(lock) {
                if (activeExportRequestId == manifest.requestId) activeExportRequestId = null
            }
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
        private const val EXPORT_TIMEOUT_MS = 300_000L
        private const val STALE_MAP_TTL_MS = 180_000L
    }
}
