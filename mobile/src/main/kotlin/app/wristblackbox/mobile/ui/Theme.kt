package app.wristblackbox.mobile.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object AppColors {
    val Background = Color(0xFF0E1117)
    val Surface = Color(0xFF161B24)
    val SurfaceVariant = Color(0xFF1F2633)
    val Border = Color(0xFF2B3547)
    val Primary = Color(0xFF5B8DEF)
    val Emerald = Color(0xFF22C55E)
    val Amber = Color(0xFFF59E0B)
    val RecordRed = Color(0xFFF43F5E)
    val TextPrimary = Color(0xFFF1F5F9)
    val TextSecondary = Color(0xFF94A3B8)
}

private val BlackBoxDarkColors = darkColorScheme(
    primary = AppColors.Primary,
    onPrimary = Color.White,
    secondary = AppColors.Emerald,
    onSecondary = Color(0xFF052E16),
    background = AppColors.Background,
    onBackground = AppColors.TextPrimary,
    surface = AppColors.Surface,
    onSurface = AppColors.TextPrimary,
    surfaceVariant = AppColors.SurfaceVariant,
    onSurfaceVariant = AppColors.TextSecondary,
    error = AppColors.RecordRed,
    onError = Color.White,
    errorContainer = Color(0xFF3A1D24),
    onErrorContainer = Color(0xFFFDA4AF),
    secondaryContainer = Color(0xFF142D23),
    onSecondaryContainer = Color(0xFF86EFAC)
)

private val BlackBoxTypography = Typography(
    headlineMedium = TextStyle(
        fontSize = 24.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.3).sp
    ),
    titleLarge = TextStyle(
        fontSize = 20.sp,
        fontWeight = FontWeight.Bold
    ),
    titleMedium = TextStyle(
        fontSize = 16.sp,
        fontWeight = FontWeight.SemiBold
    ),
    titleSmall = TextStyle(
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        lineHeight = 21.sp
    ),
    bodySmall = TextStyle(
        fontSize = 12.sp,
        lineHeight = 17.sp
    ),
    labelLarge = TextStyle(
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold
    )
)

@Composable
fun WristBlackBoxTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = BlackBoxDarkColors,
        typography = BlackBoxTypography,
        content = content
    )
}
