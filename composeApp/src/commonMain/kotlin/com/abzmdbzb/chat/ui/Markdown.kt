package com.abzmdbzb.chat.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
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
}

private val orderedRegex = Regex("^(\\d+)\\.\\s+(.*)$")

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
    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trim()
        when {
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
                    withStyle(
                        SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline)
                    ) { append(label) }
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