package com.abzmdbzb.chat.server

import com.abzmdbzb.chat.core.engine.GatewayEngine
import com.abzmdbzb.chat.core.model.GatewayConfig
import com.abzmdbzb.chat.core.model.KeyConfig
import com.abzmdbzb.chat.core.model.ProviderConfig
import com.abzmdbzb.chat.core.model.ProtocolType
import com.abzmdbzb.chat.core.net.HttpRequest
import com.abzmdbzb.chat.core.net.HttpResult
import com.abzmdbzb.chat.core.net.HttpStatusException
import com.abzmdbzb.chat.core.net.HttpTransport
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private class FakeEmbeddingTransport : HttpTransport {
    val requests = CopyOnWriteArrayList<HttpRequest>()
    @Volatile var rejectDimensions = false
    @Volatile var failFirstEmbeddingCandidate = false

    override fun stream(request: HttpRequest): Flow<String> = emptyFlow()

    override suspend fun execute(request: HttpRequest): HttpResult {
        requests.add(request)
        if (request.method == "GET" && request.url.endsWith("/models")) {
            val body = when {
                request.url.contains("amd.example") ->
                    """{"object":"list","data":[{"id":"DeepSeek-V4-Flash"},{"id":"embed-a"},{"id":"embed-b"},{"id":"Qwen3-Embedding-8B","aliases":["Qwen3-Embedding-8B-0925"]}]}"""
                else ->
                    """{"object":"list","data":[{"id":"chat-model"}]}"""
            }
            return HttpResult(200, body)
        }
        if (request.method == "POST" && request.url.endsWith("/embeddings")) {
            val body = request.body.orEmpty()
            val model = Regex("\"model\"\\s*:\\s*\"([^\"]+)\"").find(body)?.groupValues?.get(1).orEmpty()
            if (failFirstEmbeddingCandidate && model != "Qwen3-Embedding-8B") {
                return HttpResult(410, """{"error":{"message":"gone"}}""")
            }
            if (rejectDimensions && body.contains("\"dimensions\"")) {
                return HttpResult(400, """{"error":{"message":"dimensions not supported"}}""")
            }
            val count = Regex("\"input\"\\s*:\\s*\\[(.*?)]").find(body)?.groupValues?.get(1)
                ?.split("\",\"")?.size ?: 1
            val dims = if (body.contains("\"dimensions\":2")) 2 else 3
            val vec = when (dims) {
                2 -> "[1.0,0.5]"
                else -> "[1.0,0.25,0.5]"
            }
            val data = (0 until count).joinToString(",") { """{"object":"embedding","index":$it,"embedding":$vec}""" }
            return HttpResult(200, """{"object":"list","data":[$data],"model":"$model"}""")
        }
        throw HttpStatusException(404, """{"error":"not found"}""")
    }
}

class EmbeddingServiceTest {
    private fun config(providers: List<ProviderConfig>) = GatewayConfig(providers = providers)

    private fun provider(
        id: String,
        name: String,
        baseUrl: String,
        models: List<String> = listOf("chat-model"),
        stripPrefix: String = "",
        apiKey: String = "sk-test",
    ) = ProviderConfig(
        id = id,
        name = name,
        protocol = ProtocolType.OPENAI,
        baseUrl = baseUrl,
        keys = listOf(KeyConfig(id = "$id-k1", label = "k1", apiKey = apiKey)),
        models = models,
        enabled = true,
        upstreamModelStripPrefix = stripPrefix,
    )

    @Test
    fun explicitModelResolvesProviderAndStripsPrefix() = runBlocking {
        val transport = FakeEmbeddingTransport()
        val engine = GatewayEngine(transport)
        val service = EmbeddingService(engine)
        val cfg = config(
            listOf(
                provider("nvidia", "NVIDIA NIM", "https://nvidia.example/v1"),
                provider("amd", "AMD Radeon", "https://amd.example/radeon/api/v1", stripPrefix = "amd/"),
            )
        )
        val result = service.embed(cfg, "amd/Qwen3-Embedding-8B", listOf("你好", "hello"), dimensions = 1024)
        val outcome = result.getOrNull()
        assertNotNull(outcome)
        assertEquals("AMD Radeon", outcome.providerName)
        assertEquals("amd/Qwen3-Embedding-8B", outcome.model)
        assertEquals(2, outcome.vectors.size)
        assertEquals(listOf(1.0f, 0.25f, 0.5f), outcome.vectors.first())
        val embedRequest = transport.requests.last { it.url.endsWith("/embeddings") }
        assertTrue(embedRequest.url.startsWith("https://amd.example/radeon/api/v1"))
        assertTrue(embedRequest.body.orEmpty().contains("\"model\":\"Qwen3-Embedding-8B\""))
        assertEquals("Bearer sk-test", embedRequest.headers["Authorization"])
        assertTrue(embedRequest.body.orEmpty().contains("\"dimensions\":1024"))
    }

