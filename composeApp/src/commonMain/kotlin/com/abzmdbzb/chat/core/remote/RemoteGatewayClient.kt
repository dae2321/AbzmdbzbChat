package com.abzmdbzb.chat.core.remote

import com.abzmdbzb.chat.core.engine.ChatBackend
import com.abzmdbzb.chat.core.engine.ChatResult
import com.abzmdbzb.chat.core.model.GatewayConfig
import com.abzmdbzb.chat.core.model.generationFor
import com.abzmdbzb.chat.core.model.resolveRequestMaxTokens
import com.abzmdbzb.chat.core.model.resolveRequestTemperature
import com.abzmdbzb.chat.core.net.HttpRequest
import com.abzmdbzb.chat.core.net.HttpStatusException
import com.abzmdbzb.chat.core.net.HttpTransport
import com.abzmdbzb.chat.core.protocol.ChatDelta
import com.abzmdbzb.chat.core.protocol.ToolSpec
import com.abzmdbzb.chat.model.ChatMessage
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * 远程网关客户端：只负责通过 HTTP 接入 Ubuntu 网关服务端的 API（健康检查、模型列表、流式对话）。
 * 所有选 key、协议转换、重试、续传、日志都在服务端完成，客户端本地零网关开销。
 */
class RemoteGatewayClient(private val transport: HttpTransport) : ChatBackend {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    private fun baseUrl(settings: com.abzmdbzb.chat.core.model.AppSettings): String =
        settings.gatewayUrl.trim().trimEnd('/').ifBlank { "http://127.0.0.1:8787" }

    private fun headers(token: String): Map<String, String> = buildMap {
        put("Content-Type", "application/json; charset=utf-8")
        put("Accept", "application/json, application/x-ndjson")
        if (token.isNotBlank()) put("Authorization", "Bearer ${token.trim()}")
    }

