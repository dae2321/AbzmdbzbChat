package com.abzmdbzb.chat.core.chat

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 计量口径测试：压缩预算、界面用量、网关校验必须用同一套算法。
 */
class TokenBudgetTest {

    @Test
    fun textTokensUsesFixedDensity() {
        assertEquals(0, TokenBudget.textTokens(0))
        assertEquals(0, TokenBudget.textTokens(-5))
        assertEquals(1, TokenBudget.textTokens(1))
        assertEquals(1, TokenBudget.textTokens(3))
        assertEquals(2, TokenBudget.textTokens(4))
        assertEquals(10, TokenBudget.textTokens(30))
    }

    @Test
    fun charsForTokensRoundTripsWithDensity() {
        assertEquals(0, TokenBudget.charsForTokens(0))
        assertEquals(300, TokenBudget.charsForTokens(100))
        assertEquals(TokenBudget.CHARS_PER_TOKEN * 100, TokenBudget.charsForTokens(100))
    }

    @Test
    fun toolTokensAddPerToolOverhead() {
        assertEquals(0, TokenBudget.toolTokens(emptyList()))
        val one = TokenBudget.toolTokens(listOf("x".repeat(100)))
        val two = TokenBudget.toolTokens(listOf("x".repeat(100), "y".repeat(100)))
        assertTrue(two > one)
        assertTrue(one > TokenBudget.textTokens(100))
    }

    @Test
    fun messageTokensIncludeRoleOverhead() {
        val empty = com.abzmdbzb.chat.model.ChatMessage(role = com.abzmdbzb.chat.model.Role.USER, content = "")
        assertTrue(MessageTokens.estimateTokens(listOf(empty)) >= TokenBudget.ROLE_OVERHEAD)
    }
}
