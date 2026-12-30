package com.abzmdbzb.chat.core.chat

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 预算方案测试：压缩器、界面用量、网关校验必须看到同一组数字。
 */
class ContextBudgetTest {

    @Test
    fun planReturnsNullWhenContextUnknown() {
        assertNull(ContextBudget.plan(0, 1_000))
        assertNull(ContextBudget.plan(-1, 1_000))
    }

    @Test
    fun messageBudgetSubtractsOutputPromptToolsAndSafety() {
        val budget = ContextBudget.plan(
            contextTokens = 100_000,
            maxOutputTokens = 10_000,
            systemPromptChars = 3_000,
            toolSchemaChars = 6_000,
        )!!
        assertEquals(10_000, budget.outputReserveTokens)
        assertEquals(1_000, budget.systemPromptTokens)
        assertEquals(2_000, budget.toolsTokens)
        assertEquals(1_024, budget.safetyTokens)
        assertEquals(100_000 - 10_000 - 1_000 - 2_000 - 1_024, budget.messageTokens)
        assertEquals(budget.messageTokens * TokenBudget.CHARS_PER_TOKEN, budget.messageChars)
    }

    @Test
    fun outputReserveIsCappedAtHalfOfContext() {
        val budget = ContextBudget.plan(contextTokens = 10_000, maxOutputTokens = 100_000)!!
        assertEquals(5_000, budget.outputReserveTokens)
    }

    @Test
    fun budgetIsExhaustedWhenFixedCostExceedsContext() {
        val budget = ContextBudget.plan(
            contextTokens = 2_000,
            maxOutputTokens = 1_000,
            systemPromptChars = 30_000,
        )!!
        assertEquals(0, budget.messageTokens)
        assertTrue(budget.exhausted)
    }

    @Test
    fun generousContextKeepsRoomForMessages() {
        val budget = ContextBudget.plan(contextTokens = 1_000_000, maxOutputTokens = 32_000)!!
        assertTrue(budget.messageTokens > 900_000)
        assertFalse(budget.exhausted)
    }

    @Test
    fun extraContextAlsoConsumesBudget() {
        val without = ContextBudget.plan(100_000, 10_000)!!
        val with_ = ContextBudget.plan(100_000, 10_000, extraChars = 3_000)!!
        assertEquals(without.messageTokens - 1_000, with_.messageTokens)
    }
}
