package com.abzmdbzb.chat.server

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.abzmdbzb.chat.core.engine.ModelProbeResult
import com.abzmdbzb.chat.core.model.ProviderConfig
import com.abzmdbzb.chat.core.model.newId
import com.abzmdbzb.chat.core.store.nowMillis
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

data class DiscoveryReport(
    val providersOk: Int = 0,
    val providersTotal: Int = 0,
    val newModels: List<String> = emptyList(),
    val recovered: List<String> = emptyList(),
    val errors: List<String> = emptyList(),
) {
    fun summary(): String = buildString {
        append("发现完成：$providersOk/$providersTotal 个上游成功")
        append(if (newModels.isEmpty()) "，无新增" else "，新增 ${newModels.size} 个（${newModels.take(6).joinToString("、")}${if (newModels.size > 6) "…" else ""}）")
        if (recovered.isNotEmpty()) append("，恢复 ${recovered.size} 个")
        if (errors.isNotEmpty()) append("；失败 ${errors.size} 项：${errors.first().take(100)}")
    }
}

data class ProbeReport(
    val probed: Int = 0,
    val ok: Int = 0,
    val transientFailed: Int = 0,
    val removed: List<String> = emptyList(),
    val recovered: List<String> = emptyList(),
    val errors: List<String> = emptyList(),
) {
    fun summary(): String = buildString {
        append("探针完成：检测 $probed 个模型，正常 $ok 个")
        if (removed.isNotEmpty()) append("，下线 ${removed.size} 个（${removed.take(6).joinToString("、")}）")
        if (recovered.isNotEmpty()) append("，恢复 ${recovered.size} 个")
        if (transientFailed > 0) append("，暂时性失败 $transientFailed 个")
    }
}

/**
 * 网关后台自动化：
 * - 定时/手动拉取上游模型列表（发现新增、恢复已下线模型）
 * - 定时/手动探针巡检（仅在上游模型列表已不存在时连续确认达到阈值后下线并移除可用列表，恢复后自动回归）
 * - 能力/参数元数据采集（/models 扩展字段 + 旧库快照 + 规则推断）与能力拒绝自学习
 * - 事件通知（界面列表 + SMTP 邮件）
 */
class GatewayAutomation(private val controller: ServerController) {
    private val store = ModelRegistryStore(controller.dataDir)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val runMutex = Mutex()
    private val records = LinkedHashMap<String, ModelCapabilityRecord>()
    private val docSync = OfficialDocSync(
        controller.dataDir,
        fallbackProxyUrl = controller.config.providers.firstOrNull { it.proxyUrl.isNotBlank() }?.proxyUrl.orEmpty(),
    )
    @Volatile private var docSpecs: Map<String, OfficialDocSpec> = docSync.snapshot()
    @Volatile private var lastDocSyncAt: Long = docSpecs.values.maxOfOrNull { it.syncedAt } ?: 0L
    private val docSyncMutex = Mutex()

    private var started = false
    @Volatile private var lastDiscoveryAttemptAt: Long = 0L
    @Volatile private var lastProbeAttemptAt: Long = 0L
    @Volatile private var confirmedDroppedIds: Set<String> = emptySet()

    var status by mutableStateOf(AutomationStatus())
        private set

    var notifications by mutableStateOf<List<AutomationNotification>>(emptyList())
        private set

    init {
        synchronized(lock) {
            store.loadRegistry().forEach { records[it.modelId] = it }
            for (provider in controller.config.providers.filter { it.enabled }) {
                for (id in provider.models) {
                    if (id !in records && ChannelParameters.lookup(provider, id) != null) {
                        records[id] = ModelCapabilityRecord(id, provider.id, provider.name, source = "seed", firstSeenAt = nowMillis())
                    }
                }
            }
        }
        notifications = store.loadNotifications()
        refreshStatusCounts()
        lastDiscoveryAttemptAt = nowMillis()
        lastProbeAttemptAt = nowMillis()
        updateNextSchedule()
    }

    // ------------------------------------------------------------------
    // 生命周期与调度
    // ------------------------------------------------------------------

    fun start() {
        if (started) return
        started = true
        val now = nowMillis()
        // 启动后约 8 秒执行首次自动发现；首次探针等待完整间隔
        val discoveryIntervalMs = controller.serverSettings.discoveryIntervalSec.coerceAtLeast(30) * 1000L
        lastDiscoveryAttemptAt = now - discoveryIntervalMs + 8_000L
        lastProbeAttemptAt = now
        updateNextSchedule()

        scope.launch {
            while (isActive) {
                delay(2_000)
                runCatching { controller.engine.tickScheduler(controller.config) }
            }
        }
        scope.launch {
            // 官方模型文档参数同步：启动后约 25 秒首次执行（避开启动高峰），之后按 docSyncIntervalSec 周期同步
            delay(25_000)
            runCatching { runDocSyncNow() }
            while (isActive) {
                delay(10_000)
                val s = controller.serverSettings
                val intervalMs = s.docSyncIntervalSec.coerceAtLeast(600) * 1000L
                if (s.docSyncEnabled && nowMillis() - lastDocSyncAt >= intervalMs) {
                    runCatching { runDocSyncNow() }
                        .onFailure { setLastError("官方文档参数同步失败：${it.message ?: it::class.simpleName}") }
                }
            }
        }
        scope.launch {
            // 先用旧库快照补齐模型能力/上下文长度（只读，不阻塞界面）
            runCatching {
                delay(1_200)
                seedFromLegacyAndConfig()
            }
            while (isActive) {
                val s = controller.serverSettings
                val nowMs = nowMillis()
                if (!runMutex.isLocked) {
                    val discDue = s.discoveryEnabled &&
                        nowMs - lastDiscoveryAttemptAt >= s.discoveryIntervalSec.coerceAtLeast(30) * 1000L
                    if (discDue) {
                        lastDiscoveryAttemptAt = nowMs
                        runCatching { runDiscoveryInternal("定时发现") }
                            .onFailure { setLastError("定时发现失败：${it.message ?: it::class.simpleName}") }
                        updateNextSchedule()
                    }
                    val nowMs2 = nowMillis()
                    val probeDue = s.probeEnabled &&
                        nowMs2 - lastProbeAttemptAt >= s.probeIntervalSec.coerceAtLeast(60) * 1000L
                    if (probeDue) {
                        lastProbeAttemptAt = nowMs2
                        runCatching { runProbeInternal() }
                            .onFailure { setLastError("定时探针失败：${it.message ?: it::class.simpleName}") }
                        updateNextSchedule()
                    }
                }
                delay(2_000)
            }
        }
    }

