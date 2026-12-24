package com.abzmdbzb.chat.server

import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.abzmdbzb.chat.ui.theme.AppTheme

fun main(args: Array<String>) {
    // 支持 --data-dir <目录> 自定义数据目录（默认 ~/.abzmdbzb-gateway）
    val idx = args.indexOf("--data-dir")
    if (idx >= 0 && idx + 1 < args.size && args[idx + 1].isNotBlank()) {
        System.setProperty("abzmdbzb.server.dataDir", args[idx + 1])
    }
    val controller = ServerController()
    Runtime.getRuntime().addShutdownHook(Thread { controller.shutdown() })
    application {
        val state = rememberWindowState(size = DpSize(1320.dp, 860.dp), position = WindowPosition(Alignment.Center))
        Window(
            onCloseRequest = {
                controller.shutdown()
                exitApplication()
            },
            title = "Abzmdbzb Gateway · Ubuntu arm64",
            state = state,
        ) {
            AppTheme(darkTheme = true) {
                GatewayServerScreen(controller)
            }
        }
    }
}