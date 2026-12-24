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
 * - 定时/手动探针巡检（连续 404/模型不存在达到阈值后下线并移除可用列表，恢复后自动回归）
 * - 能力/参数元数据采集（/models 扩展字段 + 旧库快照 + 规则推断）与能力拒绝自学习
 * - 事件通知（界面列表 + SMTP 邮件）
 */
class GatewayAutomation(private val controller: ServerController) {
    private val store = ModelRegistryStore(controller.dataDir)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val runMutex = Mutex()
    private val records = LinkedHashMap<String, ModelCapabilityRecord>()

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
        val learned = list.count { r -> r.learnedCaps.any { it.value == false } }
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

    fun modelsSnapshot(): List<ModelCapabilityRecord> = synchronized(lock) {
        records.values.sortedWith(compareBy({ if (it.active) 0 else 1 }, { it.providerName }, { it.modelId }))
    }

    fun modelRecord(modelId: String): ModelCapabilityRecord? = synchronized(lock) { records[modelId] }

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
                        maxOutputTokens = base.maxOutputTokens ?: legacy?.maxOutputTokens ?: legacyMeta?.maxOutputTokens,
                        tools = base.tools ?: legacy?.tools,
                        vision = base.vision ?: legacy?.vision ?: hint.vision,
                        reasoning = if (base.reasoning == true) true else base.reasoning ?: legacy?.reasoning ?: legacyMeta?.reasoning?.supported ?: hint.reasoning,
                        reasoningSpec = mergeReasoningSpec(base.reasoningSpec, legacyMeta?.reasoning),
                        streaming = base.streaming || (legacy?.streaming ?: true),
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
                val rawParsedMeta = runCatching { ModelMetaParser.parse(body) }.getOrDefault(emptyMap())
                val parsedMeta = rawParsedMeta.mapKeys { (id, _) -> normalizeModelId(id) }
                val parsedAliases = rawParsedMeta.mapKeys { (id, _) -> normalizeModelId(id) }
                    .mapValues { (id, meta) -> meta.aliases.map(::normalizeModelId).filter { it != id } }
                val upstreamSupportedIds = ids.map { normalizeModelId(it) }
                    .filter { LegacyBridge.isSupportedModel(it) && it !in droppedIds }
                    .toSet()
                val upstreamChatIds = upstreamSupportedIds.filter { LegacyBridge.isChatModel(it) }.toSet()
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
                    val known = cleanedModels.toSet() + activeKnown
                    val newIds = upstreamChatIds.filter { it !in known }.sorted()
                    newMediaIds = upstreamSupportedIds
                        .filter { LegacyBridge.isMediaModel(it) && it !in known }
                        .sorted()
                    val restoredIds = records.values
                        .filter { it.providerId == provider.id && !it.active && it.modelId in upstreamChatIds }
                        .map { it.modelId }
                        .sorted()

                    // 上游部分模型用别名继承旧条目（如 Hy4.1-flash → Hy4-flash），
                    // 别名已有的输出上限/完整思考档位可补齐新 ID 缺失的字段。
                    fun metaWithAliases(id: String, meta: ParsedModelMeta?): ParsedModelMeta? {
                        val base = meta ?: return null
                        val aliasRecords = parsedAliases[id].orEmpty()
                            .mapNotNull { records[it] }
                            .filter { it.providerId == provider.id && it.active }
                        if (aliasRecords.isEmpty()) return base
                        var out: ParsedModelMeta = base
                        for (rec in aliasRecords) {
                            if (out.contextLength == null) out = out.copy(contextLength = rec.contextLength)
                            if (out.maxOutputTokens == null) out = out.copy(maxOutputTokens = rec.maxOutputTokens)
                            if (out.tools == null) out = out.copy(tools = rec.tools)
                            if (out.vision == null) out = out.copy(vision = rec.vision)
                            if (out.reasoning != true && rec.reasoning != null) out = out.copy(reasoning = rec.reasoning)
                            out = out.copy(reasoningSpec = mergeReasoningSpec(out.reasoningSpec, rec.reasoningSpec))
                        }
                        return out
                    }

