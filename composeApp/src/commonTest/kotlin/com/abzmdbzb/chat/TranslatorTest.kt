package com.abzmdbzb.chat

import com.abzmdbzb.chat.core.model.KeyConfig
import com.abzmdbzb.chat.core.model.ProviderConfig
import com.abzmdbzb.chat.core.model.ProtocolType
import com.abzmdbzb.chat.core.protocol.ProtocolTranslator
import com.abzmdbzb.chat.core.protocol.StreamParseState
import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.Role
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class TranslatorTest {

    private val key = KeyConfig(id = "k1", apiKey = "sk-test", label = "test")
    private val messages = listOf(
        ChatMessage(role = Role.SYSTEM, content = "系统设定"),
        ChatMessage(role = Role.USER, content = "你好"),
        ChatMessage(role = Role.ASSISTANT, content = "你好，有什么可以帮你？"),
        ChatMessage(role = Role.USER, content = "讲个笑话"),
    )

    private fun provider(protocol: ProtocolType, baseUrl: String) = ProviderConfig(
        id = "p1",
        name = "测试",
        protocol = protocol,
        baseUrl = baseUrl,
    )

    // ------------------------------------------------------------------
    // 请求构造
    // ------------------------------------------------------------------

    @Test
    fun buildOpenAiRequest() {
        val req = ProtocolTranslator.buildChatRequest(
            provider(ProtocolType.OPENAI, "https://api.example.com/v1/"),
            key, "deepseek-v3", messages,
        )
        assertEquals("https://api.example.com/v1/chat/completions", req.url)
        assertEquals("Bearer sk-test", req.headers["Authorization"])
        assertTrue(req.body.contains("\"model\":\"deepseek-v3\""))
        assertTrue(req.body.contains("\"stream\":true"))
        assertTrue(req.body.contains("\"role\":\"system\""))
        assertTrue(req.body.contains("系统设定"))
    }

    @Test
    fun buildAnthropicRequest() {
        val req = ProtocolTranslator.buildChatRequest(
            provider(ProtocolType.ANTHROPIC, "https://api.anthropic.com"),
            key, "claude-sonnet-4", messages,
        )
        assertEquals("https://api.anthropic.com/v1/messages", req.url)
        assertEquals("sk-test", req.headers["x-api-key"])
        assertEquals("2023-06-01", req.headers["anthropic-version"])
        assertTrue(req.body.contains("\"max_tokens\":4096"))
        assertTrue(req.body.contains("\"text\":\"系统设定\""))
        assertTrue(req.body.contains("\"cache_control\":{\"type\":\"ephemeral\"}"))
        assertTrue(req.body.contains("\"model\":\"claude-sonnet-4\""))
        // 不带 /v1 重复拼接
        val req2 = ProtocolTranslator.buildChatRequest(
            provider(ProtocolType.ANTHROPIC, "https://api.anthropic.com/v1"),
            key, "claude-sonnet-4", messages,
        )
        assertEquals("https://api.anthropic.com/v1/messages", req2.url)
    }

    @Test
    fun buildGeminiRequest() {
        val req = ProtocolTranslator.buildChatRequest(
            provider(ProtocolType.GEMINI, "https://generativelanguage.googleapis.com"),
            key, "gemini-2.5-flash", messages,
        )
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:streamGenerateContent?alt=sse&key=sk-test",
            req.url,
        )
        assertTrue(req.body.contains("\"systemInstruction\""))
        assertTrue(req.body.contains("\"role\":\"model\""))
    }

    @Test
    fun buildOllamaRequest() {
        val req = ProtocolTranslator.buildChatRequest(
            provider(ProtocolType.OLLAMA, "http://127.0.0.1:11434"),
            key, "qwen3:8b", messages,
        )
        assertEquals("http://127.0.0.1:11434/api/chat", req.url)
        assertTrue(req.body.contains("\"stream\":true"))
        assertTrue(req.body.contains("\"model\":\"qwen3:8b\""))
    }

    // ------------------------------------------------------------------
    // 流式解析
    // ------------------------------------------------------------------

    @Test
    fun parseOpenAiStream() {
        val state = StreamParseState()
        val l1 = ProtocolTranslator.parseStreamLine(
            ProtocolType.OPENAI,
            "data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"先想一下\"},\"finish_reason\":null}]}",
            state,
        )
        assertEquals("先想一下", l1.single().reasoning)
        val l2 = ProtocolTranslator.parseStreamLine(
            ProtocolType.OPENAI,
            "data: {\"choices\":[{\"delta\":{\"content\":\"你好\"}}]}",
            state,
        )
        assertEquals("你好", l2.single().content)
        val l3 = ProtocolTranslator.parseStreamLine(
            ProtocolType.OPENAI,
            "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}],\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":5,\"total_tokens\":15}}",
            state,
        )
        val d3 = l3.single()
        assertEquals("stop", d3.finishReason)
        assertEquals(15, d3.usage?.totalTokens)
        ProtocolTranslator.parseStreamLine(ProtocolType.OPENAI, "data: [DONE]", state)
        assertTrue(state.sawDone)
    }

    @Test
    fun parseAnthropicStream() {
        val state = StreamParseState()
        ProtocolTranslator.parseStreamLine(
            ProtocolType.ANTHROPIC,
            "data: {\"type\":\"message_start\",\"message\":{\"usage\":{\"input_tokens\":12}}}",
            state,
        )
        val thinking = ProtocolTranslator.parseStreamLine(
            ProtocolType.ANTHROPIC,
            "data: {\"type\":\"content_block_delta\",\"delta\":{\"type\":\"thinking_delta\",\"thinking\":\"思考\"}}",
            state,
        )
        assertEquals("思考", thinking.single().reasoning)
        val text = ProtocolTranslator.parseStreamLine(
            ProtocolType.ANTHROPIC,
            "data: {\"type\":\"content_block_delta\",\"delta\":{\"type\":\"text_delta\",\"text\":\"答案\"}}",
            state,
        )
        assertEquals("答案", text.single().content)
        val delta = ProtocolTranslator.parseStreamLine(
            ProtocolType.ANTHROPIC,
            "data: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"},\"usage\":{\"output_tokens\":7}}",
            state,
        ).single()
        assertEquals("stop", delta.finishReason)
        assertEquals(12, delta.usage?.promptTokens)
        assertEquals(7, delta.usage?.completionTokens)
        assertEquals(19, delta.usage?.totalTokens)
        ProtocolTranslator.parseStreamLine(ProtocolType.ANTHROPIC, "data: {\"type\":\"message_stop\"}", state)
        assertTrue(state.finished)
    }

    @Test
    fun parseGeminiStream() {
        val state = StreamParseState()
        val delta = ProtocolTranslator.parseStreamLine(
            ProtocolType.GEMINI,
            "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"思考中\",\"thought\":true},{\"text\":\"好的\"}]},\"finishReason\":\"STOP\"}],\"usageMetadata\":{\"promptTokenCount\":3,\"candidatesTokenCount\":4,\"totalTokenCount\":7}}",
            state,
        ).single()
        assertEquals("好的", delta.content)
        assertEquals("思考中", delta.reasoning)
        assertEquals("stop", delta.finishReason)
        assertEquals(7, delta.usage?.totalTokens)
    }

    @Test
    fun parseOllamaStream() {
        val state = StreamParseState()
        val d1 = ProtocolTranslator.parseStreamLine(
            ProtocolType.OLLAMA,
            "{\"message\":{\"role\":\"assistant\",\"content\":\"你\"},\"done\":false}",
            state,
        ).single()
        assertEquals("你", d1.content)
        assertEquals(null, d1.finishReason)
        val d2 = ProtocolTranslator.parseStreamLine(
            ProtocolType.OLLAMA,
            "{\"message\":{\"role\":\"assistant\",\"content\":\"好\"},\"done\":true,\"prompt_eval_count\":5,\"eval_count\":2}",
            state,
        ).single()
        assertEquals("好", d2.content)
        assertEquals("stop", d2.finishReason)
        assertEquals(7, d2.usage?.totalTokens)
        assertTrue(state.sawDone)
    }

    @Test
    fun streamErrorRaisesProtocolException() {
        val state = StreamParseState()
        assertFailsWith<com.abzmdbzb.chat.core.protocol.ProtocolException> {
            ProtocolTranslator.parseStreamLine(
                ProtocolType.OPENAI,
                "data: {\"error\":{\"message\":\"rate limited\"}}",
                state,
            )
        }
    }

    // ------------------------------------------------------------------
    // 非流式
    // ------------------------------------------------------------------

    @Test
    fun parseNonStreamAllProtocols() {
        val openai = ProtocolTranslator.parseNonStreamResponse(
            ProtocolType.OPENAI,
            "{\"choices\":[{\"message\":{\"content\":\"hi\",\"reasoning_content\":\"hmm\"},\"finish_reason\":\"stop\"}],\"usage\":{\"prompt_tokens\":1,\"completion_tokens\":2,\"total_tokens\":3}}",
        )
        assertEquals("hi", openai.content)
        assertEquals("hmm", openai.reasoning)
        assertEquals(3, openai.usage?.totalTokens)

        val anthropic = ProtocolTranslator.parseNonStreamResponse(
            ProtocolType.ANTHROPIC,
            "{\"content\":[{\"type\":\"thinking\",\"thinking\":\"想\"},{\"type\":\"text\",\"text\":\"答\"}],\"stop_reason\":\"max_tokens\",\"usage\":{\"input_tokens\":4,\"output_tokens\":6}}",
        )
        assertEquals("答", anthropic.content)
        assertEquals("想", anthropic.reasoning)
        assertEquals("length", anthropic.finishReason)
        assertEquals(10, anthropic.usage?.totalTokens)

        val gemini = ProtocolTranslator.parseNonStreamResponse(
            ProtocolType.GEMINI,
            "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"g\"}]},\"finishReason\":\"STOP\"}],\"usageMetadata\":{\"promptTokenCount\":2,\"candidatesTokenCount\":3,\"totalTokenCount\":5}}",
        )
        assertEquals("g", gemini.content)
        assertEquals(5, gemini.usage?.totalTokens)

        val ollama = ProtocolTranslator.parseNonStreamResponse(
            ProtocolType.OLLAMA,
            "{\"message\":{\"content\":\"o\"},\"done\":true,\"prompt_eval_count\":2,\"eval_count\":1}",
        )
        assertEquals("o", ollama.content)
        assertEquals(3, ollama.usage?.totalTokens)
    }

    @Test
    fun usageParsesCachedTokensAcrossProtocols() {
        val openAi = ProtocolTranslator.parseStreamLine(
            ProtocolType.OPENAI,
            "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}],\"usage\":{\"prompt_tokens\":1000,\"completion_tokens\":20,\"total_tokens\":1020,\"prompt_tokens_details\":{\"cached_tokens\":980}}}",
            StreamParseState(),
        ).single().usage
        assertEquals(1000, openAi?.promptTokens)
        assertEquals(980, openAi?.cachedTokens)

        val deepseek = ProtocolTranslator.parseNonStreamResponse(
            ProtocolType.OPENAI,
            "{\"choices\":[{\"message\":{\"content\":\"hi\"},\"finish_reason\":\"stop\"}],\"usage\":{\"prompt_tokens\":500,\"completion_tokens\":5,\"total_tokens\":505,\"prompt_cache_hit_tokens\":400}}",
        ).usage
        assertEquals(500, deepseek?.promptTokens)
        assertEquals(400, deepseek?.cachedTokens)

        val anthropicState = StreamParseState()
        ProtocolTranslator.parseStreamLine(
            ProtocolType.ANTHROPIC,
            "data: {\"type\":\"message_start\",\"message\":{\"usage\":{\"input_tokens\":50,\"cache_read_input_tokens\":900,\"cache_creation_input_tokens\":50}}}",
            anthropicState,
        )
        val anthropic = ProtocolTranslator.parseStreamLine(
            ProtocolType.ANTHROPIC,
            "data: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"},\"usage\":{\"output_tokens\":10}}",
            anthropicState,
        ).single().usage
        assertEquals(1000, anthropic?.promptTokens)
        assertEquals(10, anthropic?.completionTokens)
        assertEquals(900, anthropic?.cachedTokens)

        val gemini = ProtocolTranslator.parseNonStreamResponse(
            ProtocolType.GEMINI,
            "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"g\"}]},\"finishReason\":\"STOP\"}],\"usageMetadata\":{\"promptTokenCount\":800,\"candidatesTokenCount\":20,\"totalTokenCount\":820,\"cachedContentTokenCount\":600}}",
        ).usage
        assertEquals(800, gemini?.promptTokens)
        assertEquals(600, gemini?.cachedTokens)
    }

    // ------------------------------------------------------------------
    // 模型列表 / 错误
    // ------------------------------------------------------------------

    @Test
    fun parseModelsAllProtocols() {
        assertEquals(
            listOf("m1", "m2"),
            ProtocolTranslator.parseModels(
                ProtocolType.OPENAI,
                "{\"data\":[{\"id\":\"m1\",\"owned_by\":\"x\"},{\"id\":\"m2\"}]}",
            ).map { it.id },
        )
        assertEquals(
            listOf("claude-a"),
            ProtocolTranslator.parseModels(
                ProtocolType.ANTHROPIC,
                "{\"data\":[{\"id\":\"claude-a\",\"type\":\"model\"}]}",
            ).map { it.id },
        )
        assertEquals(
            listOf("gemini-2.5-flash"),
            ProtocolTranslator.parseModels(
                ProtocolType.GEMINI,
                "{\"models\":[{\"name\":\"models/gemini-2.5-flash\",\"displayName\":\"Gemini 2.5 Flash\"}]}",
            ).map { it.id },
        )
        assertEquals(
            listOf("llama3:8b"),
            ProtocolTranslator.parseModels(
                ProtocolType.OLLAMA,
                "{\"models\":[{\"name\":\"llama3:8b\"}]}",
            ).map { it.id },
        )
    }

    @Test
    fun extractErrorMessageAndRetryAfter() {
        assertEquals(
            "HTTP 400: invalid model",
            ProtocolTranslator.extractErrorMessage(400, "{\"error\":{\"message\":\"invalid model\"}}"),
        )
        assertEquals("HTTP 502: bad gateway", ProtocolTranslator.extractErrorMessage(502, "bad gateway"))
        assertEquals(
            45,
            ProtocolTranslator.parseRetryAfter(mapOf("Retry-After" to "45")),
        )
        assertEquals(
            30,
            ProtocolTranslator.parseRetryAfter(mapOf("retry-after" to "30")),
        )
        assertEquals(null, ProtocolTranslator.parseRetryAfter(emptyMap()))
        assertNotNull(ProtocolTranslator.buildModelsRequest(provider(ProtocolType.OPENAI, "https://x/v1"), key).url)
    }
}