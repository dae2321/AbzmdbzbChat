package com.abzmdbzb.chat.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.sp
import com.abzmdbzb.chat.ui.theme.appMonoFont

sealed interface MdBlock {
    data class Paragraph(val text: String) : MdBlock
    data class Heading(val level: Int, val text: String) : MdBlock
    data class CodeBlock(val lang: String, val code: String) : MdBlock
    data class BulletItem(val text: String, val ordered: Boolean = false, val marker: String = "•") : MdBlock
    data class Quote(val text: String) : MdBlock
    data class Divider(val dummy: Int = 0) : MdBlock
    data class Table(
        val headers: List<String>,
        val alignments: List<TextAlign>,
        val rows: List<List<String>>,
    ) : MdBlock
}

private val orderedRegex = Regex("^(\\d+)\\.\\s+(.*)$")
private val tableDelimiterRegex = Regex("^\\s*\\|?\\s*:?-{2,}:?\\s*(?:\\|\\s*:?-{2,}:?\\s*)*\\|?\\s*$")

/** 去掉表格单元格首尾空白与转义的竖线；反引号代码段内的 `|` 不切分。 */
private fun splitTableRow(line: String): List<String> {
    var s = line.trim()
    if (s.startsWith("|")) s = s.substring(1)
    // 末尾未转义的 '|' 去掉
    var end = s.length
    if (end > 0 && s[end - 1] == '|') {
        var backslashes = 0
        var k = end - 2
        while (k >= 0 && s[k] == '\\') { backslashes++; k-- }
        if (backslashes % 2 == 0) end--
    }
    s = s.substring(0, end)
    val cells = ArrayList<String>()
    val cur = StringBuilder()
    var inCode = false
    var i = 0
    while (i < s.length) {
        val c = s[i]
        if (c == '\\' && i + 1 < s.length && s[i + 1] == '|') {
            cur.append('|')
            i += 2
            continue
        }
        if (c == '`') inCode = !inCode
        if (c == '|' && !inCode) {
            cells.add(cur.toString().trim())
            cur.setLength(0)
        } else {
            cur.append(c)
        }
        i++
    }
    cells.add(cur.toString().trim())
    return cells
}

private fun isTableStart(lines: List<String>, index: Int): Boolean {
    if (index + 1 >= lines.size) return false
    val head = lines[index].trim()
    val sep = lines[index + 1].trim()
    if (!head.contains('|') || sep.isEmpty()) return false
    if (!tableDelimiterRegex.matches(sep)) return false
    val hCells = splitTableRow(head)
    val sCells = splitTableRow(sep)
    return hCells.size >= 2 && hCells.size == sCells.size
}

private fun parseTableAlignments(sep: String): List<TextAlign> =
    splitTableRow(sep).map { cell ->
        val c = cell.trim()
        when {
            c.startsWith(":") && c.endsWith(":") -> TextAlign.Center
            c.endsWith(":") -> TextAlign.End
            else -> TextAlign.Start
        }
    }

