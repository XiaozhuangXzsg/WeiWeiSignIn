package com.lzu.vvsignin.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.lzu.vvsignin.data.storage.ThemeMode

// 原神·薇斯纳（Vesna）核心色盘：至冬冰蓝 × 风仙青碧 × 璨金细边
val VesnaTeal = Color(0xFF178B94)
val VesnaMint = Color(0xFF39C3BC)
val VesnaMintGlow = Color(0xFF5CE0D8)
val VesnaGold = Color(0xFFC99A42)
val VesnaGoldLight = Color(0xFFF2CE85)
val VesnaCream = Color(0xFFFDF2E6)
val VesnaMidnight = Color(0xFF0B1622)
val VesnaSurfaceDark = Color(0xFF132436)
val VesnaSurfaceVariantDark = Color(0xFF1C334A)

val SignSuccessGreen = Color(0xFF148A63)
val SignWarnOrange = Color(0xFFD9822B)
val SignErrorRed = Color(0xFFBA1A1A)

private val VesnaLightColors = lightColorScheme(
    primary = VesnaTeal,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD7F3F2),
    onPrimaryContainer = Color(0xFF07363A),
    secondary = Color(0xFF3F6A86),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDFEEFA),
    onSecondaryContainer = Color(0xFF0D2B3E),
    tertiary = VesnaGold,
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFAF0D7),
    onTertiaryContainer = Color(0xFF422E05),
    background = Color(0xFFF4F9FB),
    onBackground = Color(0xFF14222D),
    surface = Color(0xFFFFFDF9),
    onSurface = Color(0xFF14222D),
    surfaceVariant = Color(0xFFE7F0F4),
    onSurfaceVariant = Color(0xFF475C6B),
    outline = Color(0xFFB5CBD4),
    error = SignErrorRed,
)

private val VesnaDarkColors = darkColorScheme(
    primary = VesnaMintGlow,
    onPrimary = Color(0xFF003735),
    primaryContainer = Color(0xFF11464B),
    onPrimaryContainer = Color(0xFFCFFAF6),
    secondary = Color(0xFF9AC8E8),
    onSecondary = Color(0xFF082E46),
    secondaryContainer = Color(0xFF193C56),
    onSecondaryContainer = Color(0xFFD6ECFC),
    tertiary = VesnaGoldLight,
    onTertiary = Color(0xFF3D2A04),
    tertiaryContainer = Color(0xFF4D3910),
    onTertiaryContainer = Color(0xFFFFEAB8),
    background = VesnaMidnight,
    onBackground = Color(0xFFE8F3FA),
    surface = VesnaSurfaceDark,
    onSurface = Color(0xFFE8F3FA),
    surfaceVariant = VesnaSurfaceVariantDark,
    onSurfaceVariant = Color(0xFFA2BACB),
    outline = Color(0xFF314F69),
    error = Color(0xFFFFB4AB),
)

@Composable
fun VvSignInTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    content: @Composable () -> Unit,
) {
    val isDark = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.VESNA_LIGHT -> false
        ThemeMode.VESNA_DARK -> true
    }
    MaterialTheme(
        colorScheme = if (isDark) VesnaDarkColors else VesnaLightColors,
        content = content,
    )
}
