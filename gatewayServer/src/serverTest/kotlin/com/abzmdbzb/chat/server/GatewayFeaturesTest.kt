package com.abzmdbzb.chat.server

import com.abzmdbzb.chat.core.engine.ChatRequestContext
import com.abzmdbzb.chat.core.engine.UpstreamAttempts
import com.abzmdbzb.chat.core.engine.ChatResult
import com.abzmdbzb.chat.core.engine.GatewayEngine
import com.abzmdbzb.chat.core.model.GatewayConfig
import com.abzmdbzb.chat.core.model.KeyConfig
import com.abzmdbzb.chat.core.model.ProviderConfig
import com.abzmdbzb.chat.core.model.ProtocolType
import com.abzmdbzb.chat.core.net.HttpRequest
import com.abzmdbzb.chat.core.net.HttpResult
import com.abzmdbzb.chat.core.net.HttpTransport
import com.abzmdbzb.chat.core.net.createHttpTransport
import com.abzmdbzb.chat.core.protocol.ProtocolTranslator
import com.abzmdbzb.chat.core.remote.RemoteModelReasoning
import com.abzmdbzb.chat.core.store.ConfigStore
import com.abzmdbzb.chat.core.store.nowMillis
import com.abzmdbzb.chat.model.ChatAttachment
import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.Role
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.coroutines.runBlocking
import java.io.File
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.Executors
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private sealed interface MockReply {
    data class Sse(val frames: List<String>, val delayMs: Long = 0, val frameGapMs: Long = 0) : MockReply
    data class Text(val content: String) : MockReply
    data class Error(val code: Int, val message: String) : MockReply
}

private fun sseFrames(text: String, model: String = "mock-model"): List<String> = listOf(
    """{"id":"c1","object":"chat.completion.chunk","created":1,"model":"$model","choices":[{"index":0,"delta":{"role":"assistant","content":"$text"},"finish_reason":null}]}""",
    """{"id":"c1","object":"chat.completion.chunk","created":1,"model":"$model","choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}""",
)

private fun toolSseFrames(model: String = "tool-model"): List<String> = listOf(
    """{"id":"c1","object":"chat.completion.chunk","created":1,"model":"$model","choices":[{"index":0,"delta":{"role":"assistant","tool_calls":[{"index":0,"id":"call_1","type":"function","function":{"name":"get_weather","arguments":""}}]},"finish_reason":null}]}""",
    """{"id":"c1","object":"chat.completion.chunk","created":1,"model":"$model","choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"function":{"arguments":"{\"city\":\"Changsha\"}"}}]},"finish_reason":null}]}""",
    """{"id":"c1","object":"chat.completion.chunk","created":1,"model":"$model","choices":[{"index":0,"delta":{},"finish_reason":"tool_calls"}]}""",
)

private class MockUpstream {
    val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val pool = Executors.newCachedThreadPool()
    @Volatile var modelsBody: String = """{"object":"list","data":[{"id":"mock-model","object":"model"}]}"""
    val chatBodies = java.util.concurrent.CopyOnWriteArrayList<String>()
    @Volatile var chatHandler: (model: String, stream: Boolean) -> MockReply = { _, _ -> MockReply.Sse(sseFrames("mock reply")) }

