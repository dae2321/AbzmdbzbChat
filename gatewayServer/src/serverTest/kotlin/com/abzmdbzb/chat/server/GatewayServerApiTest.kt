package com.abzmdbzb.chat.server

import com.abzmdbzb.chat.core.model.GatewayConfig
import com.abzmdbzb.chat.core.model.KeyConfig
import com.abzmdbzb.chat.core.model.ProviderConfig
import com.abzmdbzb.chat.core.model.ProtocolType
import com.abzmdbzb.chat.core.model.AppSettings
import com.abzmdbzb.chat.core.net.createHttpTransport
import com.abzmdbzb.chat.core.protocol.ChatDelta
import com.abzmdbzb.chat.core.remote.RemoteGatewayClient
import com.abzmdbzb.chat.core.store.ConfigStore
import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.Role
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import java.io.File
import java.net.InetSocketAddress
import java.net.ServerSocket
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
            assertEquals(listOf("mock-model"), models.getOrThrow().models.map { it.id })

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
}