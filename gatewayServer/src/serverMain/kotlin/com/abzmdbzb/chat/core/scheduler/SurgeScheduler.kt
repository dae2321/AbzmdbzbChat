package com.abzmdbzb.chat.core.scheduler

import com.abzmdbzb.chat.core.store.nowMillis
import kotlin.math.min
import kotlin.math.pow

/** 调度用的密钥引用（由 GatewayConfig 拍平得到）。 */
data class KeyRef(
    val providerId: String,
    val providerName: String,
    val keyId: String,
    val label: String,
    val apiKey: String,
    val weight: Float = 1.0f,
    val switchThreshold: Int = 0,
    val modelType: String = "any",
    val quotaSkipPerModel: Boolean = false,
)

/** 复合桶键：与网关一致，按 (provider, key, model) 隔离状态。 */
data class BucketKey(
    val providerId: String,
    val keyId: String,
    val model: String,
)

/** 单个复合桶 (key, model) 的完整状态数据（对应网关 BucketData）。 */
class BucketData {
    val timestamps = ArrayDeque<Long>(120)
    val responseTimes = ArrayDeque<Double>(50)
    val ttfbTimes = ArrayDeque<Double>(50)
    val rpmTrend = ArrayDeque<Long>(60)
    val cooldownHistory = ArrayDeque<Long>(20)
    val healthHistory = ArrayDeque<Double>(10)

    var totalRequests: Int = 0
    var totalSuccess: Int = 0
    var totalFailures: Int = 0
    var total429: Int = 0
    var total5xx: Int = 0
    var totalTimeout: Int = 0
    var total4xx: Int = 0
    var totalConnError: Int = 0
    var totalSslError: Int = 0

    var lastSuccessAt: Long? = null
    var lastFailureAt: Long? = null
    var lastFailureType: String? = null

    /** 算法 3：per-key 自适应 RPM 阈值。 */
    var dynamicThreshold: Int = 38
    /** 算法 4：冷却到期时间戳（ms）。 */
    var cooldownUntil: Long = 0L
    var consecutive403: Int = 0
    var consecutive5xx: Int = 0
    var consecutive429: Int = 0
    var consecutive404: Int = 0
    var first5xxTime: Long? = null
    /** 算法 5：桶级隔离到期时间戳（ms）。 */
    var isolationUntil: Long = 0L
    var consecutiveConnFail: Int = 0
    /** 算法 10：健康度 0~100。 */
    var healthScore: Double = 100.0
    /** 算法 13：冷密钥预热进度。 */
    var warmupProgress: Int = 0
    /** 算法 16：自愈动作（light / medium / heavy）。 */
    var healAction: String? = null
    var healUntil: Long = 0L
    var lastHealedFailure: Long? = null
    var inflightCount: Int = 0

    fun getRpm(now: Long): Int {
        while (timestamps.isNotEmpty() && now - timestamps.first() >= 60_000L) {
            timestamps.removeFirst()
        }
        return timestamps.size
    }

    fun getSuccessRate(): Double {
        if (totalRequests == 0) return 100.0
        return (totalSuccess.toDouble() / totalRequests) * 100.0
    }

    fun getP95Rt(): Double {
        if (responseTimes.size < 5) return 0.0
        val sorted = responseTimes.sorted()
        return sorted[(sorted.size * 95 - 1) / 100]
    }

    fun getAvgRt(): Double {
        if (responseTimes.isEmpty()) return 0.0
        return responseTimes.sum() / responseTimes.size
    }

    fun recordTtfb(seconds: Double) {
        if (seconds > 0) {
            ttfbTimes.addLast(seconds)
            while (ttfbTimes.size > 50) ttfbTimes.removeFirst()
        }
    }

    fun getAvgTtfb(): Double {
        if (ttfbTimes.isEmpty()) return 0.0
        return ttfbTimes.sum() / ttfbTimes.size
    }

    fun isCooledDown(now: Long): Boolean = now < cooldownUntil

    fun isIsolated(now: Long): Boolean = now < isolationUntil

    fun isHealing(now: Long): Boolean = healAction != null && now < healUntil
}

/** 可调参数（对齐网关 scheduler_tuning / 类常量）。 */
data class SchedulerTuning(
    var latencyAware: Boolean = true,
    var latencyNeutral: Double = 2.0,
    var healthScoreSoftFloor: Double = 0.3,
    var minCandidates: Int = 3,
    var smallPoolFallbackKeys: Int = 5,
    var cooldown429Seconds: Int = 120,
    var cooldown429MaxSeconds: Int = 1800,
    var cooldown403Seconds: Int = 300,
    var cooldown403MaxSeconds: Int = 1800,
    var cooldown404Seconds: Int = 600,
    var cooldown404MaxSeconds: Int = 3600,
    var cooldownTimeoutSeconds: Int = 120,
    var cooldownDefaultSeconds: Int = 60,
    var isolationSeconds: Int = 600,
    var xx5RecoverySeconds: Int = 1200,
    var warmupTarget: Int = 30,
    var traeTrendWindowMs: Long = 30_000L,
    var lobsterCheckIntervalMs: Long = 120_000L,
    var lobsterMoltDurationMs: Long = 15_000L,
    var lobsterOverloadThreshold: Double = 0.9,
    var lobsterMoltScoreMultiplier: Double = 0.5,
    var healthDecayMs: Long = 600_000L,
    var fairWindowMs: Long = 300_000L,
    var authFailDeactivateThreshold: Int = 5,
    var inflightTimeoutMs: Long = 900_000L,
)

class SchedulerStats {
    var totalSelectCalls: Int = 0
    var totalNoneReturns: Int = 0
    var totalRequests: Int = 0
    var totalSuccess: Int = 0
    var totalFailures: Int = 0
    var totalCooldownsTriggered: Int = 0
    var totalIsolationsTriggered: Int = 0
    var totalHealActions: Int = 0
    var totalRetries: Int = 0
    var totalResumes: Int = 0
    var totalFailovers: Int = 0
    var totalSoftBusyMarks: Int = 0
    var degradedMode: Boolean = false
}

data class DispatchLogEntry(
    val time: Long,
    val level: String,
    val model: String,
    val keyLabel: String,
    val message: String,
)

data class BucketSnapshot(
    val providerId: String,
    val providerName: String,
    val keyId: String,
    val keyLabel: String,
    val model: String,
    val rpm: Int,
    val threshold: Int,
    val successRate: Double,
    val p95Rt: Double,
    val avgTtfb: Double,
    val healthScore: Double,
    val totalRequests: Int,
    val totalSuccess: Int,
    val totalFailures: Int,
    val consecutive429: Int,
    val consecutive5xx: Int,
    val consecutive403: Int,
    val consecutive404: Int,
    val warmupProgress: Int,
    val inflight: Int,
    val cooldownRemainingMs: Long,
    val isolationRemainingMs: Long,
    val healAction: String?,
    val softBusy: Boolean,
    val predictedBusy: Boolean,
    val molting: Boolean,
    val autoDeactivated: Boolean,
)

data class AlgorithmInfo(
    val index: Int,
    val name: String,
    val category: String,
    val description: String,
    val metric: String,
)

data class SchedulerOverview(
    val totalSelectCalls: Int,
    val totalNoneReturns: Int,
    val totalRequests: Int,
    val totalSuccess: Int,
    val totalFailures: Int,
    val totalRetries: Int,
    val totalResumes: Int,
    val totalCooldownsTriggered: Int,
    val totalIsolationsTriggered: Int,
    val totalHealActions: Int,
    val degradedMode: Boolean,
    val healthyKeys: Int,
    val totalKeys: Int,
    val activeBuckets: Int,
    val algorithms: List<AlgorithmInfo>,
)

/**
 * 16 算法互锁调度器 —— Abzmdbzb 网关 SurgeScheduler 的 Kotlin 移植版。
 *
 * 评分公式：score = base_weight × A8(5xx) × A9(隔离) × A10(健康) × A13(预热) × A16(脱壳) × A17(轮询)
 * selectKey 最终选择按「严格公平排序」：
 *   软忙降级标记 → key 级在途 → 桶级在途 → 健康分高 → 300s 窗口使用次数少 → 延迟低 → 分配序号早
 */
class SurgeScheduler(
    val tuning: SchedulerTuning = SchedulerTuning(),
    /** 上游返回的逐 Key RPM 硬上限（如 AMD `/usage` 的 rpm_limit）；返回 null 表示沿用本地阈值。 */
    private val upstreamRpmLimit: ((providerId: String, keyId: String) -> Int?)? = null,
    /** 上游明确返回的 Key 不可用截止时间（如 AMD 每日额度用尽至重置时间）。 */
    private val upstreamBlockedUntil: ((providerId: String, keyId: String) -> Long?)? = null,
) {
    private val buckets = LinkedHashMap<BucketKey, BucketData>()
    private val softBusy = HashSet<BucketKey>()
    private val predictedBusy = HashSet<BucketKey>()
    private val moltingKeys = HashMap<BucketKey, Long>()
    private val keyInflight = HashMap<BucketKey, Int>()
    private val keyInflightLast = HashMap<BucketKey, Long>()
    private val bucketRecentUsage = HashMap<BucketKey, ArrayDeque<Long>>()
    private val keyRecentUsage = HashMap<BucketKey, ArrayDeque<Long>>()
    private var lastScoreFloor = tuning.healthScoreSoftFloor
    private val bucketDispatchSeq = HashMap<BucketKey, Long>()
    private var dispatchSequence: Long = 0
    private val keyConsecutiveAuthFail = HashMap<BucketKey, Int>()
    private val autoDeactivatedKeys = HashMap<BucketKey, String>()
    private val quotaUntil = HashMap<BucketKey, Long>()
    private var lastThresholdUpdate: Long = 0
    private var lastHealthUpdate: Long = 0
    private var lastHealCheck: Long = 0
    private var lastLobsterCheck: Long = 0
    private var lastInflightCleanup: Long = 0
    private var healthyKeyCount: Int = 0

    var stats = SchedulerStats()
        private set
    private val logs = ArrayDeque<DispatchLogEntry>(200)

    fun bucket(key: BucketKey): BucketData = buckets.getOrPut(key) { BucketData() }

    private fun bucketKey(k: KeyRef, model: String) = BucketKey(k.providerId, k.keyId, model)
    private fun KeyRef.scope() = bucketKey(this, "")

    private fun KeyRef.usable(now: Long): Boolean =
        apiKey.isNotBlank() && scope() !in autoDeactivatedKeys && now >= (quotaUntil[scope()] ?: 0L)

    private fun KeyRef.usableForModel(model: String, now: Long): Boolean {
        if (!usable(now)) return false
        if (quotaSkipPerModel) {
            val bk = bucketKey(this, model)
            if (now < (quotaUntil[bk] ?: 0L)) return false
        }
        return true
    }

    internal fun hasUsableKey(model: String, keys: List<KeyRef>, now: Long = nowMillis()): Boolean {
        val requested = detectModelType(model)
        val fallback = requested != "chat" && keys.none { it.modelType == "any" || it.modelType == requested }
        return keys.any { key ->
            if (key.modelType != "any" && key.modelType != requested && !(fallback && key.modelType == "chat")) return@any false
            val b = buckets[bucketKey(key, model)]
            key.usableForModel(model, now) && !isUpstreamBlocked(key, now) &&
                (b == null || !b.isCooledDown(now) && !b.isIsolated(now) && !b.isHealing(now))
        }
    }

    private fun BucketKey.scope() = copy(model = "")

    // ------------------------------------------------------------------
    // 算法 1：RPM 滑动窗口 / 算法 2：软繁忙检测器
    // ------------------------------------------------------------------

    fun isSoftBusy(bk: BucketKey, now: Long = nowMillis()): Boolean {
        if (bk !in softBusy) return false
        val b = bucket(bk)
        val rpm = b.getRpm(now)
        if (rpm < b.dynamicThreshold * 0.8) {
            softBusy.remove(bk)
            return false
        }
        return true
    }

    fun markSoftBusy(bk: BucketKey) {
        if (softBusy.add(bk)) stats.totalSoftBusyMarks++
    }

    fun checkAndMarkSoftBusy(bk: BucketKey, now: Long = nowMillis()): Boolean {
        val b = bucket(bk)
        val rpm = b.getRpm(now)
        if (rpm >= b.dynamicThreshold) {
            markSoftBusy(bk)
            return true
        }
        return false
    }

    // ------------------------------------------------------------------
    // 算法 3：自适应阈值调节器（每 30s，per-key switch_threshold 或默认 38）
    // ------------------------------------------------------------------

    private fun upstreamLimit(key: KeyRef): Int? =
        upstreamRpmLimit?.invoke(key.providerId, key.keyId)?.takeIf { it > 0 }

    private fun isUpstreamBlocked(key: KeyRef, now: Long): Boolean =
        (upstreamBlockedUntil?.invoke(key.providerId, key.keyId) ?: 0L) > now

    fun effectiveThreshold(providerId: String, keyId: String, switchThreshold: Int): Int =
        upstreamRpmLimit?.invoke(providerId, keyId)?.takeIf { it > 0 } ?: switchThreshold.takeIf { it > 0 } ?: 38

    private fun thresholdFor(key: KeyRef): Int =
        effectiveThreshold(key.providerId, key.keyId, key.switchThreshold)

    /** 按 Key 维度统计最近 60 秒调用次数（跨模型共享上游 RPM 窗口）。 */
    private fun keyRpm(key: KeyRef, now: Long): Int {
        val times = keyRecentUsage[key.scope()] ?: return 0
        return times.count { now - it < 60_000L }
    }

    fun updateAdaptiveThresholds(keys: List<KeyRef>, now: Long = nowMillis()) {
        if (now - lastThresholdUpdate < 30_000L) return
        lastThresholdUpdate = now
        val keyThr = keys.associate { it.scope() to thresholdFor(it) }
        for ((bk, b) in buckets) {
            b.dynamicThreshold = keyThr[bk.scope()] ?: continue
        }
    }

    /**
     * 所有可用 Key 都因上游 RPM 硬上限暂时不可选时，返回最早释放出配额所需的等待毫秒数；
     * 有待选 Key 或并非限速阻塞时返回 0。
     */
    fun rateLimitWaitMs(
        model: String,
        keys: List<KeyRef>,
        excludeKeys: Set<BucketKey> = emptySet(),
        allKeys: List<KeyRef> = keys,
        now: Long = nowMillis(),
    ): Long {
        tick(allKeys, now)
        val requestedType = detectModelType(model)
        var upstreams = keys.filter { it.modelType == "any" || it.modelType == requestedType }
        if (upstreams.isEmpty() && requestedType != "chat") upstreams = keys.filter { it.modelType == "chat" }
        if (upstreams.isEmpty()) return 0L
        val usable = upstreams.filter { key ->
            val bk = bucketKey(key, model)
            val b = bucket(bk)
            bk !in excludeKeys && key.usableForModel(model, now) && !isUpstreamBlocked(key, now) &&
                !b.isCooledDown(now) && !b.isIsolated(now) && !b.isHealing(now)
        }
        if (usable.isEmpty()) return 0L
        if (usable.any { key -> upstreamLimit(key).let { limit -> limit == null || keyRpm(key, now) < limit } }) return 0L
        var waitMs = Long.MAX_VALUE
        for (key in usable) {
            val limit = upstreamLimit(key) ?: continue
            val times = keyRecentUsage[key.scope()]?.filter { now - it < 60_000L }?.sorted() ?: continue
            if (times.size < limit) return 100L
            val releaseAt = times[times.size - limit] + 60_000L
            waitMs = minOf(waitMs, releaseAt - now)
        }
        if (waitMs == Long.MAX_VALUE) return 0L
        return waitMs.coerceAtLeast(100L)
    }

    // ------------------------------------------------------------------
    // 算法 4：自适应冷却时长计算器
    // ------------------------------------------------------------------

    fun triggerHardCooldown(
        providerId: String,
        keyId: String,
        model: String,
        reason: String,
        retryAfterSeconds: Int? = null,
        now: Long = nowMillis(),
    ): Int {
        if (model.isEmpty()) return 0
        val b = bucket(BucketKey(providerId, keyId, model))
        if (retryAfterSeconds != null) {
            val cd = retryAfterSeconds.coerceIn(10, 3600)
            when (reason) {
                "429" -> b.consecutive429++
                "403" -> b.consecutive403++
                "404" -> b.consecutive404++
            }
            b.cooldownHistory.addLast(now)
            while (b.cooldownHistory.size > 20) b.cooldownHistory.removeFirst()
            b.cooldownUntil = maxOf(b.cooldownUntil, now + cd * 1000L)
            stats.totalCooldownsTriggered++
            b.warmupProgress = 0
            addLog(now, "WARN", model, keyId.take(8), "上游 Retry-After 指定冷却 ${cd}s ($reason)")
            return cd
        }
        val cooldownSeconds: Int = when (reason) {
            "429" -> {
                b.consecutive429++
                val mult = min(2.0.pow((b.consecutive429 - 1).coerceAtLeast(0).coerceAtMost(10)), 16.0)
                min(tuning.cooldown429Seconds * mult, tuning.cooldown429MaxSeconds.toDouble()).toInt()
            }
            "403" -> {
                b.consecutive403++
                val mult = min(2.0.pow((b.consecutive403 - 1).coerceAtLeast(0).coerceAtMost(10)), 6.0)
                min(tuning.cooldown403Seconds * mult, tuning.cooldown403MaxSeconds.toDouble()).toInt()
            }
            "404" -> {
                b.consecutive404++
                val mult = min(2.0.pow((b.consecutive404 - 1).coerceAtLeast(0).coerceAtMost(10)), 6.0)
                min(tuning.cooldown404Seconds * mult, tuning.cooldown404MaxSeconds.toDouble()).toInt()
            }
            "timeout" -> tuning.cooldownTimeoutSeconds
            else -> tuning.cooldownDefaultSeconds
        }
        b.cooldownHistory.addLast(now)
        while (b.cooldownHistory.size > 20) b.cooldownHistory.removeFirst()
        b.cooldownUntil = maxOf(b.cooldownUntil, now + cooldownSeconds * 1000L)
        stats.totalCooldownsTriggered++
        b.warmupProgress = 0
        addLog(now, "WARN", model, keyId.take(8), "触发桶级冷却 ${cooldownSeconds}s ($reason)")
        return cooldownSeconds
    }

    // ------------------------------------------------------------------
    // 算法 5：桶级隔离管理器
    // ------------------------------------------------------------------

    fun triggerIsolation(
        providerId: String,
        keyId: String,
        model: String,
        reason: String = "conn_error",
        now: Long = nowMillis(),
    ) {
        val b = bucket(BucketKey(providerId, keyId, model))
        if (b.consecutiveConnFail >= 3) {
            b.isolationUntil = now + tuning.isolationSeconds * 1000L
            b.consecutiveConnFail = 0
            stats.totalIsolationsTriggered++
            addLog(now, "WARN", model, keyId.take(8), "触发区域故障隔离 ${tuning.isolationSeconds}s ($reason)")
        }
    }

    private fun getIsolationMultiplier(b: BucketData, now: Long): Double =
        if (b.isIsolated(now)) 0.0 else 1.0

    // ------------------------------------------------------------------
    // 算法 8：5xx 退避权重 / 算法 9：P95 延迟追踪（延迟感知在 selectKey 中使用）
    // ------------------------------------------------------------------

    fun get5xxMultiplier(b: BucketData, now: Long): Double {
        if (b.consecutive5xx == 0) return 1.0
        if (b.consecutive5xx >= 4) {
            val first = b.first5xxTime
            if (first != null && now - first >= tuning.xx5RecoverySeconds * 1000L) {
                b.consecutive5xx = 0
                b.first5xxTime = null
                return 0.8
            }
            return 0.0
        }
        return when (b.consecutive5xx) {
            1 -> 0.8
            2 -> 0.5
            3 -> 0.2
            else -> 0.0
        }
    }

    // ------------------------------------------------------------------
    // 算法 10：健康度评估器（每 30s）
    // ------------------------------------------------------------------

    fun updateHealthScores(now: Long = nowMillis()) {
        if (now - lastHealthUpdate < 30_000L) return
        lastHealthUpdate = now
        for ((_, b) in buckets) {
            // 失败衰减自愈：最后失败超过 10 分钟且期间无新失败 → 重置失败计数
            val lastFail = b.lastFailureAt
            if (b.totalFailures > 0 && lastFail != null && now - lastFail > tuning.healthDecayMs) {
                b.totalFailures = 0
                b.total429 = 0
                b.total5xx = 0
                b.totalTimeout = 0
                b.total4xx = 0
                b.totalConnError = 0
                b.totalSslError = 0
                if (b.consecutive5xx < 4) {
                    b.consecutive5xx = 0
                    b.first5xxTime = null
                }
                b.consecutive429 = 0
                b.consecutive404 = 0
                b.consecutive403 = 0
                b.consecutiveConnFail = 0
                b.totalRequests = b.totalSuccess
            }
            val successRate = b.getSuccessRate()
            val avgRt = b.getAvgRt()
            val totalReq = b.totalRequests
            val srScore = successRate
            val rtScore = when {
                b.responseTimes.isEmpty() -> 100.0
                avgRt < 2.0 -> 100.0
                avgRt > 10.0 -> 0.0
                else -> 100.0 * (10.0 - avgRt) / 8.0
            }
            val r429Score = if (totalReq == 0) 100.0 else {
                val rate = b.total429.toDouble() / totalReq
                when {
                    rate < 0.05 -> 100.0
                    rate > 0.30 -> 0.0
                    else -> 100.0 * (0.30 - rate) / 0.25
                }
            }
            val r5xxScore = if (totalReq == 0) 100.0 else {
                val rate = b.total5xx.toDouble() / totalReq
                when {
                    rate < 0.02 -> 100.0
                    rate > 0.20 -> 0.0
                    else -> 100.0 * (0.20 - rate) / 0.18
                }
            }
            val health = srScore * 0.4 + rtScore * 0.2 + r429Score * 0.2 + r5xxScore * 0.2
            b.healthScore = health.coerceIn(0.0, 100.0)
            b.healthHistory.addLast(b.healthScore)
            while (b.healthHistory.size > 10) b.healthHistory.removeFirst()
        }
    }

    fun getBaseWeightMultiplier(b: BucketData): Double = 0.5 + (b.healthScore / 100.0) * 1.5

    // ------------------------------------------------------------------
    // 负载预判 / 算法 13 预热 / 算法 16 脱壳 / 趋势乘数 / 轮询
    // ------------------------------------------------------------------

    fun updateLoadPrediction(now: Long = nowMillis()) {
        predictedBusy.clear()
        for ((bk, b) in buckets) {
            if (b.rpmTrend.size < 5) continue
            val recent = b.rpmTrend.filter { now - it < 300_000L }
            if (recent.size < 5) continue
            val currentRpm = recent.count { now - it < 60_000L }
            val previousRpm = recent.count { now - it in 60_000L until 120_000L }
            val threshold = b.dynamicThreshold
            if (currentRpm >= threshold * 0.95) {
                predictedBusy.add(bk)
            } else if (previousRpm > 0 && currentRpm > previousRpm * 2.0 && currentRpm >= threshold * 0.8) {
                predictedBusy.add(bk)
            }
        }
    }

    fun isPredictedBusy(bk: BucketKey): Boolean = bk in predictedBusy

    fun getWarmupMultiplier(b: BucketData): Double {
        if (b.totalFailures == 0) return 1.0
        return when {
            b.warmupProgress * 3 < tuning.warmupTarget -> 0.3
            b.warmupProgress * 3 < tuning.warmupTarget * 2 -> 0.6
            b.warmupProgress < tuning.warmupTarget -> 0.9
            else -> 1.0
        }
    }

    fun getTraeMultiplier(bk: BucketKey, now: Long = nowMillis()): Double {
        val b = bucket(bk)
        val recent = b.rpmTrend.filter { now - it < 300_000L }
        if (recent.size < 5) return 1.0
        val window = tuning.traeTrendWindowMs
        val recentRpm = recent.count { now - it < window }
        val previousRpm = recent.count { now - it >= window && now - it < window * 2 }
        if (previousRpm == 0) return if (recentRpm > 0) 0.9 else 1.0
        val slope = recentRpm.toDouble() / previousRpm
        return when {
            slope > 1.5 -> 0.6
            slope < 1.0 -> min(1.3, 1.0 + (1.0 - slope) * 0.3)
            else -> maxOf(0.6, 1.0 - (slope - 1.0) / 0.5 * 0.4)
        }
    }

    fun runLobsterMolting(now: Long = nowMillis()) {
        if (now - lastLobsterCheck < tuning.lobsterCheckIntervalMs) return
        lastLobsterCheck = now
        val expired = moltingKeys.filter { now >= it.value }.keys.toList()
        expired.forEach { moltingKeys.remove(it) }
        val overloaded = HashSet<BucketKey>()
        for ((bk, b) in buckets) {
            if (bk.scope() in moltingKeys) continue
            val rpm = b.rpmTrend.count { now - it < 60_000L }
            if (rpm >= b.dynamicThreshold * tuning.lobsterOverloadThreshold) {
                overloaded.add(bk.scope())
            }
        }
        for (keyId in overloaded) {
            if (keyId !in moltingKeys) {
                moltingKeys[keyId] = now + tuning.lobsterMoltDurationMs
                addLog(now, "INFO", "-", keyId.keyId.take(8), "算法16 触发脱壳 ${tuning.lobsterMoltDurationMs / 1000}s")
            }
        }
    }

    private fun getLobsterMultiplier(keyId: BucketKey, now: Long = nowMillis()): Double {
        val until = moltingKeys[keyId]
        if (until != null) {
            if (now < until) return tuning.lobsterMoltScoreMultiplier
            moltingKeys.remove(keyId)
        }
        return 1.0
    }

    private fun getRoundRobinMultiplier(bucketCount: Int): Double = 1.0 / (bucketCount + 1)

    private fun getFairDispatchCount(bk: BucketKey, now: Long): Pair<Int, Int> {
        val cutoff = now - tuning.fairWindowMs
        fun recent(times: ArrayDeque<Long>?): Int {
            if (times == null) return 0
            while (times.isNotEmpty() && times.first() <= cutoff) times.removeFirst()
            return times.size
        }
        return recent(bucketRecentUsage[bk]) to recent(keyRecentUsage[bk.scope()])
    }

    private fun recordKeyUsage(bk: BucketKey, now: Long) {
        dispatchSequence++
        keyRecentUsage.getOrPut(bk.scope()) { ArrayDeque() }.apply {
            addLast(now)
            while (size > 2000) removeFirst()
        }
        bucketRecentUsage.getOrPut(bk) { ArrayDeque() }.apply {
            addLast(now)
            while (size > 500) removeFirst()
        }
        bucketDispatchSeq[bk] = dispatchSequence
    }

    fun recordTtfb(providerId: String, keyId: String, model: String, seconds: Double) {
        bucket(BucketKey(providerId, keyId, model)).recordTtfb(seconds)
    }

    /** 模型级实测首字时间 P90（秒）；样本不足/无记录返回 0。用于 auto 质量让赛的等待可达性判断。 */
    fun modelTtfbP90(model: String): Double {
        val values = ArrayList<Double>()
        for ((bk, b) in buckets) {
            if (bk.model == model) values.addAll(b.ttfbTimes)
        }
        if (values.isEmpty()) return 0.0
        values.sort()
        val idx = (values.size * 9 - 1) / 10
        return values[idx]
    }

    fun recordBucketInflightStart(providerId: String, keyId: String, model: String) {
        bucket(BucketKey(providerId, keyId, model)).inflightCount++
    }

    fun recordBucketInflightEnd(providerId: String, keyId: String, model: String) {
        val b = bucket(BucketKey(providerId, keyId, model))
        b.inflightCount = (b.inflightCount - 1).coerceAtLeast(0)
        val scope = BucketKey(providerId, keyId, "")
        val left = (keyInflight[scope] ?: 0) - 1
        if (left > 0) {
            keyInflight[scope] = left
            keyInflightLast[scope] = nowMillis()
        } else {
            keyInflight.remove(scope)
            keyInflightLast.remove(scope)
        }
    }

    // ------------------------------------------------------------------
    // 算法 16：自愈引擎（每 60s 四级自愈 + 僵尸在途清理）
    // ------------------------------------------------------------------

    fun runSelfHeal(keys: List<KeyRef>, now: Long = nowMillis()) {
        // 僵尸 key inflight 清理（60s 节流）
        if (now - lastInflightCleanup >= 60_000L) {
            lastInflightCleanup = now
            val stale = keyInflight.keys.filter { kid ->
                (keyInflight[kid] ?: 0) <= 0 ||
                    (keyInflightLast[kid]?.let { now - it > tuning.inflightTimeoutMs } ?: false)
            }
            if (stale.isNotEmpty()) {
                val expired = stale.toSet()
                for ((bk, b) in buckets) if (bk.scope() in expired) b.inflightCount = 0
            }
            stale.forEach {
                keyInflight.remove(it)
                keyInflightLast.remove(it)
            }
        }
        if (now - lastHealCheck < 60_000L) return
        lastHealCheck = now
        for ((bk, b) in buckets) {
            if (b.healAction != null && now >= b.healUntil) {
                b.healAction = null
                b.healUntil = 0L
                b.warmupProgress = 0
            }
            val failure = b.lastFailureAt ?: continue
            if (b.healAction != null || failure == b.lastHealedFailure ||
                failure < (b.lastSuccessAt ?: 0L) || now - failure >= tuning.healthDecayMs
            ) continue
            val (action, duration) = when {
                b.healthHistory.size >= 5 && b.healthHistory.takeLast(5).all { it < 20 } -> "heavy" to 1_800_000L
                b.cooldownHistory.count { now - it < 600_000L } > 5 -> "medium" to 7_200_000L
                b.healthHistory.size >= 3 && b.healthHistory.takeLast(3).all { it < 40 } &&
                    b.getSuccessRate() < 60 -> "light" to 30_000L
                else -> continue
            }
            b.healAction = action
            b.healUntil = now + duration
            b.lastHealedFailure = failure
            stats.totalHealActions++
            addLog(now, "WARN", bk.model, bk.keyId.take(8), "自愈隔离 $action，等待 ${duration / 1000} 秒")
        }
        healthyKeyCount = countHealthyKeys(keys, now)
        val total = keys.map { it.scope() }.distinct().size
        if (total > 0 && healthyKeyCount < min(3, total) && !stats.degradedMode) {
            stats.degradedMode = true
            stats.totalHealActions++
            addLog(now, "WARN", "-", "-", "算法16 触发全局降级模式: 健康密钥数=$healthyKeyCount")
        } else if (healthyKeyCount >= min(5, total) && stats.degradedMode) {
            stats.degradedMode = false
        }
    }

    private fun countHealthyKeys(keys: List<KeyRef>, now: Long): Int {
        val activeIds = keys.filter { it.usable(now) }.map { it.scope() }.toSet()
        val badKeys = HashSet<BucketKey>()
        for ((bk, b) in buckets) {
            if (bk.scope() in activeIds && (b.healthScore < 50 || b.isCooledDown(now) ||
                    b.isIsolated(now) || b.isHealing(now) || (b.consecutive5xx >= 4 &&
                    (b.first5xxTime?.let { now - it < tuning.xx5RecoverySeconds * 1000L } ?: true)))) {
                badKeys.add(bk.scope())
            }
        }
        return (activeIds - badKeys).size
    }

    /** 统一背景算法节拍：每次调度前或定时调用，内部各自带 30s/60s/120s 节流。 */
    @Synchronized
    fun tick(keys: List<KeyRef>, now: Long = nowMillis()) {
        quotaUntil.entries.removeAll { it.value <= now }
        updateAdaptiveThresholds(keys, now)
        updateHealthScores(now)
        updateLoadPrediction(now)
        runLobsterMolting(now)
        runSelfHeal(keys, now)
    }

    // ------------------------------------------------------------------
    // 算法 11 动态阈值 / 算法 12 优先级排序 / 算法 14 公平负载 / 算法 15 并发控制
    // ------------------------------------------------------------------

    private fun calculateScore(k: KeyRef, model: String, baseWeight: Double, now: Long): Double {
        val bk = bucketKey(k, model)
        val b = bucket(bk)
        val m5xx = get5xxMultiplier(b, now)
        val mIso = getIsolationMultiplier(b, now)
        val mHealth = getBaseWeightMultiplier(b)
        val mWarmup = getWarmupMultiplier(b)
        val mTrae = getTraeMultiplier(bk, now)
        val mLobster = getLobsterMultiplier(k.scope(), now)
        return baseWeight * m5xx * mIso * mHealth * mWarmup * mTrae * mLobster
    }

    private data class Candidate(
        val key: KeyRef,
        val score: Double,
        val keyInflight: Int,
        val inflight: Int,
        val bucketCount: Int,
        val keyCount: Int,
        val dispatchSeq: Long,
        val latency: Double,
    )

    /**
     * 核心调度：选一把可用的 key。
     * @param excludeKeys 请求级排除集合（重试链路传入已尝试的桶，保证每次重试换 key）
     */
    fun selectKey(
        model: String,
        keys: List<KeyRef>,
        excludeKeys: Set<BucketKey> = emptySet(),
        reserve: Boolean = true,
        now: Long = nowMillis(),
        allKeys: List<KeyRef> = keys,
    ): KeyRef? {
        tick(allKeys, now)
        stats.totalSelectCalls++
        if (keys.isEmpty()) {
            stats.totalNoneReturns++
            return null
        }
        val requestedType = detectModelType(model)
        var upstreams = keys.filter { it.modelType == "any" || it.modelType == requestedType }
        if (upstreams.isEmpty() && requestedType != "chat") {
            upstreams = keys.filter { it.modelType == "chat" }
        }
        if (upstreams.isEmpty()) {
            stats.totalNoneReturns++
            return null
        }

        val eligible = upstreams.filter { key ->
            val bk = bucketKey(key, model)
            val b = bucket(bk)
            val limit = upstreamLimit(key)
            b.dynamicThreshold = limit ?: key.switchThreshold.takeIf { it > 0 } ?: 38
            bk !in excludeKeys && key.usableForModel(model, now) && !isUpstreamBlocked(key, now) &&
                (limit == null || keyRpm(key, now) < limit) &&
                !b.isCooledDown(now) && !b.isIsolated(now) && !b.isHealing(now)
        }
        if (eligible.isEmpty()) {
            stats.totalNoneReturns++
            addLog(now, "WARN", model, "-", "无可用密钥（全部冷却、隔离、停用或已排除）")
            return null
        }

        val latencyAware = tuning.latencyAware
        val candidates = ArrayList<Candidate>(eligible.size)
        for (k in eligible) {
            val bk = bucketKey(k, model)
            val b = bucket(bk)
            val baseWeight = if (k.weight > 0f) k.weight.toDouble() else 1.0
            val score = calculateScore(k, model, baseWeight, now)
            if (score <= 0.0 || !score.isFinite()) continue
            val (bucketCount, keyCount) = getFairDispatchCount(bk, now)
            val dispatchSeq = bucketDispatchSeq[bk] ?: 0L
            val inflight = b.inflightCount
            val ki = keyInflight[k.scope()] ?: 0
            val latency = if (latencyAware) {
                var l = b.getAvgTtfb()
                if (l <= 0) l = b.getP95Rt()
                if (l <= 0) l = b.getAvgRt()
                if (l <= 0) l = tuning.latencyNeutral
                l
            } else 0.0
            candidates.add(Candidate(k, score, ki, inflight, bucketCount, keyCount, dispatchSeq, latency))
        }

        val bestScore = candidates.maxOfOrNull { it.score }
        if (bestScore == null) {
            stats.totalNoneReturns++
            addLog(now, "WARN", model, "-", "所有候选均已熔断或无有效权重")
            return null
        }
        val minimum = if (stats.degradedMode || candidates.size <= tuning.smallPoolFallbackKeys) {
            tuning.minCandidates.coerceIn(1, candidates.size)
        } else 1
        val availableFloor = if (minimum == 1) bestScore else candidates.map { it.score }.sortedDescending()[minimum - 1]
        lastScoreFloor = min(tuning.healthScoreSoftFloor, availableFloor)
        var filtered = candidates.filter { it.score >= lastScoreFloor }

        // 软忙过滤（predicted_busy / soft_busy），保障最小候选数
        val busyKeys = filtered.mapNotNullTo(HashSet()) { c ->
            val bk = bucketKey(c.key, model)
            c.key.scope().takeIf { isSoftBusy(bk, now) || checkAndMarkSoftBusy(bk, now) || isPredictedBusy(bk) }
        }
        if (busyKeys.isNotEmpty() && filtered.size - busyKeys.size >= tuning.minCandidates) {
            filtered = filtered.filter { it.key.scope() !in busyKeys }
        }

        val best = filtered.minWith(
            compareBy<Candidate>(
                { it.key.scope() in busyKeys },
                { it.keyInflight },
                { it.inflight },
                { -it.score * getRoundRobinMultiplier(it.bucketCount) },
                { it.bucketCount },
                { it.keyCount },
                { it.latency },
                { it.dispatchSeq },
            )
        )
        recordKeyUsage(bucketKey(best.key, model), now)
        if (reserve) reserveKey(best.key.scope(), now)
        addLog(
            now, "INFO", model, best.key.label.ifEmpty { best.key.keyId.take(8) },
            "选中 key score=${best.score.asScore()} 候选=${filtered.size} keyInflight=${best.keyInflight} bucketUsed=${best.bucketCount}",
        )
        return best.key
    }

    private fun reserveKey(keyId: BucketKey, now: Long) {
        keyInflight[keyId] = (keyInflight[keyId] ?: 0) + 1
        keyInflightLast[keyId] = now
    }

    // ------------------------------------------------------------------
    // 请求频率和响应记录
    // ------------------------------------------------------------------

    fun recordDispatch(providerId: String, keyId: String, model: String, now: Long = nowMillis()) {
        val b = bucket(BucketKey(providerId, keyId, model))
        b.timestamps.addLast(now)
        b.getRpm(now)
        b.rpmTrend.addLast(now)
        while (b.rpmTrend.isNotEmpty() && now - b.rpmTrend.first() >= 300_000L) b.rpmTrend.removeFirst()
    }

    fun recordResponse(
        providerId: String,
        keyId: String,
        model: String,
        success: Boolean,
        rtSeconds: Double,
        statusCode: Int,
        failureType: String = "",
        countAuthFail: Boolean = true,
        now: Long = nowMillis(),
        countDispatch: Boolean = true,
    ) {
        if (countDispatch) recordDispatch(providerId, keyId, model, now)
        val b = bucket(BucketKey(providerId, keyId, model))
        if (rtSeconds > 0) {
            b.responseTimes.addLast(rtSeconds)
            while (b.responseTimes.size > 50) b.responseTimes.removeFirst()
        }
        b.totalRequests++
        stats.totalRequests++
        if (success) {
            stats.totalSuccess++
            b.totalSuccess++
            b.consecutive5xx = 0
            b.first5xxTime = null
            b.consecutiveConnFail = 0
            b.consecutive403 = 0
            b.consecutive429 = 0
            b.consecutive404 = 0
            b.lastSuccessAt = now
        } else {
            stats.totalFailures++
            b.totalFailures++
            b.lastFailureAt = now
            b.lastFailureType = failureType
            if (statusCode < 500 && failureType != "5xx" && b.consecutive5xx < 4) {
                b.consecutive5xx = 0
                b.first5xxTime = null
            }
            if (failureType != "conn_error" && failureType != "ssl_error") b.consecutiveConnFail = 0
            if (statusCode != 429 && failureType != "429") b.consecutive429 = 0
            if (statusCode != 403) b.consecutive403 = 0
            if (statusCode != 404) b.consecutive404 = 0
            when {
                statusCode == 429 || failureType == "429" -> b.total429++
                statusCode >= 500 || failureType == "5xx" -> {
                    b.total5xx++
                    b.consecutive5xx++
                    b.first5xxTime = now
                }
                failureType == "timeout" || failureType == "first_byte_timeout" -> b.totalTimeout++
                failureType == "conn_error" -> {
                    b.totalConnError++
                    b.consecutiveConnFail++
                }
                failureType == "ssl_error" -> {
                    b.totalSslError++
                    b.consecutiveConnFail++
                }
                statusCode in 400..499 || failureType in setOf("4xx", "not_found", "degraded") -> b.total4xx++
            }
        }
        if (success && b.warmupProgress < tuning.warmupTarget) b.warmupProgress++

        val scope = BucketKey(providerId, keyId, "")
        if (!success && (statusCode == 403 || statusCode == 401) && countAuthFail) {
            val count = (keyConsecutiveAuthFail[scope] ?: 0) + 1
            keyConsecutiveAuthFail[scope] = count
            if (count >= tuning.authFailDeactivateThreshold) {
                if (autoDeactivatedKeys.putIfAbsent(scope, "连续${count}次认证失败自动停用") == null) {
                    addLog(now, "ERROR", model, keyId.take(8), "密钥自动停用: 连续${count}次认证失败")
                }
            }
        } else if (success || statusCode in 400..499) {
            keyConsecutiveAuthFail.remove(scope)
        }
    }

    /**
     * 失败统一记账：写桶计数 → 触发隔离（连接类失败）→ 触发桶级冷却。
     * @return 本次冷却秒数（0 表示未触发冷却）
     */
    fun onFailure(
        key: KeyRef,
        model: String,
        statusCode: Int,
        failureType: String,
        rtSeconds: Double,
        retryAfterSeconds: Int? = null,
        now: Long = nowMillis(),
        countDispatch: Boolean = true,
    ): Int {
        if (countDispatch) recordDispatch(key.providerId, key.keyId, model, now)
        if (statusCode in setOf(400, 413, 422)) return 0
        recordResponse(
            key.providerId, key.keyId, model,
            success = false, rtSeconds = rtSeconds, statusCode = statusCode,
            failureType = failureType,
            countAuthFail = statusCode == 401 || (statusCode == 403 && failureType != "insufficient_quota"),
            now = now, countDispatch = false,
        )
        if (failureType == "insufficient_quota") {
            val delay = (retryAfterSeconds ?: tuning.cooldown403Seconds).coerceIn(10, 3600)
            val scope = if (key.quotaSkipPerModel) bucketKey(key, model) else key.scope()
            val until = maxOf(quotaUntil[scope] ?: 0L, now + delay * 1000L)
            quotaUntil[scope] = until
            stats.totalCooldownsTriggered++
            return ((until - now + 999) / 1000L).toInt()
        }
        if (failureType == "conn_error" || failureType == "ssl_error") {
            triggerIsolation(key.providerId, key.keyId, model, failureType, now)
        }
        val reason = when {
            statusCode == 429 || failureType == "429" -> "429"
            statusCode == 403 -> "403"
            statusCode == 404 -> "404"
            failureType == "timeout" || failureType == "first_byte_timeout" -> "timeout"
            statusCode >= 500 || failureType == "5xx" -> "5xx"
            else -> failureType.ifEmpty { "error" }
        }
        return triggerHardCooldown(key.providerId, key.keyId, model, reason, retryAfterSeconds, now)
    }

    // ------------------------------------------------------------------
    // 管理操作（后台面板）
    // ------------------------------------------------------------------

    @Synchronized
    fun unfreezeBucket(providerId: String, keyId: String, model: String) {
        val b = bucket(BucketKey(providerId, keyId, model))
        b.cooldownUntil = 0L
        b.isolationUntil = 0L
        b.healAction = null
        b.healUntil = 0L
        b.consecutive429 = 0
        b.consecutive5xx = 0
        b.consecutive403 = 0
        b.consecutive404 = 0
        b.consecutiveConnFail = 0
        b.warmupProgress = 0
        b.first5xxTime = null
        b.lastHealedFailure = b.lastFailureAt
        b.cooldownHistory.clear()
        val scope = BucketKey(providerId, keyId, "")
        keyConsecutiveAuthFail.remove(scope)
        autoDeactivatedKeys.remove(scope)
    }

    @Synchronized
    fun resetAllState() {
        buckets.clear()
        softBusy.clear()
        predictedBusy.clear()
        moltingKeys.clear()
        keyInflight.clear()
        keyInflightLast.clear()
        bucketRecentUsage.clear()
        keyRecentUsage.clear()
        bucketDispatchSeq.clear()
        keyConsecutiveAuthFail.clear()
        autoDeactivatedKeys.clear()
        quotaUntil.clear()
        logs.clear()
        stats = SchedulerStats()
        dispatchSequence = 0
        lastThresholdUpdate = 0
        lastHealthUpdate = 0
        lastHealCheck = 0
        lastLobsterCheck = 0
        lastInflightCleanup = 0
        healthyKeyCount = 0
        lastScoreFloor = tuning.healthScoreSoftFloor
    }

    @Synchronized
    fun autoDeactivatedReason(keyId: String, providerId: String? = null): String? =
        autoDeactivatedKeys.entries.firstOrNull { (bk, _) ->
            bk.keyId == keyId && (providerId == null || bk.providerId == providerId)
        }?.value

    @Synchronized
    fun activateKey(keyId: String, providerId: String? = null) {
        fun matches(bk: BucketKey) = bk.keyId == keyId && (providerId == null || bk.providerId == providerId)
        autoDeactivatedKeys.keys.removeAll(::matches)
        quotaUntil.keys.removeAll(::matches)
        keyConsecutiveAuthFail.keys.removeAll(::matches)
        for ((bk, b) in buckets) {
            if (matches(bk) && b.lastFailureType in setOf("401", "403")) {
                b.cooldownUntil = 0L
                b.consecutive403 = 0
                b.lastHealedFailure = b.lastFailureAt
            }
        }
    }

    @Synchronized
    fun recordResume() {
        stats.totalResumes++
    }

    @Synchronized
    fun addLog(time: Long, level: String, model: String, keyLabel: String, message: String) {
        logs.addLast(DispatchLogEntry(time, level, model, keyLabel, message))
        while (logs.size > 200) logs.removeFirst()
    }

    @Synchronized
    fun recentLogs(limit: Int = 100): List<DispatchLogEntry> = logs.takeLast(limit).reversed()

    // ------------------------------------------------------------------
    // 后台快照
    // ------------------------------------------------------------------

    @Synchronized
    fun snapshotBuckets(keys: List<KeyRef>, now: Long = nowMillis()): List<BucketSnapshot> {
        updateLoadPrediction(now)
        val keyMap = keys.associateBy { it.providerId to it.keyId }
        return buckets.map { (bk, b) ->
            val ref = keyMap[bk.providerId to bk.keyId]
            BucketSnapshot(
                providerId = bk.providerId,
                providerName = ref?.providerName ?: bk.providerId,
                keyId = bk.keyId,
                keyLabel = ref?.label?.ifEmpty { bk.keyId.take(8) } ?: bk.keyId.take(8),
                model = bk.model,
                rpm = b.getRpm(now),
                threshold = b.dynamicThreshold,
                successRate = b.getSuccessRate(),
                p95Rt = b.getP95Rt(),
                avgTtfb = b.getAvgTtfb(),
                healthScore = b.healthScore,
                totalRequests = b.totalRequests,
                totalSuccess = b.totalSuccess,
                totalFailures = b.totalFailures,
                consecutive429 = b.consecutive429,
                consecutive5xx = b.consecutive5xx,
                consecutive403 = b.consecutive403,
                consecutive404 = b.consecutive404,
                warmupProgress = b.warmupProgress,
                inflight = b.inflightCount,
                cooldownRemainingMs = (maxOf(b.cooldownUntil, quotaUntil[bk] ?: 0L, quotaUntil[bk.scope()] ?: 0L) - now).coerceAtLeast(0),
                isolationRemainingMs = (b.isolationUntil - now).coerceAtLeast(0),
                healAction = b.healAction.takeIf { b.isHealing(now) },
                softBusy = isSoftBusy(bk, now),
                predictedBusy = predictedBusy.contains(bk),
                molting = (moltingKeys[bk.scope()] ?: 0L) > now,
                autoDeactivated = bk.scope() in autoDeactivatedKeys,
            )
        }
    }

    @Synchronized
    fun overview(keys: List<KeyRef>, now: Long = nowMillis()): SchedulerOverview {
        updateLoadPrediction(now)
        buckets.keys.forEach { isSoftBusy(it, now) }
        val healthy = countHealthyKeys(keys, now)
        return SchedulerOverview(
            totalSelectCalls = stats.totalSelectCalls,
            totalNoneReturns = stats.totalNoneReturns,
            totalRequests = stats.totalRequests,
            totalSuccess = stats.totalSuccess,
            totalFailures = stats.totalFailures,
            totalRetries = stats.totalRetries,
            totalResumes = stats.totalResumes,
            totalCooldownsTriggered = stats.totalCooldownsTriggered,
            totalIsolationsTriggered = stats.totalIsolationsTriggered,
            totalHealActions = stats.totalHealActions,
            degradedMode = stats.degradedMode,
            healthyKeys = healthy,
            totalKeys = keys.size,
            activeBuckets = buckets.size,
            algorithms = algorithmInfos(keys.size, healthy),
        )
    }

    private fun algorithmInfos(totalKeys: Int, healthy: Int): List<AlgorithmInfo> {
        val faults = buckets.entries.filter { it.value.total429 > 0 || it.value.total5xx > 0 }
        val faultyModels = faults.map { it.key.model }.distinct().size
        val limited = faults.sumOf { it.value.total429 }
        val serverErrors = faults.sumOf { it.value.total5xx }
        return listOf(
            AlgorithmInfo(1, "RPM 滑动窗口计数器", "状态追踪", "60 秒滑动窗口统计每个桶的 RPM", "窗口 ${60}s / 桶 ${buckets.size} 个"),
            AlgorithmInfo(2, "软繁忙检测器", "状态追踪", "RPM 超阈值标记软繁忙并跳过（80% 滞回），不冷却", "软忙 ${softBusy.size} / 预判繁忙 ${predictedBusy.size}"),
            AlgorithmInfo(3, "自适应阈值调节器", "动态调参", "每 30s 按 key switchThreshold 刷新阈值，默认 38 RPM", "更新次数节流 30s"),
            AlgorithmInfo(4, "自适应冷却时长计算器", "故障保护", "429→120s×2ⁿ cap 1800；403→300s×2ⁿ cap 1800；404→600s×2ⁿ cap 3600；超时 120s", "冷却触发 ${stats.totalCooldownsTriggered} 次"),
            AlgorithmInfo(5, "桶级隔离管理器", "故障保护", "连续 3 次连接失败隔离桶 ${tuning.isolationSeconds}s", "隔离触发 ${stats.totalIsolationsTriggered} 次"),
            AlgorithmInfo(6, "全局故障密度监控器", "全局保护", "全局失败率统计与降级模式", "失败 ${stats.totalFailures}/${stats.totalRequests} · " + if (stats.degradedMode) "降级模式中" else "正常"),
            AlgorithmInfo(7, "模型级健康追踪器", "全局保护", "记录模型级 429/5xx 累积（对齐 v18.82：不屏蔽模型）", "异常模型 $faultyModels · 429 $limited · 5xx $serverErrors"),
            AlgorithmInfo(8, "基础权重计算器", "权重计算", "5xx 连续退避乘数 1.0→0.8→0.5→0.2→0（${tuning.xx5RecoverySeconds}s 恢复 0.8）", "权重 × 健康 × 预热 × 趋势"),
            AlgorithmInfo(9, "P95 延迟追踪器", "权重计算", "追踪桶 P95 延迟与 TTFB，延迟感知排序", if (tuning.latencyAware) "延迟感知 开启" else "延迟感知 关闭"),
            AlgorithmInfo(10, "健康度评估器", "权重计算", "成功率 40% + 响应时间 20% + 429 率 20% + 5xx 率 20%；失败 10 分钟衰减自愈", "健康 key $healthy/$totalKeys"),
            AlgorithmInfo(11, "动态阈值调节器", "权重计算", "按可用候选权重调整软下限，保留熔断", "最近下限 ${lastScoreFloor.asScore()}"),
            AlgorithmInfo(12, "优先级排序器", "选择", "严格公平排序：软忙→key 在途→桶在途→健康分→公平计数→延迟→序号", "选择 ${stats.totalSelectCalls} 次 / 空 ${stats.totalNoneReturns} 次"),
            AlgorithmInfo(13, "冷密钥渐进式预热器", "恢复", "冷却恢复后前 ${tuning.warmupTarget} 次成功请求渐进恢复权重 0.3→0.6→0.9→1.0（未失败过 key 不受罚）", "目标 ${tuning.warmupTarget}"),
            AlgorithmInfo(14, "请求级负载均衡", "选择", "${tuning.fairWindowMs / 1000}s 窗口加权轮询和分配序号", "分配序号 ${dispatchSequence}"),
            AlgorithmInfo(15, "全局并发控制器", "并发控制", "key 级在途计数优先分散并发，${tuning.inflightTimeoutMs / 1000}s 僵尸兜底清理", "在途 key ${keyInflight.size}"),
            AlgorithmInfo(16, "自愈引擎", "恢复", "60s 周期：轻度观察/中度流量迁移/重度移出候选池/全局降级 + 脱壳", "自愈动作 ${stats.totalHealActions} 次"),
        )
    }
}

/** 模型类型判断（image / video / chat），对齐网关 detect_model_type 的简化实现。 */
fun detectModelType(model: String): String {
    val m = model.lowercase()
    return when {
        m.contains("flux") || m.contains("dall-e") || m.contains("stable-diffusion") ||
            m.contains("sdxl") || m.contains("image") || m.contains("imagen") -> "image"
        m.contains("video") || m.contains("sora") || m.contains("veo") || m.contains("kling") -> "video"
        else -> "chat"
    }
}

/** 仅用于展示的两位小数格式化（commonMain 无 String.format）。 */
fun Double.asScore(): String {
    val scaled = kotlin.math.round(this * 100.0).toLong()
    val sign = if (scaled < 0) "-" else ""
    val abs = if (scaled < 0) -scaled else scaled
    return "$sign${abs / 100}.${(abs % 100).toString().padStart(2, '0')}"
}