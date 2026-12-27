package com.abzmdbzb.chat.core.mcp

import com.abzmdbzb.chat.core.model.McpServerConfig
import com.abzmdbzb.chat.core.model.McpSyncResult
import com.abzmdbzb.chat.core.model.McpToolInfo
import com.abzmdbzb.chat.core.model.McpTransportType
import com.abzmdbzb.chat.core.tools.AgentWorkspace
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.BufferedWriter
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.OutputStreamWriter
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

actual fun createMcpRuntime(): McpRuntime = DesktopMcpRuntime()

/**
 * 桌面端 MCP 客户端：实现 MCP 初始化握手、tools/list、tools/call。
 * 支持两种传输：
 * - STDIO：启动本地进程，按行收发 JSON-RPC 2.0；
 * - HTTP：Streamable HTTP（POST JSON-RPC，响应可为 JSON 或 text/event-stream，支持 Mcp-Session-Id）。
 * 注意：所有方法都是阻塞调用，需在后台线程使用。
 */
class DesktopMcpRuntime(private val defaultTimeoutMs: Long = REQUEST_TIMEOUT_MS) : McpRuntime {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val lock = Any()
    private val connections = HashMap<String, Connection>()

    private class Connection(val server: McpServerConfig, val transport: McpTransport) {
        var initialized = false
    }

    override fun sync(server: McpServerConfig): McpSyncResult = synchronized(lock) {
        closeConnection(server.id)
        val transport = try {
            createTransport(server, json)
        } catch (t: Throwable) {
            return McpSyncResult(server.id, false, error = errorText(t))
        }
        val conn = Connection(server, transport)
        try {
            transport.start()
            val proto = handshake(conn)
            val tools = listTools(conn)
            conn.initialized = true
            connections[server.id] = conn
            McpSyncResult(server.id, true, tools = tools, protocolVersion = proto)
        } catch (t: Throwable) {
            runCatching { transport.close() }
            McpSyncResult(server.id, false, error = errorText(t))
        }
    }

    override fun call(server: McpServerConfig, toolName: String, arguments: JsonObject): String = synchronized(lock) {
        val conn = connections[server.id] ?: run {
            val transport = createTransport(server, json)
            val c = Connection(server, transport)
            transport.start()
            handshake(c)
            c.initialized = true
            connections[server.id] = c
            c
        }
        val params = buildJsonObject {
            put("name", toolName)
            put("arguments", arguments)
        }
        val result = conn.transport.request("tools/call", params, CALL_TIMEOUT_MS)
        val text = extractContent(result)
        val isError = (result["isError"] as? JsonPrimitive)?.booleanOrNull == true
        if (isError) throw IllegalStateException("MCP 工具 $toolName 返回错误：${text.take(2000).ifBlank { "未知错误" }}")
        if (text.isBlank()) {
            val structured = result["structuredContent"]
            if (structured != null && structured !is JsonNull) return structured.toString()
        }
        text.ifBlank { "（工具无返回内容）" }
    }

    override fun disconnect(serverId: String) {
        synchronized(lock) { closeConnection(serverId) }
    }

    override fun retain(serverIds: Set<String>) {
        synchronized(lock) {
            val removed = connections.keys.filter { it !in serverIds }
            removed.forEach { closeConnection(it) }
        }
    }

    override fun shutdown() {
        synchronized(lock) {
            connections.keys.toList().forEach { closeConnection(it) }
        }
    }

    private fun closeConnection(serverId: String) {
        val conn = connections.remove(serverId) ?: return
        runCatching { conn.transport.close() }
    }

    private fun createTransport(server: McpServerConfig, json: Json): McpTransport =
        when (server.transport) {
            McpTransportType.STDIO -> StdioTransport(server, json)
            McpTransportType.HTTP -> HttpTransport(server, json)
        }

    private fun handshake(conn: Connection): String {
        val params = buildJsonObject {
            put("protocolVersion", PROTOCOL_VERSION)
            putJsonObject("capabilities") {}
            putJsonObject("clientInfo") {
                put("name", "abzmdbzb-ai")
                put("version", "1.0.0")
            }
        }
        val res = conn.transport.request("initialize", params, defaultTimeoutMs)
        val negotiated = (res["protocolVersion"] as? JsonPrimitive)
            ?.takeIf { it.isString }?.content?.ifBlank { PROTOCOL_VERSION } ?: PROTOCOL_VERSION
        conn.transport.setProtocolVersion(negotiated)
        conn.transport.notify("notifications/initialized", null)
        return negotiated
    }

