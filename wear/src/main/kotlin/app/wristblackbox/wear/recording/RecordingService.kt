package app.wristblackbox.wear.recording

import android.Manifest
import android.annotation.SuppressLint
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
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import app.wristblackbox.core.event.EventDetector
import app.wristblackbox.core.event.EventDetectorAction
import app.wristblackbox.core.event.PreRollBuffer
import app.wristblackbox.core.model.AudioQualityPreset
import app.wristblackbox.core.model.GapReason
import app.wristblackbox.core.model.RecordingMode
import app.wristblackbox.wear.R
import app.wristblackbox.wear.tile.requestWearSurfaceUpdates
import app.wristblackbox.wear.WristBlackBoxWearApp
import app.wristblackbox.wear.sync.WearDataLayerService
import app.wristblackbox.wear.ui.WearMainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID

/**
 * Transparent standalone Wear OS microphone recording foreground service.
 * Supports two user-selectable modes:
 * - CONTINUOUS: 5-minute rotating AAC-LC .m4a chunks (MediaRecorder).
 * - EVENT_TRIGGERED: 15s RAM pre-roll + RMS/dBFS trigger + 60s quiet hangover + 60m part split
 *   using AudioRecord (16kHz mono PCM16) + AacPcmEncoder (MediaCodec/MediaMuxer).
 * Keeps calm minimal dot ongoing notification (ic_stat_recording_dot, IMPORTANCE_LOW, silent).
 */