    fun stop() {
        started = false
        scope.cancel()
    }

    fun onSettingsChanged() = updateNextSchedule()

    private fun updateNextSchedule() {
        val s = controller.serverSettings
        val nextDisc = if (s.discoveryEnabled) lastDiscoveryAttemptAt + s.discoveryIntervalSec.coerceAtLeast(30) * 1000L else 0L
        val nextProbe = if (s.probeEnabled) lastProbeAttemptAt + s.probeIntervalSec.coerceAtLeast(60) * 1000L else 0L
        status = status.copy(nextDiscoveryAt = nextDisc, nextProbeAt = nextProbe)
    }

    private fun setLastError(msg: String) {
        status = status.copy(lastError = msg)
        runCatching { controller.engine.scheduler.addLog(nowMillis(), "WARN", "automation", "系统", msg) }
    }

    private fun refreshStatusCounts() {
        val list = synchronized(lock) { records.values.toList() }
        val now = nowMillis()
        val learned = list.count { r ->
            (r.learnedAt <= 0 || now - r.learnedAt <= CapabilityLearner.LEARNED_TTL_MS) && r.learnedCaps.any { !it.value }
        }
        status = status.copy(
            activeModels = list.count { it.active },
            removedModels = list.count { !it.active },
            learnedModels = learned,
            totalNotifications = notifications.size,
        )
        runCatching { controller.tick() }
    }

    private fun persistLocked() {
        store.saveRegistry(records.values.toList())
    }

    private fun ModelCapabilityRecord.resolved(): ModelCapabilityRecord {
        val current = effective(controller.config.providers.firstOrNull { it.id == providerId })
        val now = nowMillis()
        val base = when {
            learnedCaps.isEmpty() -> current
            learnedAt > 0 && now - learnedAt > CapabilityLearner.LEARNED_TTL_MS ->
                current.copy(learnedCaps = emptyMap(), learnedAt = 0)
            else -> current.copy(tools = current.capability("tools", now), vision = current.capability("vision", now))
        }
        val doc = docSpecs[modelId] ?: aliasOf?.let { docSpecs[it] } ?: return base
        if (source == "manual") return base
        val mergedReasoning = when {
            doc.reasoningSpec != null -> doc.reasoningSpec
            doc.budgetField != null -> (base.reasoningSpec ?: switchDefaultReasoning()).copy(
                budgetField = doc.budgetField,
                budgetMax = doc.budgetMax ?: base.reasoningSpec?.budgetMax ?: 0,
            )
            else -> base.reasoningSpec
        }
        val mergedVision = if (base.learnedCaps["vision"] == false) false else (doc.vision ?: base.vision)
        return base.copy(
            contextLength = doc.contextLength ?: base.contextLength,
            maxOutputTokens = doc.maxOutputTokens ?: base.maxOutputTokens,
            vision = mergedVision,
            reasoningSpec = mergedReasoning,
            reasoning = mergedReasoning?.supported ?: base.reasoning,
        )
    }

    private fun switchDefaultReasoning() = com.abzmdbzb.chat.core.remote.RemoteModelReasoning(
        supported = true, style = "switch", field = "chat_template_kwargs.enable_thinking",
        switchField = "chat_template_kwargs.enable_thinking", canDisable = true, disableMode = "switch",
    )

    /** 立即抓取 NIM / AMD / Agnes 官方模型文档参数并写入缓存覆盖层（不覆盖 manual 记录，不改动 Key）。 */
    suspend fun runDocSyncNow(): String {
        if (!docSyncMutex.tryLock()) return "官方文档同步正在进行中"
        try {
            val now = nowMillis()
            val providers = controller.config.providers.filter {
                it.enabled && LegacyBridge.officialChannel(it) != null
            }
            if (providers.isEmpty()) {
                lastDocSyncAt = now
                return "无官方上游渠道（NIM / AMD / Agnes）需要同步文档"
            }
            val allOut = java.util.concurrent.ConcurrentHashMap<String, OfficialDocSpec>()
            val channelStats = java.util.concurrent.ConcurrentHashMap<String, String>()
            kotlinx.coroutines.coroutineScope {
                providers.map { p ->
                    async(kotlinx.coroutines.Dispatchers.IO) {
                        val ids = synchronized(lock) {
                            val aliasIds = records.values
                                .filter { it.providerId == p.id && it.active && it.aliasOf != null }
                                .map { it.modelId }.toSet()
                            (p.models + records.values.filter { it.providerId == p.id && it.active }.map { it.modelId })
                                .filter { LegacyBridge.isChatModel(it) && it !in aliasIds }.distinct()
                        }
                        val res = runCatching { docSync.syncProvider(p, ids) }.getOrElse { emptyMap() }
                        allOut.putAll(res)
                        val unmatched = ids.filter { it !in res.keys }
                        val label = when (LegacyBridge.officialChannel(p)) {
                            "nvidia" -> "NIM"
                            "amd" -> "AMD"
                            else -> "Agnes"
                        }
                        channelStats[label] = "$label ${res.size}/${ids.size}" +
                            (if (unmatched.isNotEmpty()) "（未匹配:${unmatched.take(4).joinToString("、")}）" else "")
                    }
                }.map { it.await() }
            }
            synchronized(lock) {
                docSpecs = docSync.snapshot()
            }
            lastDocSyncAt = nowMillis()
            val statOrder = listOf("NIM", "AMD", "Agnes").mapNotNull { channelStats[it] }
            val msg = "官方文档参数已对齐 ${allOut.size} 个模型（${statOrder.joinToString("；")}）"
            runCatching { controller.engine.scheduler.addLog(nowMillis(), "INFO", "automation", "文档同步", msg) }
            runCatching { controller.tick() }
            return msg
        } finally {
            docSyncMutex.unlock()
        }
    }

    fun modelsSnapshot(): List<ModelCapabilityRecord> = synchronized(lock) {
        records.values.map { it.resolved() }.sortedWith(compareBy({ if (it.active) 0 else 1 }, { it.providerName }, { it.modelId }))
    }

    fun modelRecord(modelId: String): ModelCapabilityRecord? = synchronized(lock) { records[modelId]?.resolved() }

    internal fun aliasTarget(id: String): String? = synchronized(lock) {
        val rec = records[id] ?: return@synchronized null
        rec.aliasOf?.takeIf { target ->
            val current = records[target]
            rec.source != "manual" && current != null && current.active && current.providerId == rec.providerId &&
                id in current.aliases && target !in confirmedDroppedIds
        }
    }

    fun statusResponse(): AutomationStatusResponse =
        AutomationStatusResponse(status = status, models = modelsSnapshot(), notifications = notifications.take(80))

    /** 旧网关探针已确认上游丢弃（removed + missing_count>=99）的模型，不应被上游 /models 重新上架。 */
    fun isConfirmedDropped(modelId: String): Boolean = modelId in confirmedDroppedIds

    private fun confirmedDroppedIdsOf(snapshot: LegacySnapshot?): Set<String> =
        snapshot?.models.orEmpty()
            .asSequence()
            .filter { it.status == "removed" && it.missingCount >= 99 }
            .map { it.modelId }
            .toSet()

    // ------------------------------------------------------------------
    // 种子数据：旧库快照 + 当前渠道模型 + 规则推断
    // ------------------------------------------------------------------

    internal fun seedFromLegacyAndConfig() {
        val cfg = controller.config
        val legacySnapshot = runCatching { controller.legacy.loadSnapshot() }.getOrNull()
        val legacyById = legacySnapshot?.models?.associateBy { it.modelId }.orEmpty()
        val droppedIds = confirmedDroppedIdsOf(legacySnapshot)
        confirmedDroppedIds = droppedIds
        val metaById = runCatching { controller.legacy.loadModelMetaFile(controller.dataDir) }.getOrDefault(emptyMap())
        val now = nowMillis()
        val enabledProviders = cfg.providers.filter { it.enabled }
        val enabledIds = enabledProviders.map { it.id }.toSet()
        val usableProviders = enabledProviders.map { p ->
            p.copy(models = p.models.filter { LegacyBridge.isSupportedModel(it) && it !in droppedIds })
        }
        synchronized(lock) {
            // 被禁用或已删除渠道的模型不应继续显示为 active
            for ((id, rec) in records.toList()) {
                if (rec.active && ((rec.providerId.isNotBlank() && rec.providerId !in enabledIds) ||
                        !LegacyBridge.isChatModel(id) || id in droppedIds)
                ) {
                    records[id] = rec.copy(status = "removed", removedAt = rec.removedAt ?: now)
                }
            }
            for (p in usableProviders) {
                for (model in p.models) {
                    val existing = records[model]
                    val legacy = legacyById[model]
                    val legacyMeta = metaById[model]
                    val hint = ModelMetaParser.heuristicFromId(model)
                    val base = existing ?: ModelCapabilityRecord(
                        modelId = model,
                        providerId = p.id,
                        providerName = p.name,
                        source = if (legacy != null) "legacy" else "seed",
                        firstSeenAt = now,
                    )
                    if (base.source == "manual") {
                        if (!base.active) records[model] = base.copy(status = "active", removedAt = null, consecutiveMisses = 0)
                        continue
                    }
                    val wasRemoved = base.status == "removed"
                    val legacyAliases = legacyMeta?.aliases.orEmpty().map { alias ->
                        val prefix = p.upstreamModelStripPrefix.trim()
                        if (prefix.isNotEmpty() && !alias.startsWith(prefix)) prefix + alias else alias
                    }.filter { it != model }
                    records[model] = base.copy(
                        providerId = base.providerId.ifBlank { p.id },
                        providerName = base.providerName.ifBlank { p.name },
                        aliases = base.aliases.ifEmpty { legacyAliases },
                        status = "active",
                        contextLength = base.contextLength ?: legacy?.contextLength ?: legacyMeta?.contextLength,
                        tools = base.tools ?: legacy?.tools,
                        vision = base.vision ?: legacy?.vision ?: hint.vision,
                        reasoning = base.reasoning ?: legacy?.reasoning ?: legacyMeta?.reasoning?.supported ?: hint.reasoning,
                        reasoningSpec = if ("reasoningSpec" in base.upstreamFields) base.reasoningSpec
                            else mergeReasoningSpec(base.reasoningSpec, legacyMeta?.reasoning),
                        streaming = if (existing != null) base.streaming else legacy?.streaming ?: base.streaming,
                        lastSeenAt = now,
                        removedAt = if (wasRemoved) null else base.removedAt,
                        consecutiveMisses = if (wasRemoved) 0 else base.consecutiveMisses,
                    )
                }
            }
            persistLocked()
        }
        refreshStatusCounts()
    }

    // ------------------------------------------------------------------
    // 模型发现
    // ------------------------------------------------------------------

    suspend fun runDiscoveryNow(): DiscoveryReport {
        val report = runDiscoveryInternal("手动发现")
        return report
    }

    private suspend fun runDiscoveryInternal(trigger: String): DiscoveryReport {
        if (!runMutex.tryLock()) {
            return DiscoveryReport(errors = listOf("已有模型维护任务正在运行，请稍后再试"))
        }
        status = status.copy(runningTask = "discovery")
        try {
            val startedAt = nowMillis()
            val cfg = controller.config
            val s = controller.serverSettings
            val droppedIds = confirmedDroppedIdsOf(runCatching { controller.legacy.loadSnapshot() }.getOrNull())
            confirmedDroppedIds = droppedIds
            val enabledProviders = cfg.providers.filter { it.enabled }
            val discoveredNew = ArrayList<String>()
            val recovered = ArrayList<String>()
            val errors = ArrayList<String>()
            val providerUpdates = HashMap<String, List<String>>()
            var providersOk = 0

            for (provider in enabledProviders) {
                val keys = provider.keys.filter { it.enabled && it.apiKey.isNotBlank() }
                if (keys.isEmpty()) {
                    errors.add("${provider.name}：没有可用密钥")
                    continue
                }
                var body: String? = null
                var lastErr = ""
                // 优先换下一把启用密钥；仅 401/403/429 这类可能因单 key 导致的错误才继续轮试，
                // 网络不可达/超时直接记失败，避免不可达上游耗掉 3 倍超时时间。
                for (key in keys.take(3)) {
                    val res = controller.engine.fetchUpstreamModelsBody(provider, key, timeoutMs = 15_000L)
                    if (res.isSuccess) {
                        body = res.getOrThrow()
                        break
                    }
                    lastErr = res.exceptionOrNull()?.message ?: "拉取失败"
                    val retryable = lastErr.contains("HTTP 401") || lastErr.contains("HTTP 403") || lastErr.contains("HTTP 429")
                    if (!retryable) break
                }
                if (body == null) {
                    errors.add("${provider.name}：${lastErr.lineSequence().firstOrNull().orEmpty().take(120)}")
                    continue
                }
                val ids = runCatching { ModelMetaParser.parseIds(provider.protocol, body) }.getOrElse {
                    errors.add("${provider.name}：解析模型列表失败（${it.message ?: it::class.simpleName}）")
                    emptyList()
                }
                if (ids.isEmpty()) {
                    errors.add("${provider.name}：上游返回空模型列表")
                    continue
                }
                providersOk++
                // 上游 /models 返回的是未加渠道前缀的原始模型 ID（例如 AMD 返回 DeepSeek-V4-Flash），
                // 统一补上 provider.upstreamModelStripPrefix（如 amd/），与旧库导入模型和客户端选择值保持一致。
                val stripPrefix = provider.upstreamModelStripPrefix.trim()
                fun normalizeModelId(rawId: String): String = when {
                    stripPrefix.isEmpty() -> rawId
                    rawId.startsWith(stripPrefix) -> rawId
                    else -> stripPrefix + rawId
                }
                val rawParsedMeta = runCatching { ModelMetaParser.parse(body, provider.protocol) }.getOrDefault(emptyMap())
                val parsedMeta = rawParsedMeta.mapKeys { (id, _) -> normalizeModelId(id) }
                val parsedAliases = rawParsedMeta.mapKeys { (id, _) -> normalizeModelId(id) }
                    .mapValues { (id, meta) -> meta.aliases.map(::normalizeModelId).filter { it != id } }
                val upstreamSupportedIds = ids.map { normalizeModelId(it) }
                    .filter { LegacyBridge.isSupportedModel(it) && it !in droppedIds }
                    .toSet()
                val nonChatEndpointRaw = runCatching { OfficialDocParsers.nonChatEndpointModelIds(body) }.getOrDefault(emptySet())
                val nonChatEndpointIds = nonChatEndpointRaw.map(::normalizeModelId).toSet()
                val upstreamChatIds = upstreamSupportedIds.filter { LegacyBridge.isChatModel(it) && it !in nonChatEndpointIds }.toSet()
                val now = nowMillis()
                val added = LinkedHashSet<String>()
                var newMediaIds: List<String> = emptyList()
                val cleanedModels = provider.models.filter { LegacyBridge.isSupportedModel(it) && it !in droppedIds }

                synchronized(lock) {
                    val activeKnown = records.values
                        .filter { it.providerId == provider.id && it.active &&
                            LegacyBridge.isChatModel(it.modelId) && it.modelId !in droppedIds }
                        .map { it.modelId }
                        .toSet()
                    // 已被探针下线的 removed 模型仅因静态 /models 仍列出，不算新模型、不在发现任务里直接恢复；
                    // 恢复统一交给探针对真实推理端点请求成功后执行，避免反复「下线->恢复」抖动。
                    val removedIds = records.values
                        .filter { it.providerId == provider.id && !it.active }
                        .map { it.modelId }.toSet()
                    val known = cleanedModels.toSet() + activeKnown + removedIds
                    val newIds = upstreamChatIds.filter { it !in known }.sorted()
                    newMediaIds = upstreamSupportedIds
                        .filter { LegacyBridge.isMediaModel(it) && it !in known }
                        .sorted()

                    for (id in (cleanedModels + upstreamChatIds).distinct()) {
                        if (!LegacyBridge.isChatModel(id)) continue
                        val existing = records[id]
                        if (existing != null && existing.providerId.isNotBlank() && existing.providerId != provider.id) continue
                        val hint = ModelMetaParser.heuristicFromId(id)
                        val base = existing ?: ModelCapabilityRecord(
                            modelId = id, providerId = provider.id, providerName = provider.name,
                            vision = hint.vision, reasoning = hint.reasoning,
                            source = if (id in newIds) "discovered" else "seed", firstSeenAt = now,
                        )
                        val aliases = parsedAliases[id].orEmpty()
                        var rec = base.refreshed(parsedMeta[id], aliases, now)
                        if (rec.source != "manual") {
                            for (alias in aliases) {
                                val old = records[alias]?.takeIf { it.providerId == provider.id && it.active } ?: continue
                                rec = rec.copy(
                                    contextLength = rec.contextLength ?: old.contextLength,
                                    tools = rec.tools ?: old.tools,
                                    vision = rec.vision ?: old.vision,
                                    reasoning = rec.reasoning ?: old.reasoning,
                                    reasoningSpec = mergeReasoningSpec(rec.reasoningSpec, old.reasoningSpec),
                                )
                            }
                        }
                        if (id in newIds) {
                            discoveredNew.add(id)
                            added.add(id)
                        }
                        records[id] = rec
                    }
                    val targets = upstreamChatIds.flatMap { id ->
                        records[id]?.takeIf { it.providerId == provider.id && it.active }?.aliases.orEmpty().map { it to id }
                    }.groupBy({ it.first }, { it.second })
                    for (id in cleanedModels) {
                        val rec = records[id]?.takeIf { it.providerId == provider.id && it.source != "manual" } ?: continue
                        val target = targets[id]?.distinct()?.singleOrNull()?.takeIf {
                            id !in upstreamChatIds && enabledProviders.none { p -> p.id != provider.id && id in p.models }
                        }
                        if (rec.aliasOf != target) records[id] = rec.copy(aliasOf = target)
                    }
                }
                if (added.isNotEmpty() || newMediaIds.isNotEmpty() || cleanedModels != provider.models) {
                    providerUpdates[provider.id] = (cleanedModels + added + newMediaIds).distinct()
                }
            }

            if (providerUpdates.isNotEmpty()) {
                val latest = controller.config
                val changed = latest.providers.map { p ->
                    providerUpdates[p.id]?.let { merged -> p.copy(models = merged) } ?: p
                }
                controller.updateConfig(latest.copy(providers = changed))
            }
            synchronized(lock) { persistLocked() }
            refreshStatusCounts()
            lastDiscoveryAttemptAt = nowMillis()

            val summary = DiscoveryReport(
                providersOk = providersOk,
                providersTotal = enabledProviders.size,
                newModels = discoveredNew,
                recovered = recovered,
                errors = errors,
            ).summary()
            status = status.copy(
                lastDiscoveryAt = startedAt,
                lastDiscoveryResult = summary,
                lastError = errors.firstOrNull(),
            )
            if (discoveredNew.isNotEmpty()) {
                notifyEvent(
                    level = "INFO",
                    title = "发现新模型（${discoveredNew.size}）",
                    message = "上游新增模型：${discoveredNew.joinToString("、")}",
                    emailEnabled = s.notifyNewModel,
                )
            }
            if (recovered.isNotEmpty()) {
                notifyEvent(
                    level = "INFO",
                    title = "模型恢复（${recovered.size}）",
                    message = "以下模型重新出现在上游列表，已恢复上线并加入可用模型：${recovered.joinToString("、")}",
                    emailEnabled = s.notifyRecoveredModel,
                )
            }
            runCatching {
                controller.engine.scheduler.addLog(nowMillis(), "INFO", "automation", "系统", summary)
            }
            return DiscoveryReport(
                providersOk = providersOk,
                providersTotal = enabledProviders.size,
                newModels = discoveredNew,
                recovered = recovered,
                errors = errors,
            ).also { status = status.copy(lastDiscoveryResult = it.summary()) }
        } finally {
            status = status.copy(runningTask = null)
            updateNextSchedule()
            runMutex.unlock()
        }
    }

    private fun mergeReasoningSpec(
        current: com.abzmdbzb.chat.core.remote.RemoteModelReasoning?,
        incoming: com.abzmdbzb.chat.core.remote.RemoteModelReasoning?,
    ): com.abzmdbzb.chat.core.remote.RemoteModelReasoning? = when {
        incoming == null -> current
        current == null -> incoming
        incoming.supported && (!current.supported || (current.tiers.isEmpty() && incoming.tiers.isNotEmpty())) -> incoming
        else -> current
    }

    private fun ModelCapabilityRecord.refreshed(
        meta: ParsedModelMeta?,
        aliasesFromProvider: List<String>,
        now: Long,
    ): ModelCapabilityRecord {
        if (source == "manual" || meta == null) return copy(lastSeenAt = now)
        val detailed = meta.reasoningSpec?.takeIf {
            !it.supported || it.tiers.isNotEmpty() || it.style == "switch" || it.style == "always" || it.budgetField.isNotBlank()
        }
        val fields = upstreamFields.toMutableSet()
        if (meta.contextLength != null) fields.add("contextLength")
        if (meta.maxOutputTokens != null) fields.add("maxOutputTokens")
        if (meta.maxInputTokens != null) fields.add("maxInputTokens")
        if (meta.tools != null) fields.add("tools")
        if (meta.streaming != null) fields.add("streaming")
        if (meta.vision != null) fields.add("vision")
        if (meta.reasoning != null) fields.add("reasoning")
        if (detailed != null) fields.add("reasoningSpec")
        if (meta.reasoning == true && reasoningSpec?.supported == false && detailed == null) fields.remove("reasoningSpec")
        val previous = reasoningSpec?.takeUnless { !it.supported && meta.reasoning == true }
        return copy(
            lastSeenAt = now,
            upstreamFields = fields,
            contextLength = meta.contextLength ?: contextLength,
            maxOutputTokens = meta.maxOutputTokens ?: maxOutputTokens,
            maxInputTokens = meta.maxInputTokens ?: maxInputTokens,
            jsonOutput = meta.jsonOutput ?: jsonOutput,
            structuredOutputs = meta.structuredOutputs ?: structuredOutputs,
            toolChoice = meta.toolChoice ?: toolChoice,
            parallelTools = meta.parallelTools ?: parallelTools,
            topP = meta.topP ?: topP,
            stopSequences = meta.stopSequences ?: stopSequences,
            tools = meta.tools ?: tools,
            streaming = meta.streaming ?: streaming,
            vision = meta.vision ?: vision,
            audioInput = meta.audioInput ?: audioInput,
            videoInput = meta.videoInput ?: videoInput,
            reasoning = meta.reasoning ?: reasoning,
            reasoningSpec = detailed ?: previous ?: meta.reasoningSpec,
            aliases = aliasesFromProvider.ifEmpty { aliases },
        )
    }

    // ------------------------------------------------------------------
    // 探针巡检
    // ------------------------------------------------------------------

    suspend fun runProbeNow(): ProbeReport {
        return runProbeInternal()
    }

    private data class ProbeTarget(
        val modelId: String,
        val providerId: String,
        val providerName: String,
    )

    private data class ProbeOne(
        val target: ProbeTarget,
        val result: ModelProbeResult,
        val kind: Kind,
    ) {
        enum class Kind { SUCCESS, MISSING, TRANSIENT }
    }

