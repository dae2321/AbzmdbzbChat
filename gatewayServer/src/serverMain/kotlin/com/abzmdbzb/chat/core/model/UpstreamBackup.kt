package com.abzmdbzb.chat.core.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.intOrNull

const val UPSTREAM_BACKUP_SCHEMA = "abzmdbzb.upstream.backup"
const val UPSTREAM_BACKUP_VERSION = 1

/** 上游（渠道 + 密钥池 + 模型列表）备份文件结构，不包含主题、会话等本地设置。 */
@Serializable
data class UpstreamBackup(
    val schema: String = UPSTREAM_BACKUP_SCHEMA,
    val version: Int = UPSTREAM_BACKUP_VERSION,
    val exportedAt: Long = 0L,
    val defaultModel: String = "",
    val providers: List<ProviderConfig> = emptyList(),
)

enum class UpstreamImportMode(val label: String) {
    MERGE("合并导入"),
    REPLACE("覆盖导入"),
}

data class UpstreamImportSummary(
    val total: Int,
    val added: Int,
    val updated: Int,
    val keyCount: Int,
    val modelCount: Int,
    val providerIds: List<String> = emptyList(),
)

data class UpstreamImportResult(
    val config: GatewayConfig,
    val summary: UpstreamImportSummary,
)

object UpstreamBackupCodec {
    private val backupJson = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
        explicitNulls = false
    }

    fun encode(config: GatewayConfig, nowMillis: Long): String =
        backupJson.encodeToString(
            UpstreamBackup.serializer(),
            UpstreamBackup(
                schema = UPSTREAM_BACKUP_SCHEMA,
                version = UPSTREAM_BACKUP_VERSION,
                exportedAt = nowMillis,
                defaultModel = config.defaultModel,
                providers = config.providers,
            ),
        )

    /**
     * 解析备份文本。兼容三种输入：
     * 1. 本应用导出的 UpstreamBackup（带 schema / version / providers）
     * 2. 只含 `providers` 数组的配置对象（如 gateway_config.json）
     * 3. 单个 ProviderConfig 对象，或 ProviderConfig 数组
     */
    fun decode(text: String): Result<UpstreamBackup> {
        val raw = text.trim().trimStart('\uFEFF').trim()
        if (raw.isEmpty()) return Result.failure(IllegalArgumentException("内容为空，请先粘贴上游备份 JSON"))
        val element = try {
            backupJson.parseToJsonElement(raw)
        } catch (e: Exception) {
            return Result.failure(IllegalArgumentException("不是有效的 JSON：${friendlyMessage(e)}"))
        }
        val providers: List<ProviderConfig>
        val incomingDefault: String
        try {
            when (element) {
                is JsonObject -> {
                    val version = (element["version"] as? JsonPrimitive)?.intOrNull
                    if (version != null && version > UPSTREAM_BACKUP_VERSION) {
                        return Result.failure(IllegalArgumentException("备份版本 v$version 高于当前支持的 v$UPSTREAM_BACKUP_VERSION，请升级应用"))
                    }
                    val schema = (element["schema"] as? JsonPrimitive)?.contentOrNull
                    if (schema != null && schema != UPSTREAM_BACKUP_SCHEMA) {
                        return Result.failure(IllegalArgumentException("无法识别的备份格式：$schema"))
                    }
                    when {
                        "providers" in element -> {
                            val hasProvidersList = element["providers"] is JsonArray
                            if (!hasProvidersList) return Result.failure(IllegalArgumentException("providers 字段必须是数组"))
                            val backup = backupJson.decodeFromJsonElement(UpstreamBackup.serializer(), element)
                            providers = backup.providers
                            incomingDefault = backup.defaultModel
                        }
                        "baseUrl" in element -> {
                            providers = listOf(backupJson.decodeFromJsonElement(ProviderConfig.serializer(), element))
                            incomingDefault = ""
                        }
                        else -> return Result.failure(IllegalArgumentException("JSON 中缺少 providers 字段"))
                    }
                }
                is JsonArray -> {
                    providers = backupJson.decodeFromJsonElement(ListSerializer(ProviderConfig.serializer()), element)
                    incomingDefault = ""
                }
                else -> return Result.failure(IllegalArgumentException("JSON 结构不受支持，应为对象或数组"))
            }
        } catch (e: Exception) {
            return Result.failure(IllegalArgumentException("备份内容解析失败：${friendlyMessage(e)}"))
        }
        if (providers.isEmpty()) return Result.failure(IllegalArgumentException("备份中没有上游渠道"))
        providers.forEachIndexed { index, p ->
            val displayName = p.name.trim().ifBlank { "未命名渠道" }
            val baseUrl = p.baseUrl.trim()
            if (baseUrl.isBlank()) {
                return Result.failure(IllegalArgumentException("第 ${index + 1} 个渠道「$displayName」缺少 Base URL"))
            }
            if (!baseUrl.startsWith("http://", true) && !baseUrl.startsWith("https://", true)) {
                return Result.failure(IllegalArgumentException("第 ${index + 1} 个渠道「$displayName」的 Base URL 必须以 http:// 或 https:// 开头"))
            }
        }
        return Result.success(
            UpstreamBackup(
                schema = UPSTREAM_BACKUP_SCHEMA,
                version = UPSTREAM_BACKUP_VERSION,
                defaultModel = incomingDefault.trim(),
                providers = providers,
            )
        )
    }

    fun apply(current: GatewayConfig, backup: UpstreamBackup, mode: UpstreamImportMode): UpstreamImportResult {
        val incoming = normalize(backup.providers)
        var added = 0
        var updated = 0
        val finalProviders: List<ProviderConfig> = when (mode) {
            UpstreamImportMode.REPLACE -> {
                added = incoming.size
                incoming
            }
            UpstreamImportMode.MERGE -> {
                val result = current.providers.toMutableList()
                for (p in incoming) {
                    val byId = result.indexOfFirst { it.id == p.id }
                    if (byId >= 0) {
                        result[byId] = p
                        updated++
                        continue
                    }
                    val byEndpoint = result.indexOfFirst {
                        it.protocol == p.protocol && it.baseUrl.trimEnd('/').equals(p.baseUrl, ignoreCase = true)
                    }
                    if (byEndpoint >= 0) {
                        val old = result[byEndpoint]
                        val keys = (old.keys + p.keys).distinctBy { it.apiKey }
                        val models = (old.models + p.models).distinct()
                        result[byEndpoint] = old.copy(keys = keys, models = models)
                        updated++
                    } else {
                        result.add(p)
                        added++
                    }
                }
                result.toList()
            }
        }

        val newConfig = current.copy(
            providers = finalProviders,
            defaultModel = pickDefaultModel(current.defaultModel, backup.defaultModel, finalProviders, mode),
        )
        val summary = UpstreamImportSummary(
            total = incoming.size,
            added = added,
            updated = updated,
            keyCount = incoming.sumOf { p -> p.keys.count { it.apiKey.isNotBlank() } },
            modelCount = incoming.sumOf { it.models.size },
            providerIds = incoming.map { it.id },
        )
        return UpstreamImportResult(newConfig, summary)
    }

    private fun pickDefaultModel(
        currentModel: String,
        backupModel: String,
        providers: List<ProviderConfig>,
        mode: UpstreamImportMode,
    ): String {
        val allModels = providers.flatMap { it.models }.distinct()
        val enabledModels = providers.filter { it.enabled }.flatMap { it.models }.distinct()
        val order = if (mode == UpstreamImportMode.REPLACE) {
            listOf(backupModel, currentModel)
        } else {
            listOf(currentModel, backupModel)
        }
        val preferred = order.firstOrNull { it.isNotBlank() && it in allModels }
        return preferred ?: enabledModels.firstOrNull() ?: allModels.firstOrNull() ?: ""
    }

    /** 规整导入内容：补全/去重 ID、清理空白、过滤空密钥、统一 Base URL。校验失败抛 IllegalArgumentException。 */
    private fun normalize(list: List<ProviderConfig>): List<ProviderConfig> {
        val usedProviderIds = HashSet<String>()
        return list.mapIndexed { index, p ->
            val displayName = p.name.trim().ifBlank { "未命名渠道" }
            val baseUrl = p.baseUrl.trim().trimEnd('/')
            require(baseUrl.isNotBlank()) { "第 ${index + 1} 个渠道「$displayName」缺少 Base URL" }
            require(baseUrl.startsWith("http://", true) || baseUrl.startsWith("https://", true)) {
                "第 ${index + 1} 个渠道「$displayName」的 Base URL 必须以 http:// 或 https:// 开头"
            }
            var id = p.id.trim()
            if (id.isEmpty() || !usedProviderIds.add(id)) {
                do {
                    id = newId("prov")
                } while (!usedProviderIds.add(id))
            }
            val usedKeyIds = HashSet<String>()
            val keys = p.keys.mapNotNull { k ->
                val apiKey = k.apiKey.trim()
                if (apiKey.isEmpty()) return@mapNotNull null
                var keyId = k.id.trim()
                if (keyId.isEmpty() || !usedKeyIds.add(keyId)) {
                    do {
                        keyId = newId("key")
                    } while (!usedKeyIds.add(keyId))
                }
                k.copy(
                    id = keyId,
                    label = k.label.trim(),
                    apiKey = apiKey,
                    weight = if (k.weight.isFinite() && k.weight > 0f) k.weight else 1.0f,
                    switchThreshold = k.switchThreshold.coerceAtLeast(0),
                    modelType = k.modelType.trim().ifBlank { "any" },
                )
            }
            p.copy(
                id = id,
                name = displayName,
                baseUrl = baseUrl,
                keys = keys,
                models = p.models.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
                anthropicVersion = p.anthropicVersion.trim().ifBlank { "2023-06-01" },
            )
        }
    }

    private fun friendlyMessage(e: Exception): String {
        if (e is SerializationException) {
            val detail = e.cause?.message ?: e.message ?: "字段格式不正确"
            return detail.lineSequence().firstOrNull()?.take(160) ?: "字段格式不正确"
        }
        return (e.message ?: e::class.simpleName ?: "未知错误").lineSequence().firstOrNull()?.take(160) ?: "未知错误"
    }
}