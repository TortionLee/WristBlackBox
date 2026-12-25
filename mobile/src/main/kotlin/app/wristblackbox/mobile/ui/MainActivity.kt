package app.wristblackbox.mobile.ui

import android.content.Context
import android.content.Intent
import android.media.MediaPlayer
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.wristblackbox.core.billing.EntitlementManager
import app.wristblackbox.core.model.AudioSegment
import app.wristblackbox.core.model.Bookmark
import app.wristblackbox.core.model.EntitlementState
import app.wristblackbox.core.model.GapReason
import app.wristblackbox.core.model.RecordingGap
import app.wristblackbox.core.model.RetentionDays
import app.wristblackbox.core.model.SettingsUpdatePayload
import app.wristblackbox.core.model.WatchIndexSnapshot
import app.wristblackbox.mobile.R
import app.wristblackbox.mobile.WristBlackBoxMobileApp
import app.wristblackbox.mobile.data.ImportedClip
import kotlinx.coroutines.delay
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private sealed interface TimelineEntry {
    val sortTimeMs: Long

    data class SegmentEntry(val segment: AudioSegment) : TimelineEntry {
        override val sortTimeMs: Long get() = segment.startEpochMs
    }

    data class GapEntry(val gap: RecordingGap) : TimelineEntry {
        override val sortTimeMs: Long get() = gap.startEpochMs
    }

    data class BookmarkEntry(val bookmark: Bookmark) : TimelineEntry {
        override val sortTimeMs: Long get() = bookmark.timestampEpochMs
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as WristBlackBoxMobileApp
        val prefs = getSharedPreferences("wbb_mobile_prefs", Context.MODE_PRIVATE)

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
                var selectedTab by remember { mutableIntStateOf(0) }

                DisposableEffect(Unit) {
                    app.syncClient.startListening()
                    app.billingRepository.connectAndRefresh()
                    onDispose { app.syncClient.stopListening() }
                }

                if (!consentAccepted) {
                    MobileConsentScreen {
                        prefs.edit().putBoolean("consent_accepted", true).apply()
                        consentAccepted = true
                    }
                } else {
                    Scaffold(
                        bottomBar = {
                            NavigationBar {
                                NavigationBarItem(
                                    selected = selectedTab == 0,
                                    onClick = { selectedTab = 0 },
                                    icon = { Text("●") },
                                    label = { Text(stringResource(R.string.tab_timeline)) }
                                )
                                NavigationBarItem(
                                    selected = selectedTab == 1,
                                    onClick = { selectedTab = 1 },
                                    icon = { Text("♪") },
                                    label = { Text(stringResource(R.string.tab_clips)) }
                                )
                                NavigationBarItem(
                                    selected = selectedTab == 2,
                                    onClick = { selectedTab = 2 },
                                    icon = { Text("⚙") },
                                    label = { Text(stringResource(R.string.tab_settings)) }
                                )
                            }
                        }
                    ) { innerPadding ->
                        Surface(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(innerPadding)
                        ) {
                            when (selectedTab) {
                                0 -> TimelineTab(
                                    snapshot = snapshot,
                                    syncStatus = syncStatus,
                                    isTransferring = isTransferring,
                                    hasFailedExport = lastFailedRequest != null,
                                    entitlement = entitlement,
                                    onRefresh = { app.syncClient.requestIndexRefresh() },
                                    onRetryExport = { app.syncClient.retryLastExport() },
                                    onAddBookmark = { app.syncClient.addRemoteBookmark() },
                                    onExportRange = { startMs, endMs ->
                                        val durationMs = (endMs - startMs).coerceAtLeast(0L)
                                        if (EntitlementManager.canExportDuration(durationMs, entitlement)) {
                                            app.syncClient.requestSelectiveExport(startMs, endMs)
                                        } else {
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
                                    resolveFile = { app.clipStore.resolveFile(it) },
                                    onShare = { clip ->
                                        startActivity(
                                            Intent.createChooser(
                                                app.clipStore.buildShareIntent(clip),
                                                "오디오 클립 공유"
                                            )
                                        )
                                    },
                                    onDelete = { clip -> app.clipStore.deleteClip(clip) }
                                )
                                2 -> SettingsAndProTab(
                                    snapshot = snapshot,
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
                                    onPurchasePro = { app.billingRepository.launchProPurchase(this@MainActivity) },
                                    onRestore = { app.billingRepository.restorePurchases() }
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
private fun MobileConsentScreen(onAccept: () -> Unit) {
    Surface(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = "Wrist BlackBox",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = "로컬 우선(Local-First) 녹음 및 법적 고지",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "• 본 앱은 클라우드 서버로 음성을 자동 전송하지 않습니다.\n" +
                    "• 워치에서 녹음된 파일은 지정 기간(1/3/7일) 동안 워치 내부에만 순환 보관됩니다.\n" +
                    "• 사용자가 선택한 구간의 원음만 SHA-256 무결성 검증 후 폰으로 가져옵니다.\n" +
                    "• 대한민국 통신비밀보호법 제14조 등 거주 지역의 녹음·동의 법령을 반드시 준수해 사용하세요.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(24.dp))
            Button(
                onClick = onAccept,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("내용을 확인했으며 동의하고 시작합니다")
            }
        }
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
    onTogglePin: (AudioSegment) -> Unit
) {
    val timeFmt = remember { SimpleDateFormat("MM/dd HH:mm", Locale.getDefault()) }
    var rangeStartSeg by remember { mutableStateOf<AudioSegment?>(null) }

    val timelineEntries = remember(snapshot) {
        if (snapshot == null) {
            emptyList()
        } else {
            buildList {
                snapshot.segments.forEach { add(TimelineEntry.SegmentEntry(it)) }
                snapshot.gaps.forEach { add(TimelineEntry.GapEntry(it)) }
                snapshot.bookmarks.forEach { add(TimelineEntry.BookmarkEntry(it)) }
            }.sortedByDescending { it.sortTimeMs }
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (snapshot?.isRecording == true) "워치 녹음 중" else "대기 중",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = if (snapshot?.isRecording == true) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.primary
                                }
                            )
                            Text(
                                text = syncStatus,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (snapshot?.isRecording == true) {
                                TextButton(onClick = onAddBookmark) {
                                    Text("북마크")
                                }
                            }
                            OutlinedButton(onClick = onRefresh) {
                                Text(stringResource(R.string.sync_refresh))
                            }
                        }
                    }
                    if (isTransferring) {
                        Spacer(modifier = Modifier.height(8.dp))
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    if (hasFailedExport && !isTransferring) {
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedButton(onClick = onRetryExport, modifier = Modifier.fillMaxWidth()) {
                            Text("중단된 구간 전송 재시도")
                        }
                    }
                    snapshot?.let { s ->
                        Spacer(modifier = Modifier.height(8.dp))
                        val freeMb = s.freeStorageBytes / (1024L * 1024L)
                        Text(
                            text = "배터리 ${s.batteryPercent}% · 여유 ${freeMb}MB · 보관 ${s.retentionDays}일 · 북마크 ${s.bookmarks.size}개 · 누락 ${s.gaps.size}건",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        rangeStartSeg?.let { startSeg ->
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "범위 시작: ${timeFmt.format(Date(startSeg.startEpochMs))} (끝 세그먼트 선택)",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { rangeStartSeg = null }) {
                            Text("취소")
                        }
                    }
                }
            }
        }

        if (timelineEntries.isEmpty()) {
            item {
                Text(
                    text = "표시할 워치 세그먼트 메타데이터가 없습니다.\n갤럭시 워치에서 녹음을 시작한 뒤 새로고침을 눌러 주세요.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 24.dp)
                )
            }
        } else {
            items(
                items = timelineEntries,
                key = { entry ->
                    when (entry) {
                        is TimelineEntry.SegmentEntry -> "seg_${entry.segment.id}"
                        is TimelineEntry.GapEntry -> "gap_${entry.gap.id}"
                        is TimelineEntry.BookmarkEntry -> "bm_${entry.bookmark.id}"
                    }
                }
            ) { entry ->
                when (entry) {
                    is TimelineEntry.GapEntry -> {
                        val gap = entry.gap
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Text(
                                    text = "녹음 공백 · ${gapLabelKo(gap.reason)}",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = "${timeFmt.format(Date(gap.startEpochMs))} ~ ${timeFmt.format(Date(gap.endEpochMs))}" +
                                        if (gap.note.isNotBlank()) " · ${gap.note}" else "",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                        }
                    }
                    is TimelineEntry.BookmarkEntry -> {
                        val bm = entry.bookmark
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "★ ${bm.label}",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = timeFmt.format(Date(bm.timestampEpochMs)),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                            }
                        }
                    }
                    is TimelineEntry.SegmentEntry -> {
                        val seg = entry.segment
                        val isRangeStart = rangeStartSeg?.id == seg.id
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                        ) {
                            Column(modifier = Modifier.padding(14.dp)) {
                                Text(
                                    text = "${timeFmt.format(Date(seg.startEpochMs))} ~ ${timeFmt.format(Date(seg.endEpochMs))}",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                val sizeMb = seg.sizeBytes / (1024.0 * 1024.0)
                                Text(
                                    text = String.format(
                                        Locale.getDefault(),
                                        "%.1f MB · %d kbps%s",
                                        sizeMb,
                                        seg.bitrateBps / 1000,
                                        if (seg.pinned) " · 고정됨(삭제 보호)" else ""
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                                        enabled = !isTransferring
                                    ) {
                                        Text(if (rangeStartSeg == null) "가져오기" else "이 범위 추출")
                                    }
                                    OutlinedButton(
                                        onClick = { rangeStartSeg = if (isRangeStart) null else seg }
                                    ) {
                                        Text(if (isRangeStart) "시작 해제" else "범위 시작")
                                    }
                                    TextButton(onClick = { onTogglePin(seg) }) {
                                        Text(
                                            if (seg.pinned) "해제"
                                            else if (entitlement.isProUnlocked) "고정"
                                            else "고정(Pro)"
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
}

@Composable
private fun ImportedClipsTab(
    clips: List<ImportedClip>,
    resolveFile: (ImportedClip) -> File,
    onShare: (ImportedClip) -> Unit,
    onDelete: (ImportedClip) -> Unit
) {
    val timeFmt = remember { SimpleDateFormat("MM/dd HH:mm", Locale.getDefault()) }
    var playingClipId by remember { mutableStateOf<String?>(null) }
    var isPaused by remember { mutableStateOf(false) }
    var currentPositionMs by remember { mutableLongStateOf(0L) }
    var totalDurationMs by remember { mutableLongStateOf(0L) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }

    fun releasePlayer() {
        runCatching { player?.stop() }
        runCatching { player?.release() }
        player = null
        playingClipId = null
        isPaused = false
        currentPositionMs = 0L
        totalDurationMs = 0L
    }

    DisposableEffect(Unit) {
        onDispose { releasePlayer() }
    }

    LaunchedEffect(playingClipId, isPaused) {
        while (playingClipId != null && !isPaused && player != null) {
            currentPositionMs = runCatching { player?.currentPosition?.toLong() ?: 0L }.getOrDefault(0L)
            delay(400L)
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (clips.isEmpty()) {
            item {
                Text(
                    text = "가져온 오디오 클립이 아직 없습니다.\n타임라인에서 필요한 구간만 선택해 가져오세요.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            items(clips, key = { it.requestId }) { clip ->
                val isActive = playingClipId == clip.requestId
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(
                            text = "${timeFmt.format(Date(clip.startEpochMs))} ~ ${timeFmt.format(Date(clip.endEpochMs))}",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "SHA-256 검증 완료 · ${clip.sha256Hex.take(12)}...",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        if (isActive && totalDurationMs > 0L) {
                            Spacer(modifier = Modifier.height(6.dp))
                            val progress = (currentPositionMs.toFloat() / totalDurationMs.toFloat()).coerceIn(0f, 1f)
                            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                            Text(
                                text = "${formatMs(currentPositionMs)} / ${formatMs(totalDurationMs)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                                                mp.prepare()
                                                totalDurationMs = mp.duration.toLong()
                                                mp.start()
                                                player = mp
                                                playingClipId = clip.requestId
                                                isPaused = false
                                            }.onFailure {
                                                runCatching { mp.release() }
                                            }
                                        }
                                    }
                                }
                            ) {
                                Text(if (isActive && !isPaused) "일시정지" else "재생")
                            }
                            if (isActive) {
                                OutlinedButton(onClick = { releasePlayer() }) { Text("정지") }
                            }
                            OutlinedButton(onClick = { onShare(clip) }) { Text("공유") }
                            TextButton(
                                onClick = {
                                    if (isActive) releasePlayer()
                                    onDelete(clip)
                                }
                            ) { Text("삭제") }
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
    entitlement: EntitlementState,
    formattedPrice: String,
    billingStatus: String,
    onSelectRetention: (RetentionDays) -> Unit,
    onSelectBatteryGuard: (Int) -> Unit,
    onPurchasePro: () -> Unit,
    onRestore: () -> Unit
) {
    val context = LocalContext.current
    val currentRetention = snapshot?.retentionDays ?: 1
    val currentBatteryGuard = snapshot?.batteryGuardPercent ?: 15

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = stringResource(R.string.pro_title),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = if (entitlement.isProUnlocked) {
                            "활성화됨 · 3일/7일 보관, 구간 무제한 추출, 삭제 보호 핀, 배터리 보호 임계값 사용 가능"
                        } else {
                            "일회성 구매 ($formattedPrice) · 구독 없음\n• 3일 / 7일 순환 보관 확장\n• 15분 초과 연속 구간 병합 추출\n• 중요 세그먼트 고정(자동 삭제 보호)\n• 배터리 보호 임계값 설정 & 북마크 무제한"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = billingStatus,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    if (!entitlement.isProUnlocked) {
                        Button(
                            onClick = onPurchasePro,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Pro 잠금 해제 ($formattedPrice)")
                        }
                    }
                    TextButton(
                        onClick = onRestore,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.pro_restore))
                    }
                }
            }
        }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "워치 순환 보관 기간",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        RetentionDays.entries.forEach { option ->
                            val allowed = EntitlementManager.canUseRetention(option, entitlement)
                            FilterChip(
                                selected = currentRetention == option.days,
                                onClick = { if (allowed) onSelectRetention(option) else onPurchasePro() },
                                label = {
                                    Text(if (allowed) "${option.days}일" else "${option.days}일(Pro)")
                                }
                            )
                        }
                    }
                }
            }
        }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "워치 배터리 보호 자동 중지 임계값",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    val proAllowed = EntitlementManager.canConfigureBatteryGuard(entitlement)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(10, 15, 20, 30).forEach { pct ->
                            FilterChip(
                                selected = currentBatteryGuard == pct,
                                onClick = { if (proAllowed) onSelectBatteryGuard(pct) else onPurchasePro() },
                                label = { Text("${pct}%") }
                            )
                        }
                    }
                    if (!proAllowed) {
                        Text(
                            text = "기본 15% · 사용자 지정은 Pro 잠금 해제 후 가능합니다.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        item {
            Text(
                text = "프라이버시 보장: 외부 클라우드·분석·광고 SDK 0개 · ${context.packageName}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private fun gapLabelKo(reason: GapReason): String = when (reason) {
    GapReason.PHONE_CALL_INTERRUPTION -> "통화 중단"
    GapReason.PERMISSION_REVOKED -> "권한 해제"
    GapReason.BATTERY_GUARD_STOPPED -> "배터리 보호 중지"
    GapReason.STORAGE_LIMIT_EMERGENCY_STOP -> "저장공간 부족 중지"
    GapReason.AUDIO_FOCUS_LOST -> "오디오 포커스 손실"
    GapReason.SERVICE_RESTARTED -> "서비스 재시작 복구"
    GapReason.USER_PAUSED -> "사용자 일시정지"
}

private fun formatMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return String.format(Locale.getDefault(), "%02d:%02d", min, sec)
}
