package com.abzmdbzb.chat.core.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class UpstreamBackupTest {
    private fun p(
        id: String,
        name: String,
        url: String = "https://api.example.com/v1",
        protocol: ProtocolType = ProtocolType.OPENAI,
        keys: List<KeyConfig> = listOf(KeyConfig(id = "key_$id", apiKey = "sk-$id")),
        models: List<String> = listOf("model-a"),
        enabled: Boolean = true,
    ) = ProviderConfig(
        id = id,
        name = name,
        protocol = protocol,
        baseUrl = url,
        keys = keys,
        models = models,
        enabled = enabled,
    )

    @Test
    fun roundTripPreservesProvidersKeysModelsAndIgnoresLocalSettings() {
        val original = GatewayConfig(
            providers = listOf(
                p(
                    "prov_1", "NVIDIA", url = "https://integrate.api.nvidia.com/v1",
                    keys = listOf(
                        KeyConfig(id = "key_1", label = "主", apiKey = "sk-a", weight = 2f, switchThreshold = 30),
                        KeyConfig(id = "key_2", label = "备", apiKey = "sk-b", enabled = false),
                    ),
                    models = listOf("deepseek-ai/deepseek-r1", "meta/llama-3.1-70b"),
                )
            ),
            settings = AppSettings(themeMode = "dark", maxRetries = 3, systemPrompt = "hi"),
            defaultModel = "deepseek-ai/deepseek-r1",
        )
        val text = UpstreamBackupCodec.encode(original, 1700000000000L)
        assertTrue(text.contains("\"schema\": \"${UPSTREAM_BACKUP_SCHEMA}\""))
        assertTrue(text.contains("\"version\": $UPSTREAM_BACKUP_VERSION"))

        val backup = UpstreamBackupCodec.decode(text).getOrThrow()
        assertEquals("deepseek-ai/deepseek-r1", backup.defaultModel)
        assertEquals(1, backup.providers.size)
        assertEquals(original.providers, backup.providers)

        val target = GatewayConfig(settings = AppSettings(themeMode = "light"))
        val result = UpstreamBackupCodec.apply(target, backup, UpstreamImportMode.REPLACE)
        assertEquals(original.providers, result.config.providers)
        assertEquals("deepseek-ai/deepseek-r1", result.config.defaultModel)
        // 上游备份不覆盖本地设置
        assertEquals("light", result.config.settings.themeMode)
        assertEquals(1, result.summary.total)
        assertEquals(2, result.summary.keyCount)
        assertEquals(2, result.summary.modelCount)
    }

    @Test
    fun decodeAcceptsGatewayConfigSingleProviderAndArray() {
        val gatewayJson = """
            {"providers":[{"name":"A","baseUrl":"https://a.com/v1","keys":[{"apiKey":"k-a"}],"models":["m-a"]}],"defaultModel":"m-a"}
        """.trimIndent()
        val fromGateway = UpstreamBackupCodec.decode(gatewayJson).getOrThrow()
        assertEquals(1, fromGateway.providers.size)
        assertEquals("A", fromGateway.providers[0].name)
        assertEquals("k-a", fromGateway.providers[0].keys[0].apiKey)
        assertEquals("m-a", fromGateway.defaultModel)
        assertTrue(fromGateway.providers[0].id.isNotBlank())

        val single = UpstreamBackupCodec.decode("""{"name":"B","baseUrl":"https://b.com/v1"}""").getOrThrow()
        assertEquals(1, single.providers.size)
        assertEquals("B", single.providers[0].name)

        val array = UpstreamBackupCodec.decode("""[{"name":"C","baseUrl":"https://c.com/v1"}]""").getOrThrow()
        assertEquals(1, array.providers.size)
        assertEquals("C", array.providers[0].name)
    }

    @Test
    fun decodeRejectsInvalidInputsWithReadableMessages() {
        assertTrue(UpstreamBackupCodec.decode("   ").exceptionOrNull()?.message?.contains("内容为空") == true)
        assertTrue(UpstreamBackupCodec.decode("not json").exceptionOrNull()?.message?.contains("不是有效的 JSON") == true)
        assertTrue(UpstreamBackupCodec.decode("""{"foo":1}""").isFailure)
        assertTrue(UpstreamBackupCodec.decode("""{"providers":"oops"}""").isFailure)
        assertTrue(UpstreamBackupCodec.decode("""{"schema":"other.schema","providers":[{"name":"x","baseUrl":"https://x.com"}]}""").isFailure)
        val future = UpstreamBackupCodec.decode(
            """{"schema":"$UPSTREAM_BACKUP_SCHEMA","version":99,"providers":[{"name":"x","baseUrl":"https://x.com"}]}"""
        )
        assertTrue(future.exceptionOrNull()?.message?.contains("高于当前支持") == true)
        assertTrue(UpstreamBackupCodec.decode("""{"providers":[]}""").exceptionOrNull()?.message?.contains("没有上游渠道") == true)
        assertTrue(UpstreamBackupCodec.decode("""{"providers":[{"name":"x"}]}""").isFailure)
        assertTrue(UpstreamBackupCodec.decode("""{"providers":[{"name":"x","baseUrl":"ftp://x.com"}]}""").isFailure)
    }

    @Test
    fun mergeUpdatesByIdCombinesSameEndpointAndAppendsNew() {
        val existing = GatewayConfig(
            providers = listOf(
                p("prov_1", "NVIDIA", url = "https://a.com/v1", keys = listOf(KeyConfig(id = "k1", apiKey = "key-1")), models = listOf("m1")),
                p("prov_keep", "OpenAI 兼容", url = "https://shared.com/v1", keys = listOf(KeyConfig(id = "k2", apiKey = "key-2")), models = listOf("m2"), enabled = false),
            ),
            defaultModel = "m1",
        )
        val backup = UpstreamBackup(
            defaultModel = "m3",
            providers = listOf(
                p("prov_1", "NVIDIA 改名", url = "https://a.com/v1", keys = listOf(KeyConfig(id = "k9", apiKey = "key-9")), models = listOf("m9")),
                p("prov_newid", "同一上游备份", url = "https://shared.com/v1/", keys = listOf(KeyConfig(id = "k3", apiKey = "key-3"), KeyConfig(id = "k4", apiKey = "key-2")), models = listOf("m2", "m3")),
                p("prov_3", "新增渠道", url = "https://c.com/v1", keys = listOf(KeyConfig(id = "k5", apiKey = "key-5")), models = listOf("m5")),
            ),
        )
        val result = UpstreamBackupCodec.apply(existing, backup, UpstreamImportMode.MERGE)
        val providers = result.config.providers
        assertEquals(3, providers.size)

        // 同 ID：整条替换
        assertEquals("NVIDIA 改名", providers[0].name)
        assertEquals(listOf("key-9"), providers[0].keys.map { it.apiKey })

        // 同协议 + Base URL：合并密钥与模型，保留原 ID / 名称 / 启停状态
        val merged = providers[1]
        assertEquals("prov_keep", merged.id)
        assertEquals("OpenAI 兼容", merged.name)
        assertEquals(false, merged.enabled)
        assertEquals(listOf("key-2", "key-3"), merged.keys.map { it.apiKey })
        assertEquals(listOf("m2", "m3"), merged.models)

        // 新渠道追加
        assertEquals("prov_3", providers[2].id)
        assertEquals(1, result.summary.added)
        assertEquals(2, result.summary.updated)
        assertEquals(3, result.summary.total)
        // 原默认模型 m1 随旧渠道被同 ID 替换后已不存在，改用备份默认模型 m3
        assertEquals("m3", result.config.defaultModel)
    }

    @Test
    fun defaultModelFallsBackWhenCurrentIsGone() {
        val existing = GatewayConfig(providers = listOf(p("same", "旧", models = listOf("old-model"))), defaultModel = "old-model")
        val backup = UpstreamBackup(
            defaultModel = "backup-model",
            providers = listOf(p("same", "新", url = "https://new.com/v1", models = listOf("backup-model", "other-model"))),
        )
        val merged = UpstreamBackupCodec.apply(existing, backup, UpstreamImportMode.MERGE)
        assertEquals("backup-model", merged.config.defaultModel)

        val backupNoDefault = backup.copy(defaultModel = "")
        val merged2 = UpstreamBackupCodec.apply(existing, backupNoDefault, UpstreamImportMode.MERGE)
        assertEquals("backup-model", merged2.config.defaultModel)
    }

    @Test
    fun replaceSwapsProvidersAndPrefersBackupDefaultModel() {
        val existing = GatewayConfig(providers = listOf(p("old", "旧")), defaultModel = "model-a")
        val backup = UpstreamBackup(
            defaultModel = "new-default",
            providers = listOf(p("new", "新", url = "https://new.com/v1", models = listOf("new-default", "model-a"))),
        )
        val result = UpstreamBackupCodec.apply(existing, backup, UpstreamImportMode.REPLACE)
        assertEquals(listOf("new"), result.config.providers.map { it.id })
        assertEquals("new-default", result.config.defaultModel)
        assertEquals(1, result.summary.added)
        assertEquals(0, result.summary.updated)
    }

    @Test
    fun normalizeFixesIdsDropsBlankKeysAndCleansFields() {
        val backup = UpstreamBackup(
            providers = listOf(
                ProviderConfig(
                    id = "dup",
                    name = "  渠道一  ",
                    protocol = ProtocolType.OPENAI,
                    baseUrl = "  https://api.example.com/v1/  ",
                    keys = listOf(
                        KeyConfig(id = "same", apiKey = "  sk-1  "),
                        KeyConfig(id = "same", apiKey = "sk-2"),
                        KeyConfig(id = "", apiKey = "   "),
                        KeyConfig(id = "same", apiKey = "sk-3", weight = 0f, switchThreshold = -5),
                    ),
                    models = listOf(" m1 ", "m1", "", "m2"),
                    anthropicVersion = "  ",
                ),
                ProviderConfig(
                    id = "dup",
                    name = " ",
                    baseUrl = "https://second.example.com/v1",
                    keys = listOf(KeyConfig(id = "same", apiKey = "sk-4")),
                ),
            ),
        )
        val result = UpstreamBackupCodec.apply(GatewayConfig(), backup, UpstreamImportMode.REPLACE).config.providers
        assertEquals(2, result.size)

        val first = result[0]
        assertEquals("dup", first.id)
        assertEquals("渠道一", first.name)
        assertEquals("https://api.example.com/v1", first.baseUrl)
        assertEquals(listOf("sk-1", "sk-2", "sk-3"), first.keys.map { it.apiKey })
        assertEquals(3, first.keys.map { it.id }.distinct().size)
        assertEquals(1.0f, first.keys[2].weight)
        assertEquals(0, first.keys[2].switchThreshold)
        assertEquals(listOf("m1", "m2"), first.models)
        assertEquals("2023-06-01", first.anthropicVersion)

        val second = result[1]
        assertNotEquals("dup", second.id)
        assertTrue(second.id.startsWith("prov_"))
        assertEquals("未命名渠道", second.name)
    }
}