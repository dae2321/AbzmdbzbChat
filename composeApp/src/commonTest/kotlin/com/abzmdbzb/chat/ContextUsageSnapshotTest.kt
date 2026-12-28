package com.abzmdbzb.chat

import com.abzmdbzb.chat.model.ContextUsageSnapshot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ContextUsageSnapshotTest {
    @Test
    fun categoriesSumToEstimatedTotalAndRatioUsesContextLimit() {
        val usage = ContextUsageSnapshot.fromChars(
            systemPromptChars = 300,
            toolsChars = 600,
            messagesChars = 3000,
            connectorsChars = 300,
            skillsChars = 300,
            limitTokens = 2000,
            model = "test-model",
        )
        assertEquals(100, usage.systemPromptTokens)
        assertEquals(200, usage.toolsTokens)
        assertEquals(1000, usage.messagesTokens)
        assertEquals(1500, usage.estimatedTotalTokens)
        assertEquals(0.75f, usage.ratio)
        assertEquals("75%", usage.percentText)
    }

    @Test
    fun reportedPromptTokensRescaleCategoriesWithoutChangingTotal() {
        val estimated = ContextUsageSnapshot(
            systemPromptTokens = 100,
            toolsTokens = 100,
            messagesTokens = 800,
            limitTokens = 2000,
        )
        val calibrated = estimated.withReported(500)
        assertEquals(500, calibrated.totalTokens)
        assertEquals(0.25f, calibrated.ratio)
        assertEquals(500, calibrated.reportedPromptTokens)
        assertEquals(500, calibrated.systemPromptTokens + calibrated.toolsTokens + calibrated.messagesTokens)
        assertTrue(calibrated.categoryPercent(calibrated.messagesTokens) > 70f)
    }

    @Test
    fun zeroLimitNeverReportsInfiniteRatio() {
        val usage = ContextUsageSnapshot(messagesTokens = 10)
        assertEquals(0f, usage.ratio)
        assertEquals("—", if (usage.limitTokens > 0) usage.percentText else "—")
    }
}
