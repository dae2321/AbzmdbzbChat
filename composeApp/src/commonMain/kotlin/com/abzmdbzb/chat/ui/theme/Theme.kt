package com.abzmdbzb.chat.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * 客户端视觉体系：干净克制的中性底 + 单一品牌蓝（#4D6BFE）。
 * 不使用彩色渐变与光晕，通过层次分明的表面色、细边框与留白建立高级感。
 */
object AppColors {
    // 炭黑中性色阶，不使用蓝黑/紫黑“科技感”偏色
    val BgDark = Color(0xFF0E0F12)
    val SurfaceDark = Color(0xFF131418)
    val SurfaceHiDark = Color(0xFF1B1C21)
    val StrokeDark = Color(0xFF282A30)
    val TextDark = Color(0xFFF1F2F4)
    val TextDimDark = Color(0xFF8D919B)

    val BgLight = Color(0xFFFFFFFF)
    val SurfaceLight = Color(0xFFFFFFFF)
    val SurfaceHiLight = Color(0xFFF3F4F6)
    val StrokeLight = Color(0xFFE5E6EA)
    val TextLight = Color(0xFF141518)
    val TextDimLight = Color(0xFF6B6F78)

    /** 主强调色：DeepSeek 蓝。 */
    val Accent = Color(0xFF4D6BFE)
    val AccentDark = Color(0xFF6B88FF)

    val Sky = Color(0xFF4D6BFE)
    val Violet = Color(0xFF8B7CF6)
    val Cyan = Color(0xFF2F9AA8)
    val Indigo = Color(0xFF56678A)
    val Emerald = Color(0xFF2FA36B)
    val Amber = Color(0xFFC08A2E)
    val Rose = Color(0xFFD4534C)
}

val LocalDarkTheme = staticCompositionLocalOf { false }

private val DarkScheme = darkColorScheme(
    primary = AppColors.AccentDark,
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFF1B2540),
    onPrimaryContainer = Color(0xFFD9E1FF),
    secondary = Color(0xFFB4B8C0),
    onSecondary = Color(0xFF15171B),
    secondaryContainer = Color(0xFF24262C),
    onSecondaryContainer = Color(0xFFE6E8EC),
    tertiary = Color(0xFF9AA5A0),
    onTertiary = Color(0xFF14201D),
    background = AppColors.BgDark,
    onBackground = AppColors.TextDark,
    surface = AppColors.SurfaceDark,
    onSurface = AppColors.TextDark,
    surfaceVariant = AppColors.SurfaceHiDark,
    onSurfaceVariant = AppColors.TextDimDark,
    outline = AppColors.StrokeDark,
    outlineVariant = Color(0xFF202228),
    error = Color(0xFFF07A74),
    onError = Color(0xFF3A0F0C),
    errorContainer = Color(0xFF3A1C1A),
    onErrorContainer = Color(0xFFF2C9C5),
    surfaceContainer = Color(0xFF15161A),
    surfaceContainerHigh = AppColors.SurfaceHiDark,
    surfaceContainerHighest = Color(0xFF24262C),
    surfaceContainerLow = Color(0xFF111216),
    surfaceContainerLowest = Color(0xFF0B0C0E),
)

private val LightScheme = lightColorScheme(
    primary = AppColors.Accent,
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE9EEFF),
    onPrimaryContainer = Color(0xFF1B2C8A),
    secondary = Color(0xFF5B6270),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFF0F2F7),
    onSecondaryContainer = Color(0xFF262B35),
    tertiary = Color(0xFF4F6E68),
    onTertiary = Color(0xFFFFFFFF),
    background = AppColors.BgLight,
    onBackground = AppColors.TextLight,
    surface = AppColors.SurfaceLight,
    onSurface = AppColors.TextLight,
    surfaceVariant = AppColors.SurfaceHiLight,
    onSurfaceVariant = AppColors.TextDimLight,
    outline = AppColors.StrokeLight,
    outlineVariant = Color(0xFFECEDF0),
    error = Color(0xFFD93025),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFDEBEA),
    onErrorContainer = Color(0xFF7A1A14),
    surfaceContainer = Color(0xFFF6F7F8),
    surfaceContainerHigh = AppColors.SurfaceHiLight,
    surfaceContainerHighest = Color(0xFFE9EBEE),
    surfaceContainerLow = Color(0xFFF8F9FA),
    surfaceContainerLowest = AppColors.SurfaceLight,
)

@Composable
fun AppTheme(darkTheme: Boolean, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalDarkTheme provides darkTheme) {
        MaterialTheme(
            colorScheme = if (darkTheme) DarkScheme else LightScheme,
            content = content,
        )
    }
}

@Composable
fun currentDarkTheme(): Boolean = LocalDarkTheme.current

/** 根据外观设置解析是否深色：SYSTEM 跟随系统。 */
@Composable
fun resolveDarkTheme(themeMode: String): Boolean = when (themeMode) {
    "DARK" -> true
    "LIGHT" -> false
    else -> isSystemInDarkTheme()
}