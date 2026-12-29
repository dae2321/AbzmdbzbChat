package com.abzmdbzb.chat.server

import com.abzmdbzb.chat.core.model.GatewayConfig
import com.abzmdbzb.chat.core.model.ProviderConfig
import com.abzmdbzb.chat.core.net.HttpRequest
import com.abzmdbzb.chat.core.net.HttpTransport
import com.abzmdbzb.chat.core.net.createHttpTransport
import com.abzmdbzb.chat.core.store.nowMillis
import com.abzmdbzb.chat.core.store.readTextFile
import com.abzmdbzb.chat.core.store.writeAtomicTextFile
import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.firstOrNull
import com.abzmdbzb.chat.core.engine.AttemptRoute
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

internal fun probeOutput(line: String): Boolean = runCatching {
    val obj = Json.parseToJsonElement(line.trim().removePrefix("data:").trim()).jsonObject
    "error" !in obj && obj["choices"]!!.jsonArray.any { choice ->
        val msg = (choice.jsonObject["delta"] ?: choice.jsonObject["message"])!!.jsonObject
        listOf("content", "reasoning_content", "reasoning").any {
            (msg[it] as? JsonPrimitive)?.contentOrNull?.isNotBlank() == true
        } || msg["tool_calls"]?.jsonArray?.any { call ->
            val fn = call.jsonObject["function"]!!.jsonObject
            listOf("name", "arguments").any { !fn[it]?.jsonPrimitive?.contentOrNull.isNullOrBlank() }
        } == true
    }
}.getOrDefault(false)

internal class NodeRank {
    private val samples = LinkedHashMap<Pair<String, String>, Pair<Long, Long>>()
    private val busy = mutableMapOf<String, Int>()
    fun begin(node: String) { busy[node] = (busy[node] ?: 0) + 1 }
    fun end(node: String) {
        val left = busy.getValue(node) - 1
        if (left == 0) busy.remove(node) else busy[node] = left
    }
    private fun recent(model: String, node: String, now: Long) =
        samples[model to node]?.takeIf { now - it.second in 0L..1800000L }?.first

    fun sample(model: String, node: String, ms: Long, now: Long) {
        val old = recent(model, node, now) ?: ms
        samples.remove(model to node)
        samples[model to node] = (old + ms * 2) / 3 to now
        if (samples.size > 1024) samples.remove(samples.keys.first())
    }

    fun pick(model: String, options: Map<String, Long>, now: Long) =
        options.minByOrNull { (node, baseline) ->
            (recent(model, node, now) ?: baseline) * (1.0 + (busy[node] ?: 0) * 0.35)
        }?.key
}

@Serializable
data class ModelRouteAssignment(
    val modelId: String,
    val mode: String = "direct",
    val isDirect: Boolean = true,
    val nodeName: String = "DIRECT",
    val latencyMs: Long = -1,
    val healthy: Boolean = true,
    val slot: Int = -1,
    val note: String = "",
    val updatedAt: Long = 0L,
)

@Serializable
internal data class ModelProxyRoutesFile(
    val assignments: Map<String, ModelRouteAssignment> = emptyMap(),
    val modelSlots: Map<String, Int> = emptyMap(),
    val goodNodes: Map<String, List<String>> = emptyMap(),
)

data class ModelNodeTestOutcome(
    val nodeName: String,
    val ok: Boolean,
    val ttfbMs: Long,
    val message: String = "",
)

/**
 * 按模型直连/节点择优优化器：
 * - NIM：默认直连优先（直连可用且延迟达标直接走直连）；直连失败或过慢时，
 *   先用 mihomo 延迟测试初筛候选节点，再用真实推理请求在独立测速槽位上精测，
 *   把最快可用节点绑定到该模型专属 slot（不同模型可同时用不同节点）。
 * - 节点切换只影响之后新建的连接（代际递增产生新传输层），进行中的流式请求继续走旧节点直到自然结束。
 * - AMD：直连优先（避免境外代理出口被 TLS 拦截）；仅当直连出现纯网络错误时才尝试已验证可连 AMD 的代理节点。
 * - Agnes：返回 null 交给渠道原 proxyUrl（保持现有 7897 配置不动）。
 */
