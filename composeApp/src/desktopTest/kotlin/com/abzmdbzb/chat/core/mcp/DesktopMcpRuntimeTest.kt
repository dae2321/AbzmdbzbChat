package com.abzmdbzb.chat.core.mcp

import com.abzmdbzb.chat.core.model.McpServerConfig
import com.abzmdbzb.chat.core.model.McpTransportType
import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopMcpRuntimeTest {
    private val runtime = DesktopMcpRuntime(defaultTimeoutMs = 15_000)

    @AfterTest
    fun tearDown() {
        runtime.shutdown()
    }

    private fun isWindows(): Boolean = System.getProperty("os.name").orEmpty().lowercase().contains("win")

    private fun javaExe(): String =
        File(System.getProperty("java.home"), "bin/" + if (isWindows()) "java.exe" else "java").absolutePath

    private fun testClasspath(): String {
        val entries = listOf(
            object {}.javaClass.protectionDomain.codeSource.location,
            Unit::class.java.protectionDomain.codeSource.location,
        ).map { File(it.toURI()).absolutePath }.distinct()
        return entries.joinToString(File.pathSeparator)
    }

    private fun stdioServer() = McpServerConfig(
        id = "fake-stdio",
        name = "fake",
        transport = McpTransportType.STDIO,
        command = javaExe(),
        args = listOf("-cp", testClasspath(), "com.abzmdbzb.chat.core.mcp.FakeMcpServerKt"),
    )

    @Test
    fun stdioSyncListsToolsAndReadOnlyHint() {
        val res = runtime.sync(stdioServer())
        assertTrue(res.ok, "同步失败：${res.error}")
        assertEquals("2025-03-26", res.protocolVersion)
        assertEquals(listOf("echo", "write_note"), res.tools.map { it.name })
        assertTrue(res.tools.first { it.name == "echo" }.readOnly)
        assertFalse(res.tools.first { it.name == "write_note" }.readOnly)
    }

    @Test
    fun stdioCallInvokesToolAndReturnsText() {
        val server = stdioServer()
        val res = runtime.sync(server)
        assertTrue(res.ok, "同步失败：${res.error}")
        val echo = runtime.call(server, "echo", buildJsonObject { put("text", "hello") })
        assertEquals("echo:hello", echo)
        val note = runtime.call(server, "write_note", buildJsonObject { put("text", "world") })
        assertEquals("note:world", note)
    }

    @Test
    fun stdioMissingCommandFailsGracefully() {
        val res = runtime.sync(McpServerConfig(id = "bad", name = "bad", command = ""))
        assertFalse(res.ok)
        assertTrue(res.error!!.contains("缺少启动命令"), res.error)
    }

    @Test
    fun sseParserHandlesMultipleEventsAndMatchingId() {
        val sse = "event: message\n" +
            "data: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/progress\",\"params\":{}}\n\n" +
            "data: {\"jsonrpc\":\"2.0\",\"id\":7,\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"ok\"}]}}\n\n"
        assertEquals(2, parseSseEvents(sse).size)
        val res = parseSseResponse(sse, 7)
        val text = ((res["content"] as JsonArray)[0] as JsonObject)["text"] as JsonPrimitive
        assertEquals("ok", text.content)
        assertTrue(runCatching { parseSseResponse(sse, 8) }.isFailure)
    }

    @Test
    fun httpTransportHandlesJsonSseSessionAndBearerToken() {
        val authOk = AtomicBoolean(false)
        val sessionSeen = AtomicBoolean(false)
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        http.createContext("/mcp") { ex ->
            val body = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            if (ex.requestHeaders.getFirst("Authorization") == "Bearer secret-token") authOk.set(true)
            val method = Regex("\"method\"\\s*:\\s*\"([^\"]+)\"").find(body)?.groupValues?.get(1).orEmpty()
            val id = Regex("\"id\"\\s*:\\s*(\\d+)").find(body)?.groupValues?.get(1) ?: "1"
            val bytes: ByteArray
            when (method) {
                "initialize" -> {
                    ex.responseHeaders.add("Content-Type", "application/json")
                    ex.responseHeaders.add("Mcp-Session-Id", "sess-1")
                    bytes = ("{\"jsonrpc\":\"2.0\",\"id\":$id,\"result\":{\"protocolVersion\":\"2025-03-26\"," +
                        "\"capabilities\":{},\"serverInfo\":{\"name\":\"http-fake\",\"version\":\"1\"}}}").toByteArray(Charsets.UTF_8)
                    ex.sendResponseHeaders(200, bytes.size.toLong())
                }
                "tools/list" -> {
                    if (ex.requestHeaders.getFirst("Mcp-Session-Id") == "sess-1") sessionSeen.set(true)
                    ex.responseHeaders.add("Content-Type", "text/event-stream")
                    bytes = ("data: {\"jsonrpc\":\"2.0\",\"id\":$id,\"result\":{\"tools\":[{\"name\":\"ping\"," +
                        "\"description\":\"Ping\",\"inputSchema\":{\"type\":\"object\"}}]}}\n\n").toByteArray(Charsets.UTF_8)
                    ex.sendResponseHeaders(200, bytes.size.toLong())
                }
                "tools/call" -> {
                    ex.responseHeaders.add("Content-Type", "application/json")
                    bytes = ("{\"jsonrpc\":\"2.0\",\"id\":$id,\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"pong\"}]}}")
                        .toByteArray(Charsets.UTF_8)
                    ex.sendResponseHeaders(200, bytes.size.toLong())
                }
                else -> {
                    ex.responseHeaders.add("Content-Type", "application/json")
                    bytes = ByteArray(0)
                    ex.sendResponseHeaders(202, -1)
                }
            }
            if (bytes.isNotEmpty()) ex.responseBody.use { it.write(bytes) }
            ex.close()
        }
        http.start()
        try {
            val port = http.address.port
            val server = McpServerConfig(
                id = "fake-http",
                name = "http-fake",
                transport = McpTransportType.HTTP,
                url = "http://127.0.0.1:$port/mcp",
                token = "secret-token",
            )
            val res = runtime.sync(server)
            assertTrue(res.ok, "HTTP 同步失败：${res.error}")
            assertEquals(listOf("ping"), res.tools.map { it.name })
            assertTrue(authOk.get(), "未发送 Bearer Token")
            assertTrue(sessionSeen.get(), "后续请求未携带 Mcp-Session-Id")

            val called = runtime.call(server, "ping", buildJsonObject {})
            assertEquals("pong", called)
        } finally {
            http.stop(0)
        }
    }
}