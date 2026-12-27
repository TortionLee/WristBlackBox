package app.wristblackbox.wear.recording

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.Manifest
import android.content.pm.PackageManager
import android.os.StatFs
import android.util.Log
import androidx.core.content.ContextCompat
import app.wristblackbox.core.model.AudioQualityPreset
import app.wristblackbox.core.model.AudioSegment
import app.wristblackbox.core.model.Bookmark
import app.wristblackbox.core.model.EventSensitivity
import app.wristblackbox.core.model.RecordingMode
import app.wristblackbox.core.model.GapReason
import app.wristblackbox.core.model.RecordingGap
import app.wristblackbox.core.model.RetentionDays
import app.wristblackbox.core.model.SettingsUpdatePayload
import app.wristblackbox.core.model.TransferAck
import app.wristblackbox.core.model.TransferManifest
import app.wristblackbox.core.model.WatchIndexSnapshot
import app.wristblackbox.core.protocol.DataLayerProtocol
import app.wristblackbox.core.storage.RingBufferPlanner
import app.wristblackbox.core.transfer.TransferState
import app.wristblackbox.core.transfer.TransferStateMachine
import app.wristblackbox.core.util.Sha256
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.File
import java.util.UUID

@Serializable
data class PersistedTransferRecord(
    val requestId: String,
    val segmentIds: List<String>,
    val createdAtEpochMs: Long,
    val manifest: TransferManifest? = null,
    val deleteSourceRequested: Boolean = false
)

/**
 * Thread-safe, atomic local metadata & audio segment store on Wear OS.
 * - Uses temp+rename atomic writes for index_v1.json.
 * - Persists transfer locks across service recreation / process death with a 15-min stale timeout.
 * - Protects pinned, bookmarked, active-recording, and pending-transfer segments from eviction.
 * - Recovers cleanly from unclean shutdowns and removes 0-byte / corrupt orphan files.
 */
class SegmentRepository(private val context: Context) {

    private val lock = Any()
    private val prefs = context.getSharedPreferences("wbb_wear_prefs", Context.MODE_PRIVATE)
    private val audioDir = File(context.filesDir, "segments").apply { mkdirs() }
    private val indexFile = File(context.filesDir, "index_v1.json")
    private val transferLocksFile = File(context.filesDir, "transfer_locks_v1.json")
    private val planner = RingBufferPlanner()

    @Volatile
    private var activeRecordingSegmentId: String? = null
    @Volatile
    private var activeEventLabel: String? = null
    @Volatile
    private var offBodySensorAvailable: Boolean = true
    @Volatile
    private var isOffWristWaiting: Boolean = false
    @Volatile
    private var recordingStartEpochMs: Long? = null
    private var snapshotSeqCounter: Long = 0L

    private val activeTransfers: MutableMap<String, PersistedTransferRecord> = loadTransferLocks()

    private val _snapshot = MutableStateFlow(loadOrEmpty())
    val snapshot: StateFlow<WatchIndexSnapshot> = _snapshot.asStateFlow()

    private val _liveDbfs = MutableStateFlow(-96.0)
    val liveDbfs: StateFlow<Double> = _liveDbfs.asStateFlow()

    fun updateLiveDbfs(dbfs: Double) {
        _liveDbfs.value = dbfs
    }

    init {
        recoverFromUncleanShutdown()
    }

    var consentAccepted: Boolean
        get() = prefs.getBoolean("consent_accepted", false)
        set(value) = prefs.edit().putBoolean("consent_accepted", value).apply()

    var retentionDays: RetentionDays
        get() = RetentionDays.entries.firstOrNull { it.days == prefs.getInt("retention_days", 1) }
            ?: RetentionDays.ONE_DAY
        set(value) {
            prefs.edit().putInt("retention_days", value.days).apply()
            runEvictionAndPublish()
        }

    var batteryGuardPercent: Int
        get() = prefs.getInt("battery_guard_percent", 15).coerceIn(5, 40)
        set(value) {
            prefs.edit().putInt("battery_guard_percent", value.coerceIn(5, 40)).apply()
            publish()
        }

    var qualityPreset: AudioQualityPreset
        get() {
            val saved = prefs.getString("quality_preset", AudioQualityPreset.STANDARD_64K.name)
            return AudioQualityPreset.entries.firstOrNull { it.name == saved }
                ?: AudioQualityPreset.STANDARD_64K
        }
        set(value) {
            prefs.edit().putString("quality_preset", value.name).apply()
            publish()
        }

