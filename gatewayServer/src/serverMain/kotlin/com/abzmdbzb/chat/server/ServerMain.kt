package com.abzmdbzb.chat.server

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.abzmdbzb.chat.ui.theme.AppTheme
import java.awt.GraphicsEnvironment
import kotlin.math.min
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    // 支持 --data-dir <目录> 自定义数据目录（默认 ~/.abzmdbzb-gateway）
    val idx = args.indexOf("--data-dir")
    if (idx >= 0 && idx + 1 < args.size && args[idx + 1].isNotBlank()) {
        System.setProperty("abzmdbzb.server.dataDir", args[idx + 1])
    }
    if (args.contains("--import-legacy")) {
        val controller = ServerController(autoStart = false)
        val result = controller.syncLegacyProviders()
        result.fold(
            onSuccess = { println(it.message) },
            onFailure = { System.err.println("导入失败：${it.message ?: it::class.simpleName}") },
        )
        controller.shutdown()
        exitProcess(if (result.isSuccess) 0 else 1)
    }
    val controller = ServerController()
    Runtime.getRuntime().addShutdownHook(Thread { controller.shutdown() })
    // 高分屏（如 3072×1920）上默认 1360×880 窗口与字号会显得很小：
    // 按屏幕大小等比放大窗口与内容密度，保持 1360×880 的设计布局不变。
    val screenEnv = GraphicsEnvironment.getLocalGraphicsEnvironment()
    val screenBounds = screenEnv.maximumWindowBounds
    val systemScale = screenEnv.defaultScreenDevice.defaultConfiguration.defaultTransform.scaleX
        .toFloat().takeIf { it > 0.1f } ?: 1f
    val fitScale = min(
        (screenBounds.width / systemScale) / 1360f,
        (screenBounds.height / systemScale) / 880f,
    ) * 0.92f
    val uiScale = fitScale.coerceIn(1f, 1.75f)
    application {
        var dark by remember { mutableStateOf(true) }
        val state = rememberWindowState(
            size = DpSize((1360f * uiScale).dp, (880f * uiScale).dp),
            position = WindowPosition(Alignment.Center),
        )
        Window(
            onCloseRequest = {
                controller.shutdown()
                exitApplication()
            },
            title = "Abzmdbzb Gateway · Ubuntu arm64",
            state = state,
        ) {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(baseDensity.density * uiScale, baseDensity.fontScale),
            ) {
                AppTheme(darkTheme = dark) {
                    GatewayServerScreen(
                        controller = controller,
                        darkTheme = dark,
                        onToggleTheme = { dark = !dark },
                    )
                }
            }
        }
    }
}