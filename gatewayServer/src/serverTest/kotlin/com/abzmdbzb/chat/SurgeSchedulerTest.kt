package com.abzmdbzb.chat

import com.abzmdbzb.chat.core.scheduler.BucketKey
import com.abzmdbzb.chat.core.scheduler.KeyRef
import com.abzmdbzb.chat.core.scheduler.SurgeScheduler
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SurgeSchedulerTest {

    private fun key(id: String, weight: Float = 1f, threshold: Int = 0, type: String = "any") = KeyRef(
        providerId = "p1",
        providerName = "测试渠道",
        keyId = id,
        label = id,
        apiKey = "sk-$id",
        weight = weight,
        switchThreshold = threshold,
        modelType = type,
    )

    private val model = "deepseek-ai/deepseek-v3"

    @Test
    fun quotaTemporarilyBlocksOneProviderKeyAcrossModelsAndHonorsRetryAfter() {
        val s = SurgeScheduler()
        val empty = key("one")
        val available = key("two")
        val other = empty.copy(providerId = "p2")
        val now = 100_000L
        s.tuning.authFailDeactivateThreshold = 1
        s.onFailure(empty, "a", 403, "insufficient_quota", 1.0, retryAfterSeconds = 610, now = now)
        s.onFailure(empty, "b", 429, "insufficient_quota", 0.2, retryAfterSeconds = 12, now = now + 11)
        assertNull(s.autoDeactivatedReason("one", "p1"))
        assertFalse(s.hasUsableKey("c", listOf(empty), now + 40_000))
        assertNull(s.selectKey("c", listOf(empty), reserve = false, now = now + 609_999))
        assertEquals(available, s.selectKey("c", listOf(empty, available), reserve = false, now = now + 60_000))
        assertEquals(other, s.selectKey("c", listOf(other), reserve = false, now = now + 60_000))
        assertEquals(empty, s.selectKey("c", listOf(empty), reserve = false, now = now + 610_000))
        assertTrue(s.hasUsableKey("a", listOf(empty), now + 610_000))
    }

    @Test
    fun quotaCooldownRespectsManualRecoveryAndDoesNotBroadenOrdinaryLimits() {
        val s = SurgeScheduler()
        val keys = listOf(key("one"))
        val now = 1_000_000L
        s.onFailure(keys.single(), "a", 429, "429", 0.1, now = now)
        assertTrue(s.hasUsableKey("b", keys, now))
        s.onFailure(keys.single(), "b", 402, "insufficient_quota", 0.1, now = now)
        assertFalse(s.hasUsableKey("c", keys, now))
        assertTrue(s.snapshotBuckets(keys, now).all { it.cooldownRemainingMs > 0 })
        s.activateKey("one", "p1")
        assertTrue(s.hasUsableKey("b", keys, now))
        assertFalse(s.hasUsableKey("a", keys, now))
        s.onFailure(keys.single(), "d", 403, "insufficient_quota", 0.1, now = now)
        s.resetAllState()
        assertTrue(s.hasUsableKey("c", keys, now))
    }

    @Test
    fun selectKey_returnsNullWhenPoolEmpty() {
        val s = SurgeScheduler()
        assertNull(s.selectKey(model, emptyList(), now = 1_000L))
    }

    @Test
    fun selectKey_reservesInflightAndReleasesOnEnd() {
        val s = SurgeScheduler()
        val k = key("k1")
        val picked = s.selectKey(model, listOf(k), now = 1_000L)
        assertNotNull(picked)
        assertEquals("k1", picked.keyId)
        val bucketKey = BucketKey("p1", "k1", model)
        // selectKey 只原子预订单 key 级 inflight；桶级 inflight 由请求发送前/结束后配对记账
        assertEquals(0, s.bucket(bucketKey).inflightCount)
        s.recordBucketInflightStart("p1", "k1", model)
        assertEquals(1, s.bucket(bucketKey).inflightCount)
        s.recordBucketInflightEnd("p1", "k1", model)
        assertEquals(0, s.bucket(bucketKey).inflightCount)
        assertEquals(0, s.stats.totalRequests)
    }

    @Test
    fun selectKey_prefersHigherWeightKey() {
        val s = SurgeScheduler()
        val low = key("low", weight = 1f)
        val high = key("high", weight = 3f)
        val picked = s.selectKey(model, listOf(low, high), reserve = false, now = 1_000L)
        assertEquals("high", picked?.keyId)
    }

    @Test
    fun selectKey_balancesAcrossKeysWithEqualWeight() {
        val s = SurgeScheduler()
        val keys = listOf(key("a"), key("b"), key("c"))
        val counts = mutableMapOf("a" to 0, "b" to 0, "c" to 0)
        repeat(9) {
            val picked = s.selectKey(model, keys, reserve = false, now = 10_000L + it * 10L)
            assertNotNull(picked)
            counts[picked.keyId] = (counts[picked.keyId] ?: 0) + 1
        }
        assertEquals(3, counts["a"])
        assertEquals(3, counts["b"])
        assertEquals(3, counts["c"])
    }

    @Test
    fun upstreamRpmLimitIsHardCapAcrossModelsAndWaitsForWindow() {
        val s = SurgeScheduler(upstreamRpmLimit = { providerId, keyId ->
            if (providerId == "p1" && keyId == "k1") 4 else null
        })
        val k = key("k1", threshold = 18)
        val now = 1_000_000L
        val models = listOf("m1", "m2", "m3", "m4")
        for ((i, m) in models.withIndex()) {
            assertEquals("k1", s.selectKey(m, listOf(k), now = now + i * 1_000L)?.keyId)
            assertEquals(4, s.bucket(BucketKey("p1", "k1", m)).dynamicThreshold)
        }
        // 第 5 次跨模型请求必须被硬限速拦截，且给出最早释放配额前的等待时长
        assertNull(s.selectKey("m5", listOf(k), now = now + 4_000L))
        assertEquals(56_000L, s.rateLimitWaitMs("m5", listOf(k), now = now + 4_000L))
        // 窗口滑过最早一次请求后恢复
        assertNotNull(s.selectKey("m5", listOf(k), now = now + 60_001L))
    }

    @Test
    fun upstreamBlockedKeyIsSkippedWithoutRateWait() {
        val k = key("k1")
        val now = 1_000_000L
        val until = now + 30_000L
        val s = SurgeScheduler(upstreamBlockedUntil = { _, keyId -> if (keyId == "k1") until else 0L })
        assertFalse(s.hasUsableKey(model, listOf(k), now))
        assertNull(s.selectKey(model, listOf(k), now = now))
        assertEquals(0L, s.rateLimitWaitMs(model, listOf(k), now = now))
        assertNotNull(s.selectKey(model, listOf(k), now = until))
    }

    @Test
    fun selectKey_skipsExcludedKeys() {
        val s = SurgeScheduler()
        val a = key("a")
        val picked = s.selectKey(model, listOf(a), excludeKeys = setOf(BucketKey("p1", "a", model)), now = 1_000L)
        assertNull(picked)
    }

    @Test
    fun cooldown429_exponentialBackoffAndRespectRetryAfter() {
        val s = SurgeScheduler()
        val now = 100_000L
        assertEquals(120, s.triggerHardCooldown("p1", "k1", model, "429", now = now))
        assertEquals(240, s.triggerHardCooldown("p1", "k1", model, "429", now = now))
        assertEquals(480, s.triggerHardCooldown("p1", "k1", model, "429", now = now))
        val b = s.bucket(BucketKey("p1", "k1", model))
        assertEquals(now + 480_000L, b.cooldownUntil)
        // 冷却中且被 exclude（同一请求不再用这把 key）→ 不可选
        assertNull(
            s.selectKey(model, listOf(key("k1")), excludeKeys = setOf(BucketKey("p1", "k1", model)), now = now + 1_000L)
        )
        // Retry-After 优先，且限制在 [10, 3600]
        assertEquals(1200, s.triggerHardCooldown("p1", "k2", model, "429", retryAfterSeconds = 1200, now = now))
        assertEquals(3600, s.triggerHardCooldown("p1", "k3", model, "429", retryAfterSeconds = 99999, now = now))
        assertEquals(10, s.triggerHardCooldown("p1", "k4", model, "429", retryAfterSeconds = 1, now = now))
    }

    @Test
    fun cooldown403And404_capsApplied() {
        val s = SurgeScheduler()
        val now = 100_000L
        assertEquals(300, s.triggerHardCooldown("p1", "k1", model, "403", now = now))
        assertEquals(600, s.triggerHardCooldown("p1", "k1", model, "403", now = now))
        assertEquals(1200, s.triggerHardCooldown("p1", "k1", model, "403", now = now))
        assertEquals(1800, s.triggerHardCooldown("p1", "k1", model, "403", now = now))
        assertEquals(1800, s.triggerHardCooldown("p1", "k1", model, "403", now = now))

        assertEquals(600, s.triggerHardCooldown("p2", "k2", model, "404", now = now))
        assertEquals(1200, s.triggerHardCooldown("p2", "k2", model, "404", now = now))
        assertEquals(2400, s.triggerHardCooldown("p2", "k2", model, "404", now = now))
        assertEquals(3600, s.triggerHardCooldown("p2", "k2", model, "404", now = now))
        assertEquals(3600, s.triggerHardCooldown("p2", "k2", model, "404", now = now))

        assertEquals(120, s.triggerHardCooldown("p3", "k3", model, "timeout", now = now))
        assertEquals(60, s.triggerHardCooldown("p3", "k3", model, "5xx", now = now))
    }

    @Test
    fun onFailure_connErrorIsolatesBucketAfterThreeConsecutiveFailures() {
        val s = SurgeScheduler()
        val k = key("k1")
        val now = 100_000L
        s.onFailure(k, model, 0, "conn_error", 0.1, now = now)
        s.onFailure(k, model, 0, "conn_error", 0.1, now = now)
        assertTrue(s.bucket(BucketKey("p1", "k1", model)).isolationUntil == 0L)
        s.onFailure(k, model, 0, "conn_error", 0.1, now = now)
        val b = s.bucket(BucketKey("p1", "k1", model))
        assertEquals(now + 600_000L, b.isolationUntil)
        assertTrue(b.isIsolated(now + 1_000L))
        assertFalse(b.isIsolated(now + 600_001L))
        assertEquals(1, s.stats.totalIsolationsTriggered)
    }

    @Test
    fun fiveXxMultiplier_degradesAndRecovers() {
        val s = SurgeScheduler()
        val b = s.bucket(BucketKey("p1", "k1", model))
        val now = 1_000_000L
        assertEquals(1.0, s.get5xxMultiplier(b, now))
        b.consecutive5xx = 1; b.first5xxTime = now
        assertEquals(0.8, s.get5xxMultiplier(b, now))
        b.consecutive5xx = 2
        assertEquals(0.5, s.get5xxMultiplier(b, now))
        b.consecutive5xx = 3
        assertEquals(0.2, s.get5xxMultiplier(b, now))
        b.consecutive5xx = 4
        assertEquals(0.0, s.get5xxMultiplier(b, now))
        // 超过 1200s 恢复 0.8 并重置连续计数
        val later = now + 1_200_001L
        assertEquals(0.8, s.get5xxMultiplier(b, later))
        assertEquals(0, b.consecutive5xx)
        assertNull(b.first5xxTime)
    }

    @Test
    fun softBusy_marksOnlyAtThresholdAndRecoversBySlidingWindow() {
        val s = SurgeScheduler()
        val b = s.bucket(BucketKey("p1", "k1", model))
        val now = 5_000_000L
        b.dynamicThreshold = 10
        repeat(9) { b.timestamps.addLast(now - it * 100L) }
        assertFalse(s.checkAndMarkSoftBusy(BucketKey("p1", "k1", model), now))
        b.timestamps.addLast(now)
        assertTrue(s.checkAndMarkSoftBusy(BucketKey("p1", "k1", model), now))
        assertTrue(s.bucket(BucketKey("p1", "k1", model)).getRpm(now) == 10)
        // 61 秒后窗口滑空，软忙解除
        assertFalse(s.isSoftBusy(BucketKey("p1", "k1", model), now + 61_000L))
    }

    @Test
    fun warmup_penalizesUntestedKeysAndRecoversWithSuccesses() {
        val s = SurgeScheduler()
        val b = s.bucket(BucketKey("p1", "k1", model))
        val now = 10_000L
        // 未失败过：不罚
        assertEquals(1.0, s.getWarmupMultiplier(b))
        // 失败后预热进度归零
        s.recordResponse("p1", "k1", model, success = false, rtSeconds = 1.0, statusCode = 500, failureType = "5xx", now = now)
        assertEquals(0, b.warmupProgress)
        assertEquals(0.3, s.getWarmupMultiplier(b))
        repeat(10) {
            s.recordResponse("p1", "k1", model, success = true, rtSeconds = 0.5, statusCode = 200, now = now + it)
        }
        assertEquals(0.6, s.getWarmupMultiplier(b))
        repeat(10) {
            s.recordResponse("p1", "k1", model, success = true, rtSeconds = 0.5, statusCode = 200, now = now + it)
        }
        assertEquals(0.9, s.getWarmupMultiplier(b))
        repeat(10) {
            s.recordResponse("p1", "k1", model, success = true, rtSeconds = 0.5, statusCode = 200, now = now + it)
        }
        assertEquals(1.0, s.getWarmupMultiplier(b))
    }

    @Test
    fun autoDeactivation_afterFiveAuthFailures() {
        val s = SurgeScheduler()
        val k = key("k1")
        val now = 50_000L
        repeat(5) {
            s.onFailure(k, model, 403, "403", 0.2, now = now)
        }
        assertNotNull(s.autoDeactivatedReason("k1"))
        val picked = s.selectKey(model, listOf(k), now = now)
        assertNull(picked)
        s.activateKey("k1")
        assertNull(s.autoDeactivatedReason("k1"))
        assertNotNull(s.selectKey(model, listOf(k), now = now))
    }

    @Test
    fun modelTypeFiltersKeysAndFallsBackToChat() {
        val s = SurgeScheduler()
        val imageKey = key("img", type = "image")
        val chatKey = key("chat", type = "chat")
        val imageModel = "black-forest-labs/flux-dev"
        assertEquals("img", s.selectKey(imageModel, listOf(imageKey), reserve = false, now = 1_000L)?.keyId)
        // 图像模型没有 image 类型 key 时回退到 chat 类型
        assertEquals("chat", s.selectKey(imageModel, listOf(chatKey), reserve = false, now = 1_000L)?.keyId)
        // 非 chat 的 key 不服务 chat 模型
        assertNull(s.selectKey("deepseek-v3", listOf(imageKey), reserve = false, now = 1_000L))
    }

    @Test
    fun unfreezeBucket_clearsCooldownAndIsolation() {
        val s = SurgeScheduler()
        val k = key("k1")
        val now = 10_000L
        s.triggerHardCooldown("p1", "k1", model, "429", now = now)
        s.triggerIsolation("p1", "k1", model, "conn_error", now = now)
        s.unfreezeBucket("p1", "k1", model)
        val b = s.bucket(BucketKey("p1", "k1", model))
        assertFalse(b.isCooledDown(now + 10))
        assertFalse(b.isIsolated(now + 10))
        assertNotNull(s.selectKey(model, listOf(k), now = now + 10))
    }

    @Test
    fun snapshotAndOverview_reflectState() {
        val s = SurgeScheduler()
        val k = key("k1")
        val now = 100_000L
        s.recordResponse("p1", "k1", model, success = true, rtSeconds = 1.2, statusCode = 200, now = now)
        val snapshots = s.snapshotBuckets(listOf(k), now)
        assertEquals(1, snapshots.size)
        assertEquals("k1", snapshots.first().keyLabel)
        assertEquals(100.0, snapshots.first().successRate)
        val overview = s.overview(listOf(k), now)
        assertEquals(1, overview.totalRequests)
        assertEquals(1, overview.totalSuccess)
        assertEquals(16, overview.algorithms.size)
        assertTrue(overview.algorithms.first().name.contains("RPM"))
    }

    @Test
    fun allCoolingNeverShortCircuitsRetryAfterOrIsolation() {
        val s = SurgeScheduler()
        val k = key("k")
        val now = 2_000_000L
        val b = s.bucket(BucketKey("p1", "k", model))
        s.onFailure(k, model, 429, "429", 0.1, 90, now)
        assertNull(s.selectKey(model, listOf(k), now = now + 1))
        assertNull(s.selectKey(model, listOf(k), now = now + 89_999))
        assertEquals(now + 90_000, b.cooldownUntil)
        assertEquals(k, s.selectKey(model, listOf(k), reserve = false, now = now + 90_000))
        b.isolationUntil = now + 300_000
        b.cooldownUntil = now + 120_000
        assertNull(s.selectKey(model, listOf(k), now = now + 110_000))
        assertNull(s.selectKey(model, listOf(k), now = now + 120_000))
        assertEquals(k, s.selectKey(model, listOf(k), reserve = false, now = now + 300_000))
    }

    @Test
    fun aLaterShortFailureAndExpiringHealCannotEraseLongerCooldown() {
        val s = SurgeScheduler()
        val k = key("k")
        val b = s.bucket(BucketKey("p1", "k", model))
        val now = 2_000_000L
        s.onFailure(k, model, 429, "429", 0.2, 600, now)
        s.onFailure(k, model, 502, "5xx", 0.1, 15, now + 1000)
        assertEquals(now + 600_000, b.cooldownUntil)
        b.healAction = "light"
        b.healUntil = now + 20_000
        s.runSelfHeal(listOf(k), now + 30_000)
        assertNull(b.healAction)
        assertEquals(now + 600_000, b.cooldownUntil)
    }

    @Test
    fun onlyFreshFailuresCanRelockARecoveredBucketAndHeavyBeatsLight() {
        val s = SurgeScheduler()
        val now = 3_000_000L
        val k = key("k")
        val b = s.bucket(BucketKey("p1", "k", model))
        s.recordResponse("p1", "k", model, false, 10.0, 503, "5xx", now = now)
        b.healthScore = 12.0
        repeat(5) { b.healthHistory.addLast(12.0) }
        s.runSelfHeal(listOf(k), now)
        assertEquals("heavy", b.healAction)
        assertNull(s.selectKey(model, listOf(k), now = now + 1))
        s.runSelfHeal(listOf(k), now + 1_800_000)
        assertNull(b.healAction)
        s.runSelfHeal(listOf(k), now + 1_860_000)
        assertNull(b.healAction)
        assertNotNull(s.selectKey(model, listOf(k), now = now + 1_860_001))
    }

    @Test
    fun healthySmallPoolCanExitDegradedModeAndUseCustomThresholdImmediately() {
        val s = SurgeScheduler()
        val keys = listOf(key("a", weight = 3f, threshold = 2), key("b"))
        val now = 2_000_000L
        val first = s.selectKey(model, keys, reserve = false, now = now)!!
        val b = s.bucket(BucketKey("p1", first.keyId, model))
        assertEquals(2, b.dynamicThreshold)
        repeat(2) { s.recordResponse("p1", "a", model, true, 0.1, 200, now = now + it) }
        assertEquals("b", s.selectKey(model, keys, reserve = false, now = now + 2)?.keyId)
        s.runSelfHeal(keys, now + 60_000)
        assertFalse(s.stats.degradedMode)
        s.triggerHardCooldown("p1", "b", model, "429", now = now + 60_001)
        s.runSelfHeal(keys, now + 120_000)
        assertTrue(s.stats.degradedMode)
        s.runSelfHeal(keys, now + 181_000)
        assertFalse(s.stats.degradedMode)
        assertEquals("a", s.selectKey(model, keys, reserve = false, now = now + 181_010)?.keyId)
    }

    @Test
    fun noCandidateWithZeroWeightFromRepeatedServerFaultsCanBypassTheBreaker() {
        val s = SurgeScheduler()
        val k = key("k")
        val now = 2_000_000L
        repeat(4) { s.recordResponse("p1", "k", model, false, 1.0, 503, "5xx", now = now + it) }
        assertNull(s.selectKey(model, listOf(k), now = now + 100))
        assertNull(s.selectKey(model, listOf(k), now = now + 610_000))
        assertNotNull(s.selectKey(model, listOf(k), now = now + 1_200_005))
    }

    @Test
    fun requestErrorsDoNotColdStartAHealthyKey() {
        val s = SurgeScheduler()
        val k = key("k")
        for (status in listOf(400, 413, 422)) {
            val seconds = s.onFailure(k, model, status, "400", 0.1, now = 2_000_000)
            assertEquals(0, seconds)
        }
        val b = s.bucket(BucketKey("p1", "k", model))
        assertEquals(0, b.totalFailures)
        assertEquals(1.0, s.getWarmupMultiplier(b))
        assertEquals(0, s.stats.totalCooldownsTriggered)
    }

    @Test
    fun p95AndConfigurableWarmupUseTheActualSampleAndTarget() {
        val s = SurgeScheduler()
        val b = s.bucket(BucketKey("p1", "k", model))
        for (i in 1..20) b.responseTimes.addLast(i.toDouble())
        assertEquals(19.0, b.getP95Rt())
        s.tuning.warmupTarget = 6
        b.totalFailures = 1
        b.warmupProgress = 2
        assertEquals(0.6, s.getWarmupMultiplier(b))
        b.warmupProgress = 6
        assertEquals(1.0, s.getWarmupMultiplier(b))
    }

    @Test
    fun sameKeyIdInDifferentProvidersDoesNotShareFaultsOrPressure() {
        val s = SurgeScheduler()
        val a = key("same", threshold = 2)
        val b = a.copy(providerId = "p2", switchThreshold = 12)
        val now = 2_000_000L
        repeat(5) { s.onFailure(a, model, 401, "401", 0.1, now = now + it) }
        assertEquals(b, s.selectKey(model, listOf(a, b), reserve = false, now = now + 10))
        val snapshots = s.snapshotBuckets(listOf(a, b), now + 11).associateBy { it.providerId }
        assertTrue(snapshots.getValue("p1").autoDeactivated)
        assertFalse(snapshots.getValue("p2").autoDeactivated)
        assertEquals(1, s.overview(listOf(a, b), now + 11).healthyKeys)
        s.updateAdaptiveThresholds(listOf(b), now + 35_000)
        assertEquals(2, s.bucket(BucketKey("p1", "same", model)).dynamicThreshold)
    }

    @Test
    fun higherThresholdsStillMeasureWholeMinuteAndReleasePressure() {
        val s = SurgeScheduler()
        val k = key("k", threshold = 150)
        val now = 2_000_000L
        val bk = BucketKey("p1", "k", model)
        s.selectKey(model, listOf(k), reserve = false, now = now)
        repeat(150) { s.recordResponse("p1", "k", model, true, 0.1, 200, now = now + it) }
        assertEquals(150, s.bucket(bk).getRpm(now + 150))
        assertTrue(s.checkAndMarkSoftBusy(bk, now + 150))
        s.updateLoadPrediction(now + 150)
        assertTrue(s.isPredictedBusy(bk))
        assertFalse(s.isSoftBusy(bk, now + 60_149))
        s.updateLoadPrediction(now + 60_149)
        assertFalse(s.isPredictedBusy(bk))
        assertEquals(0, s.bucket(bk).getRpm(now + 60_149))
    }

    @Test
    fun staleInflightReleasesBothCountersAndResetClearsDiagnostics() {
        val s = SurgeScheduler()
        val k = key("k")
        val now = 2_000_000L
        s.selectKey(model, listOf(k), now = now)
        s.recordBucketInflightStart("p1", "k", model)
        s.runSelfHeal(listOf(k), now + s.tuning.inflightTimeoutMs + 1)
        assertEquals(0, s.snapshotBuckets(listOf(k), now).single().inflight)
        s.onFailure(k, model, 503, "5xx", 0.1, now = now)
        s.resetAllState()
        val overview = s.overview(listOf(k), now)
        assertEquals(0, overview.totalSelectCalls)
        assertEquals(0, overview.totalRequests)
        assertEquals(0, overview.activeBuckets)
        assertFalse(overview.degradedMode)
    }

    @Test
    fun weightedFairnessLetsRecoveredKeysWarmUpAndRespectsP90() {
        val s = SurgeScheduler()
        val keys = listOf(key("a", weight = 2f), key("b"))
        val now = 2_000_000L
        for (i in 1..10) s.recordTtfb("p1", "a", model, i.toDouble())
        assertEquals(9.0, s.modelTtfbP90(model))
        s.recordResponse("p1", "b", model, false, 1.0, 502, "5xx", now = now)
        val picks = (1..24).map { i ->
            val k = s.selectKey(model, keys, reserve = false, now = now + i)!!
            s.recordResponse("p1", k.keyId, model, true, 0.8, 200, now = now + i)
            k.keyId
        }
        assertTrue(picks.count { it == "a" } > picks.count { it == "b" })
        assertTrue(picks.contains("b"))
        assertTrue(s.bucket(BucketKey("p1", "b", model)).warmupProgress > 0)
        s.recordTtfb("p1", "a", model, 11.0)
        assertEquals(10.0, s.modelTtfbP90(model))
    }

    @Test
    fun positiveCandidatesCanRecoverInLargePoolsWithoutReleasingHardFailures() {
        val s = SurgeScheduler()
        val keys = (1..8).map { key("k$it", weight = 0.1f) }
        val now = 2_000_000L
        s.onFailure(keys[0], model, 429, "429", 0.1, now = now)
        s.onFailure(keys[1], model, 503, "5xx", 0.1, now = now)
        val selected = s.selectKey(model, keys, reserve = false, now = now + 10)
        assertTrue(selected in keys.drop(2))
        val alg = s.overview(keys, now + 10).algorithms.associateBy { it.index }
        assertTrue(alg.getValue(7).metric.contains("429 1"))
        assertTrue(alg.getValue(7).metric.contains("5xx 1"))
        assertTrue(alg.getValue(11).metric.contains("0.20"))
    }

    @Test
    fun mixedFailuresDoNotAccumulateAsConsecutiveErrors() {
        val s = SurgeScheduler()
        val k = key("same")
        val now = 2_000_000L
        repeat(4) {
            s.onFailure(k, model, 503, "5xx", 0.1, now = now + 2 * it)
            s.onFailure(k, model, 0, "conn_error", 0.1, now = now + 2 * it + 1)
        }
        val b = s.bucket(BucketKey("p1", "same", model))
        assertEquals(0, b.consecutive5xx)
        assertEquals(1, b.consecutiveConnFail)
        assertEquals(0, s.stats.totalIsolationsTriggered)
        assertEquals(4, b.total5xx)
    }

    @Test
    fun expiredBusyAndHealingFlagsDoNotStayInTheIdleSnapshot() {
        val s = SurgeScheduler()
        val bk = BucketKey("p1", "k1", model)
        val b = s.bucket(bk)
        val now = 1_000_000L
        b.healAction = "light"
        b.healUntil = now + 30_000L
        b.dynamicThreshold = 8
        repeat(b.dynamicThreshold) {
            b.timestamps.addLast(now)
            b.rpmTrend.addLast(now)
        }
        s.updateLoadPrediction(now)
        assertTrue(s.checkAndMarkSoftBusy(bk, now))
        val list = listOf(key("k1"))
        assertEquals("light", s.snapshotBuckets(list, now).single().healAction)
        assertTrue(s.snapshotBuckets(list, now).single().softBusy)
        val idle = s.snapshotBuckets(list, now + 61_000L).single()
        assertNull(idle.healAction)
        assertFalse(idle.softBusy)
        assertFalse(idle.predictedBusy)
    }

    @Test
    fun simultaneousDispatchAndAutomationLogsStayBounded() {
        val s = SurgeScheduler()
        val ready = java.util.concurrent.CountDownLatch(1)
        val jobs = (0 until 6).map { worker ->
            java.util.concurrent.FutureTask {
                ready.await()
                repeat(600) {
                    s.addLog(it.toLong(), "INFO", model, worker.toString(), "test")
                    if (it % 10 == 0) assertTrue(s.recentLogs(200).size <= 200)
                }
            }.also { Thread(it).start() }
        }
        ready.countDown()
        jobs.forEach { it.get(10, java.util.concurrent.TimeUnit.SECONDS) }
        assertEquals(200, s.recentLogs(500).size)
    }
}
