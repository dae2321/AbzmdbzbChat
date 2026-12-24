package com.abzmdbzb.chat.core.remote

import com.abzmdbzb.chat.core.engine.ChatBackend
import com.abzmdbzb.chat.core.engine.ChatResult
import com.abzmdbzb.chat.core.model.GatewayConfig
import com.abzmdbzb.chat.core.net.HttpRequest
import com.abzmdbzb.chat.core.net.HttpStatusException
import com.abzmdbzb.chat.core.net.HttpTransport
import com.abzmdbzb.chat.core.protocol.ChatDelta
import com.abzmdbzb.chat.core.protocol.ToolSpec
import com.abzmdbzb.chat.model.ChatMessage
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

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

    private fun friendlyError(t: Throwable): String = when (t) {
        is HttpStatusException -> when (t.code) {
            401, 403 -> "网关鉴权失败（HTTP ${t.code}），请检查访问令牌"
            404 -> "网关接口不存在（HTTP 404），请确认服务端版本"
            else -> "网关返回 HTTP ${t.code}：${t.responseBody.take(200)}"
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

    override suspend fun chat(
        config: GatewayConfig,
        model: String,
        messages: List<ChatMessage>,
        systemPrompt: String,
        temperature: Float?,
        tools: List<ToolSpec>,
        onDelta: suspend (ChatDelta) -> Unit,
    ): ChatResult {
        val settings = config.settings
        val url = baseUrl(settings)
        val body = json.encodeToString(
            RemoteChatRequest(
                model = model,
                messages = messages,
                systemPrompt = systemPrompt,
                temperature = temperature,
                tools = tools.map { it.toRemote() },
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