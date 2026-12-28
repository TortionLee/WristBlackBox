package app.wristblackbox.core

import app.wristblackbox.core.billing.EntitlementManager
import app.wristblackbox.core.event.EventDetector
import app.wristblackbox.core.event.EventDetectorAction
import app.wristblackbox.core.event.PreRollBuffer
import app.wristblackbox.core.model.AudioQualityPreset
import app.wristblackbox.core.model.AudioSegment
import app.wristblackbox.core.model.EntitlementState
import app.wristblackbox.core.model.EventSensitivity
import app.wristblackbox.core.model.ExportErrorPayload
import app.wristblackbox.core.model.GapReason
import app.wristblackbox.core.model.RecordingGap
import app.wristblackbox.core.model.RecordingMode
import app.wristblackbox.core.model.RetentionDays
import app.wristblackbox.core.model.SettingsUpdatePayload
import app.wristblackbox.core.model.TransferAck
import app.wristblackbox.core.model.TransferAckStatus
import app.wristblackbox.core.model.TransferManifest
import app.wristblackbox.core.protocol.DataLayerProtocol
import app.wristblackbox.core.slicing.TimeRangeSlicer
import app.wristblackbox.core.storage.RingBufferPlanner
import app.wristblackbox.core.transfer.TransferState
import app.wristblackbox.core.transfer.TransferStateMachine
import app.wristblackbox.core.util.Sha256
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreDomainTest {

    private val hourMs = 3_600_000L
    private val mb = 1024L * 1024L

    private fun seg(id: String, start: Long, end: Long, sizeMb: Long, pinned: Boolean = false) =
        AudioSegment(
            id = id,
            fileName = "$id.m4a",
            startEpochMs = start,
            endEpochMs = end,
            sizeBytes = sizeMb * mb,
            sha256Hex = "abc",
            bitrateBps = 64_000,
            sampleRateHz = 24_000,
            pinned = pinned
        )

    @Test
    fun ringBufferNeverEvictsPinnedOrLockedOrProtectedSegments() {
        val now = 100 * hourMs
        val segments = listOf(
            seg("old_pinned", now - 40 * hourMs, now - 39 * hourMs, 100, pinned = true),
            seg("old_locked", now - 38 * hourMs, now - 37 * hourMs, 100),
            seg("old_bookmarked", now - 37 * hourMs, now - 36 * hourMs, 100),
            seg("old_free", now - 36 * hourMs, now - 35 * hourMs, 100),
            seg("recent_free", now - 2 * hourMs, now - 1 * hourMs, 100)
        )
        val plan = RingBufferPlanner().planEvictions(
            segments = segments,
            nowEpochMs = now,
            retentionDays = RetentionDays.ONE_DAY,
            maxStorageBytes = 900 * mb,
            freeStorageBytes = 10_000 * mb,
            activeTransferSegmentIds = setOf("old_locked"),
            protectedSegmentIds = setOf("old_bookmarked")
        )
        assertEquals(listOf("old_free"), plan.segmentsToDelete.map { it.id })
    }

    @Test
    fun ringBufferHandlesEmptySegmentsSafely() {
        val plan = RingBufferPlanner().planEvictions(
            segments = emptyList(),
            nowEpochMs = 10 * hourMs,
            retentionDays = RetentionDays.ONE_DAY,
            maxStorageBytes = 500 * mb,
            freeStorageBytes = 200 * mb,
            activeTransferSegmentIds = emptySet()
        )
        assertTrue(plan.segmentsToDelete.isEmpty())
    }

    @Test
    fun timeRangeSlicerComputesExactOffsetsAcrossMultipleSegments() {
        val segments = listOf(
            seg("s1", 0L, 300_000L, 2),
            seg("s2", 300_000L, 600_000L, 2),
            seg("s3", 600_000L, 900_000L, 2)
        )
        val plan = TimeRangeSlicer().buildSlicePlan(segments, 120_000L, 700_000L)
        assertEquals(3, plan.slices.size)
        assertEquals(120_000L, plan.slices[0].offsetStartMs)
        assertEquals(300_000L, plan.slices[0].offsetEndMs)
        assertEquals(0L, plan.slices[1].offsetStartMs)
        assertEquals(300_000L, plan.slices[1].offsetEndMs)
        assertEquals(0L, plan.slices[2].offsetStartMs)
        assertEquals(100_000L, plan.slices[2].offsetEndMs)
        assertEquals(580_000L, plan.totalAudioDurationMs)
    }

    @Test
    fun timeRangeSlicerReturnsEmptyWhenNoOverlap() {
        val segments = listOf(seg("s1", 0L, 300_000L, 2))
        val plan = TimeRangeSlicer().buildSlicePlan(segments, 400_000L, 500_000L)
        assertTrue(plan.slices.isEmpty())
        assertEquals(0L, plan.totalAudioDurationMs)
    }

    @Test(expected = IllegalArgumentException::class)
    fun timeRangeSlicerRejectsInvertedRange() {
        TimeRangeSlicer().buildSlicePlan(emptyList(), 500L, 100L)
    }

    @Test
    fun transferStateMachineBlocksDeletionOnChecksumOrSizeMismatch() {
        val sm = TransferStateMachine()
        sm.startPreparing("req-1", listOf("s1", "s2"))
        assertEquals(setOf("s1", "s2"), sm.lockedSegmentIds())

        val manifest = TransferManifest(
            requestId = "req-1",
            startEpochMs = 0L,
            endEpochMs = 1000L,
            actualStartEpochMs = 0L,
            actualEndEpochMs = 1000L,
            sizeBytes = 2048L,
            sha256Hex = "aabbcc",
            sourceSegmentIds = listOf("s1", "s2")
        )
        sm.startStreaming(manifest)
        sm.markSentAwaitingAck()

        val verified = sm.handleAck(
            TransferAck("req-1", TransferAckStatus.VERIFIED_OK, "badhash", 2048L),
            deleteSourceRequested = true
        )
        assertFalse(verified)
        assertTrue(sm.state is TransferState.Failed)
    }

    @Test
    fun transferStateMachineAllowsDeletionOnlyAfterExactVerifiedAck() {
        val sm = TransferStateMachine()
        sm.startPreparing("req-2", listOf("s1"))
        val manifest = TransferManifest(
            requestId = "req-2",
            startEpochMs = 0L,
            endEpochMs = 1000L,
            actualStartEpochMs = 0L,
            actualEndEpochMs = 1000L,
            sizeBytes = 1024L,
            sha256Hex = "DEADbeef",
            sourceSegmentIds = listOf("s1")
        )
        sm.startStreaming(manifest)
        sm.markSentAwaitingAck()

        val verified = sm.handleAck(
            TransferAck("req-2", TransferAckStatus.VERIFIED_OK, "deadbeef", 1024L),
            deleteSourceRequested = true
        )
        assertTrue(verified)
        val completed = sm.state as TransferState.Completed
        assertTrue(completed.canDeleteSource)
    }

    @Test
    fun entitlementGatesFreeVsProCorrectly() {
        val free = EntitlementState(isProUnlocked = false)
        val pro = EntitlementState(isProUnlocked = true)

        assertTrue(EntitlementManager.canUseRetention(RetentionDays.ONE_DAY, free))
        assertFalse(EntitlementManager.canUseRetention(RetentionDays.SEVEN_DAYS, free))
        assertTrue(EntitlementManager.canUseRetention(RetentionDays.SEVEN_DAYS, pro))
        assertTrue(EntitlementManager.canExportDuration(20 * 60_000L, free))
        assertTrue(EntitlementManager.canExportDuration(30 * 60_000L, free))
        assertFalse(EntitlementManager.canExportDuration(35 * 60_000L, free))
        assertTrue(EntitlementManager.canExportDuration(35 * 60_000L, pro))
        assertFalse(EntitlementManager.canPinSegments(free))
        assertTrue(EntitlementManager.canPinSegments(pro))
        assertFalse(EntitlementManager.canConfigureBatteryGuard(free))
        assertTrue(EntitlementManager.canConfigureBatteryGuard(pro))
    }

    @Test
    fun preRollBufferWrapsAroundInChronologicalOrder() {
        val buf = PreRollBuffer(sampleRateHz = 4, durationSeconds = 1)
        buf.write(shortArrayOf(1, 2, 3))
        buf.write(shortArrayOf(4, 5, 6))
        assertEquals(4, buf.size())
        assertArrayEquals(shortArrayOf(3, 4, 5, 6), buf.snapshot())
    }

    @Test
    fun eventDetectorDebounceAnd60sHangoverAnd60mSplittingWork() {
        val detector = EventDetector(
            sensitivity = EventSensitivity.MEDIUM,
            triggerDebounceMs = 500L,
            quietHangoverMs = 60_000L,
            maxPartDurationMs = 60L * 60_000L
        )
        val loud = ShortArray(160) { 10_000 } // ~ -10.3 dBFS
        val quiet = ShortArray(160) { 0 }     // -96 dBFS

        // Debounce uses leaky accumulator: brief quiet syllable dip does not reset progress to zero
        assertEquals(EventDetectorAction.None, detector.processFrame(loud, nowEpochMs = 1_000L)) // +100ms = 100
        assertEquals(EventDetectorAction.None, detector.processFrame(loud, nowEpochMs = 1_200L)) // +200ms = 300
        assertEquals(EventDetectorAction.None, detector.processFrame(quiet, nowEpochMs = 1_300L)) // -50ms = 250
        val started = detector.processFrame(loud, nowEpochMs = 1_550L) as EventDetectorAction.StartEvent // +250ms -> trigger
        assertEquals(1, started.eventNumber)
        assertEquals(1, started.partIndex)

        // Sound at 59s keeps event open
        assertEquals(EventDetectorAction.None, detector.processFrame(quiet, nowEpochMs = 60_550L))
        assertEquals(EventDetectorAction.None, detector.processFrame(loud, nowEpochMs = 60_551L))

        // 3.5 hours continuous loud audio -> splits into 4 parts (1-1, 1-2, 1-3, 1-4)
        val s2 = detector.processFrame(loud, nowEpochMs = 1_550L + 60L * 60_000L) as EventDetectorAction.SplitNextPart
        assertEquals(2, s2.nextPartIndex)
        val s3 = detector.processFrame(loud, nowEpochMs = 1_550L + 120L * 60_000L) as EventDetectorAction.SplitNextPart
        assertEquals(3, s3.nextPartIndex)
        val s4 = detector.processFrame(loud, nowEpochMs = 1_550L + 180L * 60_000L) as EventDetectorAction.SplitNextPart
        assertEquals(4, s4.nextPartIndex)

        // Silence for full 60s closes event
        val closed = detector.processFrame(quiet, nowEpochMs = 1_550L + 180L * 60_000L + 60_000L) as EventDetectorAction.CloseEvent
        assertEquals(4, closed.lastPartIndex)
        assertFalse(detector.isEventActive)

        // Display labels
        assertEquals("이벤트 1", EventDetector.formatEventLabel(1, 1, 1))
        assertEquals("이벤트 1-2", EventDetector.formatEventLabel(1, 2, 4))
    }

    @Test
    fun settingsUpdatePayloadAndSilenceGapRoundTripJson() {
        val payload = SettingsUpdatePayload(
            retentionDays = 3,
            batteryGuardPercent = 20,
            qualityPreset = AudioQualityPreset.HIGH_96K,
            recordingMode = RecordingMode.EVENT_TRIGGERED,
            eventSensitivity = EventSensitivity.HIGH,
            preRollSeconds = 15,
            quietHangoverSeconds = 60,
            maxEventPartMinutes = 60
        )
        val encoded = DataLayerProtocol.json.encodeToString(payload)
        val decoded = DataLayerProtocol.json.decodeFromString<SettingsUpdatePayload>(encoded)
        assertEquals(payload, decoded)

        val gap = RecordingGap("g1", 0L, 60_000L, GapReason.SILENCE_SKIPPED)
        val gapJson = DataLayerProtocol.json.encodeToString(gap)
        assertEquals(GapReason.SILENCE_SKIPPED, DataLayerProtocol.json.decodeFromString<RecordingGap>(gapJson).reason)
    }

    @Test
    fun sha256AndStorageEstimateMatchExpectedValues() {
        val expected = "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824"
        assertEquals(expected, Sha256.hashBytes("hello".toByteArray()))
        assertEquals(659.179, AudioQualityPreset.STANDARD_64K.estimatedMbPer24h, 0.01)
    }

    @Test
    fun eventDetectorResetDebouncePreventsFalseTriggerAfterPause() {
        val detector = EventDetector(
            sensitivity = EventSensitivity.MEDIUM,
            triggerDebounceMs = 300L
        )
        val loud = ShortArray(160) { 10_000 }
        // Feed initial loud frame, then pause for 10 seconds
        assertEquals(EventDetectorAction.None, detector.processFrame(loud, nowEpochMs = 1_000L))
        detector.resetDebounce()
        // First loud frame after resume must NOT falsely trigger via stale frameDeltaMs
        assertEquals(EventDetectorAction.None, detector.processFrame(loud, nowEpochMs = 11_000L))
    }

    @Test
    fun exportErrorPayloadRoundTripsJson() {
        val payload = ExportErrorPayload(requestId = "req-99", message = "전송 실패")
        val encoded = DataLayerProtocol.json.encodeToString(payload)
        val decoded = DataLayerProtocol.json.decodeFromString<ExportErrorPayload>(encoded)
        assertEquals(payload, decoded)
    }
}
