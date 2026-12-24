package com.abzmdbzb.chat.core.engine

import com.abzmdbzb.chat.core.catalog.ModelCatalog
import com.abzmdbzb.chat.core.model.GatewayConfig
import com.abzmdbzb.chat.core.model.KeyConfig
import com.abzmdbzb.chat.core.model.ProviderConfig
import com.abzmdbzb.chat.core.model.ProtocolType
import com.abzmdbzb.chat.core.model.ReasoningDirective
import com.abzmdbzb.chat.core.model.newId
import com.abzmdbzb.chat.core.net.HttpRequest
import com.abzmdbzb.chat.core.net.HttpStatusException
import com.abzmdbzb.chat.core.net.HttpTransport
import com.abzmdbzb.chat.core.net.createHttpTransport
import com.abzmdbzb.chat.core.protocol.ChatDelta
import com.abzmdbzb.chat.core.protocol.DefaultProtocolAdapter
import com.abzmdbzb.chat.core.protocol.ProtocolAdapter
import com.abzmdbzb.chat.core.protocol.ProtocolException
import com.abzmdbzb.chat.core.protocol.ProtocolTranslator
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
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

data class KeyTestResult(
    val success: Boolean,
    val latencyMs: Long,
    val modelCount: Int,
    val message: String,
)

/** 单个模型的非流式探针结果。 */
data class ModelProbeResult(
    val success: Boolean,
    val statusCode: Int,
    val message: String,
    val elapsedMs: Long,
)

/** 一次上游嵌入请求的结果；失败时保留状态码与上游错误信息，便于路由层换 key / 换渠道。 */
data class EmbeddingAttempt(
    val success: Boolean,
    val embeddings: List<List<Float>> = emptyList(),
    val model: String = "",
    val statusCode: Int = 0,
    val error: String? = null,
)

private val embeddingJson = Json { ignoreUnknownKeys = true }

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
 *
 * 并发说明：调度器与续传缓冲不是线程安全的，所有对它们的访问都用 [schedulerMutex] 保护；
 * 上游网络流式读取在各请求自己的协程里进行，不再用一把全局锁串行所有请求，因此支持多路并发与 auto 竞速。
 */
class GatewayEngine(
    private val transport: HttpTransport,
    val scheduler: SurgeScheduler = SurgeScheduler(),
    val resumeRegistry: ResumeBufferRegistry = ResumeBufferRegistry(),
    private val protocols: ProtocolAdapter = DefaultProtocolAdapter,
    /** 按渠道 proxyUrl 创建代理传输；默认走各平台 OkHttp 实现，测试可注入。 */
    private val transportForProxy: (String) -> HttpTransport = { createHttpTransport(it) },
) : ChatBackend {
    private val schedulerMutex = Mutex()
    private val proxyMutex = Mutex()
    private val proxyTransports = HashMap<String, HttpTransport>()

    /**
     * 服务端装配的逐模型思考参数解析器：
     * 输入实际命中的模型 ID、客户端请求的思考档位与预算，返回该模型可接受的上游发参指令；
     * 返回 null 表示该模型不支持思考参数，应直接省略而不是发送通用 reasoning_effort。
     */
    var reasoningDirectiveResolver: ((model: String, requestedEffort: String, requestedBudget: Int?) -> ReasoningDirective?)? = null

    /** 渠道配置了 proxyUrl 时走独立代理传输，否则复用默认直连传输。 */
    private suspend fun transportFor(provider: ProviderConfig): HttpTransport {
        val proxy = provider.proxyUrl.trim()
        if (proxy.isEmpty()) return transport
        return proxyMutex.withLock {
            proxyTransports.getOrPut(proxy) {
                runCatching { transportForProxy(proxy) }.getOrElse { transport }
            }
        }
    }

    /** 上游请求失败回调（服务端用它做能力/参数自学习与通知，客户端不设置）。 */
    var onAttemptFailure: ((model: String, errorText: String, statusCode: Int) -> Unit)? = null

    /** 上游请求成功回调（服务端用它复位该模型对应能力的拒绝计数与自学习结论）。 */
    var onAttemptSuccess: ((model: String, usedKinds: Set<String>) -> Unit)? = null

    private suspend fun <T> locked(block: () -> T): T = schedulerMutex.withLock(action = block)

    /** 读取模型级首字 P90（线程安全），供 Auto 路由质量让赛评估等待收益。 */
    suspend fun modelTtfbP90(model: String): Double = locked { scheduler.modelTtfbP90(model) }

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
            val res = transportFor(provider).execute(HttpRequest(url = req.url, method = "GET", headers = req.headers))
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
            val res = transportFor(provider).execute(HttpRequest(url = req.url, method = "GET", headers = req.headers))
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

    /** 只拉取上游 /models 原始响应体（不写 models_cache.json，避免非对话模型混入可用列表）。 */
    suspend fun fetchUpstreamModelsBody(
        provider: ProviderConfig,
        key: KeyConfig,
        timeoutMs: Long = 20_000L,
    ): Result<String> {
        return try {
            val req = protocols.buildModelsRequest(provider, key)
            val res = transportFor(provider).execute(
                HttpRequest(url = req.url, method = "GET", headers = req.headers, readTimeoutMs = timeoutMs)
            )
            if (!res.isSuccessful) throw HttpStatusException(res.code, res.body, res.headers)
            Result.success(res.body)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    /** 用最小请求探测模型是否仍可用（非流式，不经过调度统计，避免污染用户请求指标）。 */
    suspend fun probeModel(
        provider: ProviderConfig,
        key: KeyConfig,
        model: String,
        timeoutMs: Long = 20_000L,
    ): ModelProbeResult {
        val started = nowMillis()
        return try {
            val built = protocols.buildChatRequest(
                provider = provider,
                key = key,
                model = model,
                messages = listOf(ChatMessage(role = Role.USER, content = "ping")),
                stream = false,
                systemPrompt = "",
                temperature = null,
                tools = emptyList(),
            )
            val res = transportFor(provider).execute(
                HttpRequest(url = built.url, method = "POST", headers = built.headers, body = built.body, readTimeoutMs = timeoutMs)
            )
            val elapsed = nowMillis() - started
            if (res.isSuccessful) {
                if (res.body.isBlank()) ModelProbeResult(false, res.code, "上游返回空响应", elapsed)
                else ModelProbeResult(true, res.code, "OK", elapsed)
            } else {
                ModelProbeResult(false, res.code, protocols.extractErrorMessage(res.code, res.body), elapsed)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            ModelProbeResult(false, 0, t.message ?: t::class.simpleName ?: "网络错误", nowMillis() - started)
        }
    }

    /**
     * 调用 OpenAI 兼容上游的 /embeddings 接口。
     * dimensions 会在上游不支持时自动去掉后重试一次；模型 ID 按渠道配置剥离前缀。
     */
    suspend fun embed(
        provider: ProviderConfig,
        key: KeyConfig,
        model: String,
        inputs: List<String>,
        dimensions: Int? = null,
        timeoutMs: Long = 30_000L,
    ): EmbeddingAttempt {
        if (inputs.isEmpty()) return EmbeddingAttempt(false, error = "嵌入输入不能为空")
        if (provider.protocol != ProtocolType.OPENAI) {
            return EmbeddingAttempt(false, model = model, error = "${provider.name.ifBlank { provider.id }} 不是 OpenAI 兼容渠道，暂不支持嵌入")
        }
        val base = provider.baseUrl.trim().trimEnd('/')
        if (base.isEmpty()) return EmbeddingAttempt(false, model = model, error = "渠道 Base URL 为空")
        val stripPrefix = provider.upstreamModelStripPrefix.trim()
        val wireModel = if (stripPrefix.isNotEmpty() && model.startsWith(stripPrefix)) model.removePrefix(stripPrefix) else model
        if (wireModel.isBlank()) return EmbeddingAttempt(false, model = model, error = "缺少嵌入模型 ID")
        val url = "$base/embeddings"
        val headers = buildMap {
            put("Content-Type", "application/json; charset=utf-8")
            put("Accept", "application/json")
            if (key.apiKey.isNotBlank()) put("Authorization", "Bearer ${key.apiKey.trim()}")
        }
        fun requestBody(useDimensions: Boolean): String = buildJsonObject {
            put("model", wireModel)
            putJsonArray("input") { inputs.forEach { add(it) } }
            put("encoding_format", "float")
            if (useDimensions && dimensions != null && dimensions > 0) put("dimensions", dimensions)
        }.toString()

        fun parse(body: String): EmbeddingAttempt {
            return try {
                val root = embeddingJson.parseToJsonElement(body).jsonObject
                val data = root["data"]?.jsonArray ?: return EmbeddingAttempt(false, model = wireModel, error = "上游响应缺少 data")
                val indexed = data.mapIndexedNotNull { fallbackIndex, el ->
                    val obj = el as? JsonObject ?: return@mapIndexedNotNull null
                    val index = obj["index"]?.jsonPrimitive?.intOrNull ?: fallbackIndex
                    val vec = obj["embedding"]?.jsonArray?.mapNotNull { it.jsonPrimitive.floatOrNull } ?: return@mapIndexedNotNull null
                    index to vec
                }.sortedBy { it.first }.map { it.second }
                if (indexed.isEmpty() || indexed.any { it.isEmpty() }) {
                    EmbeddingAttempt(false, model = wireModel, error = "上游返回的向量为空")
                } else {
                    EmbeddingAttempt(true, embeddings = indexed, model = root["model"]?.jsonPrimitive?.contentOrNull ?: wireModel)
                }
            } catch (t: Throwable) {
                EmbeddingAttempt(false, model = wireModel, error = "解析嵌入响应失败：${t.message ?: t::class.simpleName}")
            }
        }

        return try {
            var useDims = dimensions != null && dimensions > 0
            var res = transportFor(provider).execute(
                HttpRequest(url = url, method = "POST", headers = headers, body = requestBody(useDims), readTimeoutMs = timeoutMs)
            )
            if (!res.isSuccessful && res.code == 400 && useDims) {
                useDims = false
                res = transportFor(provider).execute(
                    HttpRequest(url = url, method = "POST", headers = headers, body = requestBody(false), readTimeoutMs = timeoutMs)
                )
            }
            if (!res.isSuccessful) {
                EmbeddingAttempt(
                    success = false,
                    model = wireModel,
                    statusCode = res.code,
                    error = protocols.extractErrorMessage(res.code, res.body),
                )
            } else {
                parse(res.body)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            EmbeddingAttempt(false, model = wireModel, error = t.message ?: "嵌入请求失败")
        }
    }

    /**
     * 发起一次对话：流式回调 [onDelta]，内部完成调度 / 多协议转换 / 失败冷却与换 key 重试 / 流式续传。
     */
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
    ): ChatResult = chatInternal(
        config, model, messages, systemPrompt, temperature, tools,
        maxTokens ?: maxOutputTokens, onDelta, cancelNeutral = false,
    )

    /**
     * 服务端指定模型对话：由调用方按该模型元数据预先解析好思考指令，直接构造上游请求。
     * reasoningDirective 为 null 表示该模型没有可发送的思考参数（不再回落到通用 reasoning_effort）。
     */
    suspend fun chatWithDirective(
        config: GatewayConfig,
        model: String,
        messages: List<ChatMessage>,
        systemPrompt: String,
        temperature: Float?,
        tools: List<ToolSpec>,
        maxTokens: Int? = null,
        reasoningDirective: ReasoningDirective? = null,
        onDelta: suspend (ChatDelta) -> Unit,
    ): ChatResult = chatInternal(
        config, model, messages, systemPrompt, temperature, tools, maxTokens, onDelta,
        cancelNeutral = false, explicitDirective = reasoningDirective, useResolver = false, suppressFallbackEffort = true,
    )

    /**
     * 竞速场景使用：被取消时不把当前密钥记为失败（只记一条取消日志），避免落败候选的健康度被误伤。
     */
    suspend fun chatCancelNeutral(
        config: GatewayConfig,
        model: String,
        messages: List<ChatMessage>,
        systemPrompt: String,
        temperature: Float?,
        tools: List<ToolSpec>,
        maxTokens: Int? = null,
        onDelta: suspend (ChatDelta) -> Unit,
    ): ChatResult = chatInternal(config, model, messages, systemPrompt, temperature, tools, maxTokens, onDelta, cancelNeutral = true)

    private suspend fun chatInternal(
        config: GatewayConfig,
        model: String,
        messages: List<ChatMessage>,
        systemPrompt: String,
        temperature: Float?,
        tools: List<ToolSpec>,
        maxTokens: Int?,
        onDelta: suspend (ChatDelta) -> Unit,
        cancelNeutral: Boolean,
        explicitDirective: ReasoningDirective? = null,
        useResolver: Boolean = true,
        suppressFallbackEffort: Boolean = false,
    ): ChatResult {
        val started = nowMillis()
        val settings = config.settings
        val maxAttempts = settings.maxRetries.coerceIn(0, 10) + 1
        val directive: ReasoningDirective? = if (useResolver) {
            reasoningDirectiveResolver?.invoke(model, settings.reasoningEffort, null)
        } else {
            explicitDirective
        }
        val upstreamEffort = if (useResolver && reasoningDirectiveResolver != null || suppressFallbackEffort) {
            ""
        } else {
            ProtocolTranslator.normalizeReasoningEffort(settings.reasoningEffort)
        }
        val allRefs = allKeyRefs(config)
        // 多渠道时只在声明了该模型的上游里选 key，避免把 A 上游的模型发给 B 上游的基址
        val declaringProviders = config.providers
            .filter { it.enabled && it.models.any { m -> m.trim() == model } }
            .map { it.id }
            .toSet()
        val refs = if (declaringProviders.isEmpty()) allRefs else allRefs.filter { it.providerId in declaringProviders }
        if (refs.isEmpty()) {
            return ChatResult(
                success = false,
                error = "尚未配置可用渠道：请到「网关后台」添加渠道并填写 API Key",
                model = model,
            )
        }
        locked { resumeRegistry.cleanupExpired() }

        var requestId = newId("req")
        var maxTokensDropped = false
        var reasoningDropped = false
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
            val selected = locked { scheduler.selectKey(model, refs, excludeKeys = tried) }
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
            if (attempts > 1) locked { scheduler.stats.totalRetries++ }
            lastProvider = provider.name
            lastKeyLabel = selected.label
            val attemptTransport = transportFor(provider)
            val attemptStart = nowMillis()
            var firstByte = false
            locked { scheduler.recordBucketInflightStart(selected.providerId, selected.keyId, model) }
            try {
                while (true) {
                    val built = protocols.buildChatRequest(
                        provider = provider,
                        key = keyCfg,
                        model = model,
                        messages = workMessages,
                        stream = true,
                        systemPrompt = sys,
                        temperature = temperature,
                        tools = tools,
                        maxTokens = if (maxTokensDropped) null else maxTokens,
                        reasoningEffort = if (reasoningDropped) null else upstreamEffort,
                        reasoningDirective = if (reasoningDropped) null else directive,
                    )
                    val state = StreamParseState()
                    try {
                        attemptTransport.stream(
                            HttpRequest(url = built.url, method = "POST", headers = built.headers, body = built.body)
                        ).collect { rawLine ->
                            if (!firstByte) {
                                firstByte = true
                                val ttfb = (nowMillis() - attemptStart) / 1000.0
                                locked { scheduler.recordTtfb(selected.providerId, selected.keyId, model, ttfb) }
                            }
                            locked { resumeRegistry.put(requestId, rawLine) }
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
                        break
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        val fail = classifyError(t)
                        if (!maxTokensDropped && maxTokens != null && !firstByte && isMaxTokensParamRejection(fail)) {
                            maxTokensDropped = true
                            requestId = newId("req")
                            locked {
                                scheduler.addLog(
                                    nowMillis(), "WARN", model, selected.label,
                                    "上游不支持 max_tokens（${fail.message.take(80)}），参数兼容回退：去掉该参数重试",
                                )
                            }
                            continue
                        }
                        if (!reasoningDropped && (upstreamEffort.isNotEmpty() || directive != null) && !firstByte && isReasoningParamRejection(fail)) {
                            reasoningDropped = true
                            requestId = newId("req")
                            locked {
                                scheduler.addLog(
                                    nowMillis(), "WARN", model, selected.label,
                                    "上游不支持思考程度参数（${fail.message.take(80)}），兼容回退：按模型默认重试",
                                )
                            }
                            continue
                        }
                        throw t
                    }
                }
                val empty = content.isEmpty() && reasoning.isEmpty() && finish == null && toolAcc.isEmpty()
                if (empty) throw ProtocolException("上游返回空响应")
                val rt = (nowMillis() - attemptStart) / 1000.0
                locked {
                    scheduler.recordResponse(selected.providerId, selected.keyId, model, success = true, rtSeconds = rt, statusCode = 200)
                    scheduler.addLog(
                        nowMillis(), "INFO", model, selected.label,
                        "对话成功 ${nowMillis() - started}ms（尝试 $attempts${if (resumes > 0) "，续传 $resumes" else ""}）",
                    )
                    resumeRegistry.markFinished(requestId)
                }
                success = true
                runCatching {
                    onAttemptSuccess?.invoke(model, requiredCapabilities(workMessages, tools))
                }
                break
            } catch (ce: CancellationException) {
                val rt = (nowMillis() - attemptStart) / 1000.0
                withContext(NonCancellable) {
                    locked {
                        if (!cancelNeutral) {
                            scheduler.recordResponse(selected.providerId, selected.keyId, model, false, rt, 0, "cancelled")
                        }
                        scheduler.addLog(
                            nowMillis(), "INFO", model, selected.label,
                            if (cancelNeutral) "竞速落败，已取消请求" else "用户停止生成",
                        )
                        if (!cancelNeutral) resumeRegistry.markFinished(requestId)
                    }
                }
                throw ce
            } catch (t: Throwable) {
                val rt = (nowMillis() - attemptStart) / 1000.0
                val fail = classifyError(t)
                lastError = fail.message
                val cooldown = locked {
                    val cd = scheduler.onFailure(
                        selected, model, fail.statusCode, fail.failureType, rt, fail.retryAfter,
                    )
                    scheduler.stats.totalFailovers++
                    scheduler.addLog(
                        nowMillis(), "WARN", model, selected.label,
                        "上游失败：${fail.message}（${fail.failureType}，冷却 ${cd}s）",
                    )
                    cd
                }
                runCatching { onAttemptFailure?.invoke(model, fail.message, fail.statusCode) }
                val partial = content.isNotEmpty()
                if (partial && settings.streamResumeEnabled && resumes < MAX_RESUMES && attempts < maxAttempts) {
                    resumes++
                    locked {
                        scheduler.stats.totalResumes++
                        scheduler.addLog(
                            nowMillis(), "INFO", model, selected.label,
                            "流中断，已收 ${content.length} 字，启动流式续传 #$resumes",
                        )
                    }
                    workMessages = buildResumeMessages(messages, content.toString())
                    toolAcc.clear()
                    tried.clear()
                    continue
                }
                if (partial) break
                // 无可续传内容：换下一把 key 重试（当前桶已在 tried 中）
                continue
            } finally {
                withContext(NonCancellable) {
                    runCatching { locked { scheduler.recordBucketInflightEnd(selected.providerId, selected.keyId, model) } }
                }
            }
        }

        return ChatResult(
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

    /** 上游 400/422 是否是在拒绝 max_tokens 类输出上限参数（用于兼容回退：去掉该参数重试）。 */
    private fun isMaxTokensParamRejection(fail: FailureInfo): Boolean {
        if (fail.statusCode != 400 && fail.statusCode != 422) return false
        val m = fail.message.lowercase()
        val mentions = m.contains("max_tokens") || m.contains("max_completion_tokens") || m.contains("max tokens") ||
            m.contains("max_output_tokens") || m.contains("maxoutputtokens") || m.contains("num_predict")
        val rejected = m.contains("unsupported") || m.contains("not supported") || m.contains("not support") ||
            m.contains("unknown") || m.contains("unrecognized") || m.contains("unexpected") ||
            m.contains("invalid") || m.contains("deprecated") || m.contains("must be") ||
            m.contains("use max_completion_tokens")
        return mentions && rejected
    }

    /** 上游 400/422 是否在拒绝思考程度字段；是则去掉该字段按模型默认重试，避免整个对话失败。 */
    private fun isReasoningParamRejection(fail: FailureInfo): Boolean {
        if (fail.statusCode != 400 && fail.statusCode != 422) return false
        val m = fail.message.lowercase()
        val mentions = m.contains("reasoning_effort") || m.contains("reasoning effort") ||
            m.contains("reasoning") || m.contains("thinking") || m.contains("think") ||
            m.contains("thinkingbudget") || m.contains("thinkingconfig")
        val rejected = m.contains("unsupported") || m.contains("not supported") || m.contains("not support") ||
            m.contains("unknown") || m.contains("unrecognized") || m.contains("unexpected") ||
            m.contains("invalid") || m.contains("extra fields") || m.contains("extra_forbidden") ||
            m.contains("not allowed") || m.contains("must be") || m.contains("unsupported_value")
        return mentions && rejected
    }

    companion object {
        const val MAX_RESUMES = 2
    }
}

/**
 * 本次请求涉及的能力（tools / vision / video / audio）。
 * 用于：auto 候选能力准入闸、以及请求成功后复位对应能力的拒绝计数。
 */
fun requiredCapabilities(messages: List<ChatMessage>, tools: List<ToolSpec>): Set<String> {
    val out = mutableSetOf<String>()
    if (tools.isNotEmpty()) out.add("tools")
    for (m in messages) {
        if (m.imagesBase64.isNotEmpty()) out.add("vision")
        for (a in m.attachments) {
            val mime = a.mime.lowercase()
            when {
                a.kind == "image" || a.imageBase64.isNotBlank() || mime.startsWith("image/") -> out.add("vision")
                a.kind == "video" || mime.startsWith("video/") -> out.add("video")
                a.kind == "audio" || mime.startsWith("audio/") -> out.add("audio")
            }
        }
    }
    return out
}