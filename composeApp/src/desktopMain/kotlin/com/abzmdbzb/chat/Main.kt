package com.abzmdbzb.chat

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState

fun main() = application {
    val state = rememberWindowState(size = DpSize(430.dp, 820.dp))
    Window(
        onCloseRequest = ::exitApplication,
        title = "Abzmdbzb AI",
        state = state,
    ) {
        App()
    }
}