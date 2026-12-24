package app.wristblackbox.core.slicing

import app.wristblackbox.core.model.AudioSegment

data class SegmentSlice(
    val segment: AudioSegment,
    val offsetStartMs: Long,
    val offsetEndMs: Long
) {
    val sliceDurationMs: Long get() = (offsetEndMs - offsetStartMs).coerceAtLeast(0L)
}

data class SlicePlan(
    val requestedStartEpochMs: Long,
    val requestedEndEpochMs: Long,
    val slices: List<SegmentSlice>,
    val missingIntervals: List<LongRange>
) {
    val totalAudioDurationMs: Long get() = slices.sumOf { it.sliceDurationMs }
    val hasGaps: Boolean get() = missingIntervals.isNotEmpty()
    val actualStartEpochMs: Long?
        get() = slices.firstOrNull()?.let { it.segment.startEpochMs + it.offsetStartMs }
    val actualEndEpochMs: Long?
        get() = slices.lastOrNull()?.let { it.segment.startEpochMs + it.offsetEndMs }
}

/**
 * Computes exact per-segment trim offsets across multiple segment boundaries,
 * explicitly reporting any missing intervals (gaps) rather than silently hiding them.
 */
class TimeRangeSlicer {

    fun buildSlicePlan(
        segments: List<AudioSegment>,
        requestedStartEpochMs: Long,
        requestedEndEpochMs: Long
    ): SlicePlan {
        require(requestedEndEpochMs > requestedStartEpochMs) {
            "requestedEndEpochMs must be strictly greater than requestedStartEpochMs"
        }

        val overlapping = segments
            .filter { it.endEpochMs > requestedStartEpochMs && it.startEpochMs < requestedEndEpochMs }
            .sortedBy { it.startEpochMs }

        val slices = mutableListOf<SegmentSlice>()
        val missingIntervals = mutableListOf<LongRange>()
        var cursor = requestedStartEpochMs

        for (seg in overlapping) {
            val effectiveStart = maxOf(seg.startEpochMs, requestedStartEpochMs)
            val effectiveEnd = minOf(seg.endEpochMs, requestedEndEpochMs)

            if (effectiveStart > cursor) {
                missingIntervals.add(cursor until effectiveStart)
            }

            if (effectiveEnd > effectiveStart) {
                slices.add(
                    SegmentSlice(
                        segment = seg,
                        offsetStartMs = effectiveStart - seg.startEpochMs,
                        offsetEndMs = effectiveEnd - seg.startEpochMs
                    )
                )
                cursor = maxOf(cursor, effectiveEnd)
            }
        }

        if (cursor < requestedEndEpochMs) {
            missingIntervals.add(cursor until requestedEndEpochMs)
        }

        return SlicePlan(
            requestedStartEpochMs = requestedStartEpochMs,
            requestedEndEpochMs = requestedEndEpochMs,
            slices = slices,
            missingIntervals = missingIntervals
        )
    }
}
