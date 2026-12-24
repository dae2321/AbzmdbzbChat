package com.abzmdbzb.chat.core.tools

import com.abzmdbzb.chat.model.FileChange

/** 文本文件改动的行级 diff 计算：用于审批预览、对话中展示与改动统计。 */
object FileDiff {
    private const val MAX_LCS_CELLS = 4_000_000L

    fun create(path: String, filePath: String, before: String?, after: String?): FileChange {
        val oldText = before ?: ""
        val newText = after ?: ""
        val stats = countStats(oldText, newText)
        return FileChange(
            path = path,
            filePath = filePath,
            before = before,
            after = after,
            diff = unified(path, oldText, newText),
            added = stats.first,
            removed = stats.second,
        )
    }

    fun countStats(before: String, after: String): Pair<Int, Int> {
        val ops = editOps(splitLines(before), splitLines(after))
        var added = 0
        var removed = 0
        for (op in ops) {
            if (op.kind == '+') added++
            if (op.kind == '-') removed++
        }
        return added to removed
    }

    fun unified(path: String, before: String, after: String, context: Int = 3, maxLines: Int = 500): String {
        val oldLines = splitLines(normalize(before))
        val newLines = splitLines(normalize(after))
        val ops = editOps(oldLines, newLines)
        if (ops.none { it.kind != ' ' }) return "（内容无变化）"

        // 先给每个 op 标出它在旧/新文件中的行号（从 1 开始）
        var oldNo = 1
        var newNo = 1
        val numbered = ops.map { op ->
            val item = NumberedOp(op.kind, op.text, oldNo, newNo)
            when (op.kind) {
                ' ' -> { oldNo++; newNo++ }
                '-' -> oldNo++
                '+' -> newNo++
            }
            item
        }

        val changedIdx = numbered.indices.filter { numbered[it].kind != ' ' }
        if (changedIdx.isEmpty()) return "（内容无变化）"

        // 合并相隔不超过 2*context 的改动到同一个 hunk
        val hunks = mutableListOf<IntRange>()
        var start = (changedIdx.first() - context).coerceAtLeast(0)
        var end = (changedIdx.first() + context).coerceAtMost(numbered.lastIndex)
        for (idx in changedIdx.drop(1)) {
            val nextStart = (idx - context).coerceAtLeast(0)
            val nextEnd = (idx + context).coerceAtMost(numbered.lastIndex)
            if (nextStart <= end + 1) {
                end = maxOf(end, nextEnd)
            } else {
                hunks.add(start..end)
                start = nextStart
                end = nextEnd
            }
        }
        hunks.add(start..end)

        val out = StringBuilder()
        out.append("--- a/").append(path.ifBlank { "file" }).append('\n')
        out.append("+++ b/").append(path.ifBlank { "file" }).append('\n')
        var emitted = 0
        for (hunk in hunks) {
            if (emitted >= maxLines) {
                out.append("…（diff 过长，已截断）\n")
                break
            }
            val slice = numbered.subList(hunk.first, hunk.last + 1)
            val oldCount = slice.count { it.kind != '+' }
            val newCount = slice.count { it.kind != '-' }
            val oldStart = slice.firstOrNull { it.kind != '+' }?.oldNo ?: slice.first().oldNo
            val newStart = slice.firstOrNull { it.kind != '-' }?.newNo ?: slice.first().newNo
            out.append("@@ -").append(oldStart).append(',').append(oldCount)
                .append(" +").append(newStart).append(',').append(newCount).append(" @@\n")
            for (op in slice) {
                if (emitted >= maxLines) {
                    out.append("…（diff 过长，已截断）\n")
                    break
                }
                out.append(op.kind).append(op.text).append('\n')
                emitted++
            }
        }
        return out.toString().trimEnd()
    }

    private data class EditOp(val kind: Char, val text: String)
    private data class NumberedOp(val kind: Char, val text: String, val oldNo: Int, val newNo: Int)

    private fun normalize(text: String): String = text.replace("\r\n", "\n").replace('\r', '\n')

    private fun splitLines(text: String): List<String> {
        val normalized = normalize(text)
        if (normalized.isEmpty()) return emptyList()
        val lines = normalized.split('\n')
        return if (lines.isNotEmpty() && lines.last().isEmpty()) lines.dropLast(1) else lines
    }

    private fun editOps(oldLines: List<String>, newLines: List<String>): List<EditOp> {
        val n = oldLines.size
        val m = newLines.size
        if (n == 0) return newLines.map { EditOp('+', it) }
        if (m == 0) return oldLines.map { EditOp('-', it) }
        if (n.toLong() * m.toLong() > MAX_LCS_CELLS) return prefixSuffixOps(oldLines, newLines)

        val dp = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) {
            for (j in m - 1 downTo 0) {
                dp[i][j] = if (oldLines[i] == newLines[j]) {
                    dp[i + 1][j + 1] + 1
                } else {
                    maxOf(dp[i + 1][j], dp[i][j + 1])
                }
            }
        }
        val ops = ArrayList<EditOp>(n + m)
        var i = 0
        var j = 0
        while (i < n && j < m) {
            when {
                oldLines[i] == newLines[j] -> {
                    ops.add(EditOp(' ', oldLines[i])); i++; j++
                }
                dp[i + 1][j] >= dp[i][j + 1] -> {
                    ops.add(EditOp('-', oldLines[i])); i++
                }
                else -> {
                    ops.add(EditOp('+', newLines[j])); j++
                }
            }
        }
        while (i < n) ops.add(EditOp('-', oldLines[i++]))
        while (j < m) ops.add(EditOp('+', newLines[j++]))
        return ops
    }

    /** 超大文件退化方案：只保留公共前缀/后缀，中间整体视为删除后新增。 */
    private fun prefixSuffixOps(oldLines: List<String>, newLines: List<String>): List<EditOp> {
        var prefix = 0
        while (prefix < oldLines.size && prefix < newLines.size && oldLines[prefix] == newLines[prefix]) prefix++
        var suffix = 0
        while (suffix < oldLines.size - prefix && suffix < newLines.size - prefix &&
            oldLines[oldLines.size - 1 - suffix] == newLines[newLines.size - 1 - suffix]
        ) suffix++
        val ops = ArrayList<EditOp>(oldLines.size + newLines.size)
        for (i in 0 until prefix) ops.add(EditOp(' ', oldLines[i]))
        for (i in prefix until oldLines.size - suffix) ops.add(EditOp('-', oldLines[i]))
        for (i in prefix until newLines.size - suffix) ops.add(EditOp('+', newLines[i]))
        for (i in oldLines.size - suffix until oldLines.size) ops.add(EditOp(' ', oldLines[i]))
        return ops
    }
}