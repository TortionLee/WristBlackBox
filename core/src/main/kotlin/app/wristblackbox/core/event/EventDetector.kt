package app.wristblackbox.core.event

import app.wristblackbox.core.model.EventSensitivity
import java.util.UUID
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Fixed-size circular PCM buffer (default: 15s at 16 kHz mono = 240,000 samples ≈ 480 KB).
 * Always yields samples in exact chronological (oldest → newest) order on wrap-around.
 */
class PreRollBuffer(
    val sampleRateHz: Int = DEFAULT_SAMPLE_RATE_HZ,
    val durationSeconds: Int = DEFAULT_PRE_ROLL_SECONDS
) {
    val capacity: Int = sampleRateHz * durationSeconds
    private val ring = ShortArray(capacity)
    private var writePos = 0
    private var filledCount = 0

    @Synchronized
    fun write(samples: ShortArray, count: Int = samples.size) {
        val n = count.coerceIn(0, samples.size)
        for (i in 0 until n) {
            ring[writePos] = samples[i]
            writePos = (writePos + 1) % capacity
            if (filledCount < capacity) filledCount += 1
        }
    }

    @Synchronized
    fun snapshot(): ShortArray {
        val out = ShortArray(filledCount)
        if (filledCount == 0) return out
        val start = if (filledCount < capacity) 0 else writePos
        val firstChunk = minOf(filledCount, capacity - start)
        System.arraycopy(ring, start, out, 0, firstChunk)
        val remaining = filledCount - firstChunk
        if (remaining > 0) {
            System.arraycopy(ring, 0, out, firstChunk, remaining)
        }
        return out
    }

    @Synchronized
    fun clear() {
        writePos = 0
        filledCount = 0
    }

    @Synchronized
    fun size(): Int = filledCount

    companion object {
        const val DEFAULT_SAMPLE_RATE_HZ = 16_000
        const val DEFAULT_PRE_ROLL_SECONDS = 15
    }
}

sealed interface EventDetectorAction {
    data object None : EventDetectorAction
    data class StartEvent(
        val eventId: String,
        val eventNumber: Int,
        val partIndex: Int
    ) : EventDetectorAction

    data class SplitNextPart(
        val eventId: String,
        val eventNumber: Int,
        val previousPartIndex: Int,
        val nextPartIndex: Int
    ) : EventDetectorAction

    data class CloseEvent(
        val eventId: String,
        val eventNumber: Int,
        val lastPartIndex: Int
    ) : EventDetectorAction
}

/**
 * Pure-Kotlin state machine for Smart Event-Triggered Recording:
 * - Trigger debounce (~500 ms consecutive energy above threshold).
 * - 60-second quiet hangover (never drops mid-conversation on short pauses).
 * - 60-minute auto-part splitting sharing the same eventId / eventNumber.
 */
