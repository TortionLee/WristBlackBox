package app.wristblackbox.wear.recording

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import app.wristblackbox.core.model.AudioQualityPreset
import app.wristblackbox.core.model.GapReason
import app.wristblackbox.wear.R
import app.wristblackbox.wear.WristBlackBoxWearApp
import app.wristblackbox.wear.ui.WearMainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID

/**
 * Transparent standalone Wear OS microphone recording foreground service.
 * - Verifies RECORD_AUDIO permission before starting MediaRecorder.
 * - Rotates AAC-LC .m4a segments every 5 minutes to protect against sudden power loss.
 * - Detects phone call / audio focus interruptions and records explicit gap timestamps + reasons.
 * - Stops gracefully when battery falls below the user's Battery Guard threshold.
 * - Cleans up 0-byte / corrupt files on short stops or RuntimeException.
 * - Displays an unmistakable ongoing notification with Bookmark and Stop actions.
 */
class RecordingService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var repository: SegmentRepository
    private lateinit var audioManager: AudioManager
    private var wakeLock: PowerManager.WakeLock? = null
    private var focusRequest: AudioFocusRequest? = null

    private var recorder: MediaRecorder? = null
    private var activeSegmentId: String? = null
    private var activeSegmentFile: File? = null
    private var activeSegmentStartMs: Long = 0L
    private var activePreset: AudioQualityPreset = AudioQualityPreset.STANDARD_64K
    private var rotationJob: Job? = null
    private var gapStartMs: Long? = null
    private var gapReasonNote: String = ""

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS -> {
                if (recorder != null) {
                    gapStartMs = System.currentTimeMillis()
                    gapReasonNote = if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                        "AUDIOFOCUS_LOSS_TRANSIENT"
                    } else {
                        "AUDIOFOCUS_LOSS"
                    }
                    finalizeCurrentSegment()
                    repository.setRecordingFlag(false)
                }
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                val gs = gapStartMs
                if (gs != null && recorder == null) {
                    repository.recordGap(gs, System.currentTimeMillis(), GapReason.AUDIO_FOCUS_LOST, gapReasonNote)
                    gapStartMs = null
                    gapReasonNote = ""
                    if (hasRecordPermission()) {
                        startNewSegment()
                    } else {
                        val now = System.currentTimeMillis()
                        repository.recordGap(now, now, GapReason.PERMISSION_REVOKED, "Permission lost during focus gap")
                        stopRecordingAndSelf()
                    }
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        repository = (application as WristBlackBoxWearApp).segmentRepository
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopRecordingAndSelf()
                return START_NOT_STICKY
            }
            ACTION_BOOKMARK -> {
                repository.addBookmark()
                return START_STICKY
            }
            else -> {
                if (!hasRecordPermission()) {
                    val now = System.currentTimeMillis()
                    repository.recordGap(now, now, GapReason.PERMISSION_REVOKED, "RECORD_AUDIO denied")
                    stopSelf()
                    return START_NOT_STICKY
                }
                startForegroundCompat()
                if (rotationJob == null) {
                    acquireWakeLock()
                    requestAudioFocus()
                    startNewSegment()
                    startRotationLoop()
                }
                return START_STICKY
            }
        }
    }

    private fun hasRecordPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun startForegroundCompat() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun startRotationLoop() {
        rotationJob = serviceScope.launch {
            while (isActive) {
                delay(CHECK_INTERVAL_MS)
                if (!hasRecordPermission()) {
                    val now = System.currentTimeMillis()
                    repository.recordGap(now, now, GapReason.PERMISSION_REVOKED, "Permission revoked mid-recording")
                    stopRecordingAndSelf()
                    break
                }
                val battery = repository.getCurrentBatteryPercent()
                if (battery <= repository.batteryGuardPercent) {
                    val now = System.currentTimeMillis()
                    repository.recordGap(now, now, GapReason.BATTERY_GUARD_STOPPED, "Battery $battery%")
                    stopRecordingAndSelf()
                    break
                }
                val freeBytes = repository.getFreeStorageBytes()
                if (freeBytes < MIN_CRITICAL_FREE_BYTES) {
                    repository.runEvictionAndPublish()
                    if (repository.getFreeStorageBytes() < MIN_CRITICAL_FREE_BYTES) {
                        val now = System.currentTimeMillis()
                        repository.recordGap(now, now, GapReason.STORAGE_LIMIT_EMERGENCY_STOP)
                        stopRecordingAndSelf()
                        break
                    }
                }
                val elapsed = System.currentTimeMillis() - activeSegmentStartMs
                if (recorder != null && elapsed >= SEGMENT_DURATION_MS) {
                    finalizeCurrentSegment()
                    startNewSegment()
                }
            }
        }
    }

    private fun startNewSegment() {
        if (!hasRecordPermission()) {
            val now = System.currentTimeMillis()
            repository.recordGap(now, now, GapReason.PERMISSION_REVOKED, "RECORD_AUDIO missing")
            stopRecordingAndSelf()
            return
        }

        val segmentId = UUID.randomUUID().toString()
        val file = repository.newSegmentFile(segmentId)
        val preset = repository.qualityPreset
        var candidate: MediaRecorder? = null
        try {
            candidate = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(this)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }
            candidate.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioChannels(1)
                setAudioSamplingRate(preset.sampleRateHz)
                setAudioEncodingBitRate(preset.bitrateBps)
                setOutputFile(file.absolutePath)
                prepare()
                start()
            }
            recorder = candidate
            activeSegmentId = segmentId
            activeSegmentFile = file
            activeSegmentStartMs = System.currentTimeMillis()
            activePreset = preset
            repository.setActiveRecordingSegmentId(segmentId)
            repository.setRecordingFlag(true)
        } catch (e: SecurityException) {
            runCatching { candidate?.release() }
            runCatching { file.delete() }
            val now = System.currentTimeMillis()
            repository.recordGap(now, now, GapReason.PERMISSION_REVOKED, e.message ?: "")
            stopRecordingAndSelf()
        } catch (_: Exception) {
            runCatching { candidate?.release() }
            runCatching { file.delete() }
            val now = System.currentTimeMillis()
            repository.recordGap(now, now, GapReason.SERVICE_RESTARTED, "MediaRecorder start failed")
            stopRecordingAndSelf()
        }
    }

    private fun finalizeCurrentSegment() {
        val rec = recorder ?: return
        val segId = activeSegmentId
        val segFile = activeSegmentFile
        val startMs = activeSegmentStartMs
        val preset = activePreset

        recorder = null
        activeSegmentId = null
        activeSegmentFile = null
        repository.setActiveRecordingSegmentId(null)

        var stopSucceeded = true
        try {
            rec.stop()
        } catch (_: RuntimeException) {
            // Very short recording or hardware stop error leaves an invalid MP4 container
            stopSucceeded = false
        } finally {
            runCatching { rec.release() }
        }

        if (segId != null && segFile != null) {
            if (stopSucceeded && segFile.exists() && segFile.length() >= SegmentRepository.MIN_VALID_SEGMENT_BYTES) {
                repository.registerCompletedSegment(
                    segmentId = segId,
                    file = segFile,
                    startEpochMs = startMs,
                    endEpochMs = System.currentTimeMillis(),
                    preset = preset
                )
            } else {
                runCatching { segFile.delete() }
            }
        }
    }

    private fun flushOpenGapIfAny() {
        val gs = gapStartMs ?: return
        repository.recordGap(gs, System.currentTimeMillis(), GapReason.AUDIO_FOCUS_LOST, gapReasonNote)
        gapStartMs = null
        gapReasonNote = ""
    }

    private fun stopRecordingAndSelf() {
        rotationJob?.cancel()
        rotationJob = null
        finalizeCurrentSegment()
        flushOpenGapIfAny()
        repository.setRecordingFlag(false)
        abandonAudioFocus()
        releaseWakeLock()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun requestAudioFocus() {
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setOnAudioFocusChangeListener(focusListener)
            .build()
        focusRequest = req
        audioManager.requestAudioFocus(req)
    }

    private fun abandonAudioFocus() {
        focusRequest?.let { runCatching { audioManager.abandonAudioFocusRequest(it) } }
        focusRequest = null
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (wakeLock?.isHeld == true) return
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "WristBlackBox::MicRecording")
            .apply {
                setReferenceCounted(false)
                acquire(MAX_WAKELOCK_MS)
            }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) runCatching { it.release() } }
        wakeLock = null
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.channel_recording_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.channel_recording_desc)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, WearMainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, RecordingService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val bookmarkIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, RecordingService::class.java).apply { action = ACTION_BOOKMARK },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_recording_dot)
            .setColor(0xFF3B82F6.toInt())
            .setContentTitle(getString(R.string.notif_recording_title))
            .setContentText(getString(R.string.notif_recording_text))
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
            .addAction(0, getString(R.string.action_bookmark), bookmarkIntent)
            .addAction(0, getString(R.string.action_stop), stopIntent)
            .build()
    }

    override fun onDestroy() {
        rotationJob?.cancel()
        rotationJob = null
        finalizeCurrentSegment()
        flushOpenGapIfAny()
        repository.setRecordingFlag(false)
        abandonAudioFocus()
        releaseWakeLock()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val CHANNEL_ID = "wbb_recording_channel"
        const val NOTIFICATION_ID = 1001
        const val ACTION_START = "app.wristblackbox.wear.ACTION_START"
        const val ACTION_STOP = "app.wristblackbox.wear.ACTION_STOP"
        const val ACTION_BOOKMARK = "app.wristblackbox.wear.ACTION_BOOKMARK"

        private const val SEGMENT_DURATION_MS = 5L * 60L * 1000L // 5-minute rotating chunks
        private const val CHECK_INTERVAL_MS = 15L * 1000L
        private const val MIN_CRITICAL_FREE_BYTES = 120L * 1024L * 1024L // 120 MB emergency stop
        private const val MAX_WAKELOCK_MS = 12L * 60L * 60L * 1000L // 12h safety timeout
    }
}