    private suspend fun runProbeInternal(): ProbeReport {
        if (!runMutex.tryLock()) {
            return ProbeReport(errors = listOf("已有模型维护任务正在运行，请稍后再试"))
        }
        status = status.copy(runningTask = "probe")
        try {
            val startedAt = nowMillis()
            val cfg = controller.config
            val s = controller.serverSettings
            val enabledProviders = cfg.providers.filter { it.enabled && it.keys.any { k -> k.enabled && k.apiKey.isNotBlank() } }
            val seen = LinkedHashSet<String>()
            val targets = ArrayList<ProbeTarget>()
            // 先按渠道声明顺序收集待探测模型（每个模型只挑一个声明它的渠道）
            for (p in enabledProviders) {
                for (m in p.models.map { it.trim() }.filter { it.isNotEmpty() }.distinct()) {
                    if (LegacyBridge.isChatModel(m) && !isConfirmedDropped(m) && seen.add(m)) {
                        targets.add(ProbeTarget(m, p.id, p.name))
                    }
                }
            }
            // 已下线模型同样继续探测，便于上游恢复后自动重新上线并加回模型列表
            val providerById = enabledProviders.associateBy { it.id }
            synchronized(lock) {
                records.values.filter { !it.active }.sortedBy { it.modelId }.forEach { rec ->
                    if (!LegacyBridge.isChatModel(rec.modelId) || isConfirmedDropped(rec.modelId)) return@forEach
                    if (!seen.add(rec.modelId)) return@forEach
                    val owner = providerById[rec.providerId]
                        ?: enabledProviders.firstOrNull { rec.modelId in it.models }
                        ?: return@forEach
                    targets.add(ProbeTarget(rec.modelId, owner.id, owner.name))
                }
            }
            if (targets.isEmpty()) {
                val empty = ProbeReport(errors = listOf("没有可探测的模型"))
                status = status.copy(lastProbeAt = startedAt, lastProbeResult = empty.summary())
                return empty
            }
            val semaphore = Semaphore(s.probeConcurrency.coerceIn(1, 8))
            val timeoutMs = s.probeTimeoutSec.coerceIn(5, 60) * 1000L
            val results = coroutineScope {
                targets.map { target ->
                    async {
                        semaphore.withPermit { probeOne(target, cfg, timeoutMs) }
                    }
                }.awaitAll()
            }

            val removed = ArrayList<String>()
            val recovered = ArrayList<String>()
            val errors = ArrayList<String>()
            var okCount = 0
            val now = nowMillis()
            val threshold = s.probeMissThreshold.coerceIn(1, 10)
            // 探针只负责可用性确认：标记为缺失的模型必须先核对上游 /models，
            // 上游列表仍存在或无法核对时不再下线，避免把上游未下架的模型误移除。
            val missingProviderIds = results
                .filter { it.kind == ProbeOne.Kind.MISSING }
                .map { it.target.providerId }
                .distinct()
            val upstreamListedByProvider: Map<String, Set<String>?> = missingProviderIds.associateWith { pid ->
                val provider = cfg.providers.firstOrNull { it.id == pid && it.enabled }
                if (provider == null) null else upstreamListedIds(provider)
            }
            synchronized(lock) {
                for (item in results) {
                    val id = item.target.modelId
                    val cur = records[id] ?: ModelCapabilityRecord(
                        modelId = id,
                        providerId = item.target.providerId,
                        providerName = item.target.providerName,
                        source = "probe",
                        firstSeenAt = now,
                    )
                    val listedIds = upstreamListedByProvider[item.target.providerId]
                    val verifiedListed = item.kind == ProbeOne.Kind.MISSING && listedIds != null && id in listedIds
                    val unverifiedListed = item.kind == ProbeOne.Kind.MISSING && listedIds == null
                    val kind = if (verifiedListed || unverifiedListed) ProbeOne.Kind.TRANSIENT else item.kind
                    val message = when {
                        verifiedListed -> "上游模型列表仍包含该模型，仅探针请求失败：${item.result.message}"
                        unverifiedListed -> "上游模型列表获取失败，暂不判定下线：${item.result.message}"
                        else -> item.result.message
                    }
                    when (kind) {
                        ProbeOne.Kind.SUCCESS -> {
                            okCount++
                            val wasRemoved = !cur.active
                            records[id] = cur.copy(
                                status = "active",
                                consecutiveMisses = 0,
                                removedAt = null,
                                lastSeenAt = now,
                                lastProbeError = null,
                                providerId = cur.providerId.ifBlank { item.target.providerId },
                                providerName = cur.providerName.ifBlank { item.target.providerName },
                            )
                            if (wasRemoved) recovered.add(id)
                        }
                        ProbeOne.Kind.MISSING -> {
                            val misses = cur.consecutiveMisses + 1
                            if (misses >= threshold) {
                                records[id] = cur.copy(
                                    status = "removed",
                                    consecutiveMisses = misses,
                                    removedAt = now,
                                    lastProbeError = message.take(200),
                                )
                                if (cur.active) removed.add(id)
                            } else {
                                records[id] = cur.copy(
                                    consecutiveMisses = misses,
                                    lastProbeError = message.take(200),
                                )
                            }
                        }
                        ProbeOne.Kind.TRANSIENT -> {
                            errors.add("$id：${message.lineSequence().firstOrNull().orEmpty().take(100)}")
                            records[id] = cur.copy(
                                consecutiveMisses = if (verifiedListed) 0 else cur.consecutiveMisses,
                                lastProbeError = message.take(200),
                            )
                        }
                    }
                }
            }

            // 根据结果更新模型列表（从移除渠道的 models 剔除下线模型；恢复的模型补回）
            val removedSet = removed.toSet()
            val recoveredSet = recovered.toSet()
            val latest = controller.config
            val changedProviders = latest.providers.map { p ->
                val remove = results.filter { it.target.providerId == p.id && it.kind == ProbeOne.Kind.MISSING && it.target.modelId in removedSet }
                    .map { it.target.modelId }.toSet()
                val add = results.filter { it.target.providerId == p.id && it.kind == ProbeOne.Kind.SUCCESS && it.target.modelId in recoveredSet }
                    .map { it.target.modelId }
                val next = (p.models.filterNot { it in remove } + add).distinct()
                if (next != p.models) p.copy(models = next) else p
            }
            if (changedProviders != latest.providers) {
                controller.updateConfig(latest.copy(providers = changedProviders))
            }
            synchronized(lock) { persistLocked() }
            refreshStatusCounts()
            lastProbeAttemptAt = nowMillis()

            val report = ProbeReport(
                probed = results.size,
                ok = okCount,
                transientFailed = errors.size,
                removed = removed,
                recovered = recovered,
                errors = errors,
            )
            val summary = report.summary()
            status = status.copy(
                lastProbeAt = startedAt,
                lastProbeResult = summary,
                lastError = errors.firstOrNull(),
            )
            if (removed.isNotEmpty()) {
                notifyEvent(
                    level = "WARN",
                    title = "模型下线（${removed.size}）",
                    message = "探针连续 $threshold 次判定以下模型不可用，已从可用模型列表移除：${removed.joinToString("、")}",
                    emailEnabled = s.notifyRemovedModel,
                )
            }
            if (recovered.isNotEmpty()) {
                notifyEvent(
                    level = "INFO",
                    title = "模型恢复（${recovered.size}）",
                    message = "以下模型探针恢复正常，已重新加入可用模型列表：${recovered.joinToString("、")}",
                    emailEnabled = s.notifyRecoveredModel,
                )
            }
            runCatching {
                controller.engine.scheduler.addLog(nowMillis(), if (removed.isEmpty()) "INFO" else "WARN", "automation", "系统", summary)
            }
            return report
        } finally {
            status = status.copy(runningTask = null)
            updateNextSchedule()
            runMutex.unlock()
        }
    }

