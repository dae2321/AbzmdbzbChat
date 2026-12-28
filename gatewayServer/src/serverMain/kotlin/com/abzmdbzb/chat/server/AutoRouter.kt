package com.abzmdbzb.chat.server

import com.abzmdbzb.chat.core.engine.ChatResult
import com.abzmdbzb.chat.core.engine.UpstreamAttempts
import com.abzmdbzb.chat.core.engine.AutoBatch
import com.abzmdbzb.chat.core.model.GatewayConfig
import com.abzmdbzb.chat.core.engine.ChatRequestContext
import com.abzmdbzb.chat.core.protocol.ChatDelta
import com.abzmdbzb.chat.core.store.nowMillis
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext

/** 虚拟模型 ID：自动路由 / 竞速 / 兜底。 */
const val AUTO_MODEL_ID = "auto"

private sealed interface RaceEvent {
    data class Delta(val delta: ChatDelta) : RaceEvent
    data class Done(val result: ChatResult) : RaceEvent
}

private class RaceCandidate(
    val model: String,
    val channel: Channel<RaceEvent>,
    val job: Job,
)

/**
 * Auto 智能路由：
 * - 读取旧网关 auto_route.json（preference / flagship_models / fallback_models / fallback_race / specified_model_fallback / race.keys，支持热加载）
 * - 主路由候选并发竞速（首个产出正文/推理/工具调用的候选胜出，其它候选取消且不记失败）
 * - 主路由失败后按 fallback 列表兜底（fallback_race=true 时多路竞速，否则串行）
 * - 指定模型请求失败且无任何输出时，若 specified_model_fallback=true 则无感接管到兜底候选
 */
class GatewayAutoRouter(private val controller: ServerController) {
    /** auto 竞速高级策略参数（来自 auto_route.json race.*，缺省对齐旧网关）。 */
    data class RaceTuning(
        /** 强度让赛基准窗口（秒）：首个出帧胜者在窗口内遇到更强候选出帧会让位。0 = 关闭 */
        val strengthGraceSec: Double = 0.8,
        /** 强度让赛窗口上限（秒） */
        val strengthGraceMaxSec: Double = 3.0,
        /** 慢胜者/质量让赛总宽限上限（秒）：为更强候选推迟定胜的封顶 */
        val slowWinnerGraceSec: Double = 8.0,
        /** 质量让赛开关：存在明显更强且在途可达的候选时延长等待窗口 */
        val qualityGrace: Boolean = true,
        /** 质量让赛等待预算上限（秒） */
        val qualityGraceCapSec: Double = 6.0,
        /** 首字天花板（秒）：强候选实测首字超过该值视为等不到，不为其推迟；0 = 关闭 */
        val qualityWaitCeilingSec: Double = 10.0,
    )

    data class RoutePlan(
        val main: List<String>,
        val fallback: List<String>,
        val raceEnabled: Boolean,
        val fallbackRace: Boolean,
        val specifiedFallback: Boolean,
        val source: String,
        /** AMD 主路由/兜底并发槽位上限（<=0 关闭；来自 auto_route.json race.amd_main_slots，默认 3） */
        val amdMainSlots: Int = 3,
        val raceTuning: RaceTuning = RaceTuning(),
        /** auto_route.json race.bottom_seconds：首字兜底期限（秒，0 = 不覆盖服务端竞速超时） */
        val bottomSeconds: Double = 0.0,
        val hedgeSeconds: Double = 0.0,
        val unavailable: Boolean = false,
        internal val providers: Map<String, Set<String>> = emptyMap(),
    )

    fun availableModels(): List<String> =
        controller.availableModels().map { it.first }.filter { it != AUTO_MODEL_ID }

    private fun batch(pool: List<String>, size: Int, amdSlots: Int): List<String> {
        if (amdSlots <= 0) return pool.take(size)
        var amd = 0
        return pool.asSequence().filter { !it.startsWith("amd/", true) || ++amd <= amdSlots }.take(size).toList()
    }

    fun loadPlan(config: GatewayConfig = controller.config): RoutePlan = buildPlan(config, null)

