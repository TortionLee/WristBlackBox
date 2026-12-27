package app.wristblackbox.core.model

import kotlinx.serialization.Serializable

/**
 * Watch recording mode:
 * - CONTINUOUS: 5-minute rotating AAC-LC segments (100% continuous evidence mode).
 * - EVENT_TRIGGERED: 15s PCM pre-roll + RMS/dBFS trigger + 60s quiet hangover + 60m part split.
 */
@Serializable
enum class RecordingMode {
    CONTINUOUS,
    EVENT_TRIGGERED
}

/**
 * dBFS trigger threshold presets for smart event-triggered recording.
 */
@Serializable
enum class EventSensitivity(val thresholdDbfs: Double) {
    LOW(thresholdDbfs = -38.0),
    MEDIUM(thresholdDbfs = -46.0),
    HIGH(thresholdDbfs = -54.0)
}

/**
 * Encoding presets for standalone watch recording.
 * Default matches the master plan hypothesis: Mono AAC-LC 64 kbps (~659 MiB / 691 MB decimal per 24h).
 */
@Serializable
enum class AudioQualityPreset(
    val bitrateBps: Int,
    val sampleRateHz: Int,
    val labelKo: String,
    val labelEn: String
) {
    LOW_32K(bitrateBps = 32_000, sampleRateHz = 16_000, labelKo = "절약 (32kbps)", labelEn = "Saver (32kbps)"),
    STANDARD_64K(bitrateBps = 64_000, sampleRateHz = 24_000, labelKo = "표준 (64kbps)", labelEn = "Standard (64kbps)"),
    HIGH_96K(bitrateBps = 96_000, sampleRateHz = 44_100, labelKo = "고음질 (96kbps)", labelEn = "High (96kbps)");

    val bytesPerHour: Long
        get() = (bitrateBps.toLong() / 8L) * 3600L

    val estimatedMbPer24h: Double
        get() = (bytesPerHour * 24.0) / (1024.0 * 1024.0)
}

@Serializable
enum class RetentionDays(val days: Int, val requiresPro: Boolean) {
    ONE_DAY(days = 1, requiresPro = false),
    THREE_DAYS(days = 3, requiresPro = true),
    SEVEN_DAYS(days = 7, requiresPro = true);

    val retentionMillis: Long
        get() = days.toLong() * 24L * 60L * 60L * 1000L
}

@Serializable
enum class GapReason {
    PHONE_CALL_INTERRUPTION,
    PERMISSION_REVOKED,
    BATTERY_GUARD_STOPPED,
    STORAGE_LIMIT_EMERGENCY_STOP,
    AUDIO_FOCUS_LOST,
    SERVICE_RESTARTED,
    USER_PAUSED,
    SILENCE_SKIPPED
}

@Serializable
data class RecordingGap(
    val id: String,
    val startEpochMs: Long,
    val endEpochMs: Long,
    val reason: GapReason,
    val note: String = ""
) {
    val durationMs: Long get() = (endEpochMs - startEpochMs).coerceAtLeast(0L)
}

@Serializable
data class Bookmark(
    val id: String,
    val timestampEpochMs: Long,
    val label: String = "Bookmark",
    val segmentId: String? = null
)

/**
 * Metadata-only record synced to the phone companion app.
 * Raw audio bytes NEVER leave the watch automatically.
 * For EVENT_TRIGGERED recordings, eventId/eventNumber/partIndex/totalParts link split parts.
 */
@Serializable
data class AudioSegment(
    val id: String,
    val fileName: String,
    val startEpochMs: Long,
    val endEpochMs: Long,
    val sizeBytes: Long,
    val sha256Hex: String,
    val bitrateBps: Int,
    val sampleRateHz: Int,
    val pinned: Boolean = false,
    val exportedCount: Int = 0,
    val eventId: String? = null,
    val eventNumber: Int? = null,
    val partIndex: Int? = null,
    val totalParts: Int? = null
) {
    val durationMs: Long get() = (endEpochMs - startEpochMs).coerceAtLeast(0L)
}

@Serializable
data class WatchIndexSnapshot(
    val schemaVersion: Int = 2,
    val updatedAtEpochMs: Long,
    val isRecording: Boolean,
    val batteryPercent: Int,
    val freeStorageBytes: Long,
    val usedByAppBytes: Long,
    val retentionDays: Int,
    val batteryGuardPercent: Int,
    val qualityPreset: AudioQualityPreset,
    val segments: List<AudioSegment>,
    val gaps: List<RecordingGap>,
    val bookmarks: List<Bookmark>,
    val recordingMode: RecordingMode = RecordingMode.CONTINUOUS,
    val eventSensitivity: EventSensitivity = EventSensitivity.MEDIUM,
    val activeEventLabel: String? = null,
    val wristDetectEnabled: Boolean = false,
    val offBodySensorAvailable: Boolean = true,
    val isOffWristWaiting: Boolean = false,
    val bodySensorsPermissionGranted: Boolean = true,
    val snapshotSeq: Long = 0L,
    val recordingStartEpochMs: Long? = null
)

@Serializable
data class SettingsUpdatePayload(
    val retentionDays: Int? = null,
    val batteryGuardPercent: Int? = null,
    val qualityPreset: AudioQualityPreset? = null,
    val recordingMode: RecordingMode? = null,
    val eventSensitivity: EventSensitivity? = null,
    val preRollSeconds: Int? = null,
    val quietHangoverSeconds: Int? = null,
    val maxEventPartMinutes: Int? = null,
    val wristDetectEnabled: Boolean? = null
)

@Serializable
data class ExportRequest(
    val requestId: String,
    val startEpochMs: Long,
    val endEpochMs: Long,
    val deleteSourceAfterVerifiedAck: Boolean = false,
    val eventId: String? = null,
    val eventLabel: String? = null
) {
    val requestedDurationMs: Long get() = (endEpochMs - startEpochMs).coerceAtLeast(0L)
}

@Serializable
data class TransferManifest(
    val requestId: String,
    val startEpochMs: Long,
    val endEpochMs: Long,
    val actualStartEpochMs: Long,
    val actualEndEpochMs: Long,
    val sizeBytes: Long,
    val sha256Hex: String,
    val sourceSegmentIds: List<String>,
    val mimeType: String = "audio/mp4",
    val eventId: String? = null,
    val eventLabel: String? = null
)

@Serializable
data class ExportErrorPayload(
    val requestId: String,
    val message: String
)

@Serializable
data class TransferAck(
    val requestId: String,
    val status: TransferAckStatus,
    val receivedSha256Hex: String,
    val receivedBytes: Long,
    val errorMessage: String? = null
)

@Serializable
enum class TransferAckStatus {
    VERIFIED_OK,
    CHECKSUM_MISMATCH,
    SIZE_MISMATCH,
    IO_ERROR,
    CANCELLED
}

@Serializable
data class EntitlementState(
    val isProUnlocked: Boolean,
    val productId: String = PRO_PRODUCT_ID,
    val purchaseToken: String? = null,
    val lastVerifiedEpochMs: Long = 0L
) {
    companion object {
        const val PRO_PRODUCT_ID = "wrist_blackbox_pro_unlock"
    }
}
