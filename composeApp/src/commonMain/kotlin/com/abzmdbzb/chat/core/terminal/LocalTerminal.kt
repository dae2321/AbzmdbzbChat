package com.abzmdbzb.chat.core.terminal

/**
 * 客户端本地交互式终端：在桌面端启动系统 Shell（Windows cmd / Linux、macOS bash）并保持会话。
 * Android 端不支持。
 */
interface LocalTerminal {
    val supported: Boolean
    fun start(workingDir: String, onOutput: (String) -> Unit, onExit: (Int) -> Unit)
    fun write(line: String)
    fun stop()
}

expect fun createLocalTerminal(): LocalTerminal
internal object AgentConsole {
    val transcript = kotlinx.coroutines.flow.MutableStateFlow("" to "")

    fun append(directory: String, text: String) {
        val previous = transcript.value
        val prefix = if (previous.first == directory) previous.second else ""
        transcript.value = directory to (prefix + text).takeLast(64000)
    }
}
