package app.wristblackbox.core.storage

import app.wristblackbox.core.model.AudioSegment
import app.wristblackbox.core.model.RetentionDays

data class EvictionPlan(
    val segmentsToDelete: List<AudioSegment>,
    val bytesToReclaim: Long,
    val reasonsBySegmentId: Map<String, String>
)

/**
 * Deterministic circular ring-buffer retention planner.
 * Guarantees:
 * 1) Pinned segments are NEVER automatically evicted.
 * 2) Segments locked by an in-flight export transfer are NEVER evicted until ACK completes.
 * 3) Explicitly protected segments (e.g., bookmarked or active recording) are skipped until unpinned.
 * 4) Oldest eligible segments are evicted first when age exceeds retention OR
 *    total storage exceeds maxStorageBytes (or watch free space drops below minReserveFreeBytes).
 */
class RingBufferPlanner {

    fun planEvictions(
        segments: List<AudioSegment>,
        nowEpochMs: Long,
        retentionDays: RetentionDays,
        maxStorageBytes: Long,
        freeStorageBytes: Long,
        minReserveFreeBytes: Long = 300L * 1024L * 1024L, // 300 MB safety cushion
        activeTransferSegmentIds: Set<String> = emptySet(),
        protectedSegmentIds: Set<String> = emptySet()
    ): EvictionPlan {
        val candidates = segments
            .filter {
                !it.pinned &&
                    it.id !in activeTransferSegmentIds &&
                    it.id !in protectedSegmentIds
            }
            .sortedBy { it.startEpochMs }

        val toDelete = mutableListOf<AudioSegment>()
        val reasons = mutableMapOf<String, String>()
        var currentUsedBytes = segments.sumOf { it.sizeBytes }
        var projectedFreeBytes = freeStorageBytes
        val cutoffEpochMs = nowEpochMs - retentionDays.retentionMillis

        // Pass 1: Evict expired segments past retention window
        for (segment in candidates) {
            if (segment.endEpochMs < cutoffEpochMs) {
                toDelete.add(segment)
                reasons[segment.id] = "EXPIRED_RETENTION_${retentionDays.days}D"
                currentUsedBytes -= segment.sizeBytes
                projectedFreeBytes += segment.sizeBytes
            }
        }

        val deletedIds = toDelete.map { it.id }.toMutableSet()

        // Pass 2: Enforce storage cap and device free-space safety reserve
        for (segment in candidates) {
            if (segment.id in deletedIds) continue
            val overCap = currentUsedBytes > maxStorageBytes
            val lowFreeSpace = projectedFreeBytes < minReserveFreeBytes
            if (!overCap && !lowFreeSpace) break

            toDelete.add(segment)
            deletedIds.add(segment.id)
            reasons[segment.id] = if (lowFreeSpace) "LOW_DEVICE_FREE_SPACE" else "MAX_STORAGE_CAP_REACHED"
            currentUsedBytes -= segment.sizeBytes
            projectedFreeBytes += segment.sizeBytes
        }

        return EvictionPlan(
            segmentsToDelete = toDelete,
            bytesToReclaim = toDelete.sumOf { it.sizeBytes },
            reasonsBySegmentId = reasons
        )
    }
}