    private fun listTools(conn: Connection): List<McpToolInfo> {
        val out = ArrayList<McpToolInfo>()
        var cursor: String? = null
        var guard = 0
        do {
            val params = if (cursor == null) JsonObject(emptyMap()) else buildJsonObject { put("cursor", cursor) }
            val res = conn.transport.request("tools/list", params, defaultTimeoutMs)
            val arr = res["tools"] as? JsonArray ?: JsonArray(emptyList())
            for (el in arr) {
                val obj = el as? JsonObject ?: continue
                val name = obj.str("name").trim()
                if (name.isEmpty()) continue
                val schema = (obj["inputSchema"] as? JsonObject) ?: buildJsonObject { put("type", "object") }
                val annotations = obj["annotations"] as? JsonObject
                val readOnly = (annotations?.get("readOnlyHint") as? JsonPrimitive)?.booleanOrNull == true
                out.add(
                    McpToolInfo(
                        name = name,
                        description = obj.str("description").ifBlank { name },
                        inputSchema = schema.toString(),
                        readOnly = readOnly,
                    )
                )
            }
            cursor = res.str("nextCursor").ifBlank { null }
            guard++
        } while (cursor != null && guard < 50)
        return out
    }

    private fun extractContent(result: JsonObject): String {
        val arr = result["content"] as? JsonArray ?: return result["structuredContent"]
            ?.takeIf { it !is JsonNull }?.toString().orEmpty()
        val parts = ArrayList<String>()
        for (el in arr) {
            val o = el as? JsonObject ?: continue
            when (o.str("type")) {
                "text" -> parts.add(o.str("text"))
                "image" -> parts.add("[图片 ${o.str("mimeType").ifBlank { "image" }}]")
                "audio" -> parts.add("[音频 ${o.str("mimeType").ifBlank { "audio" }}]")
                "resource" -> {
                    val res = o["resource"] as? JsonObject
                    val text = res?.str("text").orEmpty()
                    parts.add(text.ifBlank { "[资源 ${res?.str("uri").orEmpty()}]" })
                }
                "resource_link" -> parts.add("[资源 ${o.str("uri")}]")
                else -> parts.add(o.toString())
            }
        }
        return parts.joinToString("\n")
    }

    private fun errorText(t: Throwable): String = t.message?.takeIf { it.isNotBlank() } ?: t::class.simpleName ?: "未知错误"

    companion object {
        const val PROTOCOL_VERSION = "2025-03-26"
        const val REQUEST_TIMEOUT_MS = 30_000L
        const val CALL_TIMEOUT_MS = 300_000L
    }
}

private fun JsonObject.str(key: String): String =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: ""

private fun parseMcpResponse(obj: JsonObject): JsonObject {
    if (obj.containsKey("error")) {
        val err = obj["error"]
        val errObj = err as? JsonObject
        val message = errObj?.str("message")?.ifBlank { err.toString() } ?: err?.toString().orEmpty()
        val code = (errObj?.get("code") as? JsonPrimitive)?.content.orEmpty()
        throw IllegalStateException("MCP 错误${if (code.isNotBlank()) "($code)" else ""}：$message")
    }
    return obj["result"] as? JsonObject ?: JsonObject(emptyMap())
}

private interface McpTransport : Closeable {
    fun start()
    fun setProtocolVersion(version: String) {}
    fun request(method: String, params: JsonObject?, timeoutMs: Long): JsonObject
    fun notify(method: String, params: JsonObject?)
    override fun close()
}

/** 内部可见：拆分 SSE 响应文本为若干 data 事件，便于单元测试。 */
internal fun parseSseEvents(text: String): List<String> {
    val events = ArrayList<String>()
    val data = ArrayList<String>()
    fun flush() {
        if (data.isNotEmpty()) {
            events.add(data.joinToString("\n"))
            data.clear()
        }
    }
    for (line in text.replace("\r\n", "\n").replace('\r', '\n').split("\n")) {
        when {
            line.startsWith("data:") -> data.add(line.removePrefix("data:").trimStart())
            line.isEmpty() -> flush()
            // event: / id: / retry: 等字段忽略
        }
    }
    flush()
    return events
}

