package app.wristblackbox.mobile.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import android.media.MediaPlayer
import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.core.app.ActivityCompat
import android.widget.Toast
import androidx.fragment.app.FragmentActivity
import app.wristblackbox.mobile.security.AppLockManager
import app.wristblackbox.mobile.audio.WaveformExtractor
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.wristblackbox.core.billing.EntitlementManager
import app.wristblackbox.core.event.EventDetector
import app.wristblackbox.core.model.AudioSegment
import app.wristblackbox.core.model.Bookmark
import app.wristblackbox.core.model.EntitlementState
import app.wristblackbox.core.model.EventSensitivity
import app.wristblackbox.core.model.GapReason
import app.wristblackbox.core.model.RecordingGap
import app.wristblackbox.core.model.RecordingMode
import app.wristblackbox.core.model.RetentionDays
import app.wristblackbox.core.model.SettingsUpdatePayload
import app.wristblackbox.core.model.WatchIndexSnapshot
import app.wristblackbox.mobile.BuildConfig
import app.wristblackbox.mobile.R
import app.wristblackbox.mobile.WristBlackBoxMobileApp
import app.wristblackbox.mobile.data.ImportedClip
import app.wristblackbox.mobile.recording.PhoneRecState
import app.wristblackbox.mobile.recording.PhoneRecordingService
import app.wristblackbox.mobile.recording.PhoneStartReason
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.Date
import java.util.Locale

private sealed interface TimelineEntry {
    val sortTimeMs: Long

    data class SegmentEntry(val segment: AudioSegment) : TimelineEntry {
        override val sortTimeMs: Long get() = segment.startEpochMs
    }

    data class EventGroupEntry(
        val eventId: String,
        val eventNumber: Int,
        val parts: List<AudioSegment>
    ) : TimelineEntry {
        override val sortTimeMs: Long get() = parts.maxOfOrNull { it.startEpochMs } ?: 0L
    }

    data class GapEntry(val gap: RecordingGap) : TimelineEntry {
        override val sortTimeMs: Long get() = gap.startEpochMs
    }

    data class BookmarkEntry(val bookmark: Bookmark) : TimelineEntry {
        override val sortTimeMs: Long get() = bookmark.timestampEpochMs
    }
}

class MainActivity : FragmentActivity() {
    private val pendingHandoffNonce = mutableIntStateOf(0)
    private val isAppLocked = mutableStateOf(false)
    private val appLockEnabledState = mutableStateOf(false)
    private var lastBackgroundAtMs: Long = 0L

    override fun onStart() {
        super.onStart()
        val enabled = AppLockManager.isEnabled(this)
        appLockEnabledState.value = enabled
        if (enabled && lastBackgroundAtMs > 0L) {
            val awayMs = System.currentTimeMillis() - lastBackgroundAtMs
            if (awayMs > AppLockManager.BACKGROUND_GRACE_MS) {
                isAppLocked.value = true
            }
        }
    }

