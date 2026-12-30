package com.abzmdbzb.chat.core.tools

import com.abzmdbzb.chat.core.store.deleteFile
import com.abzmdbzb.chat.core.store.listDirectory
import com.abzmdbzb.chat.core.store.nowMillis
import com.abzmdbzb.chat.core.store.platformDataDir
import com.abzmdbzb.chat.core.store.writeTextFile
import kotlin.random.Random

/**
 * 工具输出截断：保留开头和结尾，中间省略。
 *
 * 长构建日志 / 测试输出的错误通常在末尾，长文件内容开头包含结构信息；
 * 只保留开头会丢掉真正的失败原因，让模型误判或反复重试。
 */
fun truncateToolOutput(text: String, maxChars: Int = 16_000): String {
    if (maxChars <= 0 || text.length <= maxChars) return text
    val omitted = text.length - maxChars
    val marker = "\n\n…（中间省略 $omitted 字符，原长 ${text.length} 字符；如需完整内容，请用更精确的参数分段读取或缩小输出范围）…\n\n"
    return joinHeadTail(text, maxChars, marker)
}

/** Agent 单次工具结果默认上限：对齐 OpenCode 的约 50KB 与 2000 行（用字符数近似控制 token 占用）。 */
const val AGENT_TOOL_OUTPUT_MAX_CHARS: Int = 50_000
const val AGENT_TOOL_OUTPUT_MAX_LINES: Int = 2_000

private const val TOOL_OUTPUT_RETENTION_MS: Long = 7L * 24L * 60L * 60L * 1000L
private const val TOOL_OUTPUT_DIR_NAME: String = "tool-output"

/** 工具完整输出落盘目录（位于应用私有数据目录下）。 */
fun toolOutputDirectory(): String {
    val base = platformDataDir().trimEnd('/', '\\')
    return if (base.isBlank()) "" else "$base/$TOOL_OUTPUT_DIR_NAME"
}

/**
 * 把完整工具输出写入 `tool-output/tool_<时间戳>_<随机>.txt`，并顺带清理 7 天前的旧文件。
 * 文件名内嵌创建毫秒时间戳，清理无需依赖文件系统 mtime 接口；写入失败返回 null（调用方回退普通截断）。
 */
fun saveFullToolOutput(text: String, nowMs: Long = nowMillis()): String? {
    val dir = toolOutputDirectory().ifBlank { return null }
    return try {
        cleanupExpiredToolOutputs(dir, nowMs)
        val suffix = Random(nowMs).nextInt(0x10000, 0x100000).toString(16)
        val path = "$dir/tool_${nowMs}_$suffix.txt"
        writeTextFile(path, text)
        path
    } catch (_: Throwable) {
        null
    }
}

private fun cleanupExpiredToolOutputs(dir: String, nowMs: Long) {
    val entries = runCatching { listDirectory(dir) }.getOrDefault(emptyList())
    for (entry in entries.take(1_000)) {
        if (entry.isDirectory || !entry.name.startsWith("tool_") || !entry.name.endsWith(".txt")) continue
        val ts = entry.name.removePrefix("tool_").substringBefore('_').toLongOrNull() ?: continue
        if (nowMs - ts > TOOL_OUTPUT_RETENTION_MS) runCatching { deleteFile(entry.path) }
    }
}

private fun countLinesUpTo(text: String, limit: Int): Int {
    if (limit <= 0) return 0
    var lines = 1
    for (i in text.indices) {
        if (text[i] == '\n') {
            lines++
            if (lines > limit) return lines
        }
    }
    return lines
}

private fun indexAfterLines(text: String, lineCount: Int): Int {
    var seen = 0
    for (i in text.indices) {
        if (text[i] == '\n') {
            seen++
            if (seen >= lineCount) return i + 1
        }
    }
    return text.length
}

private fun joinHeadTail(text: String, maxChars: Int, marker: String): String {
    val available = maxChars - marker.length
    if (available < 240) return text.take(maxChars.coerceAtLeast(0))
    val head = (available * 2) / 3
    val tail = available - head
    return text.take(head) + marker + text.takeLast(tail)
}

/**
 * Agent 专用的超长工具输出处理（对齐 OpenCode ToolOutput 思路）：
 * - 同时限制字符数（默认 50,000）和行数（默认 2,000 行）；
 * - 超限时先把完整原文落盘到 `tool-output/`（保留 7 天），再给模型看保留开头与结尾的版本；
 * - 提示里附上落盘路径与 `read_file` 的 `start_line` / `max_lines` 分段参数，模型需要细节时可自行读取，不必盲目重跑命令。
 */
fun truncateToolOutputWithStore(
    text: String,
    maxChars: Int = AGENT_TOOL_OUTPUT_MAX_CHARS,
    maxLines: Int = AGENT_TOOL_OUTPUT_MAX_LINES,
    nowMs: Long = nowMillis(),
): String {
    val overChars = maxChars > 0 && text.length > maxChars
    val overLines = maxLines > 0 && countLinesUpTo(text, maxLines + 1) > maxLines
    if (!overChars && !overLines) return text

    val totalLines = run {
        var exact = 1
        for (c in text) if (c == '\n') exact++
        exact
    }
    val savedPath = saveFullToolOutput(text, nowMs)
    val storageNote = if (savedPath != null) {
        "完整输出已保存到 $savedPath ，需要查看被省略部分时请用 read_file（参数 path 填该路径，并用 start_line / max_lines 分段读取，单次最多 2000 行），不要直接重复执行会产生大量输出的命令"
    } else {
        "完整输出未能落盘保存，请改用更精确的参数分段读取或缩小输出范围"
    }

    var working = text
    if (overLines) {
        val headLines = (maxLines * 2) / 5
        val tailLines = maxLines / 5
        val headEnd = indexAfterLines(text, headLines)
        val tailStartLine = (totalLines - tailLines).coerceAtLeast(headLines)
        val tailStart = indexAfterLines(text, tailStartLine)
        val omittedLines = (totalLines - headLines - tailLines).coerceAtLeast(0)
        working = text.substring(0, headEnd) + "\n…（省略中间 $omittedLines 行）…\n" + text.substring(tailStart)
    }

    val effectiveMax = if (maxChars > 0) maxChars else working.length.coerceAtLeast(600)
    if (working.length <= effectiveMax) {
        val note = "\n\n[输出已截断：共 $totalLines 行；$storageNote]"
        val budget = effectiveMax - note.length
        if (budget < 240) return working.take(effectiveMax)
        return working.take((budget * 2) / 3) + note + working.takeLast(budget / 3)
    }
    val omittedChars = (text.length - effectiveMax).coerceAtLeast(0)
    val marker = "\n\n…（工具输出共 $totalLines 行、${text.length} 字符，中间省略约 $omittedChars 字符；$storageNote）…\n\n"
    return joinHeadTail(working, effectiveMax, marker)
}