/** 内部可见：从 SSE 事件中提取匹配 id 的 JSON-RPC 结果。 */
internal fun parseSseResponse(text: String, expectedId: Long, json: Json = Json { ignoreUnknownKeys = true; isLenient = true }): JsonObject {
    for (event in parseSseEvents(text)) {
        val obj = runCatching { json.parseToJsonElement(event).jsonObject }.getOrNull() ?: continue
        val id = (obj["id"] as? JsonPrimitive)?.content
        if (id == expectedId.toString() && !obj.containsKey("method")) {
            return parseMcpResponse(obj)
        }
    }
    throw IllegalStateException("MCP SSE 响应中没有找到 id=$expectedId")
}

private class StdioTransport(private val server: McpServerConfig, private val json: Json) : McpTransport {
    private var process: Process? = null
    private var writer: BufferedWriter? = null
    private val queue = LinkedBlockingQueue<String>()
    private val errBuf = StringBuilder()
    private var nextId = 1L
    private val ioLock = Any()

    override fun start() {
        synchronized(ioLock) {
            val cmd = server.command.trim()
            if (cmd.isEmpty()) throw IllegalArgumentException("STDIO MCP Server 缺少启动命令 command")
            val cwd = resolveCwd(server.cwd)
            val env = server.env
            fun launch(args: List<String>): Process {
                val pb = ProcessBuilder(args)
                if (cwd != null) pb.directory(cwd)
                if (env.isNotEmpty()) pb.environment().putAll(env)
                pb.redirectErrorStream(false)
                return pb.start()
            }
            val p = try {
                launch(listOf(cmd) + server.args)
            } catch (e: IOException) {
                if (isWindowsOs()) {
                    try {
                        launch(listOf("cmd.exe", "/c", cmd) + server.args)
                    } catch (e2: IOException) {
                        throw IOException("无法启动 MCP 进程（$cmd）：${e2.message ?: e.message}")
                    }
                } else {
                    throw IOException("无法启动 MCP 进程（$cmd）：${e.message}")
                }
            }
            process = p
            writer = BufferedWriter(OutputStreamWriter(p.outputStream, Charsets.UTF_8))
            thread(isDaemon = true, name = "mcp-stdout-${server.id}") {
                try {
                    p.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                        while (true) {
                            val line = reader.readLine() ?: break
                            queue.put(line)
                        }
                    }
                } catch (_: Throwable) {
                } finally {
                    queue.put(EOF)
                }
            }
            thread(isDaemon = true, name = "mcp-stderr-${server.id}") {
                try {
                    p.errorStream.bufferedReader(Charsets.UTF_8).use { reader ->
                        while (true) {
                            val line = reader.readLine() ?: break
                            synchronized(errBuf) {
                                if (errBuf.length < 4000) errBuf.append(line).append('\n')
                            }
                        }
                    }
                } catch (_: Throwable) {
                }
            }
        }
    }

    override fun request(method: String, params: JsonObject?, timeoutMs: Long): JsonObject {
        synchronized(ioLock) {
            val p = process ?: throw IllegalStateException("MCP 进程未启动")
            val id = nextId++
            val msg = buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", id)
                put("method", method)
                if (params != null) put("params", params)
            }
            send(msg)
            val deadline = System.currentTimeMillis() + timeoutMs
            while (true) {
                val remain = deadline - System.currentTimeMillis()
                if (remain <= 0) throw IllegalStateException("MCP 请求超时（$method，${timeoutMs / 1000}s）${stderrSuffix()}")
                val line = queue.poll(remain, TimeUnit.MILLISECONDS)
                    ?: throw IllegalStateException("MCP 请求超时（$method）${stderrSuffix()}")
                if (line == EOF) {
                    val exit = runCatching { p.exitValue() }.getOrNull()
                    throw IllegalStateException("MCP 进程已退出（exit=$exit）${stderrSuffix()}")
                }
                val text = line.trim()
                if (text.isEmpty()) continue
                val obj = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: continue
                val idEl = obj["id"]
                val hasMethod = obj.containsKey("method")
                if (hasMethod && idEl != null) {
                    // 服务端发来的请求（ping / roots/list 等）：回空结果，避免对方一直等待
                    runCatching { send(buildJsonObject { put("jsonrpc", "2.0"); put("id", idEl); putJsonObject("result") {} }) }
                    continue
                }
                if (!hasMethod && idEl is JsonPrimitive && idEl.content == id.toString()) {
                    return parseMcpResponse(obj)
                }
            }
        }
        throw IllegalStateException("MCP 请求失败")
    }

    override fun notify(method: String, params: JsonObject?) {
        synchronized(ioLock) {
            val msg = buildJsonObject {
                put("jsonrpc", "2.0")
                put("method", method)
                if (params != null) put("params", params)
            }
            send(msg)
        }
    }

    private fun send(msg: JsonObject) {
        val w = writer ?: throw IllegalStateException("MCP 进程未启动")
        w.write(msg.toString())
        w.write("\n")
        w.flush()
    }

    private fun stderrSuffix(): String {
        val err = synchronized(errBuf) { errBuf.toString().trim() }
        return if (err.isEmpty()) "" else "\nstderr: ${err.take(600)}"
    }

    override fun close() {
        synchronized(ioLock) {
            runCatching { writer?.close() }
            val p = process
            process = null
            writer = null
            if (p != null) {
                runCatching { p.destroy() }
                runCatching {
                    if (!p.waitFor(300, TimeUnit.MILLISECONDS)) p.destroyForcibly()
                }
            }
        }
    }

    private fun resolveCwd(raw: String): File? {
        val s = expandHome(raw.trim())
        if (s.isEmpty()) return null
        val f = File(s)
        val target = if (f.isAbsolute) f else File(AgentWorkspace.effectiveRoot.ifBlank { System.getProperty("user.home") }, s)
        if (!target.isDirectory) throw IllegalArgumentException("MCP 工作目录不存在：${target.absolutePath}")
        return target
    }
}