    override fun onStop() {
        super.onStop()
        lastBackgroundAtMs = System.currentTimeMillis()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(PhoneRecordingService.EXTRA_START_PHONE_HANDOFF, false)) {
            pendingHandoffNonce.intValue += 1
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as WristBlackBoxMobileApp
        val prefs = getSharedPreferences("wbb_mobile_prefs", Context.MODE_PRIVATE)
        val initialLockEnabled = AppLockManager.isEnabled(this)
        appLockEnabledState.value = initialLockEnabled
        if (savedInstanceState == null && initialLockEnabled) {
            isAppLocked.value = true
        }

        setContent {
            WristBlackBoxTheme {
                var consentAccepted by remember {
                    mutableStateOf(prefs.getBoolean("consent_accepted", false))
                }
                val snapshot by app.syncClient.snapshot.collectAsState()
                val syncStatus by app.syncClient.syncStatus.collectAsState()
                val isTransferring by app.syncClient.isTransferring.collectAsState()
                val lastFailedRequest by app.syncClient.lastFailedRequest.collectAsState()
                val clips by app.clipStore.clips.collectAsState()
                val entitlement by app.billingRepository.entitlement.collectAsState()
                val price by app.billingRepository.formattedPrice.collectAsState()
                val billingStatus by app.billingRepository.billingStatus.collectAsState()
                val debugProOverride by app.billingRepository.debugProOverride.collectAsState()
                val safFolderName by app.safBackupStore.folderDisplayName.collectAsState()
                val safAutoSave by app.safBackupStore.autoSaveEnabled.collectAsState()
                val phoneRecPrefs = remember { getSharedPreferences("wbb_phone_rec", Context.MODE_PRIVATE) }
                var primaryDevice by remember { mutableStateOf(phoneRecPrefs.getString("primary_device", "WATCH") ?: "WATCH") }
                var batteryHandoffEnabled by remember { mutableStateOf(phoneRecPrefs.getBoolean("battery_handoff_enabled", false)) }
                val isPhoneActiveSession by PhoneRecordingService.isActiveSession.collectAsState()
                val phoneRecState by PhoneRecordingService.recState.collectAsState()
                val phoneStartReason by PhoneRecordingService.startReason.collectAsState()
                var showMicSettingsDialog by remember { mutableStateOf(false) }
                var notifWarningShown by remember { mutableStateOf(false) }
                val phoneNotifLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestPermission()
                ) { granted ->
                    if (!granted && !notifWarningShown) {
                        notifWarningShown = true
                        Toast.makeText(
                            this@MainActivity,
                            "알림 권한이 꺼져 있어 상단바 녹음 표시·중지 버튼이 보이지 않을 수 있습니다.",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
                fun requestNotificationPermissionIfNeeded() {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        val hasNotif = ContextCompat.checkSelfPermission(
                            this@MainActivity,
                            Manifest.permission.POST_NOTIFICATIONS
                        ) == PackageManager.PERMISSION_GRANTED
                        if (!hasNotif) {
                            phoneNotifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    }
                }
                fun resolveManualPhoneStartReason(): PhoneStartReason = when {
                    phoneRecState == PhoneRecState.BLOCKED_BG_MIC -> PhoneStartReason.BATTERY_HANDOFF
                    primaryDevice == "DUAL" -> PhoneStartReason.DUAL_BACKUP
                    else -> PhoneStartReason.MANUAL
                }
                fun startPhoneRecordingWithFeedback(reason: PhoneStartReason) {
                    PhoneRecordingService.cancelHandoffFallbackNotification(this@MainActivity)
                    PhoneRecordingService.start(this@MainActivity, reason)
                    val isWatchDisconnected = snapshot == null || syncStatus.contains("워치 연결")
                    if (reason == PhoneStartReason.DUAL_BACKUP && isWatchDisconnected) {
                        Toast.makeText(
                            this@MainActivity,
                            "워치 미연결 상태라 폰 단독으로 녹음합니다.",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    requestNotificationPermissionIfNeeded()
                }
                val phoneAudioLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestPermission()
                ) { granted ->
                    if (granted) {
                        startPhoneRecordingWithFeedback(resolveManualPhoneStartReason())
                        Toast.makeText(this@MainActivity, "폰 녹음을 시작합니다.", Toast.LENGTH_SHORT).show()
                    } else {
                        val permanentlyDenied = !ActivityCompat.shouldShowRequestPermissionRationale(
                            this@MainActivity,
                            Manifest.permission.RECORD_AUDIO
                        )
                        if (permanentlyDenied) {
                            showMicSettingsDialog = true
                        } else {
                            Toast.makeText(
                                this@MainActivity,
                                "폰 녹음을 사용하려면 마이크 권한이 필요합니다.",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
                if (showMicSettingsDialog) {
                    AlertDialog(
                        onDismissRequest = { showMicSettingsDialog = false },
                        title = { Text("마이크 권한 필요") },
                        text = { Text("마이크 권한이 차단되어 있습니다. 앱 설정에서 허용해 주세요.") },
                        confirmButton = {
                            Button(
                                onClick = {
                                    showMicSettingsDialog = false
                                    val settingsIntent = Intent(
                                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                        Uri.fromParts("package", packageName, null)
                                    )
                                    runCatching { startActivity(settingsIntent) }
                                }
                            ) {
                                Text("설정으로 이동")
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { showMicSettingsDialog = false }) {
                                Text("취소")
                            }
                        }
                    )
                }
                // Handle one-tap fallback notification launch (cold start & SINGLE_TOP onNewIntent)
                val handoffNonce by pendingHandoffNonce
                LaunchedEffect(handoffNonce) {
                    if (intent?.getBooleanExtra(PhoneRecordingService.EXTRA_START_PHONE_HANDOFF, false) == true) {
                        intent.removeExtra(PhoneRecordingService.EXTRA_START_PHONE_HANDOFF)
                        val hasMic = ContextCompat.checkSelfPermission(
                            this@MainActivity,
                            Manifest.permission.RECORD_AUDIO
                        ) == PackageManager.PERMISSION_GRANTED
                        if (hasMic) {
                            PhoneRecordingService.cancelHandoffFallbackNotification(this@MainActivity)
                            PhoneRecordingService.start(this@MainActivity, PhoneStartReason.BATTERY_HANDOFF)
                            Toast.makeText(this@MainActivity, "워치 배터리 인계로 폰 녹음을 시작합니다.", Toast.LENGTH_LONG).show()
                        } else {
                            phoneAudioLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    }
                }
                val uiScope = rememberCoroutineScope()
                val folderPickerLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.OpenDocumentTree()
                ) { uri ->
                    if (uri != null) {
                        val res = app.safBackupStore.saveFolderUri(uri)
                        val msg = res.fold(
                            onSuccess = { name -> "저장 폴더가 연결되었습니다: $name" },
                            onFailure = { "폴더 권한을 저장하지 못했습니다. 다시 선택해 주세요." }
                        )
                        Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                    }
                }
                var selectedTab by remember { mutableIntStateOf(0) }
                var sliceTargetPart by remember { mutableStateOf<AudioSegment?>(null) }

                DisposableEffect(Unit) {
                    app.syncClient.startListening()
                    app.billingRepository.connectAndRefresh()
                    onDispose { app.syncClient.stopListening() }
                }

                val locked by isAppLocked
                val appLockEnabled by appLockEnabledState
                LaunchedEffect(locked, appLockEnabled) {
                    if (locked && appLockEnabled) {
                        AppLockManager.authenticate(
                            activity = this@MainActivity,
                            onSuccess = { isAppLocked.value = false },
                            onError = { /* keep lock screen visible for retry */ }
                        )
                    }
                }

                if (locked && appLockEnabled) {
                    AppLockOverlay(
                        onUnlock = {
                            AppLockManager.authenticate(
                                activity = this@MainActivity,
                                onSuccess = { isAppLocked.value = false },
                                onError = { msg ->
                                    Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                                }
                            )
                        }
                    )
                } else if (!consentAccepted) {
                    MobileConsentScreen {
                        prefs.edit().putBoolean("consent_accepted", true).apply()
                        consentAccepted = true
                    }
                } else {
                    Scaffold(
                        containerColor = AppColors.Background,
                        bottomBar = {
                            NavigationBar(containerColor = AppColors.Surface) {
                                NavigationBarItem(
                                    selected = selectedTab == 0,
                                    onClick = { selectedTab = 0 },
                                    icon = {
                                        Icon(
                                            painter = painterResource(R.drawable.ic_timeline),
                                            contentDescription = null,
                                            modifier = Modifier.size(22.dp)
                                        )
                                    },
                                    label = { Text(stringResource(R.string.tab_timeline)) },
                                    colors = navItemColors()
                                )
                                NavigationBarItem(
                                    selected = selectedTab == 1,
                                    onClick = { selectedTab = 1 },
                                    icon = {
                                        Icon(
                                            painter = painterResource(R.drawable.ic_library),
                                            contentDescription = null,
                                            modifier = Modifier.size(22.dp)
                                        )
                                    },
                                    label = { Text(stringResource(R.string.tab_clips)) },
                                    colors = navItemColors()
                                )
                                NavigationBarItem(
                                    selected = selectedTab == 2,
                                    onClick = { selectedTab = 2 },
                                    icon = {
                                        Icon(
                                            painter = painterResource(R.drawable.ic_settings),
                                            contentDescription = null,
                                            modifier = Modifier.size(22.dp)
                                        )
                                    },
                                    label = { Text(stringResource(R.string.tab_settings)) },
                                    colors = navItemColors()
                                )
                            }
                        }
                    ) { innerPadding ->
                        Surface(
                            color = AppColors.Background,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(innerPadding)
                        ) {
                            Column(modifier = Modifier.fillMaxSize()) {
                                BrandHeaderBar()
                                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                                    when (selectedTab) {
                                0 -> TimelineTab(
                                    snapshot = snapshot,
                                    syncStatus = syncStatus,
                                    isTransferring = isTransferring,
                                    hasFailedExport = lastFailedRequest != null,
                                    entitlement = entitlement,
                                    onRefresh = { app.syncClient.requestIndexRefresh() },
                                    onRetryExport = { app.syncClient.retryLastExport() },
                                    onAddBookmark = { app.syncClient.addRemoteBookmark("체크핀") },
                                    onExportRange = { startMs, endMs ->
                                        val durationMs = (endMs - startMs).coerceAtLeast(0L)
                                        if (EntitlementManager.canExportDuration(durationMs, entitlement)) {
                                            app.syncClient.requestSelectiveExport(startMs, endMs)
                                        } else {
                                            Toast.makeText(this@MainActivity, "30분 초과 구간 추출은 Pro 전용입니다.", Toast.LENGTH_SHORT).show()
                                            selectedTab = 2
                                        }
                                    },
                                    onExportPartSlice = { part ->
                                        val durationMs = (part.endEpochMs - part.startEpochMs).coerceAtLeast(0L)
                                        if (EntitlementManager.canExportDuration(durationMs, entitlement)) {
                                            app.syncClient.requestSelectiveExport(part.startEpochMs, part.endEpochMs)
                                        } else {
                                            sliceTargetPart = part
                                        }
                                    },
                                    onExportEvent = { eventId, label, parts ->
                                        val totalDurationMs = parts.sumOf { it.durationMs }
                                        if (EntitlementManager.canExportDuration(totalDurationMs, entitlement)) {
                                            app.syncClient.requestEventExport(eventId, label, parts)
                                        } else {
                                            Toast.makeText(this@MainActivity, "30분 초과 이벤트 일괄 추출은 Pro 전용입니다.", Toast.LENGTH_SHORT).show()
                                            selectedTab = 2
                                        }
                                    },
                                    onTogglePin = { seg ->
                                        if (EntitlementManager.canPinSegments(entitlement)) {
                                            app.syncClient.togglePin(seg.id, !seg.pinned)
                                        } else {
                                            selectedTab = 2
                                        }
                                    }
                                )
                                1 -> ImportedClipsTab(
                                    clips = clips,
                                    bookmarks = snapshot?.bookmarks.orEmpty(),
                                    resolveFile = { app.clipStore.resolveFile(it) },
                                    onShare = { clip ->
                                        startActivity(
                                            Intent.createChooser(
                                                app.clipStore.buildShareIntent(clip),
                                                "오디오 클립 공유"
                                            )
                                        )
                                    },
                                    onSaveToFolder = { clip ->
                                        val file = app.clipStore.resolveFile(clip)
                                        val displayName = app.safBackupStore.buildClipDisplayName(
                                            clip.startEpochMs,
                                            clip.eventLabel
                                        )
                                        uiScope.launch {
                                            val result = withContext(Dispatchers.IO) {
                                                app.safBackupStore.copyClipToFolder(file, displayName)
                                            }
                                            val msg = result.fold(
                                                onSuccess = { "폴더로 저장했습니다: $displayName" },
                                                onFailure = { it.message ?: "폴더로 저장하지 못했습니다." }
                                            )
                                            Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                                        }
                                    },
                                    onShareIntegrity = { clip ->
                                        startActivity(
                                            Intent.createChooser(
                                                app.clipStore.buildIntegrityShareIntent(clip),
                                                "원본 무결성 정보 공유"
                                            )
                                        )
                                    },
                                    onDelete = { clip -> app.clipStore.deleteClip(clip) }
                                )
                                2 -> SettingsAndProTab(
                                    snapshot = snapshot,
                                    syncStatus = syncStatus,
                                    entitlement = entitlement,
                                    formattedPrice = price,
                                    billingStatus = billingStatus,
                                    onSelectRetention = { days ->
                                        if (EntitlementManager.canUseRetention(days, entitlement)) {
                                            app.syncClient.updateWatchSettings(
                                                SettingsUpdatePayload(retentionDays = days.days)
                                            )
                                        }
                                    },
                                    onSelectBatteryGuard = { percent ->
                                        if (EntitlementManager.canConfigureBatteryGuard(entitlement)) {
                                            app.syncClient.updateWatchSettings(
                                                SettingsUpdatePayload(batteryGuardPercent = percent)
                                            )
                                        }
                                    },
                                    onSelectRecordingMode = { mode ->
                                        app.syncClient.updateWatchSettings(
                                            SettingsUpdatePayload(recordingMode = mode)
                                        )
                                    },
                                    onSelectEventSensitivity = { sensitivity ->
                                        app.syncClient.updateWatchSettings(
                                            SettingsUpdatePayload(eventSensitivity = sensitivity)
                                        )
                                    },
                                    onSelectWristDetect = { enabled ->
                                        app.syncClient.updateWatchSettings(
                                            SettingsUpdatePayload(wristDetectEnabled = enabled)
                                        )
                                    },
                                    safFolderName = safFolderName,
                                    safAutoSave = safAutoSave,
                                    onPickSafFolder = { folderPickerLauncher.launch(null) },
                                    onClearSafFolder = {
                                        app.safBackupStore.clearFolder()
                                        Toast.makeText(this@MainActivity, "저장 폴더 연결을 해제했습니다.", Toast.LENGTH_SHORT).show()
                                    },
                                    onToggleSafAutoSave = { enabled ->
                                        app.safBackupStore.setAutoSaveEnabled(enabled)
                                    },
                                    onApplyPreset = { payload, label ->
                                        app.syncClient.updateWatchSettings(payload)
                                        Toast.makeText(this@MainActivity, "프리셋 적용: $label", Toast.LENGTH_SHORT).show()
                                    },
                                    primaryDevice = primaryDevice,
                                    onSelectPrimaryDevice = { mode ->
                                        primaryDevice = mode
                                        phoneRecPrefs.edit().putString("primary_device", mode).apply()
                                    },
                                    batteryHandoffEnabled = batteryHandoffEnabled,
                                    onToggleBatteryHandoff = { enabled ->
                                        batteryHandoffEnabled = enabled
                                        phoneRecPrefs.edit().putBoolean("battery_handoff_enabled", enabled).apply()
                                    },
                                    isPhoneRecording = isPhoneActiveSession,
                                    phoneRecState = phoneRecState,
                                    phoneStartReason = phoneStartReason,
                                    onTogglePhoneRecording = {
                                        if (isPhoneActiveSession) {
                                            PhoneRecordingService.stop(this@MainActivity)
                                            Toast.makeText(this@MainActivity, "폰 녹음을 저장했습니다.", Toast.LENGTH_SHORT).show()
                                        } else {
                                            val hasMic = ContextCompat.checkSelfPermission(
                                                this@MainActivity,
                                                Manifest.permission.RECORD_AUDIO
                                            ) == PackageManager.PERMISSION_GRANTED
                                            if (hasMic) {
                                                startPhoneRecordingWithFeedback(resolveManualPhoneStartReason())
                                            } else {
                                                phoneAudioLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                            }
                                        }
                                    },
                                    appLockEnabled = appLockEnabled,
                                    onToggleAppLock = { target ->
                                        if (!AppLockManager.canAuthenticate(this@MainActivity)) {
                                            Toast.makeText(
                                                this@MainActivity,
                                                "기기 보안 잠금(지문/PIN)을 먼저 설정해 주세요",
                                                Toast.LENGTH_LONG
                                            ).show()
                                            AppLockManager.setEnabled(this@MainActivity, false)
                                            appLockEnabledState.value = false
                                        } else {
                                            AppLockManager.authenticate(
                                                activity = this@MainActivity,
                                                title = if (target) "앱 잠금 켜기" else "앱 잠금 끄기",
                                                subtitle = "설정을 변경하려면 본인 확인이 필요합니다",
                                                onSuccess = {
                                                    AppLockManager.setEnabled(this@MainActivity, target)
                                                    appLockEnabledState.value = target
                                                    isAppLocked.value = false
                                                    Toast.makeText(
                                                        this@MainActivity,
                                                        if (target) "앱 잠금이 활성화되었습니다." else "앱 잠금이 해제되었습니다.",
                                                        Toast.LENGTH_SHORT
                                                    ).show()
                                                },
                                                onError = { msg ->
                                                    Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                                                }
                                            )
                                        }
                                    },
                                    debugProOverride = debugProOverride,
                                    onToggleDebugProOverride = { enabled ->
                                        app.billingRepository.setDebugProOverride(enabled)
                                    },
                                    onPurchasePro = { app.billingRepository.launchProPurchase(this@MainActivity) },
                                    onRestore = { app.billingRepository.restorePurchases() }
                                )
                                    }
                                }
                            }
                        }
                    }
                    sliceTargetPart?.let { target ->
                        FreeSlicePickerDialog(
                            part = target,
                            onSelectWindow = { startMs, endMs ->
                                sliceTargetPart = null
                                app.syncClient.requestSelectiveExport(startMs, endMs)
                            },
                            onUpgradeToPro = {
                                sliceTargetPart = null
                                selectedTab = 2
                            },
                            onDismiss = { sliceTargetPart = null }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun navItemColors() = NavigationBarItemDefaults.colors(
    selectedIconColor = AppColors.Primary,
    selectedTextColor = AppColors.Primary,
    unselectedIconColor = AppColors.TextSecondary,
    unselectedTextColor = AppColors.TextSecondary,
    indicatorColor = AppColors.Primary.copy(alpha = 0.16f)
)

@Composable
private fun MobileConsentScreen(onAccept: () -> Unit) {
    Surface(color = AppColors.Background, modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .size(72.dp)
                    .background(AppColors.Primary.copy(alpha = 0.16f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_shield),
                    contentDescription = null,
                    tint = AppColors.Primary,
                    modifier = Modifier.size(38.dp)
                )
            }
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = "리스트 블랙박스",
                style = MaterialTheme.typography.headlineMedium,
                color = AppColors.TextPrimary
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.consent_title),
                style = MaterialTheme.typography.titleMedium,
                color = AppColors.Primary
            )
            Spacer(modifier = Modifier.height(20.dp))
            Card(
                colors = CardDefaults.cardColors(containerColor = AppColors.Surface),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, AppColors.Border, RoundedCornerShape(16.dp))
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    ConsentBullet(R.drawable.ic_lock, "외부 클라우드·광고·분석 서버로 음성을 보내지 않습니다.")
                    ConsentBullet(R.drawable.ic_watch, "녹음은 워치 내부 순환 버퍼(1·3·7일)에만 안전하게 저장됩니다.")
                    ConsentBullet(R.drawable.ic_verified, "선택한 구간만 원본 훼손 여부 검증 후 폰으로 가져옵니다.")
                    ConsentBullet(R.drawable.ic_warning, "통신비밀보호법 등 거주 지역의 녹음·동의 법령을 꼭 준수하세요.")
                }
            }
            Spacer(modifier = Modifier.height(24.dp))
            Button(
                onClick = onAccept,
                colors = ButtonDefaults.buttonColors(containerColor = AppColors.Primary),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_check),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.consent_cta),
                    style = MaterialTheme.typography.labelLarge
                )
            }
        }
    }
}

@Composable
private fun ConsentBullet(iconRes: Int, text: String) {
    Row(verticalAlignment = Alignment.Top) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            tint = AppColors.Emerald,
            modifier = Modifier
                .padding(top = 2.dp)
                .size(18.dp)
        )
        Spacer(modifier = Modifier.width(10.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = AppColors.TextPrimary
        )
    }
}

@Composable
private fun TimelineTab(
    snapshot: WatchIndexSnapshot?,
    syncStatus: String,
    isTransferring: Boolean,
    hasFailedExport: Boolean,
    entitlement: EntitlementState,
    onRefresh: () -> Unit,
    onRetryExport: () -> Unit,
    onAddBookmark: () -> Unit,
    onExportRange: (Long, Long) -> Unit,
    onExportPartSlice: (AudioSegment) -> Unit,
    onExportEvent: (String, String, List<AudioSegment>) -> Unit,
    onTogglePin: (AudioSegment) -> Unit
) {
    val timeFmt = remember { SimpleDateFormat("M월 d일 HH:mm", Locale.KOREA) }
    val shortTimeFmt = remember { SimpleDateFormat("HH:mm", Locale.KOREA) }
    var rangeStartSeg by remember { mutableStateOf<AudioSegment?>(null) }

    var timeFilter by remember { mutableStateOf(TimeOfDayFilter.ALL) }
    var sortNewestFirst by remember { mutableStateOf(true) }
    val timelineEntries = remember(snapshot, timeFilter, sortNewestFirst) {
        if (snapshot == null) {
            emptyList()
        } else {
            val eventGroups = snapshot.segments
                .filter { !it.eventId.isNullOrBlank() }
                .groupBy { it.eventId!! }
            val continuousSegments = snapshot.segments.filter { it.eventId.isNullOrBlank() }
            buildList {
                eventGroups.forEach { (eventId, parts) ->
                    val sortedParts = parts.sortedBy { it.partIndex ?: 1 }
                    val eventNum = sortedParts.firstOrNull()?.eventNumber ?: 1
                    add(TimelineEntry.EventGroupEntry(eventId, eventNum, sortedParts))
                }
                continuousSegments.forEach { add(TimelineEntry.SegmentEntry(it)) }
                mergeSilenceGaps(snapshot.gaps).forEach { add(TimelineEntry.GapEntry(it)) }
                snapshot.bookmarks.forEach { add(TimelineEntry.BookmarkEntry(it)) }
            }.sortedByDescending { it.sortTimeMs }
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = AppColors.Surface),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, AppColors.Border, RoundedCornerShape(16.dp))
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            val isRec = snapshot?.isRecording == true
                            val isOffWristWait = isRec && snapshot?.isOffWristWaiting == true
                            val isEventWatch = isRec && !isOffWristWait && snapshot?.recordingMode == RecordingMode.EVENT_TRIGGERED
                            val statusColor = when {
                                isOffWristWait -> AppColors.Amber
                                isRec -> AppColors.RecordRed
                                else -> AppColors.Primary
                            }
                            val statusIcon = when {
                                isOffWristWait -> R.drawable.ic_watch
                                isRec -> R.drawable.ic_mic
                                else -> R.drawable.ic_watch
                            }
                            val statusHeadline = when {
                                isOffWristWait -> "착용 대기 중"
                                isEventWatch -> "스마트 이벤트 감시 중"
                                isRec -> "워치 녹음 중"
                                else -> "워치 대기 중"
                            }
                            val statusSubtitle = if (isOffWristWait) {
                                val count = snapshot?.segments?.size ?: 0
                                if (count > 0) "착용하면 자동 재개 · 저장된 녹음 ${count}개" else "연결 완료 · 착용하면 자동 재개"
                            } else {
                                syncStatus
                            }
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .background(
                                        statusColor.copy(alpha = 0.16f),
                                        CircleShape
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    painter = painterResource(statusIcon),
                                    contentDescription = null,
                                    tint = statusColor,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Column {
                                Text(
                                    text = statusHeadline,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = if (isOffWristWait || isRec) statusColor else AppColors.TextPrimary
                                )
                                Text(
                                    text = statusSubtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = AppColors.TextSecondary
                                )
                            }
                        }
                        IconButton(onClick = onRefresh) {
                            Icon(
                                painter = painterResource(R.drawable.ic_refresh),
                                contentDescription = stringResource(R.string.sync_refresh),
                                tint = AppColors.Primary
                            )
                        }
                    }

                    snapshot?.let { s ->
                        Spacer(modifier = Modifier.height(12.dp))
                        val freeMb = s.freeStorageBytes / (1024L * 1024L)
                        val freeText = if (freeMb >= 1024L) {
                            String.format(Locale.KOREA, "%.1fGB 여유", freeMb / 1024.0)
                        } else {
                            "${freeMb}MB 여유"
                        }
                        val modeText = when {
                            s.recordingMode == RecordingMode.CONTINUOUS -> "상시 녹음"
                            else -> {
                                val active = s.activeEventLabel?.takeIf { it.isNotBlank() && !(!s.isOffWristWaiting && it == "착용 대기 중") }
                                if (active != null) "스마트 이벤트 · $active" else "스마트 이벤트"
                            }
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            InfoChip(
                                iconRes = R.drawable.ic_mic,
                                text = modeText,
                                tint = if (s.recordingMode == RecordingMode.EVENT_TRIGGERED) AppColors.Primary else AppColors.TextPrimary
                            )
                            if (s.isOffWristWaiting && !s.isRecording) {
                                InfoChip(
                                    iconRes = R.drawable.ic_watch,
                                    text = "착용 대기 중",
                                    tint = AppColors.Amber
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "배터리 ${s.batteryPercent}% · $freeText · ${s.retentionDays}일 보관",
                            style = TextStyle(
                                fontSize = 12.sp,
                                color = if (s.batteryPercent <= s.batteryGuardPercent + 10) AppColors.Amber else AppColors.TextSecondary,
                                fontFeatureSettings = "tnum"
                            )
                        )
                        if (s.isRecording) {
                            Spacer(modifier = Modifier.height(10.dp))
                            TextButton(
                                onClick = onAddBookmark,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(AppColors.SurfaceVariant, RoundedCornerShape(10.dp))
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_bookmark),
                                    contentDescription = null,
                                    tint = AppColors.Emerald,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("지금 체크핀", color = AppColors.TextPrimary)
                            }
                        }
                    }

                    if (isTransferring) {
                        Spacer(modifier = Modifier.height(10.dp))
                        LinearProgressIndicator(
                            color = AppColors.Primary,
                            trackColor = AppColors.SurfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(4.dp))
                        )
                    }

                    if (hasFailedExport && !isTransferring) {
                        Spacer(modifier = Modifier.height(10.dp))
                        OutlinedButton(
                            onClick = onRetryExport,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_retry),
                                contentDescription = null,
                                tint = AppColors.Amber,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.retry_transfer), color = AppColors.Amber)
                        }
                    }
                }
            }
        }

        snapshot?.segments?.takeIf { it.isNotEmpty() }?.let { allSegs ->
            item {
                val latestEndMs = allSegs.maxOf { it.endEpochMs }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "빠른 내보내기",
                        style = MaterialTheme.typography.bodySmall,
                        color = AppColors.TextSecondary
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                    listOf(15, 30, 60).forEach { minutes ->
                        val label = if (minutes == 60) "최근 1시간" else "최근 ${minutes}분"
                        FilterChip(
                            selected = false,
                            enabled = !isTransferring,
                            onClick = {
                                val startMs = (latestEndMs - minutes * 60_000L).coerceAtLeast(0L)
                                onExportRange(startMs, latestEndMs)
                            },
                            label = { Text(label) },
                            colors = FilterChipDefaults.filterChipColors(
                                containerColor = AppColors.Surface,
                                labelColor = AppColors.TextPrimary
                            )
                        )
                    }
                    }
                }
            }
        }

        rangeStartSeg?.let { startSeg ->
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = AppColors.Primary.copy(alpha = 0.14f)),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, AppColors.Primary.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                            Icon(
                                painter = painterResource(R.drawable.ic_range),
                                contentDescription = null,
                                tint = AppColors.Primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.range_banner, shortTimeFmt.format(Date(startSeg.startEpochMs))),
                                style = MaterialTheme.typography.bodySmall,
                                color = AppColors.TextPrimary
                            )
                        }
                        IconButton(onClick = { rangeStartSeg = null }, modifier = Modifier.size(32.dp)) {
                            Icon(
                                painter = painterResource(R.drawable.ic_close),
                                contentDescription = stringResource(R.string.cancel),
                                tint = AppColors.TextSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }

        item {
            TimeAndSortFilterRow(
                selectedTime = timeFilter,
                onSelectTime = { timeFilter = it },
                newestFirst = sortNewestFirst,
                onToggleSort = { sortNewestFirst = !sortNewestFirst }
            )
        }

        val filteredTimeline = timelineEntries.filter { matchesTimeOfDay(it.sortTimeMs, timeFilter) }
        val displayedTimeline = if (sortNewestFirst) {
            filteredTimeline.sortedByDescending { it.sortTimeMs }
        } else {
            filteredTimeline.sortedBy { it.sortTimeMs }
        }

        if (displayedTimeline.isEmpty()) {
            item {
                BrandEmptyState(
                    message = stringResource(R.string.empty_timeline)
                )
            }
        } else {
            items(
                items = displayedTimeline,
                key = { entry ->
                    when (entry) {
                        is TimelineEntry.EventGroupEntry -> "evt_${entry.eventId}"
                        is TimelineEntry.SegmentEntry -> "seg_${entry.segment.id}"
                        is TimelineEntry.GapEntry -> "gap_${entry.gap.id}"
                        is TimelineEntry.BookmarkEntry -> "bm_${entry.bookmark.id}"
                    }
                }
            ) { entry ->
                when (entry) {
                    is TimelineEntry.GapEntry -> {
                        val gap = entry.gap
                        val isSilence = gap.reason == GapReason.SILENCE_SKIPPED
                        val gapAccent = if (isSilence) AppColors.TextSecondary else AppColors.Amber
                        val gapIcon = if (isSilence) R.drawable.ic_pause else R.drawable.ic_warning
                        val gapPrefix = if (isSilence) "무음 대기" else "녹음 공백 · ${gapLabelKo(gap.reason)}"
                        AccentTimelineCard(accentColor = gapAccent) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    painter = painterResource(gapIcon),
                                    contentDescription = null,
                                    tint = gapAccent,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Column {
                                    Text(
                                        text = gapPrefix,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = gapAccent
                                    )
                                    Text(
                                        text = formatRangeLabel(gap.startEpochMs, gap.endEpochMs, timeFmt, shortTimeFmt),
                                        style = TextStyle(
                                            fontSize = 12.sp,
                                            color = AppColors.TextSecondary,
                                            fontFeatureSettings = "tnum"
                                        )
                                    )
                                }
                            }
                        }
                    }
                    is TimelineEntry.BookmarkEntry -> {
                        val bm = entry.bookmark
                        AccentTimelineCard(accentColor = AppColors.Emerald) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_bookmark),
                                        contentDescription = null,
                                        tint = AppColors.Emerald,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = localizeBookmarkLabel(bm.label),
                                        style = MaterialTheme.typography.titleSmall,
                                        color = AppColors.Emerald
                                    )
                                }
                                Text(
                                    text = timeFmt.format(Date(bm.timestampEpochMs)),
                                    style = TextStyle(
                                        fontSize = 12.sp,
                                        color = AppColors.TextSecondary,
                                        fontFeatureSettings = "tnum"
                                    )
                                )
                            }
                        }
                    }
                    is TimelineEntry.EventGroupEntry -> {
                        val eventParts = entry.parts
                        val firstPart = eventParts.first()
                        val lastPart = eventParts.last()
                        val totalDurationMin = (eventParts.sumOf { it.durationMs } / 60_000L).coerceAtLeast(1L)
                        val totalSizeMb = eventParts.sumOf { it.sizeBytes } / (1024.0 * 1024.0)
                        val baseLabel = EventDetector.formatEventLabel(entry.eventNumber)
                        val headerTitle = if (eventParts.size > 1) {
                            "$baseLabel · ${eventParts.size}개 파트 (약 ${totalDurationMin}분)"
                        } else {
                            baseLabel
                        }
                        val anyPinned = eventParts.any { it.pinned }
                        val accent = if (anyPinned) AppColors.Emerald else AppColors.Primary

                        AccentTimelineCard(accentColor = accent) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                    Icon(
                                        painter = painterResource(if (anyPinned) R.drawable.ic_pin else R.drawable.ic_mic),
                                        contentDescription = null,
                                        tint = accent,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Column {
                                        Text(
                                            text = headerTitle,
                                            style = MaterialTheme.typography.titleSmall,
                                            color = AppColors.TextPrimary
                                        )
                                        Text(
                                            text = formatRangeLabel(firstPart.startEpochMs, lastPart.endEpochMs, timeFmt, shortTimeFmt, includeApproxDuration = false),
                                            style = TextStyle(
                                                fontSize = 12.sp,
                                                color = AppColors.TextSecondary,
                                                fontFeatureSettings = "tnum"
                                            )
                                        )
                                        Text(
                                            text = String.format(
                                                Locale.KOREA,
                                                "약 %d분 · %.1f MB%s",
                                                totalDurationMin,
                                                totalSizeMb,
                                                if (anyPinned) " · 삭제 보호됨" else ""
                                            ),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = AppColors.TextSecondary
                                        )
                                    }
                                }
                            }
                            Spacer(modifier = Modifier.height(10.dp))
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Button(
                                    onClick = { onExportEvent(entry.eventId, baseLabel, eventParts) },
                                    enabled = !isTransferring,
                                    shape = RoundedCornerShape(10.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = AppColors.Primary)
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_download),
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(if (eventParts.size > 1) "전체 가져오기" else "가져오기")
                                }
                                if (eventParts.size == 1) {
                                    OutlinedButton(
                                        onClick = { onTogglePin(firstPart) },
                                        shape = RoundedCornerShape(10.dp)
                                    ) {
                                        Icon(
                                            painter = painterResource(if (firstPart.pinned || entitlement.isProUnlocked) R.drawable.ic_pin else R.drawable.ic_lock),
                                            contentDescription = null,
                                            tint = if (firstPart.pinned) AppColors.Emerald else AppColors.TextSecondary,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text(
                                            text = if (firstPart.pinned) "보호됨" else "보호",
                                            fontSize = 12.sp,
                                            color = if (firstPart.pinned) AppColors.Emerald else AppColors.TextSecondary
                                        )
                                    }
                                }
                            }
                            if (eventParts.size > 1) {
                                Spacer(modifier = Modifier.height(8.dp))
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    eventParts.forEachIndexed { idx, part ->
                                        val partLabel = EventDetector.formatEventLabel(
                                            eventNumber = entry.eventNumber,
                                            partIndex = part.partIndex ?: (idx + 1),
                                            totalParts = eventParts.size
                                        )
                                        val partMin = (part.durationMs / 60_000L).coerceAtLeast(1L)
                                        val partMb = part.sizeBytes / (1024.0 * 1024.0)
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .background(AppColors.SurfaceVariant, RoundedCornerShape(8.dp))
                                                .padding(horizontal = 10.dp, vertical = 6.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = String.format(Locale.KOREA, "%s · %d분 (%.1f MB)", partLabel, partMin, partMb),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = AppColors.TextPrimary
                                            )
                                            TextButton(
                                                onClick = { onExportPartSlice(part) },
                                                enabled = !isTransferring
                                            ) {
                                                Text("개별 가져오기", fontSize = 12.sp)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    is TimelineEntry.SegmentEntry -> {
                        val seg = entry.segment
                        val isRangeStart = rangeStartSeg?.id == seg.id
                        val accent = if (seg.pinned) AppColors.Emerald else AppColors.Primary
                        AccentTimelineCard(accentColor = accent) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        painter = painterResource(if (seg.pinned) R.drawable.ic_pin else R.drawable.ic_mic),
                                        contentDescription = null,
                                        tint = accent,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Column {
                                        Text(
                                            text = formatRangeLabel(seg.startEpochMs, seg.endEpochMs, timeFmt, shortTimeFmt, includeApproxDuration = false),
                                            style = TextStyle(
                                                fontSize = 14.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = AppColors.TextPrimary,
                                                fontFeatureSettings = "tnum"
                                            )
                                        )
                                        val durationMin = (seg.durationMs / 60_000L).coerceAtLeast(1L)
                                        val sizeMb = seg.sizeBytes / (1024.0 * 1024.0)
                                        Text(
                                            text = String.format(
                                                Locale.KOREA,
                                                "약 %d분 · %.1f MB%s",
                                                durationMin,
                                                sizeMb,
                                                if (seg.pinned) " · 삭제 보호됨" else ""
                                            ),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = AppColors.TextSecondary
                                        )
                                    }
                                }
                            }
                            Spacer(modifier = Modifier.height(10.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Button(
                                    onClick = {
                                        val start = rangeStartSeg
                                        if (start == null) {
                                            onExportRange(seg.startEpochMs, seg.endEpochMs)
                                        } else {
                                            val sMs = minOf(start.startEpochMs, seg.startEpochMs)
                                            val eMs = maxOf(start.endEpochMs, seg.endEpochMs)
                                            rangeStartSeg = null
                                            onExportRange(sMs, eMs)
                                        }
                                    },
                                    enabled = !isTransferring,
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = AppColors.Primary)
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_download),
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = if (rangeStartSeg == null) "가져오기" else "여기까지 선택",
                                        fontSize = 13.sp,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                                OutlinedButton(
                                    onClick = { rangeStartSeg = if (isRangeStart) null else seg },
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                                ) {
                                    Text(
                                        text = if (isRangeStart) "선택 취소" else "구간 선택",
                                        fontSize = 13.sp,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                                TextButton(
                                    onClick = { onTogglePin(seg) },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                                ) {
                                    Icon(
                                        painter = painterResource(if (seg.pinned || entitlement.isProUnlocked) R.drawable.ic_pin else R.drawable.ic_lock),
                                        contentDescription = null,
                                        tint = if (seg.pinned) AppColors.Emerald else AppColors.TextSecondary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(3.dp))
                                    Text(
                                        text = if (seg.pinned) "보호됨" else "보호",
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        softWrap = false,
                                        color = if (seg.pinned) AppColors.Emerald else AppColors.TextSecondary
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AccentTimelineCard(accentColor: Color, content: @Composable () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = AppColors.Surface),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, AppColors.Border, RoundedCornerShape(14.dp))
    ) {
        Row(modifier = Modifier.height(IntrinsicSize.Min)) {
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .fillMaxHeight()
                    .background(accentColor)
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(14.dp)
            ) {
                content()
            }
        }
    }
}

@Composable
private fun InfoChip(iconRes: Int, text: String, tint: Color) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .background(AppColors.SurfaceVariant, RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(13.dp)
        )
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = text,
            maxLines = 1,
            softWrap = false,
            style = TextStyle(
                fontSize = 12.sp,
                color = tint,
                fontWeight = FontWeight.Medium,
                fontFeatureSettings = "tnum"
            )
        )
    }
}

