package com.abzmdbzb.chat.server

import com.abzmdbzb.chat.core.catalog.ModelValidator
import com.abzmdbzb.chat.core.engine.ChatResult
import com.abzmdbzb.chat.core.protocol.ToolSpec
import com.abzmdbzb.chat.core.remote.RemoteChatRequest
import com.abzmdbzb.chat.core.remote.RemoteDeltaEvent
import com.abzmdbzb.chat.core.remote.RemoteDoneEvent
import com.abzmdbzb.chat.core.remote.RemoteHealth
import com.abzmdbzb.chat.core.remote.RemoteModelsResponse
import com.abzmdbzb.chat.core.store.nowMillis
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.Executors

/**
 * 远程网关 HTTP API（零额外框架，基于 JDK HttpServer）：
 * - GET  /api/health   健康检查
 * - GET  /api/models   可用模型列表
 * - POST /api/chat     NDJSON 流式对话（delta* + done）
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
    private var executor = Executors.newCachedThreadPool { r ->
        Thread(r, "abz-gateway-http").apply { isDaemon = true }
    }

    fun start() {
        val srv = HttpServer.create(InetSocketAddress(settings.host, settings.port), 0)
        srv.executor = executor
        srv.createContext("/api/health") { ex -> handle(ex) { handleHealth(ex) } }
        srv.createContext("/api/models") { ex -> handle(ex) { handleModels(ex) } }
        srv.createContext("/api/chat") { ex -> handle(ex) { handleChat(ex) } }
        srv.createContext("/") { ex ->
            if (ex.requestURI.path == "/") {
                sendJson(
                    ex, 200,
                    """{"name":"Abzmdbzb Gateway","version":"${VERSION}","api":["/api/health","/api/models","/api/chat"]}""",
                )
            } else {
                sendJson(ex, 404, """{"error":"not_found"}""")
            }
        }
        srv.start()
        server = srv
    }

    fun stop() {
        runCatching { server?.stop(0) }
        server = null
        runCatching { executor.shutdownNow() }
        executor = Executors.newCachedThreadPool { r ->
            Thread(r, "abz-gateway-http").apply { isDaemon = true }
        }
    }

    private fun handle(ex: HttpExchange, block: () -> Unit) {
        try {
            block()
        } catch (ce: CancellationException) {
            runCatching { ex.close() }
        } catch (t: Throwable) {
            runCatching {
                sendJson(ex, 500, """{"error":${json.encodeToString(t.message ?: "internal_error")}}""")
            }
            runCatching { ex.close() }
        }
    }

    private fun authorized(ex: HttpExchange): Boolean {
        val expected = settings.accessToken.trim()
        if (expected.isEmpty()) return true
        val header = ex.requestHeaders.getFirst("Authorization")?.trim().orEmpty()
        return header == "Bearer $expected"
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

    private fun handleHealth(ex: HttpExchange) {
        if (ex.requestMethod != "GET") return methodNotAllowed(ex, "GET")
        // 健康检查也要求令牌（客户端测试连接会携带），避免探测配置
        if (!authorized(ex)) return sendUnauthorized(ex)
        val models = controller.remoteModels()
        val health = RemoteHealth(
            ok = true,
            name = "Abzmdbzb Gateway",
            version = VERSION,
            uptimeSec = (nowMillis() - controller.startedAt) / 1000,
            providers = controller.config.providers.count { it.enabled },
            models = models.size,
        )
        sendJson(ex, 200, json.encodeToString(health))
    }

    private fun handleModels(ex: HttpExchange) {
        if (ex.requestMethod != "GET") return methodNotAllowed(ex, "GET")
        if (!authorized(ex)) return sendUnauthorized(ex)
        val models = controller.remoteModels()
        val default = controller.config.defaultModel.ifBlank { models.firstOrNull()?.id ?: "" }
        sendJson(ex, 200, json.encodeToString(RemoteModelsResponse(models, default)))
    }

    private fun handleChat(ex: HttpExchange) {
        if (ex.requestMethod != "POST") return methodNotAllowed(ex, "POST")
        if (!authorized(ex)) return sendUnauthorized(ex)
        val raw = ex.requestBody.readBytes().toString(Charsets.UTF_8)
        val req = runCatching { json.decodeFromString<RemoteChatRequest>(raw) }.getOrNull()
        if (req == null) return sendJson(ex, 400, """{"error":"bad_request","message":"请求 JSON 无法解析"}""")

        ex.responseHeaders.set("Content-Type", "application/x-ndjson; charset=utf-8")
        ex.responseHeaders.set("Cache-Control", "no-cache")
        ex.sendResponseHeaders(200, 0)
        val out = ex.responseBody

        fun emit(line: String) {
            try {
                out.write((line + "\n").toByteArray(Charsets.UTF_8))
                out.flush()
            } catch (io: IOException) {
                throw CancellationException("client disconnected")
            }
        }

        fun emitDone(result: ChatResult) {
            val done = RemoteDoneEvent(
                success = result.success,
                content = result.content,
                reasoning = result.reasoning,
                finishReason = result.finishReason,
                usage = result.usage,
                error = result.error,
                model = result.model.ifBlank { req.model },
                providerName = result.providerName,
                keyLabel = result.keyLabel,
                attempts = result.attempts,
                resumes = result.resumes,
                elapsedMs = result.elapsedMs,
                toolCalls = result.toolCalls,
            )
            emit(json.encodeToString(done))
        }

        val available = controller.availableModels().map { it.first }
        val validation = ModelValidator.validate(req.model, available)
        if (!validation.valid) {
            return emitDone(ChatResult(success = false, error = validation.message, model = req.model))
        }
        if (req.model.isBlank()) {
            return emitDone(ChatResult(success = false, error = "请求缺少模型 ID", model = ""))
        }

        try {
            val result = runBlocking {
                controller.engine.chat(
                    config = controller.config,
                    model = req.model,
                    messages = req.messages,
                    systemPrompt = req.systemPrompt,
                    temperature = req.temperature,
                    tools = req.tools.map { ToolSpec(it.name, it.description, it.parameters) },
                    onDelta = { d ->
                        if (d.content.isNotEmpty() || d.reasoning.isNotEmpty() || d.finishReason != null || d.usage != null) {
                            val ev = RemoteDeltaEvent(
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
            runCatching { out.close() }
        } catch (t: Throwable) {
            runCatching { emitDone(ChatResult(success = false, error = t.message ?: "服务端错误", model = req.model)) }
        } finally {
            runCatching { out.close() }
            runCatching { ex.close() }
        }
    }

    companion object {
        const val VERSION = "1.0.0"
    }
}