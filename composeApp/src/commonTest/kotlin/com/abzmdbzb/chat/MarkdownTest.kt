package com.abzmdbzb.chat

import androidx.compose.ui.graphics.Color
import com.abzmdbzb.chat.ui.MdBlock
import com.abzmdbzb.chat.ui.buildInlineMarkdown
import com.abzmdbzb.chat.ui.parseMarkdownBlocks
import com.abzmdbzb.chat.ui.parseMarkdownBlocksStreaming
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MarkdownTest {

    @Test
    fun parseBlocksHandlesHeadingCodeListQuote() {
        val src = """
            # 标题

            这是第一段第一行
            这是第一段第二行

            - 项目一
            - 项目二
            1. 有序一
            2. 有序二

            ```kotlin
            val x = 1
            println(x)
            ```

            > 引用内容

            ---
        """.trimIndent()
        val blocks = parseMarkdownBlocks(src)
        assertTrue(blocks.any { it is MdBlock.Heading && it.level == 1 && it.text == "标题" })
        assertTrue(blocks.any { it is MdBlock.Paragraph && it.text.contains("\n") })
        assertEquals(2, blocks.count { it is MdBlock.BulletItem && !it.ordered })
        assertEquals(2, blocks.count { it is MdBlock.BulletItem && it.ordered })
        val code = blocks.filterIsInstance<MdBlock.CodeBlock>().single()
        assertEquals("kotlin", code.lang)
        assertEquals("val x = 1\nprintln(x)", code.code)
        assertTrue(blocks.any { it is MdBlock.Quote && it.text == "引用内容" })
        assertTrue(blocks.any { it is MdBlock.Divider })
    }

    @Test
    fun unclosedCodeFenceStillParsesAsCode() {
        val blocks = parseMarkdownBlocks("```\nhello")
        val code = blocks.filterIsInstance<MdBlock.CodeBlock>().single()
        assertEquals("hello", code.code)
    }

    @Test
    fun inlineMarkdownKeepsPlainText() {
        val result = buildInlineMarkdown(
            "这是**粗体**和 `code` 和 *斜体* 和 [链接](https://example.com)",
            Color.Gray, Color.Blue, Color.Cyan,
        )
        assertEquals("这是粗体和 code 和 斜体 和 链接", result.text)
        assertTrue(result.spanStyles.any { result.text.substring(it.start, it.end).contains("粗体") })
        assertTrue(result.spanStyles.any { result.text.substring(it.start, it.end).contains("code") })
        assertTrue(result.spanStyles.any { result.text.substring(it.start, it.end).contains("斜体") })
        assertTrue(result.spanStyles.any { result.text.substring(it.start, it.end).contains("链接") })
    }

    @Test
    fun singleAsteriskNotMatchingIsLeftAlone() {
        val result = buildInlineMarkdown("3 * 4 = 12", Color.Gray, Color.Blue, Color.Cyan)
        assertEquals("3 * 4 = 12", result.text)
    }

    @Test
    fun tableIsParsedWithAlignmentEscapesAndInlinePipesIgnoredInsideCode() {
        val src = """
            前面的说明：

            | 扩展方式 | 位置 | 说明 |
            | :--- | :---: | ---: |
            | MCP 服务器 | `~/.abzmdbzb/settings` 里的 `a\|b` | 支持 [文档](https://example.com) |
            | 代码内置 | `core/tools/BuiltinTools.kt`、其他 | 普通 `a|b` 代码 |

            后面的段落
        """.trimIndent()
        val blocks = parseMarkdownBlocks(src)
        val table = blocks.filterIsInstance<MdBlock.Table>().single()
        assertEquals(listOf("扩展方式", "位置", "说明"), table.headers)
        assertEquals(2, table.rows.size)
        assertEquals("MCP 服务器", table.rows[0][0])
        assertEquals("~/.abzmdbzb/settings 里的 a|b", table.rows[0][1].replace("`", ""))
        assertEquals("普通 a|b 代码", table.rows[1][2].replace("`", ""))
        assertEquals(androidx.compose.ui.text.style.TextAlign.Center, table.alignments[1])
        assertEquals(androidx.compose.ui.text.style.TextAlign.End, table.alignments[2])
        assertTrue(blocks.any { it is MdBlock.Paragraph && it.text.contains("后面的段落") })
    }

    @Test
    fun pipeTextWithoutDelimiterRowFallsBackToParagraph() {
        val blocks = parseMarkdownBlocks("a | b\nc | d\n正常一行 | 带竖线")
        assertTrue(blocks.none { it is MdBlock.Table })
        assertTrue(blocks.filterIsInstance<MdBlock.Paragraph>().isNotEmpty())
    }

    @Test
    fun linksAreAnnotatedAsClickableUrlAnnotations() {
        val result = buildInlineMarkdown("见 [官方文档](https://example.com/docs)", Color.Gray, Color.Blue, Color.Cyan)
        val links = result.getLinkAnnotations(0, result.text.length)
        assertEquals(1, links.size)
        val annotation = links[0].item
        assertTrue(annotation is androidx.compose.ui.text.LinkAnnotation.Url)
        assertEquals("https://example.com/docs", (annotation as androidx.compose.ui.text.LinkAnnotation.Url).url)
    }

    @Test
    fun incrementalMarkdownKeepsClosedBlocksIdenticalWhileStreamingTailGrows() {
        val complete = parseMarkdownBlocks(
            "## 标题\n\n第一段固定内容。\n\n```kotlin\nval a = 1\n```\n\n| A | B |\n|---|---|\n| 1 | 2 |\n\n"
        )
        val partial1 = parseMarkdownBlocksStreaming(
            "## 标题\n\n第一段固定内容。\n\n```kotlin\nval a = 1\n```\n\n| A | B |\n|---|---|\n| 1 | 2 |\n\n正在输入",
            previous = complete,
        )
        assertEquals(complete.size, partial1.size - 1)
        for (i in complete.indices) {
            assertEquals(complete[i], partial1[i], "closed block $i changed")
        }
    }
}