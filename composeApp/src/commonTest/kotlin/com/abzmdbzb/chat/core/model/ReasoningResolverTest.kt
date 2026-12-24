package com.abzmdbzb.chat.core.model

import com.abzmdbzb.chat.core.remote.RemoteModelReasoning
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReasoningResolverTest {
    private val deepseekSpec = RemoteModelReasoning(
        supported = true,
        style = "top_enum",
        field = "reasoning_effort",
        tiers = listOf("none", "minimal", "low", "medium", "high", "xhigh", "max"),
        canDisable = true,
        disableMode = "tier_none",
        offTier = "minimal",
        note = "裸请求默认最高档",
    )
    private val glmSpec = RemoteModelReasoning(
        supported = true,
        style = "top_enum",
        field = "reasoning_effort",
        tiers = listOf("low", "medium", "high"),
        canDisable = false,
        offTier = "low",
        note = "无关闭档",
    )
    private val agnesProSpec = RemoteModelReasoning(
        supported = true,
        style = "top_enum",
        field = "reasoning_effort",
        tiers = listOf("low", "medium", "high"),
        canDisable = true,
        disableMode = "switch",
        offTier = "low",
        switchField = "chat_template_kwargs.enable_thinking",
    )
    private val switchSpec = RemoteModelReasoning(
        supported = true,
        style = "switch",
        field = "chat_template_kwargs.enable_thinking",
        canDisable = true,
        disableMode = "switch",
        switchField = "chat_template_kwargs.enable_thinking",
    )
    private val alwaysSpec = RemoteModelReasoning(
        supported = true,
        style = "always",
        note = "思考恒开",
    )

    @Test
    fun topEnumPreservesRealTiersAndMapsOffToNone() {
        assertEquals("xhigh", ReasoningResolver.resolve(deepseekSpec, "xhigh")?.effort)
        assertEquals("max", ReasoningResolver.resolve(deepseekSpec, "max")?.effort)
        assertEquals("none", ReasoningResolver.resolve(deepseekSpec, "off")?.effort)
        assertNull(ReasoningResolver.resolve(deepseekSpec, "auto"))
    }

    @Test
    fun invalidTierClampsToNearestAvailable() {
        assertEquals("high", ReasoningResolver.resolve(glmSpec, "xhigh")?.effort)
        assertEquals("medium", ReasoningResolver.resolve(glmSpec, "medium")?.effort)
    }

    @Test
    fun modelWithoutOffTierFallsBackToLowestTier() {
        val d = ReasoningResolver.resolve(glmSpec, "off")
        assertEquals("low", d?.effort)
        assertNull(d?.enableThinking)
    }

    @Test
    fun topEnumWithSwitchDisablesThroughChatTemplate() {
        val off = ReasoningResolver.resolve(agnesProSpec, "off")
        assertEquals(false, off?.enableThinking)
        assertNull(off?.effort)

        val high = ReasoningResolver.resolve(agnesProSpec, "high")
        assertEquals("high", high?.effort)
        assertNull(high?.enableThinking)
    }

    @Test
    fun switchStyleMapsAnyNonOffValueToEnableThinking() {
        assertEquals(true, ReasoningResolver.resolve(switchSpec, "high")?.enableThinking)
        assertEquals(false, ReasoningResolver.resolve(switchSpec, "off")?.enableThinking)
    }

    @Test
    fun alwaysThinkingModelSuppressesReasoningParam() {
        assertNull(ReasoningResolver.resolve(alwaysSpec, "high"))
        assertNull(ReasoningResolver.resolve(alwaysSpec, "off"))
    }

    @Test
    fun unsupportedModelSuppressesReasoningParam() {
        val none = RemoteModelReasoning(supported = false, style = "none")
        assertNull(ReasoningResolver.resolve(none, "high"))
    }

    @Test
    fun missingMetadataKeepsGenericTierPassThrough() {
        assertEquals("high", ReasoningResolver.resolve(null, "high")?.effort)
        assertEquals("none", ReasoningResolver.resolve(null, "off")?.effort)
    }

    @Test
    fun budgetIsClampedToModelMax() {
        val budgetSpec = RemoteModelReasoning(
            supported = true,
            style = "switch",
            field = "chat_template_kwargs.enable_thinking",
            canDisable = true,
            disableMode = "switch",
            budgetField = "reasoning_budget",
            budgetMax = 32768,
        )
        val d = ReasoningResolver.resolve(budgetSpec, "auto", 99999)
        assertEquals(32768, d?.budget)
        assertEquals(true, d?.enableThinking)
        assertTrue(d?.budget!! <= budgetSpec.budgetMax)
    }

    @Test
    fun perModelSettingsStayIndependent() {
        val settings = AppSettings()
        val next = settings.withGenerationFor("model-a", ModelGenerationSettings(reasoningEffort = "xhigh", maxTokens = 8192))
            .withGenerationFor("model-b", ModelGenerationSettings(reasoningEffort = "off", contextMessageLimit = 20))
        assertEquals("xhigh", next.generationFor("model-a").reasoningEffort)
        assertEquals(8192, next.generationFor("model-a").maxTokens)
        assertEquals("off", next.generationFor("model-b").reasoningEffort)
        assertEquals(20, next.generationFor("model-b").contextMessageLimit)
        assertEquals("auto", next.generationFor("model-c").reasoningEffort)
    }
}