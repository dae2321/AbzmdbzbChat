package com.abzmdbzb.chat.core.remote

import com.abzmdbzb.chat.core.engine.ChatBackend
import com.abzmdbzb.chat.core.engine.ChatResult
import com.abzmdbzb.chat.core.engine.ChatRequestContext
import com.abzmdbzb.chat.core.model.newId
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
import kotlinx.coroutines.flow.catch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

internal enum class StreamPhase { CONNECTING, WAITING, RESUMING, RECEIVING }

internal class StreamProgress(val report: (StreamPhase) -> Unit) :
    kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<StreamProgress>
}

/**
 * 远程网关客户端：只负责通过 HTTP 接入 Ubuntu 网关服务端的 API（健康检查、模型列表、流式对话）。
 * 所有选 key、协议转换、重试、续传、日志都在服务端完成，客户端本地零网关开销。
 */
class RemoteGatewayClient(
    private val transport: HttpTransport,
    private val serviceDefaults: Boolean = false,
) : ChatBackend {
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
            if (msg.contains("timeout", true)) "连接网关超时：${msg.oneLine()}" else "无法连接网关：${msg.oneLine()}"
        }
    }

    /**
     * 把多行异常消息压成一行。
     *
     * kotlinx.serialization 的解码异常 message 首行形如
     * `Class 'com.abzmdbzb.chat.core.remote.RemoteDoneEvent' does not contain element with name 'xxx'`，
     * 细节常在换行之后；界面只显示首行，若不压平就只会看到裸类名。
     */
    private fun String.oneLine(): String =
        lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" ").take(300)

    /**
     * 解码终态事件。
     *
     * `usage` 是上游统计信息，字段最容易漂移（写成字符串、出现未知字段）。
     * 它不影响回复正文，因此这里对 usage 容错：畸形 usage 丢弃即可，
     * 其余字段仍严格解码；只有正文类字段也坏了才报错，且给出可读原因。
     */
    private fun decodeDone(obj: kotlinx.serialization.json.JsonObject): RemoteDoneEvent {
        val sanitized = obj.toMutableMap()
        val rawUsage = sanitized["usage"]
        if (rawUsage != null && rawUsage !is kotlinx.serialization.json.JsonObject) {
            sanitized.remove("usage")
        }
        return runCatching {
            json.decodeFromJsonElement<RemoteDoneEvent>(kotlinx.serialization.json.JsonObject(sanitized))
        }.getOrElse { cause ->
            val detail = cause.message?.oneLine().orEmpty()
            throw IllegalStateException(
                "网关终态事件解析失败：${detail.ifBlank { cause::class.simpleName ?: "未知格式错误" }}"
            )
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

    private fun capHistoryImagesForWire(messages: List<ChatMessage>): List<ChatMessage> {
        // 网关请求体上限 8MiB；历史图片不再每轮重复上传：只保留最后一条用户消息（当前轮）的图片，
        // 更早的图片替换为文字说明。既控制体积，也避免上游图片安全筛查异常时带历史图片的请求整体挂起。
        val budget = 6_000_000
        var remaining = budget
        val lastUserIdx = messages.indexOfLast { it.role == com.abzmdbzb.chat.model.Role.USER }
        val out = arrayOfNulls<ChatMessage>(messages.size)
        for (i in messages.indices.reversed()) {
            val m = messages[i]
            if (m.attachments.none { it.imageBase64.isNotBlank() }) {
                out[i] = m
                continue
            }
            if (i < lastUserIdx) {
                val kept = m.attachments.filter { it.imageBase64.isBlank() }
                out[i] = m.copy(
                    content = (m.content + "\n[较早的历史图片已省略，当前仅保留最新一条用户消息中的图片]").trim(),
                    attachments = kept,
                )
                continue
            }
            val kept = mutableListOf<com.abzmdbzb.chat.model.ChatAttachment>()
            var dropped = 0
            // 同一条消息里也从后往前保留
            for (att in m.attachments.asReversed()) {
                val len = att.imageBase64.length
                if (len > 0 && len <= remaining) {
                    kept.add(att)
                    remaining -= len
                } else if (len > 0) {
                    dropped++
                    kept.add(att.copy(imageBase64 = ""))
                } else kept.add(att)
            }
            if (dropped > 0) {
                val newContent = (m.content + "\n[为控制请求体积，已省略本条较早的 ${dropped} 张图片附件，当前内容以最新图片为准]").trim()
                out[i] = m.copy(content = newContent, attachments = kept.asReversed().filter { it.imageBase64.isNotBlank() || it.kind != "image" })
            } else {
                out[i] = m.copy(attachments = kept.asReversed())
            }
        }
        return out.filterNotNull()
    }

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

    /** 读取网关已发现的上游嵌入模型（不出现在 /api/models 对话目录）；旧网关返回空列表。 */
    suspend fun fetchEmbeddingModels(baseUrl: String, token: String): Result<List<String>> {
        val url = baseUrl.trim().trimEnd('/').ifBlank { "http://127.0.0.1:8787" }
        return try {
            val res = transport.execute(
                HttpRequest(
                    url = "$url/api/embedding-models",
                    method = "GET",
                    headers = headers(token),
                    readTimeoutMs = 45_000,
                )
            )
            if (res.code == 404) return Result.success(emptyList())
            if (!res.isSuccessful) throw HttpStatusException(res.code, res.body, res.headers)
            val root = json.parseToJsonElement(res.body).jsonObject
            val models = root["models"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }
                .orEmpty().filter { it.isNotBlank() }.distinct()
            Result.success(models)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(IllegalStateException(friendlyError(t)))
        }
    }

    /**
     * 调用网关嵌入接口（/api/embeddings），网关自动选择可用的上游嵌入模型。
     * 默认维度 1024，足以支撑本地语义检索且显著降低索引体积。
     */
    /**
     * 执行请求，遇到限流（429）或瞬时网关错误（502/503/504）时按指数退避重试。
     *
     * 索引构建会连续打几十批嵌入请求，网关嵌入信号量只有 2 个许可，
     * 稍有并发或上游抖动就会返回 429；不做退避重试会让整次索引构建直接失败。
     */
    private suspend fun <T> executeWithBackoff(
        attempts: Int = 4,
        initialDelayMs: Long = 800,
        block: suspend () -> T,
    ): T {
        var delayMs = initialDelayMs
        var last: Throwable? = null
        repeat(attempts) { attempt ->
            try {
                return block()
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                last = t
                val status = (t as? HttpStatusException)?.code ?: 0
                val retryable = status == 429 || status == 502 || status == 503 || status == 504
                if (!retryable || attempt == attempts - 1) throw t
                kotlinx.coroutines.delay(delayMs)
                delayMs = (delayMs * 2).coerceAtMost(8_000)
            }
        }
        throw last ?: IllegalStateException("请求失败")
    }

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
            val res = executeWithBackoff {
                transport.execute(
                    HttpRequest(
                        url = "$url/api/embeddings",
                        method = "POST",
                        headers = headers(token),
                        body = body,
                        readTimeoutMs = 60_000,
                    )
                )
            }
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

    suspend fun proxyStatus(baseUrl: String, token: String): Result<RemoteProxyStatus> {
        val url = baseUrl.trim().trimEnd('/').ifBlank { "http://127.0.0.1:8787" }
        return try {
            val res = transport.execute(
                HttpRequest(
                    url = "$url/api/proxy",
                    method = "GET",
                    headers = if (token.isBlank()) mapOf("Accept" to "application/json")
                        else mapOf("Accept" to "application/json", "Authorization" to "Bearer ${token.trim()}"),
                    readTimeoutMs = 20_000,
                )
            )
            if (!res.isSuccessful) throw HttpStatusException(res.code, res.body, res.headers)
            Result.success(json.decodeFromString<RemoteProxyStatus>(res.body))
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(IllegalStateException(friendlyError(t)))
        }
    }

    suspend fun saveProxyConfig(baseUrl: String, token: String, request: RemoteProxyConfigRequest): Result<RemoteProxyStatus> {
        val url = baseUrl.trim().trimEnd('/').ifBlank { "http://127.0.0.1:8787" }
        return try {
            val res = transport.execute(
                HttpRequest(
                    url = "$url/api/proxy/config",
                    method = "POST",
                    headers = headers(token),
                    body = json.encodeToString(request),
                    readTimeoutMs = 60_000,
                )
            )
            if (!res.isSuccessful) throw HttpStatusException(res.code, res.body, res.headers)
            Result.success(json.decodeFromString<RemoteProxyStatus>(res.body))
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(IllegalStateException(friendlyError(t)))
        }
    }

    suspend fun proxyAction(baseUrl: String, token: String, request: RemoteProxyActionRequest): Result<RemoteProxyActionResponse> {
        val url = baseUrl.trim().trimEnd('/').ifBlank { "http://127.0.0.1:8787" }
        return try {
            val res = transport.execute(
                HttpRequest(
                    url = "$url/api/proxy/action",
                    method = "POST",
                    headers = headers(token),
                    body = json.encodeToString(request),
                    readTimeoutMs = 160_000,
                )
            )
            if (!res.isSuccessful) throw HttpStatusException(res.code, res.body, res.headers)
            Result.success(json.decodeFromString<RemoteProxyActionResponse>(res.body))
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(IllegalStateException(friendlyError(t)))
        }
    }

    suspend fun amdUsage(baseUrl: String, token: String, refresh: Boolean = false): Result<RemoteAmdUsage> {
        val url = baseUrl.trim().trimEnd('/').ifBlank { "http://127.0.0.1:8787" }
        return try {
            val res = transport.execute(
                HttpRequest(
                    url = "$url/api/amd-usage",
                    method = if (refresh) "POST" else "GET",
                    headers = if (token.isBlank()) mapOf("Accept" to "application/json")
                        else mapOf("Accept" to "application/json", "Authorization" to "Bearer ${token.trim()}"),
                    readTimeoutMs = 60_000,
                )
            )
            if (!res.isSuccessful) throw HttpStatusException(res.code, res.body, res.headers)
            Result.success(json.decodeFromString<RemoteAmdUsage>(res.body))
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(IllegalStateException(friendlyError(t)))
        }
    }

    suspend fun runAutomationTask(baseUrl: String, token: String, task: String): Result<String> {
        val url = baseUrl.trim().trimEnd('/').ifBlank { "http://127.0.0.1:8787" }
        return try {
            val res = transport.execute(
                HttpRequest(
                    url = "$url/api/automation/run",
                    method = "POST",
                    headers = headers(token),
                    body = buildJsonObject { put("task", task) }.toString(),
                    readTimeoutMs = 160_000,
                )
            )
            if (!res.isSuccessful) throw HttpStatusException(res.code, res.body, res.headers)
            Result.success(json.parseToJsonElement(res.body).jsonObject["result"]?.jsonPrimitive?.contentOrNull ?: "")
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
        val request = kotlin.coroutines.coroutineContext[ChatRequestContext]
        val id = request?.requestId ?: newId("req")
        @OptIn(kotlin.uuid.ExperimentalUuidApi::class)
        var resumeKey = if (settings.streamResumeEnabled) kotlin.uuid.Uuid.random().toString() else ""
        val budgetedMessages = capHistoryImagesForWire(messages)
        val body = json.encodeToString(
            RemoteChatRequest(
                model = model, requestId = id, runId = request?.runId.orEmpty(), stepId = request?.stepId.orEmpty(),
                preferredModel = request?.preferredModel.orEmpty(), supportsReplay = settings.streamResumeEnabled,
                resumeKey = resumeKey,
                toolImages = buildMap {
                    messages.forEachIndexed { index, msg ->
                        if (msg.role == com.abzmdbzb.chat.model.Role.TOOL && msg.imagesBase64.isNotEmpty()) {
                            put(index, msg.imagesBase64)
                        }
                    }
                },
                messages = budgetedMessages.map { it.copy(
                    attachments = it.attachments.map { item -> item.copy(path = "") },
                    media = emptyList(), error = null, attemptId = "", attempts = 0, firstDeltaMs = null,
                    reasoning = if (it.toolCalls.isEmpty()) "" else it.reasoning,
                    toolArgs = "", fileChanges = emptyList(), toolReceipt = null, attachmentReference = "",
                    runId = "", stepId = "", requestId = "",
                ) },
                systemPrompt = systemPrompt,
                temperature = if (serviceDefaults) temperature ?: gen.temperature else resolveRequestTemperature(temperature, gen),
                tools = tools.map { it.toRemote() },
                maxTokens = if (serviceDefaults) maxTokens ?: gen.maxTokens.takeIf { it > 0 }
                    else resolveRequestMaxTokens(maxTokens, maxOutputTokens, gen),
                reasoningEffort = gen.reasoningEffort.trim().lowercase().takeIf { it != "" && it != "auto" },
                reasoningBudget = gen.reasoningBudget?.takeIf { it > 0 },
            )
        )
        val started = com.abzmdbzb.chat.core.store.nowMillis()
        var done: RemoteDoneEvent? = null
        val accContent = StringBuilder()
        val accReasoning = StringBuilder()
        var sequence = 0
        var lastLine = ""
        var finish: String? = null
        var streamStartedOriginalHint = false
        var legacy = false
        var attemptId = ""
        var resumes = 0
        /** 已从分片收到的用量：终态缺失或解析失败时用于回填。 */
        var lastUsage: com.abzmdbzb.chat.model.UsageInfo? = null
        val progress = kotlin.coroutines.coroutineContext[StreamProgress]
        progress?.report(StreamPhase.CONNECTING)
        fun nowMillisSafe(): Long = com.abzmdbzb.chat.core.store.nowMillis()
        data class RoundOutcome(
            var sawCheckpoint: Boolean = false,
            var receivedDelta: Boolean = false,
            var httpStatus: Int? = null,
            var networkError: String? = null,
        )
        suspend fun collectEvents(path: String, payload: String, replay: Boolean = false): RoundOutcome {
            var streamStarted = false
            var outcome = RoundOutcome()
            val headersMap = headers(settings.gatewayToken) + if (replay) mapOf("X-Replay-Wait-Ms" to "3000") else emptyMap()
            transport.stream(HttpRequest(
                url = "$url$path", method = "POST", headers = headersMap, body = payload,
                readTimeoutMs = when {
                replay -> 10_000
                serviceDefaults && settings.streamResumeEnabled -> 90_000
                else -> 300_000
            },
            gatewayStream = true,
            // 内置网关支持请求体 gzip：大请求体（长会话工具输出）压缩后经隧道上传可显著提速，内容无损
            gzipBody = !replay && serviceDefaults && payload.length > 8192,
            )).catch { e ->
                if (!replay) {
                    // 非续传流：严格保持原有重试/重抛契约（OFFLINE/HTTP 直接抛；reset/timeout 进入外层续传）
                    if (e !is Exception || e is CancellationException || e is IllegalArgumentException ||
                        e is IllegalStateException || e is HttpStatusException) throw e
                    if (done == null) {
                        if (resumes >= 2 || legacy || !settings.streamResumeEnabled || resumeKey.isBlank()) throw e
                        val message = e.message.orEmpty()
                        if (!streamStarted && !message.contains("reset", true) &&
                            !message.contains("unexpected end of stream", true) &&
                            !message.contains("timeout", true) && !message.contains("timed out", true)) throw e
                    }
                    return@catch
                }
                if (done != null || e is CancellationException) return@catch
                if (e is IllegalArgumentException || e is IllegalStateException) throw e
                if (e is HttpStatusException) {
                    outcome.httpStatus = e.code
                    return@catch
                }
                outcome.networkError = e.message ?: "续传连接中断"
            }.collect { raw ->
                val line = raw.trim()
                if (line.isEmpty()) return@collect
                if (!streamStarted && resumes == 0 && !replay) { progress?.report(StreamPhase.WAITING); streamStartedOriginalHint = true }
                streamStarted = true
                val obj = runCatching { Json.parseToJsonElement(line).jsonObject }
                    .getOrElse { throw IllegalArgumentException("网关响应格式损坏") }
                val kind = obj["type"]?.jsonPrimitive?.contentOrNull
                if (kind == "replay_checkpoint") {
                    // 新版网关短轮询检查点：只确认服务端流仍在，不占用重试预算、不改动分片序号
                    require(!legacy && obj["requestId"]?.jsonPrimitive?.contentOrNull == id) { "网关响应不属于本次请求" }
                    val cpSeq = obj["seq"]?.jsonPrimitive?.intOrNull ?: 0
                    require(cpSeq >= sequence) { "续传检查点序号早于已确认分片" }
                    outcome.sawCheckpoint = true
                    return@collect
                }
                val terminal = kind == "done" || (kind == null && "success" in obj)
                val seq = obj["seq"]?.jsonPrimitive?.intOrNull
                if (seq != null) {
                    require(!legacy && obj["requestId"]?.jsonPrimitive?.contentOrNull == id) { "网关响应不属于本次请求" }
                    if (seq == sequence && line == lastLine) return@collect
                    require(seq == sequence + 1) { "网关事件序号不连续" }
                    val attempt = obj["attemptId"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    require((terminal && obj["success"]?.jsonPrimitive?.contentOrNull == "false") || attempt.isNotBlank()) { "网关缺少尝试编号" }
                    require(attemptId.isEmpty() || attempt == attemptId) { "网关响应来源已变化" }
                    attemptId = attempt
                    sequence = seq
                } else {
                    require(resumes == 0 && sequence == 0 && "seq" !in obj && "requestId" !in obj) { "网关事件缺少序号" }
                    legacy = true
                    if (terminal && line == lastLine) return@collect
                }
                require(done == null) { "网关重复返回终态" }
                lastLine = line
                if (terminal) {
                    done = decodeDone(obj)
                } else {
                    require(kind == "delta" || kind == null && ("content" in obj || "reasoning" in obj)) { "未知网关事件" }
                    val ev = json.decodeFromJsonElement<RemoteDeltaEvent>(obj)
                    require(finish == null || ev.content.isEmpty() && ev.reasoning.isEmpty() && ev.finishReason == null) { "网关结束后仍返回分片" }
                    ev.finishReason?.let { finish = it }
                    ev.usage?.let { lastUsage = it }
                    if (sequence == 1 && !legacy && !replay) resumeKey = ev.resumeKey
                    if (ev.content.isNotEmpty() || ev.reasoning.isNotEmpty()) progress?.report(StreamPhase.RECEIVING)
                    accContent.append(ev.content)
                    accReasoning.append(ev.reasoning)
                    require(accContent.length + accReasoning.length <= 8_000_000) { "网关响应超出限制" }
                    outcome.receivedDelta = true
                    onDelta(ChatDelta(ev.content, ev.reasoning, ev.finishReason, ev.usage, attemptId = attemptId))
                }
            }
            return outcome
        }
        return try {
            collectEvents("/api/chat", body)
            var consecutive410 = 0
            var softPoll = false
            var initialRetried = false
            val loopStartedAt = nowMillisSafe()
            var loopRounds = 0
            while (done == null && !legacy && resumeKey.isNotBlank() && settings.streamResumeEnabled) {
                if (nowMillisSafe() - loopStartedAt > 90_000L || loopRounds++ > 120) {
                    throw IllegalStateException("续传等待超时，已保留确认收到的内容。")
                }
                val isReconnectRound = !softPoll
                if (isReconnectRound) {
                    if (resumes >= 2) throw IllegalStateException("连接多次中断，已保留确认收到的内容。")
                    resumes++
                }
                progress?.report(StreamPhase.RESUMING)
                val cursorBefore = sequence
                val round = collectEvents(
                    "/api/chat/replay",
                    json.encodeToString(ReplayRequest(id, resumeKey, cursorBefore)),
                    replay = true,
                )
                if (done != null) break
                when {
                    round.httpStatus == 410 -> {
                        // 首包前连接就没建立成功时，原始 POST 可能从未到达网关，replay 必然 410；
                        // 用同一 requestId 重发一次原请求（网关会以 duplicate_stream 拦住重复流，不会重复生成）。
                        if (sequence == 0 && accContent.isEmpty() && accReasoning.isEmpty() && !initialRetried) {
                            initialRetried = true
                            consecutive410 = 0
                            softPoll = false
                            collectEvents("/api/chat", body)
                            continue
                        }
                        consecutive410++
                        if (consecutive410 > 3) throw HttpStatusException(410, "缓存已失效")
                        kotlinx.coroutines.delay(500L)
                        softPoll = true
                        continue
                    }
                    round.httpStatus != null -> throw HttpStatusException(round.httpStatus!!, "续传请求被拒绝")
                    round.sawCheckpoint -> {
                        consecutive410 = 0
                        if (!round.receivedDelta) kotlinx.coroutines.delay(300L)
                        softPoll = true
                    }

                    round.receivedDelta -> {
                        consecutive410 = 0
                        softPoll = false
                    }
                    else -> Unit
                }
                // 与原契约完全一致：本轮未收到新分片且未收到 checkpoint，则不再开启下一轮非 checkpoint 重连
                if (sequence <= cursorBefore && !round.sawCheckpoint) break
            }
            val d = done ?: throw java.io.IOException("网关连接中断，未收到完整响应")
            require(accContent.isEmpty() || d.content.isEmpty() || d.content == accContent.toString()) { "网关终态正文与分片不一致" }
            require(accReasoning.isEmpty() || d.reasoning.isEmpty() || d.reasoning == accReasoning.toString()) { "网关终态思考与分片不一致" }
            if (d.success) {
                require(finish == null || finish == d.finishReason) { "网关终态和分片的结束原因不一致" }
                require(d.finishReason == null || d.finishReason in setOf("stop", "tool_calls")) { "网关回复未完整结束" }
                require((d.finishReason == "tool_calls") == d.toolCalls.isNotEmpty()) { "网关工具缺少结束信号" }
                require(d.toolCalls.distinctBy { it.id }.size == d.toolCalls.size &&
                    d.toolCalls.all { it.id.isNotBlank() && it.name.isNotBlank() && it.arguments.isNotBlank() }) { "网关工具调用无效" }
                require(d.content.isNotBlank() || d.reasoning.isNotBlank() || accContent.isNotBlank() ||
                    accReasoning.isNotBlank() || d.toolCalls.isNotEmpty()) { "网关返回空响应" }
            }
            ChatResult(
                success = d.success, content = d.content.ifEmpty { accContent.toString() },
                reasoning = d.reasoning.ifEmpty { accReasoning.toString() }, finishReason = d.finishReason,
                usage = d.usage ?: lastUsage, error = d.error, model = d.model.ifBlank { model },
                providerName = d.providerName, keyLabel = d.keyLabel, attempts = d.attempts,
                resumes = d.resumes + resumes, requestId = id, attemptId = attemptId,
                elapsedMs = d.elapsedMs.takeIf { it > 0 } ?: (com.abzmdbzb.chat.core.store.nowMillis() - started),
                toolCalls = if (d.success) d.toolCalls else emptyList(),
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Exception) {
            val errorText = when {
                // 终态解析失败：保留原始原因，界面不要只显示裸类名。
                t is IllegalStateException && t.message?.startsWith("网关终态事件解析失败") == true ->
                    t.message
                resumes == 0 -> friendlyError(t)
                t is HttpStatusException && t.code == 410 ->
                    if (accContent.isNotEmpty()) "服务端缓存已失效（410），已保留收到的内容，可点「重试」。"
                    else "服务端缓存已失效（HTTP 410），请重试。"
                t is IllegalArgumentException -> "续传校验失败，已停止接收。"
                sequence > 0 || accContent.isNotEmpty() -> (t.message?.takeIf { it.contains("保留") || it.contains("续传") } ?: "连接中断，已保留确认收到的内容。")
                else -> "连接中断，网关未能恢复本次请求。"
            }
            ChatResult(
                success = false, content = accContent.toString(), reasoning = accReasoning.toString(),
                error = errorText,
                // 失败时也带上已收到的用量，界面与轨迹不会把用量显示成空。
                usage = lastUsage,
                resumes = resumes,
                model = model, requestId = id, attemptId = attemptId,
            )
        }
    }
}