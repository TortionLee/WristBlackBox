package app.wristblackbox.mobile.ui

import android.content.Context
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import app.wristblackbox.core.model.EntitlementState
import app.wristblackbox.core.model.RetentionDays
import app.wristblackbox.core.model.WatchIndexSnapshot
import app.wristblackbox.mobile.R
import app.wristblackbox.mobile.WristBlackBoxMobileApp
import app.wristblackbox.mobile.data.ImportedClip
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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
                val clips by app.clipStore.clips.collectAsState()
                val entitlement by app.billingRepository.entitlement.collectAsState()
                val price by app.billingRepository.formattedPrice.collectAsState()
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
                                    entitlement = entitlement,
                                    onRefresh = { app.syncClient.requestIndexRefresh() },
                                    onExportSegment = { seg ->
                                        app.syncClient.requestSelectiveExport(seg.startEpochMs, seg.endEpochMs)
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
                                    onShare = { clip ->
                                        startActivity(
                                            android.content.Intent.createChooser(
                                                app.clipStore.buildShareIntent(clip),
                                                "오디오 클립 공유"
                                            )
                                        )
                                    },
                                    onDelete = { clip -> app.clipStore.deleteClip(clip) }
                                )
                                2 -> SettingsAndProTab(
                                    entitlement = entitlement,
                                    formattedPrice = price,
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
    entitlement: EntitlementState,
    onRefresh: () -> Unit,
    onExportSegment: (AudioSegment) -> Unit,
    onTogglePin: (AudioSegment) -> Unit
) {
    val timeFmt = remember { SimpleDateFormat("MM/dd HH:mm", Locale.getDefault()) }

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
                        Column {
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
                        OutlinedButton(onClick = onRefresh) {
                            Text(stringResource(R.string.sync_refresh))
                        }
                    }
                    snapshot?.let { s ->
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "배터리 ${s.batteryPercent}% · 보관 ${s.retentionDays}일 · 북마크 ${s.bookmarks.size}개 · 누락 ${s.gaps.size}건",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        val segments = snapshot?.segments.orEmpty().sortedByDescending { it.startEpochMs }
        if (segments.isEmpty()) {
            item {
                Text(
                    text = "표시할 워치 세그먼트 메타데이터가 없습니다.\n갤럭시 워치에서 녹음을 시작한 뒤 새로고침을 눌러 주세요.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 24.dp)
                )
            }
        } else {
            items(segments, key = { it.id }) { seg ->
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
                            Button(onClick = { onExportSegment(seg) }) {
                                Text("이 구간 가져오기")
                            }
                            TextButton(onClick = { onTogglePin(seg) }) {
                                Text(
                                    if (seg.pinned) "고정 해제"
                                    else if (entitlement.isProUnlocked) "고정"
                                    else "고정 (Pro)"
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
private fun ImportedClipsTab(
    clips: List<ImportedClip>,
    onShare: (ImportedClip) -> Unit,
    onDelete: (ImportedClip) -> Unit
) {
    val timeFmt = remember { SimpleDateFormat("MM/dd HH:mm", Locale.getDefault()) }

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
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { onShare(clip) }) { Text("공유/내보내기") }
                            TextButton(onClick = { onDelete(clip) }) { Text("삭제") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsAndProTab(
    entitlement: EntitlementState,
    formattedPrice: String,
    onPurchasePro: () -> Unit,
    onRestore: () -> Unit
) {
    val context = LocalContext.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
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
                        "활성화됨 · 3일/7일 보관, 구간 무제한 추출, 삭제 보호 핀, 북마크 무제한 사용 가능"
                    } else {
                        "일회성 구매 ($formattedPrice) · 구독 없음\n• 3일 / 7일 순환 보관 확장\n• 15분 초과 연속 구간 병합 추출\n• 중요 세그먼트 고정(자동 삭제 보호)\n• 일일 북마크 무제한 & 배터리 보호 임계값 설정"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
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

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = "보관 기간 정책",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(4.dp))
                RetentionDays.entries.forEach { option ->
                    val allowed = EntitlementManager.canUseRetention(option, entitlement)
                    Text(
                        text = "• ${option.days}일 순환 보관 " + if (allowed) "(사용 가능)" else "(Pro 필요)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        Text(
            text = "프라이버시 보장: 외부 클라우드·분석·광고 SDK 0개 · ${context.packageName}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