class EventDetector(
    var sensitivity: EventSensitivity = EventSensitivity.MEDIUM,
    val triggerDebounceMs: Long = DEFAULT_TRIGGER_DEBOUNCE_MS,
    val quietHangoverMs: Long = DEFAULT_QUIET_HANGOVER_MS,
    val maxPartDurationMs: Long = DEFAULT_MAX_PART_DURATION_MS,
    initialNextEventNumber: Int = 1
) {
    var nextEventNumber: Int = initialNextEventNumber.coerceAtLeast(1)
        private set

    var activeEventId: String? = null
        private set
    var activeEventNumber: Int? = null
        private set
    var activePartIndex: Int = 0
        private set
    var activePartStartMs: Long = 0L
        private set

    private var accumulatedLoudMs: Long = 0L
    private var lastFrameEpochMs: Long? = null
    private var lastLoudMs: Long = 0L

    var lastDbfs: Double = -96.0
        private set

    val isEventActive: Boolean get() = activeEventId != null

    fun processFrame(samples: ShortArray, count: Int = samples.size, nowEpochMs: Long): EventDetectorAction {
        val dbfs = computeDbfs(samples, count)
        lastDbfs = dbfs
        val isLoud = dbfs >= sensitivity.thresholdDbfs
        val prevMs = lastFrameEpochMs
        val frameDeltaMs = if (prevMs != null && nowEpochMs > prevMs) {
            (nowEpochMs - prevMs).coerceAtMost(500L)
        } else {
            100L
        }
        lastFrameEpochMs = nowEpochMs

        if (!isEventActive) {
            if (isLoud) {
                accumulatedLoudMs = (accumulatedLoudMs + frameDeltaMs).coerceAtMost(triggerDebounceMs)
                if (accumulatedLoudMs >= triggerDebounceMs) {
                    val eventId = UUID.randomUUID().toString()
                    val eventNum = nextEventNumber
                    nextEventNumber += 1
                    activeEventId = eventId
                    activeEventNumber = eventNum
                    activePartIndex = 1
                    activePartStartMs = nowEpochMs
                    lastLoudMs = nowEpochMs
                    accumulatedLoudMs = 0L
                    return EventDetectorAction.StartEvent(eventId, eventNum, 1)
                }
            } else {
                // Leaky decay so a brief dip between syllables does not reset progress to zero
                accumulatedLoudMs = (accumulatedLoudMs - frameDeltaMs / 2L).coerceAtLeast(0L)
            }
            return EventDetectorAction.None
        }

        val eventId = activeEventId!!
        val eventNum = activeEventNumber!!

        if (isLoud) {
            lastLoudMs = nowEpochMs
        }

        // Check quiet hangover first
        if (nowEpochMs - lastLoudMs >= quietHangoverMs) {
            val closingPart = activePartIndex
            resetActive()
            return EventDetectorAction.CloseEvent(eventId, eventNum, closingPart)
        }

        // Check 60-minute part split
        if (nowEpochMs - activePartStartMs >= maxPartDurationMs) {
            val prevPart = activePartIndex
            val nextPart = prevPart + 1
            activePartIndex = nextPart
            activePartStartMs = nowEpochMs
            return EventDetectorAction.SplitNextPart(eventId, eventNum, prevPart, nextPart)
        }

        return EventDetectorAction.None
    }

    fun resetDebounce() {
        accumulatedLoudMs = 0L
        lastFrameEpochMs = null
    }

    fun forceClose(nowEpochMs: Long = System.currentTimeMillis()): EventDetectorAction.CloseEvent? {
        val eventId = activeEventId ?: return null
        val eventNum = activeEventNumber ?: return null
        val lastPart = activePartIndex
        resetActive()
        return EventDetectorAction.CloseEvent(eventId, eventNum, lastPart)
    }

    private fun resetActive() {
        activeEventId = null
        activeEventNumber = null
        activePartIndex = 0
        activePartStartMs = 0L
        accumulatedLoudMs = 0L
        lastFrameEpochMs = null
        lastLoudMs = 0L
    }

    companion object {
        const val DEFAULT_TRIGGER_DEBOUNCE_MS = 300L
        const val DEFAULT_QUIET_HANGOVER_MS = 60_000L // 1 minute quiet hangover
        const val DEFAULT_MAX_PART_DURATION_MS = 60L * 60_000L // 60 minutes per part

        fun computeDbfs(samples: ShortArray, count: Int = samples.size): Double {
            val n = count.coerceIn(0, samples.size)
            if (n == 0) return -96.0
            var sumSq = 0.0
            for (i in 0 until n) {
                val normalized = samples[i] / 32768.0
                sumSq += normalized * normalized
            }
            val rms = sqrt(sumSq / n)
            return if (rms <= 1e-6) -96.0 else (20.0 * log10(rms)).coerceIn(-96.0, 0.0)
        }

        fun formatEventLabel(eventNumber: Int, partIndex: Int? = null, totalParts: Int? = null): String {
            return if (partIndex != null && (totalParts == null || totalParts > 1)) {
                "이벤트 $eventNumber-$partIndex"
            } else {
                "이벤트 $eventNumber"
            }
        }
    }
}