    @Test
    fun catalogListsEveryEmbeddingWithoutInference() = runBlocking {
        val transport = FakeEmbeddingTransport()
        val service = EmbeddingService(GatewayEngine(transport))
        val cfg = config(listOf(provider("amd", "AMD", "https://amd.example/v1", stripPrefix = "amd/")))
        assertEquals(setOf("amd/Qwen3-Embedding-8B", "amd/embed-a", "amd/embed-b"), service.discoveredModels(cfg).toSet())
        assertEquals(listOf("GET"), transport.requests.map { it.method })
    }

    @Test
    fun autoDiscoveryFindsUsableUpstreamEmbeddingModel() = runBlocking {
        val transport = FakeEmbeddingTransport()
        val engine = GatewayEngine(transport)
        val service = EmbeddingService(engine)
        val cfg = config(
            listOf(
                provider("nvidia", "NVIDIA NIM", "https://nvidia.example/v1"),
                provider("amd", "AMD Radeon", "https://amd.example/radeon/api/v1", stripPrefix = "amd/"),
            )
        )
        val result = service.embed(cfg, "auto", listOf("跨对话记忆"), dimensions = 2)
        val outcome = result.getOrNull()
        assertNotNull(outcome)
        assertEquals("AMD Radeon", outcome.providerName)
        assertEquals("amd/Qwen3-Embedding-8B", outcome.model)
        assertEquals(listOf(1.0f, 0.5f), outcome.vectors.first())
        val embedRequest = transport.requests.last { it.url.endsWith("/embeddings") }
        assertTrue(embedRequest.body.orEmpty().contains("\"model\":\"Qwen3-Embedding-8B\""))
        assertTrue(transport.requests.any { it.method == "GET" && it.url.contains("amd.example") && it.url.endsWith("/models") })
    }

    @Test
    fun dimensionsRejectedByUpstreamRetriesWithoutDimensions() = runBlocking {
        val transport = FakeEmbeddingTransport()
        transport.rejectDimensions = true
        val engine = GatewayEngine(transport)
        val service = EmbeddingService(engine)
        val cfg = config(listOf(provider("amd", "AMD Radeon", "https://amd.example/radeon/api/v1", stripPrefix = "amd/")))
        val result = service.embed(cfg, "amd/Qwen3-Embedding-8B", listOf("hello"), dimensions = 1024)
        val outcome = result.getOrNull()
        assertNotNull(outcome)
        assertEquals(3, outcome.vectors.first().size)
        val embedRequests = transport.requests.filter { it.url.endsWith("/embeddings") }
        assertEquals(2, embedRequests.size)
    }

    @Test
    fun embeddingAliasAndTypoResolveToCanonicalModel() = runBlocking {
        val transport = FakeEmbeddingTransport()
        val engine = GatewayEngine(transport)
        val service = EmbeddingService(engine)
        val cfg = config(listOf(provider("amd", "AMD Radeon", "https://amd.example/radeon/api/v1", stripPrefix = "amd/")))

        val aliasResult = service.embed(cfg, "qwen3-embedding-8b-0925", listOf("hello"))
        val aliasOutcome = aliasResult.getOrNull()
        assertNotNull(aliasOutcome, "嵌入别名应解析成功：${aliasResult.exceptionOrNull()}")
        assertEquals("amd/Qwen3-Embedding-8B", aliasOutcome.model)
        assertTrue(transport.requests.last { it.url.endsWith("/embeddings") }.body.orEmpty().contains("\"model\":\"Qwen3-Embedding-8B\""))

        val typoResult = service.embed(cfg, "Qwen3-Embedding-8b", listOf("hello"))
        val typoOutcome = typoResult.getOrNull()
        assertNotNull(typoOutcome, "嵌入模型大小写/单字偏差应解析成功：${typoResult.exceptionOrNull()}")
        assertEquals("amd/Qwen3-Embedding-8B", typoOutcome.model)
        assertTrue(transport.requests.last { it.url.endsWith("/embeddings") }.body.orEmpty().contains("\"model\":\"Qwen3-Embedding-8B\""))
    }

    @Test
    fun embeddingNameFilterExcludesRerankAndChatModels() {
        assertTrue(EmbeddingService.isEmbeddingModelName("Qwen3-Embedding-8B"))
        assertTrue(EmbeddingService.isEmbeddingModelName("nvidia/llama-3.2-nv-embedqa-1b-v2"))
        assertTrue(!EmbeddingService.isEmbeddingModelName("DeepSeek-V4-Flash"))
        assertTrue(!EmbeddingService.isEmbeddingModelName("bge-reranker-v2"))
        assertTrue(EmbeddingService.scoreEmbeddingCandidate("Qwen3-Embedding-8B") > EmbeddingService.scoreEmbeddingCandidate("nvidia/nv-embedqa-e5-v5"))
    }
}