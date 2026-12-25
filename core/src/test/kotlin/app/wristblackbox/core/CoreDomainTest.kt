package app.wristblackbox.core

import app.wristblackbox.core.billing.EntitlementManager
import app.wristblackbox.core.model.AudioQualityPreset
import app.wristblackbox.core.model.AudioSegment
import app.wristblackbox.core.model.EntitlementState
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
    fun ringBufferEvictsOldestUnpinnedAndProtectsPinnedLockedAndProtected() {
        val now = 100L * hourMs
        val segments = listOf(
            seg("old_pinned", now - 40 * hourMs, now - 39 * hourMs, pinned = true),
            seg("old_locked", now - 38 * hourMs, now - 37 * hourMs, pinned = false),
            seg("old_bookmarked", now - 37 * hourMs, now - 36 * hourMs, pinned = false),
            seg("old_free", now - 36 * hourMs, now - 35 * hourMs, pinned = false),
            seg("recent", now - 2 * hourMs, now - 1 * hourMs, pinned = false)
        )

        val plan = RingBufferPlanner().planEvictions(
            segments = segments,
            nowEpochMs = now,
            retentionDays = RetentionDays.ONE_DAY,
            maxStorageBytes = 500L * mb,
            freeStorageBytes = 2000L * mb,
            activeTransferSegmentIds = setOf("old_locked"),
            protectedSegmentIds = setOf("old_bookmarked")
        )

        assertEquals(listOf("old_free"), plan.segmentsToDelete.map { it.id })
        assertEquals(10L * mb, plan.bytesToReclaim)
        assertEquals("EXPIRED_RETENTION_1D", plan.reasonsBySegmentId["old_free"])
    }

    @Test
    fun ringBufferHandlesEmptySegmentsSafely() {
        val plan = RingBufferPlanner().planEvictions(
            segments = emptyList(),
            nowEpochMs = 100L * hourMs,
            retentionDays = RetentionDays.ONE_DAY,
            maxStorageBytes = 100L * mb,
            freeStorageBytes = 500L * mb
        )
        assertTrue(plan.segmentsToDelete.isEmpty())
        assertEquals(0L, plan.bytesToReclaim)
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
        assertEquals(2L * minMs, plan.slices[0].sliceDurationMs)
        assertEquals(5L * minMs, plan.slices[1].sliceDurationMs)
        assertEquals(2L * minMs, plan.slices[2].sliceDurationMs)
        assertEquals(9L * minMs, plan.totalAudioDurationMs)
        assertTrue(plan.hasGaps)
        assertEquals(1, plan.missingIntervals.size)
        assertEquals(base + 10 * minMs until base + 12 * minMs, plan.missingIntervals.first())
    }

    @Test
    fun timeRangeSlicerReportsEntireWindowMissingWhenNoOverlap() {
        val plan = TimeRangeSlicer().buildSlicePlan(
            segments = listOf(seg("s1", 0L, 5 * minMs)),
            requestedStartEpochMs = 10 * minMs,
            requestedEndEpochMs = 20 * minMs
        )
        assertTrue(plan.slices.isEmpty())
        assertTrue(plan.hasGaps)
        assertNull(plan.actualStartEpochMs)
        assertEquals(10 * minMs until 20 * minMs, plan.missingIntervals.single())
    }

    @Test(expected = IllegalArgumentException::class)
    fun timeRangeSlicerRejectsInvertedRange() {
        TimeRangeSlicer().buildSlicePlan(
            segments = emptyList(),
            requestedStartEpochMs = 1000L,
            requestedEndEpochMs = 500L
        )
    }

    @Test
    fun transferStateMachineBlocksDeletionOnChecksumOrSizeMismatchAndSupportsRetry() {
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

        val badHashAck = TransferAck(
            requestId = "req-1",
            status = TransferAckStatus.VERIFIED_OK,
            receivedSha256Hex = "bbbb",
            receivedBytes = 1024L
        )
        assertFalse(sm.handleAck(badHashAck, deleteSourceRequested = true))
        assertTrue(sm.state is TransferState.Failed)
        assertTrue(sm.lockedSegmentIds().isEmpty())

        // Retry with same segments succeeds only on matching size + hash
        sm.startPreparing("req-1-retry", listOf("s1", "s2"))
        sm.startStreaming(manifest.copy(requestId = "req-1-retry"))
        sm.markSentAwaitingAck()
        val badSizeAck = TransferAck(
            requestId = "req-1-retry",
            status = TransferAckStatus.VERIFIED_OK,
            receivedSha256Hex = "aaaa",
            receivedBytes = 512L
        )
        assertFalse(sm.handleAck(badSizeAck, deleteSourceRequested = true))
        assertTrue(sm.state is TransferState.Failed)
    }

    @Test
    fun transferStateMachineIgnoresMismatchedRequestIdAck() {
        val sm = TransferStateMachine()
        val manifest = TransferManifest(
            requestId = "req-a",
            startEpochMs = 0L,
            endEpochMs = 1000L,
            actualStartEpochMs = 0L,
            actualEndEpochMs = 1000L,
            sizeBytes = 2048L,
            sha256Hex = "deadbeef",
            sourceSegmentIds = listOf("s1")
        )
        sm.startPreparing("req-a", listOf("s1"))
        sm.startStreaming(manifest)
        sm.markSentAwaitingAck()

        val wrongAck = TransferAck(
            requestId = "req-OTHER",
            status = TransferAckStatus.VERIFIED_OK,
            receivedSha256Hex = "deadbeef",
            receivedBytes = 2048L
        )
        assertFalse(sm.handleAck(wrongAck, deleteSourceRequested = true))
        assertTrue(sm.state is TransferState.AwaitingAck)
        assertEquals(setOf("s1"), sm.lockedSegmentIds())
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
        assertFalse(EntitlementManager.canConfigureBatteryGuard(free))
        assertTrue(EntitlementManager.canConfigureBatteryGuard(pro))

        assertTrue(EntitlementManager.canAddBookmark(4, free))
        assertFalse(EntitlementManager.canAddBookmark(5, free))
        assertTrue(EntitlementManager.canAddBookmark(99, pro))
    }

    @Test
    fun settingsPayloadRoundTripsViaKotlinxSerialization() {
        val payload = SettingsUpdatePayload(
            retentionDays = 7,
            batteryGuardPercent = 20,
            qualityPreset = AudioQualityPreset.HIGH_96K
        )
        val encoded = DataLayerProtocol.json.encodeToString(payload)
        val decoded = DataLayerProtocol.json.decodeFromString<SettingsUpdatePayload>(encoded)
        assertEquals(payload, decoded)
    }

    @Test
    fun sha256AndStorageEstimatesMatchExpected() {
        assertEquals(
            "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824",
            Sha256.hashBytes("hello".toByteArray())
        )
        val dailyMiB = AudioQualityPreset.STANDARD_64K.estimatedMbPer24h
        assertTrue(dailyMiB in 655.0..665.0)
    }
}