class RecordingService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var repository: SegmentRepository
    private lateinit var audioManager: AudioManager
    private var wakeLock: PowerManager.WakeLock? = null
    private var focusRequest: AudioFocusRequest? = null

    private var activeMode: RecordingMode = RecordingMode.CONTINUOUS
    private var rotationJob: Job? = null
    private var eventJob: Job? = null

    // CONTINUOUS mode fields
    private var recorder: MediaRecorder? = null
    private var activeSegmentId: String? = null
    private var activeSegmentFile: File? = null
    private var activeSegmentStartMs: Long = 0L
    private var activePreset: AudioQualityPreset = AudioQualityPreset.STANDARD_64K

    // EVENT_TRIGGERED mode fields
    @Volatile
    private var eventAudioPausedByFocus = false
    private val encoderLock = Any()
    private var activeEncoder: AacPcmEncoder? = null
    private var activeEventSegId: String? = null
    private var activeEventSegFile: File? = null
    private var activeEventPartStartMs: Long = 0L
    private var activeEventIdMeta: String? = null
    private var activeEventNumMeta: Int = 1
    private var activeEventPartMeta: Int = 1
    private var activeDetectorRef: EventDetector? = null
    private var silenceGapStartMs: Long? = null

    private var gapStartMs: Long? = null
    private var gapReasonNote: String = ""

    // Wrist-worn (off-body) auto-pause/resume monitor
    private var wristMonitor: WristWearMonitor? = null
    @Volatile
    private var pausedByOffWrist: Boolean = false

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS -> {
                gapStartMs = System.currentTimeMillis()
                gapReasonNote = if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                    "AUDIOFOCUS_LOSS_TRANSIENT"
                } else {
                    "AUDIOFOCUS_LOSS"
                }
                if (activeMode == RecordingMode.CONTINUOUS) {
                    if (recorder != null) {
                        finalizeCurrentSegment()
                        repository.setRecordingFlag(false)
                    }
                } else {
                    activeDetectorRef?.resetDebounce()
                    eventAudioPausedByFocus = true
                }
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                if (pausedByOffWrist) return@OnAudioFocusChangeListener
                val gs = gapStartMs
                if (gs != null) {
                    repository.recordGap(gs, System.currentTimeMillis(), GapReason.AUDIO_FOCUS_LOST, gapReasonNote)
                    gapStartMs = null
                    gapReasonNote = ""
                }
                if (!hasRecordPermission()) {
                    val now = System.currentTimeMillis()
                    repository.recordGap(now, now, GapReason.PERMISSION_REVOKED, "Permission lost during focus gap")
                    stopRecordingAndSelf()
                    return@OnAudioFocusChangeListener
                }
                if (activeMode == RecordingMode.CONTINUOUS) {
                    if (recorder == null) startNewSegment()
                } else {
                    activeDetectorRef?.resetDebounce()
                    eventAudioPausedByFocus = false
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        repository = (application as WristBlackBoxWearApp).segmentRepository
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        ensureNotificationChannel()
        wristMonitor = WristWearMonitor(
            context = this,
            onSensorAvailability = { available -> repository.setOffBodySensorAvailable(available) },
            onOffWristConfirmed = { handleOffWrist() },
            onOnWrist = { handleOnWrist() }
        )
        repository.setOffBodySensorAvailable(wristMonitor?.isSensorAvailable == true)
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
            ACTION_RELOAD_SETTINGS -> {
                val desiredMode = repository.recordingMode
                val isRunning = rotationJob != null || eventJob != null || pausedByOffWrist
                Log.d(TAG, "ACTION_RELOAD_SETTINGS desiredMode=$desiredMode activeMode=$activeMode running=$isRunning wristDetect=${repository.wristDetectEnabled} sens=${repository.eventSensitivity}")
                if (isRunning) {
                    if (repository.wristDetectEnabled) {
                        wristMonitor?.start()
                    } else {
                        wristMonitor?.stop()
                        if (pausedByOffWrist) {
                            handleOnWrist()
                        }
                    }
                    if (!pausedByOffWrist && desiredMode != activeMode) {
                        rotationJob?.cancel()
                        rotationJob = null
                        val prevJob = eventJob
                        eventJob = null
                        prevJob?.cancel()
                        finalizeActiveEncoderIfAny()
                        finalizeCurrentSegment()
                        activeMode = desiredMode
                        repository.updateLiveDbfs(-96.0)
                        startActiveModeLoop()
                    } else {
                        activeMode = desiredMode
                    }
                }
                return START_STICKY
            }
            else -> {
                if (intent == null) {
                    Log.w(TAG, "Ignoring null-intent restart for microphone FGS on API 34+")
                    stopSelf()
                    return START_NOT_STICKY
                }
                if (!hasRecordPermission()) {
                    val now = System.currentTimeMillis()
                    repository.recordGap(now, now, GapReason.PERMISSION_REVOKED, "RECORD_AUDIO denied")
                    stopSelf()
                    return START_NOT_STICKY
                }
                if (!startForegroundCompat()) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                if (rotationJob == null && eventJob == null && !pausedByOffWrist) {
                    activeMode = repository.recordingMode
                    acquireWakeLock()
                    requestAudioFocus()
                    if (repository.wristDetectEnabled) {
                        wristMonitor?.start()
                    }
                    startActiveModeLoop()
                }
                return START_NOT_STICKY
            }
        }
    }

    private fun hasRecordPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun startForegroundCompat(): Boolean {
        val notification = buildNotification()
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                )
            } else {
                requestWearSurfaceUpdates(this)
        startForeground(NOTIFICATION_ID, notification)
            }
            true
        } catch (e: Exception) {
            Log.e(TAG, "startForegroundCompat blocked by OS", e)
            val now = System.currentTimeMillis()
            repository.recordGap(now, now, GapReason.SERVICE_RESTARTED, "FGS blocked: ${e.javaClass.simpleName}")
            false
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
                    handleBatteryGuardStop(now, battery)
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

    @SuppressLint("MissingPermission")
    private fun startEventTriggeredLoop() {
        eventJob = serviceScope.launch {
            val sampleRate = PreRollBuffer.DEFAULT_SAMPLE_RATE_HZ
            val rawMinBuf = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (rawMinBuf <= 0) {
                Log.e(TAG, "AudioRecord.getMinBufferSize failed: $rawMinBuf")
                val now = System.currentTimeMillis()
                repository.recordGap(now, now, GapReason.SERVICE_RESTARTED, "getMinBufferSize=$rawMinBuf")
                stopRecordingAndSelf()
                return@launch
            }
            val bufBytes = maxOf(rawMinBuf * 2, sampleRate * 2) // at least 1s buffer

            val audioRecord = createInitializedAudioRecord(sampleRate, bufBytes)
            if (audioRecord == null) {
                Log.e(TAG, "Unable to initialize AudioRecord with VOICE_RECOGNITION or MIC")
                val now = System.currentTimeMillis()
                repository.recordGap(now, now, GapReason.SERVICE_RESTARTED, "AudioRecord init failed")
                stopRecordingAndSelf()
                return@launch
            }

            val preRoll = PreRollBuffer(sampleRate, PreRollBuffer.DEFAULT_PRE_ROLL_SECONDS)
            val detector = EventDetector(
                sensitivity = repository.eventSensitivity,
                initialNextEventNumber = repository.nextEventNumber
            )
            activeDetectorRef = detector
            val myJob = coroutineContext[Job]
            val frameBuf = ShortArray(sampleRate / 10) // 100 ms frames
            var lastHealthCheckMs = System.currentTimeMillis()
            var lastLiveUiMs = 0L
            var lastLogMs = 0L
            var consecutiveReadErrors = 0
            silenceGapStartMs = System.currentTimeMillis()

            repository.setRecordingFlag(true)
            repository.setActiveEventLabel("이벤트 대기")

            try {
                audioRecord.startRecording()
                if (audioRecord.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    Log.e(TAG, "AudioRecord failed to enter RECORDSTATE_RECORDING (state=${audioRecord.recordingState})")
                    val now = System.currentTimeMillis()
                    repository.recordGap(now, now, GapReason.SERVICE_RESTARTED, "startRecording state=${audioRecord.recordingState}")
                    return@launch
                }
                Log.d(TAG, "EVENT_TRIGGERED loop started sampleRate=$sampleRate sens=${detector.sensitivity} threshold=${detector.sensitivity.thresholdDbfs} dBFS")
                while (isActive) {
                    val now = System.currentTimeMillis()
                    // Always reflect live sensitivity changes immediately
                    detector.sensitivity = repository.eventSensitivity

                    if (now - lastHealthCheckMs >= CHECK_INTERVAL_MS) {
                        lastHealthCheckMs = now
                        detector.sensitivity = repository.eventSensitivity
                        if (!hasRecordPermission()) {
                            repository.recordGap(now, now, GapReason.PERMISSION_REVOKED, "Permission revoked")
                            break
                        }
                        val battery = repository.getCurrentBatteryPercent()
                        if (battery <= repository.batteryGuardPercent) {
                            handleBatteryGuardStop(now, battery)
                            break
                        }
                        if (repository.getFreeStorageBytes() < MIN_CRITICAL_FREE_BYTES) {
                            repository.runEvictionAndPublish()
                            if (repository.getFreeStorageBytes() < MIN_CRITICAL_FREE_BYTES) {
                                repository.recordGap(now, now, GapReason.STORAGE_LIMIT_EMERGENCY_STOP)
                                break
                            }
                        }
                    }

                    if (eventAudioPausedByFocus) {
                        if (detector.isEventActive) {
                            val closed = detector.forceClose(now)
                            if (closed != null) {
                                finalizeEventPart(closed.eventId, closed.eventNumber, closed.lastPartIndex, closed.lastPartIndex)
                                repository.finalizeEventTotalParts(closed.eventId, closed.lastPartIndex)
                            }
                            repository.setActiveEventLabel("일시중지")
                        }
                        delay(150L)
                        continue
                    }

                    val read = audioRecord.read(frameBuf, 0, frameBuf.size)
                    if (read < 0) {
                        consecutiveReadErrors += 1
                        Log.w(TAG, "AudioRecord.read error code=$read (count=$consecutiveReadErrors)")
                        if (read == AudioRecord.ERROR_DEAD_OBJECT || consecutiveReadErrors >= 20) {
                            Log.e(TAG, "Aborting EVENT_TRIGGERED loop due to AudioRecord errors")
                            break
                        }
                        delay(50L)
                        continue
                    }
                    if (read == 0) {
                        delay(15L)
                        continue
                    }
                    consecutiveReadErrors = 0

                    val action = detector.processFrame(frameBuf, read, now)
                    val currentDbfs = detector.lastDbfs
                    if (now - lastLiveUiMs >= 300L) {
                        lastLiveUiMs = now
                        repository.updateLiveDbfs(currentDbfs)
                    }
                    if (now - lastLogMs >= 2_000L) {
                        lastLogMs = now
                        Log.d(
                            TAG,
                            "dbfs=%.1f threshold=%.1f sens=%s active=%s".format(
                                currentDbfs,
                                detector.sensitivity.thresholdDbfs,
                                detector.sensitivity.name,
                                detector.isEventActive
                            )
                        )
                    }

                    when (action) {
                        EventDetectorAction.None -> {
                            if (detector.isEventActive) {
                                activeEncoder?.writePcm(frameBuf, read)
                            } else {
                                preRoll.write(frameBuf, read)
                            }
                        }
                        is EventDetectorAction.StartEvent -> {
                            repository.nextEventNumber = action.eventNumber + 1
                            silenceGapStartMs?.let { gs ->
                                if (now - gs >= 2_000L) {
                                    repository.recordGap(gs, now, GapReason.SILENCE_SKIPPED)
                                }
                            }
                            silenceGapStartMs = null

                            val label = EventDetector.formatEventLabel(action.eventNumber, action.partIndex, null)
                            Log.d(TAG, "Event STARTED: $label dbfs=%.1f".format(detector.lastDbfs))
                            repository.setActiveEventLabel(label)
                            val preRollData = preRoll.snapshot()
                            val partStart = (now - (preRollData.size * 1000L / sampleRate)).coerceAtLeast(0L)
                            activeEventIdMeta = action.eventId
                            activeEventNumMeta = action.eventNumber
                            activeEventPartMeta = action.partIndex
                            startEventPart(partStart)
                            if (preRollData.isNotEmpty()) {
                                activeEncoder?.writePcm(preRollData)
                            }
                            activeEncoder?.writePcm(frameBuf, read)
                            preRoll.clear()
                        }
                        is EventDetectorAction.SplitNextPart -> {
                            finalizeEventPart(action.eventId, action.eventNumber, action.previousPartIndex, null)
                            val label = EventDetector.formatEventLabel(action.eventNumber, action.nextPartIndex, null)
                            repository.setActiveEventLabel(label)
                            activeEventIdMeta = action.eventId
                            activeEventNumMeta = action.eventNumber
                            activeEventPartMeta = action.nextPartIndex
                            startEventPart(now)
                            activeEncoder?.writePcm(frameBuf, read)
                        }
                        is EventDetectorAction.CloseEvent -> {
                            finalizeEventPart(action.eventId, action.eventNumber, action.lastPartIndex, action.lastPartIndex)
                            Log.d(TAG, "Event CLOSED: event#${action.eventNumber} totalParts=${action.lastPartIndex}")
                            repository.finalizeEventTotalParts(action.eventId, action.lastPartIndex)
                            repository.setActiveEventLabel("이벤트 대기")
                            silenceGapStartMs = now
                            preRoll.clear()
                            preRoll.write(frameBuf, read)
                        }
                    }
                }

                // Graceful close on service stop
                val endNow = System.currentTimeMillis()
                detector.forceClose(endNow)?.let { closed ->
                    finalizeEventPart(closed.eventId, closed.eventNumber, closed.lastPartIndex, closed.lastPartIndex)
                    repository.finalizeEventTotalParts(closed.eventId, closed.lastPartIndex)
                }
                silenceGapStartMs?.let { gs ->
                    if (endNow - gs >= 2_000L) {
                        repository.recordGap(gs, endNow, GapReason.SILENCE_SKIPPED)
                    }
                }
                silenceGapStartMs = null
            } finally {
                withContext(NonCancellable) {
                    runCatching { audioRecord.stop() }
                    runCatching { audioRecord.release() }
                    detector.forceClose(System.currentTimeMillis())?.let { closed ->
                        finalizeEventPart(closed.eventId, closed.eventNumber, closed.lastPartIndex, closed.lastPartIndex)
                        repository.finalizeEventTotalParts(closed.eventId, closed.lastPartIndex)
                    } ?: finalizeActiveEncoderIfAny()
                    if (activeDetectorRef === detector) {
                        activeDetectorRef = null
                    }
                    repository.updateLiveDbfs(-96.0)
                    if (eventJob === myJob && !pausedByOffWrist) {
                        repository.setActiveEventLabel(null)
                        stopRecordingAndSelf()
                    }
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun createInitializedAudioRecord(sampleRate: Int, bufBytes: Int): AudioRecord? {
        val sources = listOf(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC
        )
        for (source in sources) {
            val candidate = try {
                AudioRecord(
                    source,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufBytes
                )
            } catch (e: Exception) {
                Log.w(TAG, "AudioRecord constructor failed for source=$source", e)
                null
            }
            if (candidate != null) {
                if (candidate.state == AudioRecord.STATE_INITIALIZED) {
                    Log.d(TAG, "AudioRecord initialized OK source=$source bufBytes=$bufBytes")
                    return candidate
                }
                Log.w(TAG, "AudioRecord UNINITIALIZED for source=$source (state=${candidate.state})")
                runCatching { candidate.release() }
            }
        }
        return null
    }

    private fun startEventPart(startEpochMs: Long) {
        val segId = UUID.randomUUID().toString()
        val file = repository.newSegmentFile(segId)
        val enc = AacPcmEncoder(
            outputFile = file,
            sampleRateHz = PreRollBuffer.DEFAULT_SAMPLE_RATE_HZ,
            bitrateBps = AudioQualityPreset.STANDARD_64K.bitrateBps
        )
        if (enc.start()) {
            activeEncoder = enc
            activeEventSegId = segId
            activeEventSegFile = file
            activeEventPartStartMs = startEpochMs
            repository.setActiveRecordingSegmentId(segId)
        } else {
            runCatching { file.delete() }
            activeEncoder = null
            activeEventSegId = null
            activeEventSegFile = null
        }
    }

    private fun finalizeEventPart(
        eventId: String,
        eventNumber: Int,
        partIndex: Int,
        totalParts: Int?
    ) {
        val enc: AacPcmEncoder
        val segId: String?
        val file: File?
        val startMs: Long
        synchronized(encoderLock) {
            enc = activeEncoder ?: return
            segId = activeEventSegId
            file = activeEventSegFile
            startMs = activeEventPartStartMs
            activeEncoder = null
            activeEventSegId = null
            activeEventSegFile = null
        }
        repository.setActiveRecordingSegmentId(null)

        val ok = enc.stopAndFinalize()
        Log.d(TAG, "finalizeEventPart ok=$ok event#$eventNumber part=$partIndex size=${file?.length() ?: 0L}")
        if (ok && segId != null && file != null) {
            repository.registerCompletedSegment(
                segmentId = segId,
                file = file,
                startEpochMs = startMs,
                endEpochMs = System.currentTimeMillis(),
                preset = AudioQualityPreset.STANDARD_64K,
                eventId = eventId,
                eventNumber = eventNumber,
                partIndex = partIndex,
                totalParts = totalParts
            )
        } else if (file != null) {
            runCatching { file.delete() }
        }
    }

    private fun finalizeActiveEncoderIfAny() {
        val enc: AacPcmEncoder
        val segId: String?
        val file: File?
        val startMs: Long
        val evId: String?
        val evNum: Int
        val evPart: Int
        synchronized(encoderLock) {
            enc = activeEncoder ?: return
            segId = activeEventSegId
            file = activeEventSegFile
            startMs = activeEventPartStartMs
            evId = activeEventIdMeta
            evNum = activeEventNumMeta
            evPart = activeEventPartMeta
            activeEncoder = null
            activeEventSegId = null
            activeEventSegFile = null
        }
        repository.setActiveRecordingSegmentId(null)
        val ok = enc.stopAndFinalize()
        Log.d(TAG, "finalizeActiveEncoderIfAny ok=$ok size=${file?.length() ?: 0L}")
        if (ok && segId != null && file != null) {
            val resolvedEventId = evId ?: UUID.randomUUID().toString()
            repository.registerCompletedSegment(
                segmentId = segId,
                file = file,
                startEpochMs = startMs,
                endEpochMs = System.currentTimeMillis(),
                preset = AudioQualityPreset.STANDARD_64K,
                eventId = resolvedEventId,
                eventNumber = evNum,
                partIndex = evPart,
                totalParts = evPart
            )
            repository.finalizeEventTotalParts(resolvedEventId, evPart)
        } else {
            file?.let { runCatching { it.delete() } }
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

    private fun startActiveModeLoop() {
        pausedByOffWrist = false
        eventAudioPausedByFocus = false
        repository.setOffWristWaiting(false)
        requestWearSurfaceUpdates(this)
        repository.setRecordingStartEpochMs(System.currentTimeMillis())
        updateNotificationText(getString(R.string.notif_recording_text))
        if (activeMode == RecordingMode.EVENT_TRIGGERED) {
            startEventTriggeredLoop()
        } else {
            repository.setActiveEventLabel(null)
            startNewSegment()
            startRotationLoop()
        }
    }

    private fun handleOffWrist() {
        if (!repository.wristDetectEnabled) return
        if (pausedByOffWrist) return
        if (rotationJob == null && eventJob == null) return

        Log.d("WBB_WRIST", "handleOffWrist: releasing mic while keeping FGS alive for API 34+ safe resume")
        pausedByOffWrist = true
        // Cancel loops cleanly so AudioRecord / MediaRecorder are released completely
        rotationJob?.cancel()
        rotationJob = null
        val oldEventJob = eventJob
        eventJob = null
        oldEventJob?.cancel()
        finalizeActiveEncoderIfAny()
        finalizeCurrentSegment()
        abandonAudioFocus()
        releaseWakeLock()
        repository.updateLiveDbfs(-96.0)
        repository.setActiveEventLabel("착용 대기 중")
        repository.setOffWristWaiting(true)
        requestWearSurfaceUpdates(this)
        repository.setRecordingFlag(true) // FGS still armed for instant resume
        updateNotificationText("착용 대기 중 · 워치를 착용하면 자동 재개됩니다")
        serviceScope.launch {
            runCatching { WearDataLayerService.pushSnapshotToConnectedPhones(this@RecordingService) }
        }
    }

    private fun handleOnWrist() {
        if (!pausedByOffWrist) return
        Log.d("WBB_WRIST", "handleOnWrist: resuming mode=$activeMode")
        if (!hasRecordPermission()) {
            val now = System.currentTimeMillis()
            repository.recordGap(now, now, GapReason.PERMISSION_REVOKED, "Permission lost while off-wrist")
            stopRecordingAndSelf()
            return
        }
        repository.setOffWristWaiting(false)
        requestWearSurfaceUpdates(this)
        repository.setActiveEventLabel(null)
        acquireWakeLock()
        requestAudioFocus()
        activeMode = repository.recordingMode
        startActiveModeLoop()
        serviceScope.launch {
            runCatching { WearDataLayerService.pushSnapshotToConnectedPhones(this@RecordingService) }
        }
    }

    private fun handleBatteryGuardStop(nowMs: Long, batteryPercent: Int) {
        repository.recordGap(nowMs, nowMs, GapReason.BATTERY_GUARD_STOPPED, "Battery $batteryPercent%")
        val appCtx = applicationContext
        serviceScope.launch {
            val handoffSent = runCatching {
                WearDataLayerService.sendBatteryHandoffToConnectedPhones(appCtx, batteryPercent)
            }.getOrDefault(false)
            val notice = if (handoffSent) {
                "워치 배터리 부족 · 폰 인계 요청됨"
            } else {
                "폰 미연결 · 워치 자체 저장 후 종료"
            }
            Log.d("WBB_WRIST", "Battery guard stop ($batteryPercent%): handoffSent=$handoffSent")
            runCatching {
                val manager = appCtx.getSystemService(NotificationManager::class.java)
                val notif = NotificationCompat.Builder(appCtx, CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_stat_recording_dot)
                    .setContentTitle("리스트 블랙박스")
                    .setContentText(notice)
                    .setAutoCancel(true)
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .build()
                manager.notify(NOTIF_ID_BATTERY_STOP, notif)
            }
            stopRecordingAndSelf()
        }
    }

    private fun updateNotificationText(contentText: String) {
        runCatching {
            val manager = getSystemService(NotificationManager::class.java)
            manager.notify(NOTIFICATION_ID, buildNotification(contentText))
        }
    }

    private fun stopRecordingAndSelf() {
        wristMonitor?.stop()
        pausedByOffWrist = false
        repository.setOffWristWaiting(false)
        requestWearSurfaceUpdates(this)
        rotationJob?.cancel()
        rotationJob = null
        val prevJob = eventJob
        eventJob = null
        prevJob?.cancel()
        finalizeActiveEncoderIfAny()
        finalizeCurrentSegment()
        flushOpenGapIfAny()
        repository.updateLiveDbfs(-96.0)
        repository.setRecordingStartEpochMs(null)
        repository.setActiveEventLabel(null)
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

    private fun buildNotification(contentText: String = getString(R.string.notif_recording_text)): Notification {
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
            .setContentText(contentText)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
            .addAction(0, getString(R.string.action_bookmark), bookmarkIntent)
            .addAction(0, getString(R.string.action_stop), stopIntent)
            .build()
    }

    override fun onDestroy() {
        wristMonitor?.stop()
        rotationJob?.cancel()
        rotationJob = null
        val prevJob = eventJob
        eventJob = null
        prevJob?.cancel()
        finalizeActiveEncoderIfAny()
        finalizeCurrentSegment()
        flushOpenGapIfAny()
        repository.setActiveEventLabel(null)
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
        private const val NOTIF_ID_BATTERY_STOP = 1009
        const val ACTION_START = "app.wristblackbox.wear.ACTION_START"
        const val ACTION_STOP = "app.wristblackbox.wear.ACTION_STOP"
        const val ACTION_BOOKMARK = "app.wristblackbox.wear.ACTION_BOOKMARK"
        const val ACTION_RELOAD_SETTINGS = "app.wristblackbox.wear.ACTION_RELOAD_SETTINGS"
        private const val TAG = "WBB_EVENT"

        private const val SEGMENT_DURATION_MS = 5L * 60L * 1000L
        private const val CHECK_INTERVAL_MS = 15L * 1000L
        private const val MIN_CRITICAL_FREE_BYTES = 120L * 1024L * 1024L
        private const val MAX_WAKELOCK_MS = 12L * 60L * 60L * 1000L
    }
}
