package com.abzmdbzb.chat.server

import com.abzmdbzb.chat.core.model.GatewayConfig
import com.abzmdbzb.chat.core.model.KeyConfig
import com.abzmdbzb.chat.core.model.ProviderConfig
import com.abzmdbzb.chat.core.model.ProtocolType
import com.abzmdbzb.chat.core.store.ConfigStore
import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.Role
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * 端到端：上游返回畸形响应导致网关失败时，原始上游响应必须落盘。
 *
 * 背景：线上出现过客户端只拿到一个类名、无法判断上游到底返回了什么的问题；
 * 服务端此前不保留原始响应行，事后无法复原。
 */
class RawResponseEndToEndTest {

    @Test
    fun failedUpstreamResponseIsPersisted() {
        val dir = Files.createTempDirectory("abz-raw-e2e").toFile()
        val upstream = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val pool = Executors.newCachedThreadPool()
        var server: ServerController? = null
        try {
            upstream.executor = pool
            upstream.createContext("/v1/chat/completions") { ex ->
                val raw = ex.requestBody.readBytes().toString(Charsets.UTF_8)
                val model = Regex("\"model\"\\s*:\\s*\"([^\"]+)\"").find(raw)?.groupValues?.get(1).orEmpty()
                // 上游返回无法解析的畸形内容：网关会失败
                val body = """{"choices":"this-is-not-the-expected-shape"}""".toByteArray(Charsets.UTF_8)
                ex.responseHeaders.set("Content-Type", "application/json")
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
                @Suppress("UNUSED_EXPRESSION") model
            }
            upstream.start()
            val port = upstream.address.port
            ConfigStore(dir.absolutePath).save(
                GatewayConfig(
                    providers = listOf(
                        ProviderConfig(
                            id = "p1",
                            name = "Mock",
                            protocol = ProtocolType.OPENAI,
                            baseUrl = "http://127.0.0.1:$port/v1",
                            keys = listOf(KeyConfig(id = "k1", label = "mock", apiKey = "sk-test")),
                            models = listOf("mock-model"),
                            enabled = true,
                        )
                    ),
                    defaultModel = "mock-model",
                )
            )
            server = ServerController(dir.absolutePath, autoStart = false)
            val result = kotlinx.coroutines.runBlocking {
                server.chat("mock-model", listOf(ChatMessage(role = Role.USER, content = "hi")))
            }
            assertTrue(!result.success, "畸形上游响应应导致失败")

            val files = File(dir, "responses").listFiles { f -> f.name.endsWith(".ndjson") }.orEmpty()
            assertTrue(files.isNotEmpty(), "失败请求应落盘原始上游响应")
            val text = files.first().readText()
            assertTrue(text.contains("this-is-not-the-expected-shape"), "落盘内容应含上游原始响应：$text")
        } finally {
            runCatching { server?.shutdown() }
            runCatching { upstream.stop(0) }
            runCatching { pool.shutdownNow() }
            dir.deleteRecursively()
        }
    }
}
