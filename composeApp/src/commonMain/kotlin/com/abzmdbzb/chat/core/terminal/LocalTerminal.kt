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