@Composable
private fun BrandHeaderBar() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(AppColors.Surface)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Image(
                painter = painterResource(R.drawable.ic_brand_shield),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(28.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = "리스트 블랙박스",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = AppColors.TextPrimary
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(
                    Brush.horizontalGradient(
                        colors = listOf(
                            Color(0xFF3B82F6).copy(alpha = 0.40f),
                            AppColors.Border,
                            Color(0xFF3B82F6).copy(alpha = 0.12f)
                        )
                    )
                )
        )
    }
}

@Composable
private fun BrandEmptyState(message: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 52.dp, horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(92.dp)
                .background(
                    Brush.radialGradient(
                        colors = listOf(
                            Color(0xFF3B82F6).copy(alpha = 0.22f),
                            Color(0xFF1F2633).copy(alpha = 0.35f),
                            Color.Transparent
                        )
                    ),
                    CircleShape
                ),
            contentAlignment = Alignment.Center
        ) {
            Image(
                painter = painterResource(R.drawable.ic_brand_shield),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(56.dp)
            )
        }
        Spacer(modifier = Modifier.height(14.dp))
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = AppColors.TextSecondary,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun EmptyState(iconRes: Int, message: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 56.dp, horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(64.dp)
                .background(AppColors.SurfaceVariant, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                tint = AppColors.TextSecondary,
                modifier = Modifier.size(30.dp)
            )
        }
        Spacer(modifier = Modifier.height(14.dp))
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = AppColors.TextSecondary,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun ImportedClipsTab(
    clips: List<ImportedClip>,
    bookmarks: List<Bookmark> = emptyList(),
    resolveFile: (ImportedClip) -> File,
    onShare: (ImportedClip) -> Unit,
    onShareIntegrity: (ImportedClip) -> Unit,
    onSaveToFolder: (ImportedClip) -> Unit,
    onDelete: (ImportedClip) -> Unit
) {
    val context = LocalContext.current
    var sourceFilter by remember { mutableStateOf(SourceDeviceFilter.ALL) }
    var timeFilter by remember { mutableStateOf(TimeOfDayFilter.ALL) }
    var sortNewestFirst by remember { mutableStateOf(true) }
    val timeFmt = remember { SimpleDateFormat("M월 d일 HH:mm", Locale.KOREA) }
    val shortTimeFmt = remember { SimpleDateFormat("HH:mm", Locale.KOREA) }
    var playingClipId by remember { mutableStateOf<String?>(null) }
    var isPaused by remember { mutableStateOf(false) }
    var currentPositionMs by remember { mutableLongStateOf(0L) }
    var totalDurationMs by remember { mutableLongStateOf(0L) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    var enhancer by remember { mutableStateOf<LoudnessEnhancer?>(null) }
    var boostEnabled by remember { mutableStateOf(false) }
    var boostSupported by remember { mutableStateOf(true) }
    var waveformPeaks by remember { mutableStateOf<FloatArray?>(null) }
    var isLoadingWaveform by remember { mutableStateOf(false) }
    var skipSilenceEnabled by remember { mutableStateOf(false) }
    var silenceRanges by remember { mutableStateOf<List<WaveformExtractor.SilenceRange>>(emptyList()) }
    var lastSkippedRangeEndMs by remember { mutableLongStateOf(-1L) }

    fun releasePlayer() {
        runCatching { enhancer?.release() }
        enhancer = null
        runCatching { player?.stop() }
        runCatching { player?.release() }
        player = null
        playingClipId = null
        isPaused = false
        currentPositionMs = 0L
        totalDurationMs = 0L
        waveformPeaks = null
        isLoadingWaveform = false
        silenceRanges = emptyList()
        lastSkippedRangeEndMs = -1L
    }

    DisposableEffect(Unit) {
        onDispose { releasePlayer() }
    }

    LaunchedEffect(playingClipId, totalDurationMs) {
        val activeId = playingClipId ?: return@LaunchedEffect
        val activeClip = clips.firstOrNull { it.requestId == activeId } ?: return@LaunchedEffect
        val file = resolveFile(activeClip)
        if (file.exists()) {
            isLoadingWaveform = true
            val peaks = WaveformExtractor.extractOrLoad(context, file)
            waveformPeaks = peaks
            silenceRanges = WaveformExtractor.findSilenceRanges(peaks, totalDurationMs)
            isLoadingWaveform = false
        }
    }

    LaunchedEffect(playingClipId, isPaused, skipSilenceEnabled, silenceRanges) {
        while (playingClipId != null && !isPaused && player != null) {
            val pos = runCatching { player?.currentPosition?.toLong() ?: 0L }.getOrDefault(0L)
            currentPositionMs = pos
            if (skipSilenceEnabled && silenceRanges.isNotEmpty()) {
                val hit = silenceRanges.firstOrNull { pos in it.startMs until (it.endMs - 150L) }
                if (hit != null && hit.endMs != lastSkippedRangeEndMs) {
                    lastSkippedRangeEndMs = hit.endMs
                    val target = hit.endMs.coerceIn(0L, totalDurationMs.coerceAtLeast(0L))
                    runCatching {
                        player?.seekTo(target, MediaPlayer.SEEK_CLOSEST_SYNC)
                    }.onFailure {
                        runCatching { player?.seekTo(target.toInt()) }
                    }
                    currentPositionMs = target
                }
            }
            delay(300L)
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SourceDeviceFilter.entries.forEach { sf ->
                    FilterChip(
                        selected = sourceFilter == sf,
                        onClick = { sourceFilter = sf },
                        label = { Text(sf.labelKo, maxLines = 1, softWrap = false, fontSize = 12.sp) }
                    )
                }
            }
        }
        item {
            TimeAndSortFilterRow(
                selectedTime = timeFilter,
                onSelectTime = { timeFilter = it },
                newestFirst = sortNewestFirst,
                onToggleSort = { sortNewestFirst = !sortNewestFirst }
            )
        }

        val filteredClips = clips
            .filter { clip ->
                when (sourceFilter) {
                    SourceDeviceFilter.ALL -> true
                    SourceDeviceFilter.WATCH -> clip.sourceDevice != "PHONE"
                    SourceDeviceFilter.PHONE -> clip.sourceDevice == "PHONE"
                }
            }
            .filter { matchesTimeOfDay(it.startEpochMs, timeFilter) }
            .let { list -> if (sortNewestFirst) list.sortedByDescending { it.startEpochMs } else list.sortedBy { it.startEpochMs } }

        if (filteredClips.isEmpty()) {
            item {
                EmptyState(
                    iconRes = R.drawable.ic_library,
                    message = stringResource(R.string.empty_clips)
                )
            }
        } else {
            val groupedClips = filteredClips.groupBy { dateGroupLabel(it.startEpochMs) }
            groupedClips.forEach { (dateLabel, dateClips) ->
                item(key = "date_$dateLabel") {
                    Text(
                        text = dateLabel,
                        style = MaterialTheme.typography.titleSmall,
                        color = AppColors.TextSecondary,
                        modifier = Modifier.padding(top = 6.dp, bottom = 2.dp, start = 4.dp)
                    )
                }
                items(dateClips, key = { it.requestId }) { clip ->
                val isActive = playingClipId == clip.requestId
                var showDetails by remember { mutableStateOf(false) }

                Card(
                    colors = CardDefaults.cardColors(containerColor = AppColors.Surface),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, if (isActive) AppColors.Primary else AppColors.Border, RoundedCornerShape(16.dp))
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = formatRangeLabel(clip.startEpochMs, clip.endEpochMs, timeFmt, shortTimeFmt),
                                style = TextStyle(
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = AppColors.TextPrimary,
                                    fontFeatureSettings = "tnum"
                                )
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                val isPhone = clip.sourceDevice == "PHONE"
                                InfoChip(
                                    iconRes = if (isPhone) R.drawable.ic_mic else R.drawable.ic_watch,
                                    text = if (isPhone) "폰" else "워치",
                                    tint = if (isPhone) AppColors.Amber else AppColors.Primary
                                )
                                InfoChip(R.drawable.ic_verified, stringResource(R.string.verified_badge), AppColors.Emerald)
                            }
                        }

                        if (isActive && totalDurationMs > 0L) {
                            Spacer(modifier = Modifier.height(10.dp))
                            val progress = (currentPositionMs.toFloat() / totalDurationMs.toFloat()).coerceIn(0f, 1f)
                            val peaks = waveformPeaks
                            if (peaks != null && peaks.isNotEmpty()) {
                                val markerFractions = remember(clip.requestId, clip.startEpochMs, clip.endEpochMs, bookmarks) {
                                    val clipDurationMs = clip.endEpochMs - clip.startEpochMs
                                    if (clipDurationMs <= 0L || bookmarks.isEmpty()) {
                                        emptyList()
                                    } else {
                                        bookmarks
                                            .asSequence()
                                            .filter { it.timestampEpochMs in clip.startEpochMs..clip.endEpochMs }
                                            .map { ((it.timestampEpochMs - clip.startEpochMs).toFloat() / clipDurationMs.toFloat()).coerceIn(0f, 1f) }
                                            .distinct()
                                            .sorted()
                                            .toList()
                                    }
                                }
                                WaveformScrubBar(
                                    peaks = peaks,
                                    progress = progress,
                                    markerFractions = markerFractions,
                                    onSeekFraction = { frac ->
                                        val target = (frac * totalDurationMs).toLong().coerceIn(0L, totalDurationMs.coerceAtLeast(0L))
                                        lastSkippedRangeEndMs = -1L
                                        runCatching {
                                            player?.seekTo(target, MediaPlayer.SEEK_CLOSEST_SYNC)
                                        }.onFailure {
                                            runCatching { player?.seekTo(target.toInt()) }
                                        }
                                        currentPositionMs = target
                                    }
                                )
                            } else {
                                LinearProgressIndicator(
                                    progress = { if (isLoadingWaveform) progress else progress },
                                    color = AppColors.Primary,
                                    trackColor = AppColors.SurfaceVariant,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(6.dp)
                                        .clip(RoundedCornerShape(3.dp))
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End
                            ) {
                                FilterChip(
                                    selected = skipSilenceEnabled,
                                    onClick = {
                                        skipSilenceEnabled = !skipSilenceEnabled
                                        lastSkippedRangeEndMs = -1L
                                    },
                                    label = {
                                        Text(
                                            text = if (skipSilenceEnabled) "무음 스킵 ON" else "무음 스킵 재생",
                                            fontSize = 11.sp,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                )
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = formatMs(currentPositionMs),
                                    style = TextStyle(fontSize = 12.sp, color = AppColors.TextSecondary, fontFeatureSettings = "tnum")
                                )
                                Text(
                                    text = formatMs(totalDurationMs),
                                    style = TextStyle(fontSize = 12.sp, color = AppColors.TextSecondary, fontFeatureSettings = "tnum")
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(12.dp))

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Button(
                                onClick = {
                                    if (isActive) {
                                        if (isPaused) {
                                            runCatching { player?.start() }
                                            isPaused = false
                                        } else {
                                            runCatching { player?.pause() }
                                            isPaused = true
                                        }
                                    } else {
                                        releasePlayer()
                                        val file = resolveFile(clip)
                                        if (file.exists()) {
                                            val mp = MediaPlayer()
                                            runCatching {
                                                mp.setDataSource(file.absolutePath)
                                                mp.setOnCompletionListener { releasePlayer() }
                                                mp.setOnErrorListener { _, _, _ ->
                                                    releasePlayer()
                                                    true
                                                }
                                                mp.setOnPreparedListener { ready ->
                                                    totalDurationMs = ready.duration.toLong()
                                                    runCatching { enhancer?.release() }
                                                    enhancer = runCatching {
                                                        LoudnessEnhancer(ready.audioSessionId).apply {
                                                            setTargetGain(900)
                                                            enabled = boostEnabled
                                                        }
                                                    }.onFailure {
                                                        boostSupported = false
                                                    }.getOrNull()
                                                    ready.start()
                                                    playingClipId = clip.requestId
                                                    isPaused = false
                                                }
                                                player = mp
                                                mp.prepareAsync()
                                            }.onFailure {
                                                runCatching { mp.release() }
                                                player = null
                                            }
                                        }
                                    }
                                },
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = AppColors.Primary)
                            ) {
                                Icon(
                                    painter = painterResource(if (isActive && !isPaused) R.drawable.ic_pause else R.drawable.ic_play),
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(if (isActive && !isPaused) "일시정지" else "재생")
                            }
                            if (isActive) {
                                OutlinedButton(
                                    onClick = {
                                        val mp = player ?: return@OutlinedButton
                                        val target = (currentPositionMs - 10_000L).coerceIn(0L, totalDurationMs.coerceAtLeast(0L))
                                        runCatching { mp.seekTo(target.toInt()) }
                                        currentPositionMs = target
                                    },
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                                ) {
                                    Text("-10초", fontSize = 11.sp, maxLines = 1, softWrap = false)
                                }
                                OutlinedButton(
                                    onClick = {
                                        val mp = player ?: return@OutlinedButton
                                        val target = (currentPositionMs + 10_000L).coerceIn(0L, totalDurationMs.coerceAtLeast(0L))
                                        runCatching { mp.seekTo(target.toInt()) }
                                        currentPositionMs = target
                                    },
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                                ) {
                                    Text("+10초", fontSize = 11.sp, maxLines = 1, softWrap = false)
                                }
                                if (boostSupported) {
                                    OutlinedButton(
                                        onClick = {
                                            val next = !boostEnabled
                                            boostEnabled = next
                                            runCatching {
                                                enhancer?.enabled = next
                                            }.onFailure {
                                                boostSupported = false
                                                boostEnabled = false
                                            }
                                        },
                                        shape = RoundedCornerShape(10.dp),
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                                    ) {
                                        Text(
                                            text = if (boostEnabled) "증폭 ON" else "음량 증폭",
                                            fontSize = 11.sp,
                                            color = if (boostEnabled) AppColors.Primary else AppColors.TextSecondary,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                }
                                OutlinedButton(
                                    onClick = { releasePlayer() },
                                    shape = RoundedCornerShape(10.dp)
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_stop),
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                            OutlinedButton(
                                onClick = { onShare(clip) },
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_share),
                                    contentDescription = null,
                                    modifier = Modifier.size(15.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("공유", fontSize = 12.sp, maxLines = 1, softWrap = false)
                            }
                            OutlinedButton(
                                onClick = { onSaveToFolder(clip) },
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                            ) {
                                Text("폴더로 보내기", fontSize = 12.sp, maxLines = 1, softWrap = false)
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                TextButton(
                                    onClick = { onShareIntegrity(clip) },
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp)
                                ) {
                                    Text(
                                        text = "무결성 공유",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = AppColors.Primary,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                                TextButton(
                                    onClick = { showDetails = !showDetails },
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp)
                                ) {
                                    Text(
                                        text = stringResource(if (showDetails) R.string.tech_details_hide else R.string.tech_details_show),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = AppColors.TextSecondary,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                            IconButton(
                                onClick = {
                                    if (isActive) releasePlayer()
                                    onDelete(clip)
                                }
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_delete),
                                    contentDescription = "삭제",
                                    tint = AppColors.RecordRed
                                )
                            }
                        }

                        if (showDetails) {
                            val sizeMb = clip.sizeBytes / (1024.0 * 1024.0)
                            Text(
                                text = String.format(
                                    Locale.KOREA,
                                    "파일 크기: %.2f MB\n무결성 지문: %s…",
                                    sizeMb,
                                    clip.sha256Hex.take(16)
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = AppColors.TextSecondary,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(AppColors.SurfaceVariant, RoundedCornerShape(8.dp))
                                    .padding(10.dp)
                            )
                        }
                    }
                }
            }
            }
        }
    }
}

@Composable
private fun SettingsAndProTab(
    snapshot: WatchIndexSnapshot?,
    syncStatus: String,
    entitlement: EntitlementState,
    formattedPrice: String,
    billingStatus: String,
    onSelectRetention: (RetentionDays) -> Unit,
    onSelectBatteryGuard: (Int) -> Unit,
    onSelectRecordingMode: (RecordingMode) -> Unit,
    onSelectEventSensitivity: (EventSensitivity) -> Unit,
    onSelectWristDetect: (Boolean) -> Unit,
    safFolderName: String?,
    safAutoSave: Boolean,
    onPickSafFolder: () -> Unit,
    onClearSafFolder: () -> Unit,
    onToggleSafAutoSave: (Boolean) -> Unit,
    onApplyPreset: (SettingsUpdatePayload, String) -> Unit,
    primaryDevice: String,
    onSelectPrimaryDevice: (String) -> Unit,
    batteryHandoffEnabled: Boolean,
    onToggleBatteryHandoff: (Boolean) -> Unit,
    isPhoneRecording: Boolean,
    phoneRecState: PhoneRecState,
    phoneStartReason: PhoneStartReason,
    onTogglePhoneRecording: () -> Unit,
    appLockEnabled: Boolean,
    onToggleAppLock: (Boolean) -> Unit,
    debugProOverride: Boolean,
    onToggleDebugProOverride: (Boolean) -> Unit,
    onPurchasePro: () -> Unit,
    onRestore: () -> Unit
) {
    val currentRetention = snapshot?.retentionDays ?: 1
    val currentBatteryGuard = snapshot?.batteryGuardPercent ?: 15
    val currentMode = snapshot?.recordingMode ?: RecordingMode.CONTINUOUS
    val currentSensitivity = snapshot?.eventSensitivity ?: EventSensitivity.MEDIUM

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (BuildConfig.DEBUG) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = AppColors.Surface),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, AppColors.Amber.copy(alpha = 0.6f), RoundedCornerShape(14.dp))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(
                                text = "개발자 테스트: Pro 모드",
                                style = MaterialTheme.typography.titleSmall,
                                color = AppColors.Amber
                            )
                            Text(
                                text = "디버그 빌드 전용 · 배포 버전에는 표시되지 않습니다",
                                style = MaterialTheme.typography.bodySmall,
                                color = AppColors.TextSecondary
                            )
                        }
                        Switch(
                            checked = debugProOverride,
                            onCheckedChange = onToggleDebugProOverride
                        )
                    }
                }
            }
        }
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = AppColors.Surface),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(
                        1.dp,
                        if (entitlement.isProUnlocked) AppColors.Emerald else AppColors.Primary,
                        RoundedCornerShape(16.dp)
                    )
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    val proBadgeText = when {
                        entitlement.isProUnlocked -> "사용 중"
                        formattedPrice.contains("확인 중") -> "1회 결제"
                        else -> "$formattedPrice · 1회"
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            Image(
                                painter = painterResource(R.drawable.ic_brand_shield),
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.size(32.dp)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = stringResource(R.string.pro_title),
                                style = MaterialTheme.typography.titleLarge,
                                color = AppColors.TextPrimary,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                        InfoChip(
                            iconRes = if (entitlement.isProUnlocked) R.drawable.ic_verified else R.drawable.ic_shield,
                            text = proBadgeText,
                            tint = if (entitlement.isProUnlocked) AppColors.Emerald else AppColors.Primary
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.pro_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = AppColors.TextSecondary
                    )
                    Spacer(modifier = Modifier.height(14.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        ProFeatureRow("워치 순환 보관 기간 3일·7일로 확장")
                        ProFeatureRow("30분 초과 연속 구간 제한 없이 병합 추출")
                        ProFeatureRow("중요 구간 고정으로 자동 삭제 완벽 보호")
                        ProFeatureRow("워치 배터리 보호 자동 중지 기준 직접 설정")
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = billingStatus,
                        style = MaterialTheme.typography.bodySmall,
                        color = AppColors.Primary,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(AppColors.SurfaceVariant, RoundedCornerShape(8.dp))
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    if (!entitlement.isProUnlocked) {
                        Button(
                            onClick = onPurchasePro,
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = AppColors.Primary),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                        ) {
                            Text(stringResource(R.string.pro_cta, formattedPrice))
                        }
                    }
                    TextButton(
                        onClick = onRestore,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.pro_restore), color = AppColors.TextSecondary)
                    }
                }
            }
        }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = AppColors.Surface),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, AppColors.Border, RoundedCornerShape(16.dp))
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "상황별 원터치 프리셋",
                        style = MaterialTheme.typography.titleSmall,
                        color = AppColors.TextPrimary
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "상황에 맞는 녹음 모드·민감도·착용 감지를 한 번에 적용합니다.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AppColors.TextSecondary
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = currentMode == RecordingMode.CONTINUOUS && snapshot?.wristDetectEnabled == false,
                            onClick = {
                                onApplyPreset(
                                    SettingsUpdatePayload(
                                        recordingMode = RecordingMode.CONTINUOUS,
                                        eventSensitivity = EventSensitivity.MEDIUM,
                                        wristDetectEnabled = false
                                    ),
                                    "회의·강의"
                                )
                            },
                            label = { Text("회의·강의", maxLines = 1, softWrap = false, fontSize = 12.sp) },
                            modifier = Modifier.weight(1f)
                        )
                        FilterChip(
                            selected = currentMode == RecordingMode.EVENT_TRIGGERED && currentSensitivity == EventSensitivity.MEDIUM && snapshot?.wristDetectEnabled != false,
                            onClick = {
                                onApplyPreset(
                                    SettingsUpdatePayload(
                                        recordingMode = RecordingMode.EVENT_TRIGGERED,
                                        eventSensitivity = EventSensitivity.MEDIUM,
                                        wristDetectEnabled = true
                                    ),
                                    "일상 보호"
                                )
                            },
                            label = { Text("일상 보호", maxLines = 1, softWrap = false, fontSize = 12.sp) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = currentMode == RecordingMode.EVENT_TRIGGERED && currentSensitivity == EventSensitivity.HIGH && snapshot?.wristDetectEnabled != false,
                            onClick = {
                                onApplyPreset(
                                    SettingsUpdatePayload(
                                        recordingMode = RecordingMode.EVENT_TRIGGERED,
                                        eventSensitivity = EventSensitivity.HIGH,
                                        wristDetectEnabled = true
                                    ),
                                    "야간·외출"
                                )
                            },
                            label = { Text("야간·외출", maxLines = 1, softWrap = false, fontSize = 12.sp) },
                            modifier = Modifier.weight(1f)
                        )
                        FilterChip(
                            selected = currentMode == RecordingMode.CONTINUOUS && currentSensitivity == EventSensitivity.LOW && snapshot?.wristDetectEnabled != false,
                            onClick = {
                                onApplyPreset(
                                    SettingsUpdatePayload(
                                        recordingMode = RecordingMode.CONTINUOUS,
                                        eventSensitivity = EventSensitivity.LOW,
                                        wristDetectEnabled = true
                                    ),
                                    "이동 중"
                                )
                            },
                            label = { Text("이동 중", maxLines = 1, softWrap = false, fontSize = 12.sp) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = AppColors.Surface),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(
                        1.dp,
                        if (isPhoneRecording) AppColors.RecordRed.copy(alpha = 0.65f) else AppColors.Border,
                        RoundedCornerShape(16.dp)
                    )
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "폰 녹음 / 이중 백업",
                            style = MaterialTheme.typography.titleSmall,
                            color = AppColors.TextPrimary
                        )
                        val statusColor = when (phoneRecState) {
                            PhoneRecState.RECORDING -> AppColors.RecordRed
                            PhoneRecState.PAUSED_CALL,
                            PhoneRecState.PAUSED_OTHER_MIC,
                            PhoneRecState.PAUSED_RESUME_FAILED,
                            PhoneRecState.BLOCKED_BG_MIC -> AppColors.Amber
                            PhoneRecState.IDLE -> AppColors.TextSecondary
                        }
                        Text(
                            text = PhoneRecordingService.getPhoneCardStatusLabel(phoneRecState, phoneStartReason),
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            color = statusColor,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "스마트폰 마이크 권한은 직접 시작하거나 배터리 인계를 켰을 때에만 사용되며, 모든 파일은 기기 내에만 저장됩니다.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AppColors.TextSecondary
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("WATCH" to "워치 우선", "PHONE" to "폰 단독", "DUAL" to "이중 백업").forEach { (key, label) ->
                            FilterChip(
                                selected = primaryDevice == key,
                                onClick = { onSelectPrimaryDevice(key) },
                                label = { Text(label, maxLines = 1, softWrap = false, fontSize = 12.sp) }
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "배터리 부족 시 폰 자동 인계",
                            style = MaterialTheme.typography.bodySmall,
                            color = AppColors.TextPrimary
                        )
                        Switch(
                            checked = batteryHandoffEnabled,
                            onCheckedChange = onToggleBatteryHandoff
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    Button(
                        onClick = onTogglePhoneRecording,
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isPhoneRecording) AppColors.RecordRed else AppColors.Primary
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = if (isPhoneRecording) "폰 녹음 중지 및 저장" else "폰 녹음 시작",
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = AppColors.Surface),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, AppColors.Border, RoundedCornerShape(16.dp))
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(
                            text = "앱 잠금",
                            style = MaterialTheme.typography.titleSmall,
                            color = AppColors.TextPrimary
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = "지문·얼굴 또는 기기 PIN으로 보관함과 설정을 보호합니다.",
                            style = MaterialTheme.typography.bodySmall,
                            color = AppColors.TextSecondary
                        )
                    }
                    Switch(
                        checked = appLockEnabled,
                        onCheckedChange = { onToggleAppLock(it) }
                    )
                }
            }
        }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = AppColors.Surface),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, AppColors.Border, RoundedCornerShape(16.dp))
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            painter = painterResource(R.drawable.ic_mic),
                            contentDescription = null,
                            tint = AppColors.Primary,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "녹음 모드",
                            style = MaterialTheme.typography.titleSmall,
                            color = AppColors.TextPrimary
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = syncStatus,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (syncStatus.contains("실패") || syncStatus.contains("확인")) AppColors.Amber else AppColors.TextSecondary
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = currentMode == RecordingMode.CONTINUOUS,
                            onClick = { onSelectRecordingMode(RecordingMode.CONTINUOUS) },
                            label = { Text("상시 녹음") },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = AppColors.Primary.copy(alpha = 0.22f),
                                selectedLabelColor = AppColors.Primary
                            )
                        )
                        FilterChip(
                            selected = currentMode == RecordingMode.EVENT_TRIGGERED,
                            onClick = { onSelectRecordingMode(RecordingMode.EVENT_TRIGGERED) },
                            label = { Text("스마트 이벤트 감지") },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = AppColors.Primary.copy(alpha = 0.22f),
                                selectedLabelColor = AppColors.Primary
                            )
                        )
                    }
                    if (currentMode == RecordingMode.EVENT_TRIGGERED) {
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = "감지 민감도",
                            style = MaterialTheme.typography.bodySmall,
                            color = AppColors.TextSecondary
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(
                                EventSensitivity.LOW to "낮음",
                                EventSensitivity.MEDIUM to "보통",
                                EventSensitivity.HIGH to "높음"
                            ).forEach { (sens, label) ->
                                FilterChip(
                                    selected = currentSensitivity == sens,
                                    onClick = { onSelectEventSensitivity(sens) },
                                    label = { Text(label) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = AppColors.Emerald.copy(alpha = 0.22f),
                                        selectedLabelColor = AppColors.Emerald
                                    )
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "프리롤 15초 · 무음 1분 후 자동 종료 · 1시간 단위 분할",
                            style = MaterialTheme.typography.bodySmall,
                            color = AppColors.TextSecondary
                        )
                    }
                    Spacer(modifier = Modifier.height(14.dp))
                    val wristEnabled = snapshot?.wristDetectEnabled == true
                    val sensorAvailable = snapshot?.offBodySensorAvailable != false
                    Text(
                        text = "착용 시에만 자동 녹음",
                        style = MaterialTheme.typography.bodySmall,
                        color = AppColors.TextPrimary
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = !wristEnabled,
                            onClick = { onSelectWristDetect(false) },
                            label = { Text("항상 동작") },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = AppColors.Primary.copy(alpha = 0.22f),
                                selectedLabelColor = AppColors.Primary
                            )
                        )
                        FilterChip(
                            selected = wristEnabled,
                            onClick = { onSelectWristDetect(true) },
                            label = { Text("착용 시 자동") },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = AppColors.Emerald.copy(alpha = 0.22f),
                                selectedLabelColor = AppColors.Emerald
                            )
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "워치를 풀면 마이크를 자동으로 끄고, 다시 착용하면 자동으로 켜집니다.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AppColors.TextSecondary
                    )
                    val sensorPermGranted = snapshot?.bodySensorsPermissionGranted != false
                    if (wristEnabled && !sensorAvailable) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "연결된 워치가 착용 감지를 지원하지 않습니다.",
                            style = MaterialTheme.typography.bodySmall,
                            color = AppColors.Amber
                        )
                    } else if (wristEnabled && !sensorPermGranted) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "워치에서 신체 센서 권한을 허용해 주세요.",
                            style = MaterialTheme.typography.bodySmall,
                            color = AppColors.Amber
                        )
                    }
                }
            }
        }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = AppColors.Surface),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, AppColors.Border, RoundedCornerShape(16.dp))
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            painter = painterResource(R.drawable.ic_history),
                            contentDescription = null,
                            tint = AppColors.Primary,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "워치 순환 보관 기간",
                            style = MaterialTheme.typography.titleSmall,
                            color = AppColors.TextPrimary
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        RetentionDays.entries.forEach { option ->
                            val allowed = EntitlementManager.canUseRetention(option, entitlement)
                            FilterChip(
                                selected = currentRetention == option.days,
                                onClick = { if (allowed) onSelectRetention(option) else onPurchasePro() },
                                label = { Text(if (allowed) "${option.days}일" else "${option.days}일 · Pro") },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = AppColors.Primary.copy(alpha = 0.22f),
                                    selectedLabelColor = AppColors.Primary
                                )
                            )
                        }
                    }
                }
            }
        }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = AppColors.Surface),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, AppColors.Border, RoundedCornerShape(16.dp))
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            painter = painterResource(R.drawable.ic_battery),
                            contentDescription = null,
                            tint = AppColors.Emerald,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "워치 배터리 보호 자동 중지 기준",
                            style = MaterialTheme.typography.titleSmall,
                            color = AppColors.TextPrimary
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    val proAllowed = EntitlementManager.canConfigureBatteryGuard(entitlement)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(10, 15, 20, 30).forEach { pct ->
                            FilterChip(
                                selected = currentBatteryGuard == pct,
                                onClick = { if (proAllowed) onSelectBatteryGuard(pct) else onPurchasePro() },
                                label = { Text("${pct}%") },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = AppColors.Emerald.copy(alpha = 0.22f),
                                    selectedLabelColor = AppColors.Emerald
                                )
                            )
                        }
                    }
                    if (!proAllowed) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "기본 15% · 직접 변경하려면 Pro가 필요합니다.",
                            style = MaterialTheme.typography.bodySmall,
                            color = AppColors.TextSecondary
                        )
                    }
                }
            }
        }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = AppColors.Surface),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, AppColors.Border, RoundedCornerShape(16.dp))
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            painter = painterResource(R.drawable.ic_storage),
                            contentDescription = null,
                            tint = AppColors.Primary,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "저장 폴더 연동 (Google 드라이브 / 로컬)",
                            style = MaterialTheme.typography.titleSmall,
                            color = AppColors.TextPrimary
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Google 드라이브 또는 원하는 폴더를 한 번 선택해 두면 가져온 녹음이 자동 저장됩니다.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AppColors.TextSecondary
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = if (safFolderName != null) "연결된 폴더: $safFolderName" else "연결된 폴더 없음",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (safFolderName != null) AppColors.Emerald else AppColors.TextSecondary,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(AppColors.SurfaceVariant, RoundedCornerShape(8.dp))
                            .padding(horizontal = 10.dp, vertical = 8.dp)
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = onPickSafFolder,
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = AppColors.Primary)
                        ) {
                            Text("폴더 선택")
                        }
                        if (safFolderName != null) {
                            OutlinedButton(
                                onClick = onClearSafFolder,
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Text("연결 해제")
                            }
                        }
                    }
                    if (safFolderName != null) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "자동 저장",
                                style = MaterialTheme.typography.bodyMedium,
                                color = AppColors.TextPrimary
                            )
                            Switch(
                                checked = safAutoSave,
                                onCheckedChange = onToggleSafAutoSave
                            )
                        }
                    }
                }
            }
        }

        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 6.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_shield),
                    contentDescription = null,
                    tint = AppColors.Emerald,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "외부 서버·광고·추적 도구 없음 · 100% 기기 내 보관",
                    style = MaterialTheme.typography.bodySmall,
                    color = AppColors.TextSecondary
                )
            }
        }
    }
}

