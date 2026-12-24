package app.wristblackbox.core

import app.wristblackbox.core.billing.EntitlementManager
import app.wristblackbox.core.model.AudioQualityPreset
import app.wristblackbox.core.model.AudioSegment
import app.wristblackbox.core.model.EntitlementState
import app.wristblackbox.core.model.RetentionDays
import app.wristblackbox.core.model.TransferAck
import app.wristblackbox.core.model.TransferAckStatus
import app.wristblackbox.core.model.TransferManifest
import app.wristblackbox.core.slicing.TimeRangeSlicer
import app.wristblackbox.core.storage.RingBufferPlanner
import app.wristblackbox.core.transfer.TransferState
import app.wristblackbox.core.transfer.TransferStateMachine
import app.wristblackbox.core.util.Sha256
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreDomainTest {

    private val hourMs = 60L * 60L * 1000L
    private val minMs = 60L * 1000L
    private val mb = 1024L * 1024L

    private fun seg(
        id: String,
        startMs: Long,
        endMs: Long,
        sizeBytes: Long = 10L * mb,
        pinned: Boolean = false
    ) = AudioSegment(
        id = id,
        fileName = "$id.m4a",
        startEpochMs = startMs,
        endEpochMs = endMs,
        sizeBytes = sizeBytes,
        sha256Hex = "abc123",
        bitrateBps = 64_000,
        sampleRateHz = 24_000,
        pinned = pinned
    )

    @Test
    fun ringBufferEvictsOldestUnpinnedAndProtectsPinnedAndLocked() {
        val now = 100L * hourMs
        val segments = listOf(
            seg("old_pinned", now - 40 * hourMs, now - 39 * hourMs, pinned = true),
            seg("old_locked", now - 38 * hourMs, now - 37 * hourMs, pinned = false),
            seg("old_free", now - 36 * hourMs, now - 35 * hourMs, pinned = false),
            seg("recent", now - 2 * hourMs, now - 1 * hourMs, pinned = false)
        )

        val plan = RingBufferPlanner().planEvictions(
            segments = segments,
            nowEpochMs = now,
            retentionDays = RetentionDays.ONE_DAY,
            maxStorageBytes = 500L * mb,
            freeStorageBytes = 2000L * mb,
            activeTransferSegmentIds = setOf("old_locked")
        )

        assertEquals(listOf("old_free"), plan.segmentsToDelete.map { it.id })
        assertEquals(10L * mb, plan.bytesToReclaim)
    }

    @Test
    fun ringBufferEnforcesStorageCapAndFreeSpaceReserve() {
        val now = 10L * hourMs
        val segments = listOf(
            seg("s1", now - 5 * hourMs, now - 4 * hourMs, sizeBytes = 100L * mb),
            seg("s2", now - 4 * hourMs, now - 3 * hourMs, sizeBytes = 100L * mb),
            seg("s3", now - 3 * hourMs, now - 2 * hourMs, sizeBytes = 100L * mb)
        )

        val plan = RingBufferPlanner().planEvictions(
            segments = segments,
            nowEpochMs = now,
            retentionDays = RetentionDays.SEVEN_DAYS,
            maxStorageBytes = 150L * mb,
            freeStorageBytes = 500L * mb,
            minReserveFreeBytes = 300L * mb
        )

        assertEquals(listOf("s1", "s2"), plan.segmentsToDelete.map { it.id })
    }

    @Test
    fun timeRangeSlicerHandlesCrossSegmentAndGaps() {
        val base = 0L
        val segments = listOf(
            seg("s1", base + 0 * minMs, base + 5 * minMs),
            seg("s2", base + 5 * minMs, base + 10 * minMs),
            // Gap from 10 to 12 minutes
            seg("s3", base + 12 * minMs, base + 17 * minMs)
        )

        val plan = TimeRangeSlicer().buildSlicePlan(
            segments = segments,
            requestedStartEpochMs = base + 3 * minMs,
            requestedEndEpochMs = base + 14 * minMs
        )

        assertEquals(3, plan.slices.size)
        assertEquals(2L * minMs, plan.slices[0].sliceDurationMs) // 3..5
        assertEquals(5L * minMs, plan.slices[1].sliceDurationMs) // 5..10
        assertEquals(2L * minMs, plan.slices[2].sliceDurationMs) // 12..14
        assertEquals(9L * minMs, plan.totalAudioDurationMs)
        assertTrue(plan.hasGaps)
        assertEquals(1, plan.missingIntervals.size)
        assertEquals(base + 10 * minMs until base + 12 * minMs, plan.missingIntervals.first())
    }

    @Test
    fun transferStateMachineBlocksDeletionOnChecksumMismatch() {
        val sm = TransferStateMachine()
        val manifest = TransferManifest(
            requestId = "req-1",
            startEpochMs = 0L,
            endEpochMs = 1000L,
            actualStartEpochMs = 0L,
            actualEndEpochMs = 1000L,
            sizeBytes = 1024L,
            sha256Hex = "aaaa",
            sourceSegmentIds = listOf("s1", "s2")
        )

        sm.startPreparing("req-1", listOf("s1", "s2"))
        assertEquals(setOf("s1", "s2"), sm.lockedSegmentIds())
        sm.startStreaming(manifest)
        sm.markSentAwaitingAck()

        val badAck = TransferAck(
            requestId = "req-1",
            status = TransferAckStatus.VERIFIED_OK,
            receivedSha256Hex = "bbbb", // Mismatch!
            receivedBytes = 1024L
        )
        assertFalse(sm.handleAck(badAck, deleteSourceRequested = true))
        assertTrue(sm.state is TransferState.Failed)
    }

    @Test
    fun transferStateMachineAllowsDeleteOnlyAfterVerifiedAck() {
        val sm = TransferStateMachine()
        val manifest = TransferManifest(
            requestId = "req-2",
            startEpochMs = 0L,
            endEpochMs = 1000L,
            actualStartEpochMs = 0L,
            actualEndEpochMs = 1000L,
            sizeBytes = 2048L,
            sha256Hex = "deadbeef",
            sourceSegmentIds = listOf("s1")
        )

        sm.startPreparing("req-2", listOf("s1"))
        sm.startStreaming(manifest)
        sm.markSentAwaitingAck()

        val okAck = TransferAck(
            requestId = "req-2",
            status = TransferAckStatus.VERIFIED_OK,
            receivedSha256Hex = "DEADBEEF",
            receivedBytes = 2048L
        )
        assertTrue(sm.handleAck(okAck, deleteSourceRequested = true))
        val completed = sm.state as TransferState.Completed
        assertTrue(completed.canDeleteSource)
        assertTrue(sm.lockedSegmentIds().isEmpty())
    }

    @Test
    fun entitlementGatesFreeVsProCorrectly() {
        val free = EntitlementState(isProUnlocked = false)
        val pro = EntitlementState(isProUnlocked = true)

        assertTrue(EntitlementManager.canUseRetention(RetentionDays.ONE_DAY, free))
        assertFalse(EntitlementManager.canUseRetention(RetentionDays.THREE_DAYS, free))
        assertFalse(EntitlementManager.canUseRetention(RetentionDays.SEVEN_DAYS, free))
        assertTrue(EntitlementManager.canUseRetention(RetentionDays.SEVEN_DAYS, pro))

        assertTrue(EntitlementManager.canExportDuration(15 * minMs, free))
        assertFalse(EntitlementManager.canExportDuration(16 * minMs, free))
        assertTrue(EntitlementManager.canExportDuration(120 * minMs, pro))

        assertFalse(EntitlementManager.canPinSegments(free))
        assertTrue(EntitlementManager.canPinSegments(pro))
    }

    @Test
    fun sha256AndStorageEstimatesMatchExpected() {
        assertEquals(
            "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824",
            Sha256.hashBytes("hello".toByteArray())
        )
        // 64 kbps mono -> 691,200,000 bytes/24h -> ~659.18 MiB
        val dailyMiB = AudioQualityPreset.STANDARD_64K.estimatedMbPer24h
        assertTrue(dailyMiB in 655.0..665.0)
    }
}
