package com.abzmdbzb.chat.core.chat

import com.abzmdbzb.chat.core.search.WebSearchResult
import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.Role
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MobileChatPolicyTest {

    @Test
    fun promptDeclaresPureChatAndCurrentTime() {
        val prompt = MobileChatPolicy.buildPrompt("2026年12月24日 星期四 22:30（Asia/Shanghai）")
        assertTrue(prompt.contains("纯对话"))
        assertTrue(prompt.contains("<run_command>"))
        assertTrue(prompt.contains("2026年12月24日 星期四"))
    }

    @Test
    fun stripsPseudoToolBlocksAndStrayTags() {
        val raw = "我查一下当前日期。\n\n<run_command>\ndate +\"%Y-%m-%d %A\"\n</run_command>"
        assertEquals("我查一下当前日期。", MobileChatPolicy.stripPseudoToolBlocks(raw))

        val search = "我搜一下。\n<search_query>\nabzm\n</search_query>\n稍等"
        assertEquals("我搜一下。\n稍等", MobileChatPolicy.stripPseudoToolBlocks(search))

        assertEquals("正文", MobileChatPolicy.stripPseudoToolBlocks("<run_command>x</run_command>正文<search_query>"))
    }

    @Test
    fun keepsUserVisibleMarkdownWhenThereIsNoToolMarkup() {
        val markdown = "第一段  \n换行\n\n第二段\n\n```text\n  item\n\n  next\n```"
        assertEquals(markdown, MobileChatPolicy.cleanAssistantOutput(markdown))
        assertEquals("第一段\n\n第二段", MobileChatPolicy.cleanAssistantOutput("第一段\n\n第二段<run_command>ls</run_command>"))
    }

    @Test
    fun cleanHistoryDropsLegacyAgentAndPseudoToolReplies() {
        val messages = listOf(
            ChatMessage(role = Role.USER, content = "你好"),
            ChatMessage(role = Role.ASSISTANT, content = "我可以读写工作目录里的文件、执行命令。"),
            ChatMessage(role = Role.USER, content = "今天几号"),
            ChatMessage(role = Role.ASSISTANT, content = "我查一下。\n<run_command>\ndate\n</run_command>"),
            ChatMessage(role = Role.ASSISTANT, content = "2026年12月24日是星期四。"),
            ChatMessage(role = Role.TOOL, content = "tool result"),
            ChatMessage(role = Role.USER, content = "谢谢"),
        )
        val cleaned = MobileChatPolicy.cleanHistory(messages)
        assertEquals(listOf("你好", "今天几号", "2026年12月24日是星期四。", "谢谢"), cleaned.map { it.content })
        assertEquals(listOf(Role.USER, Role.USER, Role.ASSISTANT, Role.USER), cleaned.map { it.role })
    }

    @Test
    fun extractsSearchQueryFromSpokenCommands() {
        assertEquals("abzm", MobileChatPolicy.extractSearchQuery("搜索一下abzm"))
        assertEquals("明天长沙天气", MobileChatPolicy.extractSearchQuery("帮我搜索一下 明天长沙天气"))
        assertEquals("明天是什么日子", MobileChatPolicy.extractSearchQuery("查一下明天是什么日子"))
        assertEquals("搜索一下", MobileChatPolicy.extractSearchQuery("搜索一下"))
        assertEquals("原句", MobileChatPolicy.extractSearchQuery("原句"))
    }

    @Test
    fun formatsSearchContextForResultsAndEmptyResults() {
        val withResults = MobileChatPolicy.formatSearchContext(
            "abzm",
            listOf(WebSearchResult("标题一", "https://example.com/1", "摘要一")),
        )
        assertTrue(withResults.contains("搜索词：abzm"))
        assertTrue(withResults.contains("https://example.com/1"))
        assertTrue(withResults.contains("不要输出"))
        assertFalse(withResults.contains("<search_query>abzm"))

        val empty = MobileChatPolicy.formatSearchContext("abzm", emptyList())
        assertTrue(empty.contains("没有获取到有效结果"))
        assertTrue(empty.contains("不要输出"))
    }
}