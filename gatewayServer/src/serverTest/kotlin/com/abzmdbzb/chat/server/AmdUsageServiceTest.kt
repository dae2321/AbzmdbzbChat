package com.abzmdbzb.chat.server

import com.abzmdbzb.chat.core.model.GatewayConfig
import com.abzmdbzb.chat.core.model.KeyConfig
import com.abzmdbzb.chat.core.model.ProviderConfig
import com.abzmdbzb.chat.core.model.ProtocolType
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AmdUsageServiceTest {
    @Test
    fun aggregatesAllKeyDailyBalanceAndEarliestReset(): Unit = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/usage") { ex ->
            val auth = ex.requestHeaders.getFirst("Authorization").orEmpty()
            val body = when {
                auth.endsWith("aaaaaaaaaaaaaaaaaaaa") -> """{"rpm_limit":4,"daily_cost_limit_usd":1,"daily_cost_used_usd":0.2,"daily_cost_remaining_usd":0.8,
                    "daily_reset_at":"2026-12-28T16:00:00.000Z","daily_reset_epoch":1798473600,"daily_reset_timezone":"Asia/Shanghai",
                    "today":{"requests":5,"cost":0.2},"tf_credits_tier":"base","tf_credits_paid_today":false}"""
                auth.endsWith("bbbbbbbbbbbbbbbbbbbb") -> """{"rpm_limit":4,"daily_cost_limit_usd":1,"daily_cost_used_usd":1.0,"daily_cost_remaining_usd":0.0,
                    "daily_reset_at":"2026-12-28T16:00:00.000Z","daily_reset_epoch":1798473600,"daily_reset_timezone":"Asia/Shanghai",
                    "today":{"requests":12,"cost":1.0},"tf_credits_tier":"base","tf_credits_paid_today":false}"""
                else -> "{}"
            }
            val bytes = body.toByteArray()
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
        val dir = Files.createTempDirectory("amd-usage-test").toFile()
        try {
            val provider = ProviderConfig(
                id = "legacy-amd", name = "AMD Radeon", protocol = ProtocolType.OPENAI,
                baseUrl = "http://127.0.0.1:${server.address.port}/v1",
                keys = listOf(
                    KeyConfig(id = "k1", label = "AMD-1", apiKey = "rc-aaaaaaaaaaaaaaaaaaaa"),
                    KeyConfig(id = "k2", label = "AMD-2", apiKey = "rc-bbbbbbbbbbbbbbbbbbbb"),
                ),
                models = listOf("amd/MiniCPM5-2B"),
            )
            val svc = AmdUsageService(dir.absolutePath, configProvider = { GatewayConfig(providers = listOf(provider)) })
            val s = svc.refreshInternal()
            assertTrue(s.enabled, "enabled=false error=${s.error} keys=${s.keys}")
            assertEquals(2, s.keyCount)
            assertEquals(2, s.okCount)
            assertEquals(2.0, s.totalDailyLimitUsd, 1e-6)
            assertEquals(1.2, s.totalDailyUsedUsd, 1e-6)
            assertEquals(0.8, s.totalDailyRemainingUsd, 1e-6)
            assertEquals(1, s.exhaustedCount)
            assertEquals("2026-12-28T16:00:00.000Z", s.nextResetAt)
            assertEquals(1798473600L, s.nextResetEpoch)
            assertEquals("Asia/Shanghai", s.resetTimezone)
            assertEquals("k1", s.keys[0].keyId)
            assertTrue(s.keys[0].maskedKey.contains("••••"))
            assertTrue(!s.keys[0].maskedKey.contains("key-a"))
            // 调度器读取逐 Key 的 rpm_limit（AMD 当前基础档为 4 RPM）
            assertEquals(4, svc.rpmLimitFor("legacy-amd", "k1"))
            assertNull(svc.rpmLimitFor("other-provider", "k1"))
            // 每日额度用尽的 Key 阻塞到重置时间，重置后自动恢复
            assertEquals(1798473600000L, svc.blockedUntilFor("legacy-amd", "k2", now = 1_000_000L))
            assertEquals(0L, svc.blockedUntilFor("legacy-amd", "k1", now = 1_000_000L))
            assertEquals(0L, svc.blockedUntilFor("legacy-amd", "k2", now = 1798473600000L))
            // 汇总转换成远程 DTO 结构一致
            val remote = s.toRemoteAmdUsage()
            assertEquals(0.8, remote.totalDailyRemainingUsd, 1e-6)
            assertEquals(2, remote.keys.size)
        } finally {
            server.stop(0)
            dir.deleteRecursively()
        }
    }

    @Test
    fun failedKeyIsReportedWithoutDroppingOtherKeys(): Unit = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/usage") { ex ->
            val auth = ex.requestHeaders.getFirst("Authorization").orEmpty()
            if (auth.endsWith("good")) {
                val b = """{"rpm_limit":4,"daily_cost_limit_usd":1,"daily_cost_used_usd":0.1,"daily_cost_remaining_usd":0.9,
                    "daily_reset_at":"2026-12-29T16:00:00.000Z","daily_reset_epoch":1798560000,"daily_reset_timezone":"Asia/Shanghai","today":{"requests":1,"cost":0.1}}""".toByteArray()
                ex.sendResponseHeaders(200, b.size.toLong()); ex.responseBody.use { it.write(b) }
            } else {
                val b = """{"detail":"unauthorized"}""".toByteArray()
                ex.sendResponseHeaders(401, b.size.toLong()); ex.responseBody.use { it.write(b) }
            }
        }
        server.start()
        val dir = Files.createTempDirectory("amd-usage-fail").toFile()
        try {
            val provider = ProviderConfig(
                id = "legacy-amd", name = "AMD Radeon", protocol = ProtocolType.OPENAI,
                baseUrl = "http://127.0.0.1:${server.address.port}/v1",
                keys = listOf(KeyConfig(id = "k1", apiKey = "good"), KeyConfig(id = "k2", apiKey = "bad")),
                models = listOf("amd/MiniCPM5-2B"),
            )
            val svc = AmdUsageService(dir.absolutePath, configProvider = { GatewayConfig(providers = listOf(provider)) })
            val s = svc.refreshInternal()
            assertEquals(1, s.okCount)
            assertEquals(1, s.failedCount)
            assertEquals(0.9, s.totalDailyRemainingUsd, 1e-6)
            assertTrue(s.error.contains("HTTP 401"))
            assertEquals("2026-12-29T16:00:00.000Z", s.nextResetAt)
        } finally {
            server.stop(0)
            dir.deleteRecursively()
        }
    }
}