    var recordingMode: RecordingMode
        get() {
            val saved = prefs.getString("recording_mode", RecordingMode.CONTINUOUS.name)
            return RecordingMode.entries.firstOrNull { it.name == saved } ?: RecordingMode.CONTINUOUS
        }
        set(value) {
            prefs.edit().putString("recording_mode", value.name).apply()
            publish()
        }

    var eventSensitivity: EventSensitivity
        get() {
            val saved = prefs.getString("event_sensitivity", EventSensitivity.MEDIUM.name)
            return EventSensitivity.entries.firstOrNull { it.name == saved } ?: EventSensitivity.MEDIUM
        }
        set(value) {
            prefs.edit().putString("event_sensitivity", value.name).apply()
            publish()
        }

    var wristDetectEnabled: Boolean
        get() = prefs.getBoolean("wrist_detect_enabled", false)
        set(value) {
            prefs.edit().putBoolean("wrist_detect_enabled", value).apply()
            publish()
        }

    fun setOffBodySensorAvailable(available: Boolean) {
        if (offBodySensorAvailable != available) {
            offBodySensorAvailable = available
            publish()
        }
    }

    fun setOffWristWaiting(waiting: Boolean) {
        if (isOffWristWaiting != waiting) {
            isOffWristWaiting = waiting
            publish()
        }
    }

    var nextEventNumber: Int
        get() = prefs.getInt("next_event_number", 1).coerceAtLeast(1)
        set(value) { prefs.edit().putInt("next_event_number", value.coerceAtLeast(1)).commit() }

    fun setRecordingStartEpochMs(epochMs: Long?) {
        recordingStartEpochMs = epochMs
        publish()
    }

    fun setActiveEventLabel(label: String?) {
        activeEventLabel = label
        publish()
    }

    fun newSegmentFile(segmentId: String): File = File(audioDir, "$segmentId.m4a")

    fun resolveSegmentFile(segment: AudioSegment): File = File(audioDir, segment.fileName)

    fun setActiveRecordingSegmentId(segmentId: String?) {
        activeRecordingSegmentId = segmentId
    }

    /**
     * Cleans up state if the OS killed the process mid-recording:
     * - Marks isRecording=false and records SERVICE_RESTARTED gap.
     * - Deletes corrupt/0-byte (<4KB) orphan .m4a files.
     * - Drops index entries whose backing files disappeared or are unreadable/tiny.
     */
    fun recoverFromUncleanShutdown() = synchronized(lock) {
        val now = System.currentTimeMillis()
        pruneStaleTransfersLocked(now)

        val current = _snapshot.value
        val validSegments = current.segments.filter { seg ->
            val f = resolveSegmentFile(seg)
            if (f.exists() && f.length() >= MIN_VALID_SEGMENT_BYTES) {
                true
            } else {
                if (f.exists()) f.delete()
                false
            }
        }

        val knownNames = validSegments.map { it.fileName }.toSet()
        audioDir.listFiles()?.forEach { file ->
            val isTemp = file.name.endsWith(".tmp")
            val isTinyOrOrphan = file.length() < MIN_VALID_SEGMENT_BYTES || file.name !in knownNames
            if (file.isFile && (isTemp || (isTinyOrOrphan && file.name != "${activeRecordingSegmentId}.m4a"))) {
                runCatching { file.delete() }
            }
        }

        val updatedGaps = if (current.isRecording) {
            val gapStart = validSegments.maxOfOrNull { it.endEpochMs } ?: current.updatedAtEpochMs
            current.gaps + RecordingGap(
                id = UUID.randomUUID().toString(),
                startEpochMs = gapStart,
                endEpochMs = now.coerceAtLeast(gapStart),
                reason = GapReason.SERVICE_RESTARTED,
                note = "Recovered after unclean stop"
            )
        } else {
            current.gaps
        }

        val cleaned = current.copy(
            isRecording = false,
            segments = validSegments,
            gaps = updatedGaps,
            updatedAtEpochMs = now
        )
        persistLocked(cleaned)
        runEvictionLocked(cleaned)
    }

    fun applySettingsUpdate(payload: SettingsUpdatePayload) = synchronized(lock) {
        payload.retentionDays?.let { days ->
            RetentionDays.entries.firstOrNull { it.days == days }?.let {
                prefs.edit().putInt("retention_days", it.days).apply()
            }
        }
        payload.batteryGuardPercent?.let { percent ->
            prefs.edit().putInt("battery_guard_percent", percent.coerceIn(5, 40)).apply()
        }
        payload.qualityPreset?.let { preset ->
            prefs.edit().putString("quality_preset", preset.name).apply()
        }
        payload.recordingMode?.let { mode ->
            prefs.edit().putString("recording_mode", mode.name).apply()
        }
        payload.eventSensitivity?.let { sens ->
            prefs.edit().putString("event_sensitivity", sens.name).apply()
        }
        payload.wristDetectEnabled?.let { enabled ->
            prefs.edit().putBoolean("wrist_detect_enabled", enabled).apply()
        }
        runEvictionLocked(_snapshot.value)
    }

