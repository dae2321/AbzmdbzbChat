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
}