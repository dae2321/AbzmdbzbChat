package com.abzmdbzb.chat.core.chat

import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.Role
import kotlin.test.Test
import kotlin.test.assertEquals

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
}