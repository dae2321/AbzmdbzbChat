package com.abzmdbzb.chat.core.terminal

import com.abzmdbzb.chat.core.tools.ToolOutput
import com.abzmdbzb.chat.model.ToolReceipt
import com.abzmdbzb.chat.model.ToolStatus
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 给 Agent 的持久终端：在同一个 cmd/bash 进程里连续执行命令，
 * 保留 cd、环境变量、已启动服务等状态；通过唯一标记行与退出码判断命令结束。
 */
class PersistentTerminalSession {
    private val lock = Object()
    private var terminal: LocalTerminal? = null
    private var currentDir: String = ""
    private val output = StringBuilder()
    private var shellExit: Int? = null
    private var truncated = false
    private val isWindows: Boolean = System.getProperty("os.name").lowercase().contains("win")

    fun run(command: String, workingDir: String, timeoutSec: Int): String =
        runOutput(command, workingDir, timeoutSec).text

    @Synchronized
    fun runOutput(command: String, workingDir: String, timeoutSec: Int): ToolOutput {
        AgentConsole.append(workingDir, "> $command\n")
        return executeCommand(command, workingDir, timeoutSec).also {
            AgentConsole.append(workingDir, it.text + "\n")
        }
    }

    private fun executeCommand(command: String, workingDir: String, timeoutSec: Int): ToolOutput {
        synchronized(lock) {
            val dir = workingDir.trim().ifBlank { System.getProperty("user.dir") }
            try {
                if (terminal == null || currentDir != dir) startLocked(dir)
                val marker = "__ABZ_DONE_${java.util.UUID.randomUUID()}__"
                val markerRegex = Regex(Regex.escape(marker) + "(-?\\d+)\\r?\\n")
                output.setLength(0)
                truncated = false
                val t = terminal ?: throw IllegalStateException("终端未能启动")
                t.write(command)
                t.write(if (isWindows) "echo $marker%ERRORLEVEL%" else "printf '$marker%s\\n' \"\$?\"")
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSec.toLong())
                var match: MatchResult?
                while (true) {
                    match = markerRegex.find(output)
                    if (match != null || terminal !== t) break
                    val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
                    if (remainingMs <= 0) break
                    lock.wait(minOf(remainingMs, 200L))
                }
                val markerExit = match?.groupValues?.getOrNull(1)?.toIntOrNull()
                val exit = markerExit ?: shellExit
                val status = when {
                    markerExit == 0 -> ToolStatus.SUCCESS
                    exit != null && exit != 0 -> ToolStatus.FAILED
                    terminal !== t -> ToolStatus.UNKNOWN
                    else -> ToolStatus.TIMED_OUT
                }
                if (match == null) stopLocked()
                val raw = output.substring(0, match?.range?.first ?: output.length)
                val cleaned = cleanOutput(raw, command)
                return ToolOutput(
                    text = buildString {
                        if (exit != null) append("退出码: $exit")
                        if (status == ToolStatus.TIMED_OUT) append("命令超过 ${timeoutSec}s 超时，已重置终端会话")
                        else if (match == null) append(" 终端已退出，未收到命令结束标记")
                        append("\n工作目录: ").append(dir)
                        if (truncated) append("\n输出过长，中间已截断")
                        append("\n").append(cleaned.ifBlank { "(无输出)" })
                    },
                    receipt = ToolReceipt(status, exit, truncated),
                )
            } catch (e: InterruptedException) {
                stopLocked()
                throw e
            }
        }
    }

    fun stop() {
        synchronized(lock) { stopLocked() }
    }

    private fun startLocked(dir: String) {
        stopLocked()
        val session = createLocalTerminal()
        val f = File(dir)
        if (!f.isDirectory) throw IllegalArgumentException("工作目录不存在：${dir}")
        shellExit = null
        terminal = session
        session.start(
            workingDir = dir,
            onOutput = { chunk ->
                synchronized(lock) {
                    if (terminal !== session) return@synchronized
                    output.append(chunk)
                    if (output.length > 48_000) {
                        output.delete(16_000, output.length - 16_000)
                        truncated = true
                    }
                    lock.notifyAll()
                }
            },
            onExit = {
                synchronized(lock) {
                    if (terminal === session) {
                        terminal = null
                        shellExit = it
                    }
                    lock.notifyAll()
                }
            },
        )
        currentDir = dir
        // 等待 shell 初始化并清掉 banner / 首个提示符
        if (terminal === session) lock.wait(if (isWindows) 350L else 500L)
        output.setLength(0)
    }

    private fun stopLocked() {
        runCatching { terminal?.stop() }
        terminal = null
        currentDir = ""
        lock.notifyAll()
    }

    private fun cleanOutput(raw: String, command: String): String {
        val text = raw.replace("\r\n", "\n").replace('\r', '\n')
        val lines = text.split('\n').map { line ->
            var s = line
            if (isWindows) {
                s = s.replace(Regex("^[A-Za-z]:\\\\[^>\\n]*>"), "")
            } else {
                s = s.replace(Regex("^[^\\n]*? \\$ "), "")
            }
            s.trimEnd()
        }.toMutableList()
        while (lines.isNotEmpty() && lines.first().isBlank()) lines.removeAt(0)
        while (lines.isNotEmpty() && lines.last().isBlank()) lines.removeAt(lines.lastIndex)
        // 交互式 shell 可能回显输入的命令（含 marker 命令前的部分），去掉与命令本身相同的首行
        if (lines.isNotEmpty() && lines.first().trim() == command.trim()) lines.removeAt(0)
        return lines.joinToString("\n").trim()
    }
}