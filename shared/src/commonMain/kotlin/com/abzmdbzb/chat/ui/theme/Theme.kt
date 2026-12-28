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
object AppColors {
    val Accent = Color(0xFF2F5175)
    val AccentHover = Color(0xFF24405D)
    val Terracotta = Color(0xFFC47D54)
    val Sky = Color(0xFF6B8FAD)
    val Emerald = Color(0xFF3E7D60)
    val Amber = Color(0xFFB57C2B)
    val Rose = Color(0xFFB8524A)

    // 深色：暖炭黑（Warm Obsidian）
    val BgDark = Color(0xFF141311)
    val RailDark = Color(0xFF11100E)
    val SurfaceDark = Color(0xFF1B1916)
    val SurfaceHighDark = Color(0xFF24211D)
    val SurfaceTopDark = Color(0xFF2E2A24)
    val OutlineDark = Color(0xFF35312A)
    val OutlineSoftDark = Color(0xFF26231E)
    val TextDark = Color(0xFFEDEAE3)
    val TextDimDark = Color(0xFF9C968A)
    val PrimaryContainerDark = Color(0xFF24313D)

    // 浅色：温润宣纸（Warm Paper）
    val BgLight = Color(0xFFF6F4EF)
    val RailLight = Color(0xFFEEEBE4)
    val SurfaceLight = Color(0xFFFCFBF8)
    val SurfaceLowLight = Color(0xFFF2EFE9)
    val SurfaceHighLight = Color(0xFFE7E3DA)
    val OutlineLight = Color(0xFFD0CBBF)
    val OutlineSoftLight = Color(0xFFE3DFD6)
    val TextLight = Color(0xFF1E1D1A)
    val TextDimLight = Color(0xFF6B655B)
    val PrimaryContainerLight = Color(0xFFE2EAF1)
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
    primary = Color(0xFF90B0CC),
    onPrimary = Color(0xFF10161C),
    primaryContainer = AppColors.PrimaryContainerDark,
    onPrimaryContainer = Color(0xFFD7E4EF),
    secondary = Color(0xFFB5AFA2),
    onSecondary = Color(0xFF1A1916),
    secondaryContainer = AppColors.SurfaceHighDark,
    onSecondaryContainer = AppColors.TextDark,
    tertiary = AppColors.Terracotta,
    background = AppColors.BgDark,
    onBackground = AppColors.TextDark,
    surface = AppColors.SurfaceDark,
    onSurface = AppColors.TextDark,
    surfaceVariant = AppColors.SurfaceHighDark,
    onSurfaceVariant = AppColors.TextDimDark,
    surfaceDim = AppColors.RailDark,
    surfaceBright = AppColors.SurfaceTopDark,
    surfaceContainerLowest = AppColors.RailDark,
    surfaceContainerLow = Color(0xFF181613),
    surfaceContainer = AppColors.SurfaceDark,
    surfaceContainerHigh = AppColors.SurfaceHighDark,
    surfaceContainerHighest = AppColors.SurfaceTopDark,
    outline = AppColors.OutlineDark,
    outlineVariant = AppColors.OutlineSoftDark,
    error = Color(0xFFD98A80),
    onError = Color(0xFF2B100C),
    errorContainer = Color(0xFF3A211C),
    onErrorContainer = Color(0xFFF3C6BE),
    scrim = Color(0xB3000000),
)

private val LightScheme = lightColorScheme(
    primary = AppColors.Accent,
    onPrimary = Color.White,
    primaryContainer = AppColors.PrimaryContainerLight,
    onPrimaryContainer = Color(0xFF1E364E),
    secondary = AppColors.TextDimLight,
    onSecondary = Color.White,
    secondaryContainer = AppColors.SurfaceHighLight,
    onSecondaryContainer = AppColors.TextLight,
    tertiary = Color(0xFF9A5A3C),
    background = AppColors.BgLight,
    onBackground = AppColors.TextLight,
    surface = AppColors.SurfaceLight,
    onSurface = AppColors.TextLight,
    surfaceVariant = AppColors.SurfaceHighLight,
    onSurfaceVariant = AppColors.TextDimLight,
    surfaceDim = AppColors.RailLight,
    surfaceBright = Color.White,
    surfaceContainerLowest = Color(0xFFEBE7DF),
    surfaceContainerLow = AppColors.SurfaceLowLight,
    surfaceContainer = AppColors.SurfaceLight,
    surfaceContainerHigh = AppColors.SurfaceHighLight,
    surfaceContainerHighest = Color(0xFFDDD8CC),
    outline = AppColors.OutlineLight,
    outlineVariant = AppColors.OutlineSoftLight,
    error = AppColors.Rose,
    onError = Color.White,
    errorContainer = Color(0xFFF6DFDA),
    onErrorContainer = Color(0xFF7A2B22),
    scrim = Color(0x661B1916),
)

internal val DesktopDark = DarkScheme.copy(
    primary = Color(0xFF69D9B5), onPrimary = Color(0xFF0B2D21),
    primaryContainer = Color(0xFF183D33), onPrimaryContainer = Color(0xFFB8F3DE),
    secondary = Color(0xFFBDCAC6), onSecondary = Color(0xFF14221F),
    secondaryContainer = Color(0xFF283330), onSecondaryContainer = Color(0xFFE0EAE7),
    tertiary = Color(0xFFF2BB78),
    background = Color(0xFF18181A), onBackground = Color(0xFFECEFED),
    surface = Color(0xFF18181A), onSurface = Color(0xFFECEFED),
    surfaceVariant = Color(0xFF343537), onSurfaceVariant = Color(0xFFABABAE),
    surfaceDim = Color(0xFF111314), surfaceBright = Color(0xFF343A39),
    surfaceContainerLowest = Color(0xFF1D1D1F), surfaceContainerLow = Color(0xFF202022),
    surfaceContainer = Color(0xFF2C2C2E), surfaceContainerHigh = Color(0xFF343537),
    surfaceContainerHighest = Color(0xFF404043), outline = Color(0xFF454548),
    outlineVariant = Color(0xFF303032), scrim = Color.Black,
    error = Color(0xFFF39F92), onErrorContainer = Color(0xFFFFC6BC), errorContainer = Color(0xFF492A27)
)

internal val DesktopLight = LightScheme.copy(
    primary = Color(0xFF087059), onPrimary = Color.White,
    primaryContainer = Color(0xFFDDF3EC), onPrimaryContainer = Color(0xFF0A5040),
    secondary = Color(0xFF475852), onSecondary = Color.White,
    secondaryContainer = Color(0xFFEDF2F0), onSecondaryContainer = Color(0xFF243D36),
    tertiary = Color(0xFF985712),
    background = Color.White, onBackground = Color(0xFF1C2422),
    surface = Color.White, onSurface = Color(0xFF1C2422),
    surfaceVariant = Color(0xFFEAF0EE), onSurfaceVariant = Color(0xFF606B68),
    surfaceDim = Color(0xFFE4EBE8), surfaceBright = Color.White,
    surfaceContainerLowest = Color(0xFFF5F7F6), surfaceContainerLow = Color(0xFFF6F8F7),
    surfaceContainer = Color(0xFFEFF2F1), surfaceContainerHigh = Color(0xFFE7ECEA),
    surfaceContainerHighest = Color(0xFFDAE4E1), outline = Color(0xFFC8D1CD),
    outlineVariant = Color(0xFFE1E7E4), scrim = Color.Black,
    error = Color(0xFFAD3929), onErrorContainer = Color(0xFF8D2F21), errorContainer = Color(0xFFFFDDD5)
)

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