private class HttpTransport(private val server: McpServerConfig, private val json: Json) : McpTransport {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()
    private var nextId = 1L
    private var sessionId: String? = null
    private var protocolVersion: String = ""

    override fun start() {
        val url = server.url.trim()
        if (url.isBlank()) throw IllegalArgumentException("HTTP MCP Server 缺少地址 url")
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) {
            throw IllegalArgumentException("MCP 地址必须以 http:// 或 https:// 开头")
        }
    }

    override fun setProtocolVersion(version: String) {
        protocolVersion = version
    }

    override fun request(method: String, params: JsonObject?, timeoutMs: Long): JsonObject {
        val id = nextId++
        val msg = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            put("method", method)
            if (params != null) put("params", params)
        }
        return post(msg, timeoutMs, id)
    }

    override fun notify(method: String, params: JsonObject?) {
        val msg = buildJsonObject {
            put("jsonrpc", "2.0")
            put("method", method)
            if (params != null) put("params", params)
        }
        post(msg, 15_000L, null)
    }

    private fun post(payload: JsonObject, timeoutMs: Long, expectedId: Long?): JsonObject {
        val builder = Request.Builder()
            .url(server.url.trim())
            .header("Accept", "application/json, text/event-stream")
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody(JSON_MEDIA))
        server.token.trim().takeIf { it.isNotEmpty() }?.let { builder.header("Authorization", "Bearer $it") }
        sessionId?.let { builder.header("Mcp-Session-Id", it) }
        if (protocolVersion.isNotBlank()) builder.header("MCP-Protocol-Version", protocolVersion)
        // 每次调用单独设置超时；newBuilder 复用连接池与线程池
        val callClient = client.newBuilder().callTimeout(timeoutMs, TimeUnit.MILLISECONDS).build()
        callClient.newCall(builder.build()).execute().use { resp ->
            resp.header("Mcp-Session-Id")?.takeIf { it.isNotBlank() }?.let { sessionId = it }
            val contentType = resp.header("Content-Type").orEmpty().lowercase()
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException("MCP HTTP ${resp.code}：${text.take(300).ifBlank { resp.message }}")
            }
            if (expectedId == null) return JsonObject(emptyMap())
            if (contentType.contains("text/event-stream")) {
                return parseSseResponse(text, expectedId, json)
            }
            if (text.isBlank()) return JsonObject(emptyMap())
            val obj = runCatching { json.parseToJsonElement(text).jsonObject }.getOrElse {
                throw IllegalStateException("MCP 响应不是合法 JSON：${text.take(200)}")
            }
            return parseMcpResponse(obj)
        }
    }

    override fun close() {
        runCatching { client.dispatcher.executorService.shutdown() }
        runCatching { client.connectionPool.evictAll() }
    }

    companion object {
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }
}

private const val EOF = "\u0000__MCP_EOF__"

private fun isWindowsOs(): Boolean = System.getProperty("os.name").orEmpty().lowercase().contains("win")

private fun expandHome(raw: String): String {
    if (raw == "~") return System.getProperty("user.home").orEmpty()
    if (raw.startsWith("~/") || raw.startsWith("~\\")) return System.getProperty("user.home").orEmpty() + raw.substring(1)
    return raw
}