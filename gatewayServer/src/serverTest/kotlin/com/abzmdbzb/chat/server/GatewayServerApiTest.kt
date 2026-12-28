package com.abzmdbzb.chat.server

import com.abzmdbzb.chat.core.model.GatewayConfig
import com.abzmdbzb.chat.core.model.KeyConfig
import com.abzmdbzb.chat.core.model.ProviderConfig
import com.abzmdbzb.chat.core.model.ProtocolType
import com.abzmdbzb.chat.core.model.AppSettings
import com.abzmdbzb.chat.core.net.createHttpTransport
import com.abzmdbzb.chat.core.protocol.ChatDelta
import com.abzmdbzb.chat.core.remote.RemoteAutoRouteSaveRequest
import com.abzmdbzb.chat.core.remote.RemoteGatewayClient
import com.abzmdbzb.chat.core.store.ConfigStore
import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.Role
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.URL
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class GatewayServerApiTest {
    private fun startMockUpstream(sseFrames: List<String>): HttpServer {
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        srv.createContext("/v1/models") { ex ->
            val body = """{"object":"list","data":[{"id":"mock-model","object":"model"}]}""".toByteArray()
            ex.responseHeaders.set("Content-Type", "application/json")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        srv.createContext("/v1/chat/completions") { ex ->
            ex.requestBody.readBytes()
            ex.responseHeaders.set("Content-Type", "text/event-stream")
            ex.sendResponseHeaders(200, 0)
            ex.responseBody.use { out ->
                for (frame in sseFrames) {
                    out.write(("data: $frame\n\n").toByteArray(Charsets.UTF_8))
                    out.flush()
                }
                out.write("data: [DONE]\n\n".toByteArray(Charsets.UTF_8))
                out.flush()
            }
        }
        srv.start()
        return srv
    }

    @Test
    fun remoteClientCanListModelsAndStreamChatThroughServerApi() = runBlocking {
        val dir = Files.createTempDirectory("abz-gateway-test").toFile()
        val mock = startMockUpstream(
            listOf(
                """{"id":"c1","object":"chat.completion.chunk","created":1,"model":"mock-model","choices":[{"index":0,"delta":{"role":"assistant","content":"你好"},"finish_reason":null}]}""",
                """{"id":"c1","object":"chat.completion.chunk","created":1,"model":"mock-model","choices":[{"index":0,"delta":{"content":"，远程网关"},"finish_reason":null}]}""",
                """{"id":"c1","object":"chat.completion.chunk","created":1,"model":"mock-model","choices":[{"index":0,"delta":{},"finish_reason":"stop"}],"usage":{"prompt_tokens":3,"completion_tokens":5,"total_tokens":8}}""",
            )
        )
        var server: ServerController? = null
        try {
            val mockPort = mock.address.port
            ConfigStore(dir.absolutePath).save(
                GatewayConfig(
                    providers = listOf(
                        ProviderConfig(
                            id = "p1",
                            name = "MockUpstream",
                            protocol = ProtocolType.OPENAI,
                            baseUrl = "http://127.0.0.1:$mockPort/v1",
                            keys = listOf(KeyConfig(id = "k1", label = "mock", apiKey = "sk-test")),
                            models = listOf("mock-model"),
                            enabled = true,
                        )
                    ),
                    defaultModel = "mock-model",
                )
            )
            val port = ServerSocket(0).use { it.localPort }
            server = ServerController(dir.absolutePath, autoStart = false)
            server.updateServerSettings("127.0.0.1", port, "secret-token")
            assertTrue(server.serverRunning, "服务端应成功监听随机端口：${server.serverError}")
            val baseUrl = "http://127.0.0.1:$port"
            val client = RemoteGatewayClient(createHttpTransport())

            // 无令牌被拒绝
            val unauthorized = client.health(baseUrl, "")
            assertTrue(unauthorized.isFailure)

            // 健康检查与模型列表
            val health = client.health(baseUrl, "secret-token")
            assertTrue(health.isSuccess, "health 失败：${health.exceptionOrNull()?.message}")
            assertEquals(1, health.getOrThrow().providers)
            assertEquals(1, health.getOrThrow().models)
            val models = client.listModels(baseUrl, "secret-token")
            assertTrue(models.isSuccess)
            assertEquals(listOf("auto", "mock-model"), models.getOrThrow().models.map { it.id })

            // 流式对话：客户端接收 delta 并拿到完整 done
            val deltas = ArrayList<String>()
            val cfg = GatewayConfig(settings = AppSettings(gatewayUrl = baseUrl, gatewayToken = "secret-token"))
            val result = client.chat(
                config = cfg,
                model = "mock-model",
                messages = listOf(ChatMessage(role = Role.USER, content = "你好")),
                onDelta = { d: ChatDelta -> if (d.content.isNotEmpty()) deltas.add(d.content) },
            )
            assertTrue(result.success, "chat 失败：${result.error}")
            assertEquals("你好，远程网关", result.content)
            assertEquals(listOf("你好", "，远程网关"), deltas)
            assertEquals("MockUpstream", result.providerName)
            assertEquals("mock", result.keyLabel)
            assertEquals(8, result.usage?.totalTokens)
            assertNotNull(result.finishReason)
            assertFalse(server.engine.scheduler.stats.totalRequests == 0, "服务端调度器应记录请求")
        } finally {
            server?.shutdown()
            mock.stop(0)
            File(dir, "gateway_config.json").delete()
            dir.deleteRecursively()
        }
    }

    @Test
    fun autoRouteConfigCanBeEditedThroughHttpApi() = runBlocking {
        val dir = Files.createTempDirectory("abz-gateway-route-test").toFile()
        val legacyDir = Files.createTempDirectory("abz-legacy-route-test").toFile()
        val oldLegacyDir = System.getProperty("abzmdbzb.legacy.dir")
        var server: ServerController? = null
        try {
            File(legacyDir, "auto_route.json").writeText(
                """
                {
                  "_说明": "保留字段",
                  "preference": ["mock-model"],
                  "flagship_models": ["mock-model"],
                  "fallback_models": [],
                  "fallback_race": false,
                  "specified_model_fallback": false,
                  "race": {"keys": 2, "hedge_seconds": 0.8, "use_vendor": false}
                }
                """.trimIndent()
            )
            System.setProperty("abzmdbzb.legacy.dir", legacyDir.absolutePath)
            ConfigStore(dir.absolutePath).save(
                GatewayConfig(
                    providers = listOf(
                        ProviderConfig(
                            id = "p1",
                            name = "MockUpstream",
                            protocol = ProtocolType.OPENAI,
                            baseUrl = "http://127.0.0.1:1/v1",
                            keys = listOf(KeyConfig(id = "k1", label = "mock", apiKey = "sk-test")),
                            models = listOf("mock-model"),
                            enabled = true,
                        )
                    ),
                    defaultModel = "mock-model",
                )
            )
            val port = ServerSocket(0).use { it.localPort }
            server = ServerController(dir.absolutePath, autoStart = false)
            server.updateServerSettings("127.0.0.1", port, "secret-token")
            val baseUrl = "http://127.0.0.1:$port"
            val client = RemoteGatewayClient(createHttpTransport())

            assertTrue(client.autoRoute(baseUrl, "").isFailure, "未授权应无法读取 Auto 路由")
            val loaded = client.autoRoute(baseUrl, "secret-token")
            assertTrue(loaded.isSuccess, "读取失败：${loaded.exceptionOrNull()?.message}")
            val info = loaded.getOrThrow()
            assertTrue(info.exists)
            assertEquals(listOf("mock-model"), info.preference)
            assertEquals(listOf("keys", "hedge_seconds", "use_vendor"), info.raceFields.map { it.key })

            val saved = client.saveAutoRoute(
                baseUrl,
                "secret-token",
                RemoteAutoRouteSaveRequest(
                    preference = listOf("mock-model", "mock-model-2"),
                    flagshipModels = listOf("mock-model-2"),
                    fallbackModels = listOf("mock-model"),
                    fallbackRace = true,
                    specifiedModelFallback = true,
                    raceValues = mapOf("keys" to "4", "hedge_seconds" to "1.5"),
                    raceBools = mapOf("use_vendor" to true),
                ),
            )
            assertTrue(saved.isSuccess, "保存失败：${saved.exceptionOrNull()?.message}")
            val after = saved.getOrThrow()
            assertEquals(listOf("mock-model", "mock-model-2"), after.preference)
            assertEquals(listOf("mock-model-2"), after.flagshipModels)
            assertEquals(listOf("mock-model"), after.fallbackModels)
            assertTrue(after.fallbackRace)
            assertTrue(after.specifiedModelFallback)
            assertEquals("4", after.raceFields.first { it.key == "keys" }.numberText)
            assertTrue(after.raceFields.first { it.key == "use_vendor" }.boolValue)
            val savedText = File(legacyDir, "auto_route.json").readText()
            assertTrue(savedText.contains("保留字段"), "未编辑的说明字段应保留")
            assertTrue(File(legacyDir, "auto_route.json.bak").isFile, "保存前应备份旧配置")
        } finally {
            server?.shutdown()
            if (oldLegacyDir == null) System.clearProperty("abzmdbzb.legacy.dir")
            else System.setProperty("abzmdbzb.legacy.dir", oldLegacyDir)
            File(dir, "gateway_config.json").delete()
            dir.deleteRecursively()
            legacyDir.deleteRecursively()
        }
    }

    @Test
    fun nativeChatInvalidModelAndMalformedAutomationRequestReturnPromptly() {
        val dir = Files.createTempDirectory("abz-gateway-invalid-test").toFile()
        var server: ServerController? = null
        try {
            ConfigStore(dir.absolutePath).save(
                GatewayConfig(
                    providers = listOf(
                        ProviderConfig(
                            id = "p1",
                            name = "MockUpstream",
                            protocol = ProtocolType.OPENAI,
                            baseUrl = "http://127.0.0.1:1/v1",
                            keys = listOf(KeyConfig(id = "k1", label = "mock", apiKey = "sk-test")),
                            models = listOf("mock-model"),
                            enabled = true,
                        )
                    ),
                    defaultModel = "mock-model",
                )
            )
            val port = ServerSocket(0).use { it.localPort }
            server = ServerController(dir.absolutePath, autoStart = false)
            server.updateServerSettings("127.0.0.1", port, "secret-token")

            fun post(path: String, body: String): Pair<Int, String> {
                val conn = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.connectTimeout = 2_000
                conn.readTimeout = 2_000
                conn.setRequestProperty("Content-Type", "application/json")
                conn.setRequestProperty("Authorization", "Bearer secret-token")
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                conn.disconnect()
                return code to text
            }

            // 原生 /api/chat 校验失败路径必须关闭响应流，否则 chunked 响应会一直挂起
            val (chatCode, chatBody) = post(
                "/api/chat",
                """{"model":"missing-model","messages":[{"role":"USER","content":"hi"}]}""",
            )
            assertEquals(200, chatCode)
            assertTrue(chatBody.contains("\"success\":false") && chatBody.contains("模型 ID"), chatBody)

            // /api/automation/run 非法 JSON 应直接 400，而不是悄悄回落成 full 重任务
            val (autoCode, autoBody) = post("/api/automation/run", "{bad")
            assertEquals(400, autoCode)
            assertTrue(autoBody.contains("bad_request"), autoBody)
        } finally {
            server?.shutdown()
            File(dir, "gateway_config.json").delete()
            dir.deleteRecursively()
        }
    }

    @Test
    fun unconfiguredAutoRouteIsReportedAndCanBeCreatedFromClientSave() = runBlocking {
        val dir = Files.createTempDirectory("abz-gateway-no-route").toFile()
        val legacyDir = Files.createTempDirectory("abz-legacy-no-route").toFile()
        val oldLegacyDir = System.getProperty("abzmdbzb.legacy.dir")
        var server: ServerController? = null
        try {
            System.setProperty("abzmdbzb.legacy.dir", legacyDir.absolutePath)
            // 旧网关目录存在（含 .env），但还没有 auto_route.json
            File(legacyDir, ".env").writeText("PG_GATEWAY_DB=\n")
            ConfigStore(dir.absolutePath).save(
                GatewayConfig(
                    providers = listOf(
                        ProviderConfig(
                            id = "p1", name = "MockUpstream", protocol = ProtocolType.OPENAI,
                            baseUrl = "http://127.0.0.1:1/v1",
                            keys = listOf(KeyConfig(id = "k1", label = "mock", apiKey = "sk-test")),
                            models = listOf("mock-model"), enabled = true,
                        )
                    ),
                    defaultModel = "mock-model",
                )
            )
            val port = ServerSocket(0).use { it.localPort }
            server = ServerController(dir.absolutePath, autoStart = false)
            server.updateServerSettings("127.0.0.1", port, "secret-token")
            val baseUrl = "http://127.0.0.1:$port"
            val client = RemoteGatewayClient(createHttpTransport())

            // 不再内置默认路由表：无 auto_route.json 时 exists=false 且不是读取错误
            val loaded = client.autoRoute(baseUrl, "secret-token").getOrThrow()
            assertTrue(!loaded.exists)
            assertEquals(null, loaded.error)
            assertTrue(loaded.preference.isEmpty() && loaded.flagshipModels.isEmpty() && loaded.fallbackModels.isEmpty())

            // auto 未配置时不回退到全部可用模型
            val unconfigured = server.chat("auto", listOf(ChatMessage(role = Role.USER, content = "hi")))
            assertTrue(!unconfigured.success && unconfigured.attempts == 0, unconfigured.error.orEmpty())
            assertTrue(unconfigured.error.orEmpty().contains("尚未配置"), unconfigured.error.orEmpty())
            assertEquals("unconfigured", server.autoRouter.loadPlan().source)

            // 客户端首次保存应能创建 auto_route.json
            val saved = client.saveAutoRoute(
                baseUrl, "secret-token",
                RemoteAutoRouteSaveRequest(
                    preference = listOf("mock-model"),
                    flagshipModels = listOf("mock-model"),
                    fallbackModels = emptyList(),
                ),
            )
            assertTrue(saved.isSuccess, "首次保存失败：${saved.exceptionOrNull()?.message}")
            assertTrue(File(legacyDir, "auto_route.json").isFile, "保存后应创建 auto_route.json")
            val after = client.autoRoute(baseUrl, "secret-token").getOrThrow()
            assertTrue(after.exists)
            assertEquals(listOf("mock-model"), after.flagshipModels)
            assertEquals("auto_route.json", server.autoRouter.loadPlan().source)
        } finally {
            server?.shutdown()
            if (oldLegacyDir == null) System.clearProperty("abzmdbzb.legacy.dir")
            else System.setProperty("abzmdbzb.legacy.dir", oldLegacyDir)
            File(dir, "gateway_config.json").delete()
            dir.deleteRecursively()
            legacyDir.deleteRecursively()
        }
    }
}