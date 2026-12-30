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
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject

@Serializable
data class AmdKeyUsage(
    val keyId: String,
    val label: String = "",
    val maskedKey: String = "",
    val enabled: Boolean = true,
    val ok: Boolean = false,
    val error: String = "",
    val rpmLimit: Int = 0,
    val dailyLimitUsd: Double = 0.0,
    val dailyUsedUsd: Double = 0.0,
    val dailyRemainingUsd: Double = 0.0,
    val resetAt: String = "",
    val resetEpoch: Long = 0,
    val resetTimezone: String = "",
    val todayRequests: Int = 0,
    val todayCostUsd: Double = 0.0,
    val creditsTier: String = "",
    val paidToday: Boolean = false,
)

@Serializable
data class AmdUsageSummary(
    val enabled: Boolean = false,
    val providerName: String = "",
    val keyCount: Int = 0,
    val okCount: Int = 0,
    val failedCount: Int = 0,
    val totalDailyLimitUsd: Double = 0.0,
    val totalDailyUsedUsd: Double = 0.0,
    val totalDailyRemainingUsd: Double = 0.0,
    /** 今日已用完（剩余额度 <= 0.000001）的 Key 数量 */
    val exhaustedCount: Int = 0,
    /** 所有 Key 中最早到达的重置时间（ISO 字符串与 epoch 秒），即「最新重置的 Key 时间」= 下一次重置 */
    val nextResetAt: String = "",
    val nextResetEpoch: Long = 0,
    /** 最近一次已经过去的重置时间（用于对照） */
    val lastResetAt: String = "",
    val resetTimezone: String = "",
    val lastUpdatedAt: Long = 0,
    val refreshing: Boolean = false,
    val error: String = "",
    val keys: List<AmdKeyUsage> = emptyList(),
)

/**
 * AMD Radeon Token Factory 官方用量接口 `GET {baseUrl}/usage` 聚合服务：
 * - 并发查询每个启用 Key 的每日额度（daily_cost_limit_usd / daily_cost_used_usd / daily_cost_remaining_usd）
 *   与重置时间（daily_reset_at / daily_reset_epoch / daily_reset_timezone）；
 * - 汇总每日所有 Key 的余额总额（上限总额、已用总额、剩余总额），并给出最早到达的下一次重置时间；
 * - 结果内存缓存 + 磁盘缓存（amd_usage_cache.json），后台定时刷新（默认 60 秒，可手动强制刷新），
 *   网络失败时保留上次成功数据并标注错误。
 */