/** 轻量 Markdown 块级解析（标题 / 代码块 / 列表 / 引用 / 分隔线 / 段落）。 */
fun parseMarkdownBlocks(source: String): List<MdBlock> {
    val blocks = ArrayList<MdBlock>()
    val lines = source.replace("\r\n", "\n").split("\n")
    val para = StringBuilder()
    fun flushPara() {
        if (para.isNotBlank()) {
            blocks.add(MdBlock.Paragraph(para.toString().trim()))
            para.clear()
        }
    }
    var i = 0
    mainLoop@ while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trim()
        when {
            isTableStart(lines, i) -> {
                flushPara()
                val headers = splitTableRow(trimmed)
                val alignments = parseTableAlignments(lines[i + 1])
                val rows = ArrayList<List<String>>()
                i += 2
                while (i < lines.size && lines[i].trim().let { it.isNotEmpty() && it.contains('|') }) {
                    val row = splitTableRow(lines[i])
                    val normalized = if (row.size == headers.size) row
                        else List(headers.size) { idx -> row.getOrElse(idx) { "" } }
                    rows.add(normalized)
                    i++
                }
                blocks.add(MdBlock.Table(headers, alignments, rows))
                continue@mainLoop
            }
            trimmed.startsWith("```") -> {
                flushPara()
                val lang = trimmed.removePrefix("```").trim()
                val code = StringBuilder()
                i++
                while (i < lines.size && !lines[i].trim().startsWith("```")) {
                    code.append(lines[i])
                    if (i < lines.size - 1) code.append("\n")
                    i++
                }
                blocks.add(MdBlock.CodeBlock(lang, code.toString().trimEnd('\n')))
            }
            trimmed.isEmpty() -> flushPara()
            trimmed.startsWith("#") && trimmed.takeWhile { it == '#' }.length in 1..4 &&
                trimmed.length > trimmed.takeWhile { it == '#' }.length &&
                trimmed[trimmed.takeWhile { it == '#' }.length] == ' ' -> {
                flushPara()
                val level = trimmed.takeWhile { it == '#' }.length
                blocks.add(MdBlock.Heading(level, trimmed.substring(level).trim()))
            }
            trimmed.startsWith("> ") || trimmed == ">" -> {
                flushPara()
                blocks.add(MdBlock.Quote(trimmed.removePrefix(">").trim()))
            }
            trimmed == "---" || trimmed == "***" -> {
                flushPara()
                blocks.add(MdBlock.Divider())
            }
            trimmed.startsWith("- ") || trimmed.startsWith("* ") -> {
                flushPara()
                blocks.add(MdBlock.BulletItem(trimmed.substring(2).trim()))
            }
            orderedRegex.matches(trimmed) -> {
                flushPara()
                val m = orderedRegex.find(trimmed)!!
                blocks.add(MdBlock.BulletItem(m.groupValues[2].trim(), ordered = true, marker = m.groupValues[1] + "."))
            }
            else -> para.append(line).append("\n")
        }
        i++
    }
    flushPara()
    return blocks
}

/** 行内 Markdown：**粗体**、*斜体*、`行内代码`、~~删除线~~、[链接](url)。 */
fun buildInlineMarkdown(
    text: String,
    codeBg: Color,
    codeFg: Color,
    linkColor: Color,
): AnnotatedString = buildAnnotatedString {
    var i = 0
    val n = text.length
    while (i < n) {
        val c = text[i]
        when {
            c == '`' -> {
                val end = text.indexOf('`', i + 1)
                if (end > i) {
                    val code = text.substring(i + 1, end)
                    withStyle(
                        SpanStyle(
                            fontFamily = appMonoFont(),
                            background = codeBg,
                            color = codeFg,
                            fontSize = 13.sp,
                        )
                    ) { append(code) }
                    i = end + 1
                } else {
                    append(c)
                    i++
                }
            }
            text.startsWith("**", i) -> {
                val end = text.indexOf("**", i + 2)
                if (end > i) {
                    withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) {
                        append(text.substring(i + 2, end))
                    }
                    i = end + 2
                } else {
                    append(c)
                    i++
                }
            }
            text.startsWith("~~", i) -> {
                val end = text.indexOf("~~", i + 2)
                if (end > i) {
                    withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) {
                        append(text.substring(i + 2, end))
                    }
                    i = end + 2
                } else {
                    append(c)
                    i++
                }
            }
            c == '[' -> {
                val close = text.indexOf(']', i + 1)
                val openParen = if (close > 0) text.indexOf('(', close) else -1
                val closeParen = if (openParen == close + 1) text.indexOf(')', openParen) else -1
                if (close > 0 && closeParen > openParen) {
                    val label = text.substring(i + 1, close)
                    val url = text.substring(openParen + 1, closeParen).trim()
                    withStyle(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline)) {
                        pushLink(
                            LinkAnnotation.Url(
                                url = url,
                                styles = TextLinkStyles(style = SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline)),
                            )
                        )
                        append(label)
                        pop()
                    }
                    i = closeParen + 1
                } else {
                    append(c)
                    i++
                }
            }
            c == '*' && i + 1 < n && text[i + 1] != '*' && text[i + 1] != ' ' -> {
                val end = text.indexOf('*', i + 1)
                if (end > i + 1 && (end == n - 1 || text[end + 1] != '*')) {
                    withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                        append(text.substring(i + 1, end))
                    }
                    i = end + 1
                } else {
                    append(c)
                    i++
                }
            }
            else -> {
                append(c)
                i++
            }
        }
    }
}

