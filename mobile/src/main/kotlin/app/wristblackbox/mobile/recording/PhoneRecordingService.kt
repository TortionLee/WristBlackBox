package app.wristblackbox.mobile.recording

import android.Manifest
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import app.wristblackbox.core.util.Sha256
import app.wristblackbox.mobile.R
import app.wristblackbox.mobile.WristBlackBoxMobileApp
import app.wristblackbox.mobile.data.ImportedClip
import app.wristblackbox.mobile.ui.MainActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.UUID

/**
 * Lightweight standalone/dual-backup M4A audio recorder for the Mobile companion app.
 * - Started only when the user explicitly taps start or enables low-battery Watch handoff.
 * - Writes to a .tmp file and atomically commits into LocalClipStore with sourceDevice = "PHONE".
 * - Computes SHA-256 on finalize so every phone clip carries the same integrity guarantee as Watch clips.
 */
class PhoneRecordingService : Service() {

    private var recorder: MediaRecorder? = null
    private var currentRequestId: String? = null
    private var currentTempFile: File? = null
    private var currentStartEpochMs: Long = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startRecording()
            ACTION_STOP -> {
                stopAndSaveRecording()
                stopForegroundCompat()
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun startRecording() {
        if (_isRecording.value) return
        if (ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            Log.w(TAG, "RECORD_AUDIO permission missing; aborting PhoneRecordingService")
            stopSelf()
            return
        }

        if (!startForegroundCompat(buildOngoingNotification())) {
            stopSelf()
            return
        }

        val app = application as WristBlackBoxMobileApp
        val reqId = "phone_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}"
        val tmpFile = app.clipStore.tempFileFor(reqId)
        val startMs = System.currentTimeMillis()

        val mr = createMediaRecorder()
        val started = runCatching {
            mr.setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            mr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            mr.setAudioSamplingRate(16_000)
            mr.setAudioChannels(1)
            mr.setAudioEncodingBitRate(32_000)
            mr.setOutputFile(tmpFile.absolutePath)
            mr.prepare()
            mr.start()
        }.onFailure {
            Log.e(TAG, "Failed to start MediaRecorder", it)
            runCatching { mr.release() }
            runCatching { tmpFile.delete() }
        }.isSuccess

        if (!started) {
            stopForegroundCompat()
            stopSelf()
            return
        }

        recorder = mr
        currentRequestId = reqId
        currentTempFile = tmpFile
        currentStartEpochMs = startMs
        _recordingStartEpochMs.value = startMs
        _isRecording.value = true
        Log.d(TAG, "Phone recording started reqId=$reqId")
    }

    private fun stopAndSaveRecording() {
        val mr = recorder
        val reqId = currentRequestId
        val tmpFile = currentTempFile
        val startMs = currentStartEpochMs

        recorder = null
        currentRequestId = null
        currentTempFile = null
        currentStartEpochMs = 0L
        _isRecording.value = false
        _recordingStartEpochMs.value = 0L

        if (mr != null) {
            runCatching { mr.stop() }.onFailure { Log.w(TAG, "MediaRecorder.stop() warning", it) }
            runCatching { mr.release() }
        }

        if (reqId == null || tmpFile == null || !tmpFile.exists() || tmpFile.length() <= 0L) {
            runCatching { tmpFile?.delete() }
            return
        }

        val endMs = System.currentTimeMillis().coerceAtLeast(startMs + 1_000L)
        val app = application as WristBlackBoxMobileApp
        val targetFile = app.clipStore.targetFileFor(reqId)
        val committed = app.clipStore.commitTempFile(tmpFile, targetFile)
        if (!committed) {
            Log.e(TAG, "Failed to commit phone clip reqId=$reqId")
            return
        }

        val sha256 = runCatching { Sha256.hashFile(targetFile) }.getOrDefault("")
        val clip = ImportedClip(
            requestId = reqId,
            fileName = targetFile.name,
            startEpochMs = startMs,
            endEpochMs = endMs,
            sizeBytes = targetFile.length(),
            sha256Hex = sha256,
            importedAtEpochMs = endMs,
            sourceDevice = "PHONE"
        )
        app.clipStore.saveImportedClip(clip)
        Log.d(TAG, "Phone recording saved reqId=$reqId bytes=${clip.sizeBytes}")
    }

    @Suppress("DEPRECATION")
    private fun createMediaRecorder(): MediaRecorder {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(this)
        } else {
            MediaRecorder()
        }
    }

    private fun buildOngoingNotification(): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm != null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "폰 보조 녹음",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "폰 단독 또는 이중 백업 녹음 진행 상태"
            }
            nm.createNotificationChannel(channel)
        }

        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            10,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, PhoneRecordingService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            11,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle("리스트 블랙박스 · 폰 녹음 중")
            .setContentText("백업 녹음이 안전하게 저장되고 있습니다.")
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openPending)
            .addAction(R.drawable.ic_stop, "중지", stopPending)
            .build()
    }

    private fun startForegroundCompat(notification: Notification): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIF_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                )
            } else {
                startForeground(NOTIF_ID, notification)
            }
            true
        } catch (e: Exception) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && e is ForegroundServiceStartNotAllowedException) {
                Log.w(TAG, "Foreground service start blocked by OS", e)
            } else {
                Log.w(TAG, "startForeground failed", e)
            }
            false
        }
    }

    private fun stopForegroundCompat() {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        }
    }

    override fun onDestroy() {
        if (_isRecording.value) {
            stopAndSaveRecording()
        }
        super.onDestroy()
    }

    companion object {
        private const val TAG = "WBB_PHONE_REC"
        private const val CHANNEL_ID = "wbb_phone_recording"
        private const val NOTIF_ID = 4201
        const val ACTION_START = "app.wristblackbox.mobile.ACTION_PHONE_REC_START"
        const val ACTION_STOP = "app.wristblackbox.mobile.ACTION_PHONE_REC_STOP"

        private val _isRecording = MutableStateFlow(false)
        val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

        private val _recordingStartEpochMs = MutableStateFlow(0L)
        val recordingStartEpochMs: StateFlow<Long> = _recordingStartEpochMs.asStateFlow()

        fun start(context: Context) {
            val intent = Intent(context, PhoneRecordingService::class.java).apply {
                action = ACTION_START
            }
            runCatching {
                ContextCompat.startForegroundService(context, intent)
            }.onFailure {
                Log.w(TAG, "Failed to start PhoneRecordingService", it)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, PhoneRecordingService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching {
                context.startService(intent)
            }.onFailure {
                Log.w(TAG, "Failed to stop PhoneRecordingService", it)
            }
        }
    }
}
