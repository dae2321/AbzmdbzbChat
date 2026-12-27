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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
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
import kotlinx.coroutines.CoroutineScope
import com.abzmdbzb.chat.core.terminal.LocalTerminal
import com.abzmdbzb.chat.core.terminal.createLocalTerminal
import com.abzmdbzb.chat.ui.theme.appMonoFont
import kotlinx.coroutines.launch

/**
 * 内置终端面板：在客户端本机（Windows cmd / Linux·macOS bash）保持一个交互式 Shell，
 * 工作目录跟随当前工作区。
 */
internal class WorkspaceConsole(private val scope: CoroutineScope) {
    private var terminal: LocalTerminal? = null
    private var folder: String? = null
    val output = mutableStateListOf<String>()
    var input by mutableStateOf("")
    var running by mutableStateOf(false)
        private set
    private val history = mutableListOf<String>()
    private var historyIndex = 0
    private var saved = ""

    fun attach(path: String, visible: Boolean) {
        if (folder == path) return
        close()
        if (!visible) return
        val process = createLocalTerminal()
        terminal = process
        folder = path
        if (!process.supported) {
            output.add("当前设备不支持本地终端。\n")
            return
        }
        running = true
        process.start(path, onOutput = { chunk ->
            scope.launch {
                if (terminal === process) {
                    output.add(chunk)
                    if (output.size > 600) output.removeAt(0)
                }
            }
        }, onExit = { code ->
            scope.launch {
                if (terminal === process) {
                    running = false
                    output.add("\n[终端进程已退出，代码 $code]\n")
                }
            }
        })
    }

    fun send() {
        if (!running || input.isBlank()) return
        val cmd = input
        output.add("› $cmd\n")
        terminal?.write(cmd)
        if (history.lastOrNull() != cmd) {
            history.add(cmd)
            if (history.size > 100) history.removeAt(0)
        }
        historyIndex = history.size
        saved = ""
        input = ""
    }

    fun history(up: Boolean) {
        if (up && historyIndex > 0) {
            if (historyIndex == history.size) saved = input
            input = history[--historyIndex]
        } else if (!up && historyIndex < history.size) {
            historyIndex++
            input = history.getOrNull(historyIndex) ?: saved
        }
    }

    fun close() {
        val previous = terminal
        terminal = null
        previous?.stop()
        folder = null
        running = false
        output.clear()
        history.clear()
        historyIndex = 0
        input = ""
        saved = ""
    }
}

@Composable
internal fun TerminalPanel(
    console: WorkspaceConsole,
    workingDir: String,
    modifier: Modifier = Modifier,
    visible: Boolean = true,
    onHide: (() -> Unit)? = null,
    onClose: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val output = console.output
    val running = console.running
    val input = console.input
    val scrollState = rememberScrollState()
    val focus = remember { FocusRequester() }
    LaunchedEffect(console, workingDir, visible) { console.attach(workingDir, visible) }
    if (!visible) return
    LaunchedEffect(running) {
        if (running) {
            androidx.compose.runtime.withFrameNanos { }
            focus.requestFocus()
        }
    }
    val outputText = output.joinToString("")
    LaunchedEffect(outputText, scrollState.maxValue) {
        scrollState.scrollTo(scrollState.maxValue)
    }

    Column(modifier.fillMaxSize().background(colors.surfaceContainerLow)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(colors.outlineVariant.copy(alpha = 0.8f)))
        Row(
            Modifier.fillMaxWidth().height(36.dp).padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatusDot(if (running) colors.primary else colors.outline, size = 7.dp)
            Spacer(Modifier.width(7.dp))
            Text("终端", fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = colors.onSurfaceVariant)
            Spacer(Modifier.width(10.dp))
            Text(
                workingDir, fontSize = 10.5.sp, color = colors.onSurfaceVariant.copy(alpha = 0.65f),
                fontFamily = appMonoFont(), maxLines = 1, overflow = TextOverflow.Ellipsis,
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
            if (onHide != null) StudioButton("隐藏", onClick = onHide, compact = true)
            StudioIconButton(AppIcons.Close, "结束终端进程", onClick = onClose, size = 27.dp)
        }
        Box(
            Modifier.weight(1f).fillMaxWidth().background(colors.surfaceContainerLowest)
                .padding(horizontal = 18.dp, vertical = 6.dp),
        ) {
            SelectionContainer {
                Column(Modifier.fillMaxSize().verticalScroll(scrollState)) {
                    Text(
                        outputText,
                        fontSize = 12.sp, lineHeight = 18.sp, fontFamily = appMonoFont(),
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
            Text("›", fontSize = 14.sp, fontFamily = appMonoFont(), color = colors.primary)
            Spacer(Modifier.width(10.dp))
            BasicTextField(
                value = input,
                onValueChange = { console.input = it },
                modifier = Modifier.weight(1f).focusRequester(focus).onPreviewKeyEvent { e ->
                    if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when (e.key) {
                        Key.Enter -> console.send()
                        Key.DirectionUp -> console.history(true)
                        Key.DirectionDown -> console.history(false)
                        else -> return@onPreviewKeyEvent false
                    }
                    true
                },
                singleLine = true,
                enabled = running,
                textStyle = TextStyle(
                    fontSize = 12.5.sp, fontFamily = appMonoFont(),
                    color = colors.onSurface.copy(alpha = if (running) 0.95f else 0.4f),
                ),
                cursorBrush = SolidColor(colors.primary),
                decorationBox = { inner ->
                    Box {
                        if (input.isEmpty()) {
                            Text(
                                if (running) "输入命令，Enter 执行" else "终端已退出",
                                fontSize = 12.5.sp, fontFamily = appMonoFont(),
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