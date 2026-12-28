package app.wristblackbox.wear.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.material.Button
import androidx.wear.compose.material.ButtonDefaults
import androidx.wear.compose.material.Chip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.Icon
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Text
import androidx.wear.compose.material.TimeText
import app.wristblackbox.core.model.EventSensitivity
import app.wristblackbox.core.model.RecordingMode
import app.wristblackbox.core.model.SettingsUpdatePayload
import app.wristblackbox.wear.R
import app.wristblackbox.wear.WristBlackBoxWearApp
import app.wristblackbox.wear.recording.RecordingService
import app.wristblackbox.wear.recording.WristWearMonitor
import app.wristblackbox.wear.sync.WearDataLayerService
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

private val WatchOledBlack = Color(0xFF000000)
private val WatchCardBg = Color(0xFF161B24)
private val WatchRecordRed = Color(0xFFF43F5E)
private val WatchPrimaryBlue = Color(0xFF5B8DEF)
private val WatchEmerald = Color(0xFF22C55E)
private val WatchAmber = Color(0xFFF59E0B)
private val WatchTextPrimary = Color(0xFFF8FAFC)
private val WatchTextSecondary = Color(0xFF94A3B8)

/**
 * v1.3 OLED-optimized Wear OS UI:
 * - Pulsing circular hero button with mic/stop vector icon.
 * - Large tabular elapsed recording timer.
 * - Icon-paired battery, storage, and retention badges with 100% localized labels.
 */
class WearMainActivity : ComponentActivity() {
    private val pendingBodySensorRequest = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val repo = (application as WristBlackBoxWearApp).segmentRepository
        if (savedInstanceState == null && intent?.action == ACTION_QUICK_TOGGLE) {
            handleQuickToggle(repo)
        }
        if (intent?.getBooleanExtra(EXTRA_REQUEST_BODY_SENSORS, false) == true) {
            pendingBodySensorRequest.value = true
            intent?.removeExtra(EXTRA_REQUEST_BODY_SENSORS)
        }