class ModelProxyOptimizer(
    private val dataDir: String,
    private val proxyManager: MihomoProxyManager,
    private val configProvider: () -> GatewayConfig,
    private val transportFactory: (String) -> HttpTransport = { proxy -> if (proxy.isBlank()) createHttpTransport() else createHttpTransport(proxy) },
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }
    private val routesFile = File(dataDir, "proxy_routes.json")
    private val lock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val optimizeMutex = Mutex()
    private val settingsMutex = Mutex()

    private var started = false
    private val assignments = LinkedHashMap<String, ModelRouteAssignment>()
    private val modelSlots = HashMap<String, Int>()
    private val slotOwners = HashMap<Int, String>()
    private val goodNodes = HashMap<String, MutableList<String>>()
    private val slotGenerations = HashMap<Int, Long>()
    private val transports = HashMap<String, HttpTransport>()
    private val directTransport: HttpTransport by lazy { transportFactory("") }
    private val lastFailureOptimizeAt = HashMap<String, Long>()
    /** 模型维度节点失败冷却：key = "model|node"，冷却期内不再被选为最优节点。 */
    private val failedNodeUntil = HashMap<String, Long>()
    private val dirtyModels = LinkedHashSet<String>()
    private var cycleCounter = 0

    private fun nodeFailKey(modelId: String, nodeName: String): String = "$modelId|$nodeName"

    private fun markNodeFailed(modelId: String, nodeName: String, now: Long) {
        synchronized(lock) {
            failedNodeUntil[nodeFailKey(modelId, nodeName)] = now + NODE_FAILURE_COOLDOWN_MS
            // 顺手清理过期条目，避免长期运行无限增长
            if (failedNodeUntil.size > 512) {
                val it = failedNodeUntil.entries.iterator()
                while (it.hasNext()) if (it.next().value <= now) it.remove()
            }
        }
    }

    private fun isNodeFailed(modelId: String, nodeName: String, now: Long = nowMillis()): Boolean =
        synchronized(lock) {
            val until = failedNodeUntil[nodeFailKey(modelId, nodeName)]
            until != null && until > now
        }

    @Volatile var runningTask: String? = null
        private set
    @Volatile var lastOptimizeAt: Long = 0L
        private set
    @Volatile var lastSubscriptionRefreshAt: Long = 0L
        private set
    @Volatile var lastError: String? = null
        private set
    @Volatile var balancedNode: String = ""
        private set
    @Volatile var balancedNodeLatencyMs: Long = -1L
        private set

    init {
        runCatching {
            val t = readTextFile(routesFile.absolutePath) ?: return@runCatching
            val saved = json.decodeFromString(ModelProxyRoutesFile.serializer(), t)
            synchronized(lock) {
                assignments.putAll(saved.assignments)
                lastOptimizeAt = (assignments.values.maxOfOrNull { it.updatedAt } ?: 0L).coerceAtMost(nowMillis())
                modelSlots.putAll(saved.modelSlots)
                for ((m, s) in modelSlots) slotOwners[s] = m
                saved.goodNodes.forEach { (k, v) -> goodNodes[k] = v.toMutableList() }
            }
        }
    }

    fun snapshotAssignments(): List<ModelRouteAssignment> = synchronized(lock) {
        val curModels = configProvider().providers.flatMap { p -> p.models.map { p to it } }
        val known = LinkedHashSet<String>()
        val out = ArrayList<ModelRouteAssignment>()
        // 先列 NIM/AMD 官方渠道当前模型（Agnes 保持原代理不纳入动态列表），再列历史分配
        for ((p, m) in curModels) {
            val ch = LegacyBridge.officialChannel(p)
            if (ch != "nvidia" && ch != "amd") continue
            if (known.add(m)) {
                out.add(assignments[m] ?: ModelRouteAssignment(
                    modelId = m, mode = "direct", isDirect = true,
                    nodeName = if (LegacyBridge.officialChannel(p) == "amd") "DIRECT" else "待检测",
                    note = "等待首次自动择优（或手动指定）",
                ))
            }
        }
        for ((m, a) in assignments) if (known.add(m)) out.add(a)
        out
    }

    private fun persistLocked() {
        runCatching {
            writeAtomicTextFile(
                routesFile.absolutePath,
                json.encodeToString(ModelProxyRoutesFile.serializer(), ModelProxyRoutesFile(assignments.toMap(), modelSlots.toMap(), goodNodes.toMap())),
            )
        }
    }

    fun start() {
        if (started) return
        started = true
        scope.launch {
            while (isActive) {
                val s = proxyManager.currentSettings()
                if (!s.enabled) {
                    delay(5_000)
                    continue
                }
                try {
                    val boot = proxyManager.ensureStarted(fallbackDownloadProxy())
                    if (boot.isSuccess) {
                        val now = nowMillis()
                        if (now - lastSubscriptionRefreshAt >= s.subscriptionIntervalSec.coerceIn(600, 86400) * 1000L) {
                            lastSubscriptionRefreshAt = now
                            proxyManager.refreshSubscription()
                        }
                        if (now - lastOptimizeAt >= s.optimizeIntervalSec.coerceIn(120, 21600) * 1000L) {
                            optimizeAllModels(force = false)
                        } else {
                            val pending = synchronized(lock) { dirtyModels.take(3).toList() }
                            for (m in pending) {
                                synchronized(lock) { dirtyModels.remove(m) }
                                optimizeSingleModel(m, force = false)
                            }
                        }
                    } else {
                        lastError = boot.exceptionOrNull()?.message ?: "mihomo 启动失败"
                    }
                } catch (e: Exception) {
                    lastError = e.message ?: e::class.simpleName
                }
                delay(15_000)
            }
        }
    }

    fun stop() {
        scope.cancel()
        runCatching { proxyManager.stop() }
    }

    private val rank = NodeRank()
    private val leased = mutableSetOf<Int>()
    private val probeQueue = ArrayBlockingQueue<Int>(MihomoProxyManager.PROBE_SLOTS).apply {
        repeat(MihomoProxyManager.PROBE_SLOTS) { offer(it) }
    }

    internal suspend fun routeForAttempt(provider: ProviderConfig, model: String): AttemptRoute? {
        val settings = proxyManager.currentSettings()
        if (!settings.enabled || settings.policyMode != "per_model" || !proxyManager.isRunning ||
            LegacyBridge.officialChannel(provider) != "nvidia" ||
            settings.modelOverrides[model] in setOf("node", "direct")) return null
        val skipped = mutableSetOf<String>()
        while (true) {
            val (node, slot) = synchronized(lock) {
                val a = assignments[model]
                val options = linkedMapOf<String, Long>()
                val base = a?.latencyMs?.takeIf { it > 0 } ?: 4000L
                if (a?.healthy == true) options[a.nodeName] = base
                goodNodes[model].orEmpty().forEachIndexed { i, name ->
                    options.putIfAbsent(name, base + 500L * (i + 1))
                }
                val now = nowMillis()
                options.keys.removeAll { it in skipped || isNodeFailed(model, it, now) }
                if (options.isEmpty()) {
                    goodNodes.values.flatten().groupingBy { it }.eachCount().entries.sortedByDescending { it.value }
                        .filter { it.value >= 2 && it.key !in skipped && !isNodeFailed(model, it.key, now) }
                        .take(5).forEach { options[it.key] = 6000L }
                }
                val name = rank.pick(model, options, now)
                if (name == null) {
                    // 全部历史节点都在冷却或尚未测出可用节点：触发一次后台重测，
                    // 避免后续重试一直回落到默认直连（可能正是故障路径）而反复首段超时。
                    scheduleFailureOptimize(model)
                    return null
                }
                val index = if (name == "DIRECT") -1 else
                    (MihomoProxyManager.MODEL_SLOTS - 1 downTo 0).firstOrNull { it !in slotOwners && it !in leased }
                        ?: return null
                if (index >= 0) leased.add(index)
                rank.begin(name)
                name to index
            }
            fun release(ms: Long?, failed: Boolean) {
                synchronized(lock) {
                    leased.remove(slot)
                    rank.end(node)
                    if (failed) markNodeFailed(model, node, nowMillis())
                    else if (ms != null) rank.sample(model, node, ms, nowMillis())
                }
            }
            var handedOff = false
            try {
                val transport = if (slot < 0) directTransport else {
                    val url = proxyManager.proxyUrlForSlot(slot)
                    if (url == null || !proxyManager.setGroupNode(MihomoProxyManager.modelSlotGroup(slot), node)) {
                        skipped.add(node)
                        continue
                    }
                    transportFactory(url)
                }
                val route = AttemptRoute(transport, ::release)
                handedOff = true
                return route
            } finally {
                if (!handedOff) release(null, false)
            }
        }
    }

    fun transportForModel(provider: ProviderConfig, model: String): HttpTransport? {
        val s = proxyManager.currentSettings()
        if (!s.enabled) return null
        val ch = LegacyBridge.officialChannel(provider) ?: return null
        // Agnes 保持渠道自己的 proxyUrl（如现有 7897）不动
        if (ch == "agnes") return null
        if (ch == "amd") {
            // AMD 直连优先：只有显式标记为非直连的临时网络故障兜底时才走代理，否则强制直连
            val a = synchronized(lock) { assignments[model] }
            if (a != null && !a.isDirect && a.slot >= 0 && proxyManager.isRunning) {
                return slotTransport(a.slot)
            }
            return directTransport
        }
        // NIM：内置代理运行中按分配走（直连显式走 directTransport，节点走专属 slot）；未分配/内核未就绪回退渠道配置
        val a = synchronized(lock) { assignments[model] } ?: return null
        if (!proxyManager.isRunning) return null
        if (a.isDirect) return directTransport
        if (a.slot < 0) return directTransport
        return slotTransport(a.slot)
    }

    private fun slotTransport(slot: Int): HttpTransport {
        val proxyUrl = proxyManager.proxyUrlForSlot(slot) ?: return directTransport
        val gen = synchronized(lock) { slotGenerations[slot] ?: 0L }
        val key = "$proxyUrl@$gen"
        return synchronized(transports) {
            transports.getOrPut(key) { transportFactory(proxyUrl) }
        }
    }

    private fun fallbackDownloadProxy(): String =
        configProvider().providers.firstOrNull { it.proxyUrl.isNotBlank() && LegacyBridge.officialChannel(it) != "nvidia" }?.proxyUrl.orEmpty()

    private fun modelProvider(modelId: String): ProviderConfig? =
        configProvider().providers.firstOrNull { p ->
            p.enabled && (modelId in p.models || LegacyBridge.officialChannel(p) != null) &&
                (modelId in p.models)
        } ?: configProvider().providers.firstOrNull { p -> p.enabled && modelId.startsWith(p.upstreamModelStripPrefix) && LegacyBridge.officialChannel(p) == "nvidia" }

    // ------------------------------------------------------------------
    // 择优主流程
    // ------------------------------------------------------------------

    suspend fun optimizeAllModels(force: Boolean = true): String {
        if (!optimizeMutex.tryLock()) return "已有节点择优任务正在运行"
        runningTask = "自动择优检测中"
        lastError = null
        try {
            val s = proxyManager.currentSettings()
            if (!s.enabled) return "内置代理未启用"
            proxyManager.ensureStarted(fallbackDownloadProxy()).getOrElse { throw it }
            var nodes = proxyManager.listNodes()
            if (nodes.isEmpty()) {
                runCatching { proxyManager.refreshSubscription() }
                nodes = proxyManager.listNodes()
            }
            if (nodes.isEmpty()) {
                lastError = "订阅未返回可用节点"
                lastOptimizeAt = nowMillis()
                return lastError ?: ""
            }

            val cfg = configProvider()
            val nvidiaProviders = cfg.providers.filter { it.enabled && LegacyBridge.officialChannel(it) == "nvidia" }
            val nimModels = nvidiaProviders.flatMap { it.models }.filter { LegacyBridge.isChatModel(it) }.distinct()
            val results = ArrayList<String>()
            val allFine = ArrayList<ModelNodeTestOutcome>()
            cycleCounter++
            val cycle = cycleCounter

            // 最多 2 个模型并行，避免同时打爆上游限流
            val gate = Semaphore(2)
            val perModel = kotlinx.coroutines.coroutineScope {
                nimModels.map { m ->
                    async {
                        gate.withPermit {
                            runCatching { optimizeNimModelInternal(m, nodes, cycle, force) { allFine.add(it) } }
                                .getOrElse { "${m}：异常 ${it.message?.take(50)}" }
                        }
                    }
                }.map { it.await() }
            }
            results.addAll(perModel.filter { it.isNotBlank() })
            updateBalancedNode(allFine, nodes.map { it.name })

            // 定期复测 AMD 已标记为临时代理兜底的模型：直连一旦恢复立即切回直连
            val amdProxied = synchronized(lock) {
                assignments.values.filter { !it.isDirect && it.note.contains("AMD") }.map { it.modelId }
            }
            for (am in amdProxied) {
                val p = modelProvider(am) ?: continue
                if (LegacyBridge.officialChannel(p) != "amd") continue
                val direct = testModelDirect(p, am, 12_000L)
                if (direct.ok) {
                    releaseModelToDirect(am, "AMD 直连恢复（${direct.ttfbMs}ms），已切回直连")
                }
            }

            lastOptimizeAt = nowMillis()
            val nimDirect = synchronized(lock) { nimModels.count { assignments[it]?.isDirect != false } }
            val summary = "择优完成：检测 ${nimModels.size} 个 NIM 模型，当前直连 $nimDirect 个，走节点 ${nimModels.size - nimDirect} 个"
            lastError = null
            return summary
        } catch (e: Exception) {
            lastError = e.message ?: e::class.simpleName
            return "择优失败：${lastError}"
        } finally {
            runningTask = null
            optimizeMutex.unlock()
        }
    }

    private suspend fun optimizeSingleModel(modelId: String, force: Boolean) {
        val p = modelProvider(modelId)
        if (p == null) return
        when (LegacyBridge.officialChannel(p)) {
            "nvidia" -> {
                if (!proxyManager.isRunning) proxyManager.ensureStarted(fallbackDownloadProxy())
                val nodes = proxyManager.listNodes().ifEmpty {
                    runCatching { proxyManager.refreshSubscription() }
                    proxyManager.listNodes()
                }
                if (nodes.isEmpty()) return
                val fine = ArrayList<ModelNodeTestOutcome>()
                optimizeNimModelInternal(modelId, nodes, System.currentTimeMillis().toInt(), force) { fine.add(it) }
                updateBalancedNode(fine, nodes.map { it.name })
            }
            "amd" -> optimizeAmdNetworkFallback(p, modelId)
        }
    }

    private suspend fun optimizeNimModelInternal(
        modelId: String,
        nodes: List<ProxyNodeInfo>,
        cycle: Int,
        force: Boolean,
        recordFine: (ModelNodeTestOutcome) -> Unit,
    ): String {
        val provider = modelProvider(modelId) ?: return ""
        val settings = proxyManager.currentSettings()
        val overrideMode = settings.modelOverrides[modelId] ?: "auto"
        when (overrideMode) {
            "direct" -> {
                releaseModelToDirect(modelId, "手动指定直连")
                return "$modelId：手动直连"
            }
            "node" -> {
                val manual = settings.manualNodes[modelId].orEmpty()
                if (manual.isNotBlank()) {
                    bindModelToNode(modelId, manual, -1L, "手动指定节点")
                    return "$modelId：手动节点 $manual"
                }
            }
        }

        val directTimeout = (settings.directMaxLatencyMs + 3000).coerceIn(6000, 20_000)
        val direct = testModelDirect(provider, modelId, directTimeout)
        if (direct.ok && direct.ttfbMs <= settings.directMaxLatencyMs) {
            releaseModelToDirect(modelId, "直连可用且快（${direct.ttfbMs}ms），直连优先", direct.ttfbMs)
            return "$modelId：直连 ${direct.ttfbMs}ms"
        }

        // 直连失败或过慢 -> 选节点
        if (!proxyManager.isRunning) {
            return "$modelId：直连未通过且内核未运行"
        }

        val usableNodes = nodes.filterNot { isNodeFailed(modelId, it.name) }.ifEmpty { nodes }
        val nodeNames = usableNodes.map { it.name }
        val candidates = pickCoarseCandidates(modelId, nodeNames, cycle)
        val coarse = kotlinx.coroutines.coroutineScope {
            val sem = Semaphore(8)
            candidates.map { n ->
                async {
                    sem.withPermit {
                        n to proxyManager.delayTest(n, "https://integrate.api.nvidia.com", 4500)
                    }
                }
            }.map { it.await() }
        }
        val aliveSorted = coarse.filter { it.second > 0 }.sortedBy { it.second }
        val fineList = LinkedHashSet<String>()
        for ((n, _) in aliveSorted.take(8)) fineList.add(n)
        // 历史表现好的节点若通过延迟初筛则优先纳入精测
        for (n in coarse.filter { (k, d) -> d > 0 && synchronized(lock) { goodNodes[modelId]?.contains(k) == true } }.take(2).map { it.first }) {
            fineList.add(n)
        }
        if (fineList.isEmpty()) {
            // 延迟探测全被挡时仍抽前 6 个节点试真实请求，避免 HTTP ping 假阴性漏掉可用节点
            candidates.take(6).forEach { fineList.add(it) }
        }

        val fineResults = testNodesOnModel(provider, modelId, fineList.take(10).toList(), settings.modelTestTimeoutMs)
        fineResults.forEach { recordFine(it) }
        val working = fineResults.filter { it.ok }.sortedBy { it.ttfbMs }

        // 更新该模型的历史好节点记录
        if (working.isNotEmpty()) {
            synchronized(lock) {
                working.forEach { rank.sample(modelId, it.nodeName, it.ttfbMs, nowMillis()) }
                val list = goodNodes.getOrPut(modelId) { mutableListOf() }
                for (w in working.sortedBy { it.ttfbMs }.map { it.nodeName }.reversed()) {
                    list.remove(w)
                    list.add(0, w)
                }
                while (list.size > 5) list.removeAt(list.size - 1)
            }
        }

        if (working.isEmpty()) {
            synchronized(lock) {
                val prev = assignments[modelId]
                if (prev == null || !prev.healthy) {
                    assignments[modelId] = ModelRouteAssignment(
                        modelId = modelId, mode = "auto",
                        isDirect = prev?.isDirect ?: true, nodeName = prev?.nodeName ?: "DIRECT",
                        latencyMs = direct.ttfbMs.takeIf { it > 0 } ?: -1,
                        healthy = false, slot = prev?.slot ?: -1,
                        note = "直连未通过（${direct.message}），本轮抽样节点均未通，等待下轮",
                        updatedAt = nowMillis(),
                    )
                    persistLocked()
                } else {
                    assignments[modelId] = prev.copy(healthy = false, note = "节点复测暂不可用，保留上次节点 ${prev.nodeName} 等待下轮", updatedAt = nowMillis())
                    persistLocked()
                }
            }
            return "$modelId：候选节点均未通"
        }

        val winner: ModelNodeTestOutcome = if (settings.policyMode == "balanced_single" && balancedNode.isNotBlank()) {
            working.firstOrNull { it.nodeName == balancedNode } ?: working.first()
        } else {
            working.first()
        }
        val reason = if (direct.ok) "直连较慢（${direct.ttfbMs}ms）" else "直连不可用（${direct.message.take(30)}）"
        bindModelToNode(modelId, winner.nodeName, winner.ttfbMs, "$reason，已选最优节点（${winner.ttfbMs}ms）")
        return "$modelId：节点 ${winner.nodeName.take(18)} ${winner.ttfbMs}ms"
    }

    private fun pickCoarseCandidates(modelId: String, allNodes: List<String>, cycle: Int): List<String> {
        if (allNodes.size <= 20) return allNodes
        val out = LinkedHashSet<String>()
        synchronized(lock) { goodNodes[modelId].orEmpty().take(5).forEach { if (it in allNodes) out.add(it) } }
        // 轮换起点抽样，覆盖不同地区与线路
        val step = (allNodes.size / 16).coerceAtLeast(1)
        var idx = (cycle * 7) % allNodes.size
        var count = 0
        while (out.size < 18 && count < allNodes.size * 2) {
            out.add(allNodes[idx % allNodes.size])
            idx += step
            count++
        }
        allNodes.forEach { if (out.size < 20) out.add(it) }
        return out.toList()
    }

    private fun updateBalancedNode(fine: List<ModelNodeTestOutcome>, allNodeNames: List<String>) {
        // 综合最均衡：本轮成功次数多且平均延迟低；无本轮样本时回退当前最常用好节点
        if (fine.isEmpty()) return
        val grouped = fine.groupBy { it.nodeName }
        val best = grouped.values.mapNotNull { list ->
            val ok = list.filter { it.ok }
            if (ok.isEmpty()) return@mapNotNull null
            val score = ok.map { it.ttfbMs }.average() - (ok.size - 1) * 150.0
            val name = list.first().nodeName
            name to score
        }.minByOrNull { it.second }
        if (best != null) {
            balancedNode = best.first
            balancedNodeLatencyMs = grouped[best.first]?.filter { it.ok }?.map { it.ttfbMs }?.average()?.toLong() ?: -1
        }
    }

    private suspend fun testNodesOnModel(
        provider: ProviderConfig,
        modelId: String,
        candidates: List<String>,
        timeoutMs: Long,
    ): List<ModelNodeTestOutcome> = withContext(Dispatchers.IO) {
        val queue = probeQueue
        kotlinx.coroutines.coroutineScope {
            candidates.map { node ->
                async {
                    val idx = queue.poll(30, TimeUnit.SECONDS) ?: return@async ModelNodeTestOutcome(node, false, -1, "测速槽位繁忙")
                    try {
                        val slot = MihomoProxyManager.MODEL_SLOTS + idx
                        val group = MihomoProxyManager.probeSlotGroup(idx)
                        val okSwitch = proxyManager.setGroupNode(group, node)
                        if (!okSwitch) return@async ModelNodeTestOutcome(node, false, -1, "节点切换失败")
                        val proxyUrl = proxyManager.proxyUrlForSlot(slot) ?: return@async ModelNodeTestOutcome(node, false, -1, "端口缺失")
                        // 每次测速独立新 HttpTransport，避免连接池复用旧节点隧道
                        val t = transportFactory(proxyUrl)
                        val outcome = runSingleChatProbe(t, provider, modelId, timeoutMs)
                        outcome.copy(nodeName = node)
                    } finally {
                        queue.offer(idx)
                    }
                }
            }.map { it.await() }
        }
    }

    private suspend fun testModelDirect(provider: ProviderConfig, modelId: String, timeoutMs: Long): ModelNodeTestOutcome =
        withContext(Dispatchers.IO) { runSingleChatProbe(directTransport, provider, modelId, timeoutMs) }

    private suspend fun runSingleChatProbe(
        transport: HttpTransport,
        provider: ProviderConfig,
        modelId: String,
        timeoutMs: Long,
    ): ModelNodeTestOutcome {
        val rawId = modelId.removePrefix(provider.upstreamModelStripPrefix.trim())
        val keys = provider.keys.filter { it.enabled && it.apiKey.isNotBlank() }
        if (keys.isEmpty()) return ModelNodeTestOutcome("", false, -1, "无可用 Key")
        val startIdx = (modelId.hashCode() and Int.MAX_VALUE) % keys.size
        val body = buildJsonObjectCompat(modelId, rawId)
        var lastMsg = ""
        for (attempt in 0 until minOf(2, keys.size)) {
            val key = keys[(startIdx + attempt) % keys.size]
            val t0 = nowMillis()
            val base = provider.baseUrl.trim().trimEnd('/') + "/chat/completions"
            val req = HttpRequest(
                url = base,
                method = "POST",
                headers = mapOf("Authorization" to "Bearer ${key.apiKey}", "Content-Type" to "application/json", "Connection" to "close"),
                body = body,
                readTimeoutMs = timeoutMs,
            )
            try {
                // 流式读取首个有效 SSE 数据块，测真实首 token/首段延迟
                val received = kotlinx.coroutines.withTimeoutOrNull(timeoutMs) {
                    transport.stream(req).firstOrNull { probeOutput(it) }
                }
                if (received != null) return ModelNodeTestOutcome("", true, nowMillis() - t0)
                lastMsg = "无首段输出或超时"
            } catch (e: kotlinx.coroutines.CancellationException) {
                if (!currentCoroutineContext().isActive) throw e
                return ModelNodeTestOutcome("", false, nowMillis() - t0, "超时")
            } catch (t: Throwable) {
                val msg = t.message ?: t::class.simpleName.orEmpty()
                val code = (t as? com.abzmdbzb.chat.core.net.HttpStatusException)?.code
                lastMsg = msg.lineSequence().firstOrNull().orEmpty().take(50)
                if (code != null && code in listOf(401, 403, 429) && attempt + 1 < minOf(2, keys.size)) continue
                return ModelNodeTestOutcome("", false, nowMillis() - t0, lastMsg)
            }
        }
        return ModelNodeTestOutcome("", false, -1, lastMsg)
    }

    private fun buildJsonObjectCompat(fullModel: String, rawModel: String): String {
        val id = if (fullModel.startsWith("amd/")) rawModel else rawModel
        return buildString {
            append("{\"model\":\"").append(escapeJson(id)).append("\",\"messages\":[{\"role\":\"user\",\"content\":\"Hi\"}],\"max_tokens\":96,\"stream\":true}")
        }
    }

    private fun escapeJson(s: String): String =
        buildString {
            for (c in s) {
                when (c) {
                    '"' -> append("\\\"")
                    '\\' -> append("\\\\")
                    '\n' -> append("\\n")
                    else -> append(c)
                }
            }
        }

    private fun releaseModelToDirect(modelId: String, note: String, latencyMs: Long = -1L) {
        synchronized(lock) {
            val prevSlot = assignments[modelId]?.slot ?: modelSlots[modelId] ?: -1
            if (prevSlot in 0 until MihomoProxyManager.MODEL_SLOTS) {
                modelSlots.remove(modelId)
                slotOwners.remove(prevSlot)
            }
            assignments[modelId] = ModelRouteAssignment(
                modelId = modelId, mode = "direct", isDirect = true, nodeName = "DIRECT",
                latencyMs = if (latencyMs > 0) latencyMs else (assignments[modelId]?.latencyMs ?: -1), healthy = true, slot = -1, note = note, updatedAt = nowMillis(),
            )
            persistLocked()
        }
    }

    private suspend fun bindModelToNode(modelId: String, nodeName: String, latencyMs: Long, note: String) {
        val slot: Int = synchronized(lock) {
            val existing = assignments[modelId]?.slot?.takeIf { it >= 0 } ?: modelSlots[modelId]
            if (existing != null && existing in 0 until MihomoProxyManager.MODEL_SLOTS) {
                existing
            } else {
                var free = (0 until MihomoProxyManager.MODEL_SLOTS).firstOrNull { it !in slotOwners && it !in leased } ?: error("没有空闲节点槽位")
                modelSlots[modelId] = free
                slotOwners[free] = modelId
                free
            }
        }
        if (proxyManager.isRunning) proxyManager.setGroupNode(MihomoProxyManager.modelSlotGroup(slot), nodeName)
        synchronized(lock) {
            slotGenerations[slot] = (slotGenerations[slot] ?: 0L) + 1
            assignments[modelId] = ModelRouteAssignment(
                modelId = modelId, mode = if (proxyManager.currentSettings().modelOverrides[modelId] == "node") "manual" else "auto",
                isDirect = false, nodeName = nodeName, latencyMs = latencyMs, healthy = true, slot = slot, note = note, updatedAt = nowMillis(),
            )
            persistLocked()
        }
    }

    private suspend fun optimizeAmdNetworkFallback(provider: ProviderConfig, modelId: String) {
        val direct = testModelDirect(provider, modelId, 15_000)
        if (direct.ok) {
            synchronized(lock) {
                assignments[modelId] = ModelRouteAssignment(modelId, "direct", true, "DIRECT", direct.ttfbMs, true, -1, "AMD 直连优先（${direct.ttfbMs}ms）", nowMillis())
                persistLocked()
            }
            return
        }
        // 直连失败时验证订阅节点能否连 AMD（仅挑少量候选实测，失败保持直连）
        val nodes = proxyManager.listNodes().map { it.name }.take(8)
        if (nodes.isNotEmpty() && proxyManager.isRunning) {
            val results = testNodesOnModel(provider, modelId, nodes, 12_000)
            val best = results.filter { it.ok }.minByOrNull { it.ttfbMs }
            if (best != null) {
                bindModelToNode(modelId, best.nodeName, best.ttfbMs, "AMD 直连网络失败，临时使用已验证可用节点（备注：AMD）")
                val a = synchronized(lock) { assignments[modelId] }
                if (a != null) synchronized(lock) { assignments[modelId] = a.copy(note = a.note + "（AMD）"); persistLocked() }
                return
            }
        }
        synchronized(lock) {
            assignments[modelId] = ModelRouteAssignment(modelId, "direct", true, "DIRECT", -1, false, -1, "AMD 直连网络异常（${direct.message}），订阅代理出口亦不可用，保持直连", nowMillis())
            persistLocked()
        }
    }

    // ------------------------------------------------------------------
    // 手动控制接口
    // ------------------------------------------------------------------

    suspend fun setModelOverride(modelId: String, mode: String, nodeName: String = ""): String {
        settingsMutex.withLock {
            proxyManager.updateSettings { s ->
                val overrides = s.modelOverrides.toMutableMap()
                val manual = s.manualNodes.toMutableMap()
                when (mode) {
                    "direct" -> overrides[modelId] = "direct"
                    "node" -> if (nodeName.isNotBlank()) {
                        overrides[modelId] = "node"
                        manual[modelId] = nodeName
                    }
                    else -> {
                        overrides.remove(modelId)
                        manual.remove(modelId)
                    }
                }
                s.copy(modelOverrides = overrides, manualNodes = manual)
            }
        }
        when (mode) {
            "direct" -> {
                val slot = synchronized(lock) { modelSlots[modelId] }
                if (slot != null) proxyManager.setGroupNode(MihomoProxyManager.modelSlotGroup(slot), "DIRECT")
                releaseModelToDirect(modelId, "手动指定直连")
                return "已将 $modelId 设为直连"
            }
            "node" -> {
                if (nodeName.isNotBlank()) {
                    val start = proxyManager.ensureStarted(fallbackDownloadProxy())
                    if (start.isFailure) return "内核未运行：${start.exceptionOrNull()?.message}"
                    bindModelToNode(modelId, nodeName, -1L, "手动指定节点：$nodeName")
                    return "已将 $modelId 绑定到节点 $nodeName"
                }
                return "未指定节点名称"
            }
            else -> {
                val s = proxyManager.currentSettings()
                if (s.enabled) scope.launch { runCatching { optimizeSingleModel(modelId, true) } }
                return "已将 $modelId 恢复为自动择优（后台检测中）"
            }
        }
    }

    suspend fun setPolicyMode(policyMode: String): String {
        if (policyMode !in setOf("per_model", "balanced_single")) return "不支持的模式：$policyMode"
        proxyManager.updateSettings { it.copy(policyMode = policyMode) }
        if (proxyManager.currentSettings().enabled) {
            scope.launch { runCatching { optimizeAllModels(force = true) } }
        }
        return if (policyMode == "balanced_single") "已切换为单节点均衡模式，正在自动选择最均衡节点" else "已切换为按模型独立择优模式"
    }

    suspend fun triggerOptimizeNow(): String {
        proxyManager.updateSettings { it.copy(enabled = true) }
        if (!started) start()
        scope.launch {
            runCatching { optimizeAllModels(force = true) }
                .onFailure { lastError = it.message }
        }
        return "已在后台开始全量择优"
    }

    suspend fun triggerRefreshSubscription(): String {
        proxyManager.updateSettings { it.copy(enabled = true) }
        if (!started) start()
        val boot = proxyManager.ensureStarted(fallbackDownloadProxy())
        if (boot.isFailure) return "mihomo 内核启动失败：${boot.exceptionOrNull()?.message}"
        return proxyManager.refreshSubscription().fold(
            onSuccess = { "订阅已更新，共 $it 个可用节点" },
            onFailure = { "订阅更新失败：${it.message}" },
        )
    }

    suspend fun triggerProxyEnable(enable: Boolean): String {
        proxyManager.updateSettings { it.copy(enabled = enable) }
        if (enable) {
            if (!started) start()
            scope.launch {
                val r = proxyManager.ensureStarted(fallbackDownloadProxy())
                if (r.isSuccess) optimizeAllModels(force = true)
                else lastError = r.exceptionOrNull()?.message
            }
            return "内置代理已开启，正在启动内核并做首轮择优"
        } else {
            proxyManager.stop()
            return "内置代理已关闭（已切回渠道自身 proxyUrl 配置）"
        }
    }

    fun notifyModelFailure(modelId: String, errorText: String, statusCode: Int) {
        scope.launch { runCatching { handleModelFailure(modelId, errorText, statusCode) } }
    }

    /**
     * 真实请求失败（首段超时 / 网络错误 / 5xx）时的即时换路：
     * 1. 把当前节点加入该模型维度的冷却名单（5 分钟）；
     * 2. 若有其它历史可用节点，立即切到下一个节点（递增 slot 代际），本次请求的后续重试马上走新节点；
     * 3. 同时后台重新择优验证（冷却期节点不会再被选中）。
     */
    suspend fun handleModelFailure(modelId: String, errorText: String, statusCode: Int) {
        val s = proxyManager.currentSettings()
        if (!s.enabled || !started) return
        val p = modelProvider(modelId) ?: return
        val ch = LegacyBridge.officialChannel(p) ?: return
        if (ch != "nvidia" && ch != "amd") return
        if (s.modelOverrides[modelId] in setOf("node", "direct")) return
        // per_model 模式由 routeForAttempt 为每次重试独立选路并冷却失败节点，
        // 不能由 handleModelFailure 直接 bindModelToNode 覆盖自动选路；但仍需触发
        // 后台重测，避免所有节点冷却后连续多次首段超时而无恢复动作。
        val perModelAuto = ch == "nvidia" && s.policyMode == "per_model" && proxyManager.isRunning
        val lower = errorText.lowercase()
        val isNetFail = statusCode == 0 || statusCode in 500..599 ||
            listOf("超时", "timeout", "timed out", "network", "连接", "connection", "ssl").any { lower.contains(it) }
        if (!isNetFail) return
        val now = nowMillis()
        val current = synchronized(lock) { assignments[modelId] }
        if (!perModelAuto && current != null && !current.isDirect && current.slot >= 0 &&
            current.nodeName.isNotBlank() && current.nodeName != "DIRECT"
        ) {
            markNodeFailed(modelId, current.nodeName, now)
            val next = synchronized(lock) {
                goodNodes[modelId].orEmpty().firstOrNull { it != current.nodeName && !isNodeFailed(modelId, it, now) }
            }
            if (next != null) {
                bindModelToNode(modelId, next, -1L, "节点 ${current.nodeName} 请求失败/超时，已自动切换")
                synchronized(lock) { lastFailureOptimizeAt[modelId] = now }
                scope.launch { runCatching { optimizeSingleModel(modelId, force = false) } }
                return
            }
        }
        scheduleFailureOptimize(modelId)
    }

    /** 请求失败或无可用节点时，按模型维度节流触发后台重新择优。 */
    private fun scheduleFailureOptimize(modelId: String) {
        val now = nowMillis()
        val runNow = synchronized(lock) {
            val last = lastFailureOptimizeAt[modelId] ?: 0L
            if (now - last < 180_000L) {
                false
            } else {
                lastFailureOptimizeAt[modelId] = now
                dirtyModels.add(modelId)
                true
            }
        }
        if (runNow) {
            scope.launch { runCatching { optimizeSingleModel(modelId, force = false) } }
        }
    }

    // Expose quick connection test for a specific node on a specific model (API manual test)
    suspend fun testSpecificNode(modelId: String, nodeName: String): ModelNodeTestOutcome {
        val p = modelProvider(modelId) ?: return ModelNodeTestOutcome(nodeName, false, -1, "模型所属渠道未找到")
        proxyManager.ensureStarted(fallbackDownloadProxy())
        val results = testNodesOnModel(p, modelId, listOf(nodeName), proxyManager.currentSettings().modelTestTimeoutMs)
        val r = results.firstOrNull() ?: ModelNodeTestOutcome(nodeName, false, -1)
        return r.copy(nodeName = nodeName)
    }

    companion object {
        /** 某节点在真实请求中失败后，该模型在此时长内不再选择该节点。 */
        private const val NODE_FAILURE_COOLDOWN_MS = 300_000L
    }
}
