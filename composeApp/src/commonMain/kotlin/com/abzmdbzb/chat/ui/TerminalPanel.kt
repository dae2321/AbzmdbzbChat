package com.abzmdbzb.chat.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.abzmdbzb.chat.AppController
import com.abzmdbzb.chat.core.terminal.createLocalTerminal
import kotlinx.coroutines.launch

/**
 * 内置终端面板：在客户端本机（Windows cmd / Linux·macOS bash）保持一个交互式 Shell，
 * 工作目录跟随当前工作区。默认停靠在对话区底部，Esc 由顶栏按钮关闭。
 */
@Composable
fun TerminalPanel(controller: AppController, workingDir: String, modifier: Modifier = Modifier, onClose: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val terminal = remember(workingDir) { createLocalTerminal() }
    val output = remember(workingDir) { mutableStateListOf<String>() }
    var input by remember { mutableStateOf("") }
    var running by remember { mutableStateOf(false) }
    val scrollState = rememberScrollState()

    DisposableEffect(workingDir) {
        if (!terminal.supported) {
            output.add("当前设备不支持本地终端。\n")
            onDispose { }
        } else {
            output.add("已连接本地终端 · $workingDir\n")
            running = true
            terminal.start(
                workingDir = workingDir,
                onOutput = { chunk ->
                    scope.launch {
                        output.add(chunk)
                        if (output.size > 600) output.removeAt(0)
                    }
                },
                onExit = { code ->
                    scope.launch {
                        running = false
                        output.add("\n[终端进程已退出，代码 $code]\n")
                    }
                },
            )
            onDispose {
                terminal.stop()
            }
        }
    }

    val outputText = output.joinToString("")
    LaunchedEffect(outputText.length, output.size) {
        scrollState.animateScrollTo(scrollState.maxValue)
    }

    fun send() {
        if (!running) return
        val cmd = input
        if (cmd.isBlank()) return
        output.add("› $cmd\n")
        terminal.write(cmd)
        input = ""
    }

    Column(modifier.fillMaxWidth().height(250.dp).background(colors.surfaceContainerLow)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(colors.outlineVariant.copy(alpha = 0.8f)))
        Row(
            Modifier.fillMaxWidth().height(34.dp).padding(horizontal = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("终端", fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = colors.onSurfaceVariant)
            Spacer(Modifier.width(10.dp))
            Text(
                workingDir, fontSize = 10.5.sp, color = colors.onSurfaceVariant.copy(alpha = 0.65f),
                fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                "清屏", fontSize = 11.sp, color = colors.onSurfaceVariant,
                modifier = Modifier.clickable {
                    output.clear()
                    output.add("已清屏\n")
                }.padding(horizontal = 6.dp, vertical = 4.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                "关闭", fontSize = 11.sp, color = colors.onSurfaceVariant,
                modifier = Modifier.clickable(onClick = onClose).padding(horizontal = 6.dp, vertical = 4.dp),
            )
        }
        Box(
            Modifier.weight(1f).fillMaxWidth().background(colors.surfaceContainerLowest)
                .padding(horizontal = 18.dp, vertical = 6.dp),
        ) {
            SelectionContainer {
                Column(Modifier.fillMaxSize().verticalScroll(scrollState)) {
                    Text(
                        outputText,
                        fontSize = 12.sp, lineHeight = 18.sp, fontFamily = FontFamily.Monospace,
                        color = colors.onSurface.copy(alpha = 0.9f),
                    )
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(colors.outlineVariant.copy(alpha = 0.8f)))
        Row(
            Modifier.fillMaxWidth().height(42.dp).padding(horizontal = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("›", fontSize = 14.sp, fontFamily = FontFamily.Monospace, color = colors.primary)
            Spacer(Modifier.width(10.dp))
            BasicTextField(
                value = input,
                onValueChange = { input = it },
                modifier = Modifier.weight(1f).onPreviewKeyEvent { e ->
                    if (e.type == KeyEventType.KeyDown && e.key == Key.Enter) {
                        send()
                        true
                    } else false
                },
                singleLine = true,
                enabled = running,
                textStyle = TextStyle(
                    fontSize = 12.5.sp, fontFamily = FontFamily.Monospace,
                    color = colors.onSurface.copy(alpha = if (running) 0.95f else 0.4f),
                ),
                cursorBrush = SolidColor(colors.primary),
                decorationBox = { inner ->
                    Box {
                        if (input.isEmpty()) {
                            Text(
                                if (running) "输入命令，Enter 执行" else "终端已退出",
                                fontSize = 12.5.sp, fontFamily = FontFamily.Monospace,
                                color = colors.onSurfaceVariant.copy(alpha = 0.5f),
                            )
                        }
                        inner()
                    }
                },
            )
        }
    }
}