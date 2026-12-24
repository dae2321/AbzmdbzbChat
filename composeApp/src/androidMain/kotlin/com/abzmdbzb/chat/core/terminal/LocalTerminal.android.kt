package com.abzmdbzb.chat.core.terminal

/** Android 端暂不提供本地终端。 */
private object UnsupportedLocalTerminal : LocalTerminal {
    override val supported: Boolean = false
    override fun start(workingDir: String, onOutput: (String) -> Unit, onExit: (Int) -> Unit) {
        onOutput("当前设备不支持本地终端。\n")
        onExit(-1)
    }
    override fun write(line: String) = Unit
    override fun stop() = Unit
}

actual fun createLocalTerminal(): LocalTerminal = UnsupportedLocalTerminal