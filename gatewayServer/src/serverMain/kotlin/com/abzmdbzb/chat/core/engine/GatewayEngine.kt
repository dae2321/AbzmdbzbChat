package com.abzmdbzb.chat.core.engine

import com.abzmdbzb.chat.core.catalog.ModelCatalog
import com.abzmdbzb.chat.core.model.GatewayConfig
import com.abzmdbzb.chat.core.model.KeyConfig
import com.abzmdbzb.chat.core.model.ProviderConfig
import com.abzmdbzb.chat.core.model.ProtocolType
import com.abzmdbzb.chat.core.model.ReasoningDirective
import com.abzmdbzb.chat.core.net.HttpRequest
import com.abzmdbzb.chat.core.net.HttpStatusException
import com.abzmdbzb.chat.core.net.HttpTransport
import com.abzmdbzb.chat.core.net.OkHttpTransport
import com.abzmdbzb.chat.core.net.createHttpTransport
import com.abzmdbzb.chat.core.protocol.ChatDelta
import com.abzmdbzb.chat.core.protocol.DefaultProtocolAdapter
import com.abzmdbzb.chat.core.protocol.ProtocolAdapter
import com.abzmdbzb.chat.core.protocol.ProtocolException
import com.abzmdbzb.chat.core.protocol.ProtocolTranslator
import com.abzmdbzb.chat.core.protocol.ChatStream
import com.abzmdbzb.chat.core.protocol.ToolSpec
import com.abzmdbzb.chat.core.protocol.SignedToolTurns
import com.abzmdbzb.chat.core.protocol.GenerationControls
import com.abzmdbzb.chat.core.protocol.exhaustedQuota
import com.abzmdbzb.chat.core.protocol.RejectedOutput
import com.abzmdbzb.chat.core.protocol.StopMatcher
import com.abzmdbzb.chat.core.protocol.WireTarget
import com.abzmdbzb.chat.core.protocol.WireRepair
import com.abzmdbzb.chat.core.scheduler.BucketKey
import com.abzmdbzb.chat.core.scheduler.KeyRef
import com.abzmdbzb.chat.core.scheduler.SurgeScheduler
import com.abzmdbzb.chat.core.store.nowMillis
import com.abzmdbzb.chat.core.stream.ResumeBufferRegistry
import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.Role
import com.abzmdbzb.chat.model.ToolCallItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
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
    /** 上游 429 时建议等待的秒数（来自 Retry-After 或报错文本）。 */
    val retryAfterSeconds: Int? = null,
)

private val embeddingJson = Json { ignoreUnknownKeys = true }

private const val MAX_QUOTA_SKIPS_PER_REQUEST = 120

/** 单次请求最多保留的上游原始行数（避免超大响应占内存）。 */
private const val MAX_RAW_RESPONSE_LINES = 400

internal class UpstreamAttempts(
    val firstOutputTimeoutMs: Long,
    val remainingAttempts: (() -> Int)? = null,
    val concurrency: Int? = null,
    val refundAttempt: (() -> Unit)? = null,
    val claimAttempt: (() -> Int)? = null,
) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<UpstreamAttempts>
}

internal class AutoBatch(
    remaining: Int, candidates: Int, val hasFallback: Boolean,
) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<AutoBatch>
    private val retries = java.util.concurrent.atomic.AtomicInteger(
        (remaining - candidates - if (hasFallback) 1 else 0).coerceAtLeast(0)
    )

    @Volatile var timedOut = false
    @Volatile var quotaError: String? = null
    fun claimRetry(): Boolean = retries.getAndDecrement() > 0
}

internal class ModelAvailability(private val clock: () -> Long = ::nowMillis) {
    private data class State(val consecutive: Int, val last: Long, val until: Long, var trial: Any? = null)
    private val faults = LinkedHashMap<WireTarget, State>()

    @Synchronized
    fun available(target: WireTarget): Boolean {
        val state = faults[target] ?: return true
        return state.trial == null && clock() >= state.until
    }

    @Synchronized
    fun recovered(target: WireTarget) {
        faults.remove(target)
    }

    @Synchronized
    fun cleanup(now: Long) {
        faults.entries.removeAll { (_, s) -> s.trial == null && now - maxOf(s.last, s.until) >= 300_000L }
    }

    inner class Call {
        private val trials = mutableSetOf<WireTarget>()
        private val failures = mutableSetOf<WireTarget>()
        var success: WireTarget? = null
        var deadlineFailure: WireTarget? = null

        fun enter(target: WireTarget): Boolean = synchronized(this@ModelAvailability) {
            if (!available(target)) return@synchronized false
            val state = faults[target]
            if (state != null && state.consecutive >= 2) {
                state.trial = this
                trials.add(target)
            }
            true
        }

        fun failed(target: WireTarget, code: Int, kind: String) {
            if (code >= 500 || code == 408 || code == 429 || kind in setOf("timeout", "conn_error", "ssl_error")) {
                failures.add(target)
            }
        }

        fun finish(completed: Boolean) = synchronized(this@ModelAvailability) {
            val now = clock()
            deadlineFailure?.let { failures.add(it) }
            if (completed || deadlineFailure != null) {
                success?.let { recovered(it) }
                for (target in failures) {
                    if (target == success) continue
                    val prev = faults[target]
                    if (prev?.trial != null && prev.trial !== this) continue
                    if (prev != null && now < prev.until) continue
                    val streak = if (prev == null || now - maxOf(prev.last, prev.until) >= 300_000L) 1
                        else minOf(5, prev.consecutive + 1)
                    val wait = if (streak < 2) 0L else minOf(300_000L, 60_000L shl (streak - 2))
                    faults[target] = State(streak, now, now + wait)
                }
            }
            for (target in trials) faults[target]?.takeIf { it.trial === this }?.trial = null
        }
    }

    inline fun track(block: (Call) -> ChatResult): ChatResult {
        val call = Call()
        var completed = false
        return try {
            block(call).also { completed = true }
        } finally {
            call.finish(completed)
        }
    }
}

internal class AttemptRoute(val transport: HttpTransport, val finish: (Long?, Boolean) -> Unit)

class GatewayEngine(
    private val transport: HttpTransport,
    val scheduler: SurgeScheduler = SurgeScheduler(),
    val resumeRegistry: ResumeBufferRegistry = ResumeBufferRegistry(),
    private val protocols: ProtocolAdapter = DefaultProtocolAdapter,
    /** 按渠道 proxyUrl 创建代理传输；默认走各平台 OkHttp 实现，测试可注入。 */
    private val transportForProxy: (String) -> HttpTransport = { createHttpTransport(it) },
    /** 可选的模型级代理传输解析（如内置按模型选节点）；返回 null 时回退渠道 proxyUrl 或默认直连。 */
    private val modelTransportResolver: (ProviderConfig, String) -> HttpTransport? = { _, _ -> null },
) : ChatBackend {
    private val signedTurns = SignedToolTurns()
    internal val availability = ModelAvailability()
    private data class LearnedRepairs(val fields: Set<WireRepair>, val expiresAt: Long)

    private val learnedRepairs = LinkedHashMap<WireTarget, LearnedRepairs>()
    private val proxyMutex = Mutex()
    private val proxyTransports = HashMap<String, HttpTransport>()

    /** 渠道配置了 proxyUrl 时走独立代理传输，否则复用默认直连传输。 */
    private suspend fun transportFor(provider: ProviderConfig, model: String? = null): HttpTransport {
        if (!model.isNullOrBlank()) {
            val custom = runCatching { modelTransportResolver(provider, model) }.getOrNull()
            if (custom != null) return custom
        }
        val proxy = provider.proxyUrl.trim()
        if (proxy.isEmpty()) return transport
        return proxyMutex.withLock {
            proxyTransports.getOrPut(proxy) {
                runCatching { transportForProxy(proxy) }.getOrElse { transport }
            }
        }
    }

    /** 上游请求失败回调（服务端用它做能力/参数自学习与通知，客户端不设置）。 */
    internal var routeForAttempt: (suspend (ProviderConfig, String) -> AttemptRoute?)? = null
    var onAttemptFailure: (suspend (model: String, errorText: String, statusCode: Int) -> Unit)? = null

    /** 上游请求成功回调（服务端用它复位该模型对应能力的拒绝计数与自学习结论）。 */
    var onAttemptSuccess: ((model: String, usedKinds: Set<String>) -> Unit)? = null

    /**
     * 原始上游响应落盘回调（服务端用它保留「上游到底返回了什么」，排查协议漂移用）。
     *
     * 只在请求失败时调用；参数是上游返回的原始行与本次请求标识。
     */
    var onRawResponse: ((requestId: String, model: String, lines: List<String>) -> Unit)? = null

    private suspend fun <T> locked(block: () -> T): T {
        val context = kotlin.coroutines.coroutineContext
        return synchronized(scheduler) {
            context.ensureActive()
            block()
        }
    }

    /** 读取模型级首字 P90（线程安全），供 Auto 路由质量让赛评估等待收益。 */
    suspend fun modelTtfbP90(model: String): Double = locked { scheduler.modelTtfbP90(model) }

    suspend fun tickScheduler(config: GatewayConfig) {
        val now = nowMillis()
        locked { scheduler.tick(allKeyRefs(config), now) }
        signedTurns.cleanup(now)
        availability.cleanup(now)
        synchronized(resumeRegistry) { resumeRegistry.cleanupExpired(now) }
    }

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
                    quotaSkipPerModel = p.quotaSkipPerModel,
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
                maxTokens = 512,
            )
            val res = transportFor(provider, model).execute(
                HttpRequest(url = built.url, method = "POST", headers = built.headers, body = built.body, readTimeoutMs = timeoutMs)
            )
            val elapsed = nowMillis() - started
            if (res.isSuccessful) {
                val stream = ChatStream(provider.protocol)
                for (delta in protocols.parseStreamLine(provider.protocol, res.body, stream.state)) stream.append(delta) {}
                val calls = stream.complete {}
                if ((stream.content.isBlank() && stream.reasoning.isBlank()) || calls.isNotEmpty()) {
                    ModelProbeResult(false, res.code, "上游未返回有效探针回复", elapsed)
                } else {
                    availability.recovered(WireTarget(provider.id, provider.baseUrl, provider.protocol, model))
                    ModelProbeResult(true, res.code, "OK", elapsed)
                }
            } else {
                ModelProbeResult(false, res.code, protocols.extractErrorMessage(res.code, res.body), elapsed)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: HttpStatusException) {
            ModelProbeResult(false, t.code, protocols.extractErrorMessage(t.code, t.responseBody), nowMillis() - started)
        } catch (_: ProtocolException) {
            ModelProbeResult(false, 502, "上游未返回完整的模型回复", nowMillis() - started)
        } catch (t: Throwable) {
            ModelProbeResult(false, 0, t.message ?: t::class.simpleName ?: "网络错误", nowMillis() - started)
        }
    }

    /**
     * 调用 OpenAI 兼容上游的 /embeddings 接口。
     * dimensions 会在上游不支持时自动去掉后重试一次；inputType / modality 按上游文档透传（NIM 的 query/passage、text/image 等）；
     * 若上游明确拒绝 input_type 或 modality 参数（HTTP 400 且错误信息点名该字段），自动去掉对应字段重试；模型 ID 按渠道配置剥离前缀。
     */
    suspend fun embed(
        provider: ProviderConfig,
        key: KeyConfig,
        model: String,
        inputs: List<String>,
        dimensions: Int? = null,
        timeoutMs: Long = 30_000L,
        inputType: String? = null,
        modality: String? = null,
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
        fun requestBody(useDimensions: Boolean, useInputType: Boolean, useModality: Boolean): String = buildJsonObject {
            put("model", wireModel)
            putJsonArray("input") { inputs.forEach { add(it) } }
            put("encoding_format", "float")
            if (useDimensions && dimensions != null && dimensions > 0) put("dimensions", dimensions)
            if (useInputType && !inputType.isNullOrBlank()) put("input_type", inputType.trim())
            if (useModality && !modality.isNullOrBlank()) put("modality", modality.trim())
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
            var useInputType = !inputType.isNullOrBlank()
            var useModality = !modality.isNullOrBlank()
            var res = transportFor(provider).execute(
                HttpRequest(url = url, method = "POST", headers = headers, body = requestBody(useDims, useInputType, useModality), readTimeoutMs = timeoutMs)
            )
            // 上游 400 时按报错点名的参数依次剥离重试（最多重试 3 次）
            repeat(3) {
                if (res.isSuccessful || res.code != 400) return@repeat
                val lowerBody = res.body.lowercase()
                var dropped = false
                if (useDims && "dimensions" in lowerBody) {
                    useDims = false
                    dropped = true
                }
                if (useInputType && "input_type" in lowerBody) {
                    useInputType = false
                    dropped = true
                }
                if (useModality && "modality" in lowerBody) {
                    useModality = false
                    dropped = true
                }
                if (!dropped) return@repeat
                res = transportFor(provider).execute(
                    HttpRequest(url = url, method = "POST", headers = headers, body = requestBody(useDims, useInputType, useModality), readTimeoutMs = timeoutMs)
                )
            }
            if (!res.isSuccessful) {
                // 上游限流：按 Retry-After / 报错文本等待后重试。
                // 嵌入类上游常有「每分钟 N 次」硬额度（如 AMD 每用户 4 次/分钟），
                // 代码库索引会连打上百批，不等待必然中途失败。
                if (res.code == 429) {
                    val waitSeconds = retryAfterSeconds(res.headers, res.body) ?: 20
                    val waitMs = (waitSeconds * 1000L).coerceIn(1_000L, 30_000L)
                    delay(waitMs)
                    res = transportFor(provider).execute(
                        HttpRequest(url = url, method = "POST", headers = headers, body = requestBody(useDims, useInputType, useModality), readTimeoutMs = timeoutMs)
                    )
                }
                if (!res.isSuccessful) {
                    EmbeddingAttempt(
                        success = false,
                        model = wireModel,
                        statusCode = res.code,
                        error = protocols.extractErrorMessage(res.code, res.body),
                        retryAfterSeconds = if (res.code == 429) retryAfterSeconds(res.headers, res.body) else null,
                    )
                } else {
                    parse(res.body)
                }
            } else {
                parse(res.body)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            EmbeddingAttempt(false, model = wireModel, error = t.message ?: "嵌入请求失败")
        }
    }

    /** 从 Retry-After 头或错误文本里解析建议等待秒数。 */
    private fun retryAfterSeconds(headers: Map<String, String>, body: String): Int? {
        headers.entries.firstOrNull { it.key.equals("Retry-After", ignoreCase = true) }
            ?.value?.trim()?.toIntOrNull()?.takeIf { it > 0 }?.let { return it }
        val match = Regex("retry in (\\d+) second", RegexOption.IGNORE_CASE).find(body)
        return match?.groupValues?.getOrNull(1)?.toIntOrNull()?.takeIf { it > 0 }
            ?: Regex("请 (\\d+) 秒后重试").find(body)?.groupValues?.getOrNull(1)?.toIntOrNull()?.takeIf { it > 0 }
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
        streaming: Boolean = true,
        controls: GenerationControls = GenerationControls(),
        onDelta: suspend (ChatDelta) -> Unit,
    ): ChatResult = chatInternal(
        config, model, messages, systemPrompt, temperature, tools, maxTokens, onDelta,
        cancelNeutral = false, directive = reasoningDirective, suppressFallbackEffort = true, streaming = streaming, controls = controls,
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
        reasoningDirective: ReasoningDirective? = null,
        streaming: Boolean = true,
        controls: GenerationControls = GenerationControls(),
        onDelta: suspend (ChatDelta) -> Unit,
    ): ChatResult = chatInternal(
        config, model, messages, systemPrompt, temperature, tools, maxTokens, onDelta,
        cancelNeutral = true, directive = reasoningDirective, suppressFallbackEffort = true, streaming = streaming, controls = controls,
    )

    private fun targets(config: GatewayConfig, model: String, controls: GenerationControls): List<WireTarget> {
        val enabled = config.providers.filter { it.enabled }
        return enabled.filter { p -> p.models.any { it.trim() == model } }.ifEmpty { enabled }
            .filter { !controls.requested || controls.protocolError(it.protocol) == null }
            .map { WireTarget(it.id, it.baseUrl, it.protocol, model) }
    }

    internal fun availableForAuto(config: GatewayConfig, models: Collection<String>, controls: GenerationControls): Set<String> =
        autoProviders(config, models, controls).keys

    internal fun autoProviders(config: GatewayConfig, models: Collection<String>, controls: GenerationControls): Map<String, Set<String>> {
        val keys = allKeyRefs(config).groupBy { it.providerId }
        val now = nowMillis()
        return buildMap {
            for (model in models) {
                val providers = targets(config, model, controls).filter { target ->
                    availability.available(target) && synchronized(scheduler) {
                        scheduler.hasUsableKey(model, keys[target.providerId].orEmpty(), now)
                    }
                }.mapTo(mutableSetOf()) { it.providerId }
                if (providers.isNotEmpty()) put(model, providers)
            }
        }
    }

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
        directive: ReasoningDirective? = null,
        suppressFallbackEffort: Boolean = false,
        streaming: Boolean = true,
        controls: GenerationControls = GenerationControls(),
    ): ChatResult = availability.track { observation ->
        val started = nowMillis()
        val batch = kotlin.coroutines.coroutineContext[AutoBatch]
        val settings = config.settings
        val maxAttempts = settings.maxRetries.coerceIn(0, 10) + 1
        val upstreamEffort = if (suppressFallbackEffort) {
            ""
        } else {
            ProtocolTranslator.normalizeReasoningEffort(settings.reasoningEffort)
        }
        val allRefs = allKeyRefs(config)
        // 多渠道时只在声明了该模型的上游里选 key，避免把 A 上游的模型发给 B 上游的基址
        val allowed = targets(config, model, controls).filter { batch == null || observation.enter(it) }
            .associateBy { it.providerId }
        val refs = allRefs.filter { it.providerId in allowed }
        if (refs.isEmpty()) {
            val message = if (batch != null) "候选模型暂时冷却或正在恢复"
                else "尚未配置可用渠道：请到「网关后台」添加渠道并填写 API Key"
            return@track ChatResult(success = false, error = message, model = model)
        }
        val request = kotlin.coroutines.coroutineContext[ChatRequestContext]
        val budget = kotlin.coroutines.coroutineContext[UpstreamAttempts]
        val firstOutputTimeoutMs = if (cancelNeutral && batch?.hasFallback != true) 0L else budget?.firstOutputTimeoutMs ?: 0L
        var attemptId = ""
        var wireAttempts = 0
        var quotaSkips = 0

        var attempts = 0
        val tried = LinkedHashSet<BucketKey>()
        var response: ChatStream? = null
        var stopSequence: String? = null
        var committedTools: List<ToolCallItem> = emptyList()
        var lastError: String? = null
        // 上游图片安全筛查异常（如 NIM 503 content safety / 带历史图片时首段挂起）时，
        // 下一次重试去掉历史消息里的图片，只保留当前用户消息的图片。
        var stripHistoricalImages = false
        var lastProvider = ""
        var lastKeyLabel = ""
        var success = false
        /** 本次请求收到的上游原始行（最多保留前若干行），失败时交给 onRawResponse 落盘。 */
        val rawLines = ArrayList<String>()
        val sys = systemPrompt.ifBlank { settings.systemPrompt }

        candidates@ while (attempts < maxAttempts) {
            if (quotaSkips >= MAX_QUOTA_SKIPS_PER_REQUEST) {
                break
            }
            if (budget?.remainingAttempts?.invoke() == 0) {
                if (lastError == null) lastError = "已达到本次请求的上游尝试上限"
                break
            }
            val selected = locked {
                scheduler.selectKey(model, refs, excludeKeys = tried, allKeys = allRefs)?.also {
                    scheduler.recordBucketInflightStart(it.providerId, it.keyId, model)
                }
            }
            if (selected == null) {
                val rateWaitMs = locked { scheduler.rateLimitWaitMs(model, refs, excludeKeys = tried, allKeys = allRefs) }
                if (rateWaitMs > 0L) {
                    lastError = "所有可用密钥已达到上游 RPM 上限，等待 ${(rateWaitMs + 999L) / 1000L}s 后重试"
                    delay(rateWaitMs)
                    continue
                }
                if (lastError == null) lastError = "暂无可调度的密钥（全部冷却 / 隔离 / 已被排除）"
                break
            }
            val attemptStart = nowMillis()
            var route: AttemptRoute? = null
            var firstMs: Long? = null
            var networkFailure = false
            var waitingForFirst = false
            try {
                val provider = config.providers.first { it.id == selected.providerId }
                val keyCfg = provider.keys.first { it.id == selected.keyId }
                tried.add(BucketKey(selected.providerId, selected.keyId, model))
                attempts++
                lastProvider = provider.name
                lastKeyLabel = selected.label
                route = routeForAttempt?.invoke(provider, model)
                val attemptTransport = route?.transport ?: transportFor(provider, model)
                val target = allowed.getValue(provider.id)
                val known = locked {
                    learnedRepairs[target]?.takeIf { it.expiresAt > attemptStart }?.fields.orEmpty()
                }
                val repairs = known.toMutableSet()
                val confirmed = mutableSetOf<WireRepair>()
                var firstByte = false
                var firstOnKey = true
                while (true) {
                    if (wireAttempts > 0 && batch?.claimRetry() == false) {
                        if (lastError == null) lastError = "已为其他 Auto 候选保留尝试次数"
                        break@candidates
                    }
                    val number = budget?.claimAttempt?.invoke() ?: if (wireAttempts < maxAttempts) wireAttempts + 1 else 0
                    if (number <= 0) {
                        lastError = "已达到本次请求的上游尝试上限"
                        break@candidates
                    }
                    if (wireAttempts > 0) locked {
                        scheduler.stats.totalRetries++
                        if (firstOnKey) scheduler.stats.totalFailovers++
                    }
                    firstOnKey = false
                    wireAttempts++
                    attemptId = "a$number"
                    val deliver: suspend (ChatDelta) -> Unit = { delta ->
                        try {
                            onDelta(delta.copy(attemptId = attemptId, actualModel = model))
                        } catch (_: java.io.IOException) {
                            throw CancellationException("client disconnected")
                        }
                    }
                    val useStream = streaming && WireRepair.STREAM !in repairs
                    val wireMessages = if (stripHistoricalImages ||
                        (shouldStripHistoryImages(messages) && isNimProvider(provider))
                    ) stripHistoryImages(messages) else messages
                    val built = protocols.buildChatRequest(
                        provider = provider,
                        key = keyCfg,
                        model = model,
                        messages = wireMessages,
                        stream = useStream,
                        systemPrompt = sys,
                        temperature = temperature,
                        tools = tools,
                        maxTokens = maxTokens,
                        reasoningEffort = upstreamEffort,
                        reasoningDirective = directive,
                    )
                    val signed = provider.protocol == ProtocolType.ANTHROPIC || provider.protocol == ProtocolType.GEMINI
                    val capture = if (signed && tools.isNotEmpty()) signedTurns.Capture(target) else null
                    val initial = if (signed) signedTurns.restore(target, wireMessages, built.body, nowMillis()) else built.body
                    val wire = controls.applyTo(initial, provider.protocol, tools.isNotEmpty())
                    val body = if (repairs.isEmpty()) wire else {
                        repairs.fold(Json.parseToJsonElement(wire).jsonObject) { obj, repair -> repair.apply(obj) }.toString()
                    }
                    val stream = ChatStream(provider.protocol)
                    response = stream
                    stopSequence = null
                    val stop = controls.stop.takeIf { it.isNotEmpty() }?.let(::StopMatcher)
                    var published = false
                    val appendDelta: suspend (ChatDelta) -> Unit = if (controls.constrained) ({ _ -> Unit }) else deliver
                    try {
                        withFirstOutputDeadline(firstOutputTimeoutMs) { received ->
                            val req = HttpRequest(url = built.url, method = "POST", headers = built.headers, body = body)
                            val accept: suspend (String) -> Unit = { rawLine ->
                                if (rawLines.size < MAX_RAW_RESPONSE_LINES) rawLines += rawLine
                                val deltas = protocols.parseStreamLine(provider.protocol, rawLine, stream.state)
                                capture?.observe(rawLine)
                                if (provider.protocol == ProtocolType.ANTHROPIC) stop?.observeClaude(rawLine)
                                for (d in deltas) {
                                    if (!firstByte && (d.content.isNotEmpty() || d.reasoning.isNotEmpty() ||
                                            d.toolCalls.any { it.name.isNotBlank() || it.arguments.isNotEmpty() })) {
                                        received()
                                        waitingForFirst = false
                                        firstByte = true
                                        firstMs = (nowMillis() - attemptStart).coerceAtLeast(1L)
                                        val ttfb = (nowMillis() - attemptStart) / 1000.0
                                        locked { scheduler.recordTtfb(selected.providerId, selected.keyId, model, ttfb) }
                                    }
                                    stream.append(stop?.filter(d) ?: d, appendDelta)
                                    if (stop?.found != null) throw StopMatcher.Reached()
                                }
                            }
                            locked { scheduler.recordDispatch(selected.providerId, selected.keyId, model) }
                            waitingForFirst = true
                            try {
                                if (attemptTransport is OkHttpTransport) {
                                    attemptTransport.responses(req, budget?.concurrency, whole = !useStream,
                                        singleJson = provider.protocol != ProtocolType.OLLAMA).collect(accept)
                                } else if (useStream) attemptTransport.stream(req).collect(accept) else {
                                    val result = attemptTransport.execute(req)
                                    if (!result.isSuccessful) throw HttpStatusException(result.code, result.body, result.headers)
                                    accept(result.body)
                                }
                            } catch (_: StopMatcher.Reached) {
                            }
                        }
                        val remaining = stop?.remainder().orEmpty()
                        if (remaining.isNotEmpty()) stream.append(ChatDelta(content = remaining), appendDelta)
                        stopSequence = stop?.found ?: stop?.reported
                        lateinit var terminal: ChatDelta
                        val calls = if (stop?.found != null) {
                            terminal = ChatDelta(finishReason = "stop", usage = stream.usage)
                            emptyList()
                        } else stream.complete { terminal = it }
                        if (controls.constrained) controls.checkOutput(calls, stream.content.toString(), tools)
                        if (stopSequence == null && calls.isEmpty() && stream.content.isBlank()) {
                            throw ProtocolException("上游未返回有效正文或工具调用")
                        }
                        committedTools = capture?.bind(calls, nowMillis()) ?: calls
                        if (controls.constrained && stream.delivered) {
                            published = true
                            deliver(ChatDelta(content = stream.content.toString(), reasoning = stream.reasoning.toString()))
                        }
                        deliver(terminal.copy(toolCalls = terminal.toolCalls.mapIndexed { index, part ->
                            part.copy(id = committedTools[index].id)
                        }))
                        break
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        waitingForFirst = false
                        if (controls.constrained && !published) {
                            response = null
                            committedTools = emptyList()
                            stopSequence = null
                        }
                        if (t is RejectedOutput || t is ProtocolException && stream.finish?.lowercase() in
                            setOf("length", "content_filter", "safety", "recitation", "refusal", "prohibited_content", "blocklist", "spii")) {
                            lastError = t.message
                            break@candidates
                        }
                        if (!firstByte && t is HttpStatusException && (t.code == 400 || t.code == 422)) {
                            val rejection = WireRepair.rejected(provider.protocol, body, t.responseBody, classifyError(t).message)
                            if (rejection != null && repairs.add(rejection.repair)) {
                                val repair = rejection.repair
                                if (rejection.remember) confirmed.add(repair)
                                locked {
                                    scheduler.addLog(nowMillis(), "WARN", model, selected.label, "按上游拒绝信息调整参数 ${repair.field}")
                                }
                                continue
                            }
                        }
                        throw t
                    }
                }
                val rt = (nowMillis() - attemptStart) / 1000.0
                locked {
                    if (confirmed.isNotEmpty()) {
                        val now = nowMillis()
                        learnedRepairs.entries.removeAll { it.value.expiresAt <= now }
                        val fields = learnedRepairs[target]?.fields.orEmpty() + confirmed
                        learnedRepairs[target] = LearnedRepairs(fields, now + scheduler.tuning.healthDecayMs)
                        if (learnedRepairs.size > 512) learnedRepairs.remove(learnedRepairs.keys.first())
                    }
                    scheduler.recordResponse(selected.providerId, selected.keyId, model, success = true,
                        rtSeconds = rt, statusCode = 200, countDispatch = false)
                    scheduler.addLog(
                        nowMillis(), "INFO", model, selected.label,
                        "对话成功 ${nowMillis() - started}ms（尝试 $attempts）",
                    )
                }
                success = true
                observation.success = target
                runCatching {
                    onAttemptSuccess?.invoke(model, requiredCapabilities(messages, tools))
                }
                break
            } catch (ce: CancellationException) {
                withContext(NonCancellable) {
                    locked {
                        if (waitingForFirst && batch?.timedOut == true) {
                            networkFailure = true
                            observation.deadlineFailure = allowed.getValue(selected.providerId)
                            scheduler.onFailure(selected, model, 0, "first_byte_timeout",
                                (nowMillis() - attemptStart) / 1000.0, countDispatch = false)
                        } else {
                            scheduler.addLog(
                                nowMillis(), "INFO", model, selected.label,
                                if (cancelNeutral) "竞速落败，已取消请求" else "用户停止生成",
                            )
                        }
                    }
                }
                throw ce
            } catch (t: Throwable) {
                val rt = (nowMillis() - attemptStart) / 1000.0
                val fail = classifyError(t)
                networkFailure = fail.statusCode in 500..599 || fail.statusCode == 408 ||
                    (fail.statusCode == 0 && fail.failureType in setOf("timeout", "ssl_error", "conn_error", "first_byte_timeout"))
                lastError = fail.message
                if (fail.failureType == "insufficient_quota") batch?.quotaError = fail.message
                else observation.failed(allowed.getValue(selected.providerId), fail.statusCode, fail.failureType)
                locked {
                    val cd = scheduler.onFailure(
                        selected, model, fail.statusCode, fail.failureType, rt, fail.retryAfter, countDispatch = false,
                    )
                    scheduler.addLog(
                        nowMillis(), "WARN", model, selected.label,
                        "上游失败（${fail.failureType}，冷却 ${cd}s）",
                    )
                    cd
                }
                runCatching { onAttemptFailure?.invoke(model, fail.message, fail.statusCode) }
                // 每次上游失败都立即落盘原始响应：连接级失败时上游没有任何响应行，
                // 此时记录错误与尝试情况，排查「上游到底返回了什么」才有据可查。
                runCatching {
                    val payload = if (rawLines.isEmpty()) {
                        listOf(
                            "# 无上游响应行（连接级失败）",
                            "# error=${fail.message}",
                            "# failureType=${fail.failureType}",
                            "# statusCode=${fail.statusCode}",
                            "# key=${selected.label}",
                        )
                    } else {
                        rawLines.toList()
                    }
                    onRawResponse?.invoke(request?.requestId.orEmpty(), model, payload)
                }
                if (!stripHistoricalImages && (fail.failureType == "timeout" || fail.statusCode == 0 || fail.statusCode >= 500)) {
                    val failureProvider = config.providers.firstOrNull { it.id == selected.providerId }
                    val isNim = failureProvider != null &&
                        (failureProvider.baseUrl.contains("nvidia", ignoreCase = true) ||
                            failureProvider.id.contains("nvidia", ignoreCase = true))
                    if (isNim) stripHistoricalImages = true
                }
                val isModelQuotaSkip = fail.failureType == "insufficient_quota" &&
                    config.providers.firstOrNull { it.id == selected.providerId }?.quotaSkipPerModel == true &&
                    response?.delivered != true
                if (isModelQuotaSkip) {
                    attempts = (attempts - 1).coerceAtLeast(0)
                    quotaSkips++
                    budget?.refundAttempt?.invoke()
                }
                if (!isModelQuotaSkip && (response?.delivered == true || fail.statusCode in setOf(400, 413, 422))) break
                if (batch?.hasFallback == true && (fail.statusCode >= 500 || fail.failureType == "timeout")) break
                // 非竞速的单模型请求遇到上游 5xx / 连接错误（不含首段超时，首段超时本身已耗时较久）：
                // 做短退避再换 Key/节点重试，避免像 503 content safety 这种瞬时错误 3 秒就把 4 次尝试打光。
                if (!isModelQuotaSkip && batch?.hasFallback != true && firstOutputTimeoutMs <= 0L &&
                    (fail.statusCode in 500..599 || (fail.statusCode == 0 && fail.failureType != "timeout"))
                ) {
                    val backoffMs = (attempts * 1_000L + kotlin.random.Random.nextLong(0, 700L)).coerceAtMost(4_000L)
                    kotlinx.coroutines.delay(backoffMs)
                }
            } finally {
                route?.finish?.invoke(if (success) firstMs else null, networkFailure)
                withContext(NonCancellable) {
                    runCatching { locked { scheduler.recordBucketInflightEnd(selected.providerId, selected.keyId, model) } }
                }
            }
        }

        ChatResult(
            success = success,
            content = response?.content?.toString().orEmpty(),
            reasoning = response?.reasoning?.toString().orEmpty(),
            finishReason = if (stopSequence != null) "stop" else response?.finish,
            stopSequence = stopSequence,
            usage = response?.usage,
            error = if (success) null else (lastError ?: "请求未完成"),
            model = model,
            providerName = lastProvider,
            keyLabel = lastKeyLabel,
            attempts = wireAttempts, requestId = request?.requestId.orEmpty(), attemptId = attemptId,
            elapsedMs = nowMillis() - started,
            toolCalls = if (success) committedTools else emptyList(),
        )
    }

    private class FirstOutputTimeout(ms: Long) : Exception("等待模型首段有效输出超过 ${ms / 1000} 秒")

    private fun isNimProvider(provider: ProviderConfig): Boolean =
        provider.baseUrl.contains("nvidia", ignoreCase = true) || provider.id.contains("nvidia", ignoreCase = true)

    /**
     * 当前轮用户消息没有图片、也没有提到图片/截图时，历史图片对回答没有帮助；
     * 而 NIM 上游图片安全筛查故障时带历史图片的请求会整体挂起，因此提前去掉历史图片。
     */
    private fun shouldStripHistoryImages(messages: List<ChatMessage>): Boolean {
        val lastUserIdx = messages.indexOfLast { it.role == Role.USER }
        if (lastUserIdx <= 0) return false
        val latest = messages[lastUserIdx]
        if (latest.attachments.any { it.imageBase64.isNotBlank() }) return false
        val text = latest.content.lowercase()
        val mentionsImage = listOf("图", "截图", "照片", "画面", "这张", "那张", "上图", "下图", "image", "picture", "screenshot", "photo")
            .any { text.contains(it) }
        if (mentionsImage) return false
        return messages.take(lastUserIdx).any { m -> m.attachments.any { it.imageBase64.isNotBlank() } }
    }

    /** 去掉最后一条用户消息之前所有消息里的图片，只保留当前轮附件；当前轮没有图片时等价于纯文本重试。 */
    private fun stripHistoryImages(messages: List<ChatMessage>): List<ChatMessage> {
        val lastUserIdx = messages.indexOfLast { it.role == Role.USER }
        if (lastUserIdx <= 0) return messages
        var changed = false
        val out = messages.mapIndexed { idx, m ->
            if (idx < lastUserIdx && m.attachments.any { it.imageBase64.isNotBlank() }) {
                changed = true
                val kept = m.attachments.filter { it.imageBase64.isBlank() }
                val note = "\n[历史图片已省略：上游图片安全筛查异常，避免整轮请求超时]"
                m.copy(content = (m.content + note).trim(), attachments = kept)
            } else m
        }
        return if (changed) out else messages
    }

    private suspend fun withFirstOutputDeadline(timeoutMs: Long, collect: suspend (() -> Unit) -> Unit) {
        if (timeoutMs <= 0) return collect {}
        coroutineScope {
            val deadline = launch(start = CoroutineStart.UNDISPATCHED) {
                delay(timeoutMs)
                throw FirstOutputTimeout(timeoutMs)
            }
            try {
                collect {
                    deadline.cancel()
                    ensureActive()
                }
            } finally {
                deadline.cancel()
            }
        }
    }

    private data class FailureInfo(
        val statusCode: Int,
        val failureType: String,
        val retryAfter: Int?,
        val message: String,
    )

    private fun retryAfterFromBody(body: String): Int? {
        val match = Regex("""retry(?:\s+(?:in|after))?\s+(\d+(?:\.\d+)?)\s*(?:s|sec|secs|seconds?)\b""", RegexOption.IGNORE_CASE)
            .find(body.take(4096)) ?: return null
        val seconds = match.groupValues[1].toDoubleOrNull() ?: return null
        return kotlin.math.ceil(seconds).toInt().coerceAtLeast(1)
    }

    private fun classifyError(t: Throwable): FailureInfo = when (t) {
        is HttpStatusException -> {
            val type = when {
                t.code in setOf(402, 403, 429) && exhaustedQuota(t.responseBody) -> "insufficient_quota"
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
                retryAfter = protocols.parseRetryAfter(t.headers)
                    ?: if (t.code == 429) retryAfterFromBody(t.responseBody) else null,
                message = if (type == "insufficient_quota") "HTTP ${t.code}：上游密钥额度不足，已暂时避开该密钥"
                    else protocols.extractErrorMessage(t.code, t.responseBody),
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

}

/**
 * 本次请求涉及的能力（tools / vision / video / audio）。
 * 用于：auto 候选能力准入闸、以及请求成功后复位对应能力的拒绝计数。
 */
fun requiredCapabilities(messages: List<ChatMessage>, tools: List<ToolSpec>): Set<String> {
    val out = mutableSetOf<String>()
    if (tools.isNotEmpty()) out.add("tools")
    for (m in messages) {
        if (m.role == Role.TOOL || m.toolCalls.isNotEmpty()) out.add("tools")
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