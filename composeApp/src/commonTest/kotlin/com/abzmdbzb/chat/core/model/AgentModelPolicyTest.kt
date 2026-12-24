package com.abzmdbzb.chat.core.model

import com.abzmdbzb.chat.core.remote.RemoteModelInfo
import com.abzmdbzb.chat.core.remote.RemoteModelReasoning
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AgentModelPolicyTest {
    private fun meta(reasoning: RemoteModelReasoning?) = RemoteModelInfo(id = "m", reasoning = reasoning)

    @Test
    fun agentDefaultsToLowTemperatureButKeepsExplicitValue() {
        val auto = AgentModelPolicy.applyForAgent(AppSettings(), "m", null)
        assertEquals(0.2f, auto.generationFor("m").temperature)

        val explicit = AppSettings().withGenerationFor("m", ModelGenerationSettings(temperature = 0.9f))
        assertEquals(0.9f, AgentModelPolicy.applyForAgent(explicit, "m", null).generationFor("m").temperature)
    }

    @Test
    fun autoReasoningTierChoosesMediumWhenAvailable() {
        val spec = RemoteModelReasoning(supported = true, style = "top_enum", tiers = listOf("low", "medium", "high"))
        val out = AgentModelPolicy.applyForAgent(AppSettings(), "m", meta(spec))
        assertEquals("medium", out.generationFor("m").reasoningEffort)
    }

    @Test
    fun autoReasoningTierPicksNearestValidTier() {
        val spec = RemoteModelReasoning(supported = true, style = "top_enum", tiers = listOf("none", "low"))
        val out = AgentModelPolicy.applyForAgent(AppSettings(), "m", meta(spec))
        assertEquals("low", out.generationFor("m").reasoningEffort)
    }

    @Test
    fun explicitReasoningChoiceIsNeverOverridden() {
        val spec = RemoteModelReasoning(supported = true, style = "top_enum", tiers = listOf("low", "medium", "high"))
        val settings = AppSettings().withGenerationFor("m", ModelGenerationSettings(reasoningEffort = "high"))
        val out = AgentModelPolicy.applyForAgent(settings, "m", meta(spec))
        assertEquals("high", out.generationFor("m").reasoningEffort)
    }

    @Test
    fun alwaysThinkingModelGetsBudgetCapOnlyWhenDeclared() {
        val capped = RemoteModelReasoning(supported = true, style = "always", budgetMax = 32_000, budgetField = "reasoning_budget")
        val out = AgentModelPolicy.applyForAgent(AppSettings(), "m", meta(capped))
        assertEquals(AgentModelPolicy.AUTO_REASONING_BUDGET_CAP, out.generationFor("m").reasoningBudget)

        val noField = RemoteModelReasoning(supported = true, style = "always", budgetMax = 32_000)
        assertNull(AgentModelPolicy.applyForAgent(AppSettings(), "m", meta(noField)).generationFor("m").reasoningBudget)
    }

    @Test
    fun switchModelKeepsAuto() {
        val spec = RemoteModelReasoning(supported = true, style = "switch", canDisable = true)
        val out = AgentModelPolicy.applyForAgent(AppSettings(), "m", meta(spec))
        assertEquals("auto", out.generationFor("m").reasoningEffort)
    }
}