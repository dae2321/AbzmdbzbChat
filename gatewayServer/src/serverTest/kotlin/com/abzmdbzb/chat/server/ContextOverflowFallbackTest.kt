package com.abzmdbzb.chat.server

import com.abzmdbzb.chat.core.chat.ContextOverflowRecovery
import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.Role
import com.abzmdbzb.chat.model.ToolCallItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 网关侧上下文溢出降级：网关收到「输入超过模型上下文」时，
 * 按客户端同一套规则降级后重试，而不是直接返回 502。
 */
class ContextOverflowFallbackTest {

    @Test
    fun overflowIsDetectedBeforeDegrading() {
        assertTrue(ContextOverflowRecovery.isContextOverflow("输入内容超过模型上下文，未提交上游"))
        assertTrue(ContextOverflowRecovery.isContextOverflow("context_length_exceeded"))
    }

    @Test
    fun pruneToolResultsMakesRoomForRetry() {
        val messages = listOf(
            ChatMessage(role = Role.USER, content = "问题"),
            ChatMessage(role = Role.TOOL, content = "X".repeat(30_000), toolCallId = "c1", toolName = "read_file"),
        )
        val degraded = ContextOverflowRecovery.pruneToolResults(messages)
        assertNotNull(degraded)
        assertTrue(degraded.messages.last().content.length < 30_000)
    }

    @Test
    fun omitOldestKeepsToolPairsTogether() {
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
    fun noDegradationPossibleWhenOnlyOneGroup() {
        assertNull(ContextOverflowRecovery.omitOldest(listOf(ChatMessage(role = Role.USER, content = "唯一"))))
    }
}
