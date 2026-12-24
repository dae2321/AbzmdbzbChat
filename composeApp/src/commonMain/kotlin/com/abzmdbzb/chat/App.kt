package com.abzmdbzb.chat

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.abzmdbzb.chat.ui.BrandLogo
import com.abzmdbzb.chat.ui.BrandSplashScreen
import com.abzmdbzb.chat.ui.theme.AppTheme
import kotlinx.coroutines.delay

@Composable
fun App(onDarkThemeChanged: ((Boolean) -> Unit)? = null) {
    val scope = rememberCoroutineScope()
    val controller = remember { AppController(scope) }
    DisposableEffect(controller) {
        onDispose { controller.shutdown() }
    }
    var showSplash by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        delay(1550)
        showSplash = false
    }
    val dark = when (controller.config.settings.themeMode) {
        "dark" -> true
        "light" -> false
        else -> isSystemInDarkTheme()
    }
    Crossfade(targetState = dark, animationSpec = tween(360), label = "theme") { isDark ->
        AppTheme(darkTheme = isDark) {
            LaunchedEffect(isDark) { onDarkThemeChanged?.invoke(isDark) }
            Crossfade(
                targetState = showSplash,
                animationSpec = tween(420, easing = FastOutSlowInEasing),
                label = "splash",
            ) { splash ->
                if (splash) {
                    BrandSplashScreen()
                } else {
                    // 页面由 ui.* 插件注册到 ui.pages 服务，这里只按注册表渲染
                    val pages = remember(controller.ticker) { controller.rootPages() }
                    val target = when {
                        controller.settingsOpen && pages.any { it.id == "settings" } -> "settings"
                        pages.any { it.id == "chat" } -> "chat"
                        pages.isNotEmpty() -> pages.first().id
                        else -> "__missing__"
                    }
                    Crossfade(targetState = target, animationSpec = tween(260), label = "screen") { pageId ->
                        val page = pages.firstOrNull { it.id == pageId }
                        if (page != null) {
                            page.content(controller)
                        } else {
                            MissingPages(controller)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MissingPages(controller: AppController) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxSize().background(colors.background).padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        BrandLogo(Modifier, 64.dp)
        Spacer(Modifier.height(16.dp))
        Text("页面插件未启用", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = colors.onSurface)
        Spacer(Modifier.height(8.dp))
        Text(
            "对话页与设置页由 Cordis 插件（ui.chat / ui.admin.plugins）提供，当前 ui.pages 或页面插件处于停用状态。",
            fontSize = 12.5.sp,
            lineHeight = 19.sp,
            color = colors.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(18.dp))
        Button(
            onClick = {
                val m = controller.pluginManager
                listOf("ui.pages", "ui.chat", "ui.admin.plugins").forEach { id ->
                    m.setEnabled(id, true)
                }
                controller.tick()
            },
            shape = RoundedCornerShape(12.dp),
        ) { Text("重新启用页面插件") }
    }
}