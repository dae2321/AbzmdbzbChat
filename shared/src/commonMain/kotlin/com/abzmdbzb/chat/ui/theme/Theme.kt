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

/**
 * 统一三端色彩系统：暖墨 / 宣纸极简中性色。
 * 彻底移除亮钴蓝（#4D6BFE）与冷蓝黑等模板化配色，
 * 强调色克制为雾钢蓝与釉陶，只在焦点、链接、关键操作与状态处出现。
 */
/**
 * 色彩系统对齐 OpenChamber 官方签名主题（openchamber-dark / openchamber-light）：
 * 深色为暖墨黑 + 赤陶橙强调色，浅色为暖纸白 + 暖陶强调色，气泡与卡片使用同源暖棕/暖灰层级。
 */
object AppColors {
    val Accent = Color(0xFFB35017)
    val AccentHover = Color(0xFF9A4310)
    val Terracotta = Color(0xFFDA7C47)
    val Sky = Color(0xFF5D99A9)
    val Emerald = Color(0xFF76AD4F)
    val Amber = Color(0xFFC67F13)
    val Rose = Color(0xFFDA5B4A)

    // OpenChamber Dark：背景 #120f0e，深井/轨道 #0e0c0b，卡片 #1b1918，控件 #23201d
    val BgDark = Color(0xFF120F0E)
    val RailDark = Color(0xFF0E0C0B)
    val SurfaceDark = Color(0xFF120F0E)
    val SurfaceLowDark = Color(0xFF171616)
    val SurfaceCardDark = Color(0xFF1B1918)
    val SurfaceHighDark = Color(0xFF23201D)
    val SurfaceTopDark = Color(0xFF2D2925)
    val OutlineDark = Color(0xFF302E2B)
    val OutlineSoftDark = Color(0xFF242323)
    val TextDark = Color(0xFFEBE7DC)
    val TextDimDark = Color(0xFF9A978D)
    val PrimaryContainerDark = Color(0xFF2D1C12)

    // OpenChamber Light：背景 #fdfcfa，卡片 #f3f2f0，暖纸层级
    val BgLight = Color(0xFFFDFCFA)
    val RailLight = Color(0xFFF7F6F4)
    val SurfaceLight = Color(0xFFFDFCFA)
    val SurfaceLowLight = Color(0xFFFAF9F7)
    val SurfaceHighLight = Color(0xFFF3F2F0)
    val OutlineLight = Color(0xFFE5E1DE)
    val OutlineSoftLight = Color(0xFFEDEAE6)
    val TextLight = Color(0xFF262521)
    val TextDimLight = Color(0xFF696960)
    val PrimaryContainerLight = Color(0xFFF3E9E3)
}

internal val LocalDesktopClient = staticCompositionLocalOf { false }
val LocalDarkTheme = staticCompositionLocalOf { false }

fun appSansFont(): FontFamily = if (isDesktopPlatform) systemNamedFont("Noto Sans SC", FontFamily.SansSerif) else FontFamily.Default

fun appDisplayFont(): FontFamily = if (isDesktopPlatform) systemNamedFont("Noto Serif SC", FontFamily.Serif) else FontFamily.Serif

fun appMonoFont(): FontFamily = if (isDesktopPlatform) systemNamedFont("Cascadia Mono", FontFamily.Monospace) else FontFamily.Monospace

fun resolveDarkTheme(themeMode: String, systemDark: Boolean = false): Boolean = when (themeMode.uppercase()) {
    "DARK" -> true
    "LIGHT" -> false
    else -> systemDark
}

private val DarkScheme = darkColorScheme(
    primary = Color(0xFFDA7C47),
    onPrimary = Color(0xFF1B110B),
    primaryContainer = AppColors.PrimaryContainerDark,
    onPrimaryContainer = Color(0xFFF4C7AC),
    secondary = Color(0xFFBBB5A8),
    onSecondary = Color(0xFF171311),
    secondaryContainer = AppColors.SurfaceHighDark,
    onSecondaryContainer = AppColors.TextDark,
    tertiary = Color(0xFF76AD4F),
    background = AppColors.BgDark,
    onBackground = AppColors.TextDark,
    surface = AppColors.SurfaceDark,
    onSurface = AppColors.TextDark,
    surfaceVariant = AppColors.SurfaceCardDark,
    onSurfaceVariant = AppColors.TextDimDark,
    surfaceDim = AppColors.RailDark,
    surfaceBright = AppColors.SurfaceTopDark,
    surfaceContainerLowest = AppColors.RailDark,
    surfaceContainerLow = AppColors.SurfaceLowDark,
    surfaceContainer = AppColors.SurfaceCardDark,
    surfaceContainerHigh = AppColors.SurfaceHighDark,
    surfaceContainerHighest = AppColors.SurfaceTopDark,
    outline = AppColors.OutlineDark,
    outlineVariant = AppColors.OutlineSoftDark,
    error = Color(0xFFDA5B4A),
    onError = Color(0xFF1B0B09),
    errorContainer = Color(0xFF3A1B17),
    onErrorContainer = Color(0xFFF6C6BF),
    scrim = Color(0xB3000000),
)

private val LightScheme = lightColorScheme(
    primary = AppColors.Accent,
    onPrimary = Color.White,
    primaryContainer = AppColors.PrimaryContainerLight,
    onPrimaryContainer = Color(0xFF6E2F0D),
    secondary = AppColors.TextDimLight,
    onSecondary = Color.White,
    secondaryContainer = AppColors.SurfaceHighLight,
    onSecondaryContainer = AppColors.TextLight,
    tertiary = Color(0xFF517734),
    background = AppColors.BgLight,
    onBackground = AppColors.TextLight,
    surface = AppColors.SurfaceLight,
    onSurface = AppColors.TextLight,
    surfaceVariant = AppColors.SurfaceHighLight,
    onSurfaceVariant = AppColors.TextDimLight,
    surfaceDim = AppColors.RailLight,
    surfaceBright = Color.White,
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = AppColors.SurfaceLowLight,
    surfaceContainer = AppColors.SurfaceHighLight,
    surfaceContainerHigh = Color(0xFFECEAE7),
    surfaceContainerHighest = Color(0xFFE5E1DE),
    outline = AppColors.OutlineLight,
    outlineVariant = AppColors.OutlineSoftLight,
    error = Color(0xFFB7493F),
    onError = Color.White,
    errorContainer = Color(0xFFFBEAE7),
    onErrorContainer = Color(0xFF7D2921),
    scrim = Color(0x66393234),
)

internal val DesktopDark = DarkScheme
internal val DesktopLight = LightScheme

@Composable
fun AppTheme(darkTheme: Boolean = isSystemInDarkTheme(), desktopClient: Boolean = false, content: @Composable () -> Unit) {
    val scheme = when {
        desktopClient -> if (darkTheme) DesktopDark else DesktopLight
        darkTheme -> DarkScheme
        else -> LightScheme
    }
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
    CompositionLocalProvider(LocalDarkTheme provides darkTheme, LocalDesktopClient provides desktopClient) {
        MaterialTheme(colorScheme = scheme, typography = typography, content = content)
    }
}
