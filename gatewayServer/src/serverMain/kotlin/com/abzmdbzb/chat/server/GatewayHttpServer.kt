package com.abzmdbzb.chat.server

import com.abzmdbzb.chat.core.catalog.ModelValidator
import com.abzmdbzb.chat.core.engine.ChatResult
import com.abzmdbzb.chat.core.protocol.ToolSpec
import com.abzmdbzb.chat.core.model.ReasoningResolver
import com.abzmdbzb.chat.core.chat.ContextOverflowRecovery
import com.abzmdbzb.chat.core.protocol.GenerationControls
import com.abzmdbzb.chat.core.protocol.OutputSchema
import com.abzmdbzb.chat.core.protocol.linkToolResults
import com.abzmdbzb.chat.core.remote.RemoteAutoRouteField
import com.abzmdbzb.chat.core.remote.RemoteAutoRouteInfo
import com.abzmdbzb.chat.core.remote.RemoteAutoRouteSaveRequest
import com.abzmdbzb.chat.core.remote.RemoteChatRequest
import com.abzmdbzb.chat.core.remote.RemoteDeltaEvent
import com.abzmdbzb.chat.core.remote.RemoteDoneEvent
import com.abzmdbzb.chat.core.remote.RemoteHealth
import com.abzmdbzb.chat.core.remote.RemoteAmdUsage
import com.abzmdbzb.chat.core.remote.RemoteAmdKeyUsage
import com.abzmdbzb.chat.core.remote.RemoteProxyActionRequest
import com.abzmdbzb.chat.core.remote.RemoteProxyActionResponse
import com.abzmdbzb.chat.core.remote.RemoteProxyConfigRequest
import com.abzmdbzb.chat.core.remote.RemoteProxyModelRoute
import com.abzmdbzb.chat.core.remote.RemoteProxyStatus
import com.abzmdbzb.chat.core.remote.ReplayRequest
import com.abzmdbzb.chat.core.remote.RemoteImageRequest
import com.abzmdbzb.chat.core.remote.RemoteMediaModel
import com.abzmdbzb.chat.core.remote.RemoteMediaModelsResponse
import com.abzmdbzb.chat.core.remote.RemoteVideoRequest
import com.abzmdbzb.chat.core.remote.RemoteVideoTask
import com.abzmdbzb.chat.core.store.nowMillis
import com.abzmdbzb.chat.model.ChatAttachment
import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.Role
import com.abzmdbzb.chat.model.ToolCallItem
import com.abzmdbzb.chat.model.UsageInfo
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Semaphore
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/**
 * 远程网关 HTTP API（零额外框架，基于 JDK HttpServer）：
 * - GET  /api/health               健康检查
 * - GET  /api/models               可用模型列表（含 auto 虚拟模型）
 * - POST /api/chat                 NDJSON 流式对话（delta* + done，支持 auto 智能路由）
 * - GET  /v1/models                OpenAI 兼容模型列表
 * - POST /v1/chat/completions      OpenAI 兼容对话（流式 SSE / 非流式，支持 tools / tool_calls / 图片 data URL）
 * - POST /v1/messages              Anthropic 兼容对话（Claude Code 等客户端，流式 SSE / 非流式，支持 tools / tool_use / 图片）
 * - GET  /api/automation/status    自动巡检状态、模型能力表、最近通知
 * - POST /api/automation/run       手动触发维护任务（discovery / probe / full）
 * - POST /api/automation/test-email 发送测试邮件
 */