@Composable
private fun ProFeatureRow(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            painter = painterResource(R.drawable.ic_check),
            contentDescription = null,
            tint = AppColors.Emerald,
            modifier = Modifier.size(16.dp)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = AppColors.TextPrimary
        )
    }
}

private fun gapLabelKo(reason: GapReason): String = when (reason) {
    GapReason.PHONE_CALL_INTERRUPTION -> "통화 중단"
    GapReason.PERMISSION_REVOKED -> "권한 해제"
    GapReason.BATTERY_GUARD_STOPPED -> "배터리 보호 일시중지"
    GapReason.STORAGE_LIMIT_EMERGENCY_STOP -> "저장공간 부족 중지"
    GapReason.AUDIO_FOCUS_LOST -> "통화·다른 앱 중단"
    GapReason.SERVICE_RESTARTED -> "앱 재시작 복구"
    GapReason.USER_PAUSED -> "사용자 일시정지"
    GapReason.SILENCE_SKIPPED -> "무음 대기"
}

private fun localizeBookmarkLabel(raw: String): String = when {
    raw.equals("Bookmark", ignoreCase = true) || raw.isBlank() -> "체크핀"
    else -> raw
}

private fun formatMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return String.format(Locale.KOREA, "%02d:%02d", min, sec)
}

