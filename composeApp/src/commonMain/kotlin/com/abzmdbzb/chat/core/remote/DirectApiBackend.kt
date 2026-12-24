package com.abzmdbzb.chat.core.remote

import com.abzmdbzb.chat.core.engine.ChatBackend
import com.abzmdbzb.chat.core.engine.ChatResult
import com.abzmdbzb.chat.core.model.DirectProviderConfig
import com.abzmdbzb.chat.core.model.GatewayConfig
import com.abzmdbzb.chat.core.model.KeyConfig
import com.abzmdbzb.chat.core.model.ProviderConfig
import com.abzmdbzb.chat.core.model.ProtocolType
import com.abzmdbzb.chat.core.model.generationFor
import com.abzmdbzb.chat.core.model.parseDirectModelKey
import com.abzmdbzb.chat.core.model.resolveRequestMaxTokens
import com.abzmdbzb.chat.core.model.resolveRequestTemperature
import com.abzmdbzb.chat.core.net.HttpRequest
import com.abzmdbzb.chat.core.net.HttpStatusException
import com.abzmdbzb.chat.core.net.HttpTransport
import com.abzmdbzb.chat.core.protocol.ChatDelta
import com.abzmdbzb.chat.core.protocol.ProtocolException
import com.abzmdbzb.chat.core.protocol.ProtocolTranslator
import com.abzmdbzb.chat.core.protocol.StreamParseState
import com.abzmdbzb.chat.core.protocol.ToolSpec
import com.abzmdbzb.chat.core.store.nowMillis
import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.ToolCallItem
import com.abzmdbzb.chat.model.UsageInfo
import kotlinx.coroutines.CancellationException

/**
 * 客户端直连第三方模型 API 的简单后端：一次请求、一把 Key，直接按协议发给上游。
 * 不经过网关的密钥池、调度、重试与流式续传；仅复用多协议转换器构造请求与解析响应。
 */
class DirectApiBackend(private val transport: HttpTransport) : ChatBackend {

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
        val started = nowMillis()
        val (providerId, modelId) = parseDirectModelKey(model)
            ?: return ChatResult(success = false, error = "直连模型标识无效：$model", model = model)
        val raw = config.directProviders.firstOrNull { it.id == providerId }
            ?: return ChatResult(success = false, error = "第三方模型服务不存在，请到「设置 → 模型」重新配置", model = model)
        if (!raw.enabled) {
            return ChatResult(success = false, error = "第三方模型服务「${raw.name.ifBlank { "未命名" }}」已停用", model = model)
        }
        val provider = raw.toProviderConfig()
        if (provider.baseUrl.isBlank()) {
            return ChatResult(success = false, error = "「${provider.name}」未填写 Base URL", model = model)
        }
        if (provider.protocol != ProtocolType.OLLAMA && raw.apiKey.isBlank()) {
            return ChatResult(success = false, error = "「${provider.name}」未填写 API Key", model = model)
        }
        val displayModel = "${provider.name} / $modelId"
        val key = provider.keys.first()
        val content = StringBuilder()
        val reasoning = StringBuilder()
        val toolAcc = sortedMapOf<Int, ToolCallAccumulator>()
        var usage: UsageInfo? = null
        var finish: String? = null
        return try {
            val gen = config.settings.generationFor(model)
            val built = ProtocolTranslator.buildChatRequest(
                provider = provider,
                key = key,
                model = modelId,
                messages = messages,
                stream = true,
                systemPrompt = systemPrompt.ifBlank { config.settings.systemPrompt },
                temperature = resolveRequestTemperature(temperature, gen),
                tools = tools,
                maxTokens = resolveRequestMaxTokens(maxTokens, maxOutputTokens, gen),
                reasoningEffort = gen.reasoningEffort,
            )
            val state = StreamParseState()
            transport.stream(
                HttpRequest(
                    url = built.url,
                    method = "POST",
                    headers = built.headers + ("Accept" to "text/event-stream, application/x-ndjson, application/json"),
                    body = built.body,
                    readTimeoutMs = 300_000,
                )
            ).collect { rawLine ->
                val deltas = ProtocolTranslator.parseStreamLine(provider.protocol, rawLine, state)
                for (d in deltas) {
                    if (d.content.isNotEmpty()) content.append(d.content)
                    if (d.reasoning.isNotEmpty()) reasoning.append(d.reasoning)
                    if (d.usage != null) usage = d.usage
                    if (d.finishReason != null) finish = d.finishReason
                    for (td in d.toolCalls) {
                        val acc = toolAcc.getOrPut(td.index) { ToolCallAccumulator() }
                        if (td.id.isNotEmpty()) acc.id = td.id
                        if (td.name.isNotEmpty()) acc.name.append(td.name)
                        if (td.arguments.isNotEmpty()) acc.arguments.append(td.arguments)
                    }
                    onDelta(d)
                }
            }
            if (content.isEmpty() && reasoning.isEmpty() && finish == null && toolAcc.isEmpty()) {
                ChatResult(
                    success = false,
                    error = "上游返回空响应",
                    model = displayModel,
                    providerName = provider.name,
                    attempts = 1,
                    elapsedMs = nowMillis() - started,
                )
            } else {
                ChatResult(
                    success = true,
                    content = content.toString(),
                    reasoning = reasoning.toString(),
                    finishReason = finish,
                    usage = usage,
                    model = displayModel,
                    providerName = provider.name,
                    keyLabel = "直连",
                    attempts = 1,
                    elapsedMs = nowMillis() - started,
                    toolCalls = toolAcc.map { (index, acc) ->
                        ToolCallItem(
                            id = acc.id.ifBlank { "call_$index" },
                            name = acc.name.toString().trim(),
                            arguments = acc.arguments.toString().ifBlank { "{}" },
                        )
                    }.filter { it.name.isNotEmpty() },
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            ChatResult(
                success = false,
                content = content.toString(),
                reasoning = reasoning.toString(),
                error = friendlyError(t),
                model = displayModel,
                providerName = provider.name,
                attempts = 1,
                elapsedMs = nowMillis() - started,
            )
        }
    }

    /** 直接请求该服务的模型列表接口，用于设置页「拉取模型 / 测试连接」。 */
    suspend fun fetchModels(provider: DirectProviderConfig): Result<List<String>> {
        if (provider.baseUrl.isBlank()) return Result.failure(IllegalStateException("请先填写 Base URL"))
        if (provider.protocol != ProtocolType.OLLAMA && provider.apiKey.isBlank()) {
            return Result.failure(IllegalStateException("请先填写 API Key"))
        }
        return try {
            val cfg = provider.toProviderConfig()
            val req = ProtocolTranslator.buildModelsRequest(cfg, cfg.keys.first())
            val res = transport.execute(
                HttpRequest(
                    url = req.url,
                    method = "GET",
                    headers = req.headers,
                    readTimeoutMs = 30_000,
                )
            )
            if (!res.isSuccessful) {
                Result.failure(IllegalStateException(ProtocolTranslator.extractErrorMessage(res.code, res.body)))
            } else {
                val models = ProtocolTranslator.parseModels(provider.protocol, res.body)
                    .map { it.id }.filter { it.isNotBlank() }.distinct()
                if (models.isEmpty()) {
                    Result.failure(IllegalStateException("接口连接成功，但未返回模型列表，请手动填写模型 ID"))
                } else {
                    Result.success(models)
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(IllegalStateException(t.message ?: "连接失败"))
        }
    }

    private fun DirectProviderConfig.toProviderConfig(): ProviderConfig = ProviderConfig(
        id = id,
        name = name.trim().ifBlank { "第三方服务" },
        protocol = protocol,
        baseUrl = baseUrl.trim().trimEnd('/'),
        keys = listOf(KeyConfig(id = "direct_${id}_key", label = "直连", apiKey = apiKey.trim())),
        models = models,
        enabled = enabled,
        anthropicVersion = anthropicVersion.trim().ifBlank { "2023-06-01" },
    )

    private fun friendlyError(t: Throwable): String = when (t) {
        is HttpStatusException -> ProtocolTranslator.extractErrorMessage(t.code, t.responseBody)
        is ProtocolException -> t.message ?: "上游协议解析失败"
        else -> {
            val msg = t.message ?: "网络错误"
            when {
                msg.contains("timeout", ignoreCase = true) -> "请求 API 超时：$msg"
                msg.contains("Failed to connect", ignoreCase = true) ||
                    msg.contains("refused", ignoreCase = true) -> "无法连接 API：$msg"
                else -> msg
            }
        }
    }

    private class ToolCallAccumulator {
        var id: String = ""
        val name = StringBuilder()
        val arguments = StringBuilder()
    }
}