        setContent {
            MaterialTheme {
                val snapshot by repo.snapshot.collectAsState()
                val liveDbfs by repo.liveDbfs.collectAsState()
                var consentAccepted by remember { mutableStateOf(repo.consentAccepted) }
                var showSettings by remember { mutableStateOf(false) }
                val context = LocalContext.current
                val uiScope = rememberCoroutineScope()

                fun applyAndSync(payload: SettingsUpdatePayload) {
                    repo.applySettingsUpdate(payload)
                    if (snapshot.isRecording) {
                        context.startService(
                            Intent(context, RecordingService::class.java).apply {
                                action = RecordingService.ACTION_RELOAD_SETTINGS
                            }
                        )
                    }
                    uiScope.launch { WearDataLayerService.pushSnapshotToConnectedPhones(context) }
                }

                val permissions = remember {
                    buildList {
                        add(Manifest.permission.RECORD_AUDIO)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            add(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    }.toTypedArray()
                }
                var hasPermissions by remember {
                    mutableStateOf(
                        permissions.all {
                            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
                        }
                    )
                }
                val launcher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestMultiplePermissions()
                ) { result ->
                    hasPermissions = permissions.all { perm ->
                        result[perm] == true ||
                            ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
                    }
                }
                val bodySensorLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestPermission()
                ) { granted ->
                    if (granted) {
                        repo.wristDetectEnabled = true
                        WearDataLayerService.cancelBodySensorNotification(context)
                        if (snapshot.isRecording) {
                            context.startService(
                                Intent(context, RecordingService::class.java).apply {
                                    action = RecordingService.ACTION_RELOAD_SETTINGS
                                }
                            )
                        }
                        uiScope.launch { WearDataLayerService.pushSnapshotToConnectedPhones(context) }
                    } else {
                        Toast.makeText(context, "착용 감지를 사용하려면 신체 센서 권한이 필요합니다.", Toast.LENGTH_SHORT).show()
                    }
                }

                val triggerBodySensorFromIntent by pendingBodySensorRequest
                LaunchedEffect(consentAccepted, hasPermissions, triggerBodySensorFromIntent) {
                    val hasBodySensors = ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.BODY_SENSORS
                    ) == PackageManager.PERMISSION_GRANTED
                    val sensorAvailable = WristWearMonitor.isSensorAvailable(context)

                    if (triggerBodySensorFromIntent) {
                        pendingBodySensorRequest.value = false
                        if (sensorAvailable && !hasBodySensors) {
                            Toast.makeText(context, "착용/탈착 감지용 신체 센서 권한을 요청합니다.", Toast.LENGTH_SHORT).show()
                            bodySensorLauncher.launch(Manifest.permission.BODY_SENSORS)
                        } else if (hasBodySensors) {
                            WearDataLayerService.cancelBodySensorNotification(context)
                            WearDataLayerService.pushSnapshotToConnectedPhones(context)
                        }
                    } else if (consentAccepted && hasPermissions && sensorAvailable && !hasBodySensors) {
                        val prefs = context.getSharedPreferences(PREFS_UI, Context.MODE_PRIVATE)
                        if (!prefs.getBoolean(KEY_BODY_SENSORS_PROMPTED_ONCE, false)) {
                            prefs.edit().putBoolean(KEY_BODY_SENSORS_PROMPTED_ONCE, true).apply()
                            Toast.makeText(context, "착용 감지를 위해 신체 센서 권한을 한 번 요청합니다.", Toast.LENGTH_SHORT).show()
                            bodySensorLauncher.launch(Manifest.permission.BODY_SENSORS)
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(WatchOledBlack)
                ) {
                    TimeText()
                    when {
                        !consentAccepted -> ConsentScreen {
                            repo.consentAccepted = true
                            consentAccepted = true
                        }
                        !hasPermissions -> PermissionScreen {
                            launcher.launch(permissions)
                        }
                        showSettings -> WatchSettingsScreen(
                            recordingMode = snapshot.recordingMode,
                            eventSensitivity = snapshot.eventSensitivity,
                            wristDetectEnabled = snapshot.wristDetectEnabled,
                            offBodySensorAvailable = snapshot.offBodySensorAvailable,
                            retentionDays = snapshot.retentionDays,
                            batteryGuardPercent = snapshot.batteryGuardPercent,
                            onApplySettings = { payload -> applyAndSync(payload) },
                            onToggleWristDetect = { next ->
                                if (next && ContextCompat.checkSelfPermission(
                                        context,
                                        Manifest.permission.BODY_SENSORS
                                    ) != PackageManager.PERMISSION_GRANTED
                                ) {
                                    Toast.makeText(context, "착용/탈착 감지용 신체 센서 권한을 요청합니다.", Toast.LENGTH_SHORT).show()
                                    bodySensorLauncher.launch(Manifest.permission.BODY_SENSORS)
                                } else {
                                    applyAndSync(SettingsUpdatePayload(wristDetectEnabled = next))
                                }
                            },
                            onClose = { showSettings = false }
                        )
                        else -> ControlScreen(
                            isRecording = snapshot.isRecording,
                            recordingMode = snapshot.recordingMode,
                            eventSensitivity = snapshot.eventSensitivity,
                            liveDbfs = liveDbfs,
                            activeEventLabel = snapshot.activeEventLabel,
                            wristDetectEnabled = snapshot.wristDetectEnabled,
                            offBodySensorAvailable = snapshot.offBodySensorAvailable,
                            isOffWristWaiting = snapshot.isOffWristWaiting,
                            recordingStartEpochMs = snapshot.recordingStartEpochMs,
                            retentionDays = snapshot.retentionDays,
                            batteryPercent = snapshot.batteryPercent,
                            batteryGuardPercent = snapshot.batteryGuardPercent,
                            freeStorageBytes = snapshot.freeStorageBytes,
                            onToggleWristDetect = {
                                val next = !snapshot.wristDetectEnabled
                                if (next && ContextCompat.checkSelfPermission(
                                        context,
                                        Manifest.permission.BODY_SENSORS
                                    ) != PackageManager.PERMISSION_GRANTED
                                ) {
                                    Toast.makeText(context, "착용/탈착 감지용 신체 센서 권한을 요청합니다.", Toast.LENGTH_SHORT).show()
                                    bodySensorLauncher.launch(Manifest.permission.BODY_SENSORS)
                                } else {
                                    repo.wristDetectEnabled = next
                                    if (snapshot.isRecording) {
                                        context.startService(
                                            Intent(context, RecordingService::class.java).apply {
                                                action = RecordingService.ACTION_RELOAD_SETTINGS
                                            }
                                        )
                                    }
                                    uiScope.launch { WearDataLayerService.pushSnapshotToConnectedPhones(context) }
                                }
                            },
                            onToggleRecord = {
                                val action = if (snapshot.isRecording) {
                                    RecordingService.ACTION_STOP
                                } else {
                                    RecordingService.ACTION_START
                                }
                                val intent = Intent(context, RecordingService::class.java).apply {
                                    this.action = action
                                }
                                if (snapshot.isRecording) {
                                    context.startService(intent)
                                } else {
                                    ContextCompat.startForegroundService(context, intent)
                                }
                            },
                            onBookmark = { repo.addBookmark() },
                            onOpenSettings = { showSettings = true }
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == ACTION_QUICK_TOGGLE) {
            val repo = (application as WristBlackBoxWearApp).segmentRepository
            handleQuickToggle(repo)
        }
        if (intent.getBooleanExtra(EXTRA_REQUEST_BODY_SENSORS, false)) {
            pendingBodySensorRequest.value = true
            intent.removeExtra(EXTRA_REQUEST_BODY_SENSORS)
        }
    }

    private fun handleQuickToggle(repo: app.wristblackbox.wear.recording.SegmentRepository) {
        if (!repo.consentAccepted) return
        val hasAudio = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasAudio) return
        val isRec = repo.snapshot.value.isRecording
        val serviceIntent = Intent(this, RecordingService::class.java).apply {
            action = if (isRec) RecordingService.ACTION_STOP else RecordingService.ACTION_START
        }
        if (isRec) {
            startService(serviceIntent)
        } else {
            ContextCompat.startForegroundService(this, serviceIntent)
        }
    }

    companion object {
        const val ACTION_QUICK_TOGGLE = "app.wristblackbox.wear.ACTION_QUICK_TOGGLE"
        const val EXTRA_REQUEST_BODY_SENSORS = "app.wristblackbox.wear.EXTRA_REQUEST_BODY_SENSORS"
        private const val PREFS_UI = "wbb_ui"
        private const val KEY_BODY_SENSORS_PROMPTED_ONCE = "body_sensors_prompted_once"
    }
}

@Composable
private fun ConsentScreen(onAccept: () -> Unit) {
    ScalingLazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item {
            Image(
                painter = painterResource(R.drawable.ic_brand_shield),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(40.dp)
            )
        }
        item {
            Text(
                text = stringResource(R.string.consent_title),
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = WatchTextPrimary,
                textAlign = TextAlign.Center
            )
        }
        item {
            Text(
                text = stringResource(R.string.consent_body),
                fontSize = 12.sp,
                lineHeight = 16.sp,
                color = WatchTextSecondary,
                textAlign = TextAlign.Center
            )
        }
        item {
            Chip(
                onClick = onAccept,
                label = {
                    Text(
                        text = stringResource(R.string.consent_accept),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )
                },
                colors = ChipDefaults.primaryChipColors(
                    backgroundColor = WatchPrimaryBlue,
                    contentColor = WatchOledBlack
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .sizeIn(minHeight = 48.dp)
            )
        }
    }
}

@Composable
private fun PermissionScreen(onGrant: () -> Unit) {
    ScalingLazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Icon(
                painter = painterResource(R.drawable.ic_mic),
                contentDescription = null,
                tint = WatchAmber,
                modifier = Modifier.size(32.dp)
            )
        }
        item {
            Text(
                text = stringResource(R.string.perm_rationale),
                fontSize = 12.sp,
                lineHeight = 16.sp,
                color = WatchTextPrimary,
                textAlign = TextAlign.Center
            )
        }
        item {
            Chip(
                onClick = onGrant,
                label = {
                    Text(
                        text = stringResource(R.string.perm_grant),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )
                },
                colors = ChipDefaults.primaryChipColors(
                    backgroundColor = WatchPrimaryBlue,
                    contentColor = WatchOledBlack
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .sizeIn(minHeight = 48.dp)
            )
        }
    }
}

@Composable
private fun ControlScreen(
    isRecording: Boolean,
    recordingMode: RecordingMode,
    eventSensitivity: EventSensitivity,
    liveDbfs: Double,
    activeEventLabel: String?,
    wristDetectEnabled: Boolean,
    offBodySensorAvailable: Boolean,
    isOffWristWaiting: Boolean,
    recordingStartEpochMs: Long?,
    retentionDays: Int,
    batteryPercent: Int,
    batteryGuardPercent: Int,
    freeStorageBytes: Long,
    onToggleWristDetect: () -> Unit,
    onToggleRecord: () -> Unit,
    onBookmark: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    var elapsedSec by remember { mutableLongStateOf(0L) }
    var bookmarkSaved by remember { mutableStateOf(false) }

    LaunchedEffect(isRecording, recordingStartEpochMs) {
        if (isRecording) {
            while (true) {
                val startMs = recordingStartEpochMs
                elapsedSec = if (startMs != null && startMs > 0L) {
                    ((System.currentTimeMillis() - startMs) / 1000L).coerceAtLeast(0L)
                } else {
                    elapsedSec + 1L
                }
                delay(1000L)
            }
        } else {
            elapsedSec = 0L
            bookmarkSaved = false
        }
    }

    LaunchedEffect(bookmarkSaved) {
        if (bookmarkSaved) {
            delay(1500L)
            bookmarkSaved = false
        }
    }

    val pulseTransition = rememberInfiniteTransition(label = "recordPulse")
    val pulseScale by pulseTransition.animateFloat(
        initialValue = 1f,
        targetValue = if (isRecording) 1.18f else 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulseScale"
    )

    val batteryWarning = batteryPercent <= batteryGuardPercent + 10
    val freeMb = freeStorageBytes / (1024L * 1024L)
    val storageText = if (freeMb >= 1024L) {
        String.format(Locale.getDefault(), "%.1fGB", freeMb / 1024.0)
    } else {
        "${freeMb}MB"
    }

    val isCompactWatch = LocalConfiguration.current.screenHeightDp < 210
    val topInset = if (isCompactWatch) 24.dp else 28.dp
    val bottomInset = if (isCompactWatch) 10.dp else 14.dp
    val heroBoxSize = if (isCompactWatch) 58.dp else 66.dp
    val heroPulseSize = if (isCompactWatch) 54.dp else 61.dp
    val heroBtnSize = if (isCompactWatch) 50.dp else 56.dp
    val chipMinHeight = if (isCompactWatch) 36.dp else 40.dp

    val ambientGlowColor = when {
        isRecording && isOffWristWaiting -> WatchAmber.copy(alpha = 0.24f)
        isRecording -> WatchRecordRed.copy(alpha = 0.24f)
        else -> Color(0xFF3B82F6).copy(alpha = 0.20f)
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.radialGradient(
                    colors = listOf(ambientGlowColor, Color(0xFF0A101B).copy(alpha = 0.55f), WatchOledBlack)
                )
            )
    ) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(start = 12.dp, end = 12.dp, top = topInset, bottom = bottomInset),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        val modeShort = if (recordingMode == RecordingMode.EVENT_TRIGGERED) "이벤트" else "상시"
        val statusText = when {
            isRecording && isOffWristWaiting -> "착용 대기 중"
            isRecording && recordingMode == RecordingMode.EVENT_TRIGGERED ->
                "${formatElapsed(elapsedSec)} · ${activeEventLabel ?: "이벤트"}"
            isRecording -> "${formatElapsed(elapsedSec)} · $modeShort"
            else -> "${stringResource(R.string.status_idle)} · $modeShort"
        }

        Column(
            modifier = Modifier.height(if (isCompactWatch) 36.dp else 40.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                val logoSize = if (isRecording) {
                    if (isCompactWatch) 16.dp else 18.dp
                } else {
                    if (isCompactWatch) 21.dp else 24.dp
                }
                Image(
                    painter = painterResource(R.drawable.ic_brand_shield),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(logoSize)
                )
                Spacer(modifier = Modifier.width(5.dp))
                Text(
                    text = statusText,
                    maxLines = 1,
                    style = TextStyle(
                        fontSize = if (isRecording) 14.sp else 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (isRecording) WatchRecordRed else WatchTextSecondary,
                        fontFeatureSettings = "tnum"
                    )
                )
            }
            if (isRecording && !isOffWristWaiting && recordingMode == RecordingMode.EVENT_TRIGGERED) {
                val isAbove = liveDbfs >= eventSensitivity.thresholdDbfs
                val dbText = String.format(
                    Locale.getDefault(),
                    "%.0f / %.0f dB",
                    liveDbfs,
                    eventSensitivity.thresholdDbfs
                )
                Text(
                    text = dbText,
                    maxLines = 1,
                    style = TextStyle(
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (isAbove) WatchEmerald else WatchTextSecondary,
                        fontFeatureSettings = "tnum"
                    )
                )
            }
        }

        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(heroBoxSize)) {
            if (isRecording) {
                Box(
                    modifier = Modifier
                        .size(heroPulseSize)
                        .scale(pulseScale)
                        .background(WatchRecordRed.copy(alpha = 0.20f), CircleShape)
                        .border(1.5.dp, WatchRecordRed.copy(alpha = 0.50f), CircleShape)
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(heroBtnSize + 10.dp)
                        .border(1.5.dp, Color(0xFF2F3B4D), CircleShape)
                )
                Box(
                    modifier = Modifier
                        .size(heroBtnSize + 4.dp)
                        .border(1.25.dp, Color(0xFF3B82F6).copy(alpha = 0.55f), CircleShape)
                )
            }
            Button(
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onToggleRecord()
                },
                colors = ButtonDefaults.buttonColors(
                    backgroundColor = if (isRecording) WatchRecordRed else WatchPrimaryBlue,
                    contentColor = Color.White
                ),
                modifier = Modifier.size(heroBtnSize)
            ) {
                Icon(
                    painter = painterResource(if (isRecording) R.drawable.ic_stop else R.drawable.ic_mic),
                    contentDescription = stringResource(if (isRecording) R.string.action_stop else R.string.action_start),
                    tint = Color.White,
                    modifier = Modifier.size(28.dp)
                )
            }
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = if (isCompactWatch) 6.dp else 10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (isRecording) {
                    Chip(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onBookmark()
                            bookmarkSaved = true
                        },
                        label = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_bookmark),
                                    contentDescription = null,
                                    tint = if (bookmarkSaved) WatchEmerald else WatchTextPrimary,
                                    modifier = Modifier.size(13.dp)
                                )
                                Spacer(modifier = Modifier.width(3.dp))
                                Text(
                                    text = stringResource(if (bookmarkSaved) R.string.bookmark_saved else R.string.action_bookmark),
                                    fontSize = 10.sp,
                                    maxLines = 1,
                                    fontWeight = FontWeight.Medium,
                                    color = if (bookmarkSaved) WatchEmerald else WatchTextPrimary
                                )
                            }
                        },
                        colors = ChipDefaults.secondaryChipColors(backgroundColor = WatchCardBg),
                        modifier = Modifier
                            .weight(1f)
                            .sizeIn(minHeight = chipMinHeight)
                    )
                }

                Chip(
                    enabled = offBodySensorAvailable,
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onToggleWristDetect()
                    },
                    label = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .background(
                                        color = when {
                                            !offBodySensorAvailable -> WatchAmber
                                            wristDetectEnabled -> WatchEmerald
                                            else -> WatchTextSecondary.copy(alpha = 0.55f)
                                        },
                                        shape = CircleShape
                                    )
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = if (!offBodySensorAvailable) "미지원" else "착용 감지",
                                fontSize = 10.sp,
                                maxLines = 1,
                                fontWeight = FontWeight.Medium,
                                color = if (offBodySensorAvailable) WatchTextPrimary else WatchTextSecondary
                            )
                        }
                    },
                    colors = ChipDefaults.secondaryChipColors(backgroundColor = WatchCardBg),
                    modifier = (if (isRecording) Modifier.weight(1f) else Modifier.fillMaxWidth(0.62f))
                        .sizeIn(minHeight = chipMinHeight)
                        .border(0.85.dp, Color(0xFF2F3B4D), RoundedCornerShape(24.dp))
                )

                Button(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onOpenSettings()
                    },
                    colors = ButtonDefaults.buttonColors(
                        backgroundColor = WatchCardBg,
                        contentColor = WatchTextPrimary
                    ),
                    modifier = Modifier
                        .size(chipMinHeight)
                        .border(0.85.dp, Color(0xFF2F3B4D), CircleShape)
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_settings),
                        contentDescription = "설정",
                        tint = WatchTextPrimary,
                        modifier = Modifier.size(17.dp)
                    )
                }
            }

            Text(
                text = "${batteryPercent}% · $storageText · ${stringResource(R.string.meta_retention_days, retentionDays)}",
                maxLines = 1,
                style = TextStyle(
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (batteryWarning) WatchAmber else WatchTextSecondary.copy(alpha = 0.85f),
                    fontFeatureSettings = "tnum"
                )
            )
        }
    }
    }
}

