package com.abzmdbzb.chat.server

import com.abzmdbzb.chat.core.model.GatewayConfig
import com.abzmdbzb.chat.core.model.KeyConfig
import com.abzmdbzb.chat.core.model.ProviderConfig
import com.abzmdbzb.chat.core.model.ProtocolType
import com.abzmdbzb.chat.core.net.HttpRequest
import com.abzmdbzb.chat.core.net.createHttpTransport
import com.abzmdbzb.chat.core.protocol.ProtocolTranslator
import com.abzmdbzb.chat.core.store.ConfigStore
import com.abzmdbzb.chat.core.store.nowMillis
import com.abzmdbzb.chat.model.ChatAttachment
import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.Role
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.delay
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
    data class Sse(val frames: List<String>, val delayMs: Long = 0) : MockReply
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
}