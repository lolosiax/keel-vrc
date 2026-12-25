package moe.lolosia.vrcft.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily

// 接近 WinUI 3 深色主题的中性灰配色，贴近 VRCFT 原生界面观感
private val VrcftColorScheme = darkColorScheme(
    primary = Color(0xFF60CDFF),
    onPrimary = Color(0xFF00293A),
    primaryContainer = Color(0xFF1F3A4A),
    onPrimaryContainer = Color(0xFFD6F1FF),

    secondary = Color(0xFF4FC3B8),
    onSecondary = Color(0xFF04211E),
    secondaryContainer = Color(0xFF123B37),
    onSecondaryContainer = Color(0xFFC9F1EC),

    background = Color(0xFF202020),
    onBackground = Color(0xFFFFFFFF),

    surface = Color(0xFF2B2B2B),
    onSurface = Color(0xFFFFFFFF),

    surfaceVariant = Color(0xFF333333),
    onSurfaceVariant = Color(0xFFB3B3B3),

    outline = Color(0xFF3D3D3D),
    outlineVariant = Color(0xFF4A4A4A),

    error = Color(0xFFE05D5D),
    onError = Color(0xFF1A0A0A),
    errorContainer = Color(0xFF3A1A1A),
    onErrorContainer = Color(0xFFFFD9D9),
)

@Composable
fun VrcftTheme(fontFamily: FontFamily? = null, content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = VrcftColorScheme,
        typography = typography(fontFamily),
        content = content,
    )
}

private fun typography(fontFamily: FontFamily?): Typography {
    if (fontFamily == null) return Typography()
    val base = Typography()
    return Typography(
        displayLarge = base.displayLarge.copy(fontFamily = fontFamily),
        displayMedium = base.displayMedium.copy(fontFamily = fontFamily),
        displaySmall = base.displaySmall.copy(fontFamily = fontFamily),
        headlineLarge = base.headlineLarge.copy(fontFamily = fontFamily),
        headlineMedium = base.headlineMedium.copy(fontFamily = fontFamily),
        headlineSmall = base.headlineSmall.copy(fontFamily = fontFamily),
        titleLarge = base.titleLarge.copy(fontFamily = fontFamily),
        titleMedium = base.titleMedium.copy(fontFamily = fontFamily),
        titleSmall = base.titleSmall.copy(fontFamily = fontFamily),
        bodyLarge = base.bodyLarge.copy(fontFamily = fontFamily),
        bodyMedium = base.bodyMedium.copy(fontFamily = fontFamily),
        bodySmall = base.bodySmall.copy(fontFamily = fontFamily),
        labelLarge = base.labelLarge.copy(fontFamily = fontFamily),
        labelMedium = base.labelMedium.copy(fontFamily = fontFamily),
        labelSmall = base.labelSmall.copy(fontFamily = fontFamily),
    )
}