class GatewayHttpServer(
    private val controller: ServerController,
    private val settings: ServerHttpSettings,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }
    private var server: HttpServer? = null
    @Volatile private var cachedProxyNodes: List<String> = emptyList()
    private val chatLimit = settings.maxConcurrentChats.coerceIn(1, 16)
    private val chats = Semaphore(chatLimit)
    private val replays = Semaphore(minOf(chatLimit + 1, 4))
    private class ReplayReader(val afterSeq: Int) {
        val changed = ArrayBlockingQueue<Unit>(1)
    }
    private class LiveReplay {
        @Volatile var reader: ReplayReader? = null
    }
    private val activeReplays = HashMap<String, LiveReplay>()
    private val media = Semaphore(2)
    private val embeddings = Semaphore(2)
    private val maintenance = Semaphore(1)
    private val active = AtomicInteger()
    private val queueDelay = ThreadLocal<Long>()
    private val maxBody = settings.maxRequestBytes.coerceIn(1024, 32 * 1024 * 1024)
    @Volatile private var accepting = false
    private fun newPool(): ThreadPoolExecutor {
        val workers = chatLimit + 8
        return ThreadPoolExecutor(
            workers, workers, 30, TimeUnit.SECONDS, ArrayBlockingQueue(24),
            { task -> Thread(task, "abz-gateway-http").apply { isDaemon = true } },
            ThreadPoolExecutor.CallerRunsPolicy(),
        ).apply { allowCoreThreadTimeOut(true) }
    }
    private var executor = newPool()

    fun start() {
        val host = settings.host.trim().ifBlank { "127.0.0.1" }
        val loopback = host == "127.0.0.1" || host.equals("localhost", ignoreCase = true) || host == "::1"
        if (!loopback && settings.accessToken.isBlank()) {
            System.err.println("[Gateway] 警告：监听地址 $host 不是本机回环且未设置访问令牌；同网络设备可无鉴权调用本机工具与模型接口。请设置访问令牌或改回 127.0.0.1。")
        }
        val srv = HttpServer.create(InetSocketAddress(host, settings.port), 48)
        if (executor.isShutdown) executor = newPool()
        val pool = executor
        srv.executor = java.util.concurrent.Executor { task ->
            val queued = System.nanoTime()
            pool.execute {
                queueDelay.set(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - queued))
                try { task.run() } finally { queueDelay.remove() }
            }
        }
        srv.createContext("/api/health") { ex -> handle(ex) { handleHealth(ex) } }
        srv.createContext("/api/chat/replay") { ex -> handle(ex) { handleReplay(ex) } }
        srv.createContext("/api/models") { ex -> handle(ex) { handleModels(ex) } }
        srv.createContext("/api/auto-route") { ex -> handle(ex) { handleAutoRoute(ex) } }
        srv.createContext("/api/proxy") { ex -> handle(ex) { handleProxy(ex) } }
        srv.createContext("/api/proxy/config") { ex -> handle(ex) { handleProxyConfig(ex) } }
        srv.createContext("/api/proxy/action") { ex -> handle(ex) { handleProxyAction(ex) } }
        srv.createContext("/api/amd-usage") { ex -> handle(ex) { handleAmdUsage(ex) } }
        srv.createContext("/api/chat") { ex -> handle(ex) { handleChat(ex) } }
        srv.createContext("/api/automation/status") { ex -> handle(ex) { handleAutomationStatus(ex) } }
        srv.createContext("/api/automation/run") { ex -> handle(ex) { handleAutomationRun(ex) } }
        srv.createContext("/api/automation/test-email") { ex -> handle(ex) { handleAutomationTestEmail(ex) } }
        srv.createContext("/api/media/models") { ex -> handle(ex) { handleMediaModels(ex) } }
        srv.createContext("/api/media/images") { ex -> handle(ex) { handleMediaImages(ex) } }
        srv.createContext("/api/media/video/tasks") { ex -> handle(ex) { handleMediaVideoTasks(ex) } }
        srv.createContext("/api/media/files") { ex -> handle(ex) { handleMediaFile(ex) } }
        srv.createContext("/v1/images/generations") { ex -> handle(ex) { handleOpenAiImages(ex) } }
        srv.createContext("/v1/images/models") { ex -> handle(ex) { handleMediaModels(ex, openAiStyle = true) } }
        srv.createContext("/v1/video/generations") { ex -> handle(ex) { handleOpenAiVideo(ex) } }
        srv.createContext("/v1/video/results") { ex -> handle(ex) { handleOpenAiVideoResult(ex) } }
        srv.createContext("/v1/video/models") { ex -> handle(ex) { handleMediaModels(ex, openAiStyle = true) } }
        srv.createContext("/v1/models") { ex -> handle(ex) { handleOpenAiModels(ex) } }
        srv.createContext("/v1/embeddings") { ex -> handle(ex) { handleEmbeddings(ex) } }
        srv.createContext("/api/embeddings") { ex -> handle(ex) { handleEmbeddings(ex) } }
        srv.createContext("/api/embedding-models") { ex -> handle(ex) { handleEmbeddingModels(ex) } }
        srv.createContext("/v1/chat/completions") { ex -> handle(ex) { handleOpenAiChat(ex) } }
        srv.createContext("/v1/messages") { ex -> handle(ex) { handleAnthropicMessages(ex) } }
        srv.createContext("/") { ex ->
            if (ex.requestURI.path == "/") {
                sendJson(
                    ex, 200,
                    """{"name":"YunRuan Gateway","version":"${VERSION}","api":["/api/health","/api/models","/api/auto-route","/api/proxy","/api/proxy/config","/api/proxy/action","/api/amd-usage","/api/chat","/api/embeddings","/api/embedding-models","/api/automation/status","/api/automation/run","/api/automation/test-email","/api/media/models","/api/media/images","/api/media/video/tasks","/v1/models","/v1/embeddings","/v1/chat/completions","/v1/messages","/v1/images/generations","/v1/images/models","/v1/video/generations","/v1/video/results","/v1/video/models"]}""",
                )
            } else {
                sendJson(ex, 404, """{"error":"not_found"}""")
            }
        }
        accepting = true
        srv.start()
        server = srv
    }

    fun stop() {
        accepting = false
        runCatching { server?.stop(if (active.get() > 0) 2 else 0) }
        server = null
        executor.shutdownNow()
        synchronized(controller.engine.resumeRegistry) { controller.engine.resumeRegistry.clear() }
    }

    private class TooLarge : IOException()
    private class BadBody : IOException()

    private fun readBody(ex: HttpExchange): String {
        val limit = if (ex.requestURI.path == "/api/chat/replay") 1024 else maxBody
        val length = ex.requestHeaders.getFirst("Content-Length")?.toLongOrNull()
        if (length != null && length > limit) {
            if (length <= limit + 65_536L) ex.requestBody.skipNBytes(length)
            throw TooLarge()
        }
        val bytes = ex.requestBody.readNBytes(limit + 1)
        if (bytes.size > limit) throw TooLarge()
        val gzip = ex.requestHeaders.getFirst("Content-Encoding")?.contains("gzip", ignoreCase = true) == true
        if (!gzip) return bytes.toString(Charsets.UTF_8)
        // 客户端大请求体 gzip 压缩后上传（无损）；解压后按同一上限校验，防止压缩炸弹
        return try {
            val out = java.io.ByteArrayOutputStream()
            java.util.zip.GZIPInputStream(bytes.inputStream()).use { gz ->
                val buf = ByteArray(8192)
                while (true) {
                    val n = gz.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > limit) throw TooLarge()
                }
            }
            out.toString(Charsets.UTF_8.name())
        } catch (large: TooLarge) {
            throw large
        } catch (e: java.io.IOException) {
            throw BadBody()
        }
    }

    private fun handle(ex: HttpExchange, block: () -> Unit) {
        val path = ex.requestURI.path
        val permits = when {
            path == "/api/health" -> null
            path == "/api/chat/replay" -> replays
            path.startsWith("/api/chat") || path.startsWith("/v1/chat/completions") || path.startsWith("/v1/messages") -> chats
            path.startsWith("/api/media/") || path.startsWith("/v1/video/") || path.startsWith("/v1/images/") -> media
            path.startsWith("/api/embeddings") || path.startsWith("/v1/embeddings") -> embeddings
            path.startsWith("/api/automation/") -> maintenance
            else -> null
        }
        var acquired = false
        active.incrementAndGet()
        try {
            if (permits != null) {
                if (!accepting || (queueDelay.get() ?: 0L) > 750 || !permits.tryAcquire()) {
                    ex.responseHeaders.set("Retry-After", "1")
                    return sendJson(ex, 429, """{"error":"overloaded","message":"网关繁忙，请稍后重试"}""")
                }
                acquired = true
            }
            block()
        } catch (large: TooLarge) {
            ex.responseHeaders.set("Connection", "close")
            runCatching { sendJson(ex, 413, """{"error":"request_too_large","message":"请求体超过网关限制"}""") }
        } catch (bad: BadBody) {
            runCatching { sendJson(ex, 400, """{"error":"bad_request","message":"请求体解压失败"}""") }
        } catch (ce: CancellationException) {
            runCatching { ex.close() }
        } catch (t: Exception) {
            if (ex.responseCode < 0) runCatching { sendJson(ex, 500, """{"error":"internal_error"}""") }
        } finally {
            if (acquired) permits?.release()
            active.decrementAndGet()
            runCatching { ex.close() }
        }
    }

    private fun authorized(ex: HttpExchange): Boolean {
        val expected = settings.accessToken.trim()
        if (expected.isEmpty()) return true
        val header = ex.requestHeaders.getFirst("Authorization")?.trim().orEmpty()
        return header == "Bearer $expected"
    }

    /** Anthropic 客户端通常用 x-api-key，也兼容 Authorization: Bearer。 */
    private fun authorizedAnthropic(ex: HttpExchange): Boolean {
        if (authorized(ex)) return true
        val expected = settings.accessToken.trim()
        if (expected.isEmpty()) return true
        val key = ex.requestHeaders.getFirst("x-api-key")?.trim().orEmpty()
        return key == expected
    }

    private fun methodNotAllowed(ex: HttpExchange, expected: String) {
        sendJson(ex, 405, """{"error":"method_not_allowed","expected":"$expected"}""")
    }

    private fun sendUnauthorized(ex: HttpExchange) {
        sendJson(ex, 401, """{"error":"unauthorized","message":"访问令牌无效或缺失"}""")
    }

    private fun sendJson(ex: HttpExchange, code: Int, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        ex.responseHeaders.set("Content-Type", "application/json; charset=utf-8")
        ex.responseHeaders.set("Cache-Control", "no-store")
        ex.sendResponseHeaders(code, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
    }

    // ------------------------------------------------------------------
    // 原生 API
    // ------------------------------------------------------------------

    private fun handleHealth(ex: HttpExchange) {
        if (ex.requestMethod != "GET") return methodNotAllowed(ex, "GET")
        // 健康检查也要求令牌（客户端测试连接会携带），避免探测配置
        if (!authorized(ex)) return sendUnauthorized(ex)
        val models = controller.remoteModels()
        val health = RemoteHealth(
            ok = true,
            name = "YunRuan Gateway",
            version = VERSION,
            uptimeSec = (nowMillis() - controller.startedAt) / 1000,
            providers = controller.config.providers.count { it.enabled },
            models = models.size,
            ready = accepting && chats.availablePermits() > 0,
            activeChats = chatLimit - chats.availablePermits(), chatLimit = chatLimit,
        )
        sendJson(ex, 200, json.encodeToString(controller.diagnostics.health(health)))
    }

    private fun handleModels(ex: HttpExchange) {
        if (ex.requestMethod != "GET") return methodNotAllowed(ex, "GET")
        if (!authorized(ex)) return sendUnauthorized(ex)
        sendJson(ex, 200, json.encodeToString(controller.modelCatalog()))
    }

    private fun handleAutoRoute(ex: HttpExchange) {
        when (ex.requestMethod) {
            "GET" -> {
                if (!authorized(ex)) return sendUnauthorized(ex)
                sendAutoRouteInfo(ex)
            }
            "POST", "PUT" -> {
                if (!authorized(ex)) return sendUnauthorized(ex)
                val raw = readBody(ex)
                if (raw.length > 220_000) return sendJson(ex, 400, """{"error":"too_large","message":"配置超过 200KB，拒绝保存"}""")
                val req = runCatching { json.decodeFromString<RemoteAutoRouteSaveRequest>(raw) }.getOrNull()
                    ?: return sendJson(ex, 400, """{"error":"bad_request","message":"请求 JSON 无法解析"}""")
                val count = req.preference.size + req.flagshipModels.size + req.fallbackModels.size
                if (count > 500 || (req.preference + req.flagshipModels + req.fallbackModels).any { it.length > 200 }) {
                    return sendJson(ex, 400, """{"error":"bad_request","message":"模型列表过长或条目非法"}""")
                }
                val current = controller.legacy.loadAutoRoute()
                val data = current.data
                if (data == null && (current.path.isBlank() || current.exists)) {
                    val msg = current.error ?: "auto_route.json 不存在，无法保存"
                    return sendJson(ex, 400, buildJsonObject {
                        put("error", "auto_route_unavailable")
                        put("message", msg)
                    }.toString())
                }
                // 不再内置默认路由表：旧网关目录可用但尚无 auto_route.json 时，允许客户端首次保存时创建
                val saved = controller.legacy.saveAutoRoute(
                    originalRaw = data?.raw ?: JsonObject(emptyMap()),
                    preference = req.preference.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
                    flagshipModels = req.flagshipModels.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
                    fallbackModels = req.fallbackModels.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
                    fallbackRace = req.fallbackRace,
                    specifiedModelFallback = req.specifiedModelFallback,
                    raceValues = req.raceValues,
                    raceBools = req.raceBools,
                )
                saved.fold(
                    onSuccess = { sendAutoRouteInfo(ex) },
                    onFailure = { t ->
                        sendJson(ex, 400, buildJsonObject {
                            put("error", "save_failed")
                            put("message", t.message ?: "保存失败")
                        }.toString())
                    },
                )
            }
            else -> methodNotAllowed(ex, "GET, POST")
        }
    }

    private fun sendAutoRouteInfo(ex: HttpExchange) {
        val file = controller.legacy.loadAutoRoute()
        val data = file.data
        val info = RemoteAutoRouteInfo(
            exists = file.exists && data != null,
            mtimeMs = file.mtimeMs,
            // 旧网关目录不可用或文件存在但解析失败才报错；文件尚不存在视为待客户端首次配置
            error = when {
                file.path.isBlank() -> file.error ?: "未找到旧网关目录"
                file.exists && data == null -> file.error ?: "auto_route.json 解析失败"
                else -> null
            },
            preference = data?.preference.orEmpty(),
            flagshipModels = data?.flagshipModels.orEmpty(),
            fallbackModels = data?.fallbackModels.orEmpty(),
            fallbackRace = data?.fallbackRace ?: false,
            specifiedModelFallback = data?.specifiedModelFallback ?: false,
            raceFields = data?.raceFields.orEmpty().map {
                RemoteAutoRouteField(it.key, it.isBool, it.boolValue, it.numberText)
            },
            autoRouteEnabled = controller.serverSettings.autoRouteEnabled,
        )
        sendJson(ex, 200, json.encodeToString(info))
    }

    private fun startChatStream(ex: HttpExchange) {
        ex.responseHeaders.set("Content-Type", "application/x-ndjson; charset=utf-8")
        ex.responseHeaders.set("Cache-Control", "no-store, no-transform")
        ex.responseHeaders.set("X-Accel-Buffering", "no")
        ex.sendResponseHeaders(200, 0)
    }

    private fun handleReplay(ex: HttpExchange) {
        if (ex.requestMethod != "POST") return methodNotAllowed(ex, "POST")
        if (!authorized(ex)) return sendUnauthorized(ex)
        val raw = readBody(ex)
        val req = runCatching { json.decodeFromString<ReplayRequest>(raw) }.getOrNull()
            ?: return sendJson(ex, 400, """{"error":"invalid_replay_request"}""")
        // 短轮询窗口：客户端带 X-Replay-Wait-Ms（默认 0 保持旧版“挂到结束”行为，兼容旧客户端）
        val waitMs = ex.requestHeaders.getFirst("X-Replay-Wait-Ms")?.toLongOrNull()?.coerceIn(0L, 4_000L) ?: 0L
        val registry = controller.engine.resumeRegistry
        val streamId = "${req.requestId}:${req.resumeKey}"
        val reader = ReplayReader(req.afterSeq)
        val (buffer, live) = synchronized(registry) {
            registry.cleanupExpired()
            if (!controller.config.settings.streamResumeEnabled || req.afterSeq < 0 ||
                !req.requestId.matches(Regex("[A-Za-z0-9_-]{1,64}")) || !req.resumeKey.matches(Regex("[0-9a-f-]{36}"))) return@synchronized null
            val buffer = registry.get(streamId) ?: return@synchronized null
            if (buffer.isFinished) {
                if (buffer.committedAfter(req.afterSeq) == null) return@synchronized null
                buffer to null
            } else {
                val live = activeReplays[streamId] ?: return@synchronized null
                val previous = live.reader
                if (buffer.pendingAfter(req.afterSeq) == null) return@synchronized null
                live.reader = reader
                previous?.changed?.offer(Unit)
                buffer to live
            }
        } ?: run {
            controller.diagnostics.recordReplay(req.requestId, "410_unavailable", req.afterSeq)
            return sendJson(ex, 410, """{"error":"replay_unavailable","message":"无完整缓存，请从检查点继续"}""")
        }
        var shortPollClosed = false
        var replayLoggedDone = false
        try {
            startChatStream(ex)
            ex.responseBody.bufferedWriter(Charsets.UTF_8).use { out ->
                var cursor = req.afterSeq
                val deadline = if (waitMs > 0) System.currentTimeMillis() + waitMs else Long.MAX_VALUE
                var sentAny = false
                while (true) {
                    val (events, ended) = synchronized(registry) {
                        if (live != null && live.reader !== reader) return
                        val tail = buffer.pendingAfter(cursor) ?: run {
                            shortPollClosed = true
                            return@synchronized emptyList<String>() to true
                        }
                        tail to (buffer.isFinished || activeReplays[streamId] !== live)
                    }
                    if (shortPollClosed) {
                        controller.diagnostics.recordReplay(req.requestId, "truncated_tail", req.afterSeq)
                        replayLoggedDone = true
                        return
                    }
                    if (events.isNotEmpty()) {
                        if (!sentAny) {
                            synchronized(registry) { controller.engine.scheduler.recordResume() }
                        }
                        sentAny = true
                        events.forEach { out.write(it); out.newLine() }
                        out.flush()
                        cursor += events.size
                    } else if (ended) {
                        out.newLine()
                        out.flush()
                    }
                    if (ended || live == null) {
                        if (!replayLoggedDone) {
                            controller.diagnostics.recordReplay(req.requestId, "done", cursor)
                            replayLoggedDone = true
                        }
                        return
                    }
                    if (waitMs > 0 && System.currentTimeMillis() >= deadline && !ended) {
                        // 已吐出本次可用分片或窗口到期：发一个检查点事件告知客户端游标，然后关闭本次短轮询
                        val cp = buildJsonObject {
                            put("type", "replay_checkpoint")
                            put("requestId", req.requestId)
                            put("seq", cursor)
                        }.toString()
                        out.write(cp); out.newLine(); out.flush()
                        if (!replayLoggedDone) {
                            controller.diagnostics.recordReplay(req.requestId, "checkpoint", cursor)
                            replayLoggedDone = true
                        }
                        return
                    }
                    // 若本轮没有吐出新事件且仍需继续等：先把游标处后续是否有事件的判断交给唤醒队列
                    val waitSlice = if (waitMs > 0) {
                        minOf(2_000L, (deadline - System.currentTimeMillis()).coerceAtLeast(1L))
                    } else 2_000L
                    reader.changed.poll(waitSlice, TimeUnit.MILLISECONDS)
                }
            }
        } finally {
            if (live != null) synchronized(registry) {
                if (live.reader === reader) live.reader = null
            }
        }
    }

    private fun streamingChat(heartbeat: () -> Unit, request: suspend () -> ChatResult): ChatResult = runBlocking {
        val owner = this
        val monitor = launch {
            while (isActive) {
                delay(2_000)
                try {
                    heartbeat()
                } catch (_: IOException) {
                    owner.cancel(CancellationException("client disconnected"))
                }
            }
        }
        try {
            request()
        } finally {
            monitor.cancel()
        }
    }

    private fun handleChat(ex: HttpExchange) {
        if (ex.requestMethod != "POST") return methodNotAllowed(ex, "POST")
        if (!authorized(ex)) return sendUnauthorized(ex)
        val raw = readBody(ex)
        val req = runCatching { json.decodeFromString<RemoteChatRequest>(raw) }.getOrNull()
        if (req == null) return sendJson(ex, 400, """{"error":"bad_request","message":"请求 JSON 无法解析"}""")

        if (req.toolImages.keys.any { req.messages.getOrNull(it)?.role != Role.TOOL }) {
            return sendJson(ex, 400, """{"error":"invalid_tool_image"}""")
        }
        val messages = req.messages.mapIndexed { index, msg ->
            req.toolImages[index]?.let { msg.copy(imagesBase64 = it) } ?: msg
        }
        val id = req.requestId.ifBlank { UUID.randomUUID().toString() }
        if (!id.matches(Regex("[A-Za-z0-9_-]{1,64}"))) return sendJson(ex, 400, """{"error":"invalid_request_id"}""")
        val canReplay = req.supportsReplay && controller.config.settings.streamResumeEnabled
        if (canReplay && req.resumeKey.isNotEmpty() &&
            !req.resumeKey.matches(Regex("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}"))) {
            return sendJson(ex, 400, """{"error":"invalid_resume_key"}""")
        }
        val replayKey = if (canReplay) req.resumeKey.ifEmpty { UUID.randomUUID().toString() } else ""
        val registry = controller.engine.resumeRegistry
        val streamId = "$id:$replayKey"
        val live = if (canReplay) LiveReplay() else null
        if (canReplay || req.requestId.isNotBlank()) {
            val accepted = synchronized(registry) {
                registry.cleanupExpired()
                if (registry.hasRequest(id) || streamId in activeReplays) false else {
                    if (live != null) {
                        registry.ensure(streamId)
                        activeReplays[streamId] = live
                    }
                    true
                }
            }
            if (!accepted) return sendJson(ex, 409, """{"error":"duplicate_stream"}""")
        }
        var seq = 0
        var terminal = false
        var disconnectedAt = 0L
        // 请求的模型可能被自动解析为规范 ID（别名 / 大小写 / 省略前缀 / 单字偏差）
        var effectiveModel = req.model

        fun writeLine(line: String) {
            if (live?.reader != null) {
                disconnectedAt = 0L
                return
            }
            if (disconnectedAt == 0L) {
                try {
                    ex.responseBody.write((line + "\n").toByteArray(Charsets.UTF_8))
                    ex.responseBody.flush()
                    return
                } catch (io: IOException) {
                    if (live == null) throw io
                    disconnectedAt = nowMillis()
                }
            }
            if (nowMillis() - disconnectedAt >= 3_000) throw IOException("client disconnected")
        }

        fun emit(line: String) {
            if (canReplay) synchronized(registry) {
                registry.put(streamId, line, seq)
                if (terminal) registry.markFinished(streamId)
                live?.reader?.changed?.offer(Unit)
            }
            try {
                writeLine(line)
            } catch (_: IOException) {
                throw CancellationException("client disconnected")
            }
        }

        fun emitDone(result: ChatResult) {
            if (terminal) return
            terminal = true
            val done = RemoteDoneEvent(
                requestId = id, seq = ++seq, attemptId = result.attemptId,
                success = result.success,
                content = result.content,
                reasoning = result.reasoning,
                finishReason = result.finishReason,
                usage = result.usage,
                error = result.error,
                model = result.model.ifBlank { effectiveModel },
                providerName = result.providerName,
                keyLabel = result.keyLabel,
                attempts = result.attempts,
                resumes = result.resumes,
                elapsedMs = result.elapsedMs,
                toolCalls = if (result.success) result.toolCalls else emptyList(),
            )
            emit(json.encodeToString(done))
        }

        try {
            ex.responseHeaders.set("X-Request-Id", id)
            startChatStream(ex)
            if (live != null) writeLine("")
            val available = controller.availableModels().map { it.first }
            val validation = ModelValidator.validate(req.model, available, controller.modelAliases())
            if (!validation.valid) {
                emitDone(ChatResult(success = false, error = validation.message, model = req.model))
                return
            }
            if (req.model.isBlank()) {
                emitDone(ChatResult(success = false, error = "请求缺少模型 ID", model = ""))
                return
            }
            effectiveModel = validation.exactId ?: req.model
            val result = streamingChat({ writeLine("") }) {
                controller.chat(
                    model = effectiveModel,
                    messages = messages,
                    systemPrompt = req.systemPrompt,
                    temperature = req.temperature,
                    tools = req.tools.map { ToolSpec(it.name, it.description, it.parameters) },
                    maxTokens = req.maxTokens,
                    reasoningEffort = req.reasoningEffort,
                    reasoningBudget = req.reasoningBudget,
                    requestId = id, runId = req.runId, stepId = req.stepId,
                    preferredModel = req.preferredModel, queueMs = queueDelay.get() ?: 0L,
                    onDelta = { d ->
                        if (d.content.isNotEmpty() || d.reasoning.isNotEmpty() || d.finishReason != null || d.usage != null) {
                            val ev = RemoteDeltaEvent(
                                requestId = id, attemptId = d.attemptId, seq = ++seq,
                                resumeKey = if (seq == 1) replayKey else "",
                                content = d.content,
                                reasoning = d.reasoning,
                                finishReason = d.finishReason,
                                usage = d.usage,
                            )
                            emit(json.encodeToString(ev))
                        }
                    },
                )
            }
            emitDone(result)
            controller.tick()
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            runCatching { emitDone(ChatResult(success = false, error = t.message ?: "服务端错误", model = effectiveModel)) }
        } finally {
            if (live != null) synchronized(registry) {
                activeReplays.remove(streamId)
                registry.release(streamId)
                live.reader?.changed?.offer(Unit)
            }
            runCatching { ex.responseBody.close() }
            runCatching { ex.close() }
        }
    }

    // ------------------------------------------------------------------
    // 自动巡检 API
    // ------------------------------------------------------------------

    private fun handleAutomationStatus(ex: HttpExchange) {
        if (ex.requestMethod != "GET") return methodNotAllowed(ex, "GET")
        if (!authorized(ex)) return sendUnauthorized(ex)
        val body = json.encodeToString(AutomationStatusResponse.serializer(), controller.automation.statusResponse())
        sendJson(ex, 200, body)
    }

    private suspend fun buildProxyStatus(): RemoteProxyStatus {
        val pm = controller.proxyManager
        val s = pm.currentSettings()
        val running = pm.isRunning && runCatching { pm.testNodeApiHealth() }.getOrDefault(false)
        val nodes: List<String> = if (running) {
            val list = runCatching { pm.listNodes().map { it.name } }.getOrDefault(emptyList())
            if (list.isNotEmpty()) {
                cachedProxyNodes = list
                list
            } else cachedProxyNodes
        } else emptyList()
        val overrides = s.modelOverrides.filterValues { it != "auto" }
        val dynamicModels = controller.config.providers
            .filter { LegacyBridge.officialChannel(it) == "nvidia" || LegacyBridge.officialChannel(it) == "amd" }
            .flatMap { it.models }.toSet()
        val assigns = controller.proxyOptimizer.snapshotAssignments()
            .filter { r -> r.modelId in dynamicModels }
            .map { r ->
                val modeLabel = when {
                    s.modelOverrides[r.modelId] == "direct" -> "direct"
                    s.modelOverrides[r.modelId] == "node" -> "manual"
                    else -> if (r.isDirect) "direct" else "proxy"
                }
                RemoteProxyModelRoute(
                    modelId = r.modelId, mode = modeLabel, isDirect = r.isDirect,
                    nodeName = r.nodeName, latencyMs = r.latencyMs, healthy = r.healthy, note = r.note, updatedAt = r.updatedAt,
                )
            }
        return RemoteProxyStatus(
            enabled = s.enabled,
            running = running,
            policyMode = s.policyMode,
            subscriptionMasked = MihomoProxyManager.maskSubscriptionUrl(s.subscriptionUrl),
            hasSubscription = s.subscriptionUrl.isNotBlank(),
            subscriptionIntervalSec = s.subscriptionIntervalSec,
            optimizeIntervalSec = s.optimizeIntervalSec,
            directMaxLatencyMs = s.directMaxLatencyMs,
            binaryPath = listOf("/usr/bin/verge-mihomo", "/usr/local/bin/mihomo", pm.binaryFile().absolutePath).firstOrNull { java.io.File(it).isFile }.orEmpty(),
            nodeCount = nodes.size,
            balancedNode = controller.proxyOptimizer.balancedNode,
            balancedNodeLatencyMs = controller.proxyOptimizer.balancedNodeLatencyMs,
            runningTask = controller.proxyOptimizer.runningTask.orEmpty(),
            lastOptimizeAt = controller.proxyOptimizer.lastOptimizeAt,
            lastSubscriptionRefreshAt = controller.proxyOptimizer.lastSubscriptionRefreshAt,
            lastError = controller.proxyOptimizer.lastError.orEmpty(),
            overrides = overrides,
            manualNodes = s.manualNodes,
            nodes = nodes,
            assignments = assigns,
        )
    }

    private suspend fun buildAmdUsage(): RemoteAmdUsage = controller.amdUsage.snapshot().toRemoteAmdUsage()

    private fun handleAmdUsage(ex: HttpExchange) {
        when (ex.requestMethod) {
            "GET" -> {
                if (!authorized(ex)) return sendUnauthorized(ex)
                val body = runBlocking { buildAmdUsage() }
                sendJson(ex, 200, json.encodeToString(RemoteAmdUsage.serializer(), body))
            }
            "POST" -> {
                if (!authorized(ex)) return sendUnauthorized(ex)
                runBlocking { runCatching { controller.amdUsage.refreshInternal() } }
                val body = runBlocking { buildAmdUsage() }
                sendJson(ex, 200, json.encodeToString(RemoteAmdUsage.serializer(), body))
            }
            else -> methodNotAllowed(ex, "GET/POST")
        }
    }

    private fun handleProxy(ex: HttpExchange) {
        if (ex.requestMethod != "GET") return methodNotAllowed(ex, "GET")
        if (!authorized(ex)) return sendUnauthorized(ex)
        val body = runBlocking { buildProxyStatus() }
        sendJson(ex, 200, json.encodeToString(RemoteProxyStatus.serializer(), body))
    }

    private fun handleProxyConfig(ex: HttpExchange) {
        if (ex.requestMethod != "POST") return methodNotAllowed(ex, "POST")
        if (!authorized(ex)) return sendUnauthorized(ex)
        val req = runCatching { json.decodeFromString<RemoteProxyConfigRequest>(readBody(ex)) }.getOrNull()
            ?: return sendJson(ex, 400, """{"error":"bad_request","message":"请求 JSON 无法解析"}""")
        val pm = controller.proxyManager
        val old = pm.currentSettings()
        val urlChanged = req.subscriptionUrl != null && req.subscriptionUrl.isNotBlank() && req.subscriptionUrl.trim() != old.subscriptionUrl
        pm.updateSettings { cur ->
            cur.copy(
                subscriptionUrl = req.subscriptionUrl?.trim()?.takeIf { it.isNotBlank() } ?: cur.subscriptionUrl,
                policyMode = req.policyMode?.takeIf { it in setOf("per_model", "balanced_single") } ?: cur.policyMode,
                subscriptionIntervalSec = req.subscriptionIntervalSec ?: cur.subscriptionIntervalSec,
                optimizeIntervalSec = req.optimizeIntervalSec ?: cur.optimizeIntervalSec,
                directMaxLatencyMs = req.directMaxLatencyMs ?: cur.directMaxLatencyMs,
            )
        }
        runBlocking {
            if (urlChanged && pm.currentSettings().enabled) {
                runCatching { pm.ensureStarted() }
                runCatching { pm.refreshSubscription() }
            }
            if (req.enabled != null && req.enabled != old.enabled) {
                controller.proxyOptimizer.triggerProxyEnable(req.enabled)
            } else if (req.policyMode != null && req.policyMode != old.policyMode) {
                controller.proxyOptimizer.setPolicyMode(req.policyMode)
            }
        }
        val body = runBlocking { buildProxyStatus() }
        sendJson(ex, 200, json.encodeToString(RemoteProxyStatus.serializer(), body))
    }

    private fun handleProxyAction(ex: HttpExchange) {
        if (ex.requestMethod != "POST") return methodNotAllowed(ex, "POST")
        if (!authorized(ex)) return sendUnauthorized(ex)
        val req = runCatching { json.decodeFromString<RemoteProxyActionRequest>(readBody(ex)) }.getOrNull()
            ?: return sendJson(ex, 400, """{"error":"bad_request","message":"请求 JSON 无法解析"}""")
        val opt = controller.proxyOptimizer
        val resultMsg = runBlocking {
            withTimeoutOrNull(180_000L) {
                when (req.action) {
                    "enable" -> opt.triggerProxyEnable(true)
                    "disable" -> opt.triggerProxyEnable(false)
                    "refresh_subscription" -> opt.triggerRefreshSubscription()
                    "optimize_now" -> opt.triggerOptimizeNow()
                    "set_model" -> opt.setModelOverride(req.model, req.mode, req.node)
                    "set_policy" -> opt.setPolicyMode(req.mode)
                    "test_node" -> {
                        val r = opt.testSpecificNode(req.model, req.node)
                        (if (r.ok) "节点可用" else "节点不可用") + "：${req.node}（模型 ${req.model}，耗时 ${r.ttfbMs}ms）${r.message}"
                    }
                    "sync_docs" -> controller.automation.runDocSyncNow()
                    else -> "不支持的操作：${req.action}"
                }
            } ?: "操作超时（后台可能仍在继续执行）"
        }
        val status = runBlocking { buildProxyStatus() }
        sendJson(ex, 200, json.encodeToString(RemoteProxyActionResponse.serializer(), RemoteProxyActionResponse(true, resultMsg, status)))
    }

    private fun handleAutomationRun(ex: HttpExchange) {
        if (ex.requestMethod != "POST") return methodNotAllowed(ex, "POST")
        if (!authorized(ex)) return sendUnauthorized(ex)
        val raw = readBody(ex)
        if (raw.isNotBlank() && runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull() == null) {
            return sendJson(ex, 400, """{"error":"bad_request","message":"请求 JSON 无法解析"}""")
        }
        val task = runCatching {
            (json.parseToJsonElement(raw) as? JsonObject)?.str("task")
        }.getOrNull().orEmpty().ifBlank { "full" }
        val summary = runBlocking { controller.runAutomationTask(task) }
        val body = buildJsonObject {
            put("ok", true)
            put("task", task)
            put("result", summary)
        }
        sendJson(ex, 200, body.toString())
    }

    private fun handleAutomationTestEmail(ex: HttpExchange) {
        if (ex.requestMethod != "POST") return methodNotAllowed(ex, "POST")
        if (!authorized(ex)) return sendUnauthorized(ex)
        val res = runBlocking { controller.automation.sendTestEmail() }
        if (res.isSuccess) {
            sendJson(ex, 200, """{"ok":true,"message":"测试邮件已发送"}""")
        } else {
            val err = res.exceptionOrNull()?.message ?: "发送失败"
            val body = buildJsonObject {
                put("ok", false)
                put("error", err)
            }
            sendJson(ex, 502, body.toString())
        }
    }

    // ------------------------------------------------------------------
    // OpenAI 兼容入口
    // ------------------------------------------------------------------

    /** GET /api/embedding-models：暴露上游已发现的嵌入模型（不出现在 /api/models 对话目录里）。 */
    private fun handleEmbeddingModels(ex: HttpExchange) {
        if (ex.requestMethod != "GET") return methodNotAllowed(ex, "GET")
        if (!authorized(ex)) return sendJson(ex, 401, """{"error":{"message":"访问令牌无效或缺失","type":"authentication_error"}}""")
        val catalog = runBlocking { controller.embedding.discoveredModels(controller.config) }
        val body = buildJsonObject {
            put("models", buildJsonArray { catalog.available.forEach { add(it) } })
            putJsonArray("builtin") {
                add("auto")
                catalog.available.forEach { add(it) }
            }
            putJsonArray("unavailable") {
                catalog.unavailable.forEach { (m, reason) ->
                    addJsonObject {
                        put("model", m)
                        put("reason", reason)
                    }
                }
            }
        }.toString()
        sendJson(ex, 200, body)
    }

    /**
     * POST /v1/embeddings、/api/embeddings：
     * 请求体兼容 OpenAI 格式（model 可留空或填 auto；input 支持字符串或字符串数组，图片嵌入可传 data:image URI；
     * 可选 dimensions、input_type（query/passage，NIM 检索模型用）、modality（text/image/text_image，多模态嵌入用））。
     * 显式模型严格按上游归属路由（nvidia/ 发 NIM、amd/ 发 AMD），失败返回该渠道真实错误；auto 时并发实测各渠道嵌入模型择优。
     */
    private fun handleEmbeddings(ex: HttpExchange) {
        if (ex.requestMethod != "POST") return methodNotAllowed(ex, "POST")
        if (!authorized(ex)) return sendJson(ex, 401, """{"error":{"message":"访问令牌无效或缺失","type":"authentication_error"}}""")
        val raw = readBody(ex)
        val hasImageData = "\"data:image/" in raw
        if (raw.length > (if (hasImageData) 20_000_000 else 300_000)) {
            return sendJson(ex, 413, """{"error":{"message":"请求体过大","type":"invalid_request_error"}}""")
        }
        val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
            ?: return sendJson(ex, 400, """{"error":{"message":"请求 JSON 无法解析","type":"invalid_request_error"}}""")
        val model = root["model"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { "auto" }
        val inputEl = root["input"]
            ?: return sendJson(ex, 400, """{"error":{"message":"缺少 input 字段","type":"invalid_request_error"}}""")
        val inputs: List<String> = when (inputEl) {
            is JsonArray -> inputEl.mapNotNull { el ->
                val p = el as? JsonPrimitive
                if (p != null && p.isString) p.content else null
            }.also { parsed ->
                if (parsed.size != inputEl.size) {
                    return sendJson(ex, 400, """{"error":{"message":"input 数组只能包含字符串","type":"invalid_request_error"}}""")
                }
            }
            is JsonPrimitive -> if (inputEl.isString) listOf(inputEl.content) else return sendJson(ex, 400, """{"error":{"message":"input 必须是字符串或字符串数组","type":"invalid_request_error"}}""")
            else -> return sendJson(ex, 400, """{"error":{"message":"input 必须是字符串或字符串数组","type":"invalid_request_error"}}""")
        }
        if (inputs.isEmpty() || inputs.any { it.isBlank() }) {
            return sendJson(ex, 400, """{"error":{"message":"input 不能为空","type":"invalid_request_error"}}""")
        }
        val encodingFormat = root["encoding_format"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
        if (encodingFormat.isNotEmpty() && encodingFormat != "float") {
            return sendJson(ex, 400, """{"error":{"message":"当前仅支持 encoding_format=float","type":"invalid_request_error"}}""")
        }
        val dimensions = root["dimensions"]?.jsonPrimitive?.intOrNull?.takeIf { it in 1..16384 }
        val inputType = root["input_type"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        if (inputType != null && inputType !in setOf("query", "passage")) {
            return sendJson(ex, 400, """{"error":{"message":"input_type 只能是 query 或 passage","type":"invalid_request_error"}}""")
        }
        val modality = root["modality"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        if (modality != null && modality !in setOf("text", "image", "text_image")) {
            return sendJson(ex, 400, """{"error":{"message":"modality 只能是 text、image 或 text_image","type":"invalid_request_error"}}""")
        }

        val result = runBlocking { controller.embedding.embed(controller.config, model, inputs, dimensions, inputType, modality) }
        result.fold(
            onSuccess = { outcome ->
                val promptTokens = (inputs.sumOf { it.length } / 3).coerceAtLeast(1)
                val body = buildJsonObject {
                    put("object", "list")
                    put("data", buildJsonArray {
                        outcome.vectors.forEachIndexed { idx, vec ->
                            addJsonObject {
                                put("object", "embedding")
                                put("index", idx)
                                put("embedding", buildJsonArray { vec.forEach { add(it) } })
                            }
                        }
                    })
                    put("model", outcome.model)
                    put("provider", outcome.providerName)
                    put("usage", buildJsonObject {
                        put("prompt_tokens", promptTokens)
                        put("total_tokens", promptTokens)
                    })
                }
                sendJson(ex, 200, body.toString())
                controller.tick()
            },
            onFailure = { t ->
                val status = if (t is IllegalArgumentException) 400 else 502
                val type = if (status == 400) "invalid_request_error" else "upstream_error"
                val msg = t.message ?: "嵌入请求失败"
                sendJson(ex, status, buildJsonObject {
                    putJsonObject("error") {
                        put("message", msg)
                        put("type", type)
                    }
                }.toString())
            },
        )
    }

    private fun handleOpenAiModels(ex: HttpExchange) {
        if (ex.requestMethod != "GET") return methodNotAllowed(ex, "GET")
        if (!authorized(ex)) return sendOpenAiError(ex, 401, "访问令牌无效或缺失", "authentication_error")
        val created = controller.startedAt / 1000
        val now = nowMillis()
        val data = buildJsonArray {
            controller.availableModels().forEach { (id, provider) ->
                val rec = if (id == AUTO_MODEL_ID) null else controller.automation.modelRecord(id)
                addJsonObject {
                    put("id", id)
                    put("object", "model")
                    put("created", created)
                    put("owned_by", provider.ifBlank { "abzmdbzb" })
                    if (rec != null) {
                        rec.capability("tools", now)?.let { put("supports_tools", it) }
                        rec.jsonOutput?.let { put("json_output", it) }
                        rec.structuredOutputs?.let { put("structured_outputs", it) }
                        rec.toolChoice?.let { put("supports_tool_choice", it) }
                        rec.parallelTools?.let { put("parallel_tool_calls", it) }
                        rec.topP?.let { put("supports_top_p", it) }
                        rec.stopSequences?.let { put("supports_stop", it) }
                        if (!rec.streaming || "streaming" in rec.upstreamFields || rec.source == "manual") put("supports_streaming", rec.streaming)
                        rec.capability("vision", now)?.let { put("supports_vision", it) }
                        rec.contextLength?.takeIf { it > 0 }?.let { put("context_length", it) }
                        rec.maxInputTokens?.takeIf { it > 0 }?.let { put("max_input_tokens", it) }
                        rec.maxOutputTokens?.takeIf { it > 0 }?.let { put("max_output_tokens", it) }
                        if (rec.aliases.isNotEmpty()) {
                            put("aliases", buildJsonArray { rec.aliases.forEach { add(JsonPrimitive(it)) } })
                        }
                        rec.reasoningSpec?.let { r ->
                            put("reasoning", buildJsonObject {
                                put("supported", r.supported)
                                put("style", r.style)
                                put("field", r.field)
                                put("can_disable", r.canDisable)
                                r.adaptive?.let { put("adaptive", it) }
                                put("note", r.note)
                                put("values", buildJsonArray { r.tiers.forEach { add(JsonPrimitive(it)) } })
                                if (r.budgetMax > 0) put("max_budget", r.budgetMax)
                                if (r.budgetField.isNotBlank()) put("budget_field", r.budgetField)
                                if (r.switchField.isNotBlank()) put("switch_field", r.switchField)
                            })
                        }
                    }
                }
            }
        }
        val body = buildJsonObject {
            put("object", "list")
            put("data", data)
        }
        sendJson(ex, 200, body.toString())
    }

    private data class ParsedOpenAiRequest(
        val model: String,
        val messages: List<ChatMessage>,
        val temperature: Float?,
        val tools: List<ToolSpec>,
        val stream: Boolean,
        val includeUsage: Boolean,
        val maxTokens: Int?,
        val reasoningEffort: String?,
        val reasoningBudget: Int?,
        val controls: GenerationControls,
    )

    private fun parseControls(root: JsonObject, tools: List<ToolSpec>, claude: Boolean): GenerationControls {
        fun value(obj: JsonObject, field: String) = obj[field]?.takeUnless { it is JsonNull }
        fun flag(obj: JsonObject, field: String): Boolean? = value(obj, field)?.let {
            (it as? JsonPrimitive)?.takeUnless { p -> p.isString }?.booleanOrNull
                ?: throw IllegalArgumentException("$field 必须是布尔值")
        }
        val top = value(root, "top_p")?.let {
            (it as? JsonPrimitive)?.takeUnless { p -> p.isString }?.doubleOrNull?.takeIf { p -> p in 0.0..1.0 }
                ?: throw IllegalArgumentException("top_p 必须是 0 到 1 的数字")
        }
        val stopKey = if (claude) "stop_sequences" else "stop"
        val stops = when (val raw = value(root, stopKey)) {
            null -> emptyList()
            is JsonArray -> raw.map {
                require(it is JsonPrimitive && it.isString && it.content.isNotEmpty()) { "$stopKey 的值必须是非空字符串" }
                it.content
            }
            else -> {
                require(!claude && raw is JsonPrimitive && raw.isString && raw.content.isNotEmpty()) { "$stopKey 格式无效" }
                listOf(raw.content)
            }
        }.distinct()
        require(claude || stops.size <= 4) { "stop 最多允许 4 个停止词" }
        fun toolName(obj: JsonObject?): String =
            (obj?.get("name") as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
        var function: String? = null
        val raw = value(root, "tool_choice")
        val choice = when {
            raw == null -> null
            claude && raw is JsonObject -> when (raw.str("type")) {
                "auto" -> "auto"
                "none" -> "none"
                "any" -> "required"
                "tool" -> { function = toolName(raw); "required" }
                else -> throw IllegalArgumentException("tool_choice.type 无效")
            }
            !claude && raw is JsonPrimitive && raw.isString && raw.content in setOf("auto", "none", "required") -> raw.content
            !claude && raw is JsonObject && raw.str("type") == "function" -> {
                function = toolName(raw["function"] as? JsonObject)
                "required"
            }
            else -> throw IllegalArgumentException("不支持的 tool_choice，无法保证工具选择")
        }
        if (choice == "required") {
            val definitions = root["tools"] as? JsonArray
            require(tools.isNotEmpty() && definitions?.size == tools.size) { "tool_choice 要求提供有效的工具定义" }
            require(tools.distinctBy { it.name }.size == tools.size) { "tool_choice 的工具名不能重复" }
            for (definition in definitions) {
                val tool = definition.jsonObject
                val fn = if (claude) tool else tool["function"] as? JsonObject ?: tool
                val schema = value(fn, if (claude) "input_schema" else "parameters")
                require((claude || tool.str("type") in setOf("", "function")) && toolName(fn).isNotBlank() &&
                    (schema == null || schema is JsonObject)) { "tool_choice 包含无效的函数定义" }
            }
        }
        if (function != null) require(function.isNotBlank() && tools.count { it.name == function } == 1) {
            "tool_choice 指定的工具不存在或名称重复"
        }
        val parallel = if (claude) (raw as? JsonObject)?.let { flag(it, "disable_parallel_tool_use")?.not() }
            else flag(root, "parallel_tool_calls")
        val output = if (claude) value(root, "output_config")?.let {
            require(it is JsonObject) { "output_config 必须是对象" }
            value(it, "format")
        } else value(root, "response_format")
        val format = if (output == null) null else {
            require(output is JsonObject) { "response_format 或 output_config.format 必须是对象" }
            when (output.str("type")) {
                "text" -> null
                "json_object" -> buildJsonObject { put("type", "json_object") }
                "json_schema" -> {
                    val wrapped = if (claude) output else output["json_schema"] as? JsonObject
                    val schema = wrapped?.get("schema") as? JsonObject
                    require(wrapped != null && schema != null) { "response_format 缺少有效的 JSON Schema" }
                    val name = if (claude) "response" else wrapped.str("name")
                    require(name.matches(Regex("[A-Za-z0-9_-]{1,64}"))) { "response_format 的 json_schema.name 无效" }
                    val strict = if (claude) true else flag(wrapped, "strict")
                    OutputSchema(schema).checkRequest()
                    buildJsonObject {
                        put("type", "json_schema")
                        putJsonObject("json_schema") {
                            put("name", name)
                            put("schema", schema)
                            strict?.let { put("strict", it) }
                            wrapped.str("description").takeIf { it.isNotBlank() }?.let { put("description", it) }
                        }
                    }
                }
                else -> throw IllegalArgumentException("不支持的 response_format 或 output_config.format")
            }
        }
        val manual = if (claude) (root["thinking"] as? JsonObject)?.str("type") == "enabled"
            else value(root, "reasoning_budget") != null && !ReasoningResolver.isOff(root.str("reasoning_effort"))
        return GenerationControls(top, stops, choice, function, parallel, format, manualThinking = manual)
    }

    private fun JsonObject.positiveInt(name: String): Int? {
        val value = this[name]?.takeUnless { it is JsonNull } ?: return null
        return (value as? JsonPrimitive)?.intOrNull?.takeIf { it > 0 }
            ?: throw IllegalArgumentException("$name 必须是正整数")
    }

    private fun parseOpenAiRequest(root: JsonObject): ParsedOpenAiRequest {
        val model = root.str("model").trim().ifBlank {
            controller.config.defaultModel.ifBlank { AUTO_MODEL_ID }
        }
        val messagesEl = root["messages"] as? JsonArray ?: throw IllegalArgumentException("messages 必须是数组")
        val messages = ArrayList<ChatMessage>()
        for (mEl in messagesEl) {
            val obj = mEl as? JsonObject ?: continue
            val role = obj.str("role").lowercase()
            val text = StringBuilder()
            val images = ArrayList<ChatAttachment>()
            when (val contentEl = obj["content"]) {
                is JsonPrimitive -> if (contentEl !is JsonNull) text.append(contentEl.contentOrNull.orEmpty())
                is JsonArray -> {
                    for (pEl in contentEl) {
                        val part = pEl as? JsonObject ?: continue
                        when (part.str("type")) {
                            "text", "input_text", "output_text" -> {
                                val t = part.str("text")
                                if (t.isNotEmpty()) {
                                    if (text.isNotEmpty()) text.append("\n")
                                    text.append(t)
                                }
                            }
                            "image_url", "input_image" -> {
                                val imgObj = part["image_url"] as? JsonObject
                                val url = imgObj?.str("url") ?: part.str("image_url")
                                val b64 = extractDataUrlBase64(url)
                                if (b64 != null) {
                                    images.add(
                                        ChatAttachment(
                                            name = "image-${images.size + 1}.png",
                                            mime = "image/png",
                                            kind = "image",
                                            imageBase64 = b64,
                                        )
                                    )
                                }
                            }
                            "input_audio" -> {
                                val audioObj = part["input_audio"] as? JsonObject
                                val data = audioObj?.str("data").orEmpty()
                                if (data.isNotBlank()) {
                                    val fmt = audioObj?.str("format").orEmpty().ifBlank { "wav" }.lowercase()
                                    images.add(
                                        ChatAttachment(
                                            name = "audio-${images.size + 1}.$fmt",
                                            mime = "audio/$fmt",
                                            kind = "audio",
                                            audioBase64 = data,
                                        )
                                    )
                                }
                            }
                        }
                    }
                }
                else -> Unit
            }
            when (role) {
                "system", "developer" -> messages.add(ChatMessage(role = Role.SYSTEM, content = text.toString()))
                "assistant" -> {
                    val calls = ArrayList<ToolCallItem>()
                    (obj["tool_calls"] as? JsonArray)?.forEach { tcEl ->
                        val tc = tcEl as? JsonObject ?: return@forEach
                        val fn = tc["function"] as? JsonObject
                        val name = fn?.str("name").orEmpty().ifBlank { tc.str("name") }
                        if (name.isNotBlank()) {
                            calls.add(
                                ToolCallItem(
                                    id = tc.str("id").ifBlank { com.abzmdbzb.chat.core.model.newId("call") },
                                    name = name,
                                    arguments = fn?.str("arguments").orEmpty().ifBlank { "{}" },
                                )
                            )
                        }
                    }
                    (obj["function_call"] as? JsonObject)?.let { fn ->
                        val name = fn.str("name")
                        if (name.isNotBlank()) {
                            calls.add(
                                ToolCallItem(
                                    id = com.abzmdbzb.chat.core.model.newId("call"),
                                    name = name,
                                    arguments = fn.str("arguments").ifBlank { "{}" },
                                )
                            )
                        }
                    }
                    messages.add(ChatMessage(
                        role = Role.ASSISTANT, content = text.toString(), toolCalls = calls,
                        reasoning = if (calls.isEmpty()) "" else obj.str("reasoning_content").ifBlank { obj.str("reasoning") },
                    ))
                }
                "tool", "function" -> {
                    messages.add(
                        ChatMessage(
                            role = Role.TOOL,
                            content = text.toString(),
                            toolCallId = obj.str("tool_call_id").ifBlank { obj.str("id") },
                            toolName = obj.str("name"),
                        )
                    )
                }
                else -> messages.add(
                    ChatMessage(role = Role.USER, content = text.toString(), attachments = images)
                )
            }
        }
        val tools = ArrayList<ToolSpec>()
        (root["tools"] as? JsonArray)?.forEach { tEl ->
            val t = tEl as? JsonObject ?: return@forEach
            val fn = t["function"] as? JsonObject ?: t
            val name = fn.str("name")
            if (name.isNotBlank()) {
                val params = fn["parameters"] as? JsonObject ?: buildJsonObject { }
                tools.add(ToolSpec(name, fn.str("description"), params))
            }
        }
        val stream = (root["stream"] as? JsonPrimitive)?.booleanOrNull ?: false
        val includeUsage = ((root["stream_options"] as? JsonObject)?.get("include_usage") as? JsonPrimitive)?.booleanOrNull ?: false
        val temperature = (root["temperature"] as? JsonPrimitive)?.floatOrNull
        val legacyMax = root.positiveInt("max_tokens")
        val maxTokens = root.positiveInt("max_completion_tokens") ?: legacyMax
        require(legacyMax == null || legacyMax == maxTokens) { "max_tokens 和 max_completion_tokens 不一致" }
        val enabled = ((root["chat_template_kwargs"] as? JsonObject)?.get("enable_thinking") as? JsonPrimitive)?.booleanOrNull
        val effort = when {
            enabled == false -> "off"
            root.str("reasoning_effort").isNotBlank() -> root.str("reasoning_effort").trim()
            enabled == true -> "medium"
            else -> null
        }
        val budget = root.positiveInt("reasoning_budget")
        return ParsedOpenAiRequest(model, linkToolResults(messages), temperature, tools, stream, includeUsage, maxTokens,
            effort, budget, parseControls(root, tools, claude = false))
    }

    private fun extractDataUrlBase64(url: String): String? {
        val u = url.trim()
        if (!u.startsWith("data:", ignoreCase = true)) return null
        val comma = u.indexOf(',')
        if (comma < 0) return null
        val header = u.substring(5, comma)
        if (!header.contains(";base64", ignoreCase = true)) return null
        return u.substring(comma + 1).trim().takeIf { it.isNotEmpty() }
    }

    private fun sendOpenAiError(ex: HttpExchange, code: Int, message: String, type: String, errorCode: String? = null) {
        val body = buildJsonObject {
            putJsonObject("error") {
                put("message", message)
                put("type", type)
                put("param", JsonNull)
                if (errorCode == null) put("code", JsonNull) else put("code", errorCode)
            }
        }
        sendJson(ex, code, body.toString())
    }

    private fun openAiUsage(usage: UsageInfo): JsonObject = buildJsonObject {
        put("prompt_tokens", usage.promptTokens)
        put("completion_tokens", usage.completionTokens)
        put("total_tokens", usage.totalTokens)
        if (usage.cachedTokens > 0) {
            putJsonObject("prompt_tokens_details") { put("cached_tokens", usage.cachedTokens) }
        }
    }

    private fun openAiToolCalls(toolCalls: List<ToolCallItem>): JsonArray = buildJsonArray {
        toolCalls.forEachIndexed { idx, tc ->
            addJsonObject {
                put("index", idx)
                put("id", tc.id)
                put("type", "function")
                putJsonObject("function") {
                    put("name", tc.name)
                    put("arguments", tc.arguments.ifBlank { "{}" })
                }
            }
        }
    }

    /**
     * 调用模型，遇「上下文超限」时自动降级重试。
     *
     * 与客户端 AgentRuntime 共用 `ContextOverflowRecovery`：先裁剪过长工具结果，
     * 再省略最旧消息（不拆散工具调用与结果）。没有可降级空间时按原错误返回。
     */
    private suspend fun chatWithOverflowFallback(
        resolvedModel: String,
        parsed: ParsedOpenAiRequest,
        onDelta: suspend (com.abzmdbzb.chat.core.protocol.ChatDelta) -> Unit = {},
    ): com.abzmdbzb.chat.core.engine.ChatResult {
        var messages = parsed.messages
        var attempt = 0
        while (true) {
            val result = controller.chat(
                model = resolvedModel, queueMs = queueDelay.get() ?: 0L, serviceDefaults = false,
                messages = messages,
                systemPrompt = "",
                temperature = parsed.temperature,
                tools = parsed.tools,
                maxTokens = parsed.maxTokens,
                reasoningEffort = parsed.reasoningEffort,
                reasoningBudget = parsed.reasoningBudget,
                controls = parsed.controls,
                onDelta = onDelta,
            )
            if (result.success || !ContextOverflowRecovery.isContextOverflow(result.error)) return result
            if (attempt >= MAX_OVERFLOW_FALLBACKS) return result
            val degraded = ContextOverflowRecovery.pruneToolResults(messages)
                ?: ContextOverflowRecovery.omitOldest(messages)
                ?: return result
            attempt++
            messages = degraded.messages
            controller.engine.scheduler.addLog(
                nowMillis(), "WARN", resolvedModel, "-",
                "上下文超限，${degraded.note}，降级重试第 $attempt 次",
            )
        }
    }

    private fun handleOpenAiChat(ex: HttpExchange) {
        if (ex.requestMethod != "POST") return methodNotAllowed(ex, "POST")
        if (!authorized(ex)) return sendOpenAiError(ex, 401, "访问令牌无效或缺失", "authentication_error")
        val raw = readBody(ex)
        val root = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
            ?: return sendOpenAiError(ex, 400, "请求体必须是合法 JSON 对象", "invalid_request_error")
        val parsed = runCatching { parseOpenAiRequest(root) }.getOrElse {
            return sendOpenAiError(ex, 400, it.message ?: "请求参数错误", "invalid_request_error")
        }
        val available = controller.availableModels().map { it.first }
        val validation = ModelValidator.validate(parsed.model, available, controller.modelAliases())
        if (!validation.valid) {
            return sendOpenAiError(ex, 400, validation.message, "invalid_request_error", "model_not_found")
        }
        val resolvedModel = validation.exactId ?: parsed.model
        controller.incompatibleRequest(resolvedModel, parsed.controls)?.let {
            return sendOpenAiError(ex, 400, it, "invalid_request_error")
        }
        if (parsed.messages.isEmpty()) {
            return sendOpenAiError(ex, 400, "messages 不能为空", "invalid_request_error")
        }
        val reqId = "chatcmpl-" + nowMillis().toString(36) + "-" + Random.nextInt(1000, 9999)
        val created = nowMillis() / 1000
        if (!parsed.stream) {
            val result = try {
                runBlocking {
                    chatWithOverflowFallback(resolvedModel, parsed)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                return sendOpenAiError(ex, 500, t.message ?: "服务端错误", "server_error")
            }
            controller.tick()
            if (!result.success) {
                return sendOpenAiError(ex, 502, result.error ?: "上游请求失败", "upstream_error")
            }
            val messageObj = buildJsonObject {
                put("role", "assistant")
                put("content", result.content)
                if (result.reasoning.isNotEmpty()) put("reasoning_content", result.reasoning)
                if (result.toolCalls.isNotEmpty()) put("tool_calls", openAiToolCallsRaw(result.toolCalls))
            }
            val body = buildJsonObject {
                put("id", reqId)
                put("object", "chat.completion")
                put("created", created)
                put("model", result.model.ifBlank { resolvedModel })
                putJsonArray("choices") {
                    addJsonObject {
                        put("index", 0)
                        put("message", messageObj)
                        put("finish_reason", result.finishReason ?: if (result.toolCalls.isNotEmpty()) "tool_calls" else "stop")
                    }
                }
                put("usage", openAiUsage(result.usage ?: UsageInfo()))
            }
            sendJson(ex, 200, body.toString())
            return
        }

        // ---- 流式 SSE ----
        var sseOut: OutputStream? = null
        var started = false
        var roleSent = false
        var emittedAny = false

        fun ensureSse() {
            if (started) return
            ex.responseHeaders.set("Content-Type", "text/event-stream; charset=utf-8")
            ex.responseHeaders.set("Cache-Control", "no-cache")
            ex.responseHeaders.set("Connection", "keep-alive")
            ex.responseHeaders.set("X-Accel-Buffering", "no")
            ex.sendResponseHeaders(200, 0)
            sseOut = ex.responseBody
            started = true
        }

        fun emitData(payload: String) {
            ensureSse()
            try {
                val out = sseOut ?: return
                out.write(("data: $payload\n\n").toByteArray(Charsets.UTF_8))
                out.flush()
            } catch (io: IOException) {
                throw CancellationException("client disconnected")
            }
        }

        fun chunkBody(
            modelName: String,
            delta: JsonObject,
            finishReason: String? = null,
            usage: UsageInfo? = null,
            emptyChoices: Boolean = false,
        ): String = buildJsonObject {
            put("id", reqId)
            put("object", "chat.completion.chunk")
            put("created", created)
            put("model", modelName)
            if (emptyChoices) {
                putJsonArray("choices") { }
            } else {
                putJsonArray("choices") {
                    addJsonObject {
                        put("index", 0)
                        put("delta", delta)
                        if (finishReason == null) put("finish_reason", JsonNull) else put("finish_reason", finishReason)
                    }
                }
            }
            if (usage != null) put("usage", openAiUsage(usage))
        }.toString()

        try {
            val result = streamingChat({
                sseOut?.let { out ->
                    out.write(": keep-alive\n\n".toByteArray())
                    out.flush()
                }
            }) {
                chatWithOverflowFallback(resolvedModel, parsed) { d ->
                    if (d.content.isNotEmpty() || d.reasoning.isNotEmpty() || d.toolCalls.isNotEmpty()) {
                        emittedAny = true
                        val delta = buildJsonObject {
                            if (!roleSent) {
                                put("role", "assistant")
                                roleSent = true
                            }
                            if (d.content.isNotEmpty()) put("content", d.content)
                            if (d.reasoning.isNotEmpty()) put("reasoning_content", d.reasoning)
                            if (d.toolCalls.isNotEmpty()) {
                                putJsonArray("tool_calls") {
                                    d.toolCalls.forEach { tc ->
                                        addJsonObject {
                                            put("index", tc.index)
                                            if (tc.id.isNotEmpty()) {
                                                put("id", tc.id)
                                                put("type", "function")
                                            }
                                            putJsonObject("function") {
                                                if (tc.name.isNotEmpty()) put("name", tc.name)
                                                put("arguments", tc.arguments)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        emitData(chunkBody(d.actualModel.ifEmpty { resolvedModel }, delta))
                    }
                }
            }
            controller.tick()
            val modelName = result.model.ifBlank { resolvedModel }
            if (result.success) {
                if (!emittedAny) {
                    val delta = buildJsonObject {
                        put("role", "assistant")
                        if (result.content.isNotEmpty()) put("content", result.content)
                        if (result.reasoning.isNotEmpty()) put("reasoning_content", result.reasoning)
                        if (result.toolCalls.isNotEmpty()) put("tool_calls", openAiToolCalls(result.toolCalls))
                    }
                    emitData(chunkBody(modelName, delta))
                }
                val finish = result.finishReason ?: if (result.toolCalls.isNotEmpty()) "tool_calls" else "stop"
                if (parsed.includeUsage && result.usage != null) {
                    emitData(chunkBody(modelName, buildJsonObject { }, finishReason = finish))
                    emitData(chunkBody(modelName, buildJsonObject { }, usage = result.usage, emptyChoices = true))
                } else {
                    emitData(chunkBody(modelName, buildJsonObject { }, finishReason = finish, usage = result.usage))
                }
                emitData("[DONE]")
            } else {
                val err = result.error ?: "上游请求失败"
                if (!started) {
                    sendOpenAiError(ex, 502, err, "upstream_error")
                } else {
                    val errObj = buildJsonObject {
                        putJsonObject("error") {
                            put("message", err)
                            put("type", "upstream_error")
                        }
                    }
                    emitData(errObj.toString())
                    emitData("[DONE]")
                }
            }
        } catch (ce: CancellationException) {
            runCatching { sseOut?.close() }
        } catch (t: Throwable) {
            if (!started) {
                runCatching { sendOpenAiError(ex, 500, t.message ?: "服务端错误", "server_error") }
            } else {
                runCatching {
                    val errObj = buildJsonObject {
                        putJsonObject("error") {
                            put("message", t.message ?: "服务端错误")
                            put("type", "server_error")
                        }
                    }
                    emitData(errObj.toString())
                    emitData("[DONE]")
                }
            }
        } finally {
            runCatching { sseOut?.close() }
            runCatching { ex.close() }
        }
    }

    // ------------------------------------------------------------------
    // Anthropic 兼容入口（Claude Code 等客户端）
    // ------------------------------------------------------------------

    private data class ParsedAnthropicRequest(
        val model: String,
        val messages: List<ChatMessage>,
        val systemPrompt: String,
        val temperature: Float?,
        val tools: List<ToolSpec>,
        val stream: Boolean,
        val maxTokens: Int?,
        val reasoningEffort: String?,
        val reasoningBudget: Int?,
        val adaptiveThinking: Boolean,
        val controls: GenerationControls,
    )

    private fun parseAnthropicImage(part: JsonObject): ChatAttachment? {
        val src = part["source"] as? JsonObject ?: return null
        if (src.str("type").lowercase() != "base64") return null
        val data = src.str("data").trim()
        if (data.isEmpty()) return null
        val mime = src.str("media_type").trim().ifBlank { "image/png" }
        return ChatAttachment(
            name = "image.png",
            mime = mime,
            kind = "image",
            imageBase64 = data,
        )
    }

    private fun parseAnthropicRequest(root: JsonObject): ParsedAnthropicRequest {
        val model = root.str("model").trim().ifBlank {
            controller.config.defaultModel.ifBlank { AUTO_MODEL_ID }
        }
        val systemText = StringBuilder()
        when (val sys = root["system"]) {
            is JsonPrimitive -> if (sys !is JsonNull) systemText.append(sys.contentOrNull.orEmpty())
            is JsonArray -> {
                for (el in sys) {
                    val o = el as? JsonObject ?: continue
                    if (o.str("type") == "text") {
                        val t = o.str("text")
                        if (t.isNotEmpty()) {
                            if (systemText.isNotEmpty()) systemText.append("\n")
                            systemText.append(t)
                        }
                    }
                }
            }
            else -> Unit
        }
        val messagesEl = root["messages"] as? JsonArray ?: throw IllegalArgumentException("messages 必须是数组")
        val messages = ArrayList<ChatMessage>()
        for (mEl in messagesEl) {
            val obj = mEl as? JsonObject ?: continue
            val role = obj.str("role").lowercase()
            when (val contentEl = obj["content"]) {
                is JsonPrimitive -> {
                    if (contentEl !is JsonNull) {
                        val txt = contentEl.contentOrNull.orEmpty()
                        if (txt.isNotEmpty()) {
                            messages.add(
                                ChatMessage(
                                    role = if (role == "assistant") Role.ASSISTANT else Role.USER,
                                    content = txt,
                                )
                            )
                        }
                    }
                }
                is JsonArray -> if (role == "assistant") {
                    val text = StringBuilder()
                    val thinking = StringBuilder()
                    val calls = ArrayList<ToolCallItem>()
                    for (pEl in contentEl) {
                        val p = pEl as? JsonObject ?: continue
                        when (p.str("type")) {
                            "text" -> {
                                val t = p.str("text")
                                if (t.isNotEmpty()) {
                                    if (text.isNotEmpty()) text.append("\n")
                                    text.append(t)
                                }
                            }
                            "thinking" -> thinking.append(p.str("thinking"))
                            "tool_use" -> {
                                val name = p.str("name")
                                if (name.isNotBlank()) {
                                    val input = p["input"] as? JsonObject ?: buildJsonObject { }
                                    calls.add(
                                        ToolCallItem(
                                            id = p.str("id").ifBlank { com.abzmdbzb.chat.core.model.newId("toolu") },
                                            name = name,
                                            arguments = input.toString(),
                                        )
                                    )
                                }
                            }
                            else -> Unit
                        }
                    }
                    if (text.isNotEmpty() || calls.isNotEmpty()) {
                        messages.add(ChatMessage(
                            role = Role.ASSISTANT, content = text.toString(), toolCalls = calls,
                            reasoning = if (calls.isEmpty()) "" else thinking.toString(),
                        ))
                    }
                } else {
                    val toolMsgs = ArrayList<ChatMessage>()
                    val text = StringBuilder()
                    val images = ArrayList<ChatAttachment>()
                    for (pEl in contentEl) {
                        val p = pEl as? JsonObject ?: continue
                        when (p.str("type")) {
                            "text" -> {
                                val t = p.str("text")
                                if (t.isNotEmpty()) {
                                    if (text.isNotEmpty()) text.append("\n")
                                    text.append(t)
                                }
                            }
                            "image" -> parseAnthropicImage(p)?.let { images.add(it) }
                            "tool_result" -> {
                                val resText = StringBuilder()
                                val resImages = ArrayList<String>()
                                when (val rc = p["content"]) {
                                    is JsonPrimitive -> if (rc !is JsonNull) resText.append(rc.contentOrNull.orEmpty())
                                    is JsonArray -> for (rEl in rc) {
                                        val rp = rEl as? JsonObject ?: continue
                                        when (rp.str("type")) {
                                            "text" -> {
                                                val t = rp.str("text")
                                                if (t.isNotEmpty()) {
                                                    if (resText.isNotEmpty()) resText.append("\n")
                                                    resText.append(t)
                                                }
                                            }
                                            "image" -> parseAnthropicImage(rp)?.imageBase64?.takeIf { it.isNotBlank() }?.let { resImages.add(it) }
                                        }
                                    }
                                    else -> Unit
                                }
                                val isError = (p["is_error"] as? JsonPrimitive)?.booleanOrNull ?: false
                                toolMsgs.add(
                                    ChatMessage(
                                        role = Role.TOOL,
                                        content = resText.toString().ifBlank { if (isError) "[工具执行失败]" else "" },
                                        toolCallId = p.str("tool_use_id"),
                                        imagesBase64 = resImages,
                                    )
                                )
                            }
                        }
                    }
                    messages.addAll(toolMsgs)
                    if (text.isNotEmpty() || images.isNotEmpty()) {
                        messages.add(ChatMessage(role = Role.USER, content = text.toString(), attachments = images))
                    }
                }
                else -> Unit
            }
        }
        val tools = ArrayList<ToolSpec>()
        (root["tools"] as? JsonArray)?.forEach { tEl ->
            val t = tEl as? JsonObject ?: return@forEach
            val name = t.str("name")
            if (name.isNotBlank()) {
                val schema = t["input_schema"] as? JsonObject ?: buildJsonObject { }
                tools.add(ToolSpec(name, t.str("description"), schema))
            }
        }
        val stream = (root["stream"] as? JsonPrimitive)?.booleanOrNull ?: false
        val temperature = (root["temperature"] as? JsonPrimitive)?.floatOrNull
        val maxTokens = root.positiveInt("max_tokens")
        val thinking = root["thinking"] as? JsonObject
        val mode = thinking?.str("type")
        val requested = (root["output_config"] as? JsonObject)?.str("effort")?.trim()?.takeIf { it.isNotEmpty() }
        val effort = when (mode) {
            "disabled" -> "off"
            "enabled" -> requested ?: "medium"
            "adaptive" -> requested ?: "auto"
            null -> requested
            else -> throw IllegalArgumentException("无法识别 thinking.type")
        }
        val budget = thinking?.positiveInt("budget_tokens")?.takeIf { mode == "enabled" }
        return ParsedAnthropicRequest(model, linkToolResults(messages), systemText.toString(), temperature, tools, stream, maxTokens,
            effort, budget, mode == "adaptive", parseControls(root, tools, claude = true))
    }

    private fun sendAnthropicError(ex: HttpExchange, code: Int, message: String, type: String) {
        val body = buildJsonObject {
            put("type", "error")
            putJsonObject("error") {
                put("type", type)
                put("message", message)
            }
        }
        sendJson(ex, code, body.toString())
    }

    private fun anthropicUsage(usage: UsageInfo?): JsonObject = buildJsonObject {
        put("input_tokens", usage?.promptTokens ?: 0)
        put("output_tokens", usage?.completionTokens ?: 0)
    }

    private fun parseAnthropicToolInput(arguments: String): JsonObject {
        val t = arguments.trim()
        if (t.isEmpty()) return buildJsonObject { }
        return runCatching { json.parseToJsonElement(t) as? JsonObject }.getOrNull() ?: buildJsonObject { put("raw", arguments) }
    }

    private fun handleAnthropicMessages(ex: HttpExchange) {
        if (ex.requestMethod != "POST") return methodNotAllowed(ex, "POST")
        if (!authorizedAnthropic(ex)) return sendAnthropicError(ex, 401, "访问令牌无效或缺失", "authentication_error")
        val raw = readBody(ex)
        val root = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
            ?: return sendAnthropicError(ex, 400, "请求体必须是合法 JSON 对象", "invalid_request_error")
        val parsed = runCatching { parseAnthropicRequest(root) }.getOrElse {
            return sendAnthropicError(ex, 400, it.message ?: "请求参数错误", "invalid_request_error")
        }
        val available = controller.availableModels().map { it.first }
        val validation = ModelValidator.validate(parsed.model, available, controller.modelAliases())
        if (!validation.valid) return sendAnthropicError(ex, 400, validation.message, "invalid_request_error")
        val resolvedModel = validation.exactId ?: parsed.model
        controller.incompatibleRequest(resolvedModel, parsed.controls)?.let {
            return sendAnthropicError(ex, 400, it, "invalid_request_error")
        }
        if (parsed.messages.isEmpty()) return sendAnthropicError(ex, 400, "messages 不能为空", "invalid_request_error")

        val msgId = "msg_" + nowMillis().toString(36) + Random.nextInt(1000, 9999)
        if (!parsed.stream) {
            val result = try {
                runBlocking {
                    controller.chat(
                        model = resolvedModel, queueMs = queueDelay.get() ?: 0L, serviceDefaults = false,
                        messages = parsed.messages,
                        systemPrompt = parsed.systemPrompt,
                        temperature = parsed.temperature,
                        tools = parsed.tools,
                        maxTokens = parsed.maxTokens,
                        reasoningEffort = parsed.reasoningEffort,
                        reasoningBudget = parsed.reasoningBudget,
                        controls = parsed.controls,
                        adaptiveThinking = parsed.adaptiveThinking,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                return sendAnthropicError(ex, 500, t.message ?: "服务端错误", "api_error")
            }
            controller.tick()
            if (!result.success) {
                return sendAnthropicError(ex, 502, result.error ?: "上游请求失败", "api_error")
            }
            val content = buildJsonArray {
                if (result.reasoning.isNotEmpty()) {
                    addJsonObject {
                        put("type", "thinking")
                        put("thinking", result.reasoning)
                    }
                }
                if (result.content.isNotEmpty() || (result.toolCalls.isEmpty() && result.reasoning.isEmpty())) {
                    addJsonObject {
                        put("type", "text")
                        put("text", result.content)
                    }
                }
                result.toolCalls.forEachIndexed { idx, tc ->
                    addJsonObject {
                        put("type", "tool_use")
                        put("id", tc.id.ifBlank { "toolu_${nowMillis().toString(36)}_$idx" })
                        put("name", tc.name)
                        put("input", parseAnthropicToolInput(tc.arguments))
                    }
                }
            }
            val stopReason = when {
                result.toolCalls.isNotEmpty() -> "tool_use"
                result.stopSequence != null -> "stop_sequence"
                result.finishReason?.lowercase() in setOf("length", "max_tokens") -> "max_tokens"
                else -> "end_turn"
            }
            val body = buildJsonObject {
                put("id", msgId)
                put("type", "message")
                put("role", "assistant")
                put("model", result.model.ifBlank { resolvedModel })
                put("content", content)
                put("stop_reason", stopReason)
                put("stop_sequence", result.stopSequence?.let { JsonPrimitive(it) } ?: JsonNull)
                put("usage", anthropicUsage(result.usage))
            }
            sendJson(ex, 200, body.toString())
            return
        }

        // ---- Anthropic SSE 流式 ----
        var sseOut: OutputStream? = null
        var started = false
        var nextIndex = 0
        var openType: String? = null
        var streamedThinking = false
        var streamedText = false

        fun writeRaw(text: String) {
            val out = sseOut ?: return
            try {
                out.write(text.toByteArray(Charsets.UTF_8))
                out.flush()
            } catch (io: IOException) {
                throw CancellationException("client disconnected")
            }
        }

        fun writeEvent(name: String, payload: JsonObject) {
            writeRaw("event: $name\ndata: $payload\n\n")
        }

        fun beginSse() {
            if (started) return
            ex.responseHeaders.set("Content-Type", "text/event-stream; charset=utf-8")
            ex.responseHeaders.set("Cache-Control", "no-cache")
            ex.responseHeaders.set("Connection", "keep-alive")
            ex.responseHeaders.set("X-Accel-Buffering", "no")
            ex.sendResponseHeaders(200, 0)
            sseOut = ex.responseBody
            started = true
            writeEvent(
                "message_start",
                buildJsonObject {
                    put("type", "message_start")
                    putJsonObject("message") {
                        put("id", msgId)
                        put("type", "message")
                        put("role", "assistant")
                        put("model", resolvedModel)
                        putJsonArray("content") { }
                        put("stop_reason", JsonNull)
                        put("stop_sequence", JsonNull)
                        put("usage", anthropicUsage(null))
                    }
                },
            )
        }

        fun closeBlock() {
            val t = openType ?: return
            writeEvent(
                "content_block_stop",
                buildJsonObject {
                    put("type", "content_block_stop")
                    put("index", nextIndex)
                },
            )
            openType = null
            nextIndex++
        }

        fun ensureBlock(kind: String) {
            if (openType == kind) return
            closeBlock()
            beginSse()
            val block = if (kind == "thinking") {
                buildJsonObject {
                    put("type", "thinking")
                    put("thinking", "")
                }
            } else {
                buildJsonObject {
                    put("type", "text")
                    put("text", "")
                }
            }
            writeEvent(
                "content_block_start",
                buildJsonObject {
                    put("type", "content_block_start")
                    put("index", nextIndex)
                    put("content_block", block)
                },
            )
            openType = kind
        }

        fun emitTextDelta(kind: String, text: String) {
            if (text.isEmpty()) return
            if (kind == "thinking") streamedThinking = true else streamedText = true
            beginSse()
            ensureBlock(kind)
            val delta = if (kind == "thinking") {
                buildJsonObject {
                    put("type", "thinking_delta")
                    put("thinking", text)
                }
            } else {
                buildJsonObject {
                    put("type", "text_delta")
                    put("text", text)
                }
            }
            writeEvent(
                "content_block_delta",
                buildJsonObject {
                    put("type", "content_block_delta")
                    put("index", nextIndex)
                    put("delta", delta)
                },
            )
        }

        try {
            val result = streamingChat({
                sseOut?.let { out ->
                    out.write(": keep-alive\n\n".toByteArray())
                    out.flush()
                }
            }) {
                controller.chat(
                    model = resolvedModel, queueMs = queueDelay.get() ?: 0L, serviceDefaults = false,
                    messages = parsed.messages,
                    systemPrompt = parsed.systemPrompt,
                    temperature = parsed.temperature,
                    tools = parsed.tools,
                    maxTokens = parsed.maxTokens,
                    reasoningEffort = parsed.reasoningEffort,
                    reasoningBudget = parsed.reasoningBudget,
                    controls = parsed.controls,
                    adaptiveThinking = parsed.adaptiveThinking,
                    onDelta = { d ->
                        if (d.reasoning.isNotEmpty()) emitTextDelta("thinking", d.reasoning)
                        if (d.content.isNotEmpty()) emitTextDelta("text", d.content)
                    },
                )
            }
            controller.tick()
            if (result.success) {
                beginSse()
                if (!streamedThinking && result.reasoning.isNotEmpty()) emitTextDelta("thinking", result.reasoning)
                if (!streamedText && result.content.isNotEmpty()) emitTextDelta("text", result.content)
                closeBlock()
                if (!streamedThinking && !streamedText && result.content.isEmpty() && result.toolCalls.isEmpty()) {
                    ensureBlock("text")
                    closeBlock()
                }
                result.toolCalls.forEachIndexed { idx, tc ->
                    val blockIdx = nextIndex
                    val callId = tc.id.ifBlank { "toolu_${nowMillis().toString(36)}_$idx" }
                    val args = tc.arguments.ifBlank { "{}" }
                    writeEvent(
                        "content_block_start",
                        buildJsonObject {
                            put("type", "content_block_start")
                            put("index", blockIdx)
                            putJsonObject("content_block") {
                                put("type", "tool_use")
                                put("id", callId)
                                put("name", tc.name)
                                putJsonObject("input") { }
                            }
                        },
                    )
                    writeEvent(
                        "content_block_delta",
                        buildJsonObject {
                            put("type", "content_block_delta")
                            put("index", blockIdx)
                            putJsonObject("delta") {
                                put("type", "input_json_delta")
                                put("partial_json", args)
                            }
                        },
                    )
                    writeEvent(
                        "content_block_stop",
                        buildJsonObject {
                            put("type", "content_block_stop")
                            put("index", blockIdx)
                        },
                    )
                    nextIndex++
                }
                val stopReason = when {
                    result.toolCalls.isNotEmpty() -> "tool_use"
                    result.stopSequence != null -> "stop_sequence"
                    result.finishReason?.lowercase() in setOf("length", "max_tokens") -> "max_tokens"
                    else -> "end_turn"
                }
                writeEvent(
                    "message_delta",
                    buildJsonObject {
                        put("type", "message_delta")
                        putJsonObject("delta") {
                            put("stop_reason", stopReason)
                            put("stop_sequence", result.stopSequence?.let { JsonPrimitive(it) } ?: JsonNull)
                        }
                        put("usage", anthropicUsage(result.usage))
                    },
                )
                writeEvent("message_stop", buildJsonObject { put("type", "message_stop") })
            } else {
                val err = result.error ?: "上游请求失败"
                if (!started) {
                    sendAnthropicError(ex, 502, err, "api_error")
                } else {
                    writeEvent(
                        "error",
                        buildJsonObject {
                            put("type", "error")
                            putJsonObject("error") {
                                put("type", "api_error")
                                put("message", err)
                            }
                        },
                    )
                }
            }
        } catch (ce: CancellationException) {
            runCatching { sseOut?.close() }
        } catch (t: Throwable) {
            if (!started) {
                runCatching { sendAnthropicError(ex, 500, t.message ?: "服务端错误", "api_error") }
            } else {
                runCatching {
                    writeEvent(
                        "error",
                        buildJsonObject {
                            put("type", "error")
                            putJsonObject("error") {
                                put("type", "api_error")
                                put("message", t.message ?: "服务端错误")
                            }
                        },
                    )
                }
            }
        } finally {
            runCatching { sseOut?.close() }
            runCatching { ex.close() }
        }
    }

    /** 非流式响应里的 tool_calls 不带 index 字段（index 仅用于流式分片）。 */
    private fun openAiToolCallsRaw(toolCalls: List<ToolCallItem>): JsonArray = buildJsonArray {
        toolCalls.forEach { tc ->
            addJsonObject {
                put("id", tc.id)
                put("type", "function")
                putJsonObject("function") {
                    put("name", tc.name)
                    put("arguments", tc.arguments.ifBlank { "{}" })
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // 图片 / 视频生成 API
    // ------------------------------------------------------------------

    private fun handleMediaModels(ex: HttpExchange, openAiStyle: Boolean = false) {
        if (ex.requestMethod != "GET") return methodNotAllowed(ex, "GET")
        if (!authorized(ex)) return sendUnauthorized(ex)
        val catalog = controller.media.catalog()
        if (!openAiStyle) {
            sendJson(ex, 200, json.encodeToString(catalog))
            return
        }
        val data = buildJsonArray {
            for (m in catalog.models) addJsonObject {
                put("id", m.id)
                put("object", "model")
                put("owned_by", m.provider.ifBlank { "abzmdbzb" })
                put("media_type", m.kind)
                putJsonObject("capabilities") {
                    put(if (m.kind == "image") "text-to-image" else "text-to-video", true)
                }
                putJsonArray("sizes") { m.sizes.forEach { add(it) } }
                putJsonArray("aspect_ratios") { m.aspectRatios.forEach { add(it) } }
            }
        }
        sendJson(ex, 200, buildJsonObject {
            put("object", "list")
            put("data", data)
        }.toString())
    }

    private fun handleMediaImages(ex: HttpExchange) {
        if (ex.requestMethod != "POST") return methodNotAllowed(ex, "POST")
        if (!authorized(ex)) return sendUnauthorized(ex)
        val raw = readBody(ex)
        val req = runCatching { json.decodeFromString<RemoteImageRequest>(raw) }.getOrNull()
            ?: return sendMediaError(ex, 400, "请求 JSON 无法解析")
        val result = runBlocking { controller.media.generateImage(req) }
        result.fold(
            onSuccess = { sendJson(ex, 200, json.encodeToString(it)) },
            onFailure = { t ->
                val msg = t.message ?: "图片生成失败"
                sendMediaError(ex, mediaErrorStatus(msg), msg)
            },
        )
    }

    private fun handleOpenAiImages(ex: HttpExchange) {
        if (ex.requestMethod != "POST") return methodNotAllowed(ex, "POST")
        if (!authorized(ex)) return sendUnauthorized(ex)
        val raw = readBody(ex)
        val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
            ?: return sendMediaError(ex, 400, "请求 JSON 无法解析", openAiStyle = true)
        val model = obj.str("model").trim()
        val prompt = obj.str("prompt").trim()
        if (model.isBlank() || prompt.isBlank()) {
            return sendMediaError(ex, 400, "model 与 prompt 不能为空", openAiStyle = true)
        }
        val req = RemoteImageRequest(
            model = model,
            prompt = prompt,
            aspectRatio = obj.str("aspect_ratio").ifBlank { "1:1" },
            size = obj.str("size").ifBlank { "1K" },
            n = obj["n"]?.jsonPrimitive?.intOrNull ?: 1,
        )
        val wantB64 = obj.str("response_format") == "b64_json"
        val result = runBlocking { controller.media.generateImage(req) }
        result.fold(
            onSuccess = { res ->
                val origin = originOf(ex)
                val data = buildJsonArray {
                    for (img in res.images) addJsonObject {
                        if (wantB64) {
                            val file = controller.media.resolveMediaFile(img.id)
                            if (file != null) put("b64_json", Base64.getEncoder().encodeToString(file.readBytes()))
                        } else {
                            put("url", origin + img.fileUrl)
                        }
                        put("mime_type", img.mime)
                    }
                }
                sendJson(ex, 200, buildJsonObject {
                    put("created", nowMillis() / 1000)
                    put("model", res.model)
                    put("data", data)
                }.toString())
            },
            onFailure = { t ->
                val msg = t.message ?: "图片生成失败"
                sendMediaError(ex, mediaErrorStatus(msg), msg, openAiStyle = true)
            },
        )
    }

    private fun handleMediaVideoTasks(ex: HttpExchange) {
        if (!authorized(ex)) return sendUnauthorized(ex)
        val suffix = ex.requestURI.path.removePrefix("/api/media/video/tasks").trim('/')
        if (suffix.isEmpty()) {
            if (ex.requestMethod != "POST") return methodNotAllowed(ex, "POST")
            val raw = readBody(ex)
            val req = runCatching { json.decodeFromString<RemoteVideoRequest>(raw) }.getOrNull()
                ?: return sendMediaError(ex, 400, "请求 JSON 无法解析")
            val result = runBlocking { controller.media.createVideoTask(req) }
            result.fold(
                onSuccess = { sendJson(ex, 200, json.encodeToString(it)) },
                onFailure = { t ->
                    val msg = t.message ?: "视频任务创建失败"
                    sendMediaError(ex, mediaErrorStatus(msg), msg)
                },
            )
            return
        }
        val taskId = suffix.substringBefore('/')
        when (ex.requestMethod) {
            "GET" -> {
                val task = controller.media.videoTask(taskId)
                    ?: return sendMediaError(ex, 404, "视频任务不存在或已过期")
                sendJson(ex, 200, json.encodeToString(task))
            }
            "DELETE" -> {
                val task = controller.media.videoTask(taskId)
                    ?: return sendMediaError(ex, 404, "视频任务不存在或已过期")
                controller.media.cancelVideoTask(taskId)
                sendJson(ex, 200, json.encodeToString(controller.media.videoTask(taskId) ?: task.copy(status = "canceled")))
            }
            else -> methodNotAllowed(ex, "GET, DELETE")
        }
    }

    private fun handleOpenAiVideo(ex: HttpExchange) {
        if (ex.requestMethod != "POST") return methodNotAllowed(ex, "POST")
        if (!authorized(ex)) return sendUnauthorized(ex)
        val raw = readBody(ex)
        val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
            ?: return sendMediaError(ex, 400, "请求 JSON 无法解析", openAiStyle = true)
        val model = obj.str("model").trim()
        val prompt = obj.str("prompt").trim()
        if (model.isBlank() || prompt.isBlank()) {
            return sendMediaError(ex, 400, "model 与 prompt 不能为空", openAiStyle = true)
        }
        val req = RemoteVideoRequest(
            model = model,
            prompt = prompt,
            mode = obj.str("mode").ifBlank { "text" },
            seconds = obj.str("seconds").ifBlank { "5" },
            size = obj.str("size").ifBlank { "720P" },
            aspectRatio = obj.str("aspect_ratio").ifBlank { "16:9" },
        )
        val created = runBlocking { controller.media.createVideoTask(req) }.getOrElse { t ->
            return sendMediaError(ex, mediaErrorStatus(t.message ?: ""), t.message ?: "视频任务创建失败", openAiStyle = true)
        }
        val done = runBlocking { controller.media.awaitVideo(created.id) } ?: created
        if (done.status != "completed") {
            val err = done.error ?: "视频生成失败"
            return sendMediaError(ex, mediaErrorStatus(err), err, openAiStyle = true)
        }
        val origin = originOf(ex)
        val url = if (done.fileUrl.isNotBlank()) origin + done.fileUrl else done.url
        sendJson(ex, 200, buildJsonObject {
            put("created", nowMillis() / 1000)
            put("model", done.model)
            put("object", "video.generation")
            putJsonArray("data") {
                addJsonObject {
                    put("url", url)
                    put("video_id", done.id)
                    put("status", done.status)
                    put("model", done.model)
                }
            }
        }.toString())
    }

    private fun handleOpenAiVideoResult(ex: HttpExchange) {
        if (ex.requestMethod != "GET") return methodNotAllowed(ex, "GET")
        if (!authorized(ex)) return sendUnauthorized(ex)
        val id = ex.requestURI.path.removePrefix("/v1/video/results").trim('/').substringBefore('/')
        val task = controller.media.videoTask(id)
            ?: return sendMediaError(ex, 404, "视频任务不存在或已过期", openAiStyle = true)
        val origin = originOf(ex)
        val url = if (task.fileUrl.isNotBlank()) origin + task.fileUrl else task.url
        sendJson(ex, 200, buildJsonObject {
            put("video_id", task.id)
            put("model", task.model)
            put("status", task.status)
            put("progress", task.progress)
            put("elapsed_seconds", task.elapsedSec)
            task.error?.let { put("error", JsonObject(mapOf("message" to JsonPrimitive(it)))) }
            putJsonArray("data") {
                addJsonObject {
                    put("url", url)
                    put("video_id", task.id)
                    put("status", task.status)
                    put("model", task.model)
                }
            }
        }.toString())
    }

    private fun handleMediaFile(ex: HttpExchange) {
        if (ex.requestMethod != "GET" && ex.requestMethod != "HEAD") return methodNotAllowed(ex, "GET")
        if (!authorized(ex)) return sendUnauthorized(ex)
        val fileId = ex.requestURI.path.removePrefix("/api/media/files").trim('/').substringBefore('/')
        val file = controller.media.resolveMediaFile(fileId)
            ?: return sendMediaError(ex, 404, "媒体文件不存在或已过期")
        val total = file.length()
        val mime = controller.media.contentTypeOf(file)
        var start = 0L
        var end = if (total > 0) total - 1 else 0L
        var partial = false
        val rangeHeader = ex.requestHeaders.getFirst("Range")
        if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
            val spec = rangeHeader.removePrefix("bytes=").substringBefore(',').trim()
            val parts = spec.split("-")
            if (parts.size == 2) {
                val s = parts[0].trim().toLongOrNull()
                val e = parts[1].trim().toLongOrNull()
                if (s != null && total > 0) {
                    start = s.coerceIn(0, total - 1)
                    end = (e ?: (total - 1)).coerceIn(start, total - 1)
                    partial = true
                } else if (e != null && total > 0) {
                    start = (total - e).coerceAtLeast(0)
                    end = total - 1
                    partial = true
                }
            }
        }
        val length = if (total == 0L) 0L else end - start + 1
        ex.responseHeaders.set("Content-Type", mime)
        ex.responseHeaders.set("Accept-Ranges", "bytes")
        ex.responseHeaders.set("Cache-Control", "private, max-age=3600")
        if (partial) ex.responseHeaders.set("Content-Range", "bytes $start-$end/$total")
        ex.sendResponseHeaders(if (partial) 206 else 200, if (ex.requestMethod == "HEAD") -1 else length)
        if (ex.requestMethod == "HEAD") {
            ex.close()
            return
        }
        ex.responseBody.use { out ->
            file.inputStream().use { input ->
                var skipped = 0L
                while (skipped < start) {
                    val skippedNow = input.skip(start - skipped)
                    if (skippedNow <= 0) break
                    skipped += skippedNow
                }
                var remain = length
                val buf = ByteArray(64 * 1024)
                while (remain > 0) {
                    val read = input.read(buf, 0, minOf(buf.size.toLong(), remain).toInt())
                    if (read <= 0) break
                    out.write(buf, 0, read)
                    remain -= read
                }
            }
        }
    }

    private fun mediaErrorStatus(message: String): Int = when {
        // 参数/模型校验错误
        message.contains("不能为空") || message.contains("缺少") || message.contains("不能用于") ||
            message.contains("没有可用") || message.contains("请求 JSON") || message.contains("仅支持") ||
            message.contains("不支持") || message.contains("无效") -> 400
        // 上游队列满 / 限流：用 429，避免 Cloudflare 把源站 502 替换成自己的 502 HTML 错误页
        message.contains("队列") || message.contains("限流") || message.contains("稍后重试") ||
            message.contains("queue", true) || message.contains("rate limit", true) ||
            message.contains("too many", true) -> 429
        // 其余上游生成失败一律用 422 透传 JSON 错误体，不再返回会被 Cloudflare 吞掉的 502
        else -> 422
    }

    private fun sendMediaError(ex: HttpExchange, code: Int, message: String, openAiStyle: Boolean = false) {
        val body = if (openAiStyle) {
            buildJsonObject {
                putJsonObject("error") {
                    put("message", message)
                    put("type", "media_generation_error")
                }
            }
        } else {
            buildJsonObject {
                put("success", false)
                put("error", message)
                put("message", message)
            }
        }
        sendJson(ex, code, body.toString())
    }

    private fun originOf(ex: HttpExchange): String {
        val proto = ex.requestHeaders.getFirst("X-Forwarded-Proto")?.substringBefore(',')?.trim()
            ?.takeIf { it.isNotEmpty() } ?: "http"
        val host = ex.requestHeaders.getFirst("X-Forwarded-Host")?.substringBefore(',')?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: ex.requestHeaders.getFirst("Host")?.trim()
            ?: "127.0.0.1:${settings.port}"
        return "$proto://$host"
    }

    companion object {
        const val VERSION = "1.4.0"
        /** 上下文超限时的最大降级重试次数。 */
        private const val MAX_OVERFLOW_FALLBACKS = 2
    }
}

internal fun JsonObject.str(key: String): String {
    val el: JsonElement = this[key] ?: return ""
    if (el is JsonNull) return ""
    return if (el is JsonPrimitive) el.contentOrNull.orEmpty() else ""
}
