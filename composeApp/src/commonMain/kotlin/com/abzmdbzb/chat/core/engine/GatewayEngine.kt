package com.abzmdbzb.chat.core.engine

import com.abzmdbzb.chat.core.catalog.ModelCatalog
import com.abzmdbzb.chat.core.model.GatewayConfig
import com.abzmdbzb.chat.core.model.KeyConfig
import com.abzmdbzb.chat.core.model.ProviderConfig
import com.abzmdbzb.chat.core.model.newId
import com.abzmdbzb.chat.core.net.HttpRequest
import com.abzmdbzb.chat.core.net.HttpStatusException
import com.abzmdbzb.chat.core.net.HttpTransport
import com.abzmdbzb.chat.core.protocol.ChatDelta
import com.abzmdbzb.chat.core.protocol.DefaultProtocolAdapter
import com.abzmdbzb.chat.core.protocol.ProtocolAdapter
import com.abzmdbzb.chat.core.protocol.ProtocolException
import com.abzmdbzb.chat.core.protocol.StreamParseState
import com.abzmdbzb.chat.core.protocol.ToolSpec
import com.abzmdbzb.chat.core.scheduler.BucketKey
import com.abzmdbzb.chat.core.scheduler.KeyRef
import com.abzmdbzb.chat.core.scheduler.SurgeScheduler
import com.abzmdbzb.chat.core.store.nowMillis
import com.abzmdbzb.chat.core.stream.ResumeBufferRegistry
import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.Role
import com.abzmdbzb.chat.model.ToolCallItem
import com.abzmdbzb.chat.model.UsageInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class KeyTestResult(
    val success: Boolean,
    val latencyMs: Long,
    val modelCount: Int,
    val message: String,
)

data class ChatResult(
    val success: Boolean,
    val content: String = "",
    val reasoning: String = "",
    val finishReason: String? = null,
    val usage: UsageInfo? = null,
    val error: String? = null,
    val model: String = "",
    val providerName: String = "",
    val keyLabel: String = "",
    val attempts: Int = 0,
    val resumes: Int = 0,
    val elapsedMs: Long = 0,
    /** 模型请求调用的工具（流式分片已按 index 累积拼装完成） */
    val toolCalls: List<ToolCallItem> = emptyList(),
)

/**
 * 内置网关引擎：把 Abzmdbzb 网关的「选 key → 协议转换 → 流式透传 → 失败分类冷却 → 换 key 重试 → 流式续传」
 * 主链路搬进 App 本地。复用 [SurgeScheduler]（16 算法调度）与 [ProtocolTranslator]（多协议转换）。
 */
class GatewayEngine(
    private val transport: HttpTransport,
    val scheduler: SurgeScheduler = SurgeScheduler(),
    val resumeRegistry: ResumeBufferRegistry = ResumeBufferRegistry(),
    private val protocols: ProtocolAdapter = DefaultProtocolAdapter,
) {
    private val mutex = Mutex()

    fun allKeyRefs(config: GatewayConfig): List<KeyRef> =
        config.providers.filter { it.enabled }.flatMap { p ->
            p.keys.filter { it.enabled && it.apiKey.isNotBlank() }.map { k ->
                KeyRef(
                    providerId = p.id,
                    providerName = p.name,
                    keyId = k.id,
                    label = k.label.ifBlank { "Key-${k.id.takeLast(4)}" },
                    apiKey = k.apiKey,
                    weight = k.weight,
                    switchThreshold = k.switchThreshold,
                    modelType = k.modelType,
                )
            }
        }

    fun providerModels(provider: ProviderConfig, catalog: ModelCatalog): List<String> =
        (provider.models + catalog.modelsFor(provider.id)).map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    suspend fun testKey(provider: ProviderConfig, key: KeyConfig): KeyTestResult {
        val started = nowMillis()
        return try {
            val req = protocols.buildModelsRequest(provider, key)
            val res = transport.execute(HttpRequest(url = req.url, method = "GET", headers = req.headers))
            val latency = nowMillis() - started
            if (!res.isSuccessful) {
                KeyTestResult(false, latency, 0, protocols.extractErrorMessage(res.code, res.body))
            } else {
                val models = protocols.parseModels(provider.protocol, res.body)
                KeyTestResult(true, latency, models.size, "连接成功，获取到 ${models.size} 个模型")
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            KeyTestResult(false, nowMillis() - started, 0, t.message ?: "连接失败")
        }
    }

    suspend fun fetchModels(
        provider: ProviderConfig,
        key: KeyConfig,
        catalog: ModelCatalog,
    ): Result<List<String>> {
        return try {
            val req = protocols.buildModelsRequest(provider, key)
            val res = transport.execute(HttpRequest(url = req.url, method = "GET", headers = req.headers))
            if (!res.isSuccessful) throw HttpStatusException(res.code, res.body, res.headers)
            val models = protocols.parseModels(provider.protocol, res.body)
                .map { it.id }.filter { it.isNotBlank() }.distinct().sorted()
            if (models.isEmpty()) throw ProtocolException("上游返回的模型列表为空")
            catalog.saveModels(provider.id, models)
            Result.success(models)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    /**
     * 发起一次对话：流式回调 [onDelta]，内部完成调度 / 多协议转换 / 失败冷却与换 key 重试 / 流式续传。
     */
    suspend fun chat(
        config: GatewayConfig,
        model: String,
        messages: List<ChatMessage>,
        systemPrompt: String = "",
        temperature: Float? = null,
        tools: List<ToolSpec> = emptyList(),
        onDelta: suspend (ChatDelta) -> Unit = {},
    ): ChatResult = mutex.withLock {
        val started = nowMillis()
        val settings = config.settings
        val maxAttempts = settings.maxRetries.coerceIn(0, 10) + 1
        val refs = allKeyRefs(config)
        if (refs.isEmpty()) {
            return@withLock ChatResult(
                success = false,
                error = "尚未配置可用渠道：请到「网关后台」添加渠道并填写 API Key",
                model = model,
            )
        }
        resumeRegistry.cleanupExpired()

        val requestId = newId("req")
        var attempts = 0
        var resumes = 0
        val tried = LinkedHashSet<BucketKey>()
        val content = StringBuilder()
        val reasoning = StringBuilder()
        val toolAcc = sortedMapOf<Int, ToolCallAccumulator>()
        var usage: UsageInfo? = null
        var finish: String? = null
        var lastError: String? = null
        var lastProvider = ""
        var lastKeyLabel = ""
        var workMessages: List<ChatMessage> = messages
        var success = false
        val sys = systemPrompt.ifBlank { settings.systemPrompt }

        while (attempts < maxAttempts) {
            val selected = scheduler.selectKey(model, refs, excludeKeys = tried)
            if (selected == null) {
                if (lastError == null) lastError = "暂无可调度的密钥（全部冷却 / 隔离 / 已被排除）"
                break
            }
            val provider = config.providers.firstOrNull { it.id == selected.providerId }
            if (provider == null) {
                lastError = "渠道配置缺失：${selected.providerId}"
                break
            }
            val keyCfg = provider.keys.firstOrNull { it.id == selected.keyId }
            if (keyCfg == null) {
                lastError = "密钥配置缺失：${selected.keyId}"
                break
            }
            val bk = BucketKey(selected.providerId, selected.keyId, model)
            tried.add(bk)
            attempts++
            if (attempts > 1) scheduler.stats.totalRetries++
            lastProvider = provider.name
            lastKeyLabel = selected.label
            val attemptStart = nowMillis()
            var firstByte = false
            scheduler.recordBucketInflightStart(selected.providerId, selected.keyId, model)
            try {
                val built = protocols.buildChatRequest(
                    provider = provider,
                    key = keyCfg,
                    model = model,
                    messages = workMessages,
                    stream = true,
                    systemPrompt = sys,
                    temperature = temperature,
                    tools = tools,
                )
                val state = StreamParseState()
                transport.stream(
                    HttpRequest(url = built.url, method = "POST", headers = built.headers, body = built.body)
                ).collect { rawLine ->
                    if (!firstByte) {
                        firstByte = true
                        scheduler.recordTtfb(
                            selected.providerId, selected.keyId, model,
                            (nowMillis() - attemptStart) / 1000.0,
                        )
                    }
                    resumeRegistry.put(requestId, rawLine)
                    val deltas = protocols.parseStreamLine(provider.protocol, rawLine, state)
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
                val empty = content.isEmpty() && reasoning.isEmpty() && finish == null && toolAcc.isEmpty()
                if (empty) throw ProtocolException("上游返回空响应")
                val rt = (nowMillis() - attemptStart) / 1000.0
                scheduler.recordResponse(selected.providerId, selected.keyId, model, success = true, rtSeconds = rt, statusCode = 200)
                scheduler.addLog(
                    nowMillis(), "INFO", model, selected.label,
                    "对话成功 ${nowMillis() - started}ms（尝试 $attempts${if (resumes > 0) "，续传 $resumes" else ""}）",
                )
                resumeRegistry.markFinished(requestId)
                success = true
                break
            } catch (ce: CancellationException) {
                val rt = (nowMillis() - attemptStart) / 1000.0
                scheduler.recordResponse(selected.providerId, selected.keyId, model, false, rt, 0, "cancelled")
                scheduler.addLog(nowMillis(), "INFO", model, selected.label, "用户停止生成")
                resumeRegistry.markFinished(requestId)
                throw ce
            } catch (t: Throwable) {
                val rt = (nowMillis() - attemptStart) / 1000.0
                val fail = classifyError(t)
                lastError = fail.message
                val cooldown = scheduler.onFailure(
                    selected, model, fail.statusCode, fail.failureType, rt, fail.retryAfter,
                )
                scheduler.stats.totalFailovers++
                scheduler.addLog(
                    nowMillis(), "WARN", model, selected.label,
                    "上游失败：${fail.message}（${fail.failureType}，冷却 ${cooldown}s）",
                )
                val partial = content.isNotEmpty()
                if (partial && settings.streamResumeEnabled && resumes < MAX_RESUMES && attempts < maxAttempts) {
                    resumes++
                    scheduler.stats.totalResumes++
                    scheduler.addLog(
                        nowMillis(), "INFO", model, selected.label,
                        "流中断，已收 ${content.length} 字，启动流式续传 #$resumes",
                    )
                    workMessages = buildResumeMessages(messages, content.toString())
                    toolAcc.clear()
                    tried.clear()
                    continue
                }
                if (partial) break
                // 无可续传内容：换下一把 key 重试（当前桶已在 tried 中）
                continue
            } finally {
                scheduler.recordBucketInflightEnd(selected.providerId, selected.keyId, model)
            }
        }

        ChatResult(
            success = success,
            content = content.toString(),
            reasoning = reasoning.toString(),
            finishReason = finish,
            usage = usage,
            error = if (success) null else (lastError ?: "请求未完成"),
            model = model,
            providerName = lastProvider,
            keyLabel = lastKeyLabel,
            attempts = attempts,
            resumes = resumes,
            elapsedMs = nowMillis() - started,
            toolCalls = if (success) {
                toolAcc.map { (index, acc) ->
                    ToolCallItem(
                        id = acc.id.ifBlank { "call_$index" },
                        name = acc.name.toString().trim(),
                        arguments = acc.arguments.toString().ifBlank { "{}" },
                    )
                }.filter { it.name.isNotEmpty() }
            } else emptyList(),
        )
    }

    private class ToolCallAccumulator {
        var id: String = ""
        val name = StringBuilder()
        val arguments = StringBuilder()
    }

    private fun buildResumeMessages(original: List<ChatMessage>, partial: String): List<ChatMessage> {
        val tail = if (partial.length > 1200) partial.takeLast(1200) else partial
        val notice = ChatMessage(
            role = Role.USER,
            content = "【续写请求】你上一条回复因网络中断没有输出完。已输出内容的末尾如下：\n…$tail\n\n" +
                "请从断点处直接继续输出剩余内容：不要重复已输出的部分，不要解释，不要加任何前缀。",
        )
        return original + notice
    }

    private data class FailureInfo(
        val statusCode: Int,
        val failureType: String,
        val retryAfter: Int?,
        val message: String,
    )

    private fun classifyError(t: Throwable): FailureInfo = when (t) {
        is HttpStatusException -> {
            val type = when {
                t.code == 429 -> "429"
                t.code == 403 -> "403"
                t.code == 404 -> "404"
                t.code == 401 -> "401"
                t.code >= 500 -> "5xx"
                t.code == 402 -> "402"
                t.code == 400 || t.code == 422 -> "400"
                else -> "4xx"
            }
            FailureInfo(
                statusCode = t.code,
                failureType = type,
                retryAfter = protocols.parseRetryAfter(t.headers),
                message = protocols.extractErrorMessage(t.code, t.responseBody),
            )
        }
        is ProtocolException -> FailureInfo(502, "bad_response", null, t.message ?: "上游协议解析失败")
        else -> {
            val name = t::class.simpleName ?: ""
            val msg = t.message ?: "网络错误"
            when {
                name.contains("Timeout", ignoreCase = true) -> FailureInfo(0, "timeout", null, "上游超时: $msg")
                name.contains("SSL", ignoreCase = true) -> FailureInfo(0, "ssl_error", null, "TLS 错误: $msg")
                else -> FailureInfo(0, "conn_error", null, "网络异常($name): $msg")
            }
        }
    }

    companion object {
        const val MAX_RESUMES = 2
    }
}