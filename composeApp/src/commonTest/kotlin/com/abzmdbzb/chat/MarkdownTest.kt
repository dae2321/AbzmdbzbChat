package com.abzmdbzb.chat

import androidx.compose.ui.graphics.Color
import com.abzmdbzb.chat.ui.MdBlock
import com.abzmdbzb.chat.ui.buildInlineMarkdown
import com.abzmdbzb.chat.ui.parseMarkdownBlocks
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
}