/**
 * 流式增量解析：只有「已由空行封闭、且不在未闭合代码围栏内」的顶部区域才会复用上次解析结果；
 * 末尾未闭合的段落、表格或代码块每次重新解析，确保显示内容始终与全文解析一致。
 */
private class MarkdownPrefixCache(
    val source: String,
    val charPrefixEnd: Int,
    val headBlocks: List<MdBlock>,
)

private val streamingCacheLock = Any()
private val streamingCaches = LinkedHashMap<String, MarkdownPrefixCache>()

private fun safePrefixBoundary(norm: String): Int {
    var lastSafe = 0
    var inFence = false
    var cursor = 0
    val lines = norm.split('\n')
    for ((idx, line) in lines.withIndex()) {
        val t = line.trim()
        val lineLen = line.length + 1
        if (t.startsWith("```")) {
            inFence = !inFence
            cursor += lineLen
            continue
        }
        // 空行后是表格分隔行说明表格还没开始，不能冻结；非表格场景空行即可冻结前文
        val next = lines.getOrNull(idx + 1)?.trim().orEmpty()
        if (t.isEmpty() && !inFence && !tableDelimiterRegex.matches(next)) {
            lastSafe = cursor + lineLen
        }
        cursor += lineLen
    }
    return lastSafe
}

/** 按消息维度隔离缓存；同一消息流式追加时只重解析最后一个未闭合区域。 */
fun parseMarkdownBlocksStreaming(source: String, previous: List<MdBlock>? = null, cacheKey: String = "__default__"): List<MdBlock> {
    val norm = source.replace("\r\n", "\n")
    val prefixChars = safePrefixBoundary(norm)
    synchronized(streamingCacheLock) {
        val cache = streamingCaches[cacheKey]
        if (cache != null && cache.charPrefixEnd > 0 && prefixChars >= cache.charPrefixEnd &&
            norm.regionMatches(0, cache.source, 0, cache.charPrefixEnd)
        ) {
            val tailText = norm.substring(cache.charPrefixEnd).trimEnd('\n')
            val tail = if (tailText.isEmpty()) emptyList() else parseMarkdownBlocks(tailText)
            val out = ArrayList<MdBlock>(cache.headBlocks.size + tail.size)
            out.addAll(cache.headBlocks)
            out.addAll(tail)
            streamingCaches[cacheKey] = MarkdownPrefixCache(cache.source + tailText + "\n\n", prefixChars, cache.headBlocks)
            return out
        }
        val full = parseMarkdownBlocks(norm)
        if (prefixChars > 0 && prefixChars < norm.length) {
            val head = parseMarkdownBlocks(norm.substring(0, prefixChars).trimEnd('\n'))
            val tailText = norm.substring(prefixChars).trimEnd('\n')
            val tail = if (tailText.isEmpty()) emptyList() else parseMarkdownBlocks(tailText)
            if (head.isNotEmpty() && head + tail == full) {
                streamingCaches[cacheKey] = MarkdownPrefixCache(norm.substring(0, prefixChars), prefixChars, head)
                if (streamingCaches.size > 32) streamingCaches.remove(streamingCaches.keys.first())
                return head + tail
            }
        }
        streamingCaches.remove(cacheKey)
        return full
    }
}