    private fun extractErrorMessage(body: String): String? = runCatching {
        val root = json.parseToJsonElement(body).jsonObject
        root["message"]?.jsonPrimitive?.contentOrNull
            ?: (root["error"] as? JsonObject)?.get("message")?.jsonPrimitive?.contentOrNull
            ?: (root["error"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
    }.getOrNull()?.takeIf { it.isNotBlank() }

    private fun friendlyError(t: Throwable): String = when (t) {
        is HttpStatusException -> when (t.code) {
            400 -> extractErrorMessage(t.responseBody)?.let { "网关拒绝：$it" }
                ?: "网关请求参数有误（HTTP 400）"
            401, 403 -> "网关鉴权失败（HTTP ${t.code}）"
            404 -> "网关接口不存在（HTTP 404），请确认服务端版本"
            else -> extractErrorMessage(t.responseBody)?.let { "网关返回错误（HTTP ${t.code}）：$it" }
                ?: "网关返回 HTTP ${t.code}：${t.responseBody.take(200)}"
        }
        else -> {
            val msg = t.message ?: "连接失败"
            if (msg.contains("timeout", true)) "连接网关超时：$msg" else "无法连接网关：$msg"
        }
    }

    suspend fun health(baseUrl: String, token: String): Result<RemoteHealth> {
        val url = baseUrl.trim().trimEnd('/').ifBlank { "http://127.0.0.1:8787" }
        return try {
            val res = transport.execute(
                HttpRequest(
                    url = "$url/api/health",
                    method = "GET",
                    headers = mapOf("Accept" to "application/json").let { h ->
                        if (token.isBlank()) h else h + ("Authorization" to "Bearer ${token.trim()}")
                    },
                    readTimeoutMs = 12_000,
                )
            )
            if (!res.isSuccessful) throw HttpStatusException(res.code, res.body, res.headers)
            Result.success(json.decodeFromString<RemoteHealth>(res.body))
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(IllegalStateException(friendlyError(t)))
        }
    }

    suspend fun listModels(baseUrl: String, token: String): Result<RemoteModelsResponse> {
        val url = baseUrl.trim().trimEnd('/').ifBlank { "http://127.0.0.1:8787" }
        return try {
            val res = transport.execute(
                HttpRequest(
                    url = "$url/api/models",
                    method = "GET",
                    headers = mapOf("Accept" to "application/json").let { h ->
                        if (token.isBlank()) h else h + ("Authorization" to "Bearer ${token.trim()}")
                    },
                    readTimeoutMs = 20_000,
                )
            )
            if (!res.isSuccessful) throw HttpStatusException(res.code, res.body, res.headers)
            Result.success(json.decodeFromString<RemoteModelsResponse>(res.body))
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(IllegalStateException(friendlyError(t)))
        }
    }

    // ------------------------------------------------------------------
    // 图片 / 视频生成
    // ------------------------------------------------------------------

    private fun normalizeBase(baseUrl: String): String =
        baseUrl.trim().trimEnd('/').ifBlank { "http://127.0.0.1:8787" }

    suspend fun mediaModels(baseUrl: String, token: String): Result<RemoteMediaModelsResponse> {
        val url = normalizeBase(baseUrl)
        return try {
            val res = transport.execute(
                HttpRequest(
                    url = "$url/api/media/models",
                    method = "GET",
                    headers = mapOf("Accept" to "application/json").let { h ->
                        if (token.isBlank()) h else h + ("Authorization" to "Bearer ${token.trim()}")
                    },
                    readTimeoutMs = 20_000,
                )
            )
            if (!res.isSuccessful) throw HttpStatusException(res.code, res.body, res.headers)
            Result.success(json.decodeFromString<RemoteMediaModelsResponse>(res.body))
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(IllegalStateException(friendlyError(t)))
        }
    }

    suspend fun generateImage(baseUrl: String, token: String, req: RemoteImageRequest): Result<RemoteImageResult> {
        val url = normalizeBase(baseUrl)
        return try {
            val res = transport.execute(
                HttpRequest(
                    url = "$url/api/media/images",
                    method = "POST",
                    headers = headers(token),
                    body = json.encodeToString(req),
                    readTimeoutMs = 360_000,
                )
            )
            if (!res.isSuccessful) throw HttpStatusException(res.code, res.body, res.headers)
            Result.success(json.decodeFromString<RemoteImageResult>(res.body))
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(IllegalStateException(friendlyError(t)))
        }
    }

    suspend fun createVideoTask(baseUrl: String, token: String, req: RemoteVideoRequest): Result<RemoteVideoTask> {
        val url = normalizeBase(baseUrl)
        return try {
            val res = transport.execute(
                HttpRequest(
                    url = "$url/api/media/video/tasks",
                    method = "POST",
                    headers = headers(token),
                    body = json.encodeToString(req),
                    readTimeoutMs = 90_000,
                )
            )
            if (!res.isSuccessful) throw HttpStatusException(res.code, res.body, res.headers)
            Result.success(json.decodeFromString<RemoteVideoTask>(res.body))
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(IllegalStateException(friendlyError(t)))
        }
    }

    suspend fun videoTask(baseUrl: String, token: String, taskId: String): Result<RemoteVideoTask> {
        val url = normalizeBase(baseUrl)
        return try {
            val res = transport.execute(
                HttpRequest(
                    url = "$url/api/media/video/tasks/${taskId.trim()}",
                    method = "GET",
                    headers = mapOf("Accept" to "application/json").let { h ->
                        if (token.isBlank()) h else h + ("Authorization" to "Bearer ${token.trim()}")
                    },
                    readTimeoutMs = 30_000,
                )
            )
            if (!res.isSuccessful) throw HttpStatusException(res.code, res.body, res.headers)
            Result.success(json.decodeFromString<RemoteVideoTask>(res.body))
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(IllegalStateException(friendlyError(t)))
        }
    }

    suspend fun cancelVideoTask(baseUrl: String, token: String, taskId: String): Result<RemoteVideoTask> {
        val url = normalizeBase(baseUrl)
        return try {
            val res = transport.execute(
                HttpRequest(
                    url = "$url/api/media/video/tasks/${taskId.trim()}",
                    method = "DELETE",
                    headers = mapOf("Accept" to "application/json").let { h ->
                        if (token.isBlank()) h else h + ("Authorization" to "Bearer ${token.trim()}")
                    },
                    readTimeoutMs = 30_000,
                )
            )
            if (!res.isSuccessful) throw HttpStatusException(res.code, res.body, res.headers)
            Result.success(json.decodeFromString<RemoteVideoTask>(res.body))
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(IllegalStateException(friendlyError(t)))
        }
    }

    private fun mediaRequest(baseUrl: String, token: String, fileUrlOrUrl: String, readTimeoutMs: Long): HttpRequest {
        val path = fileUrlOrUrl.trim()
        val gatewayFile = path.startsWith("/")
        val sameGateway = !gatewayFile && path.startsWith(normalizeBase(baseUrl))
        val url = if (gatewayFile) normalizeBase(baseUrl) + path else path
        val headers = buildMap {
            put("Accept", "*/*")
            if ((gatewayFile || sameGateway) && token.isNotBlank()) put("Authorization", "Bearer ${token.trim()}")
        }
        return HttpRequest(url = url, method = "GET", headers = headers, readTimeoutMs = readTimeoutMs)
    }

    suspend fun downloadMediaBytes(baseUrl: String, token: String, fileUrlOrUrl: String): Result<ByteArray> = try {
        Result.success(transport.downloadBytes(mediaRequest(baseUrl, token, fileUrlOrUrl, 360_000)))
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        Result.failure(IllegalStateException(friendlyError(t)))
    }

    suspend fun downloadMediaToFile(baseUrl: String, token: String, fileUrlOrUrl: String, destPath: String): Result<Long> = try {
        Result.success(transport.download(mediaRequest(baseUrl, token, fileUrlOrUrl, 360_000), destPath))
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        Result.failure(IllegalStateException(friendlyError(t)))
    }

    /**
     * 调用网关嵌入接口（/api/embeddings），网关自动选择可用的上游嵌入模型。
     * 默认维度 1024，足以支撑本地语义检索且显著降低索引体积。
     */
    suspend fun embed(
        baseUrl: String,
        token: String,
        inputs: List<String>,
        dimensions: Int = 1024,
        model: String = "auto",
    ): Result<RemoteEmbeddingResult> {
        if (inputs.isEmpty()) return Result.success(RemoteEmbeddingResult())
        val url = baseUrl.trim().trimEnd('/').ifBlank { "http://127.0.0.1:8787" }
        val body = buildJsonObject {
            put("model", model)
            putJsonArray("input") { inputs.forEach { add(it) } }
            if (dimensions > 0) put("dimensions", dimensions)
        }.toString()
        return try {
            val res = transport.execute(
                HttpRequest(
                    url = "$url/api/embeddings",
                    method = "POST",
                    headers = headers(token),
                    body = body,
                    readTimeoutMs = 60_000,
                )
            )
            if (!res.isSuccessful) throw HttpStatusException(res.code, res.body, res.headers)
            val root = json.parseToJsonElement(res.body).jsonObject
            val data = root["data"]?.jsonArray ?: error("网关响应缺少 data")
            val vectors = data.mapIndexedNotNull { fallbackIndex, el ->
                val obj = el as? JsonObject ?: return@mapIndexedNotNull null
                val index = obj["index"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: fallbackIndex
                val vector = obj["embedding"]?.jsonArray?.mapNotNull { it.jsonPrimitive.floatOrNull } ?: return@mapIndexedNotNull null
                if (vector.isEmpty()) return@mapIndexedNotNull null
                index to vector
            }.sortedBy { it.first }.map { it.second }
            if (vectors.size != inputs.size) error("网关返回的向量数量与输入不一致")
            Result.success(
                RemoteEmbeddingResult(
                    vectors = vectors,
                    model = root["model"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    provider = root["provider"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                )
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(IllegalStateException(friendlyError(t)))
        }
    }

    suspend fun autoRoute(baseUrl: String, token: String): Result<RemoteAutoRouteInfo> {
        val url = baseUrl.trim().trimEnd('/').ifBlank { "http://127.0.0.1:8787" }
        return try {
            val res = transport.execute(
                HttpRequest(
                    url = "$url/api/auto-route",
                    method = "GET",
                    headers = mapOf("Accept" to "application/json").let { h ->
                        if (token.isBlank()) h else h + ("Authorization" to "Bearer ${token.trim()}")
                    },
                    readTimeoutMs = 15_000,
                )
            )
            if (!res.isSuccessful) throw HttpStatusException(res.code, res.body, res.headers)
            Result.success(json.decodeFromString<RemoteAutoRouteInfo>(res.body))
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(IllegalStateException(friendlyError(t)))
        }
    }

    suspend fun saveAutoRoute(
        baseUrl: String,
        token: String,
        request: RemoteAutoRouteSaveRequest,
    ): Result<RemoteAutoRouteInfo> {
        val url = baseUrl.trim().trimEnd('/').ifBlank { "http://127.0.0.1:8787" }
        return try {
            val res = transport.execute(
                HttpRequest(
                    url = "$url/api/auto-route",
                    method = "POST",
                    headers = headers(token),
                    body = json.encodeToString(request),
                    readTimeoutMs = 15_000,
                )
            )
            if (!res.isSuccessful) throw HttpStatusException(res.code, res.body, res.headers)
            Result.success(json.decodeFromString<RemoteAutoRouteInfo>(res.body))
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(IllegalStateException(friendlyError(t)))
        }
    }

    override suspend fun chat(
        config: GatewayConfig,
        model: String,
        messages: List<ChatMessage>,
        systemPrompt: String,
        temperature: Float?,
        tools: List<ToolSpec>,
        maxTokens: Int?,
        maxOutputTokens: Int?,
        onDelta: suspend (ChatDelta) -> Unit,
    ): ChatResult {
        val settings = config.settings
        val gen = settings.generationFor(model)
        val url = baseUrl(settings)
        val body = json.encodeToString(
            RemoteChatRequest(
                model = model,
                messages = messages,
                systemPrompt = systemPrompt,
                temperature = resolveRequestTemperature(temperature, gen),
                tools = tools.map { it.toRemote() },
                maxTokens = resolveRequestMaxTokens(maxTokens, maxOutputTokens, gen),
                reasoningEffort = gen.reasoningEffort.trim().lowercase().takeIf { it != "" && it != "auto" },
                reasoningBudget = gen.reasoningBudget?.takeIf { it > 0 },
            )
        )
        val started = com.abzmdbzb.chat.core.store.nowMillis()
        var done: RemoteDoneEvent? = null
        val accContent = StringBuilder()
        val accReasoning = StringBuilder()
        return try {
            transport.stream(
                HttpRequest(
                    url = "$url/api/chat",
                    method = "POST",
                    headers = headers(settings.gatewayToken),
                    body = body,
                    readTimeoutMs = 300_000,
                )
            ).collect { rawLine ->
                val line = rawLine.trim()
                if (line.isEmpty()) return@collect
                val obj = runCatching { json.parseToJsonElement(line).jsonObject }.getOrNull() ?: return@collect
                val kind = obj["type"]?.jsonPrimitive?.contentOrNull
                    val isDone = kind == "done" || (kind == null && "success" in obj)
                    when {
                        isDone -> {
                            done = runCatching { json.decodeFromJsonElement<RemoteDoneEvent>(obj) }.getOrNull()
                        }
                        kind == "delta" || kind == null -> {
                            val ev = runCatching { json.decodeFromJsonElement<RemoteDeltaEvent>(obj) }.getOrNull()
                                ?: return@collect
                            accContent.append(ev.content)
                            accReasoning.append(ev.reasoning)
                            onDelta(
                                ChatDelta(
                                    content = ev.content,
                                    reasoning = ev.reasoning,
                                    finishReason = ev.finishReason,
                                    usage = ev.usage,
                                )
                            )
                        }
                    }
            }
            val d = done
            if (d != null) {
                ChatResult(
                    success = d.success,
                    content = d.content.ifEmpty { accContent.toString() },
                    reasoning = d.reasoning.ifEmpty { accReasoning.toString() },
                    finishReason = d.finishReason,
                    usage = d.usage,
                    error = d.error,
                    model = d.model.ifBlank { model },
                    providerName = d.providerName,
                    keyLabel = d.keyLabel,
                    attempts = d.attempts,
                    resumes = d.resumes,
                    elapsedMs = d.elapsedMs.takeIf { it > 0 } ?: (com.abzmdbzb.chat.core.store.nowMillis() - started),
                    toolCalls = d.toolCalls,
                )
            } else {
                ChatResult(
                    success = false,
                    content = accContent.toString(),
                    reasoning = accReasoning.toString(),
                    error = if (accContent.isNotEmpty()) "网关连接中断，已保留已生成内容" else "网关连接中断，未收到完整响应",
                    model = model,
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            ChatResult(
                success = false,
                content = accContent.toString(),
                reasoning = accReasoning.toString(),
                error = friendlyError(t),
                model = model,
            )
        }
    }
}