    init {
        server.executor = pool
        server.createContext("/v1/models") { ex ->
            val body = modelsBody.toByteArray(Charsets.UTF_8)
            ex.responseHeaders.set("Content-Type", "application/json")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/v1/chat/completions") { ex ->
            val raw = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            chatBodies.add(raw)
            val model = Regex("\"model\"\\s*:\\s*\"([^\"]+)\"").find(raw)?.groupValues?.get(1).orEmpty()
            val stream = raw.contains("\"stream\":true")
            when (val reply = chatHandler(model, stream)) {
                is MockReply.Error -> {
                    val body = """{"error":{"message":"${reply.message.replace("\"", "\\\"")}"}}""".toByteArray(Charsets.UTF_8)
                    ex.responseHeaders.set("Content-Type", "application/json")
                    ex.sendResponseHeaders(reply.code, body.size.toLong())
                    ex.responseBody.use { it.write(body) }
                }
                is MockReply.Text -> {
                    val text = reply.content.replace("\"", "\\\"")
                    val body = """{"id":"n1","object":"chat.completion","created":1,"model":"$model","choices":[{"index":0,"message":{"role":"assistant","content":"$text"},"finish_reason":"stop"}]}""".toByteArray(Charsets.UTF_8)
                    ex.responseHeaders.set("Content-Type", "application/json")
                    ex.sendResponseHeaders(200, body.size.toLong())
                    ex.responseBody.use { it.write(body) }
                }
                is MockReply.Sse -> {
                    if (reply.delayMs > 0) runCatching { Thread.sleep(reply.delayMs) }
                    ex.responseHeaders.set("Content-Type", "text/event-stream")
                    ex.sendResponseHeaders(200, 0)
                    runCatching {
                        ex.responseBody.use { out ->
                            for (frame in reply.frames) {
                                out.write(("data: $frame\n\n").toByteArray(Charsets.UTF_8))
                                out.flush()
                                if (reply.frameGapMs > 0) Thread.sleep(reply.frameGapMs)
                            }
                            out.write("data: [DONE]\n\n".toByteArray(Charsets.UTF_8))
                            out.flush()
                        }
                    }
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

class GatewayFeaturesTest {
    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    @Test
    fun closingTheAttachedManagerDoesNotStopChatOrRunModelProbes() = runBlocking {
        val dir = Files.createTempDirectory("abz-management").toFile()
        val old = System.getProperty("abzmdbzb.legacy.dir")
        val mock = MockUpstream()
        var server: ServerController? = null
        try {
            File(dir, "auto_route.json").writeText("""{"preference":["mock-model"],"flagship_models":["mock-model"]}""")
            System.setProperty("abzmdbzb.legacy.dir", dir.absolutePath)
            tempConfig(dir, mock.port, listOf("mock-model"))
            server = startLocalServer(dir)
            val manager = GatewayManager(dir.absolutePath)
            val scene = androidx.compose.ui.ImageComposeScene(1100, 760) {
                com.abzmdbzb.chat.ui.theme.AppTheme(darkTheme = true) { GatewayManagerScreen(manager) }
            }
            try {
                repeat(24) {
                    scene.render(it * 50_000_000L).close()
                    delay(35)
                }
                scene.render(1_300_000_000L).use { frame ->
                    val output = File("build/reports/desktop-review").apply { mkdirs() }
                    File(output, "manager.png").writeBytes(requireNotNull(frame.encodeToData()).bytes)
                }
            } finally {
                scene.close()
            }
            assertTrue(manager.health().getOrThrow().ready)
            assertTrue(mock.chatBodies.isEmpty())
            val client = com.abzmdbzb.chat.core.remote.RemoteGatewayClient(createHttpTransport())
            val config = GatewayConfig(settings = com.abzmdbzb.chat.core.model.AppSettings(
                gatewayUrl = "http://127.0.0.1:${server.serverSettings.port}"))
            val result = client.chat(config, "mock-model", listOf(ChatMessage(role = Role.USER, content = "hi")), onDelta = {})
            assertTrue(result.success, result.error)
            assertEquals(1, mock.chatBodies.size)
            assertEquals("ok", manager.health().getOrThrow().modelStatus)
        } finally {
            server?.shutdown()
            mock.stop()
            if (old == null) System.clearProperty("abzmdbzb.legacy.dir") else System.setProperty("abzmdbzb.legacy.dir", old)
            dir.deleteRecursively()
        }
    }

    @Test
    fun serviceHasASingleWriterAndManagerSurvivesRestart() = runBlocking {
        val dir = Files.createTempDirectory("abz-service").toFile()
        val old = System.getProperty("abzmdbzb.legacy.dir")
        try {
            File(dir, "auto_route.json").writeText("""{"preference":["mock-model"]}""")
            System.setProperty("abzmdbzb.legacy.dir", dir.absolutePath)
            assertEquals("127.0.0.1", ServerController.readServerSettings(dir.absolutePath, true).host)
            val port = ServerSocket(0).use { it.localPort }
            File(dir, "server_config.json").writeText(
                """{"host":"127.0.0.1","port":$port,"accessToken":"local-test","probeEnabled":false,"discoveryEnabled":false}"""
            )
            val manager = GatewayManager(dir.absolutePath)
            repeat(2) {
                assertNotNull(GatewayInstance.open(dir.absolutePath, headless = true)).use { instance ->
                    assertTrue(instance.controller.serverRunning)
                    assertEquals(null, GatewayInstance.open(dir.absolutePath, headless = true))
                    assertEquals(null, GatewayInstance.open(dir.absolutePath, importing = true))
                    assertTrue(manager.health().getOrThrow().ok)
                    assertTrue(manager.autoRoute().getOrThrow().exists)
                    assertTrue(manager.models().getOrThrow().models.isEmpty())
                    assertTrue(manager.health().getOrThrow().ready)
                }
                assertTrue(manager.health().isFailure)
            }
            val file = File(dir, "server_config.json")
            file.writeText("""{"host":"192.0.2.1","accessToken":"local-test"}""")
            assertTrue(manager.health().isFailure)
        } finally {
            if (old == null) System.clearProperty("abzmdbzb.legacy.dir") else System.setProperty("abzmdbzb.legacy.dir", old)
            dir.deleteRecursively()
        }
    }

    @Test
    fun serviceRejectsDamagedSettingsWithoutFallingBackToPublicDefaults() {
        val dir = Files.createTempDirectory("abz-service-invalid").toFile()
        try {
            val settings = File(dir, "server_config.json")
            settings.writeText("""{"accessToken":"never-log-me","port":""")
            val failed = runCatching { ServerController(dir.absolutePath, autoStart = false) }
            failed.getOrNull()?.shutdown()
            assertTrue(failed.isFailure, "损坏的访问控制配置不能静默回退")
            assertTrue("never-log-me" !in failed.exceptionOrNull()?.message.orEmpty())
            assertTrue("never-log-me" in settings.readText())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun failedServerSettingsWriteLeavesTheOriginalListenerIntact() {
        val dir = Files.createTempDirectory("abz-settings-io").toFile()
        var server: ServerController? = null
        try {
            server = startLocalServer(dir)
            val initial = server.serverSettings
            val settings = File(dir, "server_config.json")
            assertTrue(settings.renameTo(File(dir, "previous.json")))
            assertTrue(settings.mkdir())
            server.updateServerSettings(initial.copy(accessToken = "new-token"))
            assertEquals(initial, server.serverSettings)
            assertTrue(server.serverRunning)
            assertTrue(!server.notice.isNullOrBlank())
        } finally {
            server?.shutdown()
            dir.deleteRecursively()
        }
    }

    @Test
    fun modelServiceDoesNotShipClientExecutionCode() {
        for (name in listOf("AppController", "ui.ChatScreenKt", "core.agent.AgentRuntime", "core.remote.DirectApiBackend",
            "core.tools.ToolRegistry", "core.tools.DesktopToolsKt", "core.plugin.PluginManager", "core.memory.SemanticIndex")) {
            val path = "com/abzmdbzb/chat/" + name.replace('.', '/') + ".class"
            assertTrue(javaClass.classLoader.getResource(path) == null, path)
        }
    }

    @Test
    fun nativeCatalogAndPinnedRequestsAgreeOnCapabilities() = runBlocking {
        val dir = Files.createTempDirectory("yunrun-catalog").toFile()
        val mock = MockUpstream()
        var server: ServerController? = null
        try {
            tempConfig(dir, mock.port, listOf("text-model", "vision-chat"))
            writeAutoRoute(dir, "text-model", "vision-chat")
            val now = nowMillis()
            ModelRegistryStore(dir.absolutePath).saveRegistry(listOf(
                ModelCapabilityRecord(modelId = "text-model", providerId = "p1", providerName = "MockUpstream",
                    vision = true, tools = false, learnedCaps = mapOf("vision" to false), learnedAt = now,
                    firstSeenAt = now, lastSeenAt = now),
                ModelCapabilityRecord(modelId = "vision-chat", providerId = "p1", providerName = "MockUpstream",
                    vision = true, tools = true, firstSeenAt = now, lastSeenAt = now),
            ))
            server = startLocalServer(dir, { it.copy(autoRouteEnabled = true) })
            val base = "http://127.0.0.1:${server.serverSettings.port}"
            val client = com.abzmdbzb.chat.core.remote.RemoteGatewayClient(createHttpTransport())
            val catalog = client.listModels(base, "").getOrThrow()
            assertTrue(catalog.serviceDefaults)
            assertEquals("text-model", catalog.defaultModel)
            val expired = ModelCapabilityRecord(modelId = "expired", vision = true,
                learnedCaps = mapOf("vision" to false), learnedAt = now - CapabilityLearner.LEARNED_TTL_MS - 1L)
            assertEquals(true, expired.capability("vision", now))
            assertEquals(null, expired.capability("tools", now))
            assertEquals(false, expired.copy(tools = false).capability("tools", now))
            assertEquals(false, catalog.models.single { it.id == "text-model" }.vision)
            assertEquals(true, catalog.models.single { it.id == "auto" }.vision)
            assertEquals(true, catalog.models.single { it.id == "auto" }.tools)
            val plain = ChatMessage(role = Role.USER, content = "one")
            val photo = plain.copy(attachments = listOf(ChatAttachment("a.png", kind = "image", imageBase64 = "YQ==")))
            val cfg = GatewayConfig(settings = com.abzmdbzb.chat.core.model.AppSettings(gatewayUrl = base))
            val rejected = client.chat(cfg, "text-model", listOf(photo))
            assertTrue(!rejected.success && rejected.attempts == 0)
            val spec = com.abzmdbzb.chat.core.protocol.ToolSpec("calculate", "", Json.parseToJsonElement("{}").jsonObject)
            assertTrue(!client.chat(cfg, "text-model", listOf(plain), tools = listOf(spec)).success)
            assertTrue(mock.chatBodies.isEmpty())
            assertTrue(client.chat(cfg, "auto", listOf(photo)).success)
            assertTrue(mock.chatBodies.single().contains("vision-chat"))
        } finally {
            server?.shutdown()
            mock.stop()
            dir.deleteRecursively()
        }
    }

    @Test
    fun serviceResolvesAgentDefaultsForTheActualAutoCandidate() = runBlocking {
        val dir = Files.createTempDirectory("yunrun-params").toFile()
        val mock = MockUpstream()
        var server: ServerController? = null
        try {
            tempConfig(dir, mock.port, listOf("agent-tool"))
            writeAutoRoute(dir, "agent-tool")
            val now = nowMillis()
            ModelRegistryStore(dir.absolutePath).saveRegistry(listOf(
                ModelCapabilityRecord(modelId = "agent-tool", providerId = "p1", providerName = "MockUpstream",
                    tools = true, contextLength = 8192, maxOutputTokens = 4096, firstSeenAt = now, lastSeenAt = now,
                    reasoningSpec = com.abzmdbzb.chat.core.remote.RemoteModelReasoning(
                        supported = true, style = "top_enum", field = "reasoning_effort", tiers = listOf("low", "medium", "high"))),
            ))
            server = startLocalServer(dir, { it.copy(autoRouteEnabled = true) })
            val history = listOf(ChatMessage(role = Role.USER, content = "test"))
            val spec = com.abzmdbzb.chat.core.protocol.ToolSpec("calculate", "", Json.parseToJsonElement("{}").jsonObject)
            for (model in listOf("agent-tool", "auto")) {
                val response = server.chat(model, history, tools = listOf(spec))
                assertTrue(response.success, response.error)
                val body = Json.parseToJsonElement(mock.chatBodies.last()).jsonObject
                assertEquals("0.2", body["temperature"]?.jsonPrimitive?.content)
                assertEquals("medium", body["reasoning_effort"]?.jsonPrimitive?.content)
                assertEquals("4096", body["max_tokens"]?.jsonPrimitive?.content)
                assertTrue(server.chat(model, history, temperature = 0.45f, tools = listOf(spec),
                    reasoningEffort = "high", maxTokens = 1024).success)
                val manual = Json.parseToJsonElement(mock.chatBodies.last()).jsonObject
                assertEquals("0.45", manual["temperature"]?.jsonPrimitive?.content)
                assertEquals("high", manual["reasoning_effort"]?.jsonPrimitive?.content)
                assertEquals("1024", manual["max_tokens"]?.jsonPrimitive?.content)
                val capped = server.chat(model, history, maxTokens = 12000)
                assertTrue(capped.success, capped.error)
                val plain = Json.parseToJsonElement(mock.chatBodies.last()).jsonObject
                assertEquals("0.7", plain["temperature"]?.jsonPrimitive?.content)
                assertEquals("4096", plain["max_tokens"]?.jsonPrimitive?.content)
                val tooLong = history.map { it.copy(content = "上下文".repeat(20000)) }
                val before = mock.chatBodies.size
                assertTrue(!server.chat(model, tooLong).success)
                assertEquals(before, mock.chatBodies.size)
            }
        } finally {
            server?.shutdown()
            mock.stop()
            dir.deleteRecursively()
        }
    }

    @Test
    fun nativeRoundTripDeliversToolImagesOnceWithoutPersistingPrivateData() = runBlocking {
        val dir = Files.createTempDirectory("abz-tool-images").toFile()
        val mock = MockUpstream()
        var server: ServerController? = null
        try {
            tempConfig(dir, mock.port, listOf("mock-model"))
            server = startLocalServer(dir)
            val base = "http://127.0.0.1:${server.serverSettings.port}"
            val client = com.abzmdbzb.chat.core.remote.RemoteGatewayClient(createHttpTransport())
            val config = GatewayConfig(settings = com.abzmdbzb.chat.core.model.AppSettings(gatewayUrl = base))
            val image = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+a+FgAAAAASUVORK5CYII="
            val history = listOf(
                ChatMessage(role = Role.USER, content = "synthetic"),
                ChatMessage(role = Role.ASSISTANT, toolCalls = listOf(com.abzmdbzb.chat.model.ToolCallItem("c1","screenshot","{}"))),
                ChatMessage(role = Role.TOOL, content = "local result", toolName = "screenshot", toolCallId = "c1", imagesBase64 = listOf(image)),
            )
            assertTrue(!Json.encodeToString(history).contains(image))
            val reply = client.chat(config, "mock-model", history, onDelta = {})
            assertTrue(reply.success, reply.error)
            assertEquals("mock reply", reply.content)
            assertEquals(1, mock.chatBodies.single().split(image).size - 1)
            assertTrue(!File(dir,"requests.log").readText().contains(image))
            mock.chatHandler = { model, _ -> MockReply.Sse(toolSseFrames(model)) }
            val spec = com.abzmdbzb.chat.core.protocol.ToolSpec("get_weather", "", Json.parseToJsonElement("""{"type":"object","required":["city"]}""").jsonObject)
            val called = client.chat(config, "mock-model", history.take(1), tools = listOf(spec), onDelta = {})
            assertTrue(called.success, called.error)
            assertEquals("get_weather", called.toolCalls.single().name)
            val bad = client.chat(config, "mock-model", history.take(1), tools = listOf(spec.copy(name = "other")), onDelta = {})
            assertTrue(!bad.success && bad.toolCalls.isEmpty())
        } finally {
            server?.shutdown()
            mock.stop()
            dir.deleteRecursively()
        }
    }

    @Test
    fun nativeSequencesReplayOnlyWithinTheOriginalRequestAndReadinessReportsRealOutcomes() = runBlocking {
        val dir = Files.createTempDirectory("abz-delivery").toFile()
        val mock = MockUpstream()
        var server: ServerController? = null
        try {
            tempConfig(dir, mock.port, listOf("mock-model"))
            server = startLocalServer(dir)
            val base = "http://127.0.0.1:${server.serverSettings.port}"
            val transport = createHttpTransport()
            val before = transport.execute(HttpRequest("$base/api/health", "GET"))
            assertTrue(before.body.contains("\"modelStatus\":\"unknown\""), before.body)
            assertTrue(mock.chatBodies.isEmpty())
            val body = """{"model":"mock-model","messages":[{"role":"USER","content":"never-log-me"}],"requestId":"req_demo","runId":"run_demo","stepId":"step_1","supportsReplay":true}"""
            val response = transport.execute(HttpRequest("$base/api/chat", body = body))
            val lines = response.body.lines().filter { it.isNotBlank() }
            val events = lines.map { Json.parseToJsonElement(it).jsonObject }
            assertTrue(events.size >= 2)
            assertEquals((1..events.size).toList(), events.map { it["seq"]!!.jsonPrimitive.content.toInt() })
            assertEquals(1, events.count { it["type"]!!.jsonPrimitive.content == "done" })
            assertTrue(events.all { it["requestId"]?.jsonPrimitive?.content == "req_demo" })
            assertTrue(events.first()["attemptId"]!!.jsonPrimitive.content.isNotBlank())
            val key = events.first()["resumeKey"]!!.jsonPrimitive.content
            suspend fun replay(id: String, token: String) = transport.execute(HttpRequest(
                "$base/api/chat/replay", body = """{"requestId":"$id","resumeKey":"$token","afterSeq":1}""",
            ))
            assertEquals(410, replay("req_other", key).code)
            assertEquals(410, replay("req_demo", "other").code)
            assertEquals(0, server.engine.scheduler.overview(emptyList()).totalResumes)
            val replay = replay("req_demo", key)
            assertEquals(200, replay.code)
            assertEquals(1, server.engine.scheduler.overview(emptyList()).totalResumes)
            assertEquals(lines.drop(1), replay.body.lines().filter { it.isNotBlank() })
            assertEquals(409, transport.execute(HttpRequest("$base/api/chat", body = body)).code)
            val changedKey = body.dropLast(1) + ""","resumeKey":"${java.util.UUID.randomUUID()}"}"""
            assertEquals(409, transport.execute(HttpRequest("$base/api/chat", body = changedKey)).code)
            val withoutReplay = body.replace("supportsReplay\":true", "supportsReplay\":false")
            assertTrue(body != withoutReplay)
            assertEquals(409, transport.execute(HttpRequest("$base/api/chat", body = withoutReplay)).code)
            assertEquals(1, mock.chatBodies.size)
            val health = transport.execute(HttpRequest("$base/api/health", "GET"))
            assertTrue(health.body.contains("\"ready\":true"))
            assertTrue(health.body.contains("\"modelStatus\":\"ok\""))
            val trace = File(dir, "requests.log").readText()
            assertTrue("req_demo" in trace && "step_1" in trace && "run_demo" in trace, trace)
            assertTrue("never-log-me" !in trace && "sk-test" !in trace && key !in trace && "mock reply" !in trace)
        } finally {
            server?.shutdown()
            mock.stop()
            dir.deleteRecursively()
        }
    }

    @Test
    fun streamAdmissionPrecedesHeadersAndHealthStaysResponsive() = runBlocking {
        val dir = Files.createTempDirectory("abz-capacity").toFile()
        val mock = MockUpstream()
        var server: ServerController? = null
        try {
            tempConfig(dir, mock.port, listOf("mock-model"))
            mock.chatHandler = { model, _ -> MockReply.Sse(sseFrames("ok", model), 1800L) }
            server = startLocalServer(dir)
            val base = "http://127.0.0.1:${server.serverSettings.port}"
            val transport = createHttpTransport()
            val body = """{"model":"mock-model","messages":[{"role":"USER","content":"hi"}]}"""
            val accepted = List(4) { async { transport.execute(HttpRequest("$base/api/chat", body = body)) } }
            withTimeout(5000) { while (mock.chatBodies.size < 4) delay(10) }
            val overloaded = transport.execute(HttpRequest("$base/api/chat", body = body))
            assertEquals(429, overloaded.code)
            assertTrue(!overloaded.body.contains("\"type\":\"delta\""))
            val health = transport.execute(HttpRequest("$base/api/health", "GET"))
            assertTrue(health.body.contains("\"ready\":false"), health.body)
            assertEquals(4, mock.chatBodies.size)
            for (result in accepted) assertTrue(result.await().body.contains("\"success\":true"))
            val after = transport.execute(HttpRequest("$base/api/health", "GET"))
            assertTrue(after.body.contains("\"ready\":true"), after.body)
            val tooLarge = transport.execute(HttpRequest("$base/api/chat", body = "x".repeat(8 * 1024 * 1024 + 1)))
            assertEquals(413, tooLarge.code)
        } finally {
            server?.shutdown()
            mock.stop()
            dir.deleteRecursively()
        }
    }

    @Test
    fun agentPrefersPreviousEligibleModelAndSharesRetryBudgetWithFallback() = runBlocking {
        val dir = Files.createTempDirectory("abz-affinity").toFile()
        val old = System.getProperty("abzmdbzb.legacy.dir")
        val mock = MockUpstream()
        var server: ServerController? = null
        try {
            File(dir, "auto_route.json").writeText(
                """{"preference":["a","b","c"],"flagship_models":["a"],"fallback_models":["b","c"],"race":{"keys":1}}"""
            )
            System.setProperty("abzmdbzb.legacy.dir", dir.absolutePath)
            tempConfig(dir, mock.port, listOf("a","b","c"))
            server = startLocalServer(dir, { it.copy(autoRaceCandidates = 1, maxUpstreamAttempts = 1) })
            val inputs = listOf(ChatMessage(role = Role.USER, content = "hello"))
            val tools = listOf(com.abzmdbzb.chat.core.protocol.ToolSpec("lookup", "", Json.parseToJsonElement("{}").jsonObject))
            val pinned = server.chat("auto", inputs, tools = tools, preferredModel = "b")
            assertTrue(pinned.success)
            assertEquals("b", pinned.model)
            assertEquals(1, mock.chatBodies.size)
            mock.chatHandler = { _, _ -> MockReply.Error(503, "busy") }
            val result = server.chat("auto", inputs, tools = tools)
            assertTrue(!result.success)
            assertEquals(1, result.attempts)
            assertEquals(2, mock.chatBodies.size)
        } finally {
            server?.shutdown()
            mock.stop()
            if (old == null) System.clearProperty("abzmdbzb.legacy.dir") else System.setProperty("abzmdbzb.legacy.dir", old)
            dir.deleteRecursively()
        }
    }


    @Test
    fun autoHedgesOnlySlowToolStepsAndKeepsThePreviousModelInGrace() = runBlocking {
        val dir = Files.createTempDirectory("abz-auto-step").toFile()
        val old = System.getProperty("abzmdbzb.legacy.dir")
        val mock = MockUpstream()
        var server: ServerController? = null
        try {
            File(dir, "auto_route.json").writeText(
                """{"preference":["a","b","c"],"flagship_models":["*"],"race":{"keys":3,"hedge_seconds":0.25,"strength_grace_seconds":0.2,"strength_grace_max_seconds":0.5}}"""
            )
            System.setProperty("abzmdbzb.legacy.dir", dir.absolutePath)
            tempConfig(dir, mock.port, listOf("a", "b", "c"))
            server = startLocalServer(dir, { it.copy(autoRaceCandidates = 3, maxUpstreamAttempts = 2) })
            val tools = listOf(com.abzmdbzb.chat.core.protocol.ToolSpec("lookup", "", Json.parseToJsonElement("{}").jsonObject))
            val inputs = listOf(ChatMessage(role = Role.USER, content = "test"))
            suspend fun step(wait: Long, expected: String, attempts: Int) {
                mock.chatBodies.clear()
                val starts = java.util.concurrent.ConcurrentHashMap<String, Long>()
                mock.chatHandler = { model, _ ->
                    starts[model] = nowMillis()
                    MockReply.Sse(sseFrames(model, model), if (model == "b") wait else 25)
                }
                val parts = StringBuilder()
                val start = nowMillis()
                val result = server.chat("auto", inputs, tools = tools, preferredModel = "b", onDelta = { parts.append(it.content) })
                val elapsed = nowMillis() - start
                assertTrue(result.success, result.error)
                assertEquals(expected, result.model)
                assertEquals(expected, parts.toString())
                assertEquals(attempts, result.attempts)
                assertEquals(attempts, mock.chatBodies.size)
                if (attempts == 2) assertTrue(starts.getValue("a") - starts.getValue("b") >= 160)
                assertTrue(elapsed < 1600, "step took $elapsed ms")
            }
            step(10, "b", 1)
            step(440, "b", 2)
            step(2500, "a", 2)
        } finally {
            server?.shutdown()
            mock.stop()
            if (old == null) System.clearProperty("abzmdbzb.legacy.dir") else System.setProperty("abzmdbzb.legacy.dir", old)
            dir.deleteRecursively()
        }
    }

    @Test
    fun autoQualityGraceDoesNotHoldReadyOutputForSeveralSeconds() = runBlocking {
        val dir = Files.createTempDirectory("abz-auto-latency").toFile()
        val old = System.getProperty("abzmdbzb.legacy.dir")
        val mock = MockUpstream()
        var server: ServerController? = null
        try {
            File(dir, "auto_route.json").writeText(
                """{"preference":["a","b","c"],"flagship_models":["*"],"race":{"keys":3,"strength_grace_seconds":0.2,"strength_grace_max_seconds":1,"quality_grace":true,"quality_grace_cap_seconds":8,"quality_wait_ceiling_seconds":10}}"""
            )
            System.setProperty("abzmdbzb.legacy.dir", dir.absolutePath)
            mock.chatHandler = { m, _ -> MockReply.Sse(sseFrames(m, m), if (m == "c") 25 else 2600) }
            tempConfig(dir, mock.port, listOf("a", "b", "c"))
            server = startLocalServer(dir, { it.copy(autoRaceCandidates = 3) })
            server.engine.scheduler.recordTtfb("p1", "k1", "a", 6.0)
            val start = nowMillis()
            val result = server.chat("auto", listOf(ChatMessage(role = Role.USER, content = "test")))
            val elapsed = nowMillis() - start
            assertTrue(result.success, result.error)
            assertEquals("c", result.model)
            assertTrue(elapsed in 200..1750, "grace took $elapsed ms")
        } finally {
            server?.shutdown()
            mock.stop()
            if (old == null) System.clearProperty("abzmdbzb.legacy.dir") else System.setProperty("abzmdbzb.legacy.dir", old)
            dir.deleteRecursively()
        }
    }

    @Test
    fun liveReplayReattachesBeforeFirstTokenWithTheOnlyChatSlotBusy() = runBlocking {
        val dir = Files.createTempDirectory("abz-live-replay").toFile()
        val mock = MockUpstream()
        var server: ServerController? = null
        try {
            tempConfig(dir, mock.port, listOf("mock-model"))
            server = startLocalServer(dir, { it.copy(maxConcurrentChats = 1, requestTimeoutSec = 15) })
            mock.chatHandler = { model, _ -> MockReply.Sse(sseFrames("once", model), 3300) }
            val port = server.serverSettings.port
            val base = "http://127.0.0.1:$port"
            val transport = createHttpTransport()
            val key = java.util.UUID.randomUUID().toString()
            val body = """{"model":"mock-model","messages":[{"role":"USER","content":"test"}],"requestId":"req_rebind","supportsReplay":true,"resumeKey":"$key"}"""
            java.net.Socket("127.0.0.1", port).use { socket ->
                socket.setSoLinger(true, 0)
                socket.getOutputStream().write(
                    ("POST /api/chat HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: ${body.length}\r\n\r\n$body").toByteArray()
                )
                withTimeout(4000) { while (mock.chatBodies.isEmpty()) delay(20) }
            }
            suspend fun replay(token: String, after: Int) = transport.execute(HttpRequest(
                "$base/api/chat/replay", body = """{"requestId":"req_rebind","resumeKey":"$token","afterSeq":$after}""", readTimeoutMs = 6000,
            ))
            delay(2250)
            assertEquals(410, replay(java.util.UUID.randomUUID().toString(), 0).code)
            assertEquals(410, replay(key, 10).code)
            val resumed = replay(key, 0)
            assertEquals(200, resumed.code)
            val lines = resumed.body.lines().filter { it.isNotBlank() }
            val events = lines.map { Json.parseToJsonElement(it).jsonObject }
            assertTrue(events.size >= 2)
            assertEquals((1..events.size).toList(), events.map { it["seq"]!!.jsonPrimitive.content.toInt() })
            assertEquals("once", events.first()["content"]!!.jsonPrimitive.content)
            assertEquals("done", events.last()["type"]!!.jsonPrimitive.content)
            assertEquals("true", events.last()["success"]!!.jsonPrimitive.content)
            assertEquals(1, server.engine.scheduler.overview(emptyList()).totalResumes)
            assertEquals(lines, replay(key, 0).body.lines().filter { it.isNotBlank() })
            assertEquals(2, server.engine.scheduler.overview(emptyList()).totalResumes)
            assertEquals(1, mock.chatBodies.size)
        } finally {
            server?.shutdown()
            mock.stop()
            dir.deleteRecursively()
        }
    }


    @Test
    fun remoteClientRecoversTheLiveTailWithoutDuplicatingTheFirstDelta() = runBlocking {
        verifyLiveTail(1)
    }

    @Test
    fun movingForwardAllowsASecondReattachBeforeTheOldSocketTimesOut() = runBlocking {
        verifyLiveTail(2)
    }

    private suspend fun verifyLiveTail(resets: Int) {
        val dir = Files.createTempDirectory("abz-replay-prefix").toFile()
        val mock = MockUpstream()
        var server: ServerController? = null
        try {
            tempConfig(dir, mock.port, listOf("mock-model"))
            server = startLocalServer(dir, { it.copy(maxConcurrentChats = 1) })
            val base = "http://127.0.0.1:${server.serverSettings.port}"
            val real = createHttpTransport()
            val sent = mutableListOf<HttpRequest>()
            val transport = object : HttpTransport by real {
                override fun stream(request: HttpRequest) = flow {
                    sent += request
                    real.stream(request).collect { line ->
                        emit(line)
                        if (sent.size <= resets && line.isNotBlank()) throw java.io.IOException("stream was reset: INTERNAL_ERROR")
                    }
                }
            }
            mock.chatHandler = { model, _ ->
                val frames = sseFrames("one", model)
                val middle = if (resets > 1) sseFrames("middle", model).take(1) else emptyList()
                MockReply.Sse(listOf(frames.first()) + middle + sseFrames("two", model), frameGapMs = 350)
            }
            val client = com.abzmdbzb.chat.core.remote.RemoteGatewayClient(transport)
            val config = GatewayConfig(settings = com.abzmdbzb.chat.core.model.AppSettings(gatewayUrl = base))
            val deltas = mutableListOf<String>()
            val reply = client.chat(config, "mock-model", listOf(ChatMessage(role = Role.USER, content = "synthetic")), onDelta = {
                if (it.content.isNotEmpty()) deltas += it.content
            })
            assertTrue(reply.success, reply.error)
            val expected = if (resets > 1) listOf("one", "middle", "two") else listOf("one", "two")
            assertEquals(expected.joinToString(""), reply.content)
            assertEquals(expected, deltas)
            assertEquals(resets, reply.resumes)
            assertEquals(resets + 1, sent.size)
            assertTrue(sent.last().url.endsWith("/api/chat/replay"))
            sent.drop(1).forEachIndexed { index, call ->
                assertTrue(call.url.endsWith("/api/chat/replay"))
                assertTrue(call.body!!.contains("\"afterSeq\":${index + 1}"))
                assertTrue(!call.body!!.contains("messages"))
            }
            assertTrue(!sent.last().body!!.contains("synthetic"))
            assertEquals(1, mock.chatBodies.size)
            val key = Json.parseToJsonElement(sent.first().body!!).jsonObject["resumeKey"]!!.jsonPrimitive.content
            assertTrue(!File(dir, "requests.log").readText().contains(key))
            assertTrue(!mock.chatBodies.single().contains(key))
        } finally {
            server?.shutdown()
            mock.stop()
            dir.deleteRecursively()
        }
    }

    @Test
    fun disconnectedNativeClientReleasesTheSingleChatSlotWhileWaitingForFirstToken() = runBlocking {
        val dir = Files.createTempDirectory("abz-disconnect").toFile()
        val mock = MockUpstream()
        var server: ServerController? = null
        try {
            tempConfig(dir, mock.port, listOf("mock-model"))
            server = startLocalServer(dir, { it.copy(maxConcurrentChats = 1, requestTimeoutSec = 20) })
            mock.chatHandler = { model, _ -> MockReply.Sse(sseFrames("too late", model), 12_000) }
            val port = server.serverSettings.port
            val base = "http://127.0.0.1:$port"
            val transport = createHttpTransport()
            val body = """{"model":"mock-model","messages":[{"role":"USER","content":"hi"}]}"""
            java.net.Socket("127.0.0.1", port).use { socket ->
                socket.setSoLinger(true, 0)
                socket.getOutputStream().write(
                    ("POST /api/chat HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: ${body.length}\r\n\r\n$body").toByteArray()
                )
                withTimeout(4000) { while (mock.chatBodies.isEmpty()) delay(20) }
            }
            withTimeout(6500) {
                while (true) {
                    val status = transport.execute(HttpRequest("$base/api/health", "GET"))
                    if (status.body.contains("\"activeChats\":0")) {
                        assertTrue(status.body.contains("\"recentCancellations\":1"), status.body)
                        assertTrue(status.body.contains("\"recentFailures\":0"))
                        break
                    }
                    delay(100)
                }
            }
            mock.chatHandler = { model, _ -> MockReply.Sse(sseFrames("free", model)) }
            val next = transport.execute(HttpRequest("$base/api/chat", body = body))
            assertTrue(next.body.contains("free"), next.body)
            assertEquals(2, mock.chatBodies.size)
        } finally {
            server?.shutdown()
            mock.stop()
            dir.deleteRecursively()
        }
    }

    private suspend fun singleModelRun(
        sent: MutableList<String>,
        count: Int = 2,
        race: Boolean = false,
        first: suspend FlowCollector<String>.() -> Unit,
    ): ChatResult {
        val provider = ProviderConfig(
            baseUrl = "https://example.test", models = listOf("m"),
            keys = List(count) { KeyConfig(id = "k$it", apiKey = "test-$it") },
        )
        val engine = GatewayEngine(object : HttpTransport {
            override fun stream(request: HttpRequest) = flow<String> {
                sent += request.headers.getValue("Authorization")
                if (sent.size == 1) first()
                else sseFrames("second", "m").forEach { emit("data: $it") }
            }
            override suspend fun execute(request: HttpRequest): HttpResult = error("unexpected request")
        })
        val config = GatewayConfig(providers = listOf(provider))
        val messages = listOf(ChatMessage(role = Role.USER, content = "test"))
        return withContext(ChatRequestContext("single") + UpstreamAttempts(firstOutputTimeoutMs = 30_000L)) {
            if (race) engine.chatCancelNeutral(config, "m", messages, "", null, emptyList()) {}
            else engine.chatWithDirective(config, "m", messages, "", null, emptyList()) {}
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun firstOutputDeadlineIgnoresKeepAlivesAndChangesOnlyTheKey() = runTest {
        val sent = mutableListOf<String>()
        var cancelled = false
        val r = singleModelRun(sent) {
            try {
                repeat(3) {
                    delay(9_000)
                    emit(": ping")
                    emit("""data: {"choices":[{"delta":{"role":"assistant","content":""}}]}""")
                    emit("""data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"placeholder"}]}}]}""")
                }
                delay(4_000)
                sseFrames("late", "m").forEach { emit("data: $it") }
            } finally { cancelled = true }
        }
        assertEquals(30_000L, testScheduler.currentTime)
        assertTrue(cancelled)
        assertEquals(2, sent.distinct().size)
        assertEquals(2, r.attempts)
        assertEquals("a2", r.attemptId)
        assertEquals("m", r.model)
        assertTrue(r.success, r.error)
        assertEquals("second", r.content)
    }

    @Test
    fun firstOutputDeadlineDoesNotCutOffLongTextReasoningOrToolArguments() = runTest {
        val thinking = """{"choices":[{"delta":{"reasoning_content":"thinking"}}]}"""
        for (frames in listOf(sseFrames("long"), listOf(thinking) + sseFrames("long"), toolSseFrames())) {
            val sent = mutableListOf<String>()
            val r = singleModelRun(sent) {
                delay(29_999)
                emit("data: ${frames.first()}")
                delay(35_000)
                frames.drop(1).forEach { emit("data: $it") }
            }
            assertTrue(r.success, r.error)
            assertEquals(1, sent.size)
            if (frames.first() == thinking) assertEquals("thinking", r.reasoning)
            if (frames.size == 3 && frames.first() != thinking) assertEquals("call_1", r.toolCalls.single().id)
            else assertEquals("long", r.content)
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun firstOutputDeadlineReportsExhaustionAndPreservesOuterCancellation() = runTest {
        val sent = mutableListOf<String>()
        val r = singleModelRun(sent, count = 1) { delay(90_000) }
        assertTrue(!r.success && r.error.orEmpty().contains("首段"), r.toString())
        assertEquals(30_000L, testScheduler.currentTime)
        assertEquals(1, sent.size)
        val cancelled = mutableListOf<String>()
        val interrupted = async { singleModelRun(cancelled) { delay(90_000) } }
        delay(4_000)
        interrupted.cancel()
        interrupted.join()
        assertTrue(interrupted.isCancelled)
        assertEquals(1, cancelled.size)
    }

    @Test
    fun firstOutputDeadlineLeavesMultiModelRaceTimingAlone() = runTest {
        val sent = mutableListOf<String>()
        val r = singleModelRun(sent, race = true) {
            delay(35_000)
            sseFrames("race").forEach { emit("data: $it") }
        }
        assertTrue(r.success, r.error)
        assertEquals("race", r.content)
        assertEquals(1, sent.size)
    }

    @Test
    fun serverDeadlineReleasesCapacityAndDoesNotPunishTheProviderForCancellation() = runBlocking {
        val dir = Files.createTempDirectory("abz-deadline").toFile()
        val mock = MockUpstream()
        var server: ServerController? = null
        try {
            tempConfig(dir, mock.port, listOf("mock-model"))
            server = startLocalServer(dir, { it.copy(maxConcurrentChats = 1, requestTimeoutSec = 1) })
            mock.chatHandler = { model, _ -> MockReply.Sse(sseFrames("late", model), 5000) }
            val base = "http://127.0.0.1:${server.serverSettings.port}"
            val transport = createHttpTransport()
            val body = """{"model":"mock-model","messages":[{"role":"USER","content":"hi"}]}"""
            val response = withTimeout(3500) { transport.execute(HttpRequest("$base/api/chat", body = body)) }
            assertTrue(response.body.contains("超过总时限"), response.body)
            assertTrue(response.body.contains("\"success\":false"))
            mock.chatHandler = { model, _ -> MockReply.Sse(sseFrames("on time", model)) }
            val result = transport.execute(HttpRequest("$base/api/chat", body = body))
            assertTrue(result.body.contains("on time"), result.body)
            val health = transport.execute(HttpRequest("$base/api/health", "GET"))
            assertTrue(health.body.contains("\"recentFailures\":1"), health.body)
            assertTrue(health.body.contains("\"activeChats\":0"))
        } finally {
            server?.shutdown()
            mock.stop()
            dir.deleteRecursively()
        }
    }

    @Test
    fun autoRouteCannotAppendFallbackAfterDeliveringPartialText() = runBlocking {
        val dir = Files.createTempDirectory("abz-route-prefix").toFile()
        val old = System.getProperty("abzmdbzb.legacy.dir")
        val mock = MockUpstream()
        var server: ServerController? = null
        try {
            File(dir, "auto_route.json").writeText(
                """{"preference":["a","b"],"flagship_models":["a"],"fallback_models":["b"],"race":{"keys":1}}"""
            )
            System.setProperty("abzmdbzb.legacy.dir", dir.absolutePath)
            mock.chatHandler = { model, _ ->
                if (model == "a") MockReply.Sse(listOf(sseFrames("partial", model).first(), """{"error":{"message":"interrupted"}}"""))
                else MockReply.Sse(sseFrames("replacement", model))
            }
            tempConfig(dir, mock.port, listOf("a", "b"))
            server = startLocalServer(dir, { it.copy(autoRaceCandidates = 1) })
            val seen = StringBuilder()
            val result = server.chat("auto", listOf(ChatMessage(role = Role.USER, content = "hi"))) {
                seen.append(it.content)
            }
            assertEquals("partial", seen.toString())
            assertEquals("partial", result.content)
            assertTrue(!result.success)
            assertEquals(1, mock.chatBodies.size)
        } finally {
            server?.shutdown()
            mock.stop()
            if (old == null) System.clearProperty("abzmdbzb.legacy.dir") else System.setProperty("abzmdbzb.legacy.dir", old)
            dir.deleteRecursively()
        }
    }

    private fun tempConfig(dir: File, port: Int, models: List<String>) {
        ConfigStore(dir.absolutePath).save(
            GatewayConfig(
                providers = listOf(
                    ProviderConfig(
                        id = "p1",
                        name = "MockUpstream",
                        protocol = ProtocolType.OPENAI,
                        baseUrl = "http://127.0.0.1:$port/v1",
                        keys = listOf(KeyConfig(id = "k1", label = "mock", apiKey = "sk-test")),
                        models = models,
                        enabled = true,
                    )
                ),
                defaultModel = models.firstOrNull().orEmpty(),
            )
        )
    }

    /** 测试用：写入明确的 auto_route.json（服务端已不内置默认路由表），并让旧网关桥接读取该目录。 */
    private fun writeAutoRoute(dir: File, vararg models: String) {
        val list = models.joinToString(",") { "\"$it\"" }
        File(dir, "auto_route.json").writeText(
            """{"preference":[$list],"flagship_models":[$list],"fallback_models":[],"race":{"keys":6}}"""
        )
        System.setProperty("abzmdbzb.legacy.dir", dir.absolutePath)
    }

    private fun startLocalServer(dir: File, vararg configure: (ServerHttpSettings) -> ServerHttpSettings): ServerController {
        val port = ServerSocket(0).use { it.localPort }
        val server = ServerController(dir.absolutePath, autoStart = false)
        var s = server.serverSettings
        s = s.copy(host = "127.0.0.1", port = port, accessToken = "")
        configure.forEach { s = it(s) }
        server.updateServerSettings(s)
        assertTrue(server.serverRunning, "服务端应成功监听：${server.serverError}")
        return server
    }

    @Test
    fun discoveryAddsNewModelsWithMetadataAndNotification() = runBlocking {
        val dir = Files.createTempDirectory("abz-discovery-test").toFile()
        val mock = MockUpstream()
        var server: ServerController? = null
        try {
            mock.modelsBody = """{"object":"list","data":[
                {"id":"mock-model","object":"model"},
                {"id":"new-model","object":"model","context_length":131072,"max_output_tokens":8192,"supports_tools":true,"supports_vision":true}
            ]}"""
            tempConfig(dir, mock.port, listOf("mock-model"))
            server = startLocalServer(dir)
            val summary = server.runAutomationTask("discovery")
            assertTrue(summary.contains("新增 1"), "摘要应提示新增模型：$summary")
            val models = server.config.providers.first().models
            assertTrue("new-model" in models, "新模型应写入渠道模型列表：$models")
            val rec = server.automation.modelsSnapshot().firstOrNull { it.modelId == "new-model" }
            assertNotNull(rec)
            assertEquals("active", rec.status)
            assertEquals(131072, rec.contextLength)
            assertEquals(8192, rec.maxOutputTokens)
            assertEquals(true, rec.tools)
            assertEquals(true, rec.vision)
            assertTrue(server.automation.notifications.any { it.title.contains("发现新模型") }, "应生成新模型站内通知")
            assertTrue(File(dir, "model_registry.json").isFile, "模型注册表应落盘")
            assertTrue(File(dir, "automation_notifications.json").isFile, "通知应落盘")
        } finally {
            server?.shutdown()
            mock.stop()
            dir.deleteRecursively()
        }
    }

    @Test
    fun discoveryNormalizesProviderStripPrefix() = runBlocking {
        val dir = Files.createTempDirectory("abz-prefix-test").toFile()
        val mock = MockUpstream()
        var server: ServerController? = null
        try {
            mock.modelsBody = """{"object":"list","data":[{"id":"existing-model","object":"model"},{"id":"brand-new-model","object":"model"}]}"""
            ConfigStore(dir.absolutePath).save(
                GatewayConfig(
                    providers = listOf(
                        ProviderConfig(
                            id = "legacy-amd",
                            name = "AMD Radeon",
                            protocol = ProtocolType.OPENAI,
                            baseUrl = "http://127.0.0.1:${mock.port}/v1",
                            keys = listOf(KeyConfig(id = "k1", label = "mock", apiKey = "sk-test")),
                            models = listOf("amd/existing-model"),
                            enabled = true,
                            upstreamModelStripPrefix = "amd/",
                        )
                    ),
                    defaultModel = "amd/existing-model",
                )
            )
            server = startLocalServer(dir)
            server.runAutomationTask("discovery")
            val models = server.config.providers.first().models
            assertTrue("amd/brand-new-model" in models, "发现的新模型应补上 stripPrefix：$models")
            assertTrue("brand-new-model" !in models, "不应写入未加前缀的重复模型：$models")
            assertTrue("amd/existing-model" in models)
        } finally {
            server?.shutdown()
            mock.stop()
            dir.deleteRecursively()
        }
    }

    @Test
    fun probeRemovesMissingModelAfterThresholdAndRecovers() = runBlocking {
        val dir = Files.createTempDirectory("abz-probe-test").toFile()
        val mock = MockUpstream()
        var server: ServerController? = null
        try {
            val newModelAvailable = java.util.concurrent.atomic.AtomicBoolean(false)
            mock.chatHandler = { model, stream ->
                when {
                    model == "new-model" && !newModelAvailable.get() -> MockReply.Error(404, "model not found: new-model")
                    stream -> MockReply.Sse(sseFrames("pong", model))
                    else -> MockReply.Text("pong")
                }
            }
            tempConfig(dir, mock.port, listOf("mock-model", "new-model"))
            server = startLocalServer(dir, { it.copy(probeMissThreshold = 2, probeConcurrency = 2, probeTimeoutSec = 10) })

            server.runAutomationTask("probe")
            var rec = server.automation.modelsSnapshot().first { it.modelId == "new-model" }
            assertEquals("active", rec.status, "首次 404 未达阈值不应下线")
            assertEquals(1, rec.consecutiveMisses)
            assertTrue("new-model" in server.config.providers.first().models)

            server.runAutomationTask("probe")
            rec = server.automation.modelsSnapshot().first { it.modelId == "new-model" }
            assertEquals("removed", rec.status, "连续 2 次 404 应下线")
            assertTrue("new-model" !in server.config.providers.first().models, "下线模型应从可用模型列表移除")
            assertTrue(server.automation.notifications.any { it.title.contains("模型下线") }, "应生成下线通知")

            newModelAvailable.set(true)
            server.runAutomationTask("probe")
            rec = server.automation.modelsSnapshot().first { it.modelId == "new-model" }
            assertEquals("active", rec.status, "探针恢复后应重新上线")
            assertEquals(0, rec.consecutiveMisses)
            assertTrue("new-model" in server.config.providers.first().models, "恢复模型应重新加入列表")
            assertTrue(server.automation.notifications.any { it.title.contains("模型恢复") }, "应生成恢复通知")
        } finally {
            server?.shutdown()
            mock.stop()
            dir.deleteRecursively()
        }
    }

    @Test
    fun probeKeepsModelThatUpstreamStillLists() = runBlocking {
        val dir = Files.createTempDirectory("abz-probe-listed-test").toFile()
        val mock = MockUpstream()
        var server: ServerController? = null
        try {
            mock.modelsBody = """{"object":"list","data":[
                {"id":"mock-model","object":"model"},
                {"id":"new-model","object":"model"}
            ]}"""
            mock.chatHandler = { model, _ ->
                if (model == "new-model") {
                    MockReply.Error(404, "Function '8c5526a6-7ce6-4d65-b5d6-62c72144cf15': Not found for account 'HfHEX'")
                } else {
                    MockReply.Text("pong")
                }
            }
            tempConfig(dir, mock.port, listOf("mock-model", "new-model"))
            server = startLocalServer(dir, { it.copy(probeMissThreshold = 2, probeConcurrency = 2, probeTimeoutSec = 10) })

            repeat(3) { server.runAutomationTask("probe") }
            var rec = server.automation.modelsSnapshot().first { it.modelId == "new-model" }
            assertEquals("active", rec.status, "上游列表仍存在时，账户级 404 不应下架模型")
            assertEquals(0, rec.consecutiveMisses)
            assertTrue("new-model" in server.config.providers.first().models, "模型不应从可用列表移除")
            assertTrue(server.automation.notifications.none { it.title.contains("模型下线") }, "不应生成下线通知")
            assertTrue(rec.lastProbeError?.contains("Not found for account") == true)

            // 即使上游误报 model not found，只要 /models 仍列出该模型，探针也不应下架
            mock.chatHandler = { model, _ ->
                if (model == "new-model") MockReply.Error(404, "model not found: new-model")
                else MockReply.Text("pong")
            }
            repeat(2) { server.runAutomationTask("probe") }
            rec = server.automation.modelsSnapshot().first { it.modelId == "new-model" }
            assertEquals("active", rec.status, "上游列表仍列出时不应因 404 下架")
            assertEquals(0, rec.consecutiveMisses)
            assertTrue("new-model" in server.config.providers.first().models)
            assertTrue(server.automation.notifications.none { it.title.contains("模型下线") })
        } finally {
            server?.shutdown()
            mock.stop()
            dir.deleteRecursively()
        }
    }

    @Test
    fun autoRouteRacesCandidatesAndPicksFastest() = runBlocking {
        val dir = Files.createTempDirectory("abz-auto-test").toFile()
        val legacyDir = Files.createTempDirectory("abz-legacy-test").toFile()
        val mock = MockUpstream()
        var server: ServerController? = null
        val oldLegacy = System.getProperty("abzmdbzb.legacy.dir")
        try {
            File(legacyDir, "auto_route.json").writeText(
                """{"preference":["slow-model","fast-model"],"flagship_models":["slow-model","fast-model"],"fallback_models":[],"fallback_race":true,"specified_model_fallback":false,"race":{"keys":2,"strength_grace_seconds":0}}"""
            )
            System.setProperty("abzmdbzb.legacy.dir", legacyDir.absolutePath)
            mock.chatHandler = { model, _ ->
                if (model == "slow-model") MockReply.Sse(sseFrames("slow reply", model), delayMs = 900)
                else MockReply.Sse(sseFrames("fast reply", model), delayMs = 40)
            }
            tempConfig(dir, mock.port, listOf("slow-model", "fast-model"))
            server = startLocalServer(dir, { it.copy(autoRouteEnabled = true, autoRaceCandidates = 2, autoRaceTimeoutSec = 10) })
            val plan = server.autoRouter.loadPlan()
            assertTrue(plan.source == "auto_route.json", "应读取临时 auto_route.json")
            assertEquals(listOf("slow-model", "fast-model"), plan.main)
            assertTrue(plan.raceEnabled)

            val deltas = ArrayList<String>()
            val result = server.chat("auto", listOf(ChatMessage(role = Role.USER, content = "hi")), onDelta = { d ->
                if (d.content.isNotEmpty()) deltas.add(d.content)
            })
            assertTrue(result.success, "auto 对话失败：${result.error}")
            assertEquals("fast-model", result.model, "应选择最先返回内容的模型")
            assertEquals("fast reply", result.content)
            assertTrue(deltas.contains("fast reply"), "回调应收到胜出模型的增量")
            assertTrue(deltas.none { it.contains("slow") }, "落败候选内容不应泄露")
        } finally {
            server?.shutdown()
            mock.stop()
            if (oldLegacy == null) System.clearProperty("abzmdbzb.legacy.dir") else System.setProperty("abzmdbzb.legacy.dir", oldLegacy)
            dir.deleteRecursively()
            legacyDir.deleteRecursively()
        }
    }

    @Test
    fun openAiCompatibleModelsAndChatCompletions() = runBlocking {
        val dir = Files.createTempDirectory("abz-openai-test").toFile()
        val mock = MockUpstream()
        var server: ServerController? = null
        try {
            mock.chatHandler = { model, _ -> MockReply.Sse(sseFrames("hello from mock", model)) }
            tempConfig(dir, mock.port, listOf("mock-model"))
            server = startLocalServer(dir)
            val base = "http://127.0.0.1:${server.serverSettings.port}"
            val transport = createHttpTransport()

            val list = transport.execute(HttpRequest(url = "$base/v1/models", method = "GET"))
            assertEquals(200, list.code)
            assertTrue(list.body.contains("\"id\":\"auto\""), "应包含 auto 虚拟模型：${list.body}")
            assertTrue(list.body.contains("\"id\":\"mock-model\""), "应包含上游模型：${list.body}")

            val nonStream = transport.execute(
                HttpRequest(
                    url = "$base/v1/chat/completions",
                    method = "POST",
                    headers = mapOf("Content-Type" to "application/json"),
                    body = """{"model":"mock-model","messages":[{"role":"user","content":"hello"}]}""",
                )
            )
            assertEquals(200, nonStream.code, "非流式响应：${nonStream.body}")
            assertTrue(nonStream.body.contains("\"object\":\"chat.completion\""), nonStream.body)
            assertTrue(nonStream.body.contains("\"content\":\"hello from mock\""), nonStream.body)

            val streamed = transport.execute(
                HttpRequest(
                    url = "$base/v1/chat/completions",
                    method = "POST",
                    headers = mapOf("Content-Type" to "application/json"),
                    body = """{"model":"mock-model","stream":true,"messages":[{"role":"user","content":"hello"}]}""",
                )
            )
            assertEquals(200, streamed.code, "流式响应：${streamed.body}")
            assertTrue(streamed.body.contains("chat.completion.chunk"), streamed.body)
            assertTrue(streamed.body.contains("hello from mock"), streamed.body)
            assertTrue(streamed.body.contains("[DONE]"), streamed.body)

            val status = transport.execute(HttpRequest(url = "$base/api/automation/status", method = "GET"))
            assertEquals(200, status.code)
            assertTrue(status.body.contains("\"activeModels\""), status.body)
        } finally {
            server?.shutdown()
            mock.stop()
            dir.deleteRecursively()
        }
    }

    @Test
    fun smtpNotifierSendsMessageThroughPlainSocket() = runBlocking {
        val ss = ServerSocket(0)
        val received = StringBuilder()
        val user = "user@test.local"
        val pass = "pass"
        val worker = thread(start = true, isDaemon = true) {
            runCatching {
                ss.accept().use { sock ->
                    val reader = sock.getInputStream().bufferedReader(Charsets.UTF_8)
                    val writer = sock.getOutputStream().bufferedWriter(Charsets.UTF_8)
                    fun send(line: String) {
                        writer.write(line + "\r\n")
                        writer.flush()
                    }
                    send("220 localhost ESMTP")
                    var inData = false
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (inData) {
                            if (line == ".") {
                                inData = false
                                send("250 OK")
                            } else {
                                received.appendLine(line)
                            }
                            continue
                        }
                        when {
                            line.startsWith("EHLO") -> {
                                writer.write("250-localhost\r\n250 AUTH LOGIN\r\n")
                                writer.flush()
                            }
                            line.startsWith("AUTH LOGIN") -> send("334 VXNlcm5hbWU6")
                            line == Base64.getEncoder().encodeToString(user.toByteArray()) -> send("334 UGFzc3dvcmQ6")
                            line == Base64.getEncoder().encodeToString(pass.toByteArray()) -> send("235 ok")
                            line.startsWith("MAIL FROM") -> send("250 OK")
                            line.startsWith("RCPT TO") -> send("250 OK")
                            line == "DATA" -> {
                                send("354 go ahead")
                                inData = true
                            }
                            line == "QUIT" -> {
                                send("221 bye")
                                break
                            }
                            else -> send("250 OK")
                        }
                    }
                }
            }
        }
        val res = SmtpNotifier().send(
            SmtpConfig(
                host = "127.0.0.1",
                port = ss.localPort,
                user = user,
                password = pass,
                recipient = "to@test.local",
                security = "none",
            ),
            subject = "测试主题",
            body = "自动巡检测试正文",
        )
        assertTrue(res.isSuccess, "SMTP 发送失败：${res.exceptionOrNull()?.message}")
        worker.join(3000)
        ss.close()
        assertTrue(received.contains("Subject: =?UTF-8?B?"), "应包含编码后的主题：$received")
        assertTrue(received.contains("Content-Type: text/plain; charset=UTF-8"), received.toString())
    }

    @Test
    fun discoveryNewModelSendsEmailNotification() = runBlocking {
        val dir = Files.createTempDirectory("abz-email-discovery-test").toFile()
        val mock = MockUpstream()
        val ss = ServerSocket(0)
        val received = StringBuilder()
        val user = "sender@test.local"
        val pass = "pw"
        val smtpWorker = thread(start = true, isDaemon = true) {
            runCatching {
                ss.accept().use { sock ->
                    val reader = sock.getInputStream().bufferedReader(Charsets.UTF_8)
                    val writer = sock.getOutputStream().bufferedWriter(Charsets.UTF_8)
                    fun send(line: String) {
                        writer.write(line + "\r\n")
                        writer.flush()
                    }
                    send("220 localhost ESMTP")
                    var inData = false
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (inData) {
                            if (line == ".") {
                                inData = false
                                send("250 OK")
                            } else {
                                received.appendLine(line)
                            }
                            continue
                        }
                        when {
                            line.startsWith("EHLO") -> {
                                writer.write("250-localhost\r\n250 AUTH LOGIN\r\n")
                                writer.flush()
                            }
                            line.startsWith("AUTH LOGIN") -> send("334 VXNlcm5hbWU6")
                            line == Base64.getEncoder().encodeToString(user.toByteArray()) -> send("334 UGFzc3dvcmQ6")
                            line == Base64.getEncoder().encodeToString(pass.toByteArray()) -> send("235 ok")
                            line.startsWith("MAIL FROM") -> send("250 OK")
                            line.startsWith("RCPT TO") -> send("250 OK")
                            line == "DATA" -> {
                                send("354 go ahead")
                                inData = true
                            }
                            line == "QUIT" -> {
                                send("221 bye")
                                break
                            }
                            else -> send("250 OK")
                        }
                    }
                }
            }
        }
        var server: ServerController? = null
        try {
            mock.modelsBody = """{"object":"list","data":[
                {"id":"mock-model","object":"model"},
                {"id":"email-new-model","object":"model","context_length":65536}
            ]}"""
            tempConfig(dir, mock.port, listOf("mock-model"))
            server = startLocalServer(dir, {
                it.copy(
                    smtpHost = "127.0.0.1",
                    smtpPort = ss.localPort,
                    smtpUser = user,
                    smtpPassword = pass,
                    smtpFrom = user,
                    notifyEmail = "to@test.local",
                    smtpSecurity = "none",
                    notifyNewModel = true,
                )
            })
            val summary = server.runAutomationTask("discovery")
            assertTrue(summary.contains("新增 1"), summary)
            var ntf: AutomationNotification? = null
            for (i in 0 until 100) {
                ntf = server.automation.notifications.firstOrNull { it.title.contains("发现新模型") }
                if (ntf?.emailed == true || ntf?.emailError != null) break
                delay(50)
            }
            val n = ntf
            assertNotNull(n, "应生成新模型通知")
            assertTrue(n.emailed, "新模型通知应通过 SMTP 发出：emailed=${n.emailed} err=${n.emailError}")
            assertEquals(null, n.emailError)
            smtpWorker.join(3000)
            val raw = received.toString()
            val bodyPart = raw.substringAfter("\r\n\r\n", raw).substringAfter("\n\n", raw)
            val decoded = runCatching {
                String(Base64.getMimeDecoder().decode(bodyPart.replace("\r", "").replace("\n", "")), Charsets.UTF_8)
            }.getOrDefault("")
            assertTrue(decoded.contains("email-new-model"), "邮件正文应包含新增模型 ID，实际：$decoded")
        } finally {
            server?.shutdown()
            runCatching { ss.close() }
            mock.stop()
            dir.deleteRecursively()
        }
    }

    @Test
    fun seedMarksModelsOfDisabledProviderInactive() = runBlocking {
        val dir = Files.createTempDirectory("abz-disabled-provider-test").toFile()
        val mock = MockUpstream()
        var server: ServerController? = null
        try {
            ConfigStore(dir.absolutePath).save(
                GatewayConfig(
                    providers = listOf(
                        ProviderConfig(
                            id = "p1", name = "Enabled", protocol = ProtocolType.OPENAI,
                            baseUrl = "http://127.0.0.1:${mock.port}/v1",
                            keys = listOf(KeyConfig(id = "k1", label = "mock", apiKey = "sk-test")),
                            models = listOf("mock-model"), enabled = true,
                        ),
                        ProviderConfig(
                            id = "p2", name = "Disabled", protocol = ProtocolType.OPENAI,
                            baseUrl = "http://127.0.0.1:${mock.port}/v1",
                            keys = listOf(KeyConfig(id = "k2", label = "mock2", apiKey = "sk-test")),
                            models = listOf("disabled-model"), enabled = false,
                        ),
                    ),
                    defaultModel = "mock-model",
                )
            )
            val now = nowMillis()
            ModelRegistryStore(dir.absolutePath).saveRegistry(
                listOf(
                    ModelCapabilityRecord(modelId = "mock-model", providerId = "p1", providerName = "Enabled", status = "active", firstSeenAt = now, lastSeenAt = now),
                    ModelCapabilityRecord(modelId = "disabled-model", providerId = "p2", providerName = "Disabled", status = "active", firstSeenAt = now, lastSeenAt = now),
                )
            )
            server = startLocalServer(dir)
            server.automation.seedFromLegacyAndConfig()
            val snap = server.automation.modelsSnapshot().associateBy { it.modelId }
            assertEquals("active", snap["mock-model"]?.status)
            assertEquals("removed", snap["disabled-model"]?.status, "禁用渠道的模型不应继续标为 active")
            assertEquals(1, server.automation.status.activeModels)
        } finally {
            server?.shutdown()
            mock.stop()
            dir.deleteRecursively()
        }
    }

    @Test
    fun smtpRecipientFallsBackToUserWhenNotifyEmailBlank() {
        val cfg = SmtpConfig(host = "smtp.example.com", user = "admin@example.com", recipient = "")
        assertTrue(cfg.configured)
        assertEquals(listOf("admin@example.com"), cfg.recipients())
    }

    @Test
    fun capabilityDenialWindowAndSuccessReset() = runBlocking {
        val dir = Files.createTempDirectory("abz-capability-reset-test").toFile()
        val mock = MockUpstream()
        var server: ServerController? = null
        try {
            tempConfig(dir, mock.port, listOf("mock-model"))
            val now = nowMillis()
            ModelRegistryStore(dir.absolutePath).saveRegistry(
                listOf(
                    ModelCapabilityRecord(
                        modelId = "mock-model",
                        providerId = "p1",
                        providerName = "MockUpstream",
                        status = "active",
                        firstSeenAt = now,
                        lastSeenAt = now,
                        vision = true,
                        tools = true,
                        denialCounts = mapOf("vision" to 2, "tools" to 3),
                        denialLastAt = now - CapabilityLearner.DENIAL_WINDOW_MS - 1000,
                        learnedCaps = mapOf("vision" to false, "tools" to false),
                        learnedAt = now,
                    )
                )
            )
            server = startLocalServer(dir)
            // 超过 24h 窗口：拒绝计数归零重新计数
            server.automation.onUpstreamError("mock-model", "model does not support image input", 400)
            var rec = server.automation.modelsSnapshot().first { it.modelId == "mock-model" }
            assertEquals(1, rec.denialCounts["vision"], "24h 窗口外应重新计数：${rec.denialCounts}")
            assertEquals(null, rec.denialCounts["tools"], "窗口外其它能力计数也应清空")

            // 成功使用 vision：清零计数并撤销自学习不支持结论
            server.automation.onUpstreamSuccess("mock-model", setOf("vision"))
            rec = server.automation.modelsSnapshot().first { it.modelId == "mock-model" }
            assertEquals(null, rec.denialCounts["vision"], "成功后应清零 vision 拒绝计数")
            assertEquals(null, rec.learnedCaps["vision"], "成功后应撤销 vision 自学习结论")
            assertEquals(true, rec.vision, "成功后应恢复 vision=true")

            // 连续 3 次拒绝 → 自学习标记不支持；随后成功 → 自愈
            repeat(3) { server.automation.onUpstreamError("mock-model", "model does not support image input", 400) }
            rec = server.automation.modelsSnapshot().first { it.modelId == "mock-model" }
            assertEquals(false, rec.learnedCaps["vision"], "累计 3 次拒绝应学习为不支持")
            assertEquals(false, rec.vision)
            server.automation.onUpstreamSuccess("mock-model", setOf("vision"))
            rec = server.automation.modelsSnapshot().first { it.modelId == "mock-model" }
            assertEquals(null, rec.learnedCaps["vision"], "成功一次应撤销 7 天自学习结论")
            assertEquals(true, rec.vision, "自愈后 vision 应恢复为 true")
            assertTrue(rec.denialCounts.isEmpty(), "成功复位后不应残留拒绝计数：${rec.denialCounts}")
        } finally {
            server?.shutdown()
            mock.stop()
            dir.deleteRecursively()
        }
    }

    @Test
    fun autoSkipsModelLearnedNotSupportingVision() = runBlocking {
        val dir = Files.createTempDirectory("abz-auto-cap-test").toFile()
        val legacyDir = Files.createTempDirectory("abz-auto-cap-legacy").toFile()
        val mock = MockUpstream()
        var server: ServerController? = null
        val oldLegacy = System.getProperty("abzmdbzb.legacy.dir")
        try {
            File(legacyDir, "auto_route.json").writeText(
                """{"preference":["vision-off","vision-on"],"flagship_models":["*"],"fallback_models":[],"fallback_race":true,"specified_model_fallback":false,"race":{"keys":2,"amd_main_slots":1}}"""
            )
            System.setProperty("abzmdbzb.legacy.dir", legacyDir.absolutePath)
            mock.chatHandler = { model, _ -> MockReply.Sse(sseFrames("from $model", model)) }
            tempConfig(dir, mock.port, listOf("vision-off", "vision-on"))
            val now = nowMillis()
            ModelRegistryStore(dir.absolutePath).saveRegistry(
                listOf(
                    ModelCapabilityRecord(
                        modelId = "vision-off", providerId = "p1", providerName = "MockUpstream",
                        vision = false, learnedCaps = mapOf("vision" to false), learnedAt = now,
                        firstSeenAt = now, lastSeenAt = now,
                    ),
                    ModelCapabilityRecord(
                        modelId = "vision-on", providerId = "p1", providerName = "MockUpstream",
                        vision = true, firstSeenAt = now, lastSeenAt = now,
                    ),
                )
            )
            server = startLocalServer(dir, { it.copy(autoRouteEnabled = true, autoRaceCandidates = 2, autoRaceTimeoutSec = 10) })
            val msg = ChatMessage(
                role = Role.USER,
                content = "看图",
                attachments = listOf(ChatAttachment(name = "a.png", mime = "image/png", kind = "image", imageBase64 = "aGVsbG8=")),
            )
            val res = server.chat("auto", listOf(msg))
            assertTrue(res.success, "auto 对话失败：${res.error}")
            assertEquals("vision-on", res.model, "带图请求应跳过已学习为不支持 vision 的模型")
            assertEquals("from vision-on", res.content)
        } finally {
            server?.shutdown()
            mock.stop()
            if (oldLegacy == null) System.clearProperty("abzmdbzb.legacy.dir") else System.setProperty("abzmdbzb.legacy.dir", oldLegacy)
            dir.deleteRecursively()
            legacyDir.deleteRecursively()
        }
    }

    @Test
    fun autoPlanAppliesAmdMainSlotThrottle() = runBlocking {
        val dir = Files.createTempDirectory("abz-amd-slots-test").toFile()
        val legacyDir = Files.createTempDirectory("abz-amd-slots-legacy").toFile()
        val mock = MockUpstream()
        var server: ServerController? = null
        val oldLegacy = System.getProperty("abzmdbzb.legacy.dir")
        try {
            File(legacyDir, "auto_route.json").writeText(
                """{"preference":["amd/a","amd/b","vendor/c"],"flagship_models":["*"],"fallback_models":[],"fallback_race":true,"specified_model_fallback":false,"race":{"keys":3,"amd_main_slots":1}}"""
            )
            System.setProperty("abzmdbzb.legacy.dir", legacyDir.absolutePath)
            tempConfig(dir, mock.port, listOf("amd/a", "amd/b", "vendor/c"))
            server = startLocalServer(dir, { it.copy(autoRouteEnabled = true, autoRaceCandidates = 3, autoRaceTimeoutSec = 10) })
            val plan = server.autoRouter.loadPlan()
            assertEquals(1, plan.amdMainSlots)
            assertEquals(1, plan.main.count { it.startsWith("amd/") }, "主路由最多保留 1 个 amd/*：${plan.main}")
            assertTrue("amd/a" in plan.main, "应按偏好顺序保留最强的 amd 模型：${plan.main}")
            assertTrue("vendor/c" in plan.main, "非 AMD 模型不应被节流：${plan.main}")
            assertTrue("amd/b" !in plan.main, "多余的 amd 模型应被剔除：${plan.main}")
        } finally {
            server?.shutdown()
            mock.stop()
            if (oldLegacy == null) System.clearProperty("abzmdbzb.legacy.dir") else System.setProperty("abzmdbzb.legacy.dir", oldLegacy)
            dir.deleteRecursively()
            legacyDir.deleteRecursively()
        }
    }

    @Test
    fun anthropicMessagesCompatibleNonStreamStreamAndToolUse() = runBlocking {
        val dir = Files.createTempDirectory("abz-anthropic-test").toFile()
        val mock = MockUpstream()
        var server: ServerController? = null
        try {
            mock.chatHandler = { model, _ ->
                if (model == "tool-model") MockReply.Sse(toolSseFrames(model))
                else MockReply.Sse(sseFrames("hello from claude", model))
            }
            tempConfig(dir, mock.port, listOf("mock-model", "tool-model"))
            server = startLocalServer(dir, { it.copy(accessToken = "secret") })
            val base = "http://127.0.0.1:${server.serverSettings.port}"
            val transport = createHttpTransport()
            val headers = mapOf("Content-Type" to "application/json", "x-api-key" to "secret")

            val nonStream = transport.execute(
                HttpRequest(
                    url = "$base/v1/messages",
                    method = "POST",
                    headers = headers,
                    body = """{"model":"mock-model","max_tokens":128,"system":"be brief","messages":[{"role":"user","content":[{"type":"text","text":"hello"}]}]}""",
                )
            )
            assertEquals(200, nonStream.code, "非流式响应：${nonStream.body}")
            assertTrue(nonStream.body.contains("\"type\":\"message\""), nonStream.body)
            assertTrue(nonStream.body.contains("\"text\":\"hello from claude\""), nonStream.body)
            assertTrue(nonStream.body.contains("\"stop_reason\":\"end_turn\""), nonStream.body)

            val streamed = transport.execute(
                HttpRequest(
                    url = "$base/v1/messages",
                    method = "POST",
                    headers = headers,
                    body = """{"model":"mock-model","max_tokens":128,"stream":true,"messages":[{"role":"user","content":[{"type":"text","text":"hello"}]}]}""",
                )
            )
            assertEquals(200, streamed.code, "流式响应：${streamed.body}")
            assertTrue(streamed.body.contains("event: message_start"), streamed.body)
            assertTrue(streamed.body.contains("event: content_block_start"), streamed.body)
            assertTrue(streamed.body.contains("text_delta"), streamed.body)
            assertTrue(streamed.body.contains("hello from claude"), streamed.body)
            assertTrue(streamed.body.contains("event: message_delta"), streamed.body)
            assertTrue(streamed.body.contains("event: message_stop"), streamed.body)

            val toolBody = """{"model":"tool-model","max_tokens":128,"messages":[{"role":"user","content":"长沙天气"}],"tools":[{"name":"get_weather","description":"查询天气","input_schema":{"type":"object","properties":{"city":{"type":"string"}}}}]}"""
            val toolNonStream = transport.execute(
                HttpRequest(url = "$base/v1/messages", method = "POST", headers = headers, body = toolBody)
            )
            assertEquals(200, toolNonStream.code, "工具非流式响应：${toolNonStream.body}")
            assertTrue(toolNonStream.body.contains("\"type\":\"tool_use\""), toolNonStream.body)
            assertTrue(toolNonStream.body.contains("\"id\":\"call_1\""), toolNonStream.body)
            assertTrue(toolNonStream.body.contains("\"name\":\"get_weather\""), toolNonStream.body)
            assertTrue(toolNonStream.body.contains("\"input\":{\"city\":\"Changsha\"}"), toolNonStream.body)
            assertTrue(toolNonStream.body.contains("\"stop_reason\":\"tool_use\""), toolNonStream.body)

            val toolStreamBody = """{"model":"tool-model","max_tokens":128,"stream":true,"messages":[{"role":"user","content":"长沙天气"}],"tools":[{"name":"get_weather","description":"查询天气","input_schema":{"type":"object","properties":{"city":{"type":"string"}}}}]}"""
            val toolStream = transport.execute(
                HttpRequest(url = "$base/v1/messages", method = "POST", headers = headers, body = toolStreamBody)
            )
            assertEquals(200, toolStream.code, "工具流式响应：${toolStream.body}")
            assertTrue(toolStream.body.contains("get_weather"), toolStream.body)
            assertTrue(toolStream.body.contains("input_json_delta"), toolStream.body)
            assertTrue(toolStream.body.contains("\"stop_reason\":\"tool_use\""), toolStream.body)
            assertTrue(toolStream.body.contains("event: message_stop"), toolStream.body)
        } finally {
            server?.shutdown()
            mock.stop()
            dir.deleteRecursively()
        }
    }

    @Test
    fun autoRacePromotesStrongerCandidateWithinGraceWindow() = runBlocking {
        val dir = Files.createTempDirectory("abz-grace-test").toFile()
        val legacyDir = Files.createTempDirectory("abz-grace-legacy").toFile()
        val mock = MockUpstream()
        var server: ServerController? = null
        val oldLegacy = System.getProperty("abzmdbzb.legacy.dir")
        try {
            File(legacyDir, "auto_route.json").writeText(
                """{"preference":["strong-model","fast-model"],"flagship_models":["strong-model","fast-model"],"fallback_models":[],"fallback_race":true,"specified_model_fallback":false,"race":{"keys":2,"strength_grace_seconds":0.5,"strength_grace_max_seconds":1.0,"quality_grace":false}}"""
            )
            System.setProperty("abzmdbzb.legacy.dir", legacyDir.absolutePath)
            mock.chatHandler = { model, _ ->
                when (model) {
                    "strong-model" -> MockReply.Sse(sseFrames("strong reply", model), delayMs = 260)
                    else -> MockReply.Sse(sseFrames("fast reply", model), delayMs = 30)
                }
            }
            tempConfig(dir, mock.port, listOf("strong-model", "fast-model"))
            server = startLocalServer(dir, { it.copy(autoRouteEnabled = true, autoRaceCandidates = 2, autoRaceTimeoutSec = 10) })
            val plan = server.autoRouter.loadPlan()
            assertEquals(0.5, plan.raceTuning.strengthGraceSec)
            assertEquals(1.0, plan.raceTuning.strengthGraceMaxSec)
            val deltas = ArrayList<String>()
            val res = server.chat("auto", listOf(ChatMessage(role = Role.USER, content = "hi")), onDelta = { d ->
                if (d.content.isNotEmpty()) deltas.add(d.content)
            })
            assertTrue(res.success, "auto 对话失败：${res.error}")
            assertEquals("strong-model", res.model, "更强候选在让赛窗口内出帧应接管胜位")
            assertEquals("strong reply", res.content)
            assertTrue(deltas.any { it.contains("strong reply") }, "应输出接管后的强候选内容：$deltas")
            assertTrue(deltas.none { it.contains("fast reply") }, "落败候选缓冲内容不应提前泄露：$deltas")
        } finally {
            server?.shutdown()
            mock.stop()
            if (oldLegacy == null) System.clearProperty("abzmdbzb.legacy.dir") else System.setProperty("abzmdbzb.legacy.dir", oldLegacy)
            dir.deleteRecursively()
            legacyDir.deleteRecursively()
        }
    }

    @Test
    fun autoQualityGraceWaitsForReachableMuchStrongerModel() = runBlocking {
        val dir = Files.createTempDirectory("abz-qgrace-test").toFile()
        val legacyDir = Files.createTempDirectory("abz-qgrace-legacy").toFile()
        val mock = MockUpstream()
        var server: ServerController? = null
        val oldLegacy = System.getProperty("abzmdbzb.legacy.dir")
        try {
            File(legacyDir, "auto_route.json").writeText(
                """{"preference":["strong-model","bad-model","fast-model"],"flagship_models":["*"],"fallback_models":[],"fallback_race":true,"specified_model_fallback":false,"race":{"keys":3,"amd_main_slots":3,"strength_grace_seconds":0.1,"strength_grace_max_seconds":0.5,"quality_grace":true,"slow_winner_grace_seconds":1.5,"quality_grace_cap_seconds":1.5,"quality_wait_ceiling_seconds":3.0}}"""
            )
            System.setProperty("abzmdbzb.legacy.dir", legacyDir.absolutePath)
            mock.chatHandler = { model, _ ->
                when (model) {
                    "strong-model" -> MockReply.Sse(sseFrames("strong reply", model), delayMs = 600)
                    "bad-model" -> MockReply.Error(400, "bad request")
                    else -> MockReply.Sse(sseFrames("fast reply", model), delayMs = 30)
                }
            }
            tempConfig(dir, mock.port, listOf("strong-model", "bad-model", "fast-model"))
            server = startLocalServer(dir, { it.copy(autoRouteEnabled = true, autoRaceCandidates = 3, autoRaceTimeoutSec = 10) })
            // 种子：强模型实测首字 P90 = 0.4s，在首字天花板 3s 内 → 质量让赛值得等
            server.engine.scheduler.recordTtfb("p1", "k1", "strong-model", 0.4)
            val deltas = ArrayList<String>()
            val res = server.chat("auto", listOf(ChatMessage(role = Role.USER, content = "hi")), onDelta = { d ->
                if (d.content.isNotEmpty()) deltas.add(d.content)
            })
            assertTrue(res.success, "auto 对话失败：${res.error}")
            assertEquals("strong-model", res.model, "质量让赛应等到强 2 档且可达的候选出帧")
            assertEquals("strong reply", res.content)
            assertTrue(deltas.none { it.contains("fast reply") }, "等待期间弱候选内容不应泄露：$deltas")
        } finally {
            server?.shutdown()
            mock.stop()
            if (oldLegacy == null) System.clearProperty("abzmdbzb.legacy.dir") else System.setProperty("abzmdbzb.legacy.dir", oldLegacy)
            dir.deleteRecursively()
            legacyDir.deleteRecursively()
        }
    }

    @Test
    fun protocolTranslatorMapsMaxTokensAcrossProtocols() {
        val key = KeyConfig(id = "k1", label = "k", apiKey = "sk-test")
        fun bodyFor(protocol: ProtocolType, maxTokens: Int?): String = ProtocolTranslator.buildChatRequest(
            provider = ProviderConfig(
                id = "p1", name = "P", protocol = protocol, baseUrl = "http://127.0.0.1:1",
                keys = listOf(key), models = listOf("m"), enabled = true,
            ),
            key = key,
            model = "m",
            messages = listOf(ChatMessage(role = Role.USER, content = "hi")),
            stream = false,
            temperature = 0.3f,
            maxTokens = maxTokens,
        ).body

        assertTrue(bodyFor(ProtocolType.OPENAI, 321).contains("\"max_tokens\":321"), "OpenAI 应透传 max_tokens")
        assertTrue(!bodyFor(ProtocolType.OPENAI, null).contains("max_tokens"), "未指定时 OpenAI 不应写 max_tokens")
        assertTrue(bodyFor(ProtocolType.ANTHROPIC, 321).contains("\"max_tokens\":321"), "Anthropic 应使用请求的 max_tokens")
        assertTrue(bodyFor(ProtocolType.ANTHROPIC, null).contains("\"max_tokens\":4096"), "Anthropic 缺省保持 4096")
        assertTrue(bodyFor(ProtocolType.GEMINI, 321).contains("\"maxOutputTokens\":321"), "Gemini 应映射 maxOutputTokens")
        assertTrue(bodyFor(ProtocolType.OLLAMA, 321).contains("\"num_predict\":321"), "Ollama 应映射 num_predict")
    }

    @Test
    fun maxTokensPassedFromOpenAiAndAnthropicEntries() = runBlocking {
        val dir = Files.createTempDirectory("abz-maxtokens-test").toFile()
        val mock = MockUpstream()
        var server: ServerController? = null
        try {
            mock.chatHandler = { model, _ -> MockReply.Sse(sseFrames("bounded", model)) }
            tempConfig(dir, mock.port, listOf("mock-model"))
            server = startLocalServer(dir)
            val base = "http://127.0.0.1:${server.serverSettings.port}"
            val transport = createHttpTransport()

            val openAi = transport.execute(
                HttpRequest(
                    url = "$base/v1/chat/completions",
                    method = "POST",
                    headers = mapOf("Content-Type" to "application/json"),
                    body = """{"model":"mock-model","messages":[{"role":"user","content":"hi"}],"max_completion_tokens":123,"stream":false}""",
                )
            )
            assertEquals(200, openAi.code, "OpenAI 非流式响应：${openAi.body}")
            assertTrue(mock.chatBodies.last().contains("\"max_tokens\":123"), "OpenAI 入口应透传 max_completion_tokens 别名：${mock.chatBodies.last()}")

            val anthropic = transport.execute(
                HttpRequest(
                    url = "$base/v1/messages",
                    method = "POST",
                    headers = mapOf("Content-Type" to "application/json", "x-api-key" to "secret"),
                    body = """{"model":"mock-model","max_tokens":234,"messages":[{"role":"user","content":"hi"}]}""",
                )
            )
            assertEquals(200, anthropic.code, "Anthropic 非流式响应：${anthropic.body}")
            assertTrue(mock.chatBodies.last().contains("\"max_tokens\":234"), "Anthropic 入口应透传 max_tokens：${mock.chatBodies.last()}")
        } finally {
            server?.shutdown()
            mock.stop()
            dir.deleteRecursively()
        }
    }

    @Test
    fun engineDropsMaxTokensWhenUpstreamRejectsParameter() = runBlocking {
        val dir = Files.createTempDirectory("abz-maxtokens-fallback-test").toFile()
        val mock = MockUpstream()
        var server: ServerController? = null
        try {
            val calls = java.util.concurrent.atomic.AtomicInteger(0)
            mock.chatHandler = { model, _ ->
                val n = calls.incrementAndGet()
                if (n == 1 && mock.chatBodies.last().contains("\"max_tokens\"")) {
                    MockReply.Error(400, "Unsupported parameter: 'max_tokens' is not supported with this model. Use 'max_completion_tokens' instead.")
                } else {
                    MockReply.Sse(sseFrames("fallback ok", model))
                }
            }
            tempConfig(dir, mock.port, listOf("mock-model"))
            server = startLocalServer(dir)
            val res = server.chat(
                model = "mock-model",
                messages = listOf(ChatMessage(role = Role.USER, content = "hi")),
                maxTokens = 500,
            )
            assertTrue(res.success, "参数兼容回退后应成功：${res.error}")
            assertEquals("fallback ok", res.content)
            assertEquals(2, calls.get(), "应对同一密钥立即去掉参数重试一次")
            assertTrue(mock.chatBodies.first().contains("\"max_tokens\":500"))
            assertTrue(!mock.chatBodies.last().contains("\"max_tokens\""), "回退请求不应再带 max_tokens：${mock.chatBodies.last()}")
        } finally {
            server?.shutdown()
            mock.stop()
            dir.deleteRecursively()
        }
    }

    @Test
    fun modelAliasCaseAndTypoResolveToCanonicalIdOverHttp() = runBlocking {
        val dir = Files.createTempDirectory("abz-model-alias-test").toFile()
        val mock = MockUpstream()
        var server: ServerController? = null
        try {
            mock.modelsBody = """{"object":"list","data":[
                {"id":"deepseek-ai/deepseek-v3","object":"model","aliases":["deepseek-v3-latest"]},
                {"id":"openai/gpt-4o-mini","object":"model"}
            ]}"""
            mock.chatHandler = { model, _ -> MockReply.Sse(sseFrames("resolved:$model", model)) }
            tempConfig(dir, mock.port, listOf("deepseek-ai/deepseek-v3", "openai/gpt-4o-mini"))
            server = startLocalServer(dir)
            server.runAutomationTask("discovery")
            assertTrue(server.modelAliases()["deepseek-ai/deepseek-v3"].orEmpty().contains("deepseek-v3-latest"), "别名应进入模型注册表")
            val base = "http://127.0.0.1:${server.serverSettings.port}"
            val transport = createHttpTransport()

            // OpenAI 入口：上游别名
            val aliasResp = transport.execute(
                HttpRequest(
                    url = "$base/v1/chat/completions",
                    method = "POST",
                    headers = mapOf("Content-Type" to "application/json"),
                    body = """{"model":"deepseek-v3-latest","messages":[{"role":"user","content":"hi"}],"stream":false}""",
                )
            )
            assertEquals(200, aliasResp.code, "别名请求应成功：${aliasResp.body}")
            assertTrue(mock.chatBodies.last().contains("\"model\":\"deepseek-ai/deepseek-v3\""), "上游应收到规范模型 ID：${mock.chatBodies.last()}")

            // OpenAI 入口：大小写 + 单字偏差自动纠正
            val typoResp = transport.execute(
                HttpRequest(
                    url = "$base/v1/chat/completions",
                    method = "POST",
                    headers = mapOf("Content-Type" to "application/json"),
                    body = """{"model":"DeepSeek-AI/deepsek-V3","messages":[{"role":"user","content":"hi"}],"stream":false}""",
                )
            )
            assertEquals(200, typoResp.code, "单字偏差请求应成功：${typoResp.body}")
            assertTrue(mock.chatBodies.last().contains("\"model\":\"deepseek-ai/deepseek-v3\""), "纠错后应转发规范模型 ID：${mock.chatBodies.last()}")

            // Anthropic 入口：省略前缀 + 大小写
            val anthropicResp = transport.execute(
                HttpRequest(
                    url = "$base/v1/messages",
                    method = "POST",
                    headers = mapOf("Content-Type" to "application/json"),
                    body = """{"model":"GPT-4O-MINI","max_tokens":100,"messages":[{"role":"user","content":"hi"}]}""",
                )
            )
            assertEquals(200, anthropicResp.code, "Anthropic 省略前缀请求应成功：${anthropicResp.body}")
            assertTrue(mock.chatBodies.last().contains("\"model\":\"openai/gpt-4o-mini\""), "Anthropic 入口也应转发规范模型 ID：${mock.chatBodies.last()}")

            // 数字版本号变化不能被误纠错
            val wrongVersion = transport.execute(
                HttpRequest(
                    url = "$base/v1/chat/completions",
                    method = "POST",
                    headers = mapOf("Content-Type" to "application/json"),
                    body = """{"model":"openai/gpt-5o-mini","messages":[{"role":"user","content":"hi"}],"stream":false}""",
                )
            )
            assertTrue(wrongVersion.code >= 400, "不存在且单字偏差但语义不同的模型应拒绝：${wrongVersion.code} ${wrongVersion.body}")
        } finally {
            server?.shutdown()
            mock.stop()
            dir.deleteRecursively()
        }
    }

    @Test
    fun officialProfilesFixStaleTiersBeforeDiscoveryWithoutChangingOtherEndpoints() {
        val dir = Files.createTempDirectory("gateway-profiles").toFile()
        val kimi = "moonshotai/kimi-k3.1-pro"
        val superVl = "nvidia/nemotron-3.5-super-vl-120b-a12b"
        val ultra = "nvidia/nemotron-3-ultra-550b-a55b"
        val mini = "thinkingmachines/inkling-2-mini"
        val small = "thinkingmachines/inkling-2-small"
        val nvidia = listOf(kimi, superVl, ultra, mini, small, "qwen/qwen4-35b-a3b")
        val amd = listOf("amd/MiniCPM5-2B", "amd/ROCm-Handbook-27B", "amd/DeepSeek-V4.1-Flash")
        val old = RemoteModelReasoning(true, "top_enum", "reasoning_effort", listOf("none", "medium", "max"), true)
        try {
            val store = ConfigStore(dir.absolutePath)
            val provider = ProviderConfig(id = "n", baseUrl = "https://integrate.api.nvidia.com/v1", models = nvidia)
            store.save(GatewayConfig(providers = listOf(provider,
                ProviderConfig(id = "a", baseUrl = "https://developer.amd.com.cn/radeon/api/v1",
                    models = amd, upstreamModelStripPrefix = "amd/"))))
            val registry = ModelRegistryStore(dir.absolutePath)
            val records = (nvidia + amd).map {
                ModelCapabilityRecord(it, if (it in nvidia) "n" else "a", source = "legacy",
                    contextLength = if (it == mini) 4096 else null, vision = false, reasoning = true, reasoningSpec = old)
            }
            registry.saveRegistry(records)
            val server = ServerController(dir.absolutePath, autoStart = false)
            fun catalog() = server.remoteModels().associateBy { it.id }
            assertEquals(listOf("low", "high", "max"), catalog().getValue(kimi).reasoning?.tiers)
            server.automation.seedFromLegacyAndConfig()
            val models = catalog()
            assertEquals(false, models.getValue(kimi).reasoning?.canDisable)
            assertEquals("low", models.getValue(kimi).reasoning?.offTier)
            assertEquals(listOf("none", "low", "high"), models.getValue(superVl).reasoning?.tiers)
            assertEquals(listOf("none", "medium", "high"), models.getValue(ultra).reasoning?.tiers)
            assertEquals(1_000_000, models.getValue(mini).contextLength)
            assertEquals(true, models.getValue(mini).vision)
            assertEquals(true, models.getValue(small).vision)
            assertEquals("switch", models.getValue("qwen/qwen4-35b-a3b").reasoning?.style)
            for (id in amd.take(2)) assertEquals(false, models.getValue(id).reasoning?.supported)
            assertEquals(7, models.getValue(amd.last()).reasoning?.tiers?.size)
            server.shutdown()
            registry.saveRegistry(records)
            store.save(GatewayConfig(providers = listOf(provider.copy(baseUrl = "https://integrate.api.nvidia.com.example/v1"))))
            val custom = ServerController(dir.absolutePath, autoStart = false)
            assertEquals(old, custom.automation.modelRecord(kimi)?.reasoningSpec)
            custom.shutdown()
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun discoveryRefreshesExplicitFieldsAndKeepsManualAndLearnedLimits() = runBlocking {
        val dir = Files.createTempDirectory("gateway-refresh").toFile()
        val mock = MockUpstream()
        val model = "vision-thinking"
        val registry = ModelRegistryStore(dir.absolutePath)
        val old = RemoteModelReasoning(true, "top_enum", "reasoning_effort", listOf("medium", "max"))
        val now = nowMillis()
        val stale = ModelCapabilityRecord(model, "p1", source = "legacy", contextLength = 1048576, maxOutputTokens = 65536,
            vision = true, tools = true, reasoning = true, reasoningSpec = old)
        val pinned = stale.copy(modelId = "pinned", source = "manual")
        val learned = stale.copy(modelId = "learned", learnedAt = now, learnedCaps = mapOf("tools" to false))
        var server: ServerController? = null
        try {
            tempConfig(dir, mock.port, listOf(model, "pinned", "learned"))
            registry.saveRegistry(listOf(stale, pinned, learned))
            mock.modelsBody = """{"data":[
                {"id":"$model","context_length":524288,"max_output_tokens":2048,"vision":false,"tools":false,
                 "reasoning_efforts":["low","high"]},
                {"id":"pinned","context_length":512,"max_output_tokens":64,"vision":false,"supports_reasoning":false},
                {"id":"learned","tools":true}]}"""
            server = ServerController(dir.absolutePath, autoStart = false)
            assertEquals(1, server.automation.runDiscoveryNow().providersOk)
            val models = server.remoteModels().associateBy { it.id }
            val refreshed = models.getValue(model)
            assertEquals(524288, refreshed.contextLength)
            assertEquals(2048, refreshed.maxOutputTokens)
            assertEquals(false, refreshed.vision)
            assertEquals(false, refreshed.tools)
            assertEquals(listOf("low", "high"), refreshed.reasoning?.tiers)
            assertEquals(1048576, models.getValue("pinned").contextLength)
            assertEquals(65536, models.getValue("pinned").maxOutputTokens)
            assertEquals(true, models.getValue("pinned").vision)
            assertEquals(old, models.getValue("pinned").reasoning)
            assertEquals(false, models.getValue("learned").tools)
            val text = ChatMessage(role = Role.USER, content = "x")
            val image = text.copy(attachments = listOf(ChatAttachment("x.png", kind = "image", imageBase64 = "YQ==")))
            val tool = com.abzmdbzb.chat.core.protocol.ToolSpec("tool", "", Json.parseToJsonElement("{}").jsonObject)
            assertTrue(!server.chat(model, listOf(image)).success)
            assertTrue(!server.chat(model, listOf(text), tools = listOf(tool)).success)
            assertTrue(mock.chatBodies.isEmpty())
            mock.modelsBody = """{"data":[{"id":"$model"}]}"""
            server.automation.runDiscoveryNow()
            server.shutdown()
            server = ServerController(dir.absolutePath, autoStart = false)
            server.automation.seedFromLegacyAndConfig()
            assertEquals(refreshed, server.remoteModels().single { it.id == model })
            mock.modelsBody = """{"data":[{"id":"$model","vision":true,"tools":true,"supports_reasoning":false}]}"""
            server.automation.runDiscoveryNow()
            val updated = server.remoteModels().single { it.id == model }
            assertEquals(true, updated.vision)
            assertEquals(true, updated.tools)
            assertEquals(false, updated.reasoning?.supported)
            assertTrue(server.chat(model, listOf(text), tools = listOf(tool), reasoningEffort = "high", reasoningBudget = 80).success)
            val sent = Json.parseToJsonElement(mock.chatBodies.single()).jsonObject
            assertTrue(sent.keys.none { it in listOf("reasoning_effort", "reasoning_budget", "chat_template_kwargs") })
        } finally {
            server?.shutdown()
            mock.stop()
            dir.deleteRecursively()
        }
    }

    @Test
    fun modelParametersOnlySendConfirmedLimitsAndAllowedReasoningValues() = runBlocking {
        val dir = Files.createTempDirectory("gateway-request").toFile()
        val mock = MockUpstream()
        var server: ServerController? = null
        try {
            tempConfig(dir, mock.port, listOf("limited", "unknown"))
            val spec = RemoteModelReasoning(true, "top_enum", "reasoning_effort", listOf("low", "high", "max"), offTier = "low")
            ModelRegistryStore(dir.absolutePath).saveRegistry(listOf(
                ModelCapabilityRecord("limited", "p1", source = "legacy", maxOutputTokens = 512, tools = true,
                    contextLength = 8192, reasoning = true, reasoningSpec = spec),
                ModelCapabilityRecord("unknown", "p1", tools = true, reasoning = true, reasoningSpec = spec.copy(tiers = emptyList())),
            ))
            server = startLocalServer(dir)
            val message = listOf(ChatMessage(role = Role.USER, content = "test"))
            val tools = listOf(com.abzmdbzb.chat.core.protocol.ToolSpec("t", "", Json.parseToJsonElement("{}").jsonObject))
            val transport = createHttpTransport()
            val base = "http://127.0.0.1:${server.serverSettings.port}"
            assertEquals(null, server.remoteModels().single { it.id == "limited" }.maxOutputTokens)
            val unknown = server.remoteModels().single { it.id == "unknown" }.reasoning
            assertEquals(listOf("auto"), com.abzmdbzb.chat.core.model.ModelMetaFormat.thinkingOptions(unknown).map { it.first })
            val list = transport.execute(HttpRequest(url = "$base/v1/models", method = "GET"))
            assertEquals(200, list.code)
            assertTrue(!list.body.contains("max_output_tokens"))
            assertTrue(!list.body.contains("\"context_length\":0"))
            for ((effort, want) in listOf("auto" to "low", "high" to "high", "off" to "low", "invalid" to null)) {
                assertTrue(server.chat("limited", message, tools = tools, reasoningEffort = effort, reasoningBudget = 100).success)
                val sent = Json.parseToJsonElement(mock.chatBodies.last()).jsonObject
                assertEquals(want, sent["reasoning_effort"]?.jsonPrimitive?.content)
                assertTrue("reasoning_budget" !in sent)
                assertTrue("max_tokens" !in sent)
            }
            assertEquals(4, mock.chatBodies.size)
            assertTrue(server.chat("unknown", message, tools = tools).success)
            assertTrue("reasoning_effort" !in mock.chatBodies.last())
            server.updateSettings(server.config.settings.copy(maxTokens = 1536))
            assertTrue(server.chat("limited", message).success)
            assertTrue(mock.chatBodies.last().contains("\"max_tokens\":1536"))
            assertTrue(server.chat("limited", message, maxTokens = 3072).success)
            assertTrue(mock.chatBodies.last().contains("\"max_tokens\":3072"))
            mock.modelsBody = """{"data":[{"id":"limited","max_output_tokens":2048}]}"""
            server.automation.runDiscoveryNow()
            assertTrue(server.chat("limited", message).success)
            assertTrue(mock.chatBodies.last().contains("\"max_tokens\":1536"))
            assertTrue(server.chat("limited", message, maxTokens = 8192).success)
            assertTrue(mock.chatBodies.last().contains("\"max_tokens\":2048"))
        } finally {
            server?.shutdown()
            mock.stop()
            dir.deleteRecursively()
        }
    }

    @Test
    fun modelAliasesCollapseOnlyUnambiguousRetiredNamesAndKeepOldRequestsWorking() = runBlocking {
        val dir = Files.createTempDirectory("gateway-alias").toFile()
        val mock = MockUpstream()
        var server: ServerController? = null
        try {
            val old = "amd/Hy4-flash"
            val current = "amd/Hy4.1-flash"
            tempConfig(dir, mock.port, listOf(old, current))
            val store = ConfigStore(dir.absolutePath)
            val config = store.load()
            store.save(config.copy(providers = listOf(config.providers.first().copy(upstreamModelStripPrefix = "amd/"))))
            server = startLocalServer(dir)
            server.automation.seedFromLegacyAndConfig()
            mock.modelsBody = """{"data":[{"id":"Hy4.1-flash","aliases":["Hy4-flash"],"context_length":1048320}]}"""
            repeat(2) { server.automation.runDiscoveryNow() }
            assertEquals(listOf(current), server.remoteModels().map { it.id })
            assertEquals(current, server.modelCatalog().defaultModel)
            assertEquals(listOf(old), server.modelAliases()[current])
            assertEquals(listOf(old, current), server.config.providers.single().models)
            val transport = createHttpTransport()
            val base = "http://127.0.0.1:${server.serverSettings.port}"
            val listed = transport.execute(HttpRequest(url = "$base/v1/models", method = "GET"))
            assertTrue("\"id\":\"$old\"" !in listed.body)
            val response = transport.execute(HttpRequest(url = "$base/v1/chat/completions", method = "POST",
                body = """{"model":"$old","messages":[{"role":"user","content":"test"}],"stream":false}"""))
            assertEquals(200, response.code)
            assertEquals("Hy4.1-flash", Json.parseToJsonElement(mock.chatBodies.single()).jsonObject["model"]?.jsonPrimitive?.content)
            mock.modelsBody = """{"data":[{"id":"Hy4.1-flash","aliases":["Hy4-flash"]},{"id":"Hy4-flash"}]}"""
            server.automation.runDiscoveryNow()
            assertEquals(setOf(old, current), server.remoteModels().map { it.id }.toSet())
            mock.modelsBody = """{"data":[{"id":"Hy4.1-flash","aliases":["Hy4-flash"]},{"id":"future","aliases":["Hy4-flash"]}]}"""
            server.automation.runDiscoveryNow()
            assertTrue(server.remoteModels().any { it.id == old })
        } finally {
            server?.shutdown()
            mock.stop()
            dir.deleteRecursively()
        }
    }

    @Test
    fun modelParametersColdStartAndRefreshDoNotRestoreUnsupportedSwitches() {
        val dir = Files.createTempDirectory("gateway-cold").toFile()
        val step = "stepfun-ai/step-5-preview"
        val kimi = "moonshotai/kimi-k3.1-pro"
        val nvidia = ProviderConfig(id = "n", baseUrl = "https://integrate.api.nvidia.com/v1/", models = listOf(step, kimi))
        try {
            ConfigStore(dir.absolutePath).save(GatewayConfig(providers = listOf(nvidia)))
            val server = ServerController(dir.absolutePath, autoStart = false)
            val models = server.remoteModels().associateBy { it.id }
            assertEquals("always", models.getValue(step).reasoning?.style)
            assertEquals(false, models.getValue(step).reasoning?.canDisable)
            assertEquals(listOf("low", "high", "max"), models.getValue(kimi).reasoning?.tiers)
            server.shutdown()
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun modelParametersKeepConfirmedLimitsWhenAliasesAppearAndDoNotPromoteOldFileValues() = runBlocking {
        val dir = Files.createTempDirectory("gateway-sources").toFile()
        val mock = MockUpstream()
        var server: ServerController? = null
        try {
            tempConfig(dir, mock.port, listOf("discovered", "listed", "manual"))
            File(dir, "model_meta.json").writeText("""{"models":{"listed":{"maxOutputTokens":9999},
                "manual":{"contextLength":65536,"maxOutputTokens":7777}}}""")
            ModelRegistryStore(dir.absolutePath).saveRegistry(listOf(
                ModelCapabilityRecord("discovered", "p1", maxOutputTokens = 1200, aliases = listOf("old")),
                ModelCapabilityRecord("listed", "p1", source = "discovered"),
                ModelCapabilityRecord("manual", "p1", source = "manual", contextLength = 4096, maxOutputTokens = 400),
            ))
            server = ServerController(dir.absolutePath, autoStart = false)
            server.automation.seedFromLegacyAndConfig()
            val cold = server.remoteModels().associateBy { it.id }
            assertEquals(1200, cold.getValue("discovered").maxOutputTokens)
            assertEquals(null, cold.getValue("listed").maxOutputTokens)
            assertEquals(400, cold.getValue("manual").maxOutputTokens)
            mock.modelsBody = """{"data":[{"id":"listed","max_output_tokens":800,"aliases":["old-name"]},
                {"id":"manual","max_output_tokens":6666}]}"""
            server.automation.runDiscoveryNow()
            server.automation.seedFromLegacyAndConfig()
            assertEquals(800, server.automation.modelRecord("listed")?.maxOutputTokens)
            assertEquals(400, server.automation.modelRecord("manual")?.maxOutputTokens)
            assertEquals("old-name", server.automation.modelRecord("listed")?.aliases?.single())
        } finally {
            server?.shutdown()
            mock.stop()
            dir.deleteRecursively()
        }
    }

    @Test
    fun modelAliasesPreserveRouteOrderAndNeverHideAnotherChannelsModel() = runBlocking {
        val dir = Files.createTempDirectory("gateway-alias-route").toFile()
        val mock = MockUpstream()
        val old = System.getProperty("abzmdbzb.legacy.dir")
        var server: ServerController? = null
        try {
            val route = """{"preference":["old","actual","second"],"flagship_models":["old"],"fallback_models":["second"],"race":{"keys":1}}"""
            File(dir, "auto_route.json").writeText(route)
            System.setProperty("abzmdbzb.legacy.dir", dir.absolutePath)
            mock.modelsBody = """{"data":[{"id":"actual","aliases":["old"]},{"id":"second"}]}"""
            tempConfig(dir, mock.port, listOf("old", "actual", "second"))
            server = ServerController(dir.absolutePath, autoStart = false)
            server.automation.runDiscoveryNow()
            val plan = server.autoRouter.loadPlan()
            assertEquals(listOf("actual"), plan.main)
            assertEquals(listOf("second"), plan.fallback)
            assertEquals(route, File(dir, "auto_route.json").readText())
            val generation = com.abzmdbzb.chat.core.model.ModelGenerationSettings(maxTokens = 750)
            server.updateSettings(server.config.settings.copy(modelParams = mapOf("old" to generation)))
            val messages = listOf(ChatMessage(role = Role.USER, content = "x"))
            assertTrue(server.chat("old", messages).success)
            assertEquals("750", Json.parseToJsonElement(mock.chatBodies.last()).jsonObject["max_tokens"]?.jsonPrimitive?.content)
            val cfg = server.config
            server.updateConfig(cfg.copy(providers = cfg.providers +
                cfg.providers.first().copy(id = "other", models = listOf("old"), keys = emptyList())))
            assertEquals("old", server.canonicalModel("old"))
            assertTrue(server.remoteModels().any { it.id == "old" })
        } finally {
            server?.shutdown()
            mock.stop()
            if (old == null) System.clearProperty("abzmdbzb.legacy.dir") else System.setProperty("abzmdbzb.legacy.dir", old)
            dir.deleteRecursively()
        }
    }

    @Test
    fun modelParametersCompatibleRequestsUseTheSameLimitsAndEffortAsNative() = runBlocking {
        val dir = Files.createTempDirectory("gateway-compat").toFile()
        val mock = MockUpstream()
        var server: ServerController? = null
        try {
            tempConfig(dir, mock.port, listOf("model"))
            mock.modelsBody = """{"data":[{"id":"model","max_output_tokens":512,"context_length":2048,
                "supports_tools":true,"supports_vision":false,"reasoning_efforts":["low","high","max"]}]}"""
            server = startLocalServer(dir)
            server.automation.runDiscoveryNow()
            val base = "http://127.0.0.1:${server.serverSettings.port}"
            val transport = createHttpTransport()
            for (stream in listOf(true, false)) {
                val result = transport.execute(HttpRequest(url = "$base/v1/chat/completions", method = "POST",
                    body = """{"model":"model","messages":[{"role":"user","content":"test"}],"stream":$stream,
                        "reasoning_effort":"high","max_completion_tokens":1000}"""))
                assertEquals(200, result.code)
                val sent = Json.parseToJsonElement(mock.chatBodies.last()).jsonObject
                assertEquals("high", sent["reasoning_effort"]?.jsonPrimitive?.content)
                assertEquals("512", sent["max_tokens"]?.jsonPrimitive?.content)
            }
            val listed = transport.execute(HttpRequest(url = "$base/v1/models", method = "GET"))
            val record = ModelMetaParser.parse(listed.body).getValue("model")
            assertEquals(512, record.maxOutputTokens)
            assertEquals(true, record.tools)
            assertEquals(false, record.vision)
        } finally {
            server?.shutdown()
            mock.stop()
            dir.deleteRecursively()
        }
    }

    @Test
    fun modelParametersPreferNewExplicitProviderValuesAndDoNotGuessWhenTheyDisappear() = runBlocking {
        val dir = Files.createTempDirectory("gateway-live-metadata").toFile()
        val mock = MockUpstream()
        val id = "moonshotai/kimi-k3.1-pro"
        var server: ServerController? = null
        try {
            tempConfig(dir, mock.port, listOf(id))
            server = ServerController(dir.absolutePath, autoStart = false)
            mock.modelsBody = """{"data":[{"id":"$id","context_window":131072,"max_output_tokens":4096,
                "supports_vision":false,"reasoning_efforts":["low","medium","high"]}]}"""
            assertEquals(1, server.automation.runDiscoveryNow().providersOk)
            mock.modelsBody = """{"data":[{"id":"$id","supports_thinking":true}]}"""
            server.automation.runDiscoveryNow()
            val provider = server.config.providers.single().copy(baseUrl = "https://integrate.api.nvidia.com/v1", keys = emptyList())
            server.updateConfig(server.config.copy(providers = listOf(provider)))
            server.shutdown()
            server = ServerController(dir.absolutePath, autoStart = false)
            server.automation.seedFromLegacyAndConfig()
            val result = server.remoteModels().single()
            assertEquals(131072, result.contextLength)
            assertEquals(4096, result.maxOutputTokens)
            assertEquals(false, result.vision)
            assertEquals(listOf("low", "medium", "high"), result.reasoning?.tiers)
        } finally {
            server?.shutdown()
            mock.stop()
            dir.deleteRecursively()
        }
    }

    @Test
    fun autoReservesAmdSlotsPerBatchAndKeepsEligibleOverflowForRecovery() = runBlocking {
        val dir = Files.createTempDirectory("abz-auto-cap-slots").toFile()
        val old = System.getProperty("abzmdbzb.legacy.dir")
        val mock = MockUpstream()
        var server: ServerController? = null
        try {
            val names = listOf("amd/a", "amd/b", "amd/c", "amd/d")
            File(dir, "auto_route.json").writeText(
                """{"preference":["amd/a","amd/b","amd/c","amd/d"],"flagship_models":["*"],"fallback_race":true,"race":{"keys":3,"amd_main_slots":1}}"""
            )
            System.setProperty("abzmdbzb.legacy.dir", dir.absolutePath)
            tempConfig(dir, mock.port, names)
            ModelRegistryStore(dir.absolutePath).saveRegistry(names.map {
                ModelCapabilityRecord(modelId = it, providerId = "p1", providerName = "MockUpstream", tools = it != "amd/a")
            })
            mock.chatHandler = { model, _ ->
                if (model == "amd/b") MockReply.Error(503, "busy") else MockReply.Sse(sseFrames(model, model))
            }
            server = startLocalServer(dir, { it.copy(autoRaceCandidates = 3, maxUpstreamAttempts = 2) })
            val history = listOf(
                ChatMessage(role = Role.ASSISTANT, toolCalls = listOf(com.abzmdbzb.chat.model.ToolCallItem("c1", "read", "{}"))),
                ChatMessage(role = Role.TOOL, toolCallId = "c1", toolName = "read", content = "ok"),
            )
            val result = server.chat("auto", history)
            assertTrue(result.success, result.error)
            assertEquals("amd/c", result.model)
            assertEquals(listOf("amd/b", "amd/c"), mock.chatBodies.map { Json.parseToJsonElement(it).jsonObject["model"]!!.jsonPrimitive.content })
        } finally {
            server?.shutdown()
            mock.stop()
            if (old == null) System.clearProperty("abzmdbzb.legacy.dir") else System.setProperty("abzmdbzb.legacy.dir", old)
            dir.deleteRecursively()
        }
    }

    @Test
    fun invalidToolCandidateCannotWinOrLeakBeforeValidation() = runBlocking {
        val dir = Files.createTempDirectory("abz-auto-invalid").toFile()
        val old = System.getProperty("abzmdbzb.legacy.dir")
        val mock = MockUpstream()
        var server: ServerController? = null
        try {
            File(dir, "auto_route.json").writeText(
                """{"preference":["bad","good"],"flagship_models":["*"],"specified_model_fallback":false,"race":{"keys":2}}"""
            )
            System.setProperty("abzmdbzb.legacy.dir", dir.absolutePath)
            tempConfig(dir, mock.port, listOf("bad","good"))
            mock.chatHandler = { model, _ ->
                if (model == "bad") MockReply.Sse(toolSseFrames(model).map { it.replace("city", "wrong") })
                else MockReply.Sse(toolSseFrames(model), delayMs = 90)
            }
            server = startLocalServer(dir, { it.copy(autoRaceCandidates = 2, maxUpstreamAttempts = 2) })
            val spec = com.abzmdbzb.chat.core.protocol.ToolSpec("get_weather", "", Json.parseToJsonElement("""{"type":"object","required":["city"]}""").jsonObject)
            val events = mutableListOf<com.abzmdbzb.chat.core.protocol.ChatDelta>()
            val inputs = listOf(ChatMessage(role = Role.USER, content = "test"))
            val result = server.chat("auto", inputs, tools = listOf(spec), onDelta = { events.add(it) })
            assertTrue(result.success, result.error)
            assertEquals("good", result.model)
            assertEquals(1, result.toolCalls.size)
            assertEquals(1, events.flatMap { it.toolCalls }.size)
            assertTrue(events.all { it.actualModel == "good" })
            assertTrue(server.diagnostics.invalidTools("bad") > 0)
            assertEquals(0, server.diagnostics.invalidTools("good"))
            assertEquals(2, mock.chatBodies.size)
            val failed = server.chat("bad", inputs, tools = listOf(spec))
            assertTrue(!failed.success && failed.toolCalls.isEmpty())
            assertTrue(mock.chatBodies.drop(2).none { it.contains("good") })
        } finally {
            server?.shutdown()
            mock.stop()
            if (old == null) System.clearProperty("abzmdbzb.legacy.dir") else System.setProperty("abzmdbzb.legacy.dir", old)
            dir.deleteRecursively()
        }
    }

    @Test
    fun selectedAutoAttemptMustNotSwitchAfterReasoningOrAnInvalidTool() = runBlocking {
        val dir = Files.createTempDirectory("abz-auto-partial").toFile()
        val old = System.getProperty("abzmdbzb.legacy.dir")
        val mock = MockUpstream()
        var server: ServerController? = null
        try {
            File(dir, "auto_route.json").writeText("""{"preference":["a","b"],"flagship_models":["a"],"fallback_models":["b"],"race":{"keys":1}}""")
            System.setProperty("abzmdbzb.legacy.dir", dir.absolutePath)
            tempConfig(dir, mock.port, listOf("a","b"))
            mock.chatHandler = { model, _ ->
                val thinking = """{"choices":[{"delta":{"reasoning_content":"first"}}]}"""
                MockReply.Sse(listOf(thinking) + toolSseFrames(model))
            }
            server = startLocalServer(dir, { it.copy(autoRaceCandidates = 1) })
            val deltas = mutableListOf<com.abzmdbzb.chat.core.protocol.ChatDelta>()
            val result = server.chat("auto", listOf(ChatMessage(role = Role.USER, content = "test")), onDelta = { deltas.add(it) })
            assertTrue(!result.success && result.toolCalls.isEmpty())
            assertEquals("first", result.reasoning)
            assertEquals("first", deltas.joinToString("") { it.reasoning })
            assertTrue(deltas.none { it.toolCalls.isNotEmpty() })
            assertEquals(1, mock.chatBodies.size)
        } finally {
            server?.shutdown()
            mock.stop()
            if (old == null) System.clearProperty("abzmdbzb.legacy.dir") else System.setProperty("abzmdbzb.legacy.dir", old)
            dir.deleteRecursively()
        }
    }

    @Test
    fun explicitStreamingCapabilitySurvivesRefreshAndRestartAndControlsActualWireMethod() = runBlocking {
        val dir = Files.createTempDirectory("abz-auto-non-stream").toFile()
        val mock = MockUpstream()
        var server: ServerController? = null
        try {
            tempConfig(dir, mock.port, listOf("whole"))
            writeAutoRoute(dir, "whole")
            mock.modelsBody = """{"data":[{"id":"whole","supports_streaming":false}]}"""
            mock.chatHandler = { model, stream ->
                if (stream) MockReply.Error(400, "only full replies") else MockReply.Text("complete $model")
            }
            server = startLocalServer(dir)
            server.automation.runDiscoveryNow()
            assertEquals(false, server.automation.modelRecord("whole")?.streaming)
            mock.modelsBody = """{"data":[{"id":"whole"}]}"""
            server.automation.runDiscoveryNow()
            server.shutdown()
            server = startLocalServer(dir)
            assertEquals(false, server.automation.modelRecord("whole")?.streaming)
            val deltas = mutableListOf<String>()
            val result = server.chat("auto", listOf(ChatMessage(role = Role.USER, content = "ask")), onDelta = { deltas.add(it.content) })
            assertTrue(result.success, result.error)
            assertEquals("complete whole", deltas.joinToString(""))
            assertEquals("false", Json.parseToJsonElement(mock.chatBodies.single()).jsonObject["stream"].toString())
            mock.modelsBody = """{"data":[{"id":"whole","capabilities":{"streaming":true}}]}"""
            server.automation.runDiscoveryNow()
            assertEquals(true, server.automation.modelRecord("whole")?.streaming)
            mock.chatHandler = { model, _ -> MockReply.Sse(sseFrames("streamed", model)) }
            assertTrue(server.chat("whole", listOf(ChatMessage(role = Role.USER, content = "ask"))).success)
            assertEquals("true", Json.parseToJsonElement(mock.chatBodies.last()).jsonObject["stream"].toString())
        } finally {
            server?.shutdown()
            mock.stop()
            dir.deleteRecursively()
        }
    }

    @Test
    fun openAiAndAnthropicAutoTranslateEffortBudgetSwitchAndOutputOnBothResponseModes() = runBlocking {
        val dir = Files.createTempDirectory("abz-auto-ingress").toFile()
        val mock = MockUpstream()
        var server: ServerController? = null
        try {
            tempConfig(dir, mock.port, listOf("think"))
            writeAutoRoute(dir, "think")
            val spec = RemoteModelReasoning(true, "top_enum", "reasoning_effort", listOf("none","low","high"),
                canDisable = true, budgetField = "reasoning_budget", budgetMax = 2048)
            ModelRegistryStore(dir.absolutePath).saveRegistry(listOf(
                ModelCapabilityRecord("think", "p1", source = "manual", reasoning = true, reasoningSpec = spec),
            ))
            server = startLocalServer(dir)
            val base = "http://127.0.0.1:${server.serverSettings.port}/v1"
            val http = createHttpTransport()
            for (stream in listOf(true, false)) {
                val common = """"model":"auto","stream":$stream,"messages":[{"role":"user","content":"ask"}]"""
                for ((endpoint, params, expected) in listOf(
                    Triple("chat/completions", """"max_completion_tokens":4096,"reasoning_effort":"high","reasoning_budget":3000""", "high" to "2048"),
                    Triple("chat/completions", """"max_tokens":4096,"chat_template_kwargs":{"enable_thinking":false}""", "none" to null),
                    Triple("messages", """"max_tokens":4096,"thinking":{"type":"enabled","budget_tokens":1536},"output_config":{"effort":"high"}""", "high" to "1536"),
                    Triple("messages", """"max_tokens":4096,"thinking":{"type":"disabled"}""", "none" to null),
                )) {
                    val result = http.execute(HttpRequest("$base/$endpoint", body = "{$common,$params}"))
                    assertEquals(200, result.code, result.body)
                    val sent = Json.parseToJsonElement(mock.chatBodies.last()).jsonObject
                    assertEquals("think", sent["model"]?.jsonPrimitive?.content)
                    assertEquals("4096", sent["max_tokens"]?.jsonPrimitive?.content)
                    assertEquals(expected.first, sent["reasoning_effort"]?.jsonPrimitive?.content)
                    assertEquals(expected.second, sent["reasoning_budget"]?.jsonPrimitive?.content)
                    assertTrue("thinking" !in sent && "chat_template_kwargs" !in sent)
                }
            }
            assertEquals(8, mock.chatBodies.size)
        } finally {
            server?.shutdown()
            mock.stop()
            dir.deleteRecursively()
        }
    }

    @Test
    fun ambiguousOrDuplicateToolReceiptsAndConflictingLimitsFailBeforeDispatch() = runBlocking {
        val dir = Files.createTempDirectory("abz-tool-history").toFile()
        val mock = MockUpstream()
        var server: ServerController? = null
        try {
            tempConfig(dir, mock.port, listOf("one"))
            writeAutoRoute(dir, "one")
            server = startLocalServer(dir)
            val base = "http://127.0.0.1:${server.serverSettings.port}/v1"
            val http = createHttpTransport()
            val assistant = """{"role":"assistant","tool_calls":[{"id":"a","function":{"name":"get","arguments":"{}"}},{"id":"b","function":{"name":"get","arguments":"{}"}}]}"""
            val receipt = """{"role":"tool","tool_call_id":"a","content":"result"}"""
            for (body in listOf(
                """{"model":"one","messages":[$assistant,$receipt,$receipt]}""",
                """{"model":"one","messages":[$assistant,{"role":"tool","name":"get","content":"result"}]}""",
                """{"model":"one","messages":[{"role":"user","content":"hi"}],"max_tokens":64,"max_completion_tokens":256}""",
                """{"model":"one","messages":[{"role":"user","content":"hi"}],"max_tokens":-1}""",
            )) assertEquals(400, http.execute(HttpRequest("$base/chat/completions", body = body)).code)
            val invalid = http.execute(HttpRequest("$base/messages", body =
                """{"model":"one","messages":[{"role":"user","content":[{"type":"tool_result","tool_use_id":"unknown","content":"x"}]}],"max_tokens":64}"""))
            assertEquals(400, invalid.code)
            val native = server.chat("auto", listOf(ChatMessage(role = Role.TOOL, toolCallId = "lost", content = "x")))
            assertTrue(!native.success)
            assertEquals(0, native.attempts)
            assertEquals(0, mock.chatBodies.size)
            assertEquals(0, server.engine.scheduler.stats.totalFailures)
        } finally {
            server?.shutdown()
            mock.stop()
            dir.deleteRecursively()
        }
    }

    @Test
    fun temporaryDenialsExpireWithoutChangingManualOrDiscoveredCapabilities() {
        val dir = Files.createTempDirectory("abz-denial-recovery").toFile()
        val mock = MockUpstream()
        var server: ServerController? = null
        try {
            tempConfig(dir, mock.port, listOf("live", "manual", "expired"))
            val registry = ModelRegistryStore(dir.absolutePath)
            val now = nowMillis()
            val declared = ModelCapabilityRecord("live", "p1", vision = true, tools = true, upstreamFields = setOf("vision", "tools"))
            registry.saveRegistry(listOf(declared, declared.copy(modelId = "manual", source = "manual"),
                declared.copy(modelId = "expired", learnedCaps = mapOf("vision" to false, "tools" to false),
                    learnedAt = now - CapabilityLearner.LEARNED_TTL_MS - 1000)))
            server = ServerController(dir.absolutePath, autoStart = false)
            val automation = server.automation
            for (status in listOf(0, 401, 403, 429, 502)) {
                automation.onUpstreamError("live", "model does not support image input", status)
            }
            assertTrue(automation.modelRecord("live")!!.denialCounts.isEmpty())
            repeat(3) {
                automation.onUpstreamError("live", "model does not support image input", 422)
                automation.onUpstreamError("manual", "model does not support image input", 400)
            }
            assertEquals(false, automation.modelRecord("live")!!.vision)
            assertEquals(true, automation.modelRecord("manual")!!.vision)
            val stored = registry.loadRegistry().first { it.modelId == "live" }
            assertEquals(true, stored.vision)
            assertEquals(false, stored.capability("vision", now))
            assertEquals(true, stored.capability("vision", stored.learnedAt + CapabilityLearner.LEARNED_TTL_MS + 1))
            automation.onUpstreamSuccess("expired", setOf("tools"))
            assertEquals(true, automation.modelRecord("expired")!!.capability("vision", nowMillis()))
            assertTrue(automation.modelRecord("expired")!!.learnedCaps.isEmpty())
            automation.onUpstreamSuccess("live", setOf("vision"))
            assertEquals(true, automation.modelRecord("live")!!.vision)
        } finally {
            server?.shutdown()
            mock.stop()
            dir.deleteRecursively()
        }
    }

    @Test
    fun autoCompletesTwoToolTurnsThroughEachUpstreamProtocolOverHttp() = runBlocking {
        val transports = createHttpTransport()
        for (protocol in ProtocolType.entries) {
            val dir = Files.createTempDirectory("abz-auto-vendor").toFile()
            val mock = MockUpstream()
            var server: ServerController? = null
            try {
                val traffic = java.util.concurrent.CopyOnWriteArrayList<String>()
                mock.server.createContext("/test") { ex ->
                    traffic.add(ex.requestBody.readBytes().toString(Charsets.UTF_8))
                    val first = traffic.size == 1
                    val payload = when (protocol) {
                        ProtocolType.OPENAI -> if (first)
                            """{"choices":[{"message":{"role":"assistant","reasoning_content":"state-1","tool_calls":[{"id":"c1","function":{"name":"lookup","arguments":"{}"}}]},"finish_reason":"tool_calls"}]}"""
                            else """{"choices":[{"message":{"content":"ok"},"finish_reason":"stop"}]}"""
                        ProtocolType.ANTHROPIC -> if (first)
                            """{"type":"message","content":[{"type":"tool_use","id":"c1","name":"lookup","input":{}}],"stop_reason":"tool_use"}"""
                            else """{"type":"message","content":[{"type":"text","text":"ok"}],"stop_reason":"end_turn"}"""
                        ProtocolType.GEMINI -> if (first)
                            """{"candidates":[{"content":{"parts":[{"functionCall":{"id":"c1","name":"lookup","args":{}}}]},"finishReason":"STOP"}]}"""
                            else """{"candidates":[{"content":{"parts":[{"text":"ok"}]},"finishReason":"STOP"}]}"""
                        ProtocolType.OLLAMA -> if (first)
                            """{"message":{"tool_calls":[{"id":"c1","function":{"name":"lookup","arguments":{}}}]},"done":true}"""
                            else """{"message":{"content":"ok"},"done":true}"""
                    }
                    val wire = if (protocol == ProtocolType.OLLAMA) payload else payload.replaceFirst("{", "{\n")
                    val bytes = wire.toByteArray()
                    ex.responseHeaders.set("Content-Type", "application/json; charset=utf-8")
                    ex.sendResponseHeaders(200, bytes.size.toLong())
                    ex.responseBody.use { it.write(bytes) }
                }
                ConfigStore(dir.absolutePath).save(GatewayConfig(providers = listOf(
                    ProviderConfig(id = "one", protocol = protocol, baseUrl = "http://127.0.0.1:${mock.port}/test",
                        keys = listOf(KeyConfig(id = "a", apiKey = "test")), models = listOf("candidate"))
                )))
                ModelRegistryStore(dir.absolutePath).saveRegistry(listOf(ModelCapabilityRecord(
                    modelId = "candidate", providerId = "one", tools = true, maxOutputTokens = 4096,
                    reasoningSpec = RemoteModelReasoning(true, "top_enum", "reasoning_effort", listOf("low","high")),
                )))
                writeAutoRoute(dir, "candidate")
                server = startLocalServer(dir)
                val url = "http://127.0.0.1:${server.serverSettings.port}/v1/chat/completions"
                val common = """"model":"auto","max_completion_tokens":2048,"reasoning_effort":"high","reasoning_budget":1536,"tools":[{"type":"function","function":{"name":"lookup","parameters":{"type":"object"}}}]"""
                val user = """{"role":"user","content":"test"}"""
                suspend fun ask(history: String): kotlinx.serialization.json.JsonObject {
                    val result = transports.execute(HttpRequest(url, body = """{$common,"messages":[$history]}"""))
                    assertEquals(200, result.code, "$protocol ${result.body}")
                    val root = Json.parseToJsonElement(result.body).jsonObject
                    assertEquals("candidate", root.getValue("model").jsonPrimitive.content)
                    return (root.getValue("choices") as kotlinx.serialization.json.JsonArray).single().jsonObject.getValue("message").jsonObject
                }
                val assistant = ask(user)
                assertTrue(assistant.toString().contains("\"id\":\"c1\""), "$protocol $assistant")
                val answer = ask("""$user,$assistant,{"role":"tool","tool_call_id":"c1","content":"receipt-1"}""")
                assertEquals("ok", answer.getValue("content").jsonPrimitive.content)
                assertEquals(2, traffic.size)
                assertEquals(1, traffic.last().split("receipt-1").size - 1, protocol.name)
                val firstWire = traffic.first()
                val secondWire = traffic.last()
                when (protocol) {
                    ProtocolType.OPENAI -> {
                        assertTrue(firstWire.contains("\"reasoning_effort\":\"high\""))
                        assertTrue("reasoning_budget" !in firstWire)
                        assertTrue(secondWire.contains("\"tool_call_id\":\"c1\""))
                        assertTrue(secondWire.contains("\"reasoning_content\":\"state-1\""))
                    }
                    ProtocolType.ANTHROPIC -> {
                        assertTrue(firstWire.contains("\"max_tokens\":2048"))
                        assertTrue(firstWire.contains("\"budget_tokens\":1536"), firstWire)
                        assertTrue(secondWire.contains("\"tool_use_id\":\"c1\""))
                    }
                    ProtocolType.GEMINI -> {
                        assertTrue(firstWire.contains("\"maxOutputTokens\":2048"))
                        assertTrue(firstWire.contains("\"thinkingBudget\":1536"), firstWire)
                        assertTrue(secondWire.contains("functionResponse"))
                        assertEquals(2, secondWire.split("\"id\":\"c1\"").size - 1)
                    }
                    ProtocolType.OLLAMA -> {
                        assertTrue(firstWire.contains("\"num_predict\":2048"))
                        assertTrue(secondWire.contains("\"tool_name\":\"lookup\""))
                    }
                }
            } finally {
                server?.shutdown()
                mock.stop()
                dir.deleteRecursively()
            }
        }
    }

    @Test
    fun twoThreeWayRacesReachOneHostBeforeAnyCandidateReturns() = runBlocking {
        val dir = Files.createTempDirectory("abz-host-limit").toFile()
        val mock = MockUpstream()
        var server: ServerController? = null
        val gate = java.util.concurrent.CountDownLatch(1)
        try {
            tempConfig(dir, mock.port, listOf("strong", "mid", "fast"))
            writeAutoRoute(dir, "strong", "mid", "fast")
            mock.chatHandler = { model, _ ->
                gate.await(5, java.util.concurrent.TimeUnit.SECONDS)
                MockReply.Sse(sseFrames(model, model))
            }
            server = startLocalServer(dir, { it.copy(maxConcurrentChats = 2, autoRaceCandidates = 3, maxUpstreamAttempts = 3) })
            val calls = List(2) { async { server.chat("auto", listOf(ChatMessage(role = Role.USER, content = "test"))) } }
            kotlinx.coroutines.withTimeoutOrNull(2500) { while (mock.chatBodies.size < 6) delay(20) }
            val started = mock.chatBodies.size
            gate.countDown()
            for (call in calls) {
                val r = call.await()
                assertTrue(r.success, r.error)
                assertEquals(3, r.attempts)
            }
            assertEquals(6, started)
            assertEquals(6, mock.chatBodies.size)
        } finally {
            gate.countDown()
            server?.shutdown()
            mock.stop()
            dir.deleteRecursively()
        }
    }

    @Test
    fun fullResponseModelCannotHoldAChatSlotPastTheServerDeadline() = runBlocking {
        val dir = Files.createTempDirectory("abz-full-deadline").toFile()
        val mock = MockUpstream()
        var server: ServerController? = null
        try {
            tempConfig(dir, mock.port, listOf("whole"))
            ModelRegistryStore(dir.absolutePath).saveRegistry(listOf(
                ModelCapabilityRecord("whole", "p1", source = "manual", streaming = false)
            ))
            mock.chatHandler = { _, _ ->
                Thread.sleep(3500)
                MockReply.Text("late")
            }
            server = startLocalServer(dir, { it.copy(maxConcurrentChats = 1, requestTimeoutSec = 1) })
            val start = nowMillis()
            val reply = server.chat("whole", listOf(ChatMessage(role = Role.USER, content = "test")))
            val elapsed = nowMillis() - start
            assertTrue(elapsed < 2500, "超时后仍在等待上游，耗时 $elapsed ms")
            assertTrue(!reply.success && reply.error.orEmpty().contains("总时限"))
            assertEquals(1, mock.chatBodies.size)
            assertTrue(server.engine.scheduler.snapshotBuckets(emptyList()).all { it.inflight == 0 && it.totalFailures == 0 })
        } finally {
            server?.shutdown()
            mock.stop()
            dir.deleteRecursively()
        }
    }

    @Test
    fun nativeProviderCatalogLimitsUseTheSameIdsAsTheChatApi() = runBlocking {
        val dir = Files.createTempDirectory("abz-native-limits").toFile()
        val mock = MockUpstream()
        var server: ServerController? = null
        try {
            mock.modelsBody = """{"data":[{"id":"claude-sample","max_input_tokens":500,"max_tokens":4096}]}"""
            mock.server.createContext("/v1beta/models") { ex ->
                val bytes = """{"models":[{"name":"models/gemini-sample","inputTokenLimit":600,"outputTokenLimit":8192}]}""".toByteArray()
                ex.responseHeaders.set("Content-Type", "application/json")
                ex.sendResponseHeaders(200, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            }
            val base = "http://127.0.0.1:${mock.port}"
            val provider = ProviderConfig(id = "a", name = "native", baseUrl = base, protocol = ProtocolType.ANTHROPIC,
                models = listOf("claude-sample"), keys = listOf(KeyConfig(id = "a1", apiKey = "test")))
            ConfigStore(dir.absolutePath).save(GatewayConfig(providers = listOf(provider,
                provider.copy(id = "g", protocol = ProtocolType.GEMINI, models = listOf("g/gemini-sample"), upstreamModelStripPrefix = "g/"))))
            server = startLocalServer(dir)
            assertEquals(2, server.automation.runDiscoveryNow().providersOk)
            val entries = server.remoteModels().associateBy { it.id }
            assertEquals(4096, entries.getValue("claude-sample").maxOutputTokens)
            assertEquals(8192, entries.getValue("g/gemini-sample").maxOutputTokens)
            val catalog = createHttpTransport().execute(HttpRequest("http://127.0.0.1:${server.serverSettings.port}/v1/models", "GET"))
            val native = createHttpTransport().execute(HttpRequest("http://127.0.0.1:${server.serverSettings.port}/api/models", "GET"))
            val cards = Json.parseToJsonElement(native.body).jsonObject.getValue("models") as kotlinx.serialization.json.JsonArray
            val models = Json.parseToJsonElement(catalog.body).jsonObject.getValue("data") as kotlinx.serialization.json.JsonArray
            val limits = models.associate { it.jsonObject["id"]!!.jsonPrimitive.content to it.jsonObject["max_input_tokens"]?.jsonPrimitive?.content }
            assertEquals("500", limits["claude-sample"])
            assertEquals("600", limits["g/gemini-sample"])
            assertEquals(limits, cards.associate { it.jsonObject["id"]!!.jsonPrimitive.content to it.jsonObject["maxInputTokens"]?.jsonPrimitive?.content })
            val tooLong = listOf(ChatMessage(role = Role.USER, content = "x".repeat(8000)))
            for (id in listOf("claude-sample", "g/gemini-sample","auto")) {
                val reply = server.chat(id, tooLong)
                assertTrue(!reply.success)
                assertEquals(0, reply.attempts)
            }
        } finally {
            server?.shutdown()
            mock.stop()
            dir.deleteRecursively()
        }
    }

    @Test
    fun explicitOutputCeilingIsClampedTheSameForAutoAndSpecifiedRequests() = runBlocking {
        val dir = Files.createTempDirectory("abz-auto-limit-clamp").toFile()
        val mock = MockUpstream()
        var server: ServerController? = null
        try {
            tempConfig(dir, mock.port, listOf("small"))
            writeAutoRoute(dir, "small")
            ModelRegistryStore(dir.absolutePath).saveRegistry(listOf(
                ModelCapabilityRecord("small", "p1", source = "manual", contextLength = 512, maxOutputTokens = 200)
            ))
            server = startLocalServer(dir)
            val url = "http://127.0.0.1:${server.serverSettings.port}/v1/chat/completions"
            val http = createHttpTransport()
            for (id in listOf("small", "auto")) {
                val result = http.execute(HttpRequest(url, body =
                    """{"model":"$id","max_tokens":4096,"messages":[{"role":"user","content":"hello"}]}"""))
                assertEquals(200, result.code, result.body)
                assertEquals("200", Json.parseToJsonElement(mock.chatBodies.last()).jsonObject["max_tokens"].toString())
            }
            server.updateSettings(server.config.settings.copy(systemPrompt = "s".repeat(6000)))
            for (id in listOf("small", "auto")) {
                val reply = server.chat(id, listOf(ChatMessage(role = Role.USER, content = "hello")))
                assertEquals(0, reply.attempts, id)
                assertTrue(!reply.success)
            }
            assertEquals(2, mock.chatBodies.size)
        } finally {
            server?.shutdown()
            mock.stop()
            dir.deleteRecursively()
        }
    }

    @Test
    fun nativeClaudeCapabilitiesChooseAdaptiveOrExplicitBudgetWithoutMixingThem() = runBlocking {
        val dir = Files.createTempDirectory("abz-claude-adaptive").toFile()
        val mock = MockUpstream()
        var server: ServerController? = null
        try {
            mock.modelsBody = """{"data":[{"id":"native","max_tokens":8192,"capabilities":{
                "image_input":{"supported":true},
                "effort":{"supported":true,"low":{"supported":true},"medium":{"supported":false},"high":{"supported":true}},
                "thinking":{"supported":true,"types":{"adaptive":{"supported":true},"enabled":{"supported":true},"disabled":{"supported":true}}}
            }}]}"""
            mock.server.createContext("/v1/messages") { ex ->
                mock.chatBodies.add(ex.requestBody.readBytes().toString(Charsets.UTF_8))
                val reply = """{"type":"message","content":[{"type":"text","text":"ok"}],"stop_reason":"end_turn"}""".toByteArray()
                ex.responseHeaders.set("Content-Type", "application/json")
                ex.sendResponseHeaders(200, reply.size.toLong())
                ex.responseBody.use { it.write(reply) }
            }
            val provider = ProviderConfig(id = "a", protocol = ProtocolType.ANTHROPIC, baseUrl = "http://127.0.0.1:${mock.port}",
                models = listOf("native"), keys = listOf(KeyConfig(id = "k", apiKey = "test")))
            ConfigStore(dir.absolutePath).save(GatewayConfig(providers = listOf(provider)))
            writeAutoRoute(dir, "native")
            server = startLocalServer(dir)
            assertEquals(1, server.automation.runDiscoveryNow().providersOk)
            val meta = server.remoteModels().single()
            assertEquals(true, meta.vision)
            assertEquals(listOf("low", "high"), meta.reasoning?.tiers)
            assertEquals(true, meta.reasoning?.canDisable)
            val url = "http://127.0.0.1:${server.serverSettings.port}/v1/messages"
            val http = createHttpTransport()
            suspend fun send(params: String, stream: Boolean): kotlinx.serialization.json.JsonObject {
                val request = """{"model":"auto","messages":[{"role":"user","content":"test"}],"max_tokens":4096,"stream":$stream,$params}"""
                val reply = http.execute(HttpRequest(url, body = request))
                assertEquals(200, reply.code, reply.body)
                return Json.parseToJsonElement(mock.chatBodies.last()).jsonObject
            }
            for (stream in listOf(false, true)) {
                val adaptive = send(""""thinking":{"type":"adaptive"},"output_config":{"effort":"high"}""", stream)
                assertEquals("""{"type":"adaptive"}""", adaptive["thinking"].toString())
                assertEquals("""{"effort":"high"}""", adaptive["output_config"].toString())
                val default = send(""""thinking":{"type":"adaptive"}""", stream)
                assertEquals("""{"type":"adaptive"}""", default["thinking"].toString())
                assertTrue("output_config" !in default)
                val fixed = send(""""thinking":{"type":"enabled","budget_tokens":1536}""", stream)
                assertEquals("1536", fixed["thinking"]?.jsonObject?.get("budget_tokens").toString())
                assertTrue("output_config" !in fixed)
                val off = send(""""thinking":{"type":"disabled"}""", stream)
                assertEquals("""{"type":"disabled"}""", off["thinking"].toString())
                assertTrue("output_config" !in off)
            }
            assertEquals(8, mock.chatBodies.size)
        } finally {
            server?.shutdown()
            mock.stop()
            dir.deleteRecursively()
        }
    }

    @Test
    fun controlFieldsCarryAcrossBothCompatibilityEntrancesAndBothResponseModes() = runBlocking {
        val dir = Files.createTempDirectory("abz-request-controls").toFile()
        val mock = MockUpstream()
        var server: ServerController? = null
        try {
            tempConfig(dir, mock.port, listOf("m"))
            writeAutoRoute(dir, "m")
            server = startLocalServer(dir)
            val base = "http://127.0.0.1:${server.serverSettings.port}/v1"
            val http = createHttpTransport()
            val schema = """{"type":"object","properties":{"n":{"type":"integer"}},"required":["n"],"additionalProperties":false}"""
            for (stream in listOf(false, true)) for (claude in listOf(true, false)) {
                val endpoint = if (claude) "messages" else "chat/completions"
                val stop = if (claude) """"stop_sequences":["END"]""" else """"stop":"END""""
                val common = """"model":"auto","stream":$stream,"top_p":0.6,"max_tokens":1000,$stop,"messages":[{"role":"user","content":"test"}]"""
                val requireTool = if (claude)
                    """"tools":[{"name":"get_weather","input_schema":{"type":"object"}}],"tool_choice":{"type":"tool","name":"get_weather","disable_parallel_tool_use":true}"""
                else
                    """"tools":[{"type":"function","function":{"name":"get_weather","parameters":{"type":"object"}}}],"tool_choice":"required","parallel_tool_calls":false"""
                mock.chatHandler = { model, _ -> MockReply.Sse(toolSseFrames(model)) }
                val result = http.execute(HttpRequest("$base/$endpoint", body = "{$common,$requireTool}"))
                assertEquals(200, result.code, result.body)
                assertTrue(result.body.contains("get_weather"))
                val body = Json.parseToJsonElement(mock.chatBodies.last()).jsonObject
                assertEquals("0.6", body["top_p"].toString())
                assertEquals("""["END"]""", body["stop"].toString())
                assertEquals("false", body["parallel_tool_calls"].toString())
                if (claude) assertEquals("get_weather", body["tool_choice"]?.jsonObject?.get("function")?.jsonObject?.get("name")?.jsonPrimitive?.content)
                else assertEquals("required", body["tool_choice"]?.jsonPrimitive?.content)
                mock.chatHandler = { model, _ -> MockReply.Sse(sseFrames("""{\"n\":1}""", model)) }
                val fmt = if (claude) """"output_config":{"format":{"type":"json_schema","schema":$schema}}"""
                    else """"response_format":{"type":"json_schema","json_schema":{"name":"count","strict":true,"schema":$schema}}"""
                val generated = http.execute(HttpRequest("$base/$endpoint", body = "{$common,$fmt}"))
                assertEquals(200, generated.code, generated.body)
                val format = Json.parseToJsonElement(mock.chatBodies.last()).jsonObject.getValue("response_format").jsonObject
                assertEquals("json_schema", format["type"]?.jsonPrimitive?.content)
                assertEquals(schema, format["json_schema"]?.jsonObject?.get("schema").toString())
                assertEquals("true", format["json_schema"]?.jsonObject?.get("strict").toString())
            }
            assertEquals(8, mock.chatBodies.size)
        } finally {
            server?.shutdown()
            mock.stop()
            dir.deleteRecursively()
        }
    }

    @Test
    fun invalidChoicesAndImpossibleFormatsFailBeforeConsumingAnyAttempts() = runBlocking {
        val dir = Files.createTempDirectory("abz-controls-validate").toFile()
        val mock = MockUpstream()
        var server: ServerController? = null
        try {
            tempConfig(dir, mock.port, listOf("m"))
            writeAutoRoute(dir, "m")
            mock.modelsBody = """{"data":[{"id":"m","supports_tools":true,"structured_outputs":false,"json_output":false}]}"""
            server = startLocalServer(dir)
            assertEquals(1, server.automation.runDiscoveryNow().providersOk)
            val base = "http://127.0.0.1:${server.serverSettings.port}/v1"
            val http = createHttpTransport()
            for (model in listOf("m", "auto")) for (stream in listOf(true, false)) {
                val common = """"model":"$model","stream":$stream,"messages":[{"role":"user","content":"test"}]"""
                for (extra in listOf(
                    """"tool_choice":"required"""",
                    """"tool_choice":{"type":"function","function":{"name":"missing"}},"tools":[{"type":"function","function":{"name":"declared"}}]""",
                    """"tool_choice":"maybe"""",
                    """"tool_choice":"required","tools":[{"type":"function","function":{"name":"dup"}},{"type":"function","function":{"name":"dup"}}]""",
                    """"tool_choice":"required","tools":[{"type":"custom","name":"not_function"}]""",
                    """"tool_choice":"required","tools":[{"type":"function","function":{"name":"fn","parameters":"bad"}}]""",
                    """"tool_choice":{"type":"function","function":{"name":1}},"tools":[{"type":"function","function":{"name":"1"}}]""",
                    """"parallel_tool_calls":"false"""",
                    """"top_p":1.01""",
                    """"stop":[""]""",
                    """"stop":["a",4]""",
                    """"response_format":{"type":"json_object"}""",
                    """"response_format":{"type":"json_schema","json_schema":{"name":"r","schema":{"type":"object"}}}""",
                    """"response_format":{"type":"json_schema","json_schema":{"name":"r","schema":{"type":"broken"}}}""",
                )) {
                    val result = http.execute(HttpRequest("$base/chat/completions", body = "{$common,$extra}"))
                    assertEquals(400, result.code, "$extra $model $stream ${result.body}")
                    assertTrue("invalid_request_error" in result.body)
                }
                for (extra in listOf(
                    """"tool_choice":{"type":"any"}""", """"tool_choice":{"type":"tool","name":"missing"}""",
                    """"stop_sequences":"END"""", """"output_config":{"format":{"type":"json_schema","schema":{"type":"object"}}}""",
                )) {
                    val result = http.execute(HttpRequest("$base/messages", body = "{$common,$extra}"))
                    assertEquals(400, result.code, "$extra ${result.body}")
                    assertTrue("invalid_request_error" in result.body)
                }
            }
            assertTrue(mock.chatBodies.isEmpty())
        } finally {
            server?.shutdown()
            mock.stop()
            dir.deleteRecursively()
        }
    }

    @Test
    fun incompatibleAutoCandidatesAreFilteredBeforeTheAttemptBudgetAndFaultLearning() = runBlocking {
        val dir = Files.createTempDirectory("abz-controls-auto").toFile()
        val mock = MockUpstream()
        var server: ServerController? = null
        try {
            tempConfig(dir, mock.port, listOf("wrong","good"))
            writeAutoRoute(dir, "wrong", "good")
            mock.modelsBody = """{"data":[
                {"id":"wrong","supports_tools":true,"supports_tool_choice":false,"structured_outputs":false,"json_output":false},
                {"id":"good","supports_tools":true,"structured_outputs":true,"json_output":true,"parallel_tool_calls":false}
            ]}"""
            mock.chatHandler = { model, _ ->
                if (model == "wrong") MockReply.Error(400, "should not have reached me")
                else if ("tool_choice" in mock.chatBodies.last()) MockReply.Sse(toolSseFrames(model))
                else MockReply.Sse(sseFrames("""{\"ok\":true}""", model))
            }
            server = startLocalServer(dir, { it.copy(maxUpstreamAttempts = 1, autoRaceCandidates = 2) })
            assertEquals(1, server.automation.runDiscoveryNow().providersOk)
            repeat(3) { server.automation.onUpstreamError("good", "'tool_choice' is not supported", 400) }
            repeat(3) { server.automation.onUpstreamError("good", "'parallel_tool_calls' is not supported", 422) }
            assertEquals(true, server.automation.modelRecord("good")?.tools)
            val http = createHttpTransport()
            val url = "http://127.0.0.1:${server.serverSettings.port}/v1/chat/completions"
            val common = """"model":"auto","messages":[{"role":"user","content":"test"}]"""
            for (extra in listOf(
                """"response_format":{"type":"json_object"}""",
                """"response_format":{"type":"json_schema","json_schema":{"name":"r","strict":true,"schema":{"type":"object"}}}""",
                """"tool_choice":"required","parallel_tool_calls":false,"tools":[{"type":"function","function":{"name":"get_weather"}}]""",
            )) {
                val reply = http.execute(HttpRequest(url, body = "{$common,$extra}"))
                assertEquals(200, reply.code, reply.body)
                val body = Json.parseToJsonElement(mock.chatBodies.last()).jsonObject
                assertEquals("good", body["model"]?.jsonPrimitive?.content)
                assertTrue("parallel_tool_calls" !in body)
            }
            assertEquals(3, mock.chatBodies.size)
        } finally {
            server?.shutdown()
            mock.stop()
            dir.deleteRecursively()
        }
    }

    @Test
    fun invalidStructuredAnswersAndToolChoicesCannotEscapeInAnyStreamOrConsumeAllKeys() = runBlocking {
        val dir = Files.createTempDirectory("abz-constraints").toFile()
        val mock = MockUpstream()
        var server: ServerController? = null
        try {
            tempConfig(dir, mock.port, listOf("m"))
            server = startLocalServer(dir)
            val p = server.config.providers.single()
            server.updateConfig(server.config.copy(providers = listOf(p.copy(keys = (1..4).map { KeyConfig(id = "k$it", apiKey = "test") }))))
            val http = createHttpTransport()
            val url = "http://127.0.0.1:${server.serverSettings.port}/v1/chat/completions"
            val tools = """"tools":[{"type":"function","function":{"name":"get_weather"}},{"type":"function","function":{"name":"read"}}]"""
            val named = """"tool_choice":{"type":"function","function":{"name":"read"}}"""
            val schema = """"response_format":{"type":"json_schema","json_schema":{"name":"result","strict":true,"schema":{"type":"object","required":["n"],"properties":{"n":{"type":"integer"}},"additionalProperties":false}}}"""
            val parallel = listOf("""{"choices":[{"delta":{"tool_calls":[{"id":"a","index":0,"function":{"name":"read","arguments":"{}"}},{"id":"b","index":1,"function":{"name":"read","arguments":"{}"}}]},"finish_reason":"tool_calls"}]}""")
            for (stream in listOf(false, true)) {
                val common = """"model":"m","stream":$stream,"messages":[{"role":"user","content":"test"}]"""
                for ((params, frames, field) in listOf(
                    Triple("""$tools,"tool_choice":"required"""", sseFrames("discard-this"), "tool_choice"),
                    Triple("$tools,$named", toolSseFrames(), "tool_choice"),
                    Triple("""$tools,"parallel_tool_calls":false""", parallel, "parallel_tool_calls"),
                    Triple("""$tools,"tool_choice":"none"""", toolSseFrames(), "tool_choice"),
                    Triple(schema, sseFrames("""{\"n\":\"discard-this\"}"""), "response_format"),
                    Triple(schema, sseFrames("""{\"n\":1,\"extra\":\"discard-this\"}"""), "response_format"),
                    Triple(""""response_format":{"type":"json_object"}""", sseFrames("discard-this"), "response_format"),
                    Triple(""""response_format":{"type":"json_object"}""", sseFrames("[1,2]"), "response_format"),
                )) {
                    mock.chatHandler = { _, _ -> MockReply.Sse(frames) }
                    val before = mock.chatBodies.size
                    val reply = http.execute(HttpRequest(url, body = "{$common,$params}"))
                    assertEquals(502, reply.code, reply.body)
                    assertTrue(field in reply.body && "discard-this" !in reply.body && "Changsha" !in reply.body, reply.body)
                    assertEquals(before + 1, mock.chatBodies.size, field)
                }
            }
        } finally {
            server?.shutdown()
            mock.stop()
            dir.deleteRecursively()
        }
    }

    @Test
    fun autoValidatesTheWholeConstrainedAnswerBeforeCommittingAWinner() = runBlocking {
        val dir = Files.createTempDirectory("abz-validate-race").toFile()
        val mock = MockUpstream()
        var server: ServerController? = null
        try {
            tempConfig(dir, mock.port, listOf("wrong","good"))
            writeAutoRoute(dir, "wrong", "good")
            server = startLocalServer(dir, { it.copy(maxUpstreamAttempts = 2, autoRaceCandidates = 2) })
            val http = createHttpTransport()
            val url = "http://127.0.0.1:${server.serverSettings.port}/v1/chat/completions"
            val common = """"model":"auto","stream":true,"messages":[{"role":"user","content":"test"}]"""
            for (tool in listOf(false, true)) {
                mock.chatHandler = { model, _ -> when {
                    model == "wrong" -> MockReply.Sse(sseFrames("discard-this", model))
                    tool -> MockReply.Sse(toolSseFrames(model), 90)
                    else -> MockReply.Sse(listOf(sseFrames("""{\"ok\":""","good").first()) + sseFrames("true}", model), 90)
                } }
                val params = if (tool) """"tools":[{"type":"function","function":{"name":"get_weather"}}],"tool_choice":"required""""
                    else """"response_format":{"type":"json_object"}"""
                val reply = http.execute(HttpRequest(url, body = "{$common,$params}"))
                assertEquals(200, reply.code, reply.body)
                assertTrue("discard-this" !in reply.body && "good" in reply.body, reply.body)
                assertTrue((if (tool) "get_weather" else "true") in reply.body)
                assertEquals(1, reply.body.split("[DONE]").size - 1)
            }
            assertEquals(4, mock.chatBodies.size)
        } finally {
            server?.shutdown()
            mock.stop()
            dir.deleteRecursively()
        }
    }

    @Test
    fun splitStopWordsNeverLeakIntoOpenAiOrAnthropicReplies() = runBlocking {
        val dir = Files.createTempDirectory("abz-stop").toFile()
        val mock = MockUpstream()
        var server: ServerController? = null
        try {
            tempConfig(dir, mock.port, listOf("m"))
            server = startLocalServer(dir)
            val http = createHttpTransport()
            mock.chatHandler = { _, _ -> MockReply.Sse(listOf(sseFrames("hello#").first(),sseFrames("#EN").first()) + sseFrames("Ddiscard-this")) }
            for (stream in listOf(false,true)) for (claude in listOf(true, false)) {
                val url = "http://127.0.0.1:${server.serverSettings.port}/v1/" + if (claude) "messages" else "chat/completions"
                val stop = if (claude) "stop_sequences" else "stop"
                val body = """{"model":"m","messages":[{"role":"user","content":"test"}],"stream":$stream,"$stop":["##END","END"]}"""
                val result = http.execute(HttpRequest(url, body = body))
                assertEquals(200, result.code, result.body)
                assertTrue("hello" in result.body && "discard-this" !in result.body, result.body)
                if (claude) {
                    assertTrue("\"stop_reason\":\"stop_sequence\"" in result.body, result.body)
                    assertTrue("\"stop_sequence\":\"##END\"" in result.body, result.body)
                } else assertTrue("#" !in result.body)
            }
            assertEquals(4, mock.chatBodies.size)
        } finally {
            server?.shutdown()
            mock.stop()
            dir.deleteRecursively()
        }
    }

    @Test
    fun controlFieldsMapToActualAutoProtocolAndPreserveNativeParameters() = runBlocking {
        val http = createHttpTransport()
        for (protocol in ProtocolType.entries) {
            val dir = Files.createTempDirectory("abz-control-wire").toFile()
            val mock = MockUpstream()
            var server: ServerController? = null
            try {
                val traffic = java.util.concurrent.CopyOnWriteArrayList<String>()
                mock.server.createContext("/test") { ex ->
                    val body = ex.requestBody.readBytes().toString(Charsets.UTF_8)
                    traffic.add(body)
                    val tool = "\"tools\"" in body
                    val payload = when (protocol) {
                        ProtocolType.OPENAI -> if (tool)
                            """{"choices":[{"message":{"tool_calls":[{"id":"id","function":{"name":"lookup","arguments":"{}"}}]},"finish_reason":"tool_calls"}]}"""
                            else """{"choices":[{"message":{"content":"{\"ok\":true}"},"finish_reason":"stop"}]}"""
                        ProtocolType.ANTHROPIC -> if (tool)
                            """{"type":"message","content":[{"type":"tool_use","id":"id","name":"lookup","input":{}}],"stop_reason":"tool_use"}"""
                            else """{"type":"message","content":[{"type":"text","text":"{\"ok\":true}"}],"stop_reason":"stop_sequence","stop_sequence":"END"}"""
                        ProtocolType.GEMINI -> if (tool)
                            """{"candidates":[{"content":{"parts":[{"functionCall":{"id":"id","name":"lookup","args":{}}}]},"finishReason":"STOP"}]}"""
                            else """{"candidates":[{"content":{"parts":[{"text":"{\"ok\":true}"}]},"finishReason":"STOP"}]}"""
                        ProtocolType.OLLAMA -> if (tool)
                            """{"message":{"tool_calls":[{"function":{"name":"lookup","arguments":{}}}]},"done":true}"""
                            else """{"message":{"content":"{\"ok\":true}"},"done":true}"""
                    }
                    val bytes = payload.toByteArray()
                    ex.responseHeaders.set("Content-Type","application/json")
                    ex.sendResponseHeaders(200, bytes.size.toLong())
                    ex.responseBody.use { it.write(bytes) }
                }
                ConfigStore(dir.absolutePath).save(GatewayConfig(providers = listOf(
                    ProviderConfig(id = "p", protocol = protocol, baseUrl = "http://127.0.0.1:${mock.port}/test",
                        keys = listOf(KeyConfig(id = "a", apiKey = "test")), models = listOf("m"))
                )))
                ModelRegistryStore(dir.absolutePath).saveRegistry(listOf(ModelCapabilityRecord(
                    modelId = "m", providerId = "p", tools = true,
                    reasoningSpec = if (protocol == ProtocolType.ANTHROPIC) RemoteModelReasoning(
                        true, "top_enum", "reasoning_effort", listOf("medium", "high"), adaptive = true) else null,
                )))
                writeAutoRoute(dir, "m")
                server = startLocalServer(dir)
                val base = "http://127.0.0.1:${server.serverSettings.port}/v1/"
                val start = """"model":"auto","messages":[{"role":"user","content":"synthetic"}],"max_tokens":2048"""
                suspend fun ask(params: String, status: Int = 200, claude: Boolean = false): String {
                    val before = traffic.size
                    val url = base + if (claude) "messages" else "chat/completions"
                    val reply = http.execute(HttpRequest(url, body = "{$start,$params}"))
                    assertEquals(status, reply.code, "$protocol ${reply.body}")
                    assertEquals(before + if (status == 200) 1 else 0, traffic.size)
                    return reply.body
                }
                val schema = """{"type":"object","properties":{"ok":{"type":"boolean"}},"required":["ok"],"additionalProperties":false}"""
                val fmt = """"output_config":{"effort":"high","format":{"type":"json_schema","schema":$schema}}"""
                val data = ask("""$fmt,"top_p":0.5,"stop_sequences":["END"]""", claude = true)
                assertTrue("ok" in data, data)
                val formatted = Json.parseToJsonElement(traffic.last()).jsonObject
                val nested = when (protocol) {
                    ProtocolType.GEMINI -> formatted.getValue("generationConfig").jsonObject
                    ProtocolType.OLLAMA -> formatted.getValue("options").jsonObject
                    else -> formatted
                }
                val stops = when (protocol) {
                    ProtocolType.GEMINI -> "stopSequences"
                    ProtocolType.ANTHROPIC -> "stop_sequences"
                    else -> "stop"
                }
                assertEquals("""["END"]""", nested[stops].toString(), "$protocol $nested")
                assertEquals("0.5", nested[if (protocol == ProtocolType.GEMINI) "topP" else "top_p"].toString())
                val out = when (protocol) {
                    ProtocolType.OPENAI -> formatted["response_format"]?.jsonObject?.get("json_schema")?.jsonObject?.get("schema")
                    ProtocolType.ANTHROPIC -> {
                        val cfg = formatted.getValue("output_config").jsonObject
                        assertEquals("high", cfg["effort"]?.jsonPrimitive?.content)
                        assertTrue("\"stop_sequence\":\"END\"" in data, data)
                        cfg["format"]?.jsonObject?.get("schema")
                    }
                    ProtocolType.GEMINI -> {
                        assertEquals("application/json", nested["responseMimeType"]?.jsonPrimitive?.content)
                        nested["responseJsonSchema"]
                    }
                    ProtocolType.OLLAMA -> formatted["format"]
                }
                assertEquals(schema, out.toString(), "$protocol $formatted")
                val tools = """"tools":[{"type":"function","function":{"name":"lookup","parameters":{"type":"object"}}}],"parallel_tool_calls":false"""
                val named = """$tools,"tool_choice":{"type":"function","function":{"name":"lookup"}}"""
                if (protocol == ProtocolType.OLLAMA) {
                    assertTrue("tool_choice" in ask(named, 400))
                    ask("""$tools,"tool_choice":"auto"""")
                } else ask(named)
                val selected = Json.parseToJsonElement(traffic.last()).jsonObject
                val choice = selected["tool_choice"]?.jsonObject
                when (protocol) {
                    ProtocolType.OPENAI -> {
                        assertEquals("lookup", choice?.get("function")?.jsonObject?.get("name")?.jsonPrimitive?.content)
                        assertEquals("false", selected["parallel_tool_calls"].toString())
                    }
                    ProtocolType.ANTHROPIC -> {
                        assertEquals("tool", choice?.get("type")?.jsonPrimitive?.content)
                        assertEquals("lookup", choice?.get("name")?.jsonPrimitive?.content)
                        assertEquals("true", choice?.get("disable_parallel_tool_use").toString())
                        val conflict = """"tools":[{"name":"lookup","input_schema":{"type":"object"}}],"tool_choice":{"type":"any"},"thinking":{"type":"enabled","budget_tokens":1024}"""
                        assertTrue("tool_choice" in ask(conflict, 400, claude = true))
                        assertTrue("response_format" in ask(""""response_format":{"type":"json_object"}""", 400))
                    }
                    ProtocolType.GEMINI -> {
                        val cfg = selected.getValue("toolConfig").jsonObject.getValue("functionCallingConfig").jsonObject
                        assertEquals("ANY", cfg["mode"]?.jsonPrimitive?.content)
                        assertEquals("""["lookup"]""", cfg["allowedFunctionNames"].toString())
                    }
                    ProtocolType.OLLAMA -> assertTrue(choice == null && selected["tools"] != null)
                }
                ask("""$tools,"tool_choice":"none"""")
                assertTrue("\"tools\"" !in traffic.last(), traffic.last())
            } finally {
                server?.shutdown()
                mock.stop()
                dir.deleteRecursively()
            }
        }
    }

    @Test
    fun controlFieldsValidateNestedJsonAndUnsupportedSamplingBeforeDispatch() = runBlocking {
        val dir = Files.createTempDirectory("abz-json-controls").toFile()
        val mock = MockUpstream()
        var server: ServerController? = null
        try {
            tempConfig(dir, mock.port, listOf("m", "noTop"))
            writeAutoRoute(dir, "m", "noTop")
            mock.modelsBody = """{"data":[{"id":"m","supports_stop":false,"supports_top_p":true},{"id":"noTop","supports_top_p":false}]}"""
            server = startLocalServer(dir)
            assertEquals(1, server.automation.runDiscoveryNow().providersOk)
            val url = "http://127.0.0.1:${server.serverSettings.port}/v1/chat/completions"
            val http = createHttpTransport()
            val common = """"messages":[{"role":"user","content":"synthetic"}],"top_p":0.1,"stop":"END""""
            val denied = http.execute(HttpRequest(url, body = """{"model":"noTop",$common}"""))
            assertEquals(400, denied.code)
            assertTrue("top_p" in denied.body)
            assertTrue(mock.chatBodies.isEmpty())
            val defs = "$" + "defs"
            val ref = "$" + "ref"
            val schema = """{"type":"object","required":["a"],"properties":{"a":{"type":"array","minItems":1,"items":{"$ref":"#/$defs/val"}}},"$defs":{"val":{"type":["null","integer"],"minimum":1}}}"""
            val format = """{"type":"json_schema","json_schema":{"name":"result","schema":$schema}}"""
            suspend fun check(value: String, expected: Int, fmt: String = format) {
                mock.chatHandler = { _, _ -> MockReply.Text(value) }
                val result = http.execute(HttpRequest(url, body = """{"model":"auto",$common,"response_format":$fmt}"""))
                assertEquals(expected, result.code, "$value ${result.body}")
                if (expected == 200) assertTrue("END" !in result.body)
                else assertTrue("response_format" in result.body, result.body)
                val request = Json.parseToJsonElement(mock.chatBodies.last()).jsonObject
                assertTrue("stop" !in request && request["model"]?.jsonPrimitive?.content == "m")
            }
            check("""{"a":[1,null,3]}ENDafter""", 200)
            check("""{"a":[1.0]}""", 200)
            check("""{"a":[]}""", 502)
            check("""{"a":[0]}""", 502)
            check("""{"a":[true]}""", 502)
            val jsonObject = """{"type":"json_object"}"""
            for (invalid in listOf("""{"x":NaN}""", """{"x":no}""", """{"x":01}""", """{"x":+2}""", """{"x": "one","x":2}""")) {
                check(invalid, 502, jsonObject)
            }
        } finally {
            server?.shutdown()
            mock.stop()
            dir.deleteRecursively()
        }
    }

    private suspend fun withStabilityGateway(
        models: List<String>, width: Int = 1, limit: Int = 6, retries: Int = 0, keys: Int = 12,
        block: suspend (ServerController, MockUpstream, List<ChatMessage>) -> Unit,
    ) {
        val dir = Files.createTempDirectory("abz-stability").toFile()
        val mock = MockUpstream()
        var server: ServerController? = null
        try {
            val cfg = GatewayConfig()
            ConfigStore(dir.absolutePath).save(cfg.copy(settings = cfg.settings.copy(maxRetries = retries),
                providers = listOf(ProviderConfig(id = "test", baseUrl = "http://127.0.0.1:${mock.port}/v1",
                    models = models, keys = List(keys) { KeyConfig(id = "k$it", apiKey = "local-$it") }))))
            writeAutoRoute(dir, *models.toTypedArray())
            server = startLocalServer(dir, { it.copy(autoRaceCandidates = width, maxUpstreamAttempts = limit,
                discoveryEnabled = false, probeEnabled = false) })
            block(server, mock, listOf(ChatMessage(role = Role.USER, content = "synthetic")))
        } finally {
            server?.shutdown()
            mock.stop()
            dir.deleteRecursively()
        }
    }

    private suspend fun withQuotaGateway(
        hedge: Double = 0.25, limit: Int = 6,
        block: suspend (ServerController, MockUpstream, List<ChatMessage>) -> Unit,
    ) {
        val dir = Files.createTempDirectory("abz-auto-quota").toFile()
        val old = System.getProperty("abzmdbzb.legacy.dir")
        val mock = MockUpstream()
        var server: ServerController? = null
        try {
            File(dir, "auto_route.json").writeText(
                """{"preference":["strong","second","third","fourth","fifth","alternate","another"],"flagship_models":["strong","second","third","fourth","fifth"],"fallback_models":["alternate","another"],"fallback_race":true,"specified_model_fallback":false,"race":{"keys":3,"hedge_seconds":$hedge,"strength_grace_seconds":0.25,"strength_grace_max_seconds":0.55}}"""
            )
            System.setProperty("abzmdbzb.legacy.dir", dir.absolutePath)
            val cfg = GatewayConfig()
            fun provider(id: String, vararg models: String) = ProviderConfig(
                id = id, name = id, baseUrl = "http://127.0.0.1:${mock.port}/v1",
                models = models.toList(), keys = listOf(KeyConfig(id = "only", apiKey = "fixture-$id")),
            )
            ConfigStore(dir.absolutePath).save(cfg.copy(settings = cfg.settings.copy(maxRetries = 0),
                providers = listOf(provider("p1", "strong", "third", "fourth", "fifth"),
                    provider("p2", "second"), provider("p3", "alternate", "another"))))
            server = startLocalServer(dir, { it.copy(autoRaceCandidates = 3, maxUpstreamAttempts = limit,
                autoRaceTimeoutSec = 5, discoveryEnabled = false, probeEnabled = false) })
            block(server, mock, listOf(ChatMessage(role = Role.USER, content = "synthetic")))
        } finally {
            server?.shutdown()
            mock.stop()
            if (old == null) System.clearProperty("abzmdbzb.legacy.dir") else System.setProperty("abzmdbzb.legacy.dir", old)
            dir.deleteRecursively()
        }
    }

    @Test
    fun quotaHedgeIncludesAnIndependentChannelBeforeTheMainGroupTimesOut() = runBlocking {
        withQuotaGateway { server, mock, prompt ->
            val starts = java.util.concurrent.ConcurrentHashMap<String, Long>()
            val begin = nowMillis()
            mock.chatHandler = { model, _ ->
                starts[model] = nowMillis() - begin
                MockReply.Sse(sseFrames(model, model), if (model == "alternate") 0L else 2_600L)
            }
            val delivered = StringBuilder()
            val result = server.chat("auto", prompt) { delivered.append(it.content) }
            assertTrue(result.success, result.error)
            assertEquals("alternate", result.model)
            assertEquals("alternate", delivered.toString())
            assertEquals(3, result.attempts)
            assertEquals(setOf("strong", "second", "alternate"), starts.keys.toSet())
            assertTrue(starts.getValue("alternate") in 200..1_900, starts.toString())
            assertEquals(listOf("strong","second","third"), server.autoRouter.loadPlan().main)
        }
    }

    @Test
    fun quotaHedgeRefillsTheEmptySlotWithoutReusingAnExhaustedKey() = runBlocking {
        withQuotaGateway { server, mock, prompt ->
            val starts = java.util.concurrent.CopyOnWriteArrayList<String>()
            mock.chatHandler = { model, _ ->
                starts.add(model)
                when (model) {
                    "alternate" -> MockReply.Error(403, "Insufficient user quota, remaining: $0.000000")
                    "third" -> MockReply.Sse(sseFrames("recovered", model))
                    else -> MockReply.Sse(sseFrames("late", model), 2_400L)
                }
            }
            val result = server.chat("auto", prompt)
            assertTrue(result.success, result.error)
            assertEquals("third", result.model)
            assertEquals(4, result.attempts)
            assertEquals(listOf("alternate", "third"), starts.takeLast(2))
            assertEquals(0, server.chat("another", prompt).attempts)
            assertTrue("another" !in starts)
            assertTrue(result.elapsedMs < 2_000, result.elapsedMs.toString())
        }
    }

    @Test
    fun quotaHedgeRetainsStrongPriorityAndDoesNotStartForFastReplies() = runBlocking {
        withQuotaGateway(hedge = 0.65) { server, mock, prompt ->
            mock.chatHandler = { model, _ -> MockReply.Sse(sseFrames(model, model), if (model == "strong") 5 else 1_500) }
            val first = server.chat("auto", prompt)
            assertTrue(first.success && first.model == "strong", first.error)
            assertTrue(first.attempts in 1..2)
            mock.chatBodies.clear()
            mock.chatHandler = { model, _ ->
                val delay = when (model) { "strong" -> 800L; "alternate" -> 5L; else -> 2_500L }
                MockReply.Sse(sseFrames(model, model), delay)
            }
            val result = server.chat("auto", prompt)
            assertEquals("strong", result.model)
            assertTrue(mock.chatBodies.any { "\"alternate\"" in it })
            assertEquals(3, result.attempts)
        }
    }

    @Test
    fun quotaHedgeReportsBothSilentAndEmptyCandidatesWithinOneDeadline() = runBlocking {
        withQuotaGateway { server, mock, prompt ->
            mock.chatHandler = { model, _ ->
                if (model == "alternate") MockReply.Error(403, "Insufficient user quota, remaining: $0.000000 (request id: fixture)")
                else MockReply.Sse(sseFrames("late", model), 6_500L)
            }
            val result = server.chat("auto", prompt)
            val message = result.error.orEmpty()
            assertTrue(!result.success && "超时" in message && "额度不足" in message, message)
            assertTrue("fixture" !in message && "$0.000000" !in message)
            assertTrue(result.elapsedMs in 4_500L..6_400L, result.elapsedMs.toString())
            assertEquals(4, result.attempts)
            assertEquals(4, mock.chatBodies.size)
        }
    }

    @Test
    fun quotaHedgeToolContinuationKeepsPinnedModelAndUsesADifferentChannel() = runBlocking {
        withQuotaGateway { server, mock, prompt ->
            val tools = listOf(com.abzmdbzb.chat.core.protocol.ToolSpec("get_weather", "", Json.parseToJsonElement("{}").jsonObject))
            mock.chatHandler = { model, _ -> MockReply.Sse(toolSseFrames(model), if (model == "second") 15L else 2_500L) }
            val result = server.chat("auto", prompt, tools = tools, preferredModel = "third")
            assertTrue(result.success, result.error)
            assertEquals("second", result.model)
            assertEquals(2, result.attempts)
            assertEquals("get_weather", result.toolCalls.single().name)
            assertTrue(mock.chatBodies.any { "\"third\"" in it } && mock.chatBodies.none { "\"strong\"" in it })
        }
    }

    @Test
    fun quotaHedgeNeverStartsMoreAttemptsAfterPublishingAReply() = runBlocking {
        withQuotaGateway(hedge = 0.5) { server, mock, prompt ->
            val broken = """{"error":{"code":403,"message":"Insufficient user quota, remaining: $0.000000"}}"""
            mock.chatHandler = { model, _ ->
                if (model == "strong") MockReply.Sse(listOf(sseFrames("partial", model).first(), broken), frameGapMs = 90)
                else MockReply.Sse(sseFrames("other", model), 1_600L)
            }
            val delivered = StringBuilder()
            val result = server.chat("auto", prompt) { delivered.append(it.content) }
            assertTrue(!result.success && result.attempts <= 2, result.error)
            assertEquals("partial", delivered.toString())
            assertEquals("partial", result.content)
            assertTrue(mock.chatBodies.none { "\"alternate\"" in it || "\"third\"" in it })
        }
    }

    @Test
    fun quotaHedgeCapsAttemptsAndPreservesExplicitModelBoundary() = runBlocking {
        withQuotaGateway { server, mock, prompt ->
            mock.chatHandler = { _, _ -> MockReply.Error(503, "overloaded") }
            val result = server.chat("auto", prompt)
            assertTrue(!result.success && result.attempts == 6, result.error)
            assertEquals(6, mock.chatBodies.size)
            mock.chatBodies.clear()
            val specified = server.chat("another", prompt)
            assertTrue(!specified.success && specified.attempts == 1, specified.error)
            assertEquals(1, mock.chatBodies.size)
            assertTrue("\"another\"" in mock.chatBodies.single())
        }
    }

    @Test
    fun stabilityAutoAvoidsRepeatedFailuresAndRestoresOriginalPreferenceOnSuccess() = runBlocking {
        withStabilityGateway(listOf("strong", "backup")) { server, mock, prompt ->
            var healthy = false
            mock.chatHandler = { model, _ ->
                if (!healthy && model == "strong") MockReply.Error(503, "temporary")
                else MockReply.Sse(sseFrames("ok", model))
            }
            repeat(2) {
                val result = server.chat("auto", prompt)
                assertEquals("backup", result.model)
                assertEquals(2, result.attempts)
            }
            val during = server.chat("auto", prompt)
            assertEquals("backup", during.model)
            assertEquals(1, during.attempts)
            assertEquals(listOf("strong", "backup"), server.autoRouter.loadPlan().let { it.main + it.fallback })
            healthy = true
            val manual = server.chat("strong", prompt)
            assertTrue(manual.success && manual.model == "strong")
            val after = server.chat("auto", prompt)
            assertEquals("strong", after.model)
            assertEquals(1, after.attempts)
            assertEquals(7, mock.chatBodies.size)
        }
    }

    @Test
    fun stabilityAutoProtectsFallbackWhenFailingProvidersHaveManyKeys() = runBlocking {
        for (width in listOf(1, 3)) {
            val pool = List(width) { "broken$it" } + "healthy"
            withStabilityGateway(pool, width, 6, 6) { server, mock, prompt ->
                mock.chatHandler = { model, _ ->
                    if (model == "healthy") MockReply.Sse(sseFrames("ok", model)) else MockReply.Error(503, "unavailable")
                }
                val result = server.chat("auto", prompt)
                assertTrue(result.success, result.error)
                assertEquals("healthy", result.model)
                assertTrue(result.attempts in (width + 1)..6)
                assertEquals(result.attempts, mock.chatBodies.size)
                assertEquals(pool.toSet(), mock.chatBodies.map { Json.parseToJsonElement(it).jsonObject.getValue("model").jsonPrimitive.content }.toSet())
            }
        }
    }

    @Test
    fun stabilitySingleRequestCannotTripAnEntireModelByTryingManyKeys() = runBlocking {
        withStabilityGateway(listOf("strong", "backup"), limit = 5, retries = 5, keys = 40) { server, mock, prompt ->
            mock.chatHandler = { _, _ -> MockReply.Error(503, "busy") }
            val manual = server.chat("strong", prompt)
            assertTrue(!manual.success)
            assertEquals(5, manual.attempts)
            mock.chatHandler = { model, _ -> MockReply.Sse(sseFrames("ok", model)) }
            assertEquals("strong", server.chat("auto", prompt).model)
            for (status in listOf(400, 401, 403, 413, 422)) {
                mock.chatHandler = { _, _ -> MockReply.Error(status, "client") }
                repeat(2) { assertTrue(!server.chat("strong", prompt).success) }
            }
            mock.chatHandler = { model, _ -> MockReply.Sse(sseFrames("ok", model)) }
            assertEquals("strong", server.chat("auto", prompt).model)
        }
    }

    @Test
    fun stabilityAllCandidatesUnavailableDoesNotPretendContextIsTooSmall() = runBlocking {
        withStabilityGateway(listOf("strong","next"), keys = 1) { server, mock, prompt ->
            mock.chatHandler = { _, _ -> MockReply.Error(429, "limited") }
            val first = server.chat("auto", prompt)
            assertEquals(2, first.attempts)
            val next = server.chat("auto", prompt)
            assertEquals(0, next.attempts)
            assertTrue(!next.success && next.error.orEmpty().contains("冷却"), next.error)
            assertEquals(2, mock.chatBodies.size)
        }
    }

    @Test
    fun stabilityPinnedToolStepCannotForceAutoBackOntoAnUnavailableModel() = runBlocking {
        withStabilityGateway(listOf("strong","next")) { server, mock, prompt ->
            mock.chatHandler = { model, _ ->
                if (model == "strong") MockReply.Error(502, "bad gateway") else MockReply.Sse(toolSseFrames(model))
            }
            val tools = listOf(com.abzmdbzb.chat.core.protocol.ToolSpec("get_weather", "", Json.parseToJsonElement("{}").jsonObject))
            repeat(2) { server.chat("auto", prompt, tools = tools) }
            val answer = server.chat("auto", prompt, tools = tools, preferredModel = "strong")
            assertTrue(answer.success, answer.error)
            assertEquals("next", answer.model)
            assertEquals(1, answer.attempts)
            assertEquals("get_weather", answer.toolCalls.single().name)
        }
    }

    @Test
    fun stabilityBatchDeadlineCountsOnlyDispatchedSilentCandidates() = runBlocking {
        withStabilityGateway(listOf("strong","next"), width = 2, limit = 2) { server, mock, prompt ->
            server.updateServerSettings(server.serverSettings.copy(autoRaceTimeoutSec = 5, requestTimeoutSec = 15))
            mock.chatHandler = { model, _ -> MockReply.Sse(sseFrames("late", model), 5_700) }
            repeat(2) {
                val failed = server.chat("auto", prompt)
                assertEquals(2, failed.attempts)
                assertTrue(!failed.success && "超时" in failed.error.orEmpty(), failed.error)
            }
            mock.chatHandler = { model, _ -> MockReply.Sse(sseFrames("ok", model)) }
            val deferred = server.chat("auto", prompt)
            assertTrue(!deferred.success && "冷却" in deferred.error.orEmpty(), deferred.error)
            assertEquals(0, deferred.attempts)
            assertEquals(4, mock.chatBodies.size)
            assertTrue(server.chat("strong", prompt).success)
            val next = server.chat("auto", prompt)
            assertTrue(next.success && next.model == "strong")
            assertEquals(1, next.attempts)
        }
    }

    @Test
    fun stabilityLosingRacesAndClientCancellationsCannotCloseTheStrongRoute() = runBlocking {
        withStabilityGateway(listOf("strong","next"), width = 2, limit = 2) { server, mock, prompt ->
            mock.chatHandler = { model, _ -> MockReply.Sse(sseFrames("ok", model), if (model == "strong") 1_600 else 0) }
            repeat(2) { assertEquals("next", server.chat("auto", prompt).model) }
            mock.chatHandler = { model, _ -> MockReply.Sse(sseFrames("ok", model), 500) }
            repeat(2) { assertEquals(null, kotlinx.coroutines.withTimeoutOrNull(120) { server.chat("auto", prompt) }) }
            mock.chatHandler = { model, _ -> MockReply.Sse(sseFrames("ok", model), if (model == "strong") 0 else 130) }
            val result = server.chat("auto", prompt)
            assertEquals("strong", result.model)
            assertTrue(result.success, result.error)
        }
    }

    @Test
    fun stabilityOutputCapsAndToolViolationsNeverDisableOrdinaryChat() = runBlocking {
        for (reason in listOf("length", "content_filter", "invalid_tool")) {
            withStabilityGateway(listOf("strong", "backup"), keys = 3) { server, mock, prompt ->
                mock.chatHandler = { model, _ ->
                    if (reason == "invalid_tool") MockReply.Sse(toolSseFrames(model))
                    else MockReply.Sse(sseFrames("short", model).map { it.replace("\"stop\"", "\"$reason\"") })
                }
                repeat(2) {
                    val response = server.chat("strong", prompt, maxTokens = 1)
                    assertTrue(!response.success && response.toolCalls.isEmpty(), reason)
                    assertEquals(1, response.attempts)
                }
                mock.chatHandler = { model, _ -> MockReply.Sse(sseFrames("completed", model)) }
                val ordinary = server.chat("auto", prompt)
                assertEquals("strong", ordinary.model, reason)
                assertEquals("completed", ordinary.content)
            }
        }
    }

    @Test
    fun stabilityRefusedControlsAndClientDisconnectStayNeutralButBrokenStreamsCount() = runBlocking {
        withStabilityGateway(listOf("strong", "other"), keys = 6) { server, mock, prompt ->
            val controls = com.abzmdbzb.chat.core.protocol.GenerationControls(
                format = Json.parseToJsonElement("""{"type":"json_object"}""").jsonObject)
            mock.chatHandler = { model, _ -> MockReply.Sse(sseFrames("plain", model)) }
            repeat(2) {
                val rejected = server.chat("strong", prompt, controls = controls)
                assertTrue(!rejected.success && rejected.content.isEmpty())
            }
            repeat(2) {
                val cancelled = runCatching {
                    server.chat("strong", prompt, onDelta = { throw kotlinx.coroutines.CancellationException("client disconnected") })
                }
                assertTrue(cancelled.exceptionOrNull() is kotlinx.coroutines.CancellationException)
            }
            repeat(2) {
                val disconnected = runCatching {
                    server.chat("strong", prompt, onDelta = { throw java.io.IOException("response headers closed") })
                }
                assertTrue(disconnected.exceptionOrNull() is kotlinx.coroutines.CancellationException)
            }
            assertEquals("strong", server.chat("auto", prompt).model)
            mock.chatHandler = { model, _ -> if (model == "strong")
                MockReply.Sse(listOf(sseFrames("start", model).first(), "{broken"))
                else MockReply.Sse(sseFrames("other", model))
            }
            repeat(2) {
                val parts = mutableListOf<String>()
                val broken = server.chat("auto", prompt, onDelta = { parts.add(it.content) })
                assertTrue(!broken.success && broken.content == "start")
                assertEquals(listOf("start"), parts)
                assertEquals(1, broken.attempts)
            }
            val next = server.chat("auto", prompt)
            assertEquals("other", next.model)
            assertEquals(1, next.attempts)
        }
    }

    @Test
    fun stabilityNoFinalAnswerCannotCountAsRecoveryOrReplayPublishedOutput() = runBlocking {
        for (reasoningOnly in listOf(true, false)) {
            withStabilityGateway(listOf("strong", "backup"), keys = 6) { server, mock, prompt ->
                mock.chatHandler = { model, _ ->
                    if (model == "backup") MockReply.Sse(sseFrames("good", model)) else {
                        val frames = if (reasoningOnly) sseFrames("partial", model).map { it.replace("\"content\"", "\"reasoning_content\"") }
                            else sseFrames("   ", model)
                        MockReply.Sse(frames)
                    }
                }
                repeat(2) {
                    val parts = mutableListOf<String>()
                    val result = server.chat("auto", prompt, onDelta = { parts.add(it.content + it.reasoning) })
                    assertTrue(!result.success)
                    assertEquals(1, result.attempts)
                    assertEquals(listOf(if (reasoningOnly) "partial" else "   "), parts)
                }
                val next = server.chat("auto", prompt)
                assertEquals("backup", next.model)
                assertEquals("good", next.content)
                assertEquals(3, mock.chatBodies.size)
            }
        }
    }
}
