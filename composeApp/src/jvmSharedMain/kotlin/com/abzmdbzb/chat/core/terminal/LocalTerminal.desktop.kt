package com.abzmdbzb.chat.core.terminal

import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter

/** 桌面端本地终端：Windows 使用 cmd.exe /K，类 Unix 使用 bash。 */
class JvmLocalTerminal : LocalTerminal {
    override val supported: Boolean = true

    private val isWindows: Boolean = System.getProperty("os.name").lowercase().contains("win")
    private var process: Process? = null
    private var writer: BufferedWriter? = null
    private var readerThread: Thread? = null

    override fun start(workingDir: String, onOutput: (String) -> Unit, onExit: (Int) -> Unit) {
        stop()
        val pb = if (isWindows) {
            ProcessBuilder("cmd.exe", "/D", "/Q", "/K", "chcp 65001>nul")
        } else {
            ProcessBuilder("/bin/bash", "-l")
        }
        val dir = File(workingDir)
        if (workingDir.isBlank() || !dir.isDirectory) {
            onOutput("工作目录不存在或不可用，请重新选择项目。\n")
            onExit(-1)
            return
        }
        pb.directory(dir)
        pb.redirectErrorStream(true)
        if (!isWindows) {
            val env = pb.environment()
            env["TERM"] = "xterm-256color"
            env["PS1"] = "\\w $ "
        }
        val p = try {
            pb.start()
        } catch (t: Throwable) {
            onOutput("无法启动终端：${t.message ?: t::class.simpleName}\n")
            onExit(-1)
            return
        }
        process = p
        writer = BufferedWriter(OutputStreamWriter(p.outputStream, Charsets.UTF_8))
        readerThread = Thread {
            var code = -1
            try {
                val reader = InputStreamReader(p.inputStream, Charsets.UTF_8)
                val buf = CharArray(2048)
                while (true) {
                    val n = reader.read(buf)
                    if (n < 0) break
                    if (n > 0) onOutput(String(buf, 0, n))
                }
                code = runCatching { p.waitFor() }.getOrDefault(-1)
            } catch (_: Throwable) {
                // 进程被主动停止或流已关闭
            } finally {
                if (process === p) process = null
                onExit(code)
            }
        }.apply {
            isDaemon = true
            name = "abz-local-terminal"
            start()
        }
    }

    override fun write(line: String) {
        val w = writer ?: return
        runCatching {
            w.write(line)
            w.write(if (isWindows) "\r\n" else "\n")
            w.flush()
        }
    }

    override fun stop() {
        val p = process
        process = null
        runCatching { writer?.close() }
        writer = null
        p?.terminateTree()
        readerThread = null
    }
}

internal fun Process.terminateTree() {
    val children = runCatching { descendants().use { it.toList() } }.getOrDefault(emptyList())
    runCatching { destroyForcibly() }
    children.asReversed().forEach { child -> runCatching { child.destroyForcibly() } }
}

actual fun createLocalTerminal(): LocalTerminal = JvmLocalTerminal()