private fun formatRangeLabel(
    startEpochMs: Long,
    endEpochMs: Long,
    timeFmt: SimpleDateFormat,
    shortTimeFmt: SimpleDateFormat,
    includeApproxDuration: Boolean = true
): String {
    val startFull = timeFmt.format(Date(startEpochMs))
    val startShort = shortTimeFmt.format(Date(startEpochMs))
    val endShort = shortTimeFmt.format(Date(endEpochMs))
    return if (startShort == endShort) {
        if (includeApproxDuration) {
            val approxMin = ((endEpochMs - startEpochMs) / 60_000L).coerceAtLeast(1L)
            "$startFull (약 ${approxMin}분)"
        } else {
            startFull
        }
    } else {
        "$startFull ~ $endShort"
    }
}

private enum class SourceDeviceFilter(val labelKo: String) {
    ALL("전체"),
    WATCH("워치"),
    PHONE("폰")
}

private enum class TimeOfDayFilter(val labelKo: String) {
    ALL("전체"),
    MORNING("오전"),
    AFTERNOON("오후"),
    EVENING("저녁"),
    NIGHT("야간")
}

private fun matchesTimeOfDay(epochMs: Long, filter: TimeOfDayFilter): Boolean {
    if (filter == TimeOfDayFilter.ALL) return true
    val hour = Instant.ofEpochMilli(epochMs)
        .atZone(ZoneId.systemDefault())
        .toLocalTime()
        .hour
    return when (filter) {
        TimeOfDayFilter.ALL -> true
        TimeOfDayFilter.MORNING -> hour in 6..11
        TimeOfDayFilter.AFTERNOON -> hour in 12..17
        TimeOfDayFilter.EVENING -> hour in 18..21
        TimeOfDayFilter.NIGHT -> hour >= 22 || hour < 6
    }
}

