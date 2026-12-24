package com.abzmdbzb.chat.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import com.abzmdbzb.chat.core.store.isDesktopPlatform
import com.abzmdbzb.chat.core.store.systemNamedFont

object AppColors {
    val Accent = Color(0xFF4D6BFE)
    val AccentHover = Color(0xFF3E5BEE)
    val Sky = Color(0xFF38BDF8)
    val Emerald = Color(0xFF2BA471)
    val Amber = Color(0xFFD9941E)
    val Rose = Color(0xFFE05252)

    // 深色：墨蓝黑（Obsidian Ink）
    val BgDark = Color(0xFF0B0E14)
    val RailDark = Color(0xFF0F131B)
    val SurfaceDark = Color(0xFF151B26)
    val SurfaceHighDark = Color(0xFF1C2432)
    val SurfaceTopDark = Color(0xFF263145)
    val OutlineDark = Color(0xFF283245)
    val OutlineSoftDark = Color(0xFF1C2432)
    val TextDark = Color(0xFFEDF1F8)
    val TextDimDark = Color(0xFF98A4B8)
    val PrimaryContainerDark = Color(0xFF1A2750)

    // 浅色：温润瓷白（Porcelain）
    val BgLight = Color(0xFFF5F6FA)
    val RailLight = Color(0xFFF0F2F7)
    val SurfaceLight = Color(0xFFFFFFFF)
    val SurfaceLowLight = Color(0xFFF7F8FC)
    val SurfaceHighLight = Color(0xFFEDF0F7)
    val OutlineLight = Color(0xFFE1E5EF)
    val OutlineSoftLight = Color(0xFFEBEEF5)
    val TextLight = Color(0xFF171B26)
    val TextDimLight = Color(0xFF5F687B)
    val PrimaryContainerLight = Color(0xFFEAEFFF)
}

val LocalDarkTheme = staticCompositionLocalOf { false }

fun appSansFont(): FontFamily = if (isDesktopPlatform) systemNamedFont("Noto Sans SC", FontFamily.SansSerif) else FontFamily.Default

fun appDisplayFont(): FontFamily = if (isDesktopPlatform) systemNamedFont("Noto Serif SC", FontFamily.Serif) else FontFamily.Serif

fun appMonoFont(): FontFamily = if (isDesktopPlatform) systemNamedFont("JetBrains Mono", FontFamily.Monospace) else FontFamily.Monospace

fun resolveDarkTheme(themeMode: String, systemDark: Boolean = false): Boolean = when (themeMode.uppercase()) {
    "DARK" -> true
    "LIGHT" -> false
    else -> systemDark
}

private val DarkScheme = darkColorScheme(
    primary = AppColors.Accent,
    onPrimary = Color.White,
    primaryContainer = AppColors.PrimaryContainerDark,
    onPrimaryContainer = Color(0xFFC4D2FF),
    secondary = Color(0xFFA8B3C7),
    onSecondary = AppColors.BgDark,
    secondaryContainer = AppColors.SurfaceHighDark,
    onSecondaryContainer = AppColors.TextDark,
    tertiary = AppColors.Sky,
    background = AppColors.BgDark,
    onBackground = AppColors.TextDark,
    surface = AppColors.SurfaceDark,
    onSurface = AppColors.TextDark,
    surfaceVariant = AppColors.SurfaceHighDark,
    onSurfaceVariant = AppColors.TextDimDark,
    surfaceDim = AppColors.BgDark,
    surfaceBright = AppColors.SurfaceHighDark,
    surfaceContainerLowest = AppColors.RailDark,
    surfaceContainerLow = Color(0xFF111720),
    surfaceContainer = AppColors.SurfaceDark,
    surfaceContainerHigh = AppColors.SurfaceHighDark,
    surfaceContainerHighest = AppColors.SurfaceTopDark,
    outline = AppColors.OutlineDark,
    outlineVariant = AppColors.OutlineSoftDark,
    error = AppColors.Rose,
    onError = Color.White,
    errorContainer = Color(0xFF3B1D26),
    onErrorContainer = Color(0xFFFFC8CC),
    scrim = Color(0xB8000000),
)

private val LightScheme = lightColorScheme(
    primary = AppColors.Accent,
    onPrimary = Color.White,
    primaryContainer = AppColors.PrimaryContainerLight,
    onPrimaryContainer = Color(0xFF2944C7),
    secondary = AppColors.TextDimLight,
    onSecondary = Color.White,
    secondaryContainer = AppColors.SurfaceHighLight,
    onSecondaryContainer = AppColors.TextLight,
    tertiary = Color(0xFF0284C7),
    background = AppColors.BgLight,
    onBackground = AppColors.TextLight,
    surface = AppColors.SurfaceLight,
    onSurface = AppColors.TextLight,
    surfaceVariant = AppColors.SurfaceHighLight,
    onSurfaceVariant = AppColors.TextDimLight,
    surfaceDim = AppColors.RailLight,
    surfaceBright = Color.White,
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = AppColors.SurfaceLowLight,
    surfaceContainer = AppColors.SurfaceLight,
    surfaceContainerHigh = AppColors.SurfaceHighLight,
    surfaceContainerHighest = Color(0xFFE3E8F3),
    outline = AppColors.OutlineLight,
    outlineVariant = AppColors.OutlineSoftLight,
    error = AppColors.Rose,
    onError = Color.White,
    errorContainer = Color(0xFFFFE8E8),
    onErrorContainer = Color(0xFF9B2323),
    scrim = Color(0x660B0E14),
)

@Composable
fun AppTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val scheme = if (darkTheme) DarkScheme else LightScheme
    val sans = appSansFont()
    val base = Typography()
    val typography = base.copy(
        displayLarge = base.displayLarge.copy(fontFamily = sans),
        displayMedium = base.displayMedium.copy(fontFamily = sans),
        displaySmall = base.displaySmall.copy(fontFamily = sans),
        headlineLarge = base.headlineLarge.copy(fontFamily = sans),
        headlineMedium = base.headlineMedium.copy(fontFamily = sans),
        headlineSmall = base.headlineSmall.copy(fontFamily = sans),
        titleLarge = base.titleLarge.copy(fontFamily = sans),
        titleMedium = base.titleMedium.copy(fontFamily = sans),
        titleSmall = base.titleSmall.copy(fontFamily = sans),
        bodyLarge = base.bodyLarge.copy(fontFamily = sans),
        bodyMedium = base.bodyMedium.copy(fontFamily = sans),
        bodySmall = base.bodySmall.copy(fontFamily = sans),
        labelLarge = base.labelLarge.copy(fontFamily = sans),
        labelMedium = base.labelMedium.copy(fontFamily = sans),
        labelSmall = base.labelSmall.copy(fontFamily = sans),
    )
    CompositionLocalProvider(LocalDarkTheme provides darkTheme) {
        MaterialTheme(colorScheme = scheme, typography = typography, content = content)
    }
}