class AmdUsageService(
    private val dataDir: String,
    private val configProvider: () -> GatewayConfig,
    private val transportFactory: (String) -> HttpTransport = { proxy -> if (proxy.isBlank()) createHttpTransport() else createHttpTransport(proxy) },
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }
    private val cacheFile = File(dataDir, "amd_usage_cache.json")
    private val lock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var started = false
    @Volatile private var cache: AmdUsageSummary = loadCache()
    @Volatile private var refreshing: Boolean = false
    @Volatile private var lastError: String = ""
    @Volatile private var rpmLimitProviderId: String = ""
    @Volatile private var rpmLimitsByKey: Map<String, Int> = emptyMap()
    @Volatile private var dailyExhaustedUntilByKey: Map<String, Long> = emptyMap()

    init {
        synchronized(lock) {
            if (cache.lastUpdatedAt > 0 && cache.lastUpdatedAt < nowMillis() - 7L * 24 * 3600 * 1000) {
                // 过期太久的缓存不直接展示旧额度
                cache = cache.copy(keys = emptyList(), error = "上次刷新数据已过期，正在重新获取")
            }
        }
        rebuildRpmLimits("", cache.keys)
    }

    /** 当前配置渠道下某把 Key 由上游 `/usage` 返回的 RPM 硬上限；不适用或未刷新时返回 null。 */
    fun rpmLimitFor(providerId: String, keyId: String): Int? {
        if (!matchesProvider(providerId)) return null
        return rpmLimitsByKey[keyId]?.takeIf { it > 0 }
    }

    /** 每日额度已用尽时，返回重置时间戳（毫秒）；未用尽或不适用返回 0。 */
    fun blockedUntilFor(providerId: String, keyId: String, now: Long = nowMillis()): Long {
        if (!matchesProvider(providerId)) return 0L
        val until = dailyExhaustedUntilByKey[keyId] ?: return 0L
        return if (until > now) until else 0L
    }

    private fun matchesProvider(providerId: String): Boolean {
        if (rpmLimitProviderId.isEmpty()) {
            val configuredId = amdProvider(configProvider())?.id ?: return false
            if (configuredId != providerId) return false
            rpmLimitProviderId = configuredId
        }
        return providerId == rpmLimitProviderId
    }

    private fun rebuildRpmLimits(providerId: String, keys: List<AmdKeyUsage>) {
        rpmLimitProviderId = providerId
        rpmLimitsByKey = keys.asSequence()
            .filter { it.ok && it.rpmLimit > 0 }
            .associate { it.keyId to it.rpmLimit }
        dailyExhaustedUntilByKey = keys.asSequence()
            .filter { it.ok && it.dailyRemainingUsd <= 0.000001 && it.resetEpoch > 0 }
            .associate { it.keyId to it.resetEpoch * 1000L }
    }

    private fun loadCache(): AmdUsageSummary = runCatching {
        val t = readTextFile(cacheFile.absolutePath) ?: return@runCatching AmdUsageSummary()
        json.decodeFromString<AmdUsageSummary>(t)
    }.getOrElse { AmdUsageSummary() }

    fun snapshot(): AmdUsageSummary = synchronized(lock) {
        cache.copy(refreshing = refreshing, error = if (lastError.isNotBlank()) lastError else cache.error)
    }

    fun start() {
        if (started) return
        started = true
        scope.launch {
            while (isActive) {
                val cfg = configProvider()
                val amd = amdProvider(cfg)
                if (amd != null && amd.enabled) {
                    runCatching { refreshInternal() }
                        .onFailure { lastError = it.message ?: it::class.simpleName ?: "刷新失败" }
                }
                delay(60_000)
            }
        }
    }

    fun stop() {
        started = false
        scope.cancel()
    }

    fun requestRefresh(): Boolean {
        if (refreshing) return false
        scope.launch { runCatching { refreshInternal() }.onFailure { lastError = it.message ?: "刷新失败" } }
        return true
    }

    private fun amdProvider(cfg: GatewayConfig): ProviderConfig? =
        cfg.providers.firstOrNull { LegacyBridge.officialChannel(it) == "amd" }
            ?: cfg.providers.firstOrNull { it.id == "legacy-amd" }
            ?: cfg.providers.firstOrNull { it.enabled && it.baseUrl.contains("developer.amd.com.cn", ignoreCase = true) }

    private fun keyMask(apiKey: String): String =
        if (apiKey.length <= 10) "****" else apiKey.take(6) + "••••" + apiKey.takeLast(4)

    suspend fun refreshInternal(): AmdUsageSummary = withContext(Dispatchers.IO) {
        if (refreshing) return@withContext snapshot()
        refreshing = true
        lastError = ""
        try {
            val cfg = configProvider()
            val provider = amdProvider(cfg)
            if (provider == null) {
                synchronized(lock) {
                    cache = AmdUsageSummary(enabled = false, providerName = "AMD Radeon", lastUpdatedAt = nowMillis())
                    rebuildRpmLimits("", emptyList())
                    persistLocked()
                }
                return@withContext snapshot()
            }
            val enabledKeys = provider.keys.filter { it.enabled && it.apiKey.isNotBlank() }
            val base = provider.baseUrl.trim().trimEnd('/')
            val transport = runCatching { transportFactory(provider.proxyUrl.trim()) }.getOrElse { createHttpTransport() }
            val items = coroutineScope {
                enabledKeys.map { key ->
                    async {
                        fetchKeyUsage(transport, base, key)
                    }
                }.awaitAll()
            }
            val now = nowMillis()
            val okKeys = items.filter { it.ok }
            val totalLimit = okKeys.sumOf { it.dailyLimitUsd }
            val totalUsed = okKeys.sumOf { it.dailyUsedUsd }
            val totalRemain = okKeys.sumOf { it.dailyRemainingUsd }
            val exhausted = okKeys.count { it.dailyRemainingUsd <= 0.000001 }
            val withReset = items.filter { it.resetEpoch > 0 }
            val next = withReset.minByOrNull { it.resetEpoch }
            val last = withReset.filter { it.resetEpoch * 1000L <= now }.maxByOrNull { it.resetEpoch }
            val timezone = items.firstOrNull { it.resetTimezone.isNotBlank() }?.resetTimezone.orEmpty()
            val err = items.firstOrNull { !it.ok }?.let { "${it.label.ifBlank { it.keyId }}：${it.error}" }.orEmpty()
            val summary = AmdUsageSummary(
                enabled = true,
                providerName = provider.name.ifBlank { "AMD Radeon" },
                keyCount = enabledKeys.size,
                okCount = okKeys.size,
                failedCount = enabledKeys.size - okKeys.size,
                totalDailyLimitUsd = totalLimit,
                totalDailyUsedUsd = totalUsed,
                totalDailyRemainingUsd = totalRemain,
                exhaustedCount = exhausted,
                nextResetAt = next?.resetAt.orEmpty(),
                nextResetEpoch = next?.resetEpoch ?: 0L,
                lastResetAt = last?.resetAt.orEmpty(),
                resetTimezone = timezone,
                lastUpdatedAt = now,
                error = err,
                keys = items,
            )
            synchronized(lock) {
                cache = summary
                rebuildRpmLimits(provider.id, items)
                persistLocked()
            }
            summary
        } catch (e: Exception) {
            lastError = e.message ?: e::class.simpleName ?: "刷新失败"
            synchronized(lock) {
                cache = cache.copy(error = lastError, lastUpdatedAt = if (cache.lastUpdatedAt > 0) cache.lastUpdatedAt else nowMillis())
            }
            snapshot()
        } finally {
            refreshing = false
        }
    }

    private suspend fun fetchKeyUsage(transport: HttpTransport, baseUrl: String, key: com.abzmdbzb.chat.core.model.KeyConfig): AmdKeyUsage {
        val fallback = AmdKeyUsage(keyId = key.id, label = key.label, maskedKey = keyMask(key.apiKey), enabled = true)
        return try {
            val res = transport.execute(
                HttpRequest(
                    url = "$baseUrl/usage",
                    method = "GET",
                    headers = mapOf("Accept" to "application/json", "Authorization" to "Bearer ${key.apiKey}"),
                    readTimeoutMs = 15_000L,
                )
            )
            if (!res.isSuccessful) {
                val msg = res.body.take(160).replace("\n", " ")
                return fallback.copy(ok = false, error = "HTTP ${res.code}：$msg")
            }
            val root = runCatching { json.parseToJsonElement(res.body).jsonObject }.getOrNull()
                ?: return fallback.copy(ok = false, error = "响应不是合法 JSON")
            fallback.copy(
                ok = true,
                rpmLimit = root.intOf("rpm_limit") ?: 0,
                dailyLimitUsd = root.doubleOf("daily_cost_limit_usd") ?: 0.0,
                dailyUsedUsd = root.doubleOf("daily_cost_used_usd") ?: 0.0,
                dailyRemainingUsd = root.doubleOf("daily_cost_remaining_usd") ?: 0.0,
                resetAt = root.strOf("daily_reset_at"),
                resetEpoch = root.longOf("daily_reset_epoch") ?: 0L,
                resetTimezone = root.strOf("daily_reset_timezone"),
                todayRequests = (root["today"] as? JsonObject)?.intOf("requests") ?: 0,
                todayCostUsd = (root["today"] as? JsonObject)?.doubleOf("cost") ?: 0.0,
                creditsTier = root.strOf("tf_credits_tier"),
                paidToday = (root["tf_credits_paid_today"] as? JsonPrimitive)?.contentOrNull == "true",
            )
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (t: Throwable) {
            fallback.copy(ok = false, error = (t.message ?: t::class.simpleName.orEmpty()).take(160))
        }
    }

    private fun persistLocked() {
        runCatching {
            writeAtomicTextFile(cacheFile.absolutePath, json.encodeToString(AmdUsageSummary.serializer(), cache))
            runCatching { cacheFile.setReadable(false, false); cacheFile.setReadable(true, true); cacheFile.setWritable(false, false); cacheFile.setWritable(true, true) }
        }
    }

    private fun JsonObject.strOf(key: String): String = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
}