private fun dateGroupLabel(epochMs: Long): String {
    val zone = ZoneId.systemDefault()
    val date = Instant.ofEpochMilli(epochMs).atZone(zone).toLocalDate()
    val today = LocalDate.now(zone)
    return when (date) {
        today -> "오늘"
        today.minusDays(1) -> "어제"
        else -> "${date.monthValue}월 ${date.dayOfMonth}일"
    }
}

@Composable
private fun TimeAndSortFilterRow(
    selectedTime: TimeOfDayFilter,
    onSelectTime: (TimeOfDayFilter) -> Unit,
    newestFirst: Boolean,
    onToggleSort: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TimeOfDayFilter.entries.forEach { tf ->
                FilterChip(
                    selected = selectedTime == tf,
                    onClick = { onSelectTime(tf) },
                    label = { Text(tf.labelKo, maxLines = 1, softWrap = false, fontSize = 11.sp) }
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(
                onClick = onToggleSort,
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
            ) {
                Text(
                    text = if (newestFirst) "정렬: 최신순" else "정렬: 오래된순",
                    fontSize = 11.sp,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }
}

private fun mergeSilenceGaps(gaps: List<RecordingGap>): List<RecordingGap> {
    if (gaps.size <= 1) return gaps
    val sorted = gaps.sortedBy { it.startEpochMs }
    val merged = mutableListOf<RecordingGap>()
    val mergeThresholdMs = 90_000L
    for (gap in sorted) {
        val prev = merged.lastOrNull()
        if (prev != null &&
            prev.reason == GapReason.SILENCE_SKIPPED &&
            gap.reason == GapReason.SILENCE_SKIPPED &&
            gap.startEpochMs <= prev.endEpochMs + mergeThresholdMs
        ) {
            merged[merged.lastIndex] = prev.copy(
                endEpochMs = maxOf(prev.endEpochMs, gap.endEpochMs)
            )
        } else {
            merged.add(gap)
        }
    }
    return merged
}

@Composable
private fun FreeSlicePickerDialog(
    part: AudioSegment,
    onSelectWindow: (Long, Long) -> Unit,
    onUpgradeToPro: () -> Unit,
    onDismiss: () -> Unit
) {
    val maxWindowMs = EntitlementManager.FREE_MAX_EXPORT_DURATION_MS
    val startMs = part.startEpochMs
    val endMs = part.endEpochMs
    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.KOREA) }
    val windows = remember(startMs, endMs) {
        buildList {
            var cursor = startMs
            var offsetMin = 0L
            while (cursor < endMs) {
                val winEnd = minOf(cursor + maxWindowMs, endMs)
                val endOffsetMin = offsetMin + ((winEnd - cursor) / 60_000L).coerceAtLeast(1L)
                add(Triple(cursor, winEnd, "${offsetMin}~${endOffsetMin}분"))
                cursor = winEnd
                offsetMin = endOffsetMin
            }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = AppColors.Surface,
        titleContentColor = AppColors.TextPrimary,
        textContentColor = AppColors.TextSecondary,
        title = { Text("무료 30분 구간 선택", style = MaterialTheme.typography.titleMedium) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "무료 버전은 한 번에 최대 30분까지 추출할 수 있습니다. 가져올 구간을 선택하세요.",
                    style = MaterialTheme.typography.bodySmall,
                    color = AppColors.TextSecondary
                )
                windows.forEach { (winStart, winEnd, offsetLabel) ->
                    val rangeLabel = "${timeFmt.format(Date(winStart))} ~ ${timeFmt.format(Date(winEnd))}"
                    OutlinedButton(
                        onClick = { onSelectWindow(winStart, winEnd) },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "$offsetLabel ($rangeLabel)",
                            color = AppColors.TextPrimary,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onUpgradeToPro) {
                Text("Pro로 전체 추출", color = AppColors.Primary)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("취소", color = AppColors.TextSecondary)
            }
        }
    )
}


@Composable
private fun AppLockOverlay(onUnlock: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(AppColors.Background)
            .padding(28.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                painter = painterResource(R.drawable.ic_lock),
                contentDescription = null,
                tint = AppColors.Primary,
                modifier = Modifier.size(48.dp)
            )
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = "리스트 블랙박스 잠금됨",
                style = MaterialTheme.typography.titleMedium,
                color = AppColors.TextPrimary
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "진행 중인 녹음 및 배터리 인계는 그대로 유지됩니다.",
                style = MaterialTheme.typography.bodySmall,
                color = AppColors.TextSecondary
            )
            Spacer(modifier = Modifier.height(24.dp))
            Button(
                onClick = onUnlock,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = AppColors.Primary)
            ) {
                Text("잠금 해제")
            }
        }
    }
}


