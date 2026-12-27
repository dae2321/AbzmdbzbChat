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
    fun guidanceDoesNotReplaceTheGoalOrSplitAToolGroup() {
        val msgs = listOf(
            ChatMessage(role = Role.USER, content = "保留这个目标"),
            ChatMessage(role = Role.ASSISTANT, toolCalls = listOf(ToolCallItem("c1", "read_file"))),
            ChatMessage(role = Role.USER, content = "新的限制", guidance = true),
            ChatMessage(role = Role.TOOL, toolCallId = "c1", toolName = "read_file", content = "完成"),
        )
        assertEquals(msgs, ContextWindow.trim(msgs, 2))
        assertEquals(msgs, ContextWindow.trimToTokenBudget(msgs, 1))
        val displayOnly = msgs.last().copy(toolArgs = "x".repeat(4000))
        assertEquals(ContextWindow.estimateTokens(listOf(msgs.last())), ContextWindow.estimateTokens(listOf(displayOnly)))
    }

    @Test
    fun pairsRealReceiptsAroundGuidanceInDeclarationOrderAndNeverInventsSuccess() {
        val calls = listOf(ToolCallItem("a", "read_file"), ToolCallItem("b", "list_dir"))
        val history = listOf(
            ChatMessage(role = Role.USER, content = "目标"),
            ChatMessage(role = Role.ASSISTANT, toolCalls = calls),
            ChatMessage(role = Role.TOOL, toolCallId = "b", toolName = "list_dir", content = "B"),
            ChatMessage(role = Role.USER, content = "补充约束", guidance = true),
            ChatMessage(role = Role.TOOL, toolCallId = "a", toolName = "read_file", content = "A"),
        )
        val ordered = ContextWindow.forModel(history)
        assertEquals(listOf("目标", "", "A", "B", "补充约束"), ordered.map { it.content })
        assertEquals(ordered, ContextWindow.forModel(ordered))
        val missing = ContextWindow.forModel(history.dropLast(1)).first { it.toolCallId == "a" }
        assertTrue(!missing.toolOk && missing.content.contains("结果未知"))
        assertEquals(listOf("a", "b"), ordered.filter { it.role == Role.TOOL }.map { it.toolCallId })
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