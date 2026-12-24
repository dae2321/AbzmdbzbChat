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
 * 配色对齐 DeepSeek 安卓版：纯白 / 炭黑底 + 单一 DeepSeek 蓝（#4D6BFE）。
 * 不做彩色光晕与花哨渐变，状态色仅用于后台指标与状态标签。
 */
object AppColors {
    val BgDark = Color(0xFF1A1A1C)
    val SurfaceDark = Color(0xFF1F2023)
    val SurfaceHiDark = Color(0xFF2A2B2F)
    val StrokeDark = Color(0xFF34353A)
    val TextDark = Color(0xFFECECEC)
    val TextDimDark = Color(0xFF9A9CA3)

    val BgLight = Color(0xFFFFFFFF)
    val SurfaceLight = Color(0xFFFFFFFF)
    val SurfaceHiLight = Color(0xFFF4F5F7)
    val StrokeLight = Color(0xFFE8EAED)
    val TextLight = Color(0xFF1A1A1A)
    val TextDimLight = Color(0xFF8A8F99)

    /** 主强调色：DeepSeek 蓝。 */
    val Accent = Color(0xFF4D6BFE)
    val AccentDark = Color(0xFF6E8BFF)

    val Sky = Color(0xFF4D6BFE)
    val Violet = Color(0xFF7C6CE0)
    val Cyan = Color(0xFF3C9AA0)
    val Indigo = Color(0xFF56678A)
    val Emerald = Color(0xFF2FA36B)
    val Amber = Color(0xFFB7791F)
    val Rose = Color(0xFFC0504A)
}

val LocalDarkTheme = staticCompositionLocalOf { false }

private val DarkScheme = darkColorScheme(
    primary = AppColors.AccentDark,
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFF283353),
    onPrimaryContainer = Color(0xFFD7E0FF),
    secondary = Color(0xFFB9BBC4),
    onSecondary = Color(0xFF1C1C1E),
    secondaryContainer = Color(0xFF2E2F34),
    onSecondaryContainer = Color(0xFFE9E9EC),
    tertiary = Color(0xFF9AA5A0),
    onTertiary = Color(0xFF14201D),
    background = AppColors.BgDark,
    onBackground = AppColors.TextDark,
    surface = AppColors.SurfaceDark,
    onSurface = AppColors.TextDark,
    surfaceVariant = AppColors.SurfaceHiDark,
    onSurfaceVariant = AppColors.TextDimDark,
    outline = AppColors.StrokeDark,
    outlineVariant = Color(0xFF2B2C31),
    error = Color(0xFFE58A84),
    onError = Color(0xFF3A0F0C),
    errorContainer = Color(0xFF3A1C1A),
    onErrorContainer = Color(0xFFF2C9C5),
    surfaceContainer = AppColors.SurfaceDark,
    surfaceContainerHigh = AppColors.SurfaceHiDark,
    surfaceContainerHighest = Color(0xFF33343A),
    surfaceContainerLow = Color(0xFF1C1D20),
    surfaceContainerLowest = Color(0xFF17181A),
)

private val LightScheme = lightColorScheme(
    primary = AppColors.Accent,
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE8EDFF),
    onPrimaryContainer = Color(0xFF1B2C8A),
    secondary = Color(0xFF5F6368),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFF1F2F4),
    onSecondaryContainer = Color(0xFF2A2B2E),
    tertiary = Color(0xFF4F6E68),
    onTertiary = Color(0xFFFFFFFF),
    background = AppColors.BgLight,
    onBackground = AppColors.TextLight,
    surface = AppColors.SurfaceLight,
    onSurface = AppColors.TextLight,
    surfaceVariant = AppColors.SurfaceHiLight,
    onSurfaceVariant = AppColors.TextDimLight,
    outline = AppColors.StrokeLight,
    outlineVariant = Color(0xFFF0F1F3),
    error = Color(0xFFD93025),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFDEBEA),
    onErrorContainer = Color(0xFF7A1A14),
    surfaceContainer = AppColors.SurfaceLight,
    surfaceContainerHigh = AppColors.SurfaceHiLight,
    surfaceContainerHighest = Color(0xFFEDEEF0),
    surfaceContainerLow = Color(0xFFFAFAFB),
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
fun rememberSystemDark(): Boolean = isSystemInDarkTheme()