@Composable
private fun WaveformScrubBar(
    peaks: FloatArray,
    progress: Float,
    markerFractions: List<Float>,
    onSeekFraction: (Float) -> Unit
) {
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(40.dp)
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    val frac = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                    onSeekFraction(frac)
                }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures { change, _ ->
                    change.consume()
                    val frac = (change.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                    onSeekFraction(frac)
                }
            }
    ) {
        val count = peaks.size
        if (count == 0) return@Canvas
        val barSlot = size.width / count.toFloat()
        val barWidth = (barSlot * 0.62f).coerceAtLeast(1.5f)
        val midY = size.height / 2f
        val maxBarH = size.height * 0.88f

        for (i in 0 until count) {
            val frac = i.toFloat() / count.toFloat()
            val h = (peaks[i] * maxBarH).coerceAtLeast(3f)
            val x = i * barSlot + (barSlot - barWidth) / 2f
            drawRoundRect(
                color = if (frac <= progress) AppColors.Primary else AppColors.SurfaceVariant,
                topLeft = Offset(x, midY - h / 2f),
                size = Size(barWidth, h),
                cornerRadius = CornerRadius(2f, 2f)
            )
        }
        markerFractions.forEach { mf ->
            val mx = (mf.coerceIn(0f, 1f)) * size.width
            drawLine(
                color = AppColors.Emerald,
                start = Offset(mx, 0f),
                end = Offset(mx, size.height),
                strokeWidth = 3f
            )
        }
    }
}