    private fun buildPlan(config: GatewayConfig, request: ModelRequest?): RoutePlan {
        val availableList = availableModels()
        val available = availableList.toSet()
        if (available.isEmpty()) {
            return RoutePlan(emptyList(), emptyList(), false, false, false, "none")
        }
        val s = controller.serverSettings
        val file = controller.legacy.loadAutoRoute()
        val data = file.data
        if (data == null) {
            // 不再内置默认路由表：未提供 auto_route.json 时 auto 不可用，由用户在客户端手动配置。
            return RoutePlan(emptyList(), emptyList(), false, false, false, "unconfigured")
        }
        val preference = data.preference.map(controller::canonicalModel).filter { it in available }
        val flagshipRaw = data.flagshipModels.map(controller::canonicalModel)
        val mainPoolRaw = if (flagshipRaw.isEmpty() || "*" in flagshipRaw) preference else flagshipRaw.filter { it in available }
        val orderedMain = LinkedHashSet<String>()
        preference.filter { it in mainPoolRaw }.forEach { orderedMain.add(it) }
        mainPoolRaw.filter { it in available }.forEach { orderedMain.add(it) }
        if (orderedMain.isEmpty()) preference.forEach { orderedMain.add(it) }

        val fallbackRaw = data.fallbackModels.map(controller::canonicalModel).filter { it in available }
        val fallbackOrdered = LinkedHashSet<String>()
        fallbackRaw.filterNot { it in orderedMain }.forEach { fallbackOrdered.add(it) }
        preference.filterNot { it in orderedMain }.forEach { fallbackOrdered.add(it) }
        if (orderedMain.isEmpty() && fallbackOrdered.isEmpty()) {
            // 文件存在但模型列表为空或已全部失效：同样视为未配置，不回退到全部可用模型。
            return RoutePlan(emptyList(), emptyList(), false, false, false, "unconfigured")
        }
        val source = "auto_route.json"

        val raceFields = data?.raceFields.orEmpty()
        fun raceNum(key: String, default: Double): Double =
            raceFields.firstOrNull { it.key == key && !it.isBool }?.numberText?.toDoubleOrNull() ?: default
        fun raceBool(key: String, default: Boolean): Boolean {
            val f = raceFields.firstOrNull { it.key == key } ?: return default
            if (f.isBool) return f.boolValue
            val v = f.numberText.toDoubleOrNull() ?: return default
            return v != 0.0
        }
        val raceKeys = raceNum("keys", 3.0).toInt().coerceAtLeast(1)
        val maxCandidates = s.autoRaceCandidates.coerceIn(1, 6)
        val raceEnabled = s.autoRouteEnabled && raceKeys >= 2 && maxCandidates >= 2
        // AMD 配额节流：一批候选里按偏好序最多保留 amd_main_slots 个 amd/*（主路由/兜底共用）
        val amdSlots = raceNum("amd_main_slots", 3.0).toInt()
        val tuning = RaceTuning(
            strengthGraceSec = raceNum("strength_grace_seconds", 0.8).coerceAtLeast(0.0),
            strengthGraceMaxSec = raceNum("strength_grace_max_seconds", 3.0).coerceAtLeast(0.5),
            slowWinnerGraceSec = raceNum("slow_winner_grace_seconds", 8.0).coerceAtLeast(0.0),
            qualityGrace = raceBool("quality_grace", true),
            qualityGraceCapSec = raceNum(
                "quality_grace_cap_seconds",
                raceNum("slow_winner_grace_seconds", 6.0),
            ).coerceAtLeast(0.0),
            qualityWaitCeilingSec = raceNum("quality_wait_ceiling_seconds", 10.0).coerceAtLeast(0.0),
        )
        val bottomSeconds = raceNum("bottom_seconds", 0.0).coerceAtLeast(0.0)
        val hedgeSeconds = raceNum("hedge_seconds", 0.0).coerceAtLeast(0.0)
        fun eligible(pool: Collection<String>) = if (request == null) pool.toList()
            else capabilityFiltered(pool.toList(), request)
        val primary = eligible(orderedMain)
        val secondary = eligible(fallbackOrdered)
        val providers = if (request == null) null
            else controller.engine.autoProviders(config, primary + secondary, request.controls)
        val availableNow = providers?.keys
        val orderedMainAll = if (availableNow == null) primary else primary.filter { it in availableNow }
        val mainLimit = if (raceEnabled) minOf(maxCandidates, raceKeys) else 1
        val main = batch(orderedMainAll, mainLimit, amdSlots)
        val fallback = (orderedMainAll - main.toSet()) + secondary.filter { availableNow == null || it in availableNow }
        return RoutePlan(
            main = main,
            fallback = fallback,
            raceEnabled = raceEnabled,
            fallbackRace = (data?.fallbackRace ?: true) && s.autoRaceCandidates.coerceIn(1, 6) >= 2,
            specifiedFallback = data?.specifiedModelFallback ?: false,
            source = source,
            amdMainSlots = amdSlots,
            raceTuning = tuning,
            bottomSeconds = bottomSeconds,
            hedgeSeconds = hedgeSeconds,
            unavailable = availableNow?.isEmpty() == true && (primary.isNotEmpty() || secondary.isNotEmpty()),
            providers = providers.orEmpty(),
        )
    }

