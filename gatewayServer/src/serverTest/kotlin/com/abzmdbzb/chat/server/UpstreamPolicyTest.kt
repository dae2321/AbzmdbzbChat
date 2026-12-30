package com.abzmdbzb.chat.server

import com.abzmdbzb.chat.core.model.GatewayConfig
import com.abzmdbzb.chat.core.model.KeyConfig
import com.abzmdbzb.chat.core.model.ProviderConfig
import com.abzmdbzb.chat.core.model.ProtocolType
import com.abzmdbzb.chat.core.protocol.exhaustedQuota
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UpstreamPolicyTest {
    @Test
    fun recognizesDailyCostQuotaButNotPerMinuteRateLimit() {
        assertTrue(exhaustedQuota("""{"error":{"message":"Daily cost limit reached for this account"}}"""))
        assertTrue(exhaustedQuota("""daily limit exceeded"""))
        assertFalse(exhaustedQuota("""Rate limit exceeded: maximum 4 requests per minute"""))
    }

    @Test
    fun serverControllerAppliesPerProviderFreeTierRpmLimits() {
        val dir = Files.createTempDirectory("upstream-policy-test").toFile()
        val server = ServerController(dir.absolutePath, autoStart = false)
        try {
            server.updateConfig(
                GatewayConfig(
                    providers = listOf(
                        ProviderConfig(
                            id = "legacy-nvidia", name = "NVIDIA NIM", protocol = ProtocolType.OPENAI,
                            baseUrl = "https://integrate.api.nvidia.com/v1",
                            keys = listOf(
                                KeyConfig(id = "n1", apiKey = "k1", switchThreshold = 50),
                                KeyConfig(id = "n2", apiKey = "k2", switchThreshold = 0),
                            ),
                            models = listOf("z-ai/glm-5.3-flash"),
                        ),
                        ProviderConfig(
                            id = "legacy-agnes", name = "Agnes AI", protocol = ProtocolType.OPENAI,
                            baseUrl = "https://apihub.agnes-ai.com/v1",
                            keys = listOf(KeyConfig(id = "a1", apiKey = "k3", switchThreshold = 8)),
                            models = listOf("agnes-3.0-flash"),
                        ),
                        ProviderConfig(
                            id = "legacy-amd", name = "AMD Radeon", protocol = ProtocolType.OPENAI,
                            baseUrl = "https://developer.amd.com.cn/radeon/api/v1",
                            keys = listOf(KeyConfig(id = "d1", apiKey = "k4", switchThreshold = 18)),
                            models = listOf("amd/Qwen4-35B-A3B"),
                        ),
                    ),
                ),
            )
            val scheduler = server.engine.scheduler
            assertEquals(40, scheduler.effectiveThreshold("legacy-nvidia", "n1", 50))
            assertEquals(38, scheduler.effectiveThreshold("legacy-nvidia", "n2", 0))
            assertEquals(8, scheduler.effectiveThreshold("legacy-agnes", "a1", 8))
            assertEquals(4, scheduler.effectiveThreshold("legacy-amd", "d1", 18))
        } finally {
            dir.deleteRecursively()
        }
    }
}