@Composable
private fun WatchSettingsScreen(
    recordingMode: RecordingMode,
    eventSensitivity: EventSensitivity,
    wristDetectEnabled: Boolean,
    offBodySensorAvailable: Boolean,
    retentionDays: Int,
    batteryGuardPercent: Int,
    onApplySettings: (SettingsUpdatePayload) -> Unit,
    onToggleWristDetect: (Boolean) -> Unit,
    onClose: () -> Unit
) {
    val isCompact = LocalConfiguration.current.screenHeightDp < 210
    val scroll = rememberScrollState()
    Box(modifier = Modifier.fillMaxSize()) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(
                start = 14.dp,
                end = 14.dp,
                top = if (isCompact) 34.dp else 40.dp,
                bottom = 28.dp
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Image(
                painter = painterResource(R.drawable.ic_brand_shield),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(20.dp)
            )
            Text(
                text = "설정",
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = WatchTextPrimary
            )
        }

        WatchSettingSection("상황별 프리셋") {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
                WatchOptionPill(
                    label = "회의·강의",
                    selected = recordingMode == RecordingMode.CONTINUOUS && !wristDetectEnabled,
                    modifier = Modifier.weight(1f)
                ) {
                    onApplySettings(SettingsUpdatePayload(recordingMode = RecordingMode.CONTINUOUS, eventSensitivity = EventSensitivity.MEDIUM, wristDetectEnabled = false))
                }
                WatchOptionPill(
                    label = "일상 보호",
                    selected = recordingMode == RecordingMode.EVENT_TRIGGERED && eventSensitivity == EventSensitivity.MEDIUM && wristDetectEnabled,
                    modifier = Modifier.weight(1f)
                ) {
                    onApplySettings(SettingsUpdatePayload(recordingMode = RecordingMode.EVENT_TRIGGERED, eventSensitivity = EventSensitivity.MEDIUM, wristDetectEnabled = true))
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
                WatchOptionPill(
                    label = "야간·외출",
                    selected = recordingMode == RecordingMode.EVENT_TRIGGERED && eventSensitivity == EventSensitivity.HIGH && wristDetectEnabled,
                    modifier = Modifier.weight(1f)
                ) {
                    onApplySettings(SettingsUpdatePayload(recordingMode = RecordingMode.EVENT_TRIGGERED, eventSensitivity = EventSensitivity.HIGH, wristDetectEnabled = true))
                }
                WatchOptionPill(
                    label = "이동 중",
                    selected = recordingMode == RecordingMode.CONTINUOUS && eventSensitivity == EventSensitivity.LOW && wristDetectEnabled,
                    modifier = Modifier.weight(1f)
                ) {
                    onApplySettings(SettingsUpdatePayload(recordingMode = RecordingMode.CONTINUOUS, eventSensitivity = EventSensitivity.LOW, wristDetectEnabled = true))
                }
            }
        }

        WatchSettingSection("녹음 모드") {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
                WatchOptionPill(
                    label = "상시 녹음",
                    selected = recordingMode == RecordingMode.CONTINUOUS,
                    modifier = Modifier.weight(1f)
                ) { onApplySettings(SettingsUpdatePayload(recordingMode = RecordingMode.CONTINUOUS)) }
                WatchOptionPill(
                    label = "스마트 이벤트",
                    selected = recordingMode == RecordingMode.EVENT_TRIGGERED,
                    modifier = Modifier.weight(1f)
                ) { onApplySettings(SettingsUpdatePayload(recordingMode = RecordingMode.EVENT_TRIGGERED)) }
            }
        }

        WatchSettingSection("감지 민감도") {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
                WatchOptionPill("낮음", eventSensitivity == EventSensitivity.LOW, Modifier.weight(1f)) {
                    onApplySettings(SettingsUpdatePayload(eventSensitivity = EventSensitivity.LOW))
                }
                WatchOptionPill("보통", eventSensitivity == EventSensitivity.MEDIUM, Modifier.weight(1f)) {
                    onApplySettings(SettingsUpdatePayload(eventSensitivity = EventSensitivity.MEDIUM))
                }
                WatchOptionPill("높음", eventSensitivity == EventSensitivity.HIGH, Modifier.weight(1f)) {
                    onApplySettings(SettingsUpdatePayload(eventSensitivity = EventSensitivity.HIGH))
                }
            }
        }

        WatchSettingSection("착용 시 자동") {
            if (!offBodySensorAvailable) {
                Text(
                    text = "미지원",
                    fontSize = 11.sp,
                    color = WatchAmber,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
                    WatchOptionPill("켜짐", wristDetectEnabled, Modifier.weight(1f)) { onToggleWristDetect(true) }
                    WatchOptionPill("꺼짐", !wristDetectEnabled, Modifier.weight(1f)) { onToggleWristDetect(false) }
                }
            }
        }

        WatchSettingSection("보관 기간") {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
                listOf(1, 3, 7).forEach { days ->
                    WatchOptionPill("${days}일", retentionDays == days, Modifier.weight(1f)) {
                        onApplySettings(SettingsUpdatePayload(retentionDays = days))
                    }
                }
            }
        }

        WatchSettingSection("배터리 보호") {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
                listOf(10, 15, 20).forEach { pct ->
                    WatchOptionPill("${pct}%", batteryGuardPercent == pct, Modifier.weight(1f)) {
                        onApplySettings(SettingsUpdatePayload(batteryGuardPercent = pct))
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(4.dp))
        Chip(
            onClick = onClose,
            label = {
                Text(
                    text = "완료",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            colors = ChipDefaults.primaryChipColors(backgroundColor = WatchPrimaryBlue),
            modifier = Modifier
                .fillMaxWidth(0.75f)
                .sizeIn(minHeight = 36.dp)
        )
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(if (isCompact) 32.dp else 38.dp)
            .align(Alignment.TopCenter)
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        WatchOledBlack,
                        WatchOledBlack.copy(alpha = 0.72f),
                        Color.Transparent
                    )
                )
            )
    )
    }
}

