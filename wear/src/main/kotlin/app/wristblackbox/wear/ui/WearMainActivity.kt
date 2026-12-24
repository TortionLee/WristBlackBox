package app.wristblackbox.wear.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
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
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Text
import androidx.wear.compose.material.TimeText
import app.wristblackbox.wear.R
import app.wristblackbox.wear.WristBlackBoxWearApp
import app.wristblackbox.wear.recording.RecordingService

/**
 * Wear OS Compose UI compliant with WO-V14 (12sp+ essential text), WO-V16 (192dp round safe),
 * and minimum 48x48dp touch targets.
 */
class WearMainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val repo = (application as WristBlackBoxWearApp).segmentRepository

        setContent {
            MaterialTheme {
                val snapshot by repo.snapshot.collectAsState()
                var consentAccepted by remember { mutableStateOf(repo.consentAccepted) }
                val context = LocalContext.current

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
                    hasPermissions = result.values.all { it }
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0xFF0F1115))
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
                        else -> ControlScreen(
                            isRecording = snapshot.isRecording,
                            segmentCount = snapshot.segments.size,
                            retentionDays = snapshot.retentionDays,
                            batteryPercent = snapshot.batteryPercent,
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
                            onBookmark = { repo.addBookmark() }
                        )
                    }
                }
            }
        }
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
            Text(
                text = stringResource(R.string.consent_title),
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = Color(0xFFF59E0B),
                textAlign = TextAlign.Center
            )
        }
        item {
            Text(
                text = stringResource(R.string.consent_body),
                fontSize = 12.sp,
                color = Color(0xFFE5E7EB),
                textAlign = TextAlign.Center
            )
        }
        item {
            Chip(
                onClick = onAccept,
                label = { Text(stringResource(R.string.consent_accept), fontSize = 12.sp) },
                colors = ChipDefaults.primaryChipColors(
                    backgroundColor = Color(0xFFF59E0B),
                    contentColor = Color(0xFF0F1115)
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
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item {
            Text(
                text = stringResource(R.string.perm_rationale),
                fontSize = 12.sp,
                color = Color(0xFFE5E7EB),
                textAlign = TextAlign.Center
            )
        }
        item {
            Chip(
                onClick = onGrant,
                label = { Text(stringResource(R.string.perm_grant), fontSize = 12.sp) },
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
    segmentCount: Int,
    retentionDays: Int,
    batteryPercent: Int,
    onToggleRecord: () -> Unit,
    onBookmark: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = if (isRecording) stringResource(R.string.status_recording) else stringResource(R.string.status_idle),
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            color = if (isRecording) Color(0xFFEF4444) else Color(0xFF9CA3AF)
        )
        Spacer(modifier = Modifier.height(6.dp))
        Button(
            onClick = onToggleRecord,
            colors = ButtonDefaults.buttonColors(
                backgroundColor = if (isRecording) Color(0xFFEF4444) else Color(0xFFF59E0B),
                contentColor = if (isRecording) Color.White else Color(0xFF0F1115)
            ),
            modifier = Modifier.sizeIn(minWidth = 64.dp, minHeight = 64.dp)
        ) {
            Text(
                text = if (isRecording) stringResource(R.string.action_stop) else stringResource(R.string.action_start),
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        if (isRecording) {
            Chip(
                onClick = onBookmark,
                label = { Text(stringResource(R.string.action_bookmark), fontSize = 12.sp) },
                colors = ChipDefaults.secondaryChipColors(),
                modifier = Modifier.sizeIn(minHeight = 48.dp)
            )
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "${retentionDays}d · ${segmentCount}seg · ${batteryPercent}%",
            fontSize = 12.sp,
            color = Color(0xFF9CA3AF)
        )
    }
}