    fun registerCompletedSegment(
        segmentId: String,
        file: File,
        startEpochMs: Long,
        endEpochMs: Long,
        preset: AudioQualityPreset,
        eventId: String? = null,
        eventNumber: Int? = null,
        partIndex: Int? = null,
        totalParts: Int? = null
    ): AudioSegment? = synchronized(lock) {
        if (!file.exists() || file.length() < MIN_VALID_SEGMENT_BYTES) {
            runCatching { file.delete() }
            return null
        }
        val sha256 = runCatching { Sha256.hashFile(file) }.getOrNull() ?: run {
            runCatching { file.delete() }
            return null
        }
        val segment = AudioSegment(
            id = segmentId,
            fileName = file.name,
            startEpochMs = startEpochMs,
            endEpochMs = endEpochMs.coerceAtLeast(startEpochMs + 1L),
            sizeBytes = file.length(),
            sha256Hex = sha256,
            bitrateBps = preset.bitrateBps,
            sampleRateHz = preset.sampleRateHz,
            eventId = eventId,
            eventNumber = eventNumber,
            partIndex = partIndex,
            totalParts = totalParts
        )
        val current = _snapshot.value
        val updated = current.copy(
            segments = (current.segments + segment).sortedBy { it.startEpochMs },
            updatedAtEpochMs = System.currentTimeMillis()
        )
        runEvictionLocked(updated, forcePersist = true)
        segment
    }

    fun recordGap(startEpochMs: Long, endEpochMs: Long, reason: GapReason, note: String = "") {
        synchronized(lock) {
            val gap = RecordingGap(
                id = UUID.randomUUID().toString(),
                startEpochMs = startEpochMs,
                endEpochMs = endEpochMs.coerceAtLeast(startEpochMs),
                reason = reason,
                note = note.take(120)
            )
            val current = _snapshot.value
            val cutoff = System.currentTimeMillis() - retentionDays.retentionMillis
            val keptGaps = (current.gaps + gap).filter { it.endEpochMs >= cutoff }
            persistLocked(current.copy(gaps = keptGaps, updatedAtEpochMs = System.currentTimeMillis()))
        }
    }

    fun addBookmark(timestampEpochMs: Long = System.currentTimeMillis(), label: String = "Bookmark"): Bookmark =
        synchronized(lock) {
            val current = _snapshot.value
            val matchingSegment = current.segments.lastOrNull {
                timestampEpochMs in it.startEpochMs..it.endEpochMs
            } ?: current.segments.lastOrNull()
            val bookmark = Bookmark(
                id = UUID.randomUUID().toString(),
                timestampEpochMs = timestampEpochMs,
                label = label.take(60),
                segmentId = activeRecordingSegmentId ?: matchingSegment?.id
            )
            persistLocked(
                current.copy(
                    bookmarks = (current.bookmarks + bookmark).sortedBy { it.timestampEpochMs },
                    updatedAtEpochMs = System.currentTimeMillis()
                )
            )
            bookmark
        }

    fun setPinned(segmentId: String, pinned: Boolean) = synchronized(lock) {
        val current = _snapshot.value
        val updatedSegments = current.segments.map {
            if (it.id == segmentId) it.copy(pinned = pinned) else it
        }
        persistLocked(current.copy(segments = updatedSegments, updatedAtEpochMs = System.currentTimeMillis()))
    }

    fun setRecordingFlag(isRecording: Boolean) = synchronized(lock) {
        val current = _snapshot.value
        persistLocked(current.copy(isRecording = isRecording, updatedAtEpochMs = System.currentTimeMillis()))
    }

    fun finalizeEventTotalParts(eventId: String, totalParts: Int) = synchronized(lock) {
        val current = _snapshot.value
        val updatedSegments = current.segments.map {
            if (it.eventId == eventId) it.copy(totalParts = totalParts) else it
        }
        persistLocked(current.copy(segments = updatedSegments, updatedAtEpochMs = System.currentTimeMillis()))
    }

    fun beginTransfer(requestId: String, segmentIds: List<String>, deleteSourceRequested: Boolean) =
        synchronized(lock) {
            pruneStaleTransfersLocked(System.currentTimeMillis())
            activeTransfers[requestId] = PersistedTransferRecord(
                requestId = requestId,
                segmentIds = segmentIds.distinct(),
                createdAtEpochMs = System.currentTimeMillis(),
                manifest = null,
                deleteSourceRequested = deleteSourceRequested
            )
            persistTransferLocksLocked()
        }

    fun attachTransferManifest(manifest: TransferManifest) = synchronized(lock) {
        val existing = activeTransfers[manifest.requestId] ?: return@synchronized
        activeTransfers[manifest.requestId] = existing.copy(manifest = manifest)
        persistTransferLocksLocked()
    }

    fun completeTransferWithAck(ack: TransferAck): Boolean = synchronized(lock) {
        val record = activeTransfers[ack.requestId] ?: return false
        val manifest = record.manifest ?: return false
        val sm = TransferStateMachine(TransferState.AwaitingAck(manifest))
        val verified = sm.handleAck(ack, deleteSourceRequested = record.deleteSourceRequested)
        activeTransfers.remove(ack.requestId)
        persistTransferLocksLocked()
        val current = _snapshot.value

        if (verified) {
            if (record.deleteSourceRequested) {
                val protectedIds = current.bookmarks.mapNotNull { it.segmentId }.toSet()
                val toDelete = current.segments.filter {
                    it.id in record.segmentIds && !it.pinned && it.id !in protectedIds && it.id != activeRecordingSegmentId
                }
                toDelete.forEach { runCatching { resolveSegmentFile(it).delete() } }
                val deletedIds = toDelete.map { it.id }.toSet()
                persistLocked(
                    current.copy(
                        segments = current.segments.filterNot { it.id in deletedIds },
                        updatedAtEpochMs = System.currentTimeMillis()
                    )
                )
            } else {
                val updated = current.segments.map {
                    if (it.id in record.segmentIds) it.copy(exportedCount = it.exportedCount + 1) else it
                }
                persistLocked(current.copy(segments = updated, updatedAtEpochMs = System.currentTimeMillis()))
            }
        }
        runEvictionLocked(_snapshot.value)
        verified
    }

    fun failTransfer(requestId: String) = synchronized(lock) {
        if (activeTransfers.remove(requestId) != null) {
            persistTransferLocksLocked()
        }
        runEvictionLocked(_snapshot.value)
    }

    fun runEvictionAndPublish() = synchronized(lock) {
        runEvictionLocked(_snapshot.value)
    }

    fun getCurrentBatteryPercent(): Int {
        val intent = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        return if (level >= 0 && scale > 0) (level * 100) / scale else 100
    }

    fun getFreeStorageBytes(): Long = runCatching {
        StatFs(context.filesDir.absolutePath).availableBytes
    }.getOrElse { 0L }

    private fun runEvictionLocked(base: WatchIndexSnapshot, forcePersist: Boolean = false) {
        val now = System.currentTimeMillis()
        pruneStaleTransfersLocked(now)

        val maxStorageBytes = when (retentionDays) {
            RetentionDays.ONE_DAY -> 900L * 1024L * 1024L      // 900 MB
            RetentionDays.THREE_DAYS -> 2_600L * 1024L * 1024L // 2.6 GB
            RetentionDays.SEVEN_DAYS -> 5_500L * 1024L * 1024L // 5.5 GB
        }

        val lockedTransferIds = activeTransfers.values.flatMap { it.segmentIds }.toSet()
        val bookmarkedSegmentIds = base.bookmarks.mapNotNull { it.segmentId }.toSet()
        val protectedIds = buildSet {
            addAll(bookmarkedSegmentIds)
            activeRecordingSegmentId?.let { add(it) }
        }

        val plan = planner.planEvictions(
            segments = base.segments,
            nowEpochMs = now,
            retentionDays = retentionDays,
            maxStorageBytes = maxStorageBytes,
            freeStorageBytes = getFreeStorageBytes(),
            activeTransferSegmentIds = lockedTransferIds,
            protectedSegmentIds = protectedIds
        )

        val cutoff = now - retentionDays.retentionMillis
        val remainingSegments = if (plan.segmentsToDelete.isNotEmpty()) {
            val deleteIds = plan.segmentsToDelete.map { it.id }.toSet()
            plan.segmentsToDelete.forEach { runCatching { resolveSegmentFile(it).delete() } }
            base.segments.filterNot { it.id in deleteIds }
        } else {
            base.segments
        }

        val remainingIds = remainingSegments.map { it.id }.toSet()
        val prunedBookmarks = base.bookmarks.filter { bm ->
            bm.timestampEpochMs >= cutoff || (bm.segmentId != null && bm.segmentId in remainingIds)
        }
        val prunedGaps = base.gaps.filter { it.endEpochMs >= cutoff }

        if (forcePersist || plan.segmentsToDelete.isNotEmpty() || prunedBookmarks.size != base.bookmarks.size || prunedGaps.size != base.gaps.size) {
            persistLocked(
                base.copy(
                    segments = remainingSegments,
                    bookmarks = prunedBookmarks,
                    gaps = prunedGaps,
                    updatedAtEpochMs = now
                )
            )
        } else {
            publishLocked(base)
        }
    }

    private fun pruneStaleTransfersLocked(nowEpochMs: Long) {
        val staleKeys = activeTransfers.entries
            .filter { nowEpochMs - it.value.createdAtEpochMs > TRANSFER_LOCK_TIMEOUT_MS }
            .map { it.key }
        if (staleKeys.isNotEmpty()) {
            staleKeys.forEach { activeTransfers.remove(it) }
            persistTransferLocksLocked()
        }
    }

    private fun publish() = synchronized(lock) { publishLocked(_snapshot.value) }

    private fun publishLocked(base: WatchIndexSnapshot) {
        _snapshot.value = enrich(base)
    }

    private fun persistLocked(snapshot: WatchIndexSnapshot) {
        val enriched = enrich(snapshot)
        writeAtomically(indexFile, DataLayerProtocol.json.encodeToString(enriched))
        _snapshot.value = enriched
    }

    private fun persistTransferLocksLocked() {
        writeAtomically(transferLocksFile, DataLayerProtocol.json.encodeToString(activeTransfers.toMap()))
    }

    private fun writeAtomically(target: File, content: String) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        runCatching {
            tmp.writeText(content)
            if (!tmp.renameTo(target)) {
                target.writeText(content)
                tmp.delete()
            }
        }.onFailure {
            runCatching { tmp.delete() }
        }
    }

    private fun enrich(base: WatchIndexSnapshot): WatchIndexSnapshot = base.copy(
        batteryPercent = getCurrentBatteryPercent(),
        freeStorageBytes = getFreeStorageBytes(),
        usedByAppBytes = base.segments.sumOf { it.sizeBytes },
        retentionDays = retentionDays.days,
        batteryGuardPercent = batteryGuardPercent,
        qualityPreset = qualityPreset,
        recordingMode = recordingMode,
        eventSensitivity = eventSensitivity,
        activeEventLabel = activeEventLabel,
        wristDetectEnabled = wristDetectEnabled,
        offBodySensorAvailable = offBodySensorAvailable,
        isOffWristWaiting = isOffWristWaiting,
        bodySensorsPermissionGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.BODY_SENSORS
        ) == PackageManager.PERMISSION_GRANTED,
        snapshotSeq = maxOf(snapshotSeqCounter + 1L, System.currentTimeMillis()).also {
            snapshotSeqCounter = it
        },
        recordingStartEpochMs = recordingStartEpochMs
    )

    private fun loadOrEmpty(): WatchIndexSnapshot = runCatching {
        if (indexFile.exists()) {
            DataLayerProtocol.json.decodeFromString<WatchIndexSnapshot>(indexFile.readText())
        } else {
            emptySnapshot()
        }
    }.getOrElse { emptySnapshot() }

    private fun loadTransferLocks(): MutableMap<String, PersistedTransferRecord> = runCatching {
        if (transferLocksFile.exists()) {
            DataLayerProtocol.json.decodeFromString<Map<String, PersistedTransferRecord>>(
                transferLocksFile.readText()
            ).toMutableMap()
        } else {
            mutableMapOf()
        }
    }.getOrElse { mutableMapOf() }

    private fun emptySnapshot() = WatchIndexSnapshot(
        updatedAtEpochMs = System.currentTimeMillis(),
        isRecording = false,
        batteryPercent = getCurrentBatteryPercent(),
        freeStorageBytes = getFreeStorageBytes(),
        usedByAppBytes = 0L,
        retentionDays = retentionDays.days,
        batteryGuardPercent = batteryGuardPercent,
        qualityPreset = qualityPreset,
        segments = emptyList(),
        gaps = emptyList(),
        bookmarks = emptyList()
    )

    companion object {
        const val MIN_VALID_SEGMENT_BYTES = 4096L
        private const val TRANSFER_LOCK_TIMEOUT_MS = 15L * 60L * 1000L
    }
}
