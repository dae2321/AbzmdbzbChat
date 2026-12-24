package com.abzmdbzb.chat.server

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ModelMetaReasoningTest {
    @Test
    fun parsesUpstreamContextAndReasoningParameters() {
        val body = """
            {"data":[{
              "id":"DeepSeek-V4-Flash",
              "context_length":1048576,
              "supported_parameters":["temperature","max_tokens","tools","reasoning_effort"],
              "providers":[{"reasoning":true,"tools":true,"vision":false}]
            }]}
        """.trimIndent()
        val meta = ModelMetaParser.parse(body)["DeepSeek-V4-Flash"]!!
        assertEquals(1048576, meta.contextLength)
        assertEquals(true, meta.reasoning)
        assertEquals("top_enum", meta.reasoningSpec?.style)
        assertEquals("reasoning_effort", meta.reasoningSpec?.field)
        assertTrue(meta.reasoningSpec?.supported == true)
    }

    @Test
    fun parsesStructuredReasoningSpecWithTiersAndBudget() {
        val body = """
            {"models":[{
              "id":"demo/model",
              "context_window":262144,
              "max_output_tokens":32768,
              "reasoning":{
                "supported":true,
                "field":"reasoning_effort",
                "values":["low","medium","high","xhigh"],
                "max_budget":16384
              }
            }]}
        """.trimIndent()
        val meta = ModelMetaParser.parse(body)["demo/model"]!!
        assertEquals(262144, meta.contextLength)
        assertEquals(32768, meta.maxOutputTokens)
        val r = meta.reasoningSpec!!
        assertEquals("top_enum", r.style)
        assertEquals(listOf("low", "medium", "high", "xhigh"), r.tiers)
        assertEquals(16384, r.budgetMax)
        assertEquals("low", r.offTier)
    }

    @Test
    fun parsesAmdProviderCapabilitiesEffortsAndAliases() {
        val body = """
            {"data":[{
              "id":"Muse-Glimmer-1.5-30B",
              "aliases":["Muse-Old"],
              "architecture":{"input_modalities":["text","image"]},
              "context_length":1048576,
              "supported_parameters":["temperature","tools","reasoning_effort"],
              "providers":[{"tools":true,"vision":true,"reasoning":true,"reasoningEfforts":["low","medium","high","xhigh"]}]
            }]}
        """.trimIndent()
        val meta = ModelMetaParser.parse(body)["Muse-Glimmer-1.5-30B"]!!
        assertEquals(1048576, meta.contextLength)
        assertEquals(true, meta.tools)
        assertEquals(true, meta.vision)
        assertEquals(true, meta.reasoning)
        assertEquals(listOf("Muse-Old"), meta.aliases)
        val r = meta.reasoningSpec!!
        assertEquals("top_enum", r.style)
        assertEquals(listOf("low", "medium", "high", "xhigh"), r.tiers)
        assertEquals(false, r.canDisable)
        assertEquals("low", r.offTier)
    }

    @Test
    fun parsesVlmModelTypeAndSupportsThinkingFlag() {
        val body = """
            {"data":[{
              "id":"qwen/qwen4-35b-a3b",
              "context_window":1048576,
              "model_type":"vlm",
              "supports_structured_output":true,
              "supports_thinking":true,
              "supports_tools":true
            }]}
        """.trimIndent()
        val meta = ModelMetaParser.parse(body)["qwen/qwen4-35b-a3b"]!!
        assertEquals(1048576, meta.contextLength)
        assertEquals(true, meta.tools)
        assertEquals(true, meta.vision)
        assertEquals(true, meta.reasoning)
        assertEquals(true, meta.reasoningSpec?.supported)
        assertEquals("top_enum", meta.reasoningSpec?.style)
    }
}