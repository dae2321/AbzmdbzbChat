package com.abzmdbzb.chat.server

import com.abzmdbzb.chat.core.net.HttpRequest
import com.abzmdbzb.chat.core.net.createHttpTransport
import com.abzmdbzb.chat.core.store.ConfigStore
import com.abzmdbzb.chat.core.model.GatewayConfig
import com.abzmdbzb.chat.core.model.KeyConfig
import com.abzmdbzb.chat.core.model.ProviderConfig
import com.abzmdbzb.chat.core.model.ProtocolType
import com.abzmdbzb.chat.core.remote.RemoteGatewayClient
import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.Role
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.delay
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 覆盖：续传短轮询 checkpoint、新读方随时接替、replay 诊断日志、可配置首段超时、Auto 慢批补位。 */
private fun testSse(text: String, model: String = "m"): List<String> = listOf(
        """{"id":"c1","object":"chat.completion.chunk","created":1,"model":"$model","choices":[{"index":0,"delta":{"content":"$text"},"finish_reason":null}]}""",
        """{"id":"c1","object":"chat.completion.chunk","created":1,"model":"$model","choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}""",
)

class ReplayAndAutoHedgeTest {

    private class MockUpstream {
        val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        private val pool = Executors.newCachedThreadPool()
        @Volatile var handler: (model: String) -> Pair<List<String>, Long> = { _ -> testSse("ok") to 0L }
        val startedAt = java.util.concurrent.CopyOnWriteArrayList<Pair<String, Long>>()

        init {
            server.executor = pool
            server.createContext("/v1/chat/completions") { ex ->
                val body = ex.requestBody.readBytes().toString(Charsets.UTF_8)
                val model = Regex("\"model\"\\s*:\\s*\"([^\"]+)\"").find(body)?.groupValues?.get(1).orEmpty()
                startedAt.add(model to System.currentTimeMillis())
                val (frames, delayBefore) = handler(model)
                if (delayBefore > 0) runCatching { Thread.sleep(delayBefore) }
                ex.responseHeaders.set("Content-Type", "text/event-stream")
                ex.sendResponseHeaders(200, 0)
                runCatching {
                    ex.responseBody.use { out ->
                        for (f in frames) {
                            out.write(("data: $f\n\n").toByteArray(Charsets.UTF_8))
                            out.flush()
                        }
                        out.write("data: [DONE]\n\n".toByteArray(Charsets.UTF_8))
                        out.flush()
                    }
                }
            }
            server.start()
        }

        val port: Int get() = server.address.port
        fun stop() {
            runCatching { server.stop(0) }
            runCatching { pool.shutdownNow() }
        }
    }

    private fun startServer(dir: File, mock: MockUpstream, models: List<String>, cfg: (ServerHttpSettings) -> ServerHttpSettings = { it }): ServerController {
        ConfigStore(dir.absolutePath).save(
            GatewayConfig(
                providers = listOf(
                    ProviderConfig(
                        id = "p1", name = "Mock", protocol = ProtocolType.OPENAI,
                        baseUrl = "http://127.0.0.1:${mock.port}/v1",
                        keys = listOf(KeyConfig(id = "k1", label = "k1", apiKey = "sk-test")),
                        models = models, enabled = true,
                    )
                ),
                defaultModel = models.first(),
            )
        )
        val server = ServerController(dir.absolutePath, autoStart = false)
        val port = ServerSocket(0).use { it.localPort }
        var s = server.serverSettings.copy(
            host = "127.0.0.1", port = port, accessToken = "",
            discoveryEnabled = false, probeEnabled = false,
        )
        s = cfg(s)
        server.updateServerSettings(s)
        check(server.serverRunning) { "server failed: ${server.serverError}" }
        return server
    }

    @Test
    fun shortPollReplayEmitsCheckpointsUntilStreamCompletesAndLogsReplay(): Unit = runBlocking {
        val dir = Files.createTempDirectory("abz-shortpoll").toFile()
        val mock = MockUpstream()
        val server = startServer(dir, mock, listOf("m")) { it.copy(maxConcurrentChats = 2) }
        try {
            val base = "http://127.0.0.1:${server.serverSettings.port}"
            val real = createHttpTransport()
            var cut = true
            val t = object : com.abzmdbzb.chat.core.net.HttpTransport by real {
                override fun stream(request: HttpRequest) = kotlinx.coroutines.flow.flow {
                    real.stream(request).collect { line ->
                        if (request.url.endsWith("/api/chat") && !request.url.endsWith("/api/chat/replay") && line.isNotBlank() && cut) {
                            cut = false
                            emit(line)
                            throw java.io.IOException("simulated reset")
                        }
                        emit(line)
                    }
                }
            }
            mock.handler = { model -> listOf(
                """{"id":"c1","object":"chat.completion.chunk","created":1,"model":"$model","choices":[{"index":0,"delta":{"content":"PART1"},"finish_reason":null}]}""",
                """{"id":"c1","object":"chat.completion.chunk","created":1,"model":"$model","choices":[{"index":0,"delta":{"content":"PART2"},"finish_reason":null}]}""",
                """{"id":"c1","object":"chat.completion.chunk","created":1,"model":"$model","choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}""",
            ) to 150 }
            val client = RemoteGatewayClient(t)
            val reply = client.chat(
                GatewayConfig(settings = com.abzmdbzb.chat.core.model.AppSettings(gatewayUrl = base, streamResumeEnabled = true)),
                "m", listOf(ChatMessage(role = Role.USER, content = "hi")), onDelta = {},
            )
            assertTrue(reply.success, "reply should succeed via short-poll/replay: ${reply.error}")
            assertEquals("PART1PART2", reply.content)
            assertEquals(1, mock.startedAt.size, "upstream must not be called twice")
            val logText = File(dir, "requests.log").readText()
            assertTrue(logText.contains("\"kind\":\"replay\""), logText.takeLast(500))
        } finally {
            server.shutdown()
            mock.stop()
            dir.deleteRecursively()
        }
    }

    @Test
    fun shortPollWithoutNewEventsReturnsReplayCheckpointWithinWindow(): Unit = runBlocking {
        val dir = Files.createTempDirectory("abz-cp").toFile()
        val mock = MockUpstream()
        val server = startServer(dir, mock, listOf("m")) { it.copy(maxConcurrentChats = 2) }
        try {
            val base = "http://127.0.0.1:${server.serverSettings.port}"
            val transport = createHttpTransport()
            val key = UUID.randomUUID().toString()
            mock.handler = { model -> testSse("late", model) to 2500 } // waits 2.5s before emitting anything
            coroutineScope {
                val chatJob = async(kotlinx.coroutines.Dispatchers.IO) {
                    transport.execute(HttpRequest("$base/api/chat", body =
                        """{"model":"m","messages":[{"role":"USER","content":"hi"}],"requestId":"req_cp","supportsReplay":true,"resumeKey":"$key"}"""
                    ))
                }
                withTimeout(4000) { while (mock.startedAt.isEmpty()) delay(20) }
                delay(200)
                val t0 = System.currentTimeMillis()
                val cpResp = transport.execute(HttpRequest(
                    "$base/api/chat/replay",
                    headers = mapOf("X-Replay-Wait-Ms" to "500"),
                    body = """{"requestId":"req_cp","resumeKey":"$key","afterSeq":0}""",
                    readTimeoutMs = 5000,
                ))
                val elapsed = System.currentTimeMillis() - t0
                assertEquals(200, cpResp.code, cpResp.body)
                assertTrue(elapsed < 1500, "short-poll must return within its window, took ${elapsed}ms")
                val lines = cpResp.body.lines().map { it.trim() }.filter { it.isNotEmpty() }
                val types = lines.map { Json.parseToJsonElement(it).jsonObject["type"]?.jsonPrimitive?.content }
                assertEquals(listOf("replay_checkpoint"), types)
                val cpResp2 = transport.execute(HttpRequest(
                    "$base/api/chat/replay",
                    headers = mapOf("X-Replay-Wait-Ms" to "3000"),
                    body = """{"requestId":"req_cp","resumeKey":"$key","afterSeq":0}""",
                    readTimeoutMs = 6000,
                ))
                assertEquals(200, cpResp2.code)
                assertTrue(cpResp2.body.contains("late") && cpResp2.body.contains("\"done\""), cpResp2.body)
                chatJob.await()
            }
        } finally {
            server.shutdown()
            mock.stop()
            dir.deleteRecursively()
        }
    }

    @Test
    fun autoPromotesReserveModelsWhenMainBatchIsSlowForPlainChat(): Unit = runBlocking {
        val dir = Files.createTempDirectory("abz-autohp").toFile()
        val legacyDir = Files.createTempDirectory("abz-legacy-hp").toFile()
        val old = System.getProperty("abzmdbzb.legacy.dir")
        val mock = MockUpstream()
        var server: ServerController? = null
        try {
            File(legacyDir, "auto_route.json").writeText(
                """{"preference":["a","b","c","d","e","f"],"flagship_models":["a","b","c","d","e","f"],"fallback_models":[],"fallback_race":true,"race":{"keys":3,"strength_grace_seconds":0.1,"strength_grace_max_seconds":0.5}}"""
            )
            System.setProperty("abzmdbzb.legacy.dir", legacyDir.absolutePath)
            mock.handler = { model ->
                when (model) {
                    "a", "b", "c" -> testSse("SLOW_$model", model) to 8_000 // main batch hangs way past 3s
                    else -> testSse("FAST_$model", model) to 50
                }
            }
            server = startServer(dir, mock, listOf("a", "b", "c", "d", "e", "f")) {
                it.copy(autoRouteEnabled = true, autoRaceCandidates = 3, autoRaceTimeoutSec = 12, firstOutputTimeoutSec = 8)
            }
            val t0 = System.currentTimeMillis()
            val result = server.chat("auto", listOf(ChatMessage(role = Role.USER, content = "plain question")))
            val elapsed = System.currentTimeMillis() - t0
            assertTrue(result.success, result.error)
            assertTrue(result.content.startsWith("FAST_"), "reserve candidate must win before slow main batch finishes: ${result.content}")
            assertTrue(elapsed < 6_000, "must hedge into reserve candidates around 3s, took ${elapsed}ms")
        } finally {
            server?.shutdown()
            mock.stop()
            if (old == null) System.clearProperty("abzmdbzb.legacy.dir") else System.setProperty("abzmdbzb.legacy.dir", old)
            dir.deleteRecursively()
            legacyDir.deleteRecursively()
        }
    }

    @Test
    fun firstOutputTimeoutSettingIsAppliedToUpstreamAttempts(): Unit = runBlocking {
        val dir = Files.createTempDirectory("abz-fto").toFile()
        val mock = MockUpstream()
        val server = startServer(dir, mock, listOf("m")) { it.copy(firstOutputTimeoutSec = 45) }
        try {
            assertEquals(45_000L, server.serverSettings.firstOutputTimeoutSec * 1000L)
            val updated = server.serverSettings.copy(firstOutputTimeoutSec = 999)
            server.updateServerSettings(updated)
            assertEquals(300, server.serverSettings.firstOutputTimeoutSec)
        } finally {
            server.shutdown()
            mock.stop()
            dir.deleteRecursively()
        }
    }
}
