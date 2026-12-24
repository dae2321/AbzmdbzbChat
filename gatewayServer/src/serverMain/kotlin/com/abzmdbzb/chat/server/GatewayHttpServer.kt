package com.abzmdbzb.chat.server

import com.abzmdbzb.chat.core.catalog.ModelValidator
import com.abzmdbzb.chat.core.engine.ChatResult
import com.abzmdbzb.chat.core.protocol.ToolSpec
import com.abzmdbzb.chat.core.remote.RemoteAutoRouteField
import com.abzmdbzb.chat.core.remote.RemoteAutoRouteInfo
import com.abzmdbzb.chat.core.remote.RemoteAutoRouteSaveRequest
import com.abzmdbzb.chat.core.remote.RemoteChatRequest
import com.abzmdbzb.chat.core.remote.RemoteDeltaEvent
import com.abzmdbzb.chat.core.remote.RemoteDoneEvent
import com.abzmdbzb.chat.core.remote.RemoteHealth
import com.abzmdbzb.chat.core.remote.RemoteImageRequest
import com.abzmdbzb.chat.core.remote.RemoteMediaModel
import com.abzmdbzb.chat.core.remote.RemoteMediaModelsResponse
import com.abzmdbzb.chat.core.remote.RemoteModelsResponse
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
import java.util.concurrent.Executors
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
    private var executor = Executors.newCachedThreadPool { r ->
        Thread(r, "abz-gateway-http").apply { isDaemon = true }
    }

    fun start() {
        val srv = HttpServer.create(InetSocketAddress(settings.host, settings.port), 0)
        srv.executor = executor
        srv.createContext("/api/health") { ex -> handle(ex) { handleHealth(ex) } }
        srv.createContext("/api/models") { ex -> handle(ex) { handleModels(ex) } }
        srv.createContext("/api/auto-route") { ex -> handle(ex) { handleAutoRoute(ex) } }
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
        srv.createContext("/v1/chat/completions") { ex -> handle(ex) { handleOpenAiChat(ex) } }
        srv.createContext("/v1/messages") { ex -> handle(ex) { handleAnthropicMessages(ex) } }
        srv.createContext("/") { ex ->
            if (ex.requestURI.path == "/") {
                sendJson(
                    ex, 200,
                    """{"name":"Abzmdbzb Gateway","version":"${VERSION}","api":["/api/health","/api/models","/api/auto-route","/api/chat","/api/embeddings","/api/automation/status","/api/automation/run","/api/automation/test-email","/api/media/models","/api/media/images","/api/media/video/tasks","/v1/models","/v1/embeddings","/v1/chat/completions","/v1/messages","/v1/images/generations","/v1/images/models","/v1/video/generations","/v1/video/results","/v1/video/models"]}""",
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
        val remote = controller.remoteModels()
        val models = if (controller.serverSettings.autoRouteEnabled && remote.isNotEmpty()) {
            listOf(com.abzmdbzb.chat.core.remote.RemoteModelInfo(AUTO_MODEL_ID, "Auto 智能路由")) + remote
        } else {
            remote
        }
        val default = controller.config.defaultModel.takeIf { m -> m.isNotBlank() && models.any { it.id == m } }
            ?: models.firstOrNull { it.id != AUTO_MODEL_ID }?.id
            ?: AUTO_MODEL_ID
        sendJson(ex, 200, json.encodeToString(RemoteModelsResponse(models, default)))
    }

    private fun handleAutoRoute(ex: HttpExchange) {
        when (ex.requestMethod) {
            "GET" -> {
                if (!authorized(ex)) return sendUnauthorized(ex)
                sendAutoRouteInfo(ex)
            }
            "POST", "PUT" -> {
                if (!authorized(ex)) return sendUnauthorized(ex)
                val raw = ex.requestBody.readBytes().toString(Charsets.UTF_8)
                if (raw.length > 220_000) return sendJson(ex, 400, """{"error":"too_large","message":"配置超过 200KB，拒绝保存"}""")
                val req = runCatching { json.decodeFromString<RemoteAutoRouteSaveRequest>(raw) }.getOrNull()
                    ?: return sendJson(ex, 400, """{"error":"bad_request","message":"请求 JSON 无法解析"}""")
                val count = req.preference.size + req.flagshipModels.size + req.fallbackModels.size
                if (count > 500 || (req.preference + req.flagshipModels + req.fallbackModels).any { it.length > 200 }) {
                    return sendJson(ex, 400, """{"error":"bad_request","message":"模型列表过长或条目非法"}""")
                }
                val current = controller.legacy.loadAutoRoute()
                val data = current.data
                if (!current.exists || data == null) {
                    val msg = current.error ?: "auto_route.json 不存在，无法保存"
                    return sendJson(ex, 400, buildJsonObject {
                        put("error", "auto_route_unavailable")
                        put("message", msg)
                    }.toString())
                }
                val saved = controller.legacy.saveAutoRoute(
                    originalRaw = data.raw,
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
            error = file.error ?: if (data == null) "auto_route.json 不可用" else null,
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
        // 请求的模型可能被自动解析为规范 ID（别名 / 大小写 / 省略前缀 / 单字偏差）
        var effectiveModel = req.model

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
                model = result.model.ifBlank { effectiveModel },
                providerName = result.providerName,
                keyLabel = result.keyLabel,
                attempts = result.attempts,
                resumes = result.resumes,
                elapsedMs = result.elapsedMs,
                toolCalls = result.toolCalls,
            )
            emit(json.encodeToString(done))
        }

        try {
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
            val result = runBlocking {
                controller.chat(
                    model = effectiveModel,
                    messages = req.messages,
                    systemPrompt = req.systemPrompt,
                    temperature = req.temperature,
                    tools = req.tools.map { ToolSpec(it.name, it.description, it.parameters) },
                    maxTokens = req.maxTokens,
                    reasoningEffort = req.reasoningEffort,
                    reasoningBudget = req.reasoningBudget,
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
            runCatching { emitDone(ChatResult(success = false, error = t.message ?: "服务端错误", model = effectiveModel)) }
        } finally {
            runCatching { out.close() }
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

    private fun handleAutomationRun(ex: HttpExchange) {
        if (ex.requestMethod != "POST") return methodNotAllowed(ex, "POST")
        if (!authorized(ex)) return sendUnauthorized(ex)
        val raw = ex.requestBody.readBytes().toString(Charsets.UTF_8)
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

    /**
     * POST /v1/embeddings、/api/embeddings：
     * 请求体兼容 OpenAI 格式（model 可留空或填 auto，input 支持字符串或字符串数组，可选 dimensions）；
     * 网关自动选择可用的上游嵌入模型（当前为 AMD Radeon 的 Qwen3-Embedding-8B），并返回 OpenAI 格式向量。
     */
    private fun handleEmbeddings(ex: HttpExchange) {
        if (ex.requestMethod != "POST") return methodNotAllowed(ex, "POST")
        if (!authorized(ex)) return sendJson(ex, 401, """{"error":{"message":"访问令牌无效或缺失","type":"authentication_error"}}""")
        val raw = ex.requestBody.readBytes().toString(Charsets.UTF_8)
        if (raw.length > 300_000) {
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

        val result = runBlocking { controller.embedding.embed(controller.config, model, inputs, dimensions) }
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
        val data = buildJsonArray {
            controller.availableModels().forEach { (id, provider) ->
                val rec = if (id == AUTO_MODEL_ID) null else controller.automation.modelRecord(id)
                addJsonObject {
                    put("id", id)
                    put("object", "model")
                    put("created", created)
                    put("owned_by", provider.ifBlank { "abzmdbzb" })
                    if (rec != null) {
                        put("context_length", rec.contextLength ?: 0)
                        put("max_output_tokens", rec.maxOutputTokens ?: 0)
                        if (rec.aliases.isNotEmpty()) {
                            put("aliases", buildJsonArray { rec.aliases.forEach { add(JsonPrimitive(it)) } })
                        }
                        rec.reasoningSpec?.let { r ->
                            put("reasoning", buildJsonObject {
                                put("supported", r.supported)
                                put("style", r.style)
                                put("field", r.field)
                                put("can_disable", r.canDisable)
                                put("note", r.note)
                                put("values", buildJsonArray { r.tiers.forEach { add(JsonPrimitive(it)) } })
                                if (r.budgetMax > 0) put("max_budget", r.budgetMax)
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
    )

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
                    messages.add(ChatMessage(role = Role.ASSISTANT, content = text.toString(), toolCalls = calls))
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
        val maxTokens = ((root["max_tokens"] as? JsonPrimitive)?.intOrNull
            ?: (root["max_completion_tokens"] as? JsonPrimitive)?.intOrNull)?.takeIf { it > 0 }
        return ParsedOpenAiRequest(model, messages, temperature, tools, stream, includeUsage, maxTokens)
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

    private fun handleOpenAiChat(ex: HttpExchange) {
        if (ex.requestMethod != "POST") return methodNotAllowed(ex, "POST")
        if (!authorized(ex)) return sendOpenAiError(ex, 401, "访问令牌无效或缺失", "authentication_error")
        val raw = ex.requestBody.readBytes().toString(Charsets.UTF_8)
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
        if (parsed.messages.isEmpty()) {
            return sendOpenAiError(ex, 400, "messages 不能为空", "invalid_request_error")
        }
        val reqId = "chatcmpl-" + nowMillis().toString(36) + "-" + Random.nextInt(1000, 9999)
        val created = nowMillis() / 1000
        if (!parsed.stream) {
            val result = try {
                runBlocking {
                    controller.chat(
                        model = resolvedModel,
                        messages = parsed.messages,
                        systemPrompt = "",
                        temperature = parsed.temperature,
                        tools = parsed.tools,
                        maxTokens = parsed.maxTokens,
                    )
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
            val result = runBlocking {
                controller.chat(
                    model = resolvedModel,
                    messages = parsed.messages,
                    systemPrompt = "",
                    temperature = parsed.temperature,
                    tools = parsed.tools,
                    maxTokens = parsed.maxTokens,
                    onDelta = { d ->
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
                            emitData(chunkBody(resolvedModel, delta))
                        }
                    },
                )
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
                        messages.add(ChatMessage(role = Role.ASSISTANT, content = text.toString(), toolCalls = calls))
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
        val maxTokens = (root["max_tokens"] as? JsonPrimitive)?.intOrNull?.takeIf { it > 0 }
        return ParsedAnthropicRequest(model, messages, systemText.toString(), temperature, tools, stream, maxTokens)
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
        val raw = ex.requestBody.readBytes().toString(Charsets.UTF_8)
        val root = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
            ?: return sendAnthropicError(ex, 400, "请求体必须是合法 JSON 对象", "invalid_request_error")
        val parsed = runCatching { parseAnthropicRequest(root) }.getOrElse {
            return sendAnthropicError(ex, 400, it.message ?: "请求参数错误", "invalid_request_error")
        }
        val available = controller.availableModels().map { it.first }
        val validation = ModelValidator.validate(parsed.model, available, controller.modelAliases())
        if (!validation.valid) return sendAnthropicError(ex, 400, validation.message, "invalid_request_error")
        val resolvedModel = validation.exactId ?: parsed.model
        if (parsed.messages.isEmpty()) return sendAnthropicError(ex, 400, "messages 不能为空", "invalid_request_error")

        val msgId = "msg_" + nowMillis().toString(36) + Random.nextInt(1000, 9999)
        if (!parsed.stream) {
            val result = try {
                runBlocking {
                    controller.chat(
                        model = resolvedModel,
                        messages = parsed.messages,
                        systemPrompt = parsed.systemPrompt,
                        temperature = parsed.temperature,
                        tools = parsed.tools,
                        maxTokens = parsed.maxTokens,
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
                put("stop_sequence", JsonNull)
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
            val result = runBlocking {
                controller.chat(
                    model = resolvedModel,
                    messages = parsed.messages,
                    systemPrompt = parsed.systemPrompt,
                    temperature = parsed.temperature,
                    tools = parsed.tools,
                    maxTokens = parsed.maxTokens,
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
                    result.finishReason?.lowercase() in setOf("length", "max_tokens") -> "max_tokens"
                    else -> "end_turn"
                }
                writeEvent(
                    "message_delta",
                    buildJsonObject {
                        put("type", "message_delta")
                        putJsonObject("delta") {
                            put("stop_reason", stopReason)
                            put("stop_sequence", JsonNull)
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
        val raw = ex.requestBody.readBytes().toString(Charsets.UTF_8)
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
        val raw = ex.requestBody.readBytes().toString(Charsets.UTF_8)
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
            val raw = ex.requestBody.readBytes().toString(Charsets.UTF_8)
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
        val raw = ex.requestBody.readBytes().toString(Charsets.UTF_8)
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
            return sendMediaError(ex, 502, done.error ?: "视频生成失败", openAiStyle = true)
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

    private fun mediaErrorStatus(message: String): Int =
        if (message.contains("不能为空") || message.contains("缺少") || message.contains("不能用于") ||
            message.contains("没有可用") || message.contains("请求 JSON")
        ) 400 else 502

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
        const val VERSION = "1.1.2"
    }
}

internal fun JsonObject.str(key: String): String {
    val el: JsonElement = this[key] ?: return ""
    if (el is JsonNull) return ""
    return if (el is JsonPrimitive) el.contentOrNull.orEmpty() else ""
}