                    for (id in newIds) {
                        val meta = metaWithAliases(id, parsedMeta[id]) ?: ModelMetaParser.heuristicFromId(id)
                        records[id] = ModelCapabilityRecord(
                            modelId = id,
                            providerId = provider.id,
                            providerName = provider.name,
                            status = "active",
                            contextLength = meta.contextLength,
                            maxOutputTokens = meta.maxOutputTokens,
                            tools = meta.tools,
                            vision = meta.vision,
                            reasoning = meta.reasoning,
                            reasoningSpec = meta.reasoningSpec,
                            aliases = parsedAliases[id].orEmpty(),
                            source = "discovered",
                            firstSeenAt = now,
                            lastSeenAt = now,
                        )
                        discoveredNew.add(id)
                        added.add(id)
                    }
                    for (id in restoredIds) {
                        val cur = records[id] ?: continue
                        records[id] = cur.copy(
                            status = "active",
                            consecutiveMisses = 0,
                            removedAt = null,
                            lastSeenAt = now,
                            lastProbeError = null,
                            providerName = provider.name,
                            aliases = parsedAliases[id].orEmpty().takeIf { it.isNotEmpty() } ?: cur.aliases,
                        )
                        recovered.add(id)
                        added.add(id)
                    }
                    // 同步已有模型的元数据（只补缺，不覆盖已学习/旧库结论）并刷新 lastSeenAt（仅 chat 模型）
                    for (id in provider.models) {
                        if (!LegacyBridge.isChatModel(id)) continue
                        val cur = records[id]
                        val meta = metaWithAliases(id, parsedMeta[id])
                        if (cur == null) {
                            val fallback = meta ?: ModelMetaParser.heuristicFromId(id)
                            records[id] = ModelCapabilityRecord(
                                modelId = id,
                                providerId = provider.id,
                                providerName = provider.name,
                                contextLength = fallback.contextLength,
                                maxOutputTokens = fallback.maxOutputTokens,
                                tools = fallback.tools,
                                vision = fallback.vision,
                                reasoning = fallback.reasoning,
                                reasoningSpec = fallback.reasoningSpec,
                                aliases = parsedAliases[id].orEmpty(),
                                source = "legacy",
                                firstSeenAt = now,
                                lastSeenAt = now,
                            )
                        } else {
                            records[id] = cur.copy(
                                lastSeenAt = now,
                                contextLength = cur.contextLength ?: meta?.contextLength,
                                maxOutputTokens = cur.maxOutputTokens ?: meta?.maxOutputTokens,
                                tools = if (meta?.tools == true) true else cur.tools ?: meta?.tools,
                                vision = if (meta?.vision == true) true else cur.vision ?: meta?.vision,
                                reasoning = if (meta?.reasoning == true) true else cur.reasoning ?: meta?.reasoning,
                                reasoningSpec = mergeReasoningSpec(cur.reasoningSpec, meta?.reasoningSpec),
                                aliases = parsedAliases[id].orEmpty().takeIf { it.isNotEmpty() } ?: cur.aliases,
                            )
                        }
                    }
                    for (id in upstreamChatIds) {
                        val cur = records[id] ?: continue
                        // 上游列表可见但没有元数据时也记录到一次 lastSeen；不改上下线
                        if (cur.providerId == provider.id && cur.active && metaEmpty(parsedMeta[id])) {
                            records[id] = cur.copy(lastSeenAt = now)
                        }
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

    private fun metaEmpty(meta: ParsedModelMeta?): Boolean =
        meta == null || (meta.contextLength == null && meta.maxOutputTokens == null && meta.tools == null &&
            meta.vision == null && meta.reasoning == null && meta.reasoningSpec == null)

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
                    when (item.kind) {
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
                                    lastProbeError = item.result.message.take(200),
                                )
                                if (cur.active) removed.add(id)
                            } else {
                                records[id] = cur.copy(
                                    consecutiveMisses = misses,
                                    lastProbeError = item.result.message.take(200),
                                )
                            }
                        }
                        ProbeOne.Kind.TRANSIENT -> {
                            errors.add("$id：${item.result.message.lineSequence().firstOrNull().orEmpty().take(100)}")
                            records[id] = cur.copy(lastProbeError = item.result.message.take(200))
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
        if (!res.success && res.statusCode in listOf(401, 403, 429) && keys.size > 1) {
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

    private fun isMissingError(statusCode: Int, message: String): Boolean {
        if (statusCode == 404 || statusCode == 410) return true
        val m = message.lowercase()
        return listOf(
            "model not found", "model_not_found", "does not exist", "unknown model",
            "invalid model", "no such model", "unsupported model", "model is not available",
            "not a valid model", "model has been deprecated", "model is not found",
        ).any { m.contains(it) }
    }

    // ------------------------------------------------------------------
    // 能力自学习（由引擎失败回调触发）
    // ------------------------------------------------------------------

    fun onUpstreamError(model: String, errorText: String, statusCode: Int) {
        if (model.isBlank()) return
        val kind = CapabilityLearner.detectDenialKind(errorText) ?: return
        var learnedTitle: String? = null
        var learnedMessage = ""
        synchronized(lock) {
            val now = nowMillis()
            val raw = records[model] ?: ModelCapabilityRecord(modelId = model, firstSeenAt = now, lastSeenAt = now)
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
                vision = if (changed && kind == "vision") false else cur.vision,
                tools = if (changed && kind == "tools") false else cur.tools,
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
                learnedCaps = learned,
                learnedAt = if (learnedExpired || learned.isEmpty()) 0L else cur.learnedAt,
                vision = if ("vision" in reset) true else cur.vision,
                tools = if ("tools" in reset) true else cur.tools,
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
                    subject = "[Abzmdbzb Gateway] $title",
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
            subject = "[Abzmdbzb Gateway] 测试邮件",
            body = "这是一封来自 Abzmdbzb Gateway（${controller.serverSettings.host}:${controller.serverSettings.port}）的测试邮件。\n如果收到本邮件，说明 SMTP 通知配置可用。\n\n时间：${formatTime(nowMillis())}",
        )
        if (res.isSuccess) {
            notifyEvent("INFO", "测试邮件已发送", "已向 ${cfg.recipient} 发送测试邮件", emailEnabled = false)
        }
        return res
    }
}