/** 将内部汇总转换为远程协议 DTO（供 HTTP 接口与管理窗口共用）。 */
fun AmdUsageSummary.toRemoteAmdUsage(): com.abzmdbzb.chat.core.remote.RemoteAmdUsage =
    com.abzmdbzb.chat.core.remote.RemoteAmdUsage(
        enabled = enabled, providerName = providerName, keyCount = keyCount, okCount = okCount, failedCount = failedCount,
        totalDailyLimitUsd = totalDailyLimitUsd, totalDailyUsedUsd = totalDailyUsedUsd,
        totalDailyRemainingUsd = totalDailyRemainingUsd, exhaustedCount = exhaustedCount,
        nextResetAt = nextResetAt, nextResetEpoch = nextResetEpoch, lastResetAt = lastResetAt,
        resetTimezone = resetTimezone, lastUpdatedAt = lastUpdatedAt, refreshing = refreshing, error = error,
        keys = keys.map { k ->
            com.abzmdbzb.chat.core.remote.RemoteAmdKeyUsage(
                keyId = k.keyId, label = k.label, maskedKey = k.maskedKey, enabled = k.enabled, ok = k.ok, error = k.error,
                rpmLimit = k.rpmLimit, dailyLimitUsd = k.dailyLimitUsd, dailyUsedUsd = k.dailyUsedUsd,
                dailyRemainingUsd = k.dailyRemainingUsd, resetAt = k.resetAt, resetEpoch = k.resetEpoch,
                resetTimezone = k.resetTimezone, todayRequests = k.todayRequests, todayCostUsd = k.todayCostUsd,
                creditsTier = k.creditsTier, paidToday = k.paidToday,
            )
        },
    )

private fun JsonObject.intOf(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
private fun JsonObject.longOf(key: String): Long? = (this[key] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
private fun JsonObject.doubleOf(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull
