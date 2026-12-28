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
        assertEquals(20f, calibrated.categoryPercent(calibrated.messagesTokens))
    }

    @Test
    fun zeroLimitNeverReportsInfiniteRatio() {
        val usage = ContextUsageSnapshot(messagesTokens = 10)
        assertEquals(0f, usage.ratio)
        assertEquals("—", usage.percentText)
    }

    @Test
    fun cacheHitTextUsesReportedCachedTokensAndStaysUnknownWithoutThem() {
        val calibrated = ContextUsageSnapshot(reportedPromptTokens = 1000, limitTokens = 200_000, cachedPromptTokens = 981)
        assertEquals("98.1%", calibrated.cacheHitText)
        assertEquals(0.981f, calibrated.cacheHitRatio!!, 0.0005f)
        assertEquals("—", ContextUsageSnapshot(reportedPromptTokens = 1000, limitTokens = 200_000).cacheHitText)
        assertEquals("—", ContextUsageSnapshot(messagesTokens = 100, limitTokens = 200_000, cachedPromptTokens = 50).cacheHitText)
    }
}