    private data class RaceWindow(
        val width: Int,
        val held: Int,
        val standby: Int,
        val delayMs: Long,
        val amdSlots: Int,
    )

    private fun raceWindow(plan: RoutePlan, main: List<String>, rest: List<String>): RaceWindow {
        val represented = mutableSetOf<String>()
        var duplicate = -1
        for ((i, model) in main.withIndex()) {
            val providers = plan.providers[model].orEmpty()
            if (i > 0 && providers.isNotEmpty() && providers.all { it in represented }) duplicate = i
            represented.addAll(providers)
        }
        val amd = main.count { it.startsWith("amd/", true) }
        val standby = if (duplicate < 0) -1 else rest.indexOfFirst { model ->
            val providers = plan.providers[model].orEmpty()
            providers.isNotEmpty() && providers.none { it in represented } &&
                (plan.amdMainSlots <= 0 || !model.startsWith("amd/", true) || amd < plan.amdMainSlots ||
                    main[duplicate].startsWith("amd/", true))
        }
        return RaceWindow(main.size, duplicate.takeIf { standby >= 0 } ?: -1,
            if (standby < 0) -1 else main.size + standby, (plan.hedgeSeconds * 1000).toLong(), plan.amdMainSlots)
    }

    /** 模型是 `auto` 时的完整路由：主路由竞速 → 兜底竞速/串行。 */
    internal suspend fun chatAuto(
        config: GatewayConfig,
        request: ModelRequest,
        onDelta: suspend (ChatDelta) -> Unit,
    ): ChatResult {
        val started = nowMillis()
        val plan = buildPlan(config, request)
        if (plan.source == "unconfigured") {
            return ChatResult(
                success = false,
                error = "Auto 路由尚未配置：请在客户端「设置 → Auto 路由」中手动选择主力与兜底模型",
                model = AUTO_MODEL_ID,
            )
        }
        if (plan.source == "none") {
            return ChatResult(success = false, error = "auto 路由没有可用模型，请先配置上游渠道", model = AUTO_MODEL_ID)
        }
        val required = request.capabilities
        val remaining = kotlin.coroutines.coroutineContext[UpstreamAttempts]?.remainingAttempts
        val eligible = plan.main
        val fallback = plan.fallback
        val previous = kotlin.coroutines.coroutineContext[ChatRequestContext]?.preferredModel
        val pin = previous?.takeIf { "tools" in required && (it in eligible || it in fallback) }
        val hedge = if (pin != null && plan.raceEnabled && plan.hedgeSeconds > 0 &&
            controller.serverSettings.maxUpstreamAttempts > 1) {
            val choices = if (plan.fallbackRace) eligible + fallback else eligible
            val alternates = choices.filter { other ->
                other != pin && !(plan.amdMainSlots == 1 && pin.startsWith("amd/", true) && other.startsWith("amd/", true))
            }
            val pinnedProviders = plan.providers[pin].orEmpty()
            alternates.firstOrNull { model -> plan.providers[model].orEmpty().none { it in pinnedProviders } }
                ?: alternates.firstOrNull()
        } else null
        val mainPool = (if (pin != null) listOfNotNull(pin, hedge) else eligible).take(remaining?.invoke() ?: Int.MAX_VALUE)
        val fallbackAll = (eligible + fallback).distinct().filterNot { it in mainPool }
        if (mainPool.isEmpty() && fallbackAll.isEmpty()) {
            return ChatResult(
                success = false,
                error = if (plan.unavailable) "Auto 候选暂时冷却、正在恢复或没有可用密钥，请稍后重试"
                    else if (required.isEmpty()) "Auto 路由没有足够的上下文空间，请缩短输入"
                    else "Auto 路由没有同时满足能力和上下文要求的模型（" + required.joinToString("/") + "）",
                model = AUTO_MODEL_ID,
            )
        }
        val failureReasons = ArrayList<String>()
        val raceTimeoutSec = effectiveRaceTimeoutSec(plan)
        val allowance = remaining?.invoke() ?: 0
        if (plan.raceEnabled && plan.fallbackRace && plan.hedgeSeconds > 0 &&
            mainPool.size > 1 && fallbackAll.isNotEmpty() && allowance > mainPool.size) {
            val window = if (pin == null) raceWindow(plan, mainPool, fallbackAll)
                else RaceWindow(mainPool.size, 1, 1, (plan.hedgeSeconds * 1000).toLong(), plan.amdMainSlots)
            val batch = AutoBatch(allowance, mainPool.size, true)
            val result = withContext(batch) {
                race(mainPool + fallbackAll, config, request, onDelta, plan.raceTuning, raceTimeoutSec, window = window)
            }
            return if (result.success || result.content.isNotEmpty() || result.reasoning.isNotEmpty()) result
            else result.copy(model = AUTO_MODEL_ID)
        }
        if (mainPool.isNotEmpty()) {
            val reserve = (eligible + fallback).filterNot { it in mainPool }
            val effectiveHedgeDelayMs = when {
                hedge != null -> (plan.hedgeSeconds * 1000).toLong()
                reserve.isNotEmpty() && plan.raceEnabled && mainPool.size > 1 -> {
                    // 纯文本 auto 没有工具亲和 pin 时：主批 3 秒无有效输出即并发补入后续候选，避免整批失败后才串行换批
                    (maxOf(plan.hedgeSeconds, 3.0) * 1000).toLong()
                }
                else -> 0L
            }
            val primary = runBatch(mainPool, config, request, onDelta, plan,
                if (hedge == null) raceTimeoutSec else minOf(raceTimeoutSec, 30), fallbackAll.isNotEmpty(),
                hedgeDelayMs = effectiveHedgeDelayMs, reserveCandidates = reserve, raceTimeoutCapMs = raceTimeoutSec * 1000L)
            if (primary.success || primary.content.isNotEmpty() || primary.reasoning.isNotEmpty()) {
                return primary.copy(model = primary.model.ifBlank { mainPool.first() })
            }
            failureReasons.add("主路由[${mainPool.joinToString("/")}] 失败：${primary.error ?: "未知错误"}")
        }

        val available = availableModels().toSet()
        var pool = fallbackAll.filter { it in available }
        val maxBatch = controller.serverSettings.autoRaceCandidates.coerceIn(1, 6)
        while (pool.isNotEmpty()) {
            val budget = remaining?.invoke() ?: Int.MAX_VALUE
            if (budget <= 0) break
            val batch = batch(pool, if (plan.fallbackRace) minOf(maxBatch, budget) else 1, plan.amdMainSlots)
            val res = runBatch(batch, config, request, onDelta, plan, raceTimeoutSec, pool.size > batch.size)
            if (res.success || res.content.isNotEmpty() || res.reasoning.isNotEmpty()) {
                return res.copy(model = res.model.ifBlank { batch.first() })
            }
            failureReasons.add("兜底[${batch.joinToString("/")}] 失败：${res.error ?: "未知错误"}")
            pool = pool - batch.toSet()
        }
        return ChatResult(
            success = false,
            error = "Auto 路由全部失败：" + failureReasons.joinToString("；").take(800),
            model = AUTO_MODEL_ID,
            elapsedMs = nowMillis() - started,
        )
    }

    /**
     * 指定模型请求失败且没有任何输出时，按 auto 路由的候选顺序无感切到其它模型。
     * 返回 null 表示没有可用兜底候选；调用方保留原失败结果。
     */
    internal suspend fun chatSpecifiedFallback(
        config: GatewayConfig,
        specifiedModel: String,
        request: ModelRequest,
        onDelta: suspend (ChatDelta) -> Unit,
    ): ChatResult? {
        val plan = loadPlan(config)
        val remaining = kotlin.coroutines.coroutineContext[UpstreamAttempts]?.remainingAttempts
        val available = availableModels().toSet()
        var pool = capabilityFiltered((plan.main + plan.fallback).distinct(), request)
            .filter { it != specifiedModel && it in available }
        if (pool.isEmpty()) return null
        val maxBatch = controller.serverSettings.autoRaceCandidates.coerceIn(1, 6)
        val raceTimeoutSec = effectiveRaceTimeoutSec(plan)
        val reasons = ArrayList<String>()
        while (pool.isNotEmpty()) {
            val budget = remaining?.invoke() ?: Int.MAX_VALUE
            if (budget <= 0) break
            val batch = batch(pool, if (plan.fallbackRace) minOf(maxBatch, budget) else 1, plan.amdMainSlots)
            val res = runBatch(batch, config, request, onDelta, plan, raceTimeoutSec, pool.size > batch.size)
            if (res.success || res.content.isNotEmpty() || res.reasoning.isNotEmpty()) return res.copy(model = res.model.ifBlank { batch.first() })
            reasons.add("${batch.joinToString("/")}：${res.error ?: "失败"}")
            pool = pool - batch.toSet()
        }
        controller.engine.scheduler.addLog(
            nowMillis(), "WARN", specifiedModel, "auto",
            "指定模型失败后兜底全部失败：${reasons.joinToString("；").take(200)}",
        )
        return null
    }

    /**
     * auto 能力准入闸：按自学习/元数据判断为不支持所需能力（tools / vision / video / audio）的候选直接剔除；
     * 能力未知（无记录或三态未知）的候选保留，宁漏勿杀。自学习结论 7 天过期后自动失效。
     */
    private fun capabilityFiltered(pool: List<String>, request: ModelRequest): List<String> {
        val required = request.capabilities
        if (pool.isEmpty()) return pool
        val records = runCatching { controller.automation.modelsSnapshot().associateBy { it.modelId } }
            .getOrDefault(emptyMap())
        val now = nowMillis()
        val filtered = pool.filter { model ->
            val record = records[model]
            request.fits(record) && required.none { record?.capability(it, now) == false } &&
                controller.controlsError(model, request.controls, record) == null
        }
        if ("tools" !in required) return filtered
        val penalties = filtered.associateWith { controller.diagnostics.invalidTools(it) }
        return filtered.sortedBy { penalties[it] }
    }

    private suspend fun runBatch(
        models: List<String>,
        config: GatewayConfig,
        request: ModelRequest,
        onDelta: suspend (ChatDelta) -> Unit,
        plan: RoutePlan,
        timeoutSec: Int,
        hasFallback: Boolean,
        hedgeDelayMs: Long = 0,
        reserveCandidates: List<String> = emptyList(),
        raceTimeoutCapMs: Long? = null,
    ): ChatResult {
        val remaining = kotlin.coroutines.coroutineContext[UpstreamAttempts]?.remainingAttempts?.invoke() ?: Int.MAX_VALUE
        val batch = AutoBatch(remaining, models.size, hasFallback && remaining > models.size)
        return withContext(batch) {
            if (models.size > 1 || (hedgeDelayMs > 0L && reserveCandidates.isNotEmpty())) {
                val effectiveModels = (models + reserveCandidates).distinct()
                race(effectiveModels, config, request, onDelta, plan.raceTuning, timeoutSec, hedgeDelayMs,
                    initialActiveCount = models.size, raceTimeoutCapMs = raceTimeoutCapMs)
            } else if (models.size > 1) {
                race(models, config, request, onDelta, plan.raceTuning, timeoutSec, hedgeDelayMs)
            } else controller.executeModel(config, models.first(), request, onDelta = onDelta)
        }
    }

    private fun effectiveRaceTimeoutSec(plan: RoutePlan): Int {
        val base = controller.serverSettings.autoRaceTimeoutSec.coerceIn(5, 180)
        if (plan.bottomSeconds <= 0.0) return base
        return minOf(base.toDouble(), plan.bottomSeconds).toInt().coerceIn(5, 180)
    }

    /**
     * Auto 主/兜底竞速：
     * - 开局全投候选（受 race.keys / autoRaceCandidates 限制）
     * - 首个产出有效内容的候选先成为临时胜者；若仍有更强（候选表名次更靠前）的在途候选，
     *   开启强度让赛窗口（race.strength_grace_seconds，自适应上限 strength_grace_max_seconds），
     *   窗口内更强候选出帧则接管，落败候选取消且不记失败；
     * - 质量让赛（race.quality_grace）：当临时胜者弱于在途候选 ≥2 档、且该强候选实测首字
     *   P90 未超过 quality_wait_ceiling_seconds 时，把窗口延长到其预计到达时刻，并受
     *   slow_winner_grace_seconds / quality_grace_cap_seconds 封顶；
     * - 首字阶段所有增量先缓冲，定胜后才输出胜出候选的流，落败/被接管候选内容不会泄露。
     */
    private suspend fun race(
        models: List<String>,
        config: GatewayConfig,
        request: ModelRequest,
        onDelta: suspend (ChatDelta) -> Unit,
        tuning: RaceTuning = RaceTuning(),
        timeoutSecOverride: Int? = null,
        hedgeDelayMs: Long = 0,
        window: RaceWindow? = null,
        initialActiveCount: Int? = null,
        raceTimeoutCapMs: Long? = null,
    ): ChatResult = coroutineScope {
        val raceStart = nowMillis()
        val timeoutSec = (timeoutSecOverride ?: controller.serverSettings.autoRaceTimeoutSec).coerceIn(5, 180)
        val overallDeadline = raceStart + (raceTimeoutCapMs?.takeIf { it > 0 } ?: (timeoutSec * 1000L))
        // 并发事件循环里不直接触碰调度器状态：启动前预取各候选的模型级实测首字 P90
        val ttfbP90 = models.associateWith { m ->
            runCatching { controller.engine.modelTtfbP90(m) }.getOrDefault(0.0)
        }
        val failedPrimary = if (hedgeDelayMs > 0L) CompletableDeferred<Unit>() else null
        val candidates = models.mapIndexed { index, model ->
            val ch = Channel<RaceEvent>(32)
            val job = launch(start = CoroutineStart.LAZY) {
                try {
                    if (index > 0 && failedPrimary != null) withTimeoutOrNull(hedgeDelayMs) { failedPrimary.await() }
                    val res = controller.executeModel(config, model, request, racing = true) { d -> ch.send(RaceEvent.Delta(d)) }
                    if (index == 0 && !res.success) failedPrimary?.complete(Unit)
                    ch.send(RaceEvent.Done(res))
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    if (index == 0) failedPrimary?.complete(Unit)
                    ch.send(RaceEvent.Done(ChatResult(success = false, error = t.message ?: "竞速请求失败", model = model)))
                } finally {
                    ch.close()
                }
            }
            RaceCandidate(model, ch, job)
        }

        val n = candidates.size
        val buffers = Array(n) { ArrayList<RaceEvent>() }
        val firstAt = LongArray(n)
        val completed = BooleanArray(n)
        val failed = BooleanArray(n)
        val closed = BooleanArray(n)
        var provisional = -1
        var firstArrived = -1
        var graceDeadline = 0L
        val errors = linkedSetOf<String>()
        var timedOut = false

        val started = BooleanArray(n)
        val remaining = coroutineContext[UpstreamAttempts]?.remainingAttempts
        val standbyAt = raceStart + (window?.delayMs ?: 0L).coerceAtMost((overallDeadline - raceStart) / 2)

        fun start(index: Int) {
            started[index] = true
            candidates[index].job.start()
        }

        fun active(i: Int): Boolean = started[i] && !completed[i] && !closed[i]
        fun waitingForStandby() = (window?.standby ?: -1) >= 0 && !started[window!!.standby]
        fun fill(now: Long) {
            val extraPoolMode = initialActiveCount != null
            if (window == null && !extraPoolMode) return
            if (!extraPoolMode && waitingForStandby() && now < standbyAt && failed.none { it }) return
            if (extraPoolMode && now < standbyAt && failed.none { it }) return
            val widthLimit = if (extraPoolMode) n else window!!.width
            var capacity = minOf(widthLimit - models.indices.count(::active), remaining?.invoke() ?: n)
            var amd = models.indices.count { active(it) && models[it].startsWith("amd/", true) }
            val amdSlots = if (extraPoolMode) 0 else (window?.amdSlots ?: 0)
            fun startIfFree(i: Int) {
                if (capacity <= 0 || started[i]) return
                if (!extraPoolMode && models[i].startsWith("amd/", true)) {
                    if (amdSlots > 0 && amd >= amdSlots) return
                    amd++
                }
                start(i)
                capacity--
            }
            if (!extraPoolMode && waitingForStandby()) startIfFree(window!!.standby)
            for (i in models.indices) {
                if (capacity <= 0) break
                startIfFree(i)
            }
        }

        for (i in 0 until minOf(n, initialActiveCount ?: window?.width ?: n)) {
            if (i != window?.held) start(i)
        }
        fun allFinished(): Boolean = models.indices.none(::active)

        fun rebuildProvisional(): Int {
            var best = -1
            for (j in 0 until n) {
                if (firstAt[j] > 0L && !failed[j]) {
                    if (best < 0 || j < best) best = j
                }
            }
            return best
        }

        fun hasStrongerPending(winnerIdx: Int): Boolean {
            for (j in 0 until winnerIdx) {
                if (active(j) && !failed[j] && firstAt[j] == 0L) return true
            }
            return false
        }

        fun computeGraceMs(winnerIdx: Int, now: Long): Long {
            val base = tuning.strengthGraceSec.coerceAtLeast(0.0)
            if (base <= 0.0) return 0L
            val elapsed = (now - raceStart).coerceAtLeast(0L) / 1000.0
            var grace = minOf(
                tuning.strengthGraceMaxSec.coerceAtLeast(0.5),
                maxOf(base, elapsed * 1.3 + 0.3),
            )
            if (tuning.qualityGrace && winnerIdx > 0) {
                var bestWait = 0.0
                for (j in 0 until winnerIdx) {
                    if (!active(j) || failed[j] || firstAt[j] != 0L) continue
                    // 收益闸：只强 1 档不值得额外推迟，交给强度让赛窗口；强 ≥2 档才开质量让赛
                    if (winnerIdx - j < 2) continue
                    val tt = ttfbP90[models[j]] ?: 0.0
                    if (tt <= 0.0) continue
                    // 首字天花板：实测首字就超过天花板（等不到）的强候选不为它推迟首字
                    if (tuning.qualityWaitCeilingSec > 0.0 && tt > tuning.qualityWaitCeilingSec) continue
                    val wait = (tt - elapsed).coerceAtLeast(0.0) * 1.3 + 0.25
                    if (wait > bestWait) bestWait = wait
                }
                if (bestWait > 0.0) {
                    if (tuning.slowWinnerGraceSec > 0.0) bestWait = minOf(bestWait, tuning.slowWinnerGraceSec)
                    if (tuning.qualityGraceCapSec > 0.0) bestWait = minOf(bestWait, tuning.qualityGraceCapSec)
                    grace = maxOf(grace, bestWait)
                }
            }
            return (grace * 1000.0).toLong().coerceIn(0L, 1_000L)
        }

        fun setProvisional(idx: Int, now: Long) {
            if (failed[idx] || closed[idx]) return
            if (provisional < 0) {
                provisional = idx
                firstArrived = idx
                graceDeadline = now + computeGraceMs(idx, now)
            } else if (idx < provisional) {
                // 更强候选在让赛窗口内出帧：直接让位，不延长原窗口截止时间
                provisional = idx
            }
        }

        fun handle(idx: Int, ev: RaceEvent?, now: Long) {
            if (ev == null) {
                closed[idx] = true
                if (!completed[idx]) {
                    failed[idx] = true
                    if (provisional == idx) {
                        provisional = rebuildProvisional()
                        if (provisional < 0) graceDeadline = 0L
                    }
                }
                return
            }
            buffers[idx].add(ev)
            when (ev) {
                is RaceEvent.Delta -> {
                    val d = ev.delta
                    if (d.content.isNotEmpty() || d.reasoning.isNotEmpty() || d.toolCalls.isNotEmpty()) {
                        if (firstAt[idx] == 0L) firstAt[idx] = now
                        setProvisional(idx, now)
                    }
                }
                is RaceEvent.Done -> {
                    completed[idx] = true
                    if (ev.result.success) {
                        if (firstAt[idx] == 0L) firstAt[idx] = now
                        setProvisional(idx, now)
                    } else {
                        failed[idx] = true
                        ev.result.error?.takeIf { it.isNotBlank() }?.let { errors.add(it.take(240)) }
                        if (provisional == idx) {
                            provisional = rebuildProvisional()
                            if (provisional < 0) graceDeadline = 0L
                        }
                    }
                }
            }
        }

        var finalWinner = -1
        while (true) {
            val now = nowMillis()
            if (provisional >= 0) {
                if (!hasStrongerPending(provisional) || now >= graceDeadline || now >= overallDeadline || allFinished()) {
                    finalWinner = provisional
                    break
                }
            } else {
                if (now >= overallDeadline) {
                    timedOut = !allFinished()
                    break
                }
                fill(now)
                if (allFinished()) break
            }
            val endAt = when {
                provisional >= 0 -> minOf(graceDeadline, overallDeadline)
                (waitingForStandby() || (initialActiveCount != null && models.indices.any { !started[it] })) && now < standbyAt -> minOf(standbyAt, overallDeadline)
                else -> overallDeadline
            }
            val waitMs = (endAt - now).coerceAtLeast(1L)
            withTimeoutOrNull(waitMs) {
                select<Unit> {
                    for ((idx, cand) in candidates.withIndex()) {
                        if (active(idx) && buffers[idx].size < 64) {
                            cand.channel.onReceiveCatching { res ->
                                handle(idx, res.getOrNull(), nowMillis())
                            }
                        }
                    }
                }
            }
        }

        if (finalWinner < 0) {
            val batch = coroutineContext[AutoBatch]
            if (timedOut) batch?.timedOut = true
            candidates.forEach { runCatching { it.job.cancel() } }
            val reasons = linkedSetOf<String>()
            if (timedOut) reasons.add("竞速超时（${timeoutSec}s 内未收到有效输出）")
            batch?.quotaError?.let { reasons.add(it) }
            reasons.addAll(errors)
            val prefix = if (window != null) "Auto 未收到有效输出" else "全部候选失败"
            return@coroutineScope ChatResult(
                success = false,
                error = if (reasons.isEmpty()) prefix else prefix + "：" + reasons.joinToString("；").take(650),
                model = models.firstOrNull().orEmpty(),
                elapsedMs = nowMillis() - raceStart,
            )
        }

        // 取消落败候选（engine 会以 cancelNeutral 方式退出，不惩罚其密钥健康度）
        candidates.forEachIndexed { idx, cand -> if (idx != finalWinner) runCatching { cand.job.cancel() } }
        if (firstArrived >= 0 && finalWinner != firstArrived) {
            controller.engine.scheduler.addLog(
                nowMillis(), "INFO", AUTO_MODEL_ID, "auto",
                "让赛接管：${models[finalWinner]} 在宽限窗口内接替 ${models[firstArrived]}",
            )
        }

        var finalResult: ChatResult? = null
        for (ev in buffers[finalWinner]) {
            when (ev) {
                is RaceEvent.Delta -> onDelta(ev.delta)
                is RaceEvent.Done -> finalResult = ev.result
            }
        }
        if (finalResult == null) {
            val winnerChannel = candidates[finalWinner].channel
            for (ev in winnerChannel) {
                when (ev) {
                    is RaceEvent.Delta -> onDelta(ev.delta)
                    is RaceEvent.Done -> finalResult = ev.result
                }
            }
        }
        candidates[finalWinner].job.join()
        val done = finalResult
        if (done != null && done.success) {
            done.copy(model = done.model.ifBlank { models[finalWinner] })
        } else {
            ChatResult(
                success = false,
                error = done?.error ?: "胜出候选流中途断开",
                model = models[finalWinner],
                content = done?.content.orEmpty(),
                reasoning = done?.reasoning.orEmpty(),
                elapsedMs = done?.elapsedMs ?: 0L,
            )
        }
    }
}