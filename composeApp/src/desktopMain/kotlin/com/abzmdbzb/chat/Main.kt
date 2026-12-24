package com.abzmdbzb.chat

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import java.awt.Dimension
import java.awt.GraphicsEnvironment

fun main() = application {
    val state = rememberWindowState(size = DpSize(960.dp, 660.dp))
    Window(
        onCloseRequest = ::exitApplication,
        title = "Abzmdbzb AI",
        state = state,
    ) {
        LaunchedEffect(Unit) {
            // 桌面端目标 1280x820（逻辑尺寸），按屏幕 DPI 换算后不超过可用工作区，避免小屏/高缩放被裁切
            val bounds = GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds
            val scale = window.graphicsConfiguration.defaultTransform.scaleX.coerceIn(1.0, 3.0)
            val targetW = minOf((1280 * scale).toInt(), (bounds.width * 0.92).toInt()).coerceAtLeast(720)
            val targetH = minOf((820 * scale).toInt(), (bounds.height * 0.92).toInt()).coerceAtLeast(520)
            window.minimumSize = Dimension(minOf(960, targetW), minOf(620, targetH))
            window.setSize(targetW, targetH)
            window.setLocationRelativeTo(null)
        }
        App()
    }
}