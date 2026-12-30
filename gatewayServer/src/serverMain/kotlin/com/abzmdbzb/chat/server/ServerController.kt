package com.abzmdbzb.chat.server

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.abzmdbzb.chat.core.catalog.ModelCatalog
import com.abzmdbzb.chat.core.engine.GatewayEngine
import com.abzmdbzb.chat.core.engine.ChatRequestContext
import com.abzmdbzb.chat.core.engine.UpstreamAttempts
import com.abzmdbzb.chat.core.engine.ChatResult
import com.abzmdbzb.chat.core.protocol.ChatDelta
import com.abzmdbzb.chat.core.protocol.linkToolResults
import com.abzmdbzb.chat.core.model.newId
import com.abzmdbzb.chat.core.model.AgentModelPolicy
import com.abzmdbzb.chat.core.model.generationFor
import com.abzmdbzb.chat.core.model.effectiveTemperature
import com.abzmdbzb.chat.core.engine.requiredCapabilities
import com.abzmdbzb.chat.core.scheduler.SurgeScheduler
import com.abzmdbzb.chat.core.chat.MessageTokens
import com.abzmdbzb.chat.core.chat.TokenBudget
import com.abzmdbzb.chat.core.chat.ContextBudget
import com.abzmdbzb.chat.core.protocol.ToolSpec
import com.abzmdbzb.chat.core.protocol.GenerationControls
import com.abzmdbzb.chat.core.remote.RemoteModelsResponse
import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.core.remote.RemoteHealth
import com.abzmdbzb.chat.core.tools.validateToolArguments
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.concurrent.atomic.AtomicInteger
import com.abzmdbzb.chat.core.model.AppSettings
import com.abzmdbzb.chat.core.model.GatewayConfig
import com.abzmdbzb.chat.core.model.UpstreamBackupCodec
import com.abzmdbzb.chat.core.model.UpstreamImportMode
import com.abzmdbzb.chat.core.model.UpstreamImportSummary
import com.abzmdbzb.chat.core.model.ProviderConfig
import com.abzmdbzb.chat.core.model.ProtocolType
import com.abzmdbzb.chat.core.model.ReasoningDirective
import com.abzmdbzb.chat.core.model.ReasoningResolver
import com.abzmdbzb.chat.core.remote.RemoteModelInfo
import com.abzmdbzb.chat.core.net.createHttpTransport
import com.abzmdbzb.chat.core.store.ConfigStore
import com.abzmdbzb.chat.core.store.nowMillis
import com.abzmdbzb.chat.core.store.writeAtomicTextFile
import com.abzmdbzb.chat.ui.ProviderEditorHost
import com.abzmdbzb.chat.ui.UpstreamConfigHost
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface

private const val INVALID_TOOL = "返回了未声明的工具或参数不合法，已拦截"

internal class ModelRequest(
    val messages: List<ChatMessage>,
    val systemPrompt: String,
    val temperature: Float?,
    val tools: List<ToolSpec>,
    val maxTokens: Int?,
    val reasoningEffort: String?,
    val reasoningBudget: Int?,
    val serviceDefaults: Boolean,
    val adaptiveThinking: Boolean,
    val controls: GenerationControls = GenerationControls(),
) {
    val capabilities = requiredCapabilities(messages, tools)

    /**
     * 输入是否装得下。
     *
     * 语义保持不变：总输入 token 不超过模型声明的输入上限，且不超过上下文窗口。
     * 计量口径由 [TokenBudget] 统一提供，客户端与网关看到同一组数字。
     */
    fun fits(record: ModelCapabilityRecord?): Boolean {
        val inputLimit = record?.maxInputTokens?.takeIf { it > 0 }
        val context = record?.contextLength?.takeIf { it > 0 }
        return (inputLimit == null || inputTokens <= inputLimit) && (context == null || inputTokens < context)
    }

    val inputTokens: Int by lazy {
        MessageTokens.estimateTokens(messages) +
            TokenBudget.textTokens(systemPromptChars + toolSchemaChars + formatChars)
    }

    /**
     * 超限说明：带上具体 token 数，便于客户端判断该降级多少。
     *
     * 文案含「超过模型上下文」等关键词，客户端 `ContextOverflowRecovery.isContextOverflow`
     * 能识别并自动降级重试。
     */
    fun overflowMessage(record: ModelCapabilityRecord?): String {
        val context = record?.contextLength?.takeIf { it > 0 } ?: 0
        return "输入内容超过模型上下文，未提交上游（估算 $inputTokens token" +
            (if (context > 0) "，窗口 $context token" else "") + "）"
    }

    /** 系统提示词字符数。 */
    val systemPromptChars: Int get() = systemPrompt.length

    /** 工具定义序列化后的字符数。 */
    val toolSchemaChars: Int get() =
        tools.sumOf { it.name.length + it.description.length + it.parameters.toString().length + TokenBudget.TOOL_OVERHEAD }

    /** 附加控制参数（response_format 等）的字符数。 */
    val formatChars: Int get() = controls.format?.toString()?.length ?: 0
}

@Serializable
data class ServerHttpSettings(
    val host: String = "0.0.0.0",
    val port: Int = 8787,
    val accessToken: String = "",
    // ---- 模型自动维护 ----
    val discoveryEnabled: Boolean = true,
    val discoveryIntervalSec: Int = 300,
    val probeEnabled: Boolean = true,
    val probeIntervalSec: Int = 21600,
    val probeMissThreshold: Int = 2,
    val probeConcurrency: Int = 3,
    val probeTimeoutSec: Int = 20,
    val docSyncEnabled: Boolean = true,
    val docSyncIntervalSec: Int = 21600,
    // ---- 通知 ----
    val notifyNewModel: Boolean = true,
    val notifyRemovedModel: Boolean = true,
    val notifyRecoveredModel: Boolean = true,
    val notifyEmail: String = "",
    val smtpHost: String = "",
    val smtpPort: Int = 587,
    val smtpUser: String = "",
    val smtpPassword: String = "",
    val smtpFrom: String = "",
    /** starttls / ssl / none */
    val smtpSecurity: String = "starttls",
    // ---- Auto 智能路由 ----
    val autoRouteEnabled: Boolean = true,
    val autoRaceCandidates: Int = 3,
    val autoRaceTimeoutSec: Int = 70,
    val maxConcurrentChats: Int = 4,
    val maxRequestBytes: Int = 8 * 1024 * 1024,
    val maxUpstreamAttempts: Int = 6,
    val requestTimeoutSec: Int = 240,
    /** 单次上游等待首段有效输出的超时（秒），0 表示回退默认 30 秒；慢推理上游可调高。 */
    val firstOutputTimeoutSec: Int = 40,
)

private val serverJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    prettyPrint = true
}

/**
 * Ubuntu arm64 网关服务端控制器：本地负责渠道 / 密钥池 / 调度 / 日志，
 * 同时通过 [GatewayHttpServer] 向 Windows / Android 客户端提供远程对话 API。
 */