    private suspend fun probeOne(target: ProbeTarget, cfg: com.abzmdbzb.chat.core.model.GatewayConfig, timeoutMs: Long): ProbeOne {
        val provider = cfg.providers.firstOrNull { it.id == target.providerId && it.enabled }
            ?: cfg.providers.firstOrNull { it.enabled && target.modelId in it.models }
            ?: return ProbeOne(target, ModelProbeResult(false, 0, "渠道已禁用或配置缺失", 0), ProbeOne.Kind.TRANSIENT)
        val keys = provider.keys.filter { it.enabled && it.apiKey.isNotBlank() }
        if (keys.isEmpty()) {
            return ProbeOne(target, ModelProbeResult(false, 0, "没有可用密钥", 0), ProbeOne.Kind.TRANSIENT)
        }
        val startIdx = (target.modelId.hashCode() and Int.MAX_VALUE) % keys.size
        var res = controller.engine.probeModel(provider, keys[startIdx], target.modelId, timeoutMs)
        val retryOtherKey = res.statusCode in listOf(401, 403, 429) ||
            (res.statusCode == 404 && !isMissingError(res.statusCode, res.message))
        if (!res.success && retryOtherKey && keys.size > 1) {
            val alt = keys[(startIdx + 1) % keys.size]
            res = controller.engine.probeModel(provider, alt, target.modelId, timeoutMs)
        }
        val kind = when {
            res.success -> ProbeOne.Kind.SUCCESS
            isMissingError(res.statusCode, res.message) -> ProbeOne.Kind.MISSING
            else -> ProbeOne.Kind.TRANSIENT
        }
        return ProbeOne(target, res, kind)
    }

    /** 拉取并规范化某一渠道上游 /models 的模型 ID 集合；失败或无有效列表时返回 null。 */
    private suspend fun upstreamListedIds(provider: ProviderConfig): Set<String>? {
        val keys = provider.keys.filter { it.enabled && it.apiKey.isNotBlank() }
        if (keys.isEmpty()) return null
        for (key in keys.take(3)) {
            val res = controller.engine.fetchUpstreamModelsBody(provider, key, timeoutMs = 15_000L)
            val body = res.getOrNull()
            if (body == null) {
                val err = res.exceptionOrNull()?.message.orEmpty()
                val retryable = err.contains("HTTP 401") || err.contains("HTTP 403") || err.contains("HTTP 429")
                if (!retryable) return null
                continue
            }
            val ids = runCatching { ModelMetaParser.parseIds(provider.protocol, body) }.getOrNull()
            if (ids.isNullOrEmpty()) return null
            val stripPrefix = provider.upstreamModelStripPrefix.trim()
            return ids.map { raw ->
                when {
                    stripPrefix.isEmpty() -> raw
                    raw.startsWith(stripPrefix) -> raw
                    else -> stripPrefix + raw
                }
            }.toSet()
        }
        return null
    }

    private fun isMissingError(statusCode: Int, message: String): Boolean {
        if (statusCode == 410) return true
        val m = message.lowercase()
        // 不能把任意 404 都当成模型下架：上游网关/账户级 404（如 NVIDIA 的
        // "Function '...': Not found for account '...'" 或路由 404）不代表模型已从列表移除。
        return listOf(
            "model not found", "model_not_found", "unknown model", "invalid model",
            "no such model", "unsupported model", "model is not available",
            "not a valid model", "model has been deprecated", "model is not found",
            "model does not exist", "model no longer exists", "model has been removed",
            "模型不存在", "模型未找到", "模型已下线", "不支持的模型",
        ).any { m.contains(it) }
    }

    // ------------------------------------------------------------------
    // 能力自学习（由引擎失败回调触发）
    // ------------------------------------------------------------------

