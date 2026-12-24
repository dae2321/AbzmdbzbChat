package com.abzmdbzb.chat.core.chat

import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.Role
import com.abzmdbzb.chat.model.ToolCallItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ContextWindowTest {
    @Test
    fun keepsRecentMessagesAndStartsFromUserTurn() {
        val msgs = listOf(
            ChatMessage(role = Role.USER, content = "u1"),
            ChatMessage(role = Role.ASSISTANT, content = "a1"),
            ChatMessage(role = Role.USER, content = "u2"),
            ChatMessage(role = Role.ASSISTANT, content = "a2"),
            ChatMessage(role = Role.USER, content = "u3"),
        )
        val trimmed = ContextWindow.trim(msgs, 3)
        assertEquals(listOf("u2", "a2", "u3"), trimmed.map { it.content })
    }

    @Test
    fun zeroLimitKeepsFullHistory() {
        val msgs = listOf(ChatMessage(role = Role.USER, content = "u1"))
        assertEquals(msgs, ContextWindow.trim(msgs, 0))
    }

    @Test
    fun agentBudgetAccountsForOutputPromptAndTools() {
        val generous = ContextWindow.agentMessageBudgetChars(
            contextTokens = 128_000,
            maxOutputTokens = 8_192,
            systemPromptChars = 8_000,
            toolSpecChars = 20_000,
        )
        assertNotNull(generous)
        val naive = 128_000 * ContextWindow.CHARS_PER_TOKEN
        assertTrue(generous < naive)
        // 提示词更长时可用历史预算必须更小
        val smaller = ContextWindow.agentMessageBudgetChars(128_000, 8_192, 40_000, 20_000)
        assertNotNull(smaller)
        assertTrue(smaller < generous)
        // 上下文未知时返回 null，由调用方回退默认预算
        assertNull(ContextWindow.agentMessageBudgetChars(0, 8_192, 8_000, 20_000))
    }

    @Test
    fun finalReasoningIsNotCountedAsSentContext() {
        val onlyReasoning = ChatMessage(role = Role.ASSISTANT, content = "答", reasoning = "想".repeat(3_000))
        val withTool = onlyReasoning.copy(toolCalls = listOf(ToolCallItem(id = "c1", name = "read_file", arguments = "{}")))
        assertTrue(ContextWindow.estimateTokens(listOf(withTool)) > ContextWindow.estimateTokens(listOf(onlyReasoning)))
    }
}