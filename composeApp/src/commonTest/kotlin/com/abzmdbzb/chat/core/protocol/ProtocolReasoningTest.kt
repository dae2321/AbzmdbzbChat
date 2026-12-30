package com.abzmdbzb.chat.core.protocol

import com.abzmdbzb.chat.core.model.KeyConfig
import com.abzmdbzb.chat.core.model.ProviderConfig
import com.abzmdbzb.chat.core.model.ProtocolType
import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.Role
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProtocolReasoningTest {
    private val key = KeyConfig(id = "k1", apiKey = "sk-test")
    private fun provider(type: ProtocolType) = ProviderConfig(
        id = "p1", name = "test", protocol = type, baseUrl = "https://api.example.com/v1",
        keys = listOf(key),
    )
    private val messages = listOf(ChatMessage(role = Role.USER, content = "你好"))

    @Test
    fun openAiMapsReasoningEffortAndDropsAuto() {
        val high = ProtocolTranslator.buildChatRequest(
            provider(ProtocolType.OPENAI), key, "m", messages, reasoningEffort = "high",
        )
        val body = Json.parseToJsonElement(high.body).jsonObject
        assertEquals("high", body["reasoning_effort"]!!.jsonPrimitive.content)

        val off = ProtocolTranslator.buildChatRequest(
            provider(ProtocolType.OPENAI), key, "m", messages, reasoningEffort = "off",
        )
        assertEquals("none", Json.parseToJsonElement(off.body).jsonObject["reasoning_effort"]!!.jsonPrimitive.content)

        val auto = ProtocolTranslator.buildChatRequest(
            provider(ProtocolType.OPENAI), key, "m", messages, reasoningEffort = "auto",
        )
        assertNull(Json.parseToJsonElement(auto.body).jsonObject["reasoning_effort"])

        val xhigh = ProtocolTranslator.buildChatRequest(
            provider(ProtocolType.OPENAI), key, "m", messages, reasoningEffort = "xhigh",
        )
        assertEquals("xhigh", Json.parseToJsonElement(xhigh.body).jsonObject["reasoning_effort"]!!.jsonPrimitive.content)
    }

    @Test
    fun openAiSwitchDirectiveUsesChatTemplateKwargsInsteadOfReasoningEffort() {
        val req = ProtocolTranslator.buildChatRequest(
            provider(ProtocolType.OPENAI), key, "agnes", messages,
            reasoningDirective = com.abzmdbzb.chat.core.model.ReasoningDirective(enableThinking = false),
        )
        val body = Json.parseToJsonElement(req.body).jsonObject
        assertNull(body["reasoning_effort"])
        assertEquals(
            false,
            body["chat_template_kwargs"]!!.jsonObject["enable_thinking"]!!.jsonPrimitive.boolean,
        )
    }

    @Test
    fun openAiDirectiveCarriesRawTierAndBudget() {
        val req = ProtocolTranslator.buildChatRequest(
            provider(ProtocolType.OPENAI), key, "deepseek", messages,
            reasoningDirective = com.abzmdbzb.chat.core.model.ReasoningDirective(effort = "max", budget = 16384),
        )
        val body = Json.parseToJsonElement(req.body).jsonObject
        assertEquals("max", body["reasoning_effort"]!!.jsonPrimitive.content)
        assertEquals(16384, body["reasoning_budget"]!!.jsonPrimitive.int)
    }

    @Test
    fun anthropicAddsThinkingBudgetAndRaisesMaxTokens() {
        val req = ProtocolTranslator.buildChatRequest(
            provider(ProtocolType.ANTHROPIC), key, "claude", messages, maxTokens = 4096, reasoningEffort = "medium",
        )
        val body = Json.parseToJsonElement(req.body).jsonObject
        assertEquals("enabled", body["thinking"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals(4096, body["thinking"]!!.jsonObject["budget_tokens"]!!.jsonPrimitive.int)
        assertTrue(body["max_tokens"]!!.jsonPrimitive.int >= 5120)
    }

    @Test
    fun geminiAndOllamaExposeThinkingControls() {
        val gemini = ProtocolTranslator.buildChatRequest(
            provider(ProtocolType.GEMINI), key, "gemini", messages, reasoningEffort = "low",
        )
        val gcfg = Json.parseToJsonElement(gemini.body).jsonObject["generationConfig"]!!.jsonObject
        assertEquals(1024, gcfg["thinkingConfig"]!!.jsonObject["thinkingBudget"]!!.jsonPrimitive.int)
        assertEquals(true, gcfg["thinkingConfig"]!!.jsonObject["includeThoughts"]!!.jsonPrimitive.boolean)

        val ollama = ProtocolTranslator.buildChatRequest(
            provider(ProtocolType.OLLAMA), key, "qwen", messages, reasoningEffort = "off",
        )
        assertEquals(false, Json.parseToJsonElement(ollama.body).jsonObject["think"]!!.jsonPrimitive.boolean)
    }

    @Test
    fun openAiStreamingRequestsIncludeUsageWhileNonStreamAndOthersDoNot() {
        val streamBody = Json.parseToJsonElement(
            ProtocolTranslator.buildChatRequest(provider(ProtocolType.OPENAI), key, "m", messages, stream = true).body,
        ).jsonObject
        assertEquals(true, streamBody["stream_options"]?.jsonObject?.get("include_usage")?.jsonPrimitive?.boolean)

        val nonStreamBody = Json.parseToJsonElement(
            ProtocolTranslator.buildChatRequest(provider(ProtocolType.OPENAI), key, "m", messages, stream = false).body,
        ).jsonObject
        assertNull(nonStreamBody["stream_options"])

        val anthBody = Json.parseToJsonElement(
            ProtocolTranslator.buildChatRequest(provider(ProtocolType.ANTHROPIC), key, "m", messages, stream = true).body,
        ).jsonObject
        assertNull(anthBody["stream_options"])
    }

    @Test
    fun openAiUsageOnlyChunkParsesReasoningAndCacheTokens() {
        val deltas = ProtocolTranslator.parseStreamLine(
            ProtocolType.OPENAI,
            """data: {"id":"x","choices":[],"usage":{"prompt_tokens":100,"completion_tokens":40,"total_tokens":140,"prompt_tokens_details":{"cached_tokens":60},"completion_tokens_details":{"reasoning_tokens":15}}}""",
            StreamParseState(),
        )
        val u = deltas.single().usage!!
        assertEquals(100, u.promptTokens)
        assertEquals(60, u.cachedTokens)
        assertEquals(15, u.reasoningTokens)
    }

    @Test
    fun anthropicRequestMarksSystemAndLastTwoMessagesWithEphemeralCache() {
        val history = listOf(
            ChatMessage(role = Role.USER, content = "one"),
            ChatMessage(role = Role.ASSISTANT, content = "two"),
            ChatMessage(role = Role.USER, content = "three"),
        )
        val body = Json.parseToJsonElement(
            ProtocolTranslator.buildChatRequest(
                provider(ProtocolType.ANTHROPIC), key, "m", history,
                systemPrompt = "sys", stream = true,
            ).body,
        ).jsonObject
        assertEquals(
            "ephemeral",
            body["system"]?.jsonArray?.first()?.jsonObject?.get("cache_control")?.jsonObject?.get("type")?.jsonPrimitive?.content,
        )
        val messages = body["messages"]!!.jsonArray
        assertTrue(messages[0].jsonObject["content"]?.jsonPrimitive?.content == "one")
        assertEquals(
            "ephemeral",
            messages[1].jsonObject["content"]?.jsonArray?.last()?.jsonObject?.get("cache_control")?.jsonObject?.get("type")?.jsonPrimitive?.content,
        )
        assertEquals(
            "ephemeral",
            messages[2].jsonObject["content"]?.jsonArray?.last()?.jsonObject?.get("cache_control")?.jsonObject?.get("type")?.jsonPrimitive?.content,
        )
    }
}