class ServerController(
    val dataDir: String = resolveDataDir(),
    autoStart: Boolean = true,
    videoSubmitTimeoutMs: Long = 5 * 60 * 1000L,
    videoRetryDelayMs: Long = 4_000L,
    headless: Boolean = false,
) : ProviderEditorHost, UpstreamConfigHost {
    private val autoStartEnabled: Boolean = autoStart
    override val catalog: ModelCatalog = ModelCatalog(dataDir)
    val proxyManager = MihomoProxyManager(dataDir)
    val proxyOptimizer = ModelProxyOptimizer(dataDir, proxyManager, configProvider = { config })
    val amdUsage: AmdUsageService = AmdUsageService(dataDir, configProvider = { config })
    override val engine: GatewayEngine = GatewayEngine(
        createHttpTransport(),
        scheduler = SurgeScheduler(
            upstreamRpmLimit = { providerId, keyId -> upstreamRpmLimitFor(providerId, keyId) },
            upstreamBlockedUntil = { providerId, keyId -> upstreamBlockedUntilFor(providerId, keyId) },
        ),
        modelTransportResolver = { p, m -> proxyOptimizer.transportForModel(p, m) },
    )
    val embedding: EmbeddingService = EmbeddingService(engine)
    val media: MediaGenerationService = MediaGenerationService(this, dataDir, videoSubmitTimeoutMs, videoRetryDelayMs)
    private val configStore = ConfigStore(dataDir)
    val legacy: LegacyBridge = LegacyBridge()

    override var config by mutableStateOf(loadConfig())
        private set

    /** providerId|keyId → 上游逐 Key RPM 硬上限；-1 表示按时读取 AMD `/usage` 动态值。 */
    @Volatile private var upstreamPolicies: Map<String, Int> = emptyMap()

    var serverSettings by mutableStateOf(readServerSettings(dataDir, headless))
        private set
    var serverRunning by mutableStateOf(false)
        private set
    var serverError by mutableStateOf<String?>(null)
        private set
    var ticker by mutableStateOf(0)
        private set
    var notice by mutableStateOf<String?>(null)
    val startedAt: Long = nowMillis()

    val automation: GatewayAutomation by lazy { GatewayAutomation(this) }
    val autoRouter: GatewayAutoRouter by lazy { GatewayAutoRouter(this) }

    private var httpServer: GatewayHttpServer? = null
    internal val diagnostics = GatewayDiagnostics(dataDir)

    private fun loadConfig(): GatewayConfig {
        val loaded = configStore.load()
        // 服务端只使用网关相关设置；清理客户端侧遗留字段不影响旧配置读取
        return loaded
    }

    init {
        rebuildUpstreamPolicies(config)
        // 引擎失败回调 → 能力自学习（仅在服务端装配）
        engine.routeForAttempt = proxyOptimizer::routeForAttempt
        engine.onAttemptFailure = { model, errorText, statusCode ->
            automation.onUpstreamError(model, errorText, statusCode)
            proxyOptimizer.handleModelFailure(model, errorText, statusCode)
        }
        // 引擎成功回调 → 对应能力拒绝计数清零 + 撤销自学习限制
        engine.onAttemptSuccess = { model, usedKinds ->
            automation.onUpstreamSuccess(model, usedKinds)
        }
        // 引擎失败回调 → 把上游原始响应落盘，排查「上游到底返回了什么」用
        engine.onRawResponse = { requestId, model, lines ->
            diagnostics.saveRawResponse(requestId, model, lines)
        }
        if (autoStart) {
            startServerInternal()
            proxyOptimizer.start()
            amdUsage.start()
        }
    }

    override fun tick() {
        ticker++
    }

    override fun exportUpstreamBackup(): String = UpstreamBackupCodec.encode(config, nowMillis())

    override fun importUpstreamBackup(text: String, mode: UpstreamImportMode): Result<UpstreamImportSummary> {
        val backup = UpstreamBackupCodec.decode(text).getOrElse { return Result.failure(it) }
        return try {
            val result = UpstreamBackupCodec.apply(config, backup, mode)
            updateConfig(result.config)
            result.summary.providerIds.forEach { catalog.clearProvider(it) }
            val validModels = result.config.providers.filter { it.enabled }.flatMap { it.models }.distinct()
            if (config.defaultModel !in validModels) {
                updateConfig(config.copy(defaultModel = validModels.firstOrNull() ?: ""))
            }
            val s = result.summary
            notice = when (mode) {
                UpstreamImportMode.MERGE -> "已合并导入 ${s.total} 个上游（新增 ${s.added}，更新 ${s.updated}），共 ${s.keyCount} 个密钥"
                UpstreamImportMode.REPLACE -> "已覆盖导入 ${s.total} 个上游，共 ${s.keyCount} 个密钥"
            }
            tick()
            Result.success(s)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** 从旧网关 PostgreSQL 导入上游密钥与活跃模型（覆盖同名 legacy-* 上游，保留用户自定义上游）。 */
    fun syncLegacyProviders(): Result<LegacyImportResult> {
        val result = legacy.importProviders().getOrElse { e ->
            notice = "同步旧网关失败：${e.message ?: e::class.simpleName}"
            return Result.failure(e)
        }
        val legacyIds = result.providers.map { it.id }.toSet()
        val kept = config.providers.filterNot { it.id in legacyIds }
        val merged = result.providers + kept
        val validModels = merged.filter { it.enabled }.flatMap { it.models }.distinct()
        val defaultModel = if (config.defaultModel in validModels) {
            config.defaultModel
        } else {
            result.defaultModel.ifBlank { validModels.firstOrNull().orEmpty() }
        }
        updateConfig(config.copy(providers = merged, defaultModel = defaultModel))
        result.providers.forEach { catalog.clearProvider(it.id) }
        notice = result.message
        tick()
        return Result.success(result)
    }

    @Synchronized
    fun updateConfig(newConfig: GatewayConfig) {
        config = newConfig
        rebuildUpstreamPolicies(newConfig)
        runCatching { configStore.save(newConfig) }
        ticker++
    }

    /** 按上游当前免费策略构建逐 Key 限速表，配置变化时重建，避免调度热路径反复遍历 900+ Key。 */
    private fun rebuildUpstreamPolicies(cfg: GatewayConfig) {
        val out = HashMap<String, Int>()
        for (p in cfg.providers) {
            if (!p.enabled) continue
            val channel = LegacyBridge.officialChannel(p) ?: continue
            for (k in p.keys) {
                if (!k.enabled || k.apiKey.isBlank()) continue
                val limit = when (channel) {
                    // NIM：约 40 RPM/Key，跨模型共享；保留 2 RPM 安全余量
                    "nvidia" -> (k.switchThreshold.takeIf { it > 0 } ?: 38).coerceAtMost(40)
                    // Agnes：免费档 RPM 动态调整，以控制台/现有保守阈值 8 RPM 为准，跨模型共享
                    "agnes" -> k.switchThreshold.takeIf { it > 0 } ?: 8
                    // AMD：由 `/usage` 的 rpm_limit 动态决定，缺失时按基础档 4 RPM 保底
                    "amd" -> -1
                    else -> 0
                }
                if (limit != 0) out["${p.id}|${k.id}"] = limit
            }
        }
        upstreamPolicies = out
    }

    private fun upstreamRpmLimitFor(providerId: String, keyId: String): Int? {
        val limit = upstreamPolicies["$providerId|$keyId"] ?: return null
        return if (limit < 0) amdUsage.rpmLimitFor(providerId, keyId) ?: 4 else limit
    }

    private fun upstreamBlockedUntilFor(providerId: String, keyId: String): Long =
        if (upstreamPolicies["$providerId|$keyId"] == -1) amdUsage.blockedUntilFor(providerId, keyId) else 0L

    fun updateSettings(settings: AppSettings) {
        updateConfig(config.copy(settings = settings))
    }

    fun saveProvider(provider: ProviderConfig) {
        val list = config.providers.toMutableList()
        val idx = list.indexOfFirst { it.id == provider.id }
        if (idx >= 0) list[idx] = provider else list.add(provider)
        updateConfig(config.copy(providers = list))
    }

    fun deleteProvider(id: String) {
        updateConfig(config.copy(providers = config.providers.filterNot { it.id == id }))
        catalog.clearProvider(id)
    }

    internal fun canonicalModel(model: String): String {
        val id = model.trim()
        if (id.isEmpty() || id == AUTO_MODEL_ID) return id
        val target = automation.aliasTarget(id) ?: return id
        val owner = config.providers.singleOrNull { it.enabled && id in it.models } ?: return id
        return target.takeIf { it in owner.models } ?: id
    }

    fun availableModels(): List<Pair<String, String>> {
        val result = ArrayList<Pair<String, String>>()
        for (p in config.providers.filter { it.enabled }) {
            for (m in engine.providerModels(p, catalog)) {
                if (!LegacyBridge.isChatModel(m) || automation.isConfirmedDropped(m) || canonicalModel(m) != m) continue
                if (result.none { it.first == m }) result.add(m to p.name)
            }
        }
        if (result.isNotEmpty() && serverSettings.autoRouteEnabled) {
            result.add(0, AUTO_MODEL_ID to "Auto 智能路由")
        }
        return result
    }

    /**
     * 统一对话入口：`auto` 走 Auto 智能路由（竞速 + 兜底）；普通模型走引擎，
     * 当指定模型完全失败且 auto_route.json 开启指定模型兜底时，无感切换到兜底候选。
     */
    suspend fun chat(
        model: String,
        messages: List<com.abzmdbzb.chat.model.ChatMessage>,
        systemPrompt: String = "",
        temperature: Float? = null,
        tools: List<com.abzmdbzb.chat.core.protocol.ToolSpec> = emptyList(),
        maxTokens: Int? = null,
        reasoningEffort: String? = null,
        reasoningBudget: Int? = null,
        requestId: String = newId("req"),
        runId: String = "",
        stepId: String = "",
        preferredModel: String = "",
        queueMs: Long = 0,
        serviceDefaults: Boolean = true,
        adaptiveThinking: Boolean = false,
        controls: GenerationControls = GenerationControls(),
        onDelta: suspend (ChatDelta) -> Unit = {},
    ): ChatResult {
        val start = nowMillis()
        val count = AtomicInteger()
        val limit = serverSettings.maxUpstreamAttempts.coerceIn(1, 16)
        val context = ChatRequestContext(requestId, runId, stepId, canonicalModel(preferredModel))
        val width = if (serverSettings.autoRouteEnabled) minOf(limit, serverSettings.autoRaceCandidates.coerceIn(1, 6)) else 1
        val attempts = UpstreamAttempts(
            firstOutputTimeoutMs = serverSettings.firstOutputTimeoutSec.takeIf { it > 0 }?.times(1000L)?.coerceIn(5_000L, 300_000L) ?: 30_000L,
            remainingAttempts = { (limit - count.get()).coerceAtLeast(0) },
            concurrency = serverSettings.maxConcurrentChats.coerceIn(1, 16) * width,
            refundAttempt = { count.updateAndGet { c -> if (c > 0) c - 1 else 0 } },
        ) {
            val attempt = count.incrementAndGet()
            if (attempt <= limit) attempt else 0
        }
        val text = StringBuilder()
        val thinking = StringBuilder()
        var firstMs: Long? = null
        var lastMs = 0L
        var selected = model
        var selectedAttempt = ""
        var state = "error"
        var toolStatus = ""
        /** 失败原因，写入诊断日志，便于排查「连接中断 / 502」时看到上游真实错误。 */
        var failureReason: String? = null
        try {
            val response = withTimeoutOrNull(serverSettings.requestTimeoutSec.coerceIn(1, 900) * 1000L) {
                withContext(context + attempts) {
                    val linked = try {
                        linkToolResults(messages)
                    } catch (e: IllegalArgumentException) {
                        return@withContext ChatResult(false, model = model, error = e.message)
                    }
                    val request = ModelRequest(linked, systemPrompt.ifBlank { config.settings.systemPrompt }, temperature,
                        if (controls.choice == "none") emptyList() else tools, maxTokens, reasoningEffort,
                        reasoningBudget, serviceDefaults, adaptiveThinking, controls)
                    routeChat(canonicalModel(model), request) { d ->
                        selected = d.actualModel.ifEmpty { selected }
                        selectedAttempt = d.attemptId
                        lastMs = nowMillis() - start
                        if (firstMs == null && (d.content.isNotEmpty() || d.reasoning.isNotEmpty() || d.toolCalls.isNotEmpty())) firstMs = lastMs
                        text.append(d.content)
                        thinking.append(d.reasoning)
                        if (d.toolCalls.isEmpty()) onDelta(d)
                    }
                }
            }
            val raw = response ?: ChatResult(
                false, text.toString(), thinking.toString(), error = "网关请求超过总时限", model = selected,
                requestId = requestId, attemptId = selectedAttempt,
            )
            selected = raw.model.ifEmpty { selected }
            selectedAttempt = raw.attemptId.ifEmpty { selectedAttempt }
            val valid = raw.toolCalls.all { call -> validTool(tools, call.name, call.arguments) }
            if (raw.toolCalls.isNotEmpty()) toolStatus = if (valid) "valid" else "invalid"
            if (!raw.success && raw.error?.contains(INVALID_TOOL) == true) toolStatus = "invalid"
            val result = when {
                !valid -> raw.copy(success = false, error = INVALID_TOOL, toolCalls = emptyList())
                !raw.success -> raw.copy(toolCalls = emptyList())
                else -> raw
            }
            if (result.success && result.toolCalls.isNotEmpty()) {
                onDelta(ChatDelta(finishReason = "tool_calls", usage = result.usage, attemptId = selectedAttempt,
                    actualModel = selected, toolCalls = result.toolCalls.mapIndexed { index, call ->
                        com.abzmdbzb.chat.core.protocol.ToolCallDelta(index, call.id, call.name, call.arguments)
                    }))
            }
            state = when {
                response == null -> "timeout"
                result.success -> "ok"
                text.isNotEmpty() || thinking.isNotEmpty() -> "interrupted"
                else -> "failed"
            }
            if (!result.success) failureReason = result.error ?: state
            return result.copy(
                requestId = requestId, attempts = minOf(count.get(), limit), elapsedMs = nowMillis() - start,
                attemptId = selectedAttempt, model = selected,
            )
        } catch (e: CancellationException) {
            state = if (e.message == "client disconnected") "disconnected" else "cancelled"
            throw e
        } catch (t: Throwable) {
            failureReason = t.message ?: t::class.simpleName
            throw t
        } finally {
            diagnostics.record(context, selected, selectedAttempt, state, toolStatus, minOf(count.get(), limit),
                queueMs, firstMs, lastMs, nowMillis() - start, error = failureReason)
        }
    }

    private fun validTool(tools: List<ToolSpec>, name: String, arguments: String): Boolean {
        val spec = tools.firstOrNull { it.name == name } ?: return false
        val args = runCatching { Json.parseToJsonElement(arguments) as? JsonObject }.getOrNull() ?: return false
        return validateToolArguments(args, spec.parameters) == null
    }

    internal fun controlsError(
        model: String,
        controls: GenerationControls,
        record: ModelCapabilityRecord? = automation.modelRecord(model),
        cfg: GatewayConfig = config,
    ): String? {
        if (!controls.requested) return null
        if (controls.topP != null && record?.topP == false) return "top_p 不受模型 $model 支持"
        if (controls.forced && (record?.toolChoice == false || record?.capability("tools", nowMillis()) == false)) {
            return "tool_choice 要求强制工具调用，模型 $model 不支持"
        }
        if (controls.format != null) {
            val supported = if (controls.schema == null) record?.jsonOutput else record?.structuredOutputs
            if (supported == false) return "response_format 指定的格式不受模型 $model 支持"
        }
        val declared = cfg.providers.filter { p -> p.enabled && p.models.any { it.trim() == model } }
        val providers = declared.ifEmpty { cfg.providers.filter { it.enabled && it.id == record?.providerId } }
        val errors = providers.map { controls.protocolError(it.protocol) }
        return if (errors.all { it != null }) errors.firstOrNull() else null
    }

    internal fun incompatibleRequest(model: String, controls: GenerationControls): String? {
        if (!controls.requested) return null
        if (model != AUTO_MODEL_ID) return controlsError(model, controls)
        val plan = autoRouter.loadPlan()
        val errors = (plan.main + plan.fallback).map { controlsError(it, controls) }
        if (errors.isEmpty() || errors.any { it == null }) return null
        return "Auto 没有满足请求参数的候选模型，" + errors.distinct().take(3).joinToString("，")
    }

    internal suspend fun executeModel(
        config: GatewayConfig,
        model: String,
        request: ModelRequest,
        racing: Boolean = false,
        onDelta: suspend (ChatDelta) -> Unit,
    ): ChatResult {
        val meta = automation.modelRecord(model)
        controlsError(model, request.controls, meta, config)?.let { return ChatResult(false, model = model, error = it) }
        val controls = request.controls.copy(
            choice = request.controls.choice?.takeUnless { it == "auto" && meta?.toolChoice == false },
            parallelSupported = meta?.parallelTools, stopSupported = meta?.stopSequences,
        )
        val now = nowMillis()
        val denied = request.capabilities.firstOrNull { meta?.capability(it, now) == false }
        if (denied != null) {
            val capability = when (denied) {
                "tools" -> "工具调用"
                "vision" -> "图片理解"
                else -> denied
            }
            return ChatResult(false, model = model, error = "模型 $model 不支持$capability，请更换模型")
        }
        val settings = config.settings
        val alias = meta?.aliases?.singleOrNull { it in settings.modelParams && canonicalModel(it) == model }
        val base = settings.modelParams[model] ?: settings.generationFor(alias ?: model)
        val params = base.copy(
            reasoningEffort = request.reasoningEffort?.takeIf { it.isNotBlank() } ?: base.reasoningEffort,
            reasoningBudget = request.reasoningBudget ?: base.reasoningBudget,
            temperature = request.temperature ?: base.temperature,
        )
        val spec = meta?.reasoningSpec
        val generation = if (request.serviceDefaults && request.tools.isNotEmpty()) {
            AgentModelPolicy.resolve(params, spec)
        } else params
        val protocol = config.providers.firstOrNull { it.enabled && it.id == meta?.providerId }?.protocol
            ?: config.providers.singleOrNull { it.enabled && model in it.models }?.protocol
        val off = ReasoningResolver.isOff(generation.reasoningEffort)
        val nativeBudget = protocol == ProtocolType.GEMINI ||
            (protocol == ProtocolType.ANTHROPIC && spec?.adaptive == null)
        val budget = generation.reasoningBudget?.takeIf {
            !off && it > 0 && (nativeBudget || spec != null && (spec.budgetField.isNotBlank() || spec.budgetMax > 0))
        }
        val resolved = ReasoningResolver.resolve(spec, generation.reasoningEffort, budget)?.takeIf {
            it.effort == null || spec == null || it.effort in spec.tiers
        }
        val adaptive = protocol == ProtocolType.ANTHROPIC && spec?.supported != false && spec?.adaptive != false &&
            !off && budget == null && (request.adaptiveThinking || (spec?.adaptive == true && resolved != null))
        val directive = when {
            adaptive -> (resolved ?: ReasoningDirective()).copy(adaptive = true)
            protocol == ProtocolType.ANTHROPIC && controls.forced && !off -> null
            else -> resolved
        }
        val temperature = if (request.serviceDefaults) generation.effectiveTemperature() else request.temperature
        val maximum = meta?.maxOutputTokens?.takeIf { it > 0 }
        val desired = request.maxTokens?.takeIf { it > 0 } ?: if (request.serviceDefaults) {
            generation.maxTokens.takeIf { it > 0 } ?: maximum?.takeUnless { it == meta?.contextLength }
        } else null
        val room = meta?.contextLength?.takeIf { it > 0 }?.let { it - request.inputTokens }
        if (!request.fits(meta)) return ChatResult(false, model = model, error = request.overflowMessage(meta))
        // 输出上限：沿用原有语义——只有明确给出 desired 时才发送 max_tokens，
        // 并同时受「模型声明上限」与「上下文剩余空间」约束（口径与客户端一致）。
        val maxTokens = desired?.coerceAtMost(maximum ?: Int.MAX_VALUE)?.coerceAtMost(room ?: Int.MAX_VALUE)
        val checked: suspend (ChatDelta) -> Unit = { delta ->
            if (delta.toolCalls.isNotEmpty()) {
                val valid = delta.toolCalls.all { validTool(request.tools, it.name, it.arguments) }
                diagnostics.recordTools(model, valid)
                if (!valid) throw com.abzmdbzb.chat.core.protocol.RejectedOutput(INVALID_TOOL)
            }
            onDelta(delta)
        }
        return if (racing) engine.chatCancelNeutral(
            config, model, request.messages, request.systemPrompt, temperature, request.tools, maxTokens, directive, meta?.streaming != false, controls, checked,
        ) else engine.chatWithDirective(
            config, model, request.messages, request.systemPrompt, temperature, request.tools, maxTokens, directive, meta?.streaming != false, controls, checked,
        )
    }

    private suspend fun routeChat(
        model: String,
        request: ModelRequest,
        onDelta: suspend (ChatDelta) -> Unit,
    ): ChatResult {
        val cfg = config
        if (model == AUTO_MODEL_ID) {
            if (!serverSettings.autoRouteEnabled) {
                return com.abzmdbzb.chat.core.engine.ChatResult(
                    success = false, error = "Auto 路由未启用，请在「服务设置」中开启", model = model,
                )
            }
            return autoRouter.chatAuto(cfg, request, onDelta)
        }
        val result = executeModel(cfg, model, request, onDelta = onDelta)
        if (!result.success && result.content.isEmpty() && result.reasoning.isEmpty() && serverSettings.autoRouteEnabled) {
            if (autoRouter.loadPlan(cfg).specifiedFallback) {
                val fallbackResult = try {
                    autoRouter.chatSpecifiedFallback(cfg, model, request, onDelta)
                } catch (ce: kotlinx.coroutines.CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    null
                }
                if (fallbackResult != null && (fallbackResult.success || fallbackResult.content.isNotEmpty() || fallbackResult.reasoning.isNotEmpty())) return fallbackResult
            }
        }
        return result
    }

    suspend fun runAutomationTask(task: String): String = when (task.trim().lowercase()) {
        "discovery", "discover" -> automation.runDiscoveryNow().summary()
        "probe" -> automation.runProbeNow().summary()
        "docs" -> automation.runDocSyncNow()
        "full" -> {
            val d = automation.runDiscoveryNow()
            val p = automation.runProbeNow()
            "${d.summary()}；${p.summary()}"
        }
        else -> "未知任务：$task（可选 discovery / probe / docs / full）"
    }

    fun remoteModels(): List<RemoteModelInfo> {
        val now = nowMillis()
        return availableModels().filter { it.first != AUTO_MODEL_ID }
            .map { (id, provider) ->
                val rec = automation.modelRecord(id)
                val omni = id == "nvidia/nemotron-3-nano-omni-30b-a3b-reasoning"
                val compatible = config.providers.firstOrNull { it.id == rec?.providerId }?.protocol == ProtocolType.OPENAI
                RemoteModelInfo(
                    id = id,
                    provider = provider,
                    contextLength = rec?.contextLength,
                    maxOutputTokens = rec?.maxOutputTokens,
                    maxInputTokens = rec?.maxInputTokens,
                    reasoning = rec?.reasoningSpec,
                    tools = rec?.capability("tools", now),
                    vision = rec?.capability("vision", now),
                    nativeVideo = compatible && (rec?.capability("video", now) ?: omni),
                    nativeAudio = compatible && (rec?.capability("audio", now) ?: omni),
                    aliases = rec?.aliases.orEmpty(),
                )
            }
    }

    fun modelCatalog(): RemoteModelsResponse {
        val remote = remoteModels()
        val models = if (serverSettings.autoRouteEnabled && remote.isNotEmpty()) {
            val plan = autoRouter.loadPlan()
            val candidates = (plan.main + plan.fallback).toSet()
            val pool = remote.filter { it.id in candidates }
            fun support(field: (RemoteModelInfo) -> Boolean?): Boolean? = when {
                pool.any { field(it) == true } -> true
                pool.isNotEmpty() && pool.all { field(it) == false } -> false
                else -> null
            }
            listOf(RemoteModelInfo(AUTO_MODEL_ID, "Auto 智能路由", tools = support { it.tools }, vision = support { it.vision })) + remote
        } else remote
        val default = canonicalModel(config.defaultModel).takeIf { id -> models.any { it.id == id } } ?: models.firstOrNull()?.id.orEmpty()
        return RemoteModelsResponse(models, default, serviceDefaults = true, readOnlyEmbeddingCatalog = true)
    }

    /** 当前可用模型的上游别名表：规范模型 ID -> 别名列表。 */
    fun modelAliases(): Map<String, List<String>> {
        val result = LinkedHashMap<String, List<String>>()
        for ((id, _) in availableModels()) {
            val list = automation.modelRecord(id)?.aliases.orEmpty().filter { it.isNotBlank() && it != id }
            if (list.isNotEmpty()) result[id] = list.distinct()
        }
        return result
    }

    /** 本机局域网 IPv4 列表（用于在界面上提示客户端该填什么地址）。 */
    fun lanAddresses(): List<String> {
        val result = ArrayList<String>()
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            for (nif in interfaces) {
                if (!nif.isUp || nif.isLoopback) continue
                for (addr in nif.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (ip.startsWith("169.254.")) continue
                        result.add(ip)
                    }
                }
            }
        }
        return result.distinct().ifEmpty { listOf("127.0.0.1") }
    }

    fun updateServerSettings(host: String, port: Int, accessToken: String): Boolean {
        return updateServerSettings(
            serverSettings.copy(
                host = host.trim().ifBlank { "0.0.0.0" },
                port = port.coerceIn(1024, 65535),
                accessToken = accessToken.trim(),
            )
        )
    }

    fun updateServerSettings(next: ServerHttpSettings): Boolean {
        val cleaned = next.copy(
            host = next.host.trim().ifBlank { "0.0.0.0" },
            port = next.port.coerceIn(1024, 65535),
            accessToken = next.accessToken.trim(),
            discoveryIntervalSec = next.discoveryIntervalSec.coerceIn(30, 86_400),
            probeIntervalSec = next.probeIntervalSec.coerceIn(60, 604_800),
            probeMissThreshold = next.probeMissThreshold.coerceIn(1, 10),
            probeConcurrency = next.probeConcurrency.coerceIn(1, 8),
            probeTimeoutSec = next.probeTimeoutSec.coerceIn(5, 60),
            smtpPort = next.smtpPort.coerceIn(1, 65535),
            smtpSecurity = next.smtpSecurity.trim().lowercase().let { if (it in setOf("starttls", "ssl", "none")) it else "starttls" },
            autoRaceCandidates = next.autoRaceCandidates.coerceIn(1, 6),
            autoRaceTimeoutSec = next.autoRaceTimeoutSec.coerceIn(5, 180),
            maxConcurrentChats = next.maxConcurrentChats.coerceIn(1, 16),
            maxRequestBytes = next.maxRequestBytes.coerceIn(1024, 32 * 1024 * 1024),
            maxUpstreamAttempts = next.maxUpstreamAttempts.coerceIn(1, 16),
            requestTimeoutSec = next.requestTimeoutSec.coerceIn(1, 900),
            firstOutputTimeoutSec = next.firstOutputTimeoutSec.coerceIn(5, 300),
            notifyEmail = next.notifyEmail.trim(),
            smtpHost = next.smtpHost.trim(),
            smtpUser = next.smtpUser.trim(),
            smtpFrom = next.smtpFrom.trim(),
        )
        val restart = cleaned.host != serverSettings.host ||
            cleaned.port != serverSettings.port ||
            cleaned.accessToken != serverSettings.accessToken ||
            cleaned.maxConcurrentChats != serverSettings.maxConcurrentChats ||
            cleaned.maxRequestBytes != serverSettings.maxRequestBytes
        try {
            writeAtomicTextFile("$dataDir/server_config.json", serverJson.encodeToString(ServerHttpSettings.serializer(), cleaned))
        } catch (_: Exception) {
            notice = "服务配置保存失败，保留原配置。请检查数据目录权限和剩余空间。"
            return false
        }
        serverSettings = cleaned
        if (restart) {
            stopServerInternal()
            startServerInternal()
        }
        if (autoStartEnabled) automation.onSettingsChanged()
        tick()
        return true
    }

    private fun startServerInternal() {
        stopServerInternal()
        val s = serverSettings
        try {
            val srv = GatewayHttpServer(this, s)
            srv.start()
            httpServer = srv
            serverRunning = true
            serverError = null
            if (autoStartEnabled) automation.start()
        } catch (t: Throwable) {
            serverRunning = false
            serverError = t.message ?: t::class.simpleName ?: "端口监听失败"
        }
    }

    private fun stopServerInternal() {
        runCatching { httpServer?.stop() }
        httpServer = null
        serverRunning = false
    }

    fun shutdown() {
        runCatching { amdUsage.stop() }
        runCatching { proxyOptimizer.stop() }
        runCatching { proxyManager.stop() }
        runCatching { if (autoStartEnabled) automation.stop() }
        runCatching { media.shutdown() }
        stopServerInternal()
    }

    companion object {
        internal fun readServerSettings(dataDir: String, headless: Boolean = false): ServerHttpSettings {
            val file = File(dataDir, "server_config.json")
            if (java.nio.file.Files.notExists(file.toPath())) {
                return if (headless) ServerHttpSettings(host = "127.0.0.1") else ServerHttpSettings()
            }
            return try {
                serverJson.decodeFromString<ServerHttpSettings>(file.readText()).also {
                    require(it.host.isNotBlank() && it.port in 1..65535)
                }
            } catch (_: Exception) {
                throw IllegalStateException("无法读取 server_config.json，请检查文件内容、权限和监听地址")
            }
        }

        fun resolveDataDir(): String {
            System.getProperty("abzmdbzb.server.dataDir")?.takeIf { it.isNotBlank() }?.let { return it }
            return File(System.getProperty("user.home"), ".abzmdbzb-gateway").absolutePath
        }
    }
}

internal class GatewayDiagnostics(dataDir: String) {
    private data class Sample(val time: Long, val model: String, val state: String, val tool: String, val first: Long?)
    private val recent = ArrayDeque<Sample>()
    private val toolAttempts = ArrayDeque<Sample>()
    private val log = File(dataDir, "requests.log")

    /** 原始上游响应落盘目录：排查「上游到底返回了什么」时直接看文件。 */
    private val responseDir = File(dataDir, "responses")

    private fun prune(now: Long) {
        while (recent.isNotEmpty() && (recent.size > 256 || now - recent.first().time > 300_000L)) recent.removeFirst()
    }

    /**
     * 落盘一次请求的原始上游响应行。
     *
     * 只在失败时调用：成功请求的原始响应没有必要留，避免磁盘膨胀。
     * 每个请求一个文件，按请求 ID 命名，保留 [MAX_RESPONSE_FILES] 个、每个最大
     * [MAX_RESPONSE_BYTES]，并清理过期文件。
     */
    @Synchronized
    fun saveRawResponse(requestId: String, model: String, lines: List<String>) {
        if (lines.isEmpty()) return
        runCatching {
            if (!responseDir.isDirectory && !responseDir.mkdirs()) return
            val safeId = requestId.replace(Regex("[^A-Za-z0-9_-]"), "_").take(64).ifBlank { "unknown" }
            val stamp = nowMillis()
            val file = File(responseDir, "$safeId-$stamp.ndjson")
            val head = buildString {
                append("# requestId=").append(requestId).append('\n')
                append("# model=").append(model).append('\n')
                append("# at=").append(stamp).append('\n')
                append("# lines=").append(lines.size).append('\n')
            }
            var bytes = head.toByteArray(Charsets.UTF_8).size
            val sb = StringBuilder(head)
            for (line in lines) {
                val chunk = line + "\n"
                val size = chunk.toByteArray(Charsets.UTF_8).size
                if (bytes + size > MAX_RESPONSE_BYTES) {
                    sb.append("# …已截断，后续内容未保存\n")
                    break
                }
                bytes += size
                sb.append(chunk)
            }
            file.writeText(sb.toString(), Charsets.UTF_8)
            file.setReadable(false, false)
            file.setReadable(true, true)
            pruneResponses()
        }
    }

    /** 清理过期与超量的原始响应文件。 */
    private fun pruneResponses() {
        val files = runCatching { responseDir.listFiles { f -> f.isFile && f.name.endsWith(".ndjson") } }
            .getOrNull()?.sortedBy { it.lastModified() } ?: return
        val keep = files.takeLast(MAX_RESPONSE_FILES)
        files.dropLast(keep.size).forEach { runCatching { it.delete() } }
        val cutoff = nowMillis() - RESPONSE_RETENTION_MS
        keep.filter { it.lastModified() < cutoff }.forEach { runCatching { it.delete() } }
    }

    @Synchronized
    fun record(
        context: ChatRequestContext, model: String, attempt: String, state: String, tool: String,
        attempts: Int, queueMs: Long, first: Long?, last: Long, elapsed: Long, error: String? = null,
    ) {
        val now = nowMillis()
        recent.addLast(Sample(now, model, state, tool, first))
        prune(now)
        fun identifier(value: String) = value.takeIf { it.matches(Regex("[a-zA-Z0-9_-]{1,64}")) }.orEmpty()
        val entry = buildJsonObject {
            put("at", now)
            put("requestId", identifier(context.requestId))
            put("runId", identifier(context.runId))
            put("stepId", identifier(context.stepId))
            put("model", model.take(120))
            put("attempt", attempt)
            put("state", state)
            put("tool", tool)
            put("attempts", attempts)
            put("queueMs", queueMs)
            if (first != null) put("firstMs", first)
            put("lastMs", last)
            put("elapsedMs", elapsed)
            // 失败原因：排查「连接中断 / 502」时能直接看到上游返回的真实错误。
            if (!error.isNullOrBlank()) put("error", error.take(300))
        }
        runCatching {
            if (log.length() > 2_000_000L) java.nio.file.Files.move(
                log.toPath(), File(log.parentFile, "requests.log.1").toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING,
            )
            log.appendText("$entry\n")
        }
    }

    @Synchronized
    fun recordReplay(requestId: String, result: String, afterSeq: Int) {
        val entry = buildJsonObject {
            put("at", nowMillis())
            put("requestId", requestId.take(64))
            put("kind", "replay")
            put("result", result)
            put("afterSeq", afterSeq)
        }
        runCatching {
            if (log.length() > 2_000_000L) java.nio.file.Files.move(
                log.toPath(), File(log.parentFile, "requests.log.1").toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING,
            )
            log.appendText("$entry\n")
        }
    }

    @Synchronized
    fun recordTools(model: String, valid: Boolean) {
        toolAttempts.addLast(Sample(nowMillis(), model, "", if (valid) "valid" else "invalid", null))
        if (toolAttempts.size > 256) toolAttempts.removeFirst()
    }

    @Synchronized
    fun invalidTools(model: String): Int {
        val cutoff = nowMillis() - 300_000L
        val samples = toolAttempts.filter { it.model == model && it.time > cutoff }
        return samples.count { it.tool == "invalid" } * 100 / maxOf(1, samples.size)
    }

    @Synchronized
    fun health(base: RemoteHealth): RemoteHealth {
        prune(nowMillis())
        val results = recent.filterNot { it.state == "cancelled" || it.state == "disconnected" }
        val first = results.mapNotNull { it.first }.sorted()
        return base.copy(
            modelStatus = when (results.lastOrNull()?.state) { null -> "unknown"; "ok" -> "ok"; else -> "degraded" },
            recentRequests = results.size, recentFailures = results.count { it.state != "ok" },
            recentCancellations = recent.size - results.size,
            firstDeltaP95Ms = first.getOrNull((first.size * 95 + 99) / 100 - 1),
        )
    }

    companion object {
        /** 原始响应最多保留的文件数。 */
        const val MAX_RESPONSE_FILES: Int = 50

        /** 单个原始响应文件的最大字节数。 */
        const val MAX_RESPONSE_BYTES: Int = 512 * 1024

        /** 原始响应文件保留时长（毫秒）：7 天。 */
        const val RESPONSE_RETENTION_MS: Long = 7L * 24L * 60L * 60L * 1000L
    }
}