@Composable
private fun WatchSettingSection(title: String, content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(WatchCardBg, RoundedCornerShape(12.dp))
            .border(0.75.dp, Color(0xFF2F3B4D), RoundedCornerShape(12.dp))
            .padding(horizontal = 8.dp, vertical = 7.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            text = title,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            color = WatchTextSecondary
        )
        content()
    }
}

@Composable
private fun WatchOptionPill(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Button(
        onClick = onClick,
        colors = ButtonDefaults.buttonColors(
            backgroundColor = if (selected) WatchPrimaryBlue else Color(0xFF1F2735),
            contentColor = if (selected) Color.White else WatchTextPrimary
        ),
        modifier = modifier
            .height(28.dp)
            .border(
                width = 0.75.dp,
                color = if (selected) Color(0xFF60A5FA) else Color(0xFF2F3B4D),
                shape = CircleShape
            )
    ) {
        Text(
            text = label,
            fontSize = 9.sp,
            maxLines = 1,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun StatusPill(iconRes: Int, text: String, tint: Color) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .background(WatchCardBg, RoundedCornerShape(10.dp))
            .padding(horizontal = 6.dp, vertical = 3.dp)
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(11.dp)
        )
        Spacer(modifier = Modifier.width(3.dp))
        Text(
            text = text,
            style = TextStyle(
                fontSize = 11.sp,
                color = tint,
                fontWeight = FontWeight.Medium,
                fontFeatureSettings = "tnum"
            )
        )
    }
}

private fun formatElapsed(totalSeconds: Long): String {
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) {
        String.format(Locale.getDefault(), "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.getDefault(), "%02d:%02d", minutes, seconds)
    }
}
