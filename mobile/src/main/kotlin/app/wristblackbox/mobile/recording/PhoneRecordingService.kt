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
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID

/**
 * Why the current phone recording session was started.
 * Only BATTERY_HANDOFF sessions are eligible for auto-stop when the Watch recovers on-wrist.
 */
enum class PhoneStartReason {
    NONE,
    MANUAL,
    DUAL_BACKUP,
    BATTERY_HANDOFF
}

/**
 * Concrete phone recording state exposed to the UI card and notification.
 */
enum class PhoneRecState {
    IDLE,
    RECORDING,
    PAUSED_CALL,
    PAUSED_OTHER_MIC,
    PAUSED_RESUME_FAILED,
    BLOCKED_BG_MIC
}

/**
 * Watch-Master compliant M4A audio recorder for the Mobile companion app.
 * - Started only explicitly by user (MANUAL / DUAL_BACKUP) or on Watch battery handoff (BATTERY_HANDOFF).
 * - Uses zero READ_PHONE_STATE and zero call recording; yields cleanly via official AudioManager APIs.
 * - Keeps the foreground service alive during pause (releases only MediaRecorder/AudioRecord)
 *   so Android 14+ allows resuming without hitting ForegroundServiceStartNotAllowedException.
 */
class PhoneRecordingService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var recorder: MediaRecorder? = null
    private var currentRequestId: String? = null
    private var currentTempFile: File? = null
    private var currentStartEpochMs: Long = 0L

    private var audioManager: AudioManager? = null
    private var modeChangedListener: AudioManager.OnModeChangedListener? = null
    private var recordingCallback: AudioManager.AudioRecordingCallback? = null

    private var silenceDebounceJob: Job? = null
    private var resumeJob: Job? = null
    private var legacyModePollJob: Job? = null
    private var foregroundStarted = false
    private var isSilencedByOtherApp = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        registerAudioArbitrationCallbacks()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val reasonName = intent.getStringExtra(EXTRA_START_REASON)
                val reason = runCatching {
                    if (reasonName != null) PhoneStartReason.valueOf(reasonName) else PhoneStartReason.MANUAL
                }.getOrDefault(PhoneStartReason.MANUAL)
                startSession(reason)
            }
            ACTION_RESUME -> {
                if (_isActiveSession.value && _recState.value != PhoneRecState.RECORDING) {
                    if (!isInCallNow() && !isSilencedByOtherApp) {
                        val started = startNewSegment()
                        if (started) {
                            _recState.value = PhoneRecState.RECORDING
                            updateOngoingNotification()
                        } else {
                            _recState.value = PhoneRecState.PAUSED_RESUME_FAILED
                            updateOngoingNotification()
                        }
                    }
                }
            }
            ACTION_STOP -> {
                cancelArbitrationJobs()
                finalizeAndSaveSegment()
                _startReason.value = PhoneStartReason.NONE
                _recState.value = PhoneRecState.IDLE
                _isActiveSession.value = false
                foregroundStarted = false
                stopForegroundCompat()
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun startSession(reason: PhoneStartReason) {
        if (_isActiveSession.value && _recState.value == PhoneRecState.RECORDING) {
            return
        }
        if (ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            Log.w(TAG, "RECORD_AUDIO permission missing; aborting PhoneRecordingService")
            _recState.value = PhoneRecState.IDLE
            _startReason.value = PhoneStartReason.NONE
            _isActiveSession.value = false
            stopSelf()
            return
        }

        _startReason.value = reason
        _isActiveSession.value = true

        if (!foregroundStarted) {
            val startedFg = startForegroundCompat(buildOngoingNotification(_recState.value, reason))
            if (!startedFg) {
                _recState.value = PhoneRecState.BLOCKED_BG_MIC
                _isActiveSession.value = false
                postHandoffFallbackNotification(this)
                stopSelf()
                return
            }
            foregroundStarted = true
        }

        // Check if a call is already active right as handoff arrives.
        if (isInCallNow()) {
            _recState.value = PhoneRecState.PAUSED_CALL
            updateOngoingNotification()
            return
        }

        if (startNewSegment()) {
            _recState.value = PhoneRecState.RECORDING
            cancelHandoffFallbackNotification(this)
            updateOngoingNotification()
        } else {
            _recState.value = PhoneRecState.PAUSED_RESUME_FAILED
            updateOngoingNotification()
        }
    }

    private fun startNewSegment(): Boolean {
        if (recorder != null) return true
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

        if (!started) return false

        recorder = mr
        currentRequestId = reqId
        currentTempFile = tmpFile
        currentStartEpochMs = startMs
        _recordingStartEpochMs.value = startMs
        _isRecording.value = true
        Log.d(TAG, "Phone recording segment started reqId=$reqId reason=${_startReason.value}")
        return true
    }

    private fun finalizeAndSaveSegment() {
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
        Log.d(TAG, "Phone recording segment saved reqId=$reqId bytes=${clip.sizeBytes}")
    }

    @Suppress("DEPRECATION")
    private fun createMediaRecorder(): MediaRecorder {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(this)
        } else {
            MediaRecorder()
        }
    }

    private fun registerAudioArbitrationCallbacks() {
        val am = audioManager ?: return

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val listener = AudioManager.OnModeChangedListener { mode ->
                onAudioModeChanged(mode)
            }
            modeChangedListener = listener
            runCatching { am.addOnModeChangedListener(mainExecutor, listener) }
                .onFailure { Log.w(TAG, "Failed to register OnModeChangedListener", it) }
        } else {
            // API 30 and below lack OnModeChangedListener; poll audioManager.mode every 1s while active.
            legacyModePollJob?.cancel()
            legacyModePollJob = serviceScope.launch {
                var lastMode = am.mode
                while (true) {
                    delay(LEGACY_MODE_POLL_MS)
                    val mode = am.mode
                    if (mode != lastMode) {
                        lastMode = mode
                        onAudioModeChanged(mode)
                    }
                }
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val callback = object : AudioManager.AudioRecordingCallback() {
                override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) {
                    val silenced = configs.any { it.isClientSilenced }
                    isSilencedByOtherApp = silenced
                    onRecordingConfigSilenced(silenced)
                }
            }
            recordingCallback = callback
            runCatching { am.registerAudioRecordingCallback(callback, null) }
                .onFailure { Log.w(TAG, "Failed to register AudioRecordingCallback", it) }
        }
    }

    private fun unregisterAudioArbitrationCallbacks() {
        val am = audioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            modeChangedListener?.let { listener ->
                runCatching { am.removeOnModeChangedListener(listener) }
            }
            modeChangedListener = null
        }
        legacyModePollJob?.cancel()
        legacyModePollJob = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            recordingCallback?.let { cb ->
                runCatching { am.unregisterAudioRecordingCallback(cb) }
            }
            recordingCallback = null
        }
    }

    private fun isInCallNow(): Boolean {
        val mode = audioManager?.mode ?: AudioManager.MODE_NORMAL
        return mode == AudioManager.MODE_RINGTONE ||
            mode == AudioManager.MODE_IN_CALL ||
            mode == AudioManager.MODE_IN_COMMUNICATION
    }

    private fun onAudioModeChanged(mode: Int) {
        val inCall = mode == AudioManager.MODE_RINGTONE ||
            mode == AudioManager.MODE_IN_CALL ||
            mode == AudioManager.MODE_IN_COMMUNICATION
        if (inCall && _recState.value == PhoneRecState.RECORDING) {
            Log.d(TAG, "Call mode detected ($mode); yielding mic immediately while keeping FGS alive")
            cancelArbitrationJobs()
            finalizeAndSaveSegment()
            _recState.value = PhoneRecState.PAUSED_CALL
            updateOngoingNotification()
        } else if (!inCall && _recState.value == PhoneRecState.PAUSED_CALL) {
            Log.d(TAG, "Call ended (mode=$mode); starting staged resume backoff")
            attemptResumeWithBackoff()
        }
    }

    private fun onRecordingConfigSilenced(isSilenced: Boolean) {
        if (isSilenced && _recState.value == PhoneRecState.RECORDING) {
            silenceDebounceJob?.cancel()
            silenceDebounceJob = serviceScope.launch {
                delay(OTHER_MIC_DEBOUNCE_MS)
                if (isSilencedByOtherApp && _recState.value == PhoneRecState.RECORDING) {
                    Log.d(TAG, "Other app mic capture confirmed; yielding mic while keeping FGS alive")
                    resumeJob?.cancel()
                    finalizeAndSaveSegment()
                    _recState.value = PhoneRecState.PAUSED_OTHER_MIC
                    updateOngoingNotification()
                }
            }
        } else if (!isSilenced) {
            silenceDebounceJob?.cancel()
            if (_recState.value == PhoneRecState.PAUSED_OTHER_MIC) {
                attemptResumeWithBackoff()
            }
        }
    }

    private fun attemptResumeWithBackoff() {
        resumeJob?.cancel()
        resumeJob = serviceScope.launch {
            for (waitMs in RESUME_BACKOFF_MS) {
                delay(waitMs)
                if (!_isActiveSession.value) return@launch
                if (isInCallNow() || isSilencedByOtherApp) {
                    Log.d(TAG, "Resume canceled because call/other mic became active again")
                    return@launch
                }
                if (startNewSegment()) {
                    _recState.value = PhoneRecState.RECORDING
                    updateOngoingNotification()
                    Log.d(TAG, "Phone recording resumed after ${waitMs}ms")
                    return@launch
                }
            }
            if (_isActiveSession.value) {
                _recState.value = PhoneRecState.PAUSED_RESUME_FAILED
                updateOngoingNotification()
                Log.w(TAG, "All 3 staged resume retries (2s/5s/10s) failed")
            }
        }
    }

    private fun cancelArbitrationJobs() {
        silenceDebounceJob?.cancel()
        silenceDebounceJob = null
        resumeJob?.cancel()
        resumeJob = null
    }

    private fun updateOngoingNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        runCatching {
            nm.notify(NOTIF_ID, buildOngoingNotification(_recState.value, _startReason.value))
        }
    }

    private fun buildOngoingNotification(state: PhoneRecState, reason: PhoneStartReason): Notification {
        ensureNotificationChannel(this)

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

        val title = when (state) {
            PhoneRecState.PAUSED_CALL -> "리스트 블랙박스 · 통화로 일시 정지"
            PhoneRecState.PAUSED_OTHER_MIC -> "리스트 블랙박스 · 다른 앱 마이크 사용 중"
            PhoneRecState.PAUSED_RESUME_FAILED -> "일시 정지됨 · 탭해서 재개"
            PhoneRecState.BLOCKED_BG_MIC -> "워치 배터리 부족 · 탭해서 폰 녹음 시작"
            else -> "리스트 블랙박스 · ${getPhoneCardStatusLabel(state, reason)}"
        }
        val text = when (state) {
            PhoneRecState.PAUSED_CALL -> "통화 종료 후 자동으로 녹음을 재개합니다."
            PhoneRecState.PAUSED_OTHER_MIC -> "다른 앱의 마이크 사용이 끝나면 자동으로 재개합니다."
            PhoneRecState.PAUSED_RESUME_FAILED -> "마이크를 다시 열지 못했습니다. 탭해서 재개하세요."
            else -> "백업 녹음이 안전하게 저장되고 있습니다."
        }

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(
                if (state == PhoneRecState.PAUSED_RESUME_FAILED) {
                    PendingIntent.getService(
                        this,
                        12,
                        Intent(this, PhoneRecordingService::class.java).apply { action = ACTION_RESUME },
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                } else {
                    openPending
                }
            )
            .addAction(R.drawable.ic_stop, "중지", stopPending)

        return builder.build()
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
            } else if (e is SecurityException) {
                Log.w(TAG, "SecurityException starting microphone foreground service", e)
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
        cancelArbitrationJobs()
        unregisterAudioArbitrationCallbacks()
        if (_isRecording.value || recorder != null) {
            finalizeAndSaveSegment()
        }
        _isActiveSession.value = false
        if (_recState.value != PhoneRecState.BLOCKED_BG_MIC) {
            _recState.value = PhoneRecState.IDLE
            _startReason.value = PhoneStartReason.NONE
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "WBB_PHONE_REC"
        private const val CHANNEL_ID = "wbb_phone_recording"
        private const val FALLBACK_CHANNEL_ID = "wbb_handoff_alert"
        private const val NOTIF_ID = 4201
        private const val NOTIF_ID_HANDOFF_FALLBACK = 4202
        private const val OTHER_MIC_DEBOUNCE_MS = 750L
        private const val LEGACY_MODE_POLL_MS = 1_000L
        private val RESUME_BACKOFF_MS = listOf(2_000L, 5_000L, 10_000L)

        const val ACTION_START = "app.wristblackbox.mobile.ACTION_PHONE_REC_START"
        const val ACTION_RESUME = "app.wristblackbox.mobile.ACTION_PHONE_REC_RESUME"
        const val ACTION_STOP = "app.wristblackbox.mobile.ACTION_PHONE_REC_STOP"
        const val EXTRA_START_REASON = "extra_start_reason"
        const val EXTRA_START_PHONE_HANDOFF = "extra_start_phone_handoff"

        private val _isRecording = MutableStateFlow(false)
        val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

        private val _isActiveSession = MutableStateFlow(false)
        val isActiveSession: StateFlow<Boolean> = _isActiveSession.asStateFlow()

        private val _startReason = MutableStateFlow(PhoneStartReason.NONE)
        val startReason: StateFlow<PhoneStartReason> = _startReason.asStateFlow()

        private val _recState = MutableStateFlow(PhoneRecState.IDLE)
        val recState: StateFlow<PhoneRecState> = _recState.asStateFlow()

        private val _recordingStartEpochMs = MutableStateFlow(0L)
        val recordingStartEpochMs: StateFlow<Long> = _recordingStartEpochMs.asStateFlow()

        fun getPhoneCardStatusLabel(state: PhoneRecState, reason: PhoneStartReason): String = when (state) {
            PhoneRecState.IDLE -> "폰 대기 중"
            PhoneRecState.BLOCKED_BG_MIC -> "인계 대기 · 탭해서 폰 녹음 시작"
            PhoneRecState.PAUSED_CALL -> "일시 정지됨 · 통화 중"
            PhoneRecState.PAUSED_OTHER_MIC -> "일시 정지됨 · 다른 앱 마이크 사용 중"
            PhoneRecState.PAUSED_RESUME_FAILED -> "일시 정지됨 · 탭해서 재개"
            PhoneRecState.RECORDING -> when (reason) {
                PhoneStartReason.DUAL_BACKUP -> "폰 녹음 중 (이중 백업)"
                PhoneStartReason.BATTERY_HANDOFF -> "폰 녹음 중 (배터리 인계)"
                else -> "폰 녹음 중 (수동)"
            }
        }

        private fun ensureNotificationChannel(context: Context) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "폰 보조 녹음", NotificationManager.IMPORTANCE_LOW).apply {
                        description = "폰 단독 또는 이중 백업 녹음 진행 상태"
                    }
                )
            }
        }

        fun postHandoffFallbackNotification(context: Context) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                nm.createNotificationChannel(
                    NotificationChannel(FALLBACK_CHANNEL_ID, "워치 배터리 인계 알림", NotificationManager.IMPORTANCE_HIGH).apply {
                        description = "백그라운드에서 폰 녹음을 시작할 수 없을 때 표시되는 안내"
                    }
                )
            }
            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_START_PHONE_HANDOFF, true)
            }
            val pending = PendingIntent.getActivity(
                context,
                13,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notif = NotificationCompat.Builder(context, FALLBACK_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_mic)
                .setContentTitle("워치 배터리 부족 · 탭해서 폰 녹음 시작")
                .setContentText("탭하면 폰 인계 녹음이 즉시 시작됩니다.")
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(pending)
                .build()
            runCatching { nm.notify(NOTIF_ID_HANDOFF_FALLBACK, notif) }
        }

        fun cancelHandoffFallbackNotification(context: Context) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            runCatching { nm.cancel(NOTIF_ID_HANDOFF_FALLBACK) }
        }

        fun start(context: Context, reason: PhoneStartReason = PhoneStartReason.MANUAL): Boolean {
            val intent = Intent(context, PhoneRecordingService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_START_REASON, reason.name)
            }
            return try {
                ContextCompat.startForegroundService(context, intent)
                true
            } catch (e: Exception) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && e is ForegroundServiceStartNotAllowedException) {
                    Log.w(TAG, "Background FGS start blocked by OS; posting fallback notification", e)
                } else if (e is SecurityException) {
                    Log.w(TAG, "SecurityException starting PhoneRecordingService; posting fallback notification", e)
                } else {
                    Log.w(TAG, "Failed to start PhoneRecordingService", e)
                }
                _startReason.value = reason
                _recState.value = PhoneRecState.BLOCKED_BG_MIC
                postHandoffFallbackNotification(context)
                false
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
