package app.wristblackbox.mobile.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val BlackBoxDarkColors = darkColorScheme(
    primary = Color(0xFFF59E0B),
    onPrimary = Color(0xFF0F1115),
    background = Color(0xFF0F1115),
    onBackground = Color(0xFFF3F4F6),
    surface = Color(0xFF171A21),
    onSurface = Color(0xFFF3F4F6),
    surfaceVariant = Color(0xFF222732),
    onSurfaceVariant = Color(0xFF9CA3AF),
    error = Color(0xFFEF4444)
)

@Composable
fun WristBlackBoxTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = BlackBoxDarkColors,
        content = content
    )
}
