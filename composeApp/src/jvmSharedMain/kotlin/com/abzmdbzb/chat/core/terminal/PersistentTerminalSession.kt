package com.abzmdbzb.chat.core.terminal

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
    private var seq = 0
    private val isWindows: Boolean = System.getProperty("os.name").lowercase().contains("win")

    fun run(command: String, workingDir: String, timeoutSec: Int): String {
        synchronized(lock) {
            val dir = workingDir.trim().ifBlank { System.getProperty("user.dir") }
            if (terminal == null || currentDir != dir) startLocked(dir)
            val id = ++seq
            val marker = "__ABZ_DONE_${id}__"
            val markerRegex = Regex(Regex.escape(marker) + "(-?\\d+)")
            output.setLength(0)
            val t = terminal ?: throw IllegalStateException("终端未能启动")
            t.write(command)
            if (isWindows) {
                t.write("echo $marker%ERRORLEVEL%")
            } else {
                t.write("printf '$marker%s\\n' \"\$?\"")
            }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSec.toLong())
            var match: MatchResult? = null
            while (true) {
                val text = output.toString()
                match = markerRegex.find(text)
                if (match != null) break
                val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
                if (remainingMs <= 0) break
                try {
                    lock.wait(minOf(remainingMs, 200L))
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                }
                if (terminal == null) break
            }
            val found = match
            if (found == null) {
                stopLocked()
                return "退出码: -1\n命令超过 ${timeoutSec}s 超时或终端已退出，已终止并重置终端会话"
            }
            val raw = output.substring(0, found.range.first)
            val exit = found.groupValues.getOrNull(1)?.toIntOrNull() ?: -1
            val cleaned = cleanOutput(raw, command)
            return buildString {
                append("退出码: ").append(exit)
                append("\n工作目录: ").append(dir)
                append("\n").append(cleaned.ifBlank { "(无输出)" })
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
        session.start(
            workingDir = dir,
            onOutput = { chunk ->
                synchronized(lock) {
                    if (output.length < 500_000) output.append(chunk)
                    lock.notifyAll()
                }
            },
            onExit = {
                synchronized(lock) {
                    if (terminal === session) terminal = null
                    lock.notifyAll()
                }
            },
        )
        terminal = session
        currentDir = dir
        // 等待 shell 初始化并清掉 banner / 首个提示符
        try {
            lock.wait(if (isWindows) 350L else 500L)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        output.setLength(0)
    }

    private fun stopLocked() {
        runCatching { terminal?.stop() }
        terminal = null
        currentDir = ""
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