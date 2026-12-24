package com.abzmdbzb.chat.server

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.abzmdbzb.chat.core.catalog.ModelCatalog
import com.abzmdbzb.chat.core.engine.GatewayEngine
import com.abzmdbzb.chat.core.model.AppSettings
import com.abzmdbzb.chat.core.model.GatewayConfig
import com.abzmdbzb.chat.core.model.UpstreamBackupCodec
import com.abzmdbzb.chat.core.model.UpstreamImportMode
import com.abzmdbzb.chat.core.model.UpstreamImportSummary
import com.abzmdbzb.chat.core.model.ProviderConfig
import com.abzmdbzb.chat.core.model.ReasoningResolver
import com.abzmdbzb.chat.core.remote.RemoteModelInfo
import com.abzmdbzb.chat.core.net.createHttpTransport
import com.abzmdbzb.chat.core.store.ConfigStore
import com.abzmdbzb.chat.core.store.nowMillis
import com.abzmdbzb.chat.core.store.readTextFile
import com.abzmdbzb.chat.core.store.writeTextFile
import com.abzmdbzb.chat.ui.ProviderEditorHost
import com.abzmdbzb.chat.ui.UpstreamConfigHost
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface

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
    val autoRaceTimeoutSec: Int = 55,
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
) : ProviderEditorHost, UpstreamConfigHost {
    private val autoStartEnabled: Boolean = autoStart
    override val catalog: ModelCatalog = ModelCatalog(dataDir)
    override val engine: GatewayEngine = GatewayEngine(createHttpTransport())
    val embedding: EmbeddingService = EmbeddingService(engine)
    val media: MediaGenerationService = MediaGenerationService(this, dataDir)
    private val configStore = ConfigStore(dataDir)
    val legacy: LegacyBridge = LegacyBridge()

    override var config by mutableStateOf(loadConfig())
        private set

    var serverSettings by mutableStateOf(loadServerSettings())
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

    private fun loadConfig(): GatewayConfig {
        val loaded = configStore.load()
        // 服务端只使用网关相关设置；清理客户端侧遗留字段不影响旧配置读取
        return loaded
    }

    private fun serverSettingsPath(): String = "$dataDir/server_config.json"

    private fun loadServerSettings(): ServerHttpSettings {
        val text = readTextFile(serverSettingsPath()) ?: return ServerHttpSettings()
        return runCatching { serverJson.decodeFromString<ServerHttpSettings>(text) }.getOrElse { ServerHttpSettings() }
    }

    private fun saveServerSettings(s: ServerHttpSettings) {
        runCatching { writeTextFile(serverSettingsPath(), serverJson.encodeToString(ServerHttpSettings.serializer(), s)) }
    }

    init {
        // 引擎失败回调 → 能力自学习（仅在服务端装配）
        engine.onAttemptFailure = { model, errorText, statusCode ->
            automation.onUpstreamError(model, errorText, statusCode)
        }
        // auto 路由 / 指定模型兜底时，实际命中的模型各自按自己的元数据解析思考参数
        engine.reasoningDirectiveResolver = { model, requested, budget ->
            ReasoningResolver.resolve(automation.modelRecord(model)?.reasoningSpec, requested, budget)
        }
        // 引擎成功回调 → 对应能力拒绝计数清零 + 撤销自学习限制
        engine.onAttemptSuccess = { model, usedKinds ->
            automation.onUpstreamSuccess(model, usedKinds)
        }
        if (autoStart) {
            startServerInternal()
            automation.start()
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
        runCatching { configStore.save(newConfig) }
        ticker++
    }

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

    fun availableModels(): List<Pair<String, String>> {
        val result = ArrayList<Pair<String, String>>()
        for (p in config.providers.filter { it.enabled }) {
            for (m in engine.providerModels(p, catalog)) {
                if (!LegacyBridge.isChatModel(m) || automation.isConfirmedDropped(m)) continue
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
        onDelta: suspend (com.abzmdbzb.chat.core.protocol.ChatDelta) -> Unit = {},
    ): com.abzmdbzb.chat.core.engine.ChatResult {
        val cfg = if (reasoningEffort.isNullOrBlank()) config else {
            config.copy(settings = config.settings.copy(reasoningEffort = reasoningEffort))
        }
        if (model == AUTO_MODEL_ID) {
            if (!serverSettings.autoRouteEnabled) {
                return com.abzmdbzb.chat.core.engine.ChatResult(
                    success = false, error = "Auto 路由未启用，请在「服务设置」中开启", model = model,
                )
            }
            return autoRouter.chatAuto(cfg, messages, systemPrompt, temperature, tools, maxTokens, onDelta)
        }
        // 指定模型：按该模型真实思考形态（档位/开关/预算）解析成上游参数；模型不支持时直接省略
        val requestedEffort = reasoningEffort?.takeIf { it.isNotBlank() } ?: config.settings.reasoningEffort
        val directive = ReasoningResolver.resolve(
            automation.modelRecord(model)?.reasoningSpec,
            requestedEffort,
            reasoningBudget,
        )
        val result = engine.chatWithDirective(
            config = cfg,
            model = model,
            messages = messages,
            systemPrompt = systemPrompt,
            temperature = temperature,
            tools = tools,
            maxTokens = maxTokens,
            reasoningDirective = directive,
            onDelta = onDelta,
        )
        if (!result.success && result.content.isEmpty() && result.reasoning.isEmpty() && serverSettings.autoRouteEnabled) {
            if (autoRouter.loadPlan(cfg).specifiedFallback) {
                val fallbackResult = try {
                    autoRouter.chatSpecifiedFallback(cfg, model, messages, systemPrompt, temperature, tools, maxTokens, onDelta)
                } catch (ce: kotlinx.coroutines.CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    null
                }
                if (fallbackResult?.success == true) return fallbackResult
            }
        }
        return result
    }

    suspend fun runAutomationTask(task: String): String = when (task.trim().lowercase()) {
        "discovery", "discover" -> automation.runDiscoveryNow().summary()
        "probe" -> automation.runProbeNow().summary()
        "full" -> {
            val d = automation.runDiscoveryNow()
            val p = automation.runProbeNow()
            "${d.summary()}；${p.summary()}"
        }
        else -> "未知任务：$task（可选 discovery / probe / full）"
    }

    fun remoteModels(): List<RemoteModelInfo> {
        // 远程客户端尚未认识 auto 虚拟模型时保持原有模型清单；OpenAI 入口与 /api/models 单独追加 auto
        return availableModels().filter { it.first != AUTO_MODEL_ID }
            .map { (id, provider) ->
                val rec = automation.modelRecord(id)
                RemoteModelInfo(
                    id = id,
                    provider = provider,
                    contextLength = rec?.contextLength,
                    maxOutputTokens = rec?.maxOutputTokens,
                    reasoning = rec?.reasoningSpec,
                    tools = rec?.tools,
                    vision = rec?.vision,
                    aliases = rec?.aliases.orEmpty(),
                )
            }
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

    fun updateServerSettings(host: String, port: Int, accessToken: String) {
        updateServerSettings(
            serverSettings.copy(
                host = host.trim().ifBlank { "0.0.0.0" },
                port = port.coerceIn(1024, 65535),
                accessToken = accessToken.trim(),
            )
        )
    }

    fun updateServerSettings(next: ServerHttpSettings) {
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
            notifyEmail = next.notifyEmail.trim(),
            smtpHost = next.smtpHost.trim(),
            smtpUser = next.smtpUser.trim(),
            smtpFrom = next.smtpFrom.trim(),
        )
        val restart = cleaned.host != serverSettings.host ||
            cleaned.port != serverSettings.port ||
            cleaned.accessToken != serverSettings.accessToken
        serverSettings = cleaned
        saveServerSettings(cleaned)
        if (restart) {
            stopServerInternal()
            startServerInternal()
        }
        if (autoStartEnabled) automation.onSettingsChanged()
        tick()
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
        runCatching { if (autoStartEnabled) automation.stop() }
        runCatching { media.shutdown() }
        stopServerInternal()
    }

    companion object {
        fun resolveDataDir(): String {
            System.getProperty("abzmdbzb.server.dataDir")?.takeIf { it.isNotBlank() }?.let { return it }
            return File(System.getProperty("user.home"), ".abzmdbzb-gateway").absolutePath
        }
    }
}