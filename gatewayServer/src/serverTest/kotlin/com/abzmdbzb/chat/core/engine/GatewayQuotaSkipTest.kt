package com.abzmdbzb.chat.core.engine

import com.abzmdbzb.chat.core.model.AppSettings
import com.abzmdbzb.chat.core.model.GatewayConfig
import com.abzmdbzb.chat.core.model.KeyConfig
import com.abzmdbzb.chat.core.model.ProtocolType
import com.abzmdbzb.chat.core.model.ProviderConfig
import com.abzmdbzb.chat.core.net.HttpRequest
import com.abzmdbzb.chat.core.net.HttpResult
import com.abzmdbzb.chat.core.net.HttpStatusException
import com.abzmdbzb.chat.core.net.HttpTransport
import com.abzmdbzb.chat.core.scheduler.BucketKey
import com.abzmdbzb.chat.core.scheduler.KeyRef
import com.abzmdbzb.chat.core.scheduler.SurgeScheduler
import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.Role
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GatewayQuotaSkipTest {
    private val quotaBody = """{"error":{"message":"Insufficient user quota, remaining: 0","code":"insufficient_user_quota"}}"""
    private val okLines = listOf(
        """data: {"choices":[{"delta":{"content":"OK"}}]}""",
        """data: {"choices":[{"delta":{},"finish_reason":"stop"}]}""",
        "data: [DONE]",
    )

    @Test
    fun perModelQuotaCooldownOnlySkipsPaidModelAndExpiresAutomatically(): Unit {
        val s = SurgeScheduler()
        val key = KeyRef("ag", "Agnes", "k1", "K1", "api-key-1", quotaSkipPerModel = true)
        val now = 1_000_000L
        s.onFailure(key, "agnes-3.0-pro", 403, "insufficient_quota", 1.0, retryAfterSeconds = 600, now = now)

        assertNull(s.selectKey("agnes-3.0-pro", listOf(key), reserve = false, now = now))
        assertFalse(s.hasUsableKey("agnes-3.0-pro", listOf(key), now))

        assertEquals(key, s.selectKey("agnes-3.0-flash", listOf(key), reserve = false, now = now))
        assertTrue(s.hasUsableKey("agnes-3.0-flash", listOf(key), now))
        assertEquals(key, s.selectKey("agnes-2.5-flash", listOf(key), reserve = false, now = now))

        assertNull(s.autoDeactivatedReason("k1", "ag"))
        assertEquals(key, s.selectKey("agnes-3.0-pro", listOf(key), reserve = false, now = now + 600_001L))
    }

    @Test
    fun paidModelSkipsQuotaKeysBeyondRetryAndBudgetCapsAndFreeModelStillWorks(): Unit = runTest {
        val paidAttempts = ConcurrentLinkedQueue<String>()
        val net = object : HttpTransport {
            override suspend fun execute(request: HttpRequest): HttpResult = error("unexpected execute")
            override fun stream(request: HttpRequest): Flow<String> = flow {
                val obj = Json.parseToJsonElement(request.body.orEmpty()).jsonObject
                val model = obj["model"]?.jsonPrimitive?.content.orEmpty()
                val auth = request.headers.entries.firstOrNull { it.key.equals("Authorization", true) }?.value.orEmpty()
                if (model == "paid") {
                    paidAttempts.add(auth)
                    if (paidAttempts.map { it }.count { token -> token == auth } == 1 &&
                        paidAttempts.distinct().size <= 12
                    ) {
                        throw HttpStatusException(403, quotaBody)
                    }
                }
                okLines.forEach { emit(it) }
            }
        }
        val engine = GatewayEngine(net)
        val keys = (1..20).map { KeyConfig(id = "k$it", apiKey = "token-$it") }
        val provider = ProviderConfig(
            id = "ag", name = "Agnes", baseUrl = "https://ag.test", models = listOf("paid", "free-flash"),
            keys = keys, quotaSkipPerModel = true,
        )
        val cfg = GatewayConfig(providers = listOf(provider), settings = AppSettings(maxRetries = 1, streamResumeEnabled = false))

        val budgetCount = AtomicInteger()
        val budget = UpstreamAttempts(
            firstOutputTimeoutMs = 10_000L,
            remainingAttempts = { (3 - budgetCount.get()).coerceAtLeast(0) },
            claimAttempt = { val n = budgetCount.incrementAndGet(); if (n <= 3) n else 0 },
            refundAttempt = { budgetCount.updateAndGet { c -> if (c > 0) c - 1 else 0 } },
        )
        val paidResult = withContext(budget) {
            engine.chat(cfg, "paid", listOf(ChatMessage(role = Role.USER, content = "hi")))
        }
        assertTrue(paidResult.success, "paid model should succeed after skipping quota keys: ${paidResult.error}")
        assertEquals("OK", paidResult.content)
        assertTrue(paidAttempts.toSet().size >= 13, "expected at least 13 distinct keys tried, got ${paidAttempts.toSet().size}")
        assertTrue(budgetCount.get() <= 3, "quota skips should be refunded from attempt budget, count=${budgetCount.get()}")

        val freeResult = engine.chat(cfg, "free-flash", listOf(ChatMessage(role = Role.USER, content = "hi")))
        assertTrue(freeResult.success, "free model must remain usable: ${freeResult.error}")
        assertTrue(cfg.providers.single().keys.all { it.enabled })
    }

    @Test
    fun nonQuotaFailuresStillRespectMaxRetriesWhenQuotaSkipEnabled(): Unit = runTest {
        var calls = 0
        val net = object : HttpTransport {
            override suspend fun execute(request: HttpRequest): HttpResult = error("unexpected execute")
            override fun stream(request: HttpRequest): Flow<String> = flow {
                calls++
                throw HttpStatusException(503, """{"error":{"message":"busy"}}""")
            }
        }
        val engine = GatewayEngine(net)
        val keys = (1..10).map { KeyConfig(id = "k$it", apiKey = "token-$it") }
        val provider = ProviderConfig(
            id = "ag", name = "Agnes", baseUrl = "https://ag.test", models = listOf("paid"),
            keys = keys, quotaSkipPerModel = true,
        )
        val cfg = GatewayConfig(providers = listOf(provider), settings = AppSettings(maxRetries = 2, streamResumeEnabled = false))
        val r = engine.chat(cfg, "paid", listOf(ChatMessage(role = Role.USER, content = "hi")))
        assertFalse(r.success)
        assertEquals(3, calls, "non-quota failures must still stop after maxRetries + 1 attempts")
    }

    @Test
    fun serverControllerEndToEndSkipsDryPaidKeysWithoutDisablingOrHurtingFreeModel(): Unit = runBlocking {
        val usedPaidTokens = ConcurrentLinkedQueue<String>()
        val badTokens = (1..9).mapTo(HashSet()) { "sk-dry-$it" }
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/chat/completions") { ex ->
            val reqBody = String(ex.requestBody.readBytes(), StandardCharsets.UTF_8)
            val model = Json.parseToJsonElement(reqBody).jsonObject["model"]?.jsonPrimitive?.content.orEmpty()
            val auth = ex.requestHeaders.getFirst("Authorization")?.removePrefix("Bearer ")?.trim().orEmpty()
            val isQuotaFail = model == "paid" && auth in badTokens
            if (isQuotaFail) usedPaidTokens.add(auth)
            val payload: String
            val status: Int
            val contentType: String
            if (isQuotaFail) {
                status = 403
                payload = quotaBody
                contentType = "application/json"
            } else {
                status = 200
                payload = if (model == "free-flash") {
                    """data: {"choices":[{"delta":{"content":"FREE_OK"}}]}""" + "\n\ndata: [DONE]\n\n"
                } else {
                    """data: {"choices":[{"delta":{"content":"PAID_OK"}}]}""" + "\n\ndata: [DONE]\n\n"
                }
                contentType = "text/event-stream; charset=utf-8"
            }
            val bytes = payload.toByteArray(StandardCharsets.UTF_8)
            ex.responseHeaders.set("Content-Type", contentType)
            ex.sendResponseHeaders(status, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
        val port = server.address.port
        val tempDir = Files.createTempDirectory("quota-skip-ctrl-test").toFile()

        try {
            val keys = (1..12).map { KeyConfig(id = "k$it", apiKey = if (it <= 9) "sk-dry-$it" else "sk-paid-ok-$it") }
            val provider = ProviderConfig(
                id = "legacy-agnes", name = "Agnes AI", protocol = ProtocolType.OPENAI,
                baseUrl = "http://127.0.0.1:$port/v1",
                keys = keys, models = listOf("paid", "free-flash"),
                proxyUrl = "", quotaSkipPerModel = true,
            )
            val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }
            File(tempDir, "gateway_config.json").writeText(
                json.encodeToString(GatewayConfig.serializer(), GatewayConfig(
                    providers = listOf(provider),
                    settings = AppSettings(maxRetries = 1, streamResumeEnabled = false),
                )),
                StandardCharsets.UTF_8,
            )
            File(tempDir, "server_config.json").writeText(
                """{"host":"127.0.0.1","port":18791,"accessToken":"tok","autoRouteEnabled":false,"maxUpstreamAttempts":2,"firstOutputTimeoutSec":15}""",
                StandardCharsets.UTF_8,
            )

            val controller = com.abzmdbzb.chat.server.ServerController(
                dataDir = tempDir.absolutePath, autoStart = false, headless = true,
            )
            try {
                assertEquals(12, controller.config.providers.single().keys.size)
                val paid = controller.chat(model = "paid", messages = listOf(ChatMessage(role = Role.USER, content = "hi")))
                assertTrue(paid.success, "paid chat via controller failed: ${paid.error}")
                assertTrue(paid.content.contains("PAID_OK"), paid.content)
                assertTrue(usedPaidTokens.size >= 9, "expected all 9 dry keys skipped, saw ${usedPaidTokens.size}")

                val free = controller.chat(model = "free-flash", messages = listOf(ChatMessage(role = Role.USER, content = "hi")))
                assertTrue(free.success, "free model failed after paid quota skips: ${free.error}")
                assertTrue(free.content.contains("FREE_OK"), free.content)

                val after = controller.config.providers.single()
                assertTrue(after.keys.all { it.enabled }, "no key may be disabled after quota skips")
                assertEquals(12, after.keys.size, "no key may be deleted after quota skips")
                assertNotNull(after.keys.first { it.apiKey == "sk-dry-1" })
            } finally {
                controller.shutdown()
            }
        } finally {
            server.stop(0)
            tempDir.deleteRecursively()
        }
    }
}
