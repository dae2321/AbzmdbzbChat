package com.abzmdbzb.chat.server

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ModelMetaReasoningTest {
    @Test
    fun distinguishesInputFromOutputAndRespectsExplicitDenial() {
        val models = ModelMetaParser.parse("""{"data":[
            {"id":"camera","architecture":{"input_modalities":["text","audio","video"]}},
            {"id":"producer","modalities":{"input":["text"],"output":["video","audio"]}},
            {"id":"restricted","input_modalities":["audio","video"],"supports_video_input":false}
        ]}""")
        assertEquals(true, models.getValue("camera").audioInput)
        assertEquals(true, models.getValue("camera").videoInput)
        assertEquals(false, models.getValue("camera").vision)
        assertEquals(false, models.getValue("producer").videoInput)
        assertEquals(false, models.getValue("producer").audioInput)
        assertEquals(false, models.getValue("restricted").videoInput)
    }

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

    @Test
    fun explicitFalseWinsOverNamesAndParameterHints() {
        val meta = ModelMetaParser.parse("""
            {"data":[{"id":"vision-thinking","supports_vision":false,"supports_reasoning":false,
                      "supported_parameters":["reasoning_effort"],"supports_tools":false}]}
        """)["vision-thinking"]!!
        assertEquals(false, meta.vision)
        assertEquals(false, meta.tools)
        assertEquals(false, meta.reasoning)
        assertEquals(false, meta.reasoningSpec?.supported)
    }

    @Test
    fun structuredReasoningDenialCannotRetainTiers() {
        val meta = ModelMetaParser.parse("""
            {"data":[{"id":"reasoning-x","reasoning":{"supported":false,"values":["high"]}}]}
        """)["reasoning-x"]!!
        assertEquals(false, meta.reasoning)
        assertEquals(false, meta.reasoningSpec?.supported)
        assertTrue(meta.reasoningSpec!!.tiers.isEmpty())
    }

    @Test
    fun explicitSwitchRestrictionsWinOverInferredControls() {
        val meta = ModelMetaParser.parse("""{"data":[{"id":"locked","reasoning":{
            "supported":true,"style":"switch","field":"chat_template_kwargs.enable_thinking","can_disable":false
        }}]}""").getValue("locked")
        assertEquals(false, meta.reasoningSpec?.canDisable)
        assertEquals("", meta.reasoningSpec?.disableMode)
    }

    @Test
    fun controlFieldCapabilitiesReadDeclarationsWithoutTreatingOmissionsAsDenials() {
        val records = ModelMetaParser.parse("""
            {"data":[
                {"id":"a","providers":[{"parallelToolCalls":false}],"json_output":true,"structured_outputs":true,
                  "supported_parameters":["top_p","response_format","tools","tool_choice","reasoning_effort"]},
                {"id":"b","supports_tool_choice":false,"supports_structured_output":false,"supports_tools":true,
                 "supported_parameters":["tool_choice","response_format","parallel_tool_calls"]},
                {"id":"c","capabilities":{"structured_outputs":{"supported":true}}}
            ]}
        """)
        val a = records.getValue("a")
        assertEquals(true, a.toolChoice)
        assertEquals(false, a.parallelTools)
        assertEquals(true, a.structuredOutputs)
        assertEquals(true, a.jsonOutput)
        assertEquals("reasoning_effort", a.reasoningSpec?.field)
        val b = records.getValue("b")
        assertEquals(false, b.toolChoice)
        assertEquals(false, b.structuredOutputs)
        assertEquals(null, b.jsonOutput)
        assertEquals(true, b.parallelTools)
        assertEquals(true, b.tools)
        assertEquals(true, records.getValue("c").structuredOutputs)
        assertEquals(null, records.getValue("c").toolChoice)
    }
}