    fun onUpstreamError(model: String, errorText: String, statusCode: Int) {
        if (model.isBlank() || (statusCode != 400 && statusCode != 422)) return
        val kind = CapabilityLearner.detectDenialKind(errorText) ?: return
        var learnedTitle: String? = null
        var learnedMessage = ""
        synchronized(lock) {
            val now = nowMillis()
            val raw = records[model] ?: ModelCapabilityRecord(modelId = model, firstSeenAt = now, lastSeenAt = now)
            if (raw.source == "manual" && raw.capability(kind, now) != null) return
            // 自学习结论 7 天过期：过期后清空历史计数重新学习
            val expired = raw.learnedAt > 0 && now - raw.learnedAt > CapabilityLearner.LEARNED_TTL_MS
            val cur0 = if (expired) raw.copy(learnedCaps = emptyMap(), denialCounts = emptyMap(), learnedAt = 0L, denialLastAt = 0L) else raw
            // 拒绝计数 24h 窗口：窗口外重新计数
            val windowExpired = cur0.denialLastAt > 0 && now - cur0.denialLastAt > CapabilityLearner.DENIAL_WINDOW_MS
            val cur = if (windowExpired) cur0.copy(denialCounts = emptyMap()) else cur0
            val hits = (cur.denialCounts[kind] ?: 0) + 1
            val learned = cur.learnedCaps.toMutableMap()
            var changed = false
            if (hits >= CapabilityLearner.DENIAL_THRESHOLD && learned[kind] != false) {
                learned[kind] = false
                changed = true
                learnedTitle = "能力自学习：$model 不支持 $kind"
                learnedMessage = "$model 已累计 $hits 次被上游明确拒绝 $kind，已自动标记为不支持（7 天内有效，人工配置可覆盖）"
            }
            records[model] = cur.copy(
                denialCounts = cur.denialCounts + (kind to hits),
                denialLastAt = now,
                learnedCaps = learned,
                learnedAt = if (changed) now else cur.learnedAt,
                lastSeenAt = now,
            )
            if (changed || windowExpired || expired) persistLocked()
        }
        val title = learnedTitle
        if (title != null) {
            refreshStatusCounts()
            notifyEvent(
                level = "WARN",
                title = title,
                message = learnedMessage,
                emailEnabled = controller.serverSettings.smtpHost.isNotBlank() &&
                    (controller.serverSettings.notifyEmail.isNotBlank() || controller.serverSettings.smtpUser.isNotBlank()),
            )
        }
    }

    /**
     * 该模型成功用过某项能力（tools / vision / video / audio）：
     * 清零对应拒绝计数并撤销自学习「不支持」结论，避免上游升级后模型被永久排除。
     */
    fun onUpstreamSuccess(model: String, usedKinds: Set<String>) {
        val why = usedKinds.filter { it.isNotBlank() }
        if (model.isBlank() || why.isEmpty()) return
        var resetKinds: List<String> = emptyList()
        synchronized(lock) {
            val now = nowMillis()
            val cur = records[model] ?: return
            val counts = cur.denialCounts.toMutableMap()
            val learned = cur.learnedCaps.toMutableMap()
            val reset = mutableListOf<String>()
            for (kind in why) {
                val hadDenial = (counts[kind] ?: 0) > 0
                val hadLearned = learned[kind] == false
                if (!hadDenial && !hadLearned) continue
                counts.remove(kind)
                learned.remove(kind)
                reset.add(kind)
            }
            if (reset.isEmpty()) return
            resetKinds = reset
            val learnedExpired = cur.learnedAt > 0 && now - cur.learnedAt > CapabilityLearner.LEARNED_TTL_MS
            records[model] = cur.copy(
                denialCounts = counts,
                learnedCaps = if (learnedExpired) emptyMap() else learned,
                learnedAt = if (learnedExpired || learned.isEmpty()) 0L else cur.learnedAt,
                vision = cur.vision ?: true.takeIf { "vision" in reset },
                tools = cur.tools ?: true.takeIf { "tools" in reset },
                lastSeenAt = now,
            )
            persistLocked()
        }
        refreshStatusCounts()
        val msg = "$model 成功使用 ${resetKinds.joinToString("/")}，已清零拒绝计数并撤销自学习限制"
        runCatching { controller.engine.scheduler.addLog(nowMillis(), "INFO", "automation", "系统", "能力自学习复位：$msg") }
    }

    // ------------------------------------------------------------------
    // 通知 & 邮件
    // ------------------------------------------------------------------

    private fun smtpConfig(s: ServerHttpSettings): SmtpConfig = SmtpConfig(
        host = s.smtpHost.trim(),
        port = s.smtpPort.coerceIn(1, 65535),
        user = s.smtpUser.trim(),
        password = s.smtpPassword,
        from = s.smtpFrom.trim(),
        recipient = s.notifyEmail.trim(),
        security = s.smtpSecurity.trim().lowercase(),
    )

    private fun notifyEvent(level: String, title: String, message: String, emailEnabled: Boolean) {
        val now = nowMillis()
        val item = AutomationNotification(id = newId("ntf"), time = now, level = level, title = title, message = message)
        val updated = (listOf(item) + notifications).take(200)
        notifications = updated
        runCatching { store.saveNotifications(updated) }
        refreshStatusCounts()
        val s = controller.serverSettings
        val cfg = smtpConfig(s)
        if (emailEnabled && cfg.configured) {
            scope.launch {
                val res = SmtpNotifier().send(
                    cfg = cfg,
                    subject = "[YunRuan Gateway] $title",
                    body = buildString {
                        appendLine(message)
                        appendLine()
                        appendLine("时间：${formatTime(now)}")
                        appendLine("网关：${s.host}:${s.port}")
                    },
                )
                if (res.isSuccess) {
                    notifications = notifications.map {
                        if (it.id == item.id) it.copy(emailed = true, emailError = null) else it
                    }
                    runCatching { store.saveNotifications(notifications) }
                } else {
                    val err = res.exceptionOrNull()?.message ?: "未知错误"
                    notifications = notifications.map {
                        if (it.id == item.id) it.copy(emailed = false, emailError = err.take(200)) else it
                    }
                    runCatching { store.saveNotifications(notifications) }
                    runCatching {
                        controller.engine.scheduler.addLog(nowMillis(), "WARN", "automation", "系统", "通知邮件发送失败：$err")
                    }
                }
            }
        }
    }

    suspend fun sendTestEmail(): Result<Unit> {
        val s = controller.serverSettings
        val cfg = smtpConfig(s)
        if (!cfg.configured) return Result.failure(IllegalStateException("请先填写 SMTP 服务器和收件邮箱并保存"))
        val res = SmtpNotifier().send(
            cfg = cfg,
            subject = "[YunRuan Gateway] 测试邮件",
            body = "这是一封来自 YunRuan Gateway（${controller.serverSettings.host}:${controller.serverSettings.port}）的测试邮件。\n如果收到本邮件，说明 SMTP 通知配置可用。\n\n时间：${formatTime(nowMillis())}",
        )
        if (res.isSuccess) {
            notifyEvent("INFO", "测试邮件已发送", "已向 ${cfg.recipient} 发送测试邮件", emailEnabled = false)
        }
        return res
    }
}