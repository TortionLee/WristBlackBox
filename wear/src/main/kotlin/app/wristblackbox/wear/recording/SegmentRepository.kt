package app.wristblackbox.wear.recording

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.StatFs
import app.wristblackbox.core.model.AudioQualityPreset
import app.wristblackbox.core.model.AudioSegment
import app.wristblackbox.core.model.Bookmark
import app.wristblackbox.core.model.GapReason
import app.wristblackbox.core.model.RecordingGap
import app.wristblackbox.core.model.RetentionDays
import app.wristblackbox.core.model.WatchIndexSnapshot
import app.wristblackbox.core.protocol.DataLayerProtocol
import app.wristblackbox.core.storage.RingBufferPlanner
import app.wristblackbox.core.util.Sha256
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import java.io.File
import java.util.UUID

/**
 * Thread-safe, atomic local metadata & audio segment store on Wear OS.
 * Enforces circular ring-buffer eviction while protecting pinned segments
 * and segments currently locked by an active watch-to-phone transfer.
 */
class SegmentRepository(private val context: Context) {

    private val lock = Any()
    private val prefs = context.getSharedPreferences("wbb_wear_prefs", Context.MODE_PRIVATE)
    private val audioDir = File(context.filesDir, "segments").apply { mkdirs() }
    private val indexFile = File(context.filesDir, "index_v1.json")
    private val planner = RingBufferPlanner()
    private val activeTransferLocks = mutableSetOf<String>()

    private val _snapshot = MutableStateFlow(loadOrEmpty())
    val snapshot: StateFlow<WatchIndexSnapshot> = _snapshot.asStateFlow()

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

    fun newSegmentFile(segmentId: String): File = File(audioDir, "$segmentId.m4a")

    fun resolveSegmentFile(segment: AudioSegment): File = File(audioDir, segment.fileName)

    fun registerCompletedSegment(
        segmentId: String,
        file: File,
        startEpochMs: Long,
        endEpochMs: Long,
        preset: AudioQualityPreset
    ): AudioSegment? = synchronized(lock) {
        if (!file.exists() || file.length() <= 0L) return null
        val segment = AudioSegment(
            id = segmentId,
            fileName = file.name,
            startEpochMs = startEpochMs,
            endEpochMs = endEpochMs.coerceAtLeast(startEpochMs + 1L),
            sizeBytes = file.length(),
            sha256Hex = Sha256.hashFile(file),
            bitrateBps = preset.bitrateBps,
            sampleRateHz = preset.sampleRateHz
        )
        val current = _snapshot.value
        val updated = current.copy(
            segments = (current.segments + segment).sortedBy { it.startEpochMs },
            updatedAtEpochMs = System.currentTimeMillis()
        )
        persistLocked(updated)
        runEvictionLocked(updated)
        segment
    }

    fun recordGap(startEpochMs: Long, endEpochMs: Long, reason: GapReason, note: String = "") {
        synchronized(lock) {
            val gap = RecordingGap(
                id = UUID.randomUUID().toString(),
                startEpochMs = startEpochMs,
                endEpochMs = endEpochMs.coerceAtLeast(startEpochMs),
                reason = reason,
                note = note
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
            }
            val bookmark = Bookmark(
                id = UUID.randomUUID().toString(),
                timestampEpochMs = timestampEpochMs,
                label = label.take(60),
                segmentId = matchingSegment?.id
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

    fun lockForTransfer(segmentIds: Collection<String>) = synchronized(lock) {
        activeTransferLocks.addAll(segmentIds)
    }

    fun unlockAfterTransfer(segmentIds: Collection<String>, deleteAfterVerifiedAck: Boolean) = synchronized(lock) {
        activeTransferLocks.removeAll(segmentIds.toSet())
        val current = _snapshot.value
        if (deleteAfterVerifiedAck) {
            val toDelete = current.segments.filter { it.id in segmentIds && !it.pinned }
            toDelete.forEach { resolveSegmentFile(it).delete() }
            val deletedIds = toDelete.map { it.id }.toSet()
            persistLocked(
                current.copy(
                    segments = current.segments.filterNot { it.id in deletedIds },
                    updatedAtEpochMs = System.currentTimeMillis()
                )
            )
        } else {
            val updated = current.segments.map {
                if (it.id in segmentIds) it.copy(exportedCount = it.exportedCount + 1) else it
            }
            persistLocked(current.copy(segments = updated, updatedAtEpochMs = System.currentTimeMillis()))
        }
        runEvictionLocked(_snapshot.value)
    }

    fun runEvictionAndPublish() = synchronized(lock) {
        runEvictionLocked(_snapshot.value)
    }

    fun getCurrentBatteryPercent(): Int {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        return if (level >= 0 && scale > 0) (level * 100) / scale else 100
    }

    fun getFreeStorageBytes(): Long {
        val stat = StatFs(context.filesDir.absolutePath)
        return stat.availableBytes
    }

    private fun runEvictionLocked(base: WatchIndexSnapshot) {
        val maxStorageBytes = when (retentionDays) {
            RetentionDays.ONE_DAY -> 900L * 1024L * 1024L      // 900 MB
            RetentionDays.THREE_DAYS -> 2_600L * 1024L * 1024L // 2.6 GB
            RetentionDays.SEVEN_DAYS -> 5_500L * 1024L * 1024L // 5.5 GB
        }
        val plan = planner.planEvictions(
            segments = base.segments,
            nowEpochMs = System.currentTimeMillis(),
            retentionDays = retentionDays,
            maxStorageBytes = maxStorageBytes,
            freeStorageBytes = getFreeStorageBytes(),
            activeTransferSegmentIds = activeTransferLocks.toSet()
        )
        if (plan.segmentsToDelete.isNotEmpty()) {
            val deleteIds = plan.segmentsToDelete.map { it.id }.toSet()
            plan.segmentsToDelete.forEach { resolveSegmentFile(it).delete() }
            val updated = base.copy(
                segments = base.segments.filterNot { it.id in deleteIds },
                updatedAtEpochMs = System.currentTimeMillis()
            )
            persistLocked(updated)
        } else {
            publishLocked(base)
        }
    }

    private fun publish() = synchronized(lock) { publishLocked(_snapshot.value) }

    private fun publishLocked(base: WatchIndexSnapshot) {
        val enriched = base.copy(
            batteryPercent = getCurrentBatteryPercent(),
            freeStorageBytes = getFreeStorageBytes(),
            usedByAppBytes = base.segments.sumOf { it.sizeBytes },
            retentionDays = retentionDays.days,
            batteryGuardPercent = batteryGuardPercent,
            qualityPreset = qualityPreset,
            updatedAtEpochMs = System.currentTimeMillis()
        )
        _snapshot.value = enriched
    }

    private fun persistLocked(snapshot: WatchIndexSnapshot) {
        val enriched = snapshot.copy(
            batteryPercent = getCurrentBatteryPercent(),
            freeStorageBytes = getFreeStorageBytes(),
            usedByAppBytes = snapshot.segments.sumOf { it.sizeBytes },
            retentionDays = retentionDays.days,
            batteryGuardPercent = batteryGuardPercent,
            qualityPreset = qualityPreset
        )
        val tmp = File(context.filesDir, "index_v1.json.tmp")
        tmp.writeText(DataLayerProtocol.json.encodeToString(enriched))
        if (!tmp.renameTo(indexFile)) {
            indexFile.writeText(DataLayerProtocol.json.encodeToString(enriched))
            tmp.delete()
        }
        _snapshot.value = enriched
    }

    private fun loadOrEmpty(): WatchIndexSnapshot {
        return runCatching {
            if (indexFile.exists()) {
                DataLayerProtocol.json.decodeFromString<WatchIndexSnapshot>(indexFile.readText())
            } else {
                emptySnapshot()
            }
        }.getOrElse { emptySnapshot() }
    }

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
}
