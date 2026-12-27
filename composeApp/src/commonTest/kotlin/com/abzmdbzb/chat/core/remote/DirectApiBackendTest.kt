package com.abzmdbzb.chat.core.remote

import com.abzmdbzb.chat.core.model.DirectProviderConfig
import com.abzmdbzb.chat.core.model.GatewayConfig
import com.abzmdbzb.chat.core.model.ProtocolType
import com.abzmdbzb.chat.core.model.directModelKey
import com.abzmdbzb.chat.core.model.parseDirectModelKey
import com.abzmdbzb.chat.core.net.HttpRequest
import com.abzmdbzb.chat.core.net.HttpResult
import com.abzmdbzb.chat.core.net.HttpStatusException
import com.abzmdbzb.chat.core.net.HttpTransport
import com.abzmdbzb.chat.core.protocol.ChatDelta
import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.Role
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DirectApiBackendTest {

    private class RecordingTransport(
        private val lines: List<String> = emptyList(),
        private val streamError: Throwable? = null,
        private val executeResult: HttpResult = HttpResult(200, ""),
    ) : HttpTransport {
        var lastStream: HttpRequest? = null
        var lastExecute: HttpRequest? = null

        override fun stream(request: HttpRequest): Flow<String> {
            lastStream = request
            return if (streamError != null) flow { throw streamError } else flowOf(*lines.toTypedArray())
        }

        override suspend fun execute(request: HttpRequest): HttpResult {
            lastExecute = request
            return executeResult
        }
    }

    private fun provider(
        id: String = "api_wb",
        name: String = "WorkBuddy",
        protocol: ProtocolType = ProtocolType.OPENAI,
        baseUrl: String = "https://api.workbuddy.test/v1",
        apiKey: String = "sk-workbuddy",
        models: List<String> = listOf("wb-chat"),
    ) = DirectProviderConfig(id = id, name = name, protocol = protocol, baseUrl = baseUrl, apiKey = apiKey, models = models)

    private fun config(p: DirectProviderConfig) = GatewayConfig(directProviders = listOf(p))

    @Test
    fun directChatRejectsMissingEndAndTruncatedTools() = runTest {
        val partial = """data: {"choices":[{"delta":{"content":"partial"}}]}"""
        val call = """data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"t","function":{"name":"write","arguments":"{}"}}]},"finish_reason":"length"}]}"""
        for (lines in listOf(listOf(partial), listOf(partial, call, "data: [DONE]"))) {
            val result = DirectApiBackend(RecordingTransport(lines)).chat(
                config(provider()), directModelKey("api_wb", "wb-chat"), listOf(ChatMessage(role = Role.USER, content = "hi"))
            )
            assertFalse(result.success)
            assertEquals("partial", result.content)
            assertTrue(result.toolCalls.isEmpty())
        }
    }

    @Test
    fun directChatStreamsAndSendsActualModelId() = runTest {
        val transport = RecordingTransport(
            lines = listOf(
                """data: {"choices":[{"delta":{"content":"你"}}]}""",
                """data: {"choices":[{"delta":{"content":"好"},"finish_reason":"stop"}]}""",
                "data: [DONE]",
            )
        )
        val backend = DirectApiBackend(transport)
        val deltas = mutableListOf<ChatDelta>()
        val key = directModelKey("api_wb", "wb-chat")
        val result = backend.chat(
            config = config(provider()),
            model = key,
            messages = listOf(ChatMessage(role = Role.USER, content = "你好")),
            systemPrompt = "简短回答",
            onDelta = { deltas += it },
        )

        assertTrue(result.success)
        assertEquals("你好", result.content)
        assertEquals("WorkBuddy / wb-chat", result.model)
        assertEquals("WorkBuddy", result.providerName)
        assertEquals("你好", deltas.joinToString("") { it.content })

        val req = assertNotNull(transport.lastStream)
        assertEquals("https://api.workbuddy.test/v1/chat/completions", req.url)
        assertEquals("Bearer sk-workbuddy", req.headers["Authorization"])
        val body = req.body.orEmpty()
        assertTrue(body.contains("\"model\":\"wb-chat\""))
        assertFalse(body.contains("direct:"))
        assertTrue(body.contains("简短回答"))
    }

    @Test
    fun directChatAccumulatesStreamingToolCalls() = runTest {
        val transport = RecordingTransport(
            lines = listOf(
                """data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_1","function":{"name":"read_file","arguments":"{\"path\":\"a"}}]}}]}""",
                """data: {"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":".txt\"}"}}]},"finish_reason":"tool_calls"}]}""",
                "data: [DONE]",
            )
        )
        val backend = DirectApiBackend(transport)
        val result = backend.chat(
            config = config(provider()),
            model = directModelKey("api_wb", "wb-chat"),
            messages = listOf(ChatMessage(role = Role.USER, content = "读文件")),
        )

        assertTrue(result.success)
        assertEquals(1, result.toolCalls.size)
        val call = result.toolCalls.first()
        assertEquals("call_1", call.id)
        assertEquals("read_file", call.name)
        assertEquals("""{"path":"a.txt"}""", call.arguments)
        assertEquals("tool_calls", result.finishReason)
    }

    @Test
    fun directChatReportsUpstreamHttpError() = runTest {
        val transport = RecordingTransport(
            streamError = HttpStatusException(401, """{"error":{"message":"invalid api key"}}""")
        )
        val backend = DirectApiBackend(transport)
        val result = backend.chat(
            config = config(provider()),
            model = directModelKey("api_wb", "wb-chat"),
            messages = listOf(ChatMessage(role = Role.USER, content = "hi")),
        )

        assertFalse(result.success)
        assertNull(transport.lastExecute)
        val err = result.error.orEmpty()
        assertTrue(err.contains("HTTP 401"))
        assertTrue(err.contains("invalid api key"))
    }

    @Test
    fun directChatRejectsMissingApiKeyWithoutRequest() = runTest {
        val transport = RecordingTransport(lines = listOf("data: [DONE]"))
        val backend = DirectApiBackend(transport)
        val result = backend.chat(
            config = config(provider(apiKey = "")),
            model = directModelKey("api_wb", "wb-chat"),
            messages = listOf(ChatMessage(role = Role.USER, content = "hi")),
        )

        assertFalse(result.success)
        assertNull(transport.lastStream)
        assertTrue(result.error.orEmpty().contains("未填写 API Key"))
    }

    @Test
    fun fetchModelsCallsModelsEndpointAndParsesIds() = runTest {
        val transport = RecordingTransport(
            executeResult = HttpResult(200, """{"data":[{"id":"wb-chat"},{"id":"wb-reasoner"},{"id":"wb-chat"}]}""")
        )
        val backend = DirectApiBackend(transport)
        val res = backend.fetchModels(provider())

        assertTrue(res.isSuccess)
        assertEquals(listOf("wb-chat", "wb-reasoner"), res.getOrThrow())
        val req = assertNotNull(transport.lastExecute)
        assertEquals("GET", req.method)
        assertEquals("https://api.workbuddy.test/v1/models", req.url)
        assertEquals("Bearer sk-workbuddy", req.headers["Authorization"])
    }

    @Test
    fun fetchModelsReportsUpstreamError() = runTest {
        val transport = RecordingTransport(executeResult = HttpResult(403, """{"error":{"message":"forbidden"}}"""))
        val backend = DirectApiBackend(transport)
        val res = backend.fetchModels(provider())
        assertTrue(res.isFailure)
        assertTrue(res.exceptionOrNull()?.message.orEmpty().contains("HTTP 403"))
    }

    @Test
    fun directModelKeyRoundTripsModelIdsWithColons() {
        val key = directModelKey("api_1", "llama3:8b")
        assertEquals("direct:api_1:llama3:8b", key)
        assertEquals("api_1" to "llama3:8b", parseDirectModelKey(key))
        assertNull(parseDirectModelKey("gpt-4o"))
        assertNull(parseDirectModelKey("direct:bad"))
        assertNull(parseDirectModelKey("direct::onlymodel"))
    }
}