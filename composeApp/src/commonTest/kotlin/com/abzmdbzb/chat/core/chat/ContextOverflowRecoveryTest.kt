package com.abzmdbzb.chat.core.chat

import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.Role
import com.abzmdbzb.chat.model.ToolCallItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ContextOverflowRecoveryTest {

    @Test
    fun detectsCommonUpstreamOverflowWordings() {
        assertTrue(ContextOverflowRecovery.isContextOverflow("context_length_exceeded"))
        assertTrue(ContextOverflowRecovery.isContextOverflow("maximum context length is 8192 tokens"))
        assertTrue(ContextOverflowRecovery.isContextOverflow("prompt is too long: 900 tokens > 8192"))
        assertTrue(ContextOverflowRecovery.isContextOverflow("输入内容超过模型上下文，未提交上游"))
        assertTrue(ContextOverflowRecovery.isContextOverflow("Input too long"))
        assertFalse(ContextOverflowRecovery.isContextOverflow("上游超时：等待模型首段有效输出超过 20 秒"))
        assertFalse(ContextOverflowRecovery.isContextOverflow("连接中断，网关未能恢复本次请求。"))
        assertFalse(ContextOverflowRecovery.isContextOverflow(null))
        assertFalse(ContextOverflowRecovery.isContextOverflow(""))
    }

    @Test
    fun prunesOnlyOversizedToolResultsAndKeepsHeadAndTail() {
        val long = "A".repeat(20_000) + "TAILMARK"
        val messages = listOf(
            ChatMessage(role = Role.USER, content = "问题"),
            ChatMessage(role = Role.TOOL, content = long, toolCallId = "c1", toolName = "read_file"),
            ChatMessage(role = Role.TOOL, content = "短结果", toolCallId = "c2", toolName = "ls"),
        )
        val degraded = ContextOverflowRecovery.pruneToolResults(messages)
        assertNotNull(degraded)
        val pruned = degraded.messages.first { it.role == Role.TOOL && it.toolCallId == "c1" }
        assertTrue(pruned.content.length <= ContextOverflowRecovery.PRUNED_TOOL_CHARS)
        assertTrue(pruned.content.startsWith("A"))
        assertTrue(pruned.content.endsWith("TAILMARK"))
        assertEquals("短结果", degraded.messages.first { it.toolCallId == "c2" }.content)
    }

    @Test
    fun pruneReturnsNullWhenNothingIsOversized() {
        val messages = listOf(
            ChatMessage(role = Role.USER, content = "问题"),
            ChatMessage(role = Role.TOOL, content = "短结果", toolCallId = "c1"),
        )
        assertNull(ContextOverflowRecovery.pruneToolResults(messages))
    }

    @Test
    fun groupingKeepsToolCallsWithTheirResults() {
        val messages = listOf(
            ChatMessage(role = Role.USER, content = "第一轮"),
            ChatMessage(
                role = Role.ASSISTANT,
                toolCalls = listOf(ToolCallItem(id = "c1", name = "read_file", arguments = "{}")),
            ),
            ChatMessage(role = Role.TOOL, content = "结果", toolCallId = "c1"),
            ChatMessage(role = Role.USER, content = "第二轮"),
        )
        val groups = ContextOverflowRecovery.groupToolPairs(messages)
        assertEquals(3, groups.size)
        assertEquals(1, groups[0].size)
        assertEquals(2, groups[1].size)
        assertEquals(Role.ASSISTANT, groups[1][0].role)
        assertEquals(Role.TOOL, groups[1][1].role)
        assertEquals(1, groups[2].size)
    }

    @Test
    fun omitOldestDropsAWholeGroupAndKeepsToolPairsIntact() {
        val messages = listOf(
            ChatMessage(role = Role.USER, content = "第一轮"),
            ChatMessage(
                role = Role.ASSISTANT,
                toolCalls = listOf(ToolCallItem(id = "c1", name = "read_file", arguments = "{}")),
            ),
            ChatMessage(role = Role.TOOL, content = "结果", toolCallId = "c1"),
            ChatMessage(role = Role.USER, content = "第二轮"),
        )
        val degraded = ContextOverflowRecovery.omitOldest(messages)
        assertNotNull(degraded)
        assertEquals(3, degraded.messages.size)
        assertEquals("第二轮", degraded.messages.last().content)
        // 工具调用与其结果必须仍在同一条消息序列里
        assertEquals(Role.ASSISTANT, degraded.messages[0].role)
        assertEquals(Role.TOOL, degraded.messages[1].role)
    }

    @Test
    fun omitOldestKeepsToolCallWithItsResultWhenFirstGroupIsAPair() {
        val messages = listOf(
            ChatMessage(
                role = Role.ASSISTANT,
                toolCalls = listOf(ToolCallItem(id = "c1", name = "read_file", arguments = "{}")),
            ),
            ChatMessage(role = Role.TOOL, content = "结果", toolCallId = "c1"),
            ChatMessage(role = Role.USER, content = "第二轮"),
        )
        val degraded = ContextOverflowRecovery.omitOldest(messages)
        assertNotNull(degraded)
        assertEquals(1, degraded.messages.size)
        assertEquals("第二轮", degraded.messages.first().content)
    }

    @Test
    fun omitOldestReturnsNullWhenNothingCanBeDropped() {
        val messages = listOf(ChatMessage(role = Role.USER, content = "唯一一轮"))
        assertNull(ContextOverflowRecovery.omitOldest(messages))
    }

    @Test
    fun clipMiddleKeepsWithinLimitAndPreservesEnds() {
        val text = "HEAD" + "x".repeat(10_000) + "TAIL"
        val clipped = ContextOverflowRecovery.clipMiddle(text, 1_000)
        assertTrue(clipped.length <= 1_000)
        assertTrue(clipped.startsWith("HEAD"))
        assertTrue(clipped.endsWith("TAIL"))
    }

    @Test
    fun budgetPruneShrinksToolResultsUntilTotalFits() {
        val messages = listOf(
            ChatMessage(role = Role.USER, content = "问题"),
            ChatMessage(role = Role.TOOL, content = "A".repeat(30_000), toolCallId = "c1"),
            ChatMessage(role = Role.TOOL, content = "B".repeat(30_000), toolCallId = "c2"),
        )
        val degraded = ContextOverflowRecovery.pruneToolResultsToBudget(messages, 40_000)
        assertNotNull(degraded)
        val total = degraded.messages.sumOf { it.content.length }
        assertTrue(total <= 40_000, "裁剪后总长度应落进预算，实际 $total")
    }

    @Test
    fun budgetPruneReturnsNullWhenAlreadyWithinBudget() {
        val messages = listOf(
            ChatMessage(role = Role.USER, content = "问题"),
            ChatMessage(role = Role.TOOL, content = "短结果", toolCallId = "c1"),
        )
        assertNull(ContextOverflowRecovery.pruneToolResultsToBudget(messages, 40_000))
    }
}
