package com.abzmdbzb.chat.server

import com.abzmdbzb.chat.core.model.KeyConfig
import com.abzmdbzb.chat.core.model.ProviderConfig
import com.abzmdbzb.chat.core.model.ProtocolType
import com.abzmdbzb.chat.core.remote.RemoteModelReasoning
import com.abzmdbzb.chat.core.store.nowMillis
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.sql.Connection
import java.sql.DriverManager
import java.util.Base64
import java.util.Properties
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** 旧网关数据库中的单个模型状态与历史请求统计。 */
data class LegacyModelStatus(
    val modelId: String,
    val provider: String,
    val status: String,
    val contextLength: Int?,
    val maxOutputTokens: Int? = null,
    val lastSeenAt: String,
    val consecutiveMisses: Int,
    val missingCount: Int = 0,
    val tools: Boolean,
    val vision: Boolean,
    val video: Boolean,
    val audio: Boolean,
    val reasoning: Boolean,
    val streaming: Boolean,
    val requests: Long,
    val success: Long,
    val failures: Long,
    val count429: Long,
    val count5xx: Long,
    val avgLatencyMs: Double,
) {
    val active: Boolean get() = status != "removed"
}

/** 旧网关按上游汇总的密钥与累计请求统计。 */
data class LegacyProviderStatus(
    val provider: String,
    val totalKeys: Int,
    val activeKeys: Int,
    val requests: Long,
    val success: Long,
    val failures: Long,
    val count429: Long,
)

data class LegacySnapshot(
    val models: List<LegacyModelStatus> = emptyList(),
    val providers: List<LegacyProviderStatus> = emptyList(),
    val loadedAt: Long = 0L,
    val error: String? = null,
)

data class LegacyConnectionInfo(
    val available: Boolean,
    val legacyDir: String = "",
    val autoRoutePath: String = "",
    val pgHost: String = "",
    val pgPort: Int = 5432,
    val pgDatabase: String = "",
    val pgUser: String = "",
    val error: String? = null,
)

data class AutoRouteRaceField(
    val key: String,
    val isBool: Boolean,
    val boolValue: Boolean,
    val numberText: String,
)

data class AutoRouteData(
    val preference: List<String>,
    val flagshipModels: List<String>,
    val fallbackModels: List<String>,
    val fallbackRace: Boolean,
    val specifiedModelFallback: Boolean,
    val raceFields: List<AutoRouteRaceField>,
    val raw: JsonObject,
)

data class AutoRouteFile(
    val path: String,
    val exists: Boolean,
    val mtimeMs: Long,
    val data: AutoRouteData? = null,
    val error: String? = null,
)

data class LegacyImportResult(
    val providers: List<ProviderConfig>,
    val keyCount: Int,
    val failedKeys: Int,
    val modelCount: Int,
    val skippedModels: Int,
    val defaultModel: String,
    val message: String,
)

data class LegacyModelMeta(
    val contextLength: Int? = null,
    val maxOutputTokens: Int? = null,
    val reasoning: RemoteModelReasoning? = null,
    val aliases: List<String> = emptyList(),
)

/**
 * 旧版 Abzmdbzb_Api 网关数据桥接：
 * - 从服务器旧项目（默认 ~/Desktop/Abzmdbzb_Api/Abzmdbzb）的 .env 读取 PostgreSQL 连接信息；
 * - 读取 model_snapshots / model_capabilities / upstream_keys / key_usage_stats / request_logs；
 * - 读写旧网关的 auto_route.json（保留 _说明 / _字段说明 等未知键）；
 * - 解密旧库 upstream_keys 的 Fernet 密文并按上游聚合成新网关的 ProviderConfig。
 */
class LegacyBridge(legacyDirOverride: String? = null) {
    private val legacyDir: File? = discoverLegacyDir(legacyDirOverride)
    private val env: Map<String, String> = loadEnv(legacyDir?.let { File(it, ".env") })

    private val pgHost: String get() = env["PG_GATEWAY_HOST"]?.ifBlank { null } ?: "127.0.0.1"
    private val pgPort: Int get() = env["PG_GATEWAY_PORT"]?.toIntOrNull() ?: 5432
    private val pgDatabase: String get() = env["PG_GATEWAY_DB"].orEmpty()
    private val pgUser: String get() = env["PG_GATEWAY_USER"].orEmpty()

    val autoRoutePath: String get() = legacyDir?.let { File(it, "auto_route.json").absolutePath }.orEmpty()

    val info: LegacyConnectionInfo
        get() {
            val dir = legacyDir
            if (dir == null) {
                return LegacyConnectionInfo(
                    available = false,
                    error = "未找到旧网关目录（~/Desktop/Abzmdbzb_Api/Abzmdbzb），可通过环境变量 ABZ_LEGACY_DIR 指定",
                )
            }
            if (pgDatabase.isBlank() || pgUser.isBlank()) {
                return LegacyConnectionInfo(
                    available = false,
                    legacyDir = dir.absolutePath,
                    autoRoutePath = autoRoutePath,
                    error = ".env 中缺少 PG_GATEWAY_DB / PG_GATEWAY_USER",
                )
            }
            return LegacyConnectionInfo(
                available = true,
                legacyDir = dir.absolutePath,
                autoRoutePath = autoRoutePath,
                pgHost = pgHost,
                pgPort = pgPort,
                pgDatabase = pgDatabase,
                pgUser = pgUser,
            )
        }

    private fun connect(): Connection {
        val cfg = info
        check(cfg.available) { cfg.error ?: "旧网关数据源不可用" }
        runCatching { Class.forName("org.postgresql.Driver") }
        val props = Properties().apply {
            setProperty("user", cfg.pgUser)
            setProperty("password", env["PG_GATEWAY_PASSWORD"].orEmpty())
            setProperty("connectTimeout", "4")
            setProperty("socketTimeout", "12")
            setProperty("loginTimeout", "5")
        }
        DriverManager.setLoginTimeout(5)
        return DriverManager.getConnection("jdbc:postgresql://${cfg.pgHost}:${cfg.pgPort}/${cfg.pgDatabase}", props)
    }

    fun testConnection(): Result<String> = runCatching {
        connect().use { conn ->
            conn.createStatement().use { st ->
                st.executeQuery("select current_database()").use { rs ->
                    if (rs.next()) rs.getString(1) else ""
                }
            }
        }
    }

    /** 读取模型状态快照与上游密钥汇总（只读，不修改数据库）。 */
    /** 读取新版数据目录中的逐模型元数据快照（由 tools/export_legacy_model_meta.py 生成）。 */
    fun loadModelMetaFile(dataDir: String): Map<String, LegacyModelMeta> {
        val file = File(dataDir, "model_meta.json")
        if (!file.isFile) return emptyMap()
        val json = Json { ignoreUnknownKeys = true; isLenient = true }
        val root = runCatching { json.parseToJsonElement(file.readText(Charsets.UTF_8)) }.getOrNull() as? JsonObject
            ?: return emptyMap()
        val models = (root["models"] as? JsonObject) ?: return emptyMap()
        val out = LinkedHashMap<String, LegacyModelMeta>()
        for ((id, el) in models) {
            val obj = el as? JsonObject ?: continue
            val ctx = obj["contextLength"]?.jsonPrimitive?.intOrNull?.takeIf { it > 0 }
            val maxOut = obj["maxOutputTokens"]?.jsonPrimitive?.intOrNull?.takeIf { it > 0 }
            val r = obj["reasoning"] as? JsonObject
            val reasoning = r?.let {
                val tiers = (it["tiers"] as? JsonArray)
                    ?.mapNotNull { t -> (t as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }
                    .orEmpty()
                RemoteModelReasoning(
                    supported = it["supported"]?.jsonPrimitive?.booleanOrNull ?: false,
                    style = it["style"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { "none" },
                    field = it["field"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty(),
                    tiers = tiers,
                    canDisable = it["canDisable"]?.jsonPrimitive?.booleanOrNull ?: false,
                    disableMode = it["disableMode"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty(),
                    offTier = it["offTier"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty(),
                    switchField = it["switchField"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty(),
                    budgetField = it["budgetField"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty(),
                    budgetMax = it["budgetMax"]?.jsonPrimitive?.intOrNull ?: 0,
                    note = it["note"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty(),
                )
            }
            val aliases = LinkedHashSet<String>()
            (obj["aliases"] as? JsonArray)?.forEach { a ->
                (a as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() && it != id }?.let(aliases::add)
            }
            obj["alias"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() && it != id }?.let(aliases::add)
            out[id] = LegacyModelMeta(contextLength = ctx, maxOutputTokens = maxOut, reasoning = reasoning, aliases = aliases.toList())
        }
        return out
    }

    fun loadSnapshot(): LegacySnapshot {
        val started = nowMillis()
        return try {
            connect().use { conn ->
                val logStats = HashMap<String, LogStat>()
                conn.createStatement().use { st ->
                    st.executeQuery(
                        "select model, count(*), " +
                            "sum(case when status_code between 200 and 299 then 1 else 0 end), " +
                            "sum(case when status_code >= 400 then 1 else 0 end), " +
                            "sum(case when status_code = 429 then 1 else 0 end), " +
                            "sum(case when status_code >= 500 then 1 else 0 end), " +
                            "coalesce(avg(case when latency_ms > 0 then latency_ms end), 0) " +
                            "from request_logs where model is not null and model <> '' group by model",
                    ).use { rs ->
                        while (rs.next()) {
                            logStats[rs.getString(1)] = LogStat(
                                requests = rs.getLong(2),
                                success = rs.getLong(3),
                                failures = rs.getLong(4),
                                count429 = rs.getLong(5),
                                count5xx = rs.getLong(6),
                                avgLatencyMs = rs.getDouble(7),
                            )
                        }
                    }
                }
                val models = ArrayList<LegacyModelStatus>()
                conn.createStatement().use { st ->
                    st.executeQuery(
                        "select s.model_id, coalesce(s.provider,''), coalesce(s.status,''), " +
                            "coalesce(o.context_length, c.context_length, s.context_length), " +
                            "coalesce(o.max_output_tokens, c.max_output_tokens, s.max_output_tokens), " +
                            "coalesce(s.last_seen_at::text,''), coalesce(s.consecutive_misses,0), " +
                            "coalesce(s.missing_count,0), " +
                            "coalesce(c.tools,false), coalesce(c.vision,false), coalesce(c.video,false), " +
                            "coalesce(c.audio,false), coalesce(c.reasoning,false), coalesce(c.streaming,false) " +
                            "from model_snapshots s " +
                            "left join model_capabilities c on c.model_id = s.model_id " +
                            "left join model_overrides o on o.model_id = s.model_id " +
                            "order by s.provider, s.model_id",
                    ).use { rs ->
                        while (rs.next()) {
                            val id = rs.getString(1) ?: continue
                            val ctx = rs.getObject(4)?.let { (it as? Number)?.toInt() }?.takeIf { it > 0 }
                            val maxOut = rs.getObject(5)?.let { (it as? Number)?.toInt() }?.takeIf { it > 0 }
                            val log = logStats[id]
                            models.add(
                                LegacyModelStatus(
                                    modelId = id,
                                    provider = rs.getString(2).orEmpty(),
                                    status = rs.getString(3).orEmpty().ifBlank { "unknown" },
                                    contextLength = ctx,
                                    maxOutputTokens = maxOut,
                                    lastSeenAt = rs.getString(6).orEmpty(),
                                    consecutiveMisses = rs.getInt(7),
                                    missingCount = rs.getInt(8),
                                    tools = rs.getBoolean(9),
                                    vision = rs.getBoolean(10),
                                    video = rs.getBoolean(11),
                                    audio = rs.getBoolean(12),
                                    reasoning = rs.getBoolean(13),
                                    streaming = rs.getBoolean(14),
                                    requests = log?.requests ?: 0,
                                    success = log?.success ?: 0,
                                    failures = log?.failures ?: 0,
                                    count429 = log?.count429 ?: 0,
                                    count5xx = log?.count5xx ?: 0,
                                    avgLatencyMs = log?.avgLatencyMs ?: 0.0,
                                ),
                            )
                        }
                    }
                }
                val providers = ArrayList<LegacyProviderStatus>()
                conn.createStatement().use { st ->
                    st.executeQuery(
                        "select k.provider, count(*) as total_keys, " +
                            "sum(case when k.status = 'active' then 1 else 0 end) as active_keys, " +
                            "coalesce(sum(u.total_requests),0), coalesce(sum(u.total_success),0), " +
                            "coalesce(sum(u.total_failures),0), coalesce(sum(u.total_429),0) " +
                            "from upstream_keys k left join key_usage_stats u on u.key_id = k.id " +
                            "group by k.provider order by k.provider",
                    ).use { rs ->
                        while (rs.next()) {
                            providers.add(
                                LegacyProviderStatus(
                                    provider = rs.getString(1).orEmpty(),
                                    totalKeys = rs.getInt(2),
                                    activeKeys = rs.getInt(3),
                                    requests = rs.getLong(4),
                                    success = rs.getLong(5),
                                    failures = rs.getLong(6),
                                    count429 = rs.getLong(7),
                                ),
                            )
                        }
                    }
                }
                LegacySnapshot(models = models, providers = providers, loadedAt = started)
            }
        } catch (t: Throwable) {
            LegacySnapshot(loadedAt = started, error = friendlyError(t))
        }
    }

    /** 读取 auto_route.json 原文并解析成可编辑结构（未知字段保留在 raw 里）。 */
    fun loadAutoRoute(): AutoRouteFile {
        val path = autoRoutePath
        if (path.isBlank()) return AutoRouteFile(path = "", exists = false, mtimeMs = 0L, error = "未找到旧网关目录")
        val file = File(path)
        if (!file.isFile) return AutoRouteFile(path = path, exists = false, mtimeMs = 0L, error = "auto_route.json 不存在")
        return try {
            val text = file.readText(Charsets.UTF_8)
            val element = routeJson.parseToJsonElement(text)
            val obj = element as? JsonObject
                ?: return AutoRouteFile(path, true, file.lastModified(), error = "auto_route.json 顶层不是 JSON 对象")
            val race = obj["race"] as? JsonObject ?: JsonObject(emptyMap())
            val raceFields = race.entries.mapNotNull { (key, el) ->
                val p = el as? JsonPrimitive ?: return@mapNotNull null
                val bool = p.booleanOrNull
                when {
                    bool != null && !p.isString -> AutoRouteRaceField(key, isBool = true, boolValue = bool, numberText = "")
                    p.isString -> null
                    else -> AutoRouteRaceField(key, isBool = false, boolValue = false, numberText = p.contentOrNull.orEmpty())
                }
            }
            AutoRouteFile(
                path = path,
                exists = true,
                mtimeMs = file.lastModified(),
                data = AutoRouteData(
                    preference = obj.stringList("preference"),
                    flagshipModels = obj.stringList("flagship_models"),
                    fallbackModels = obj.stringList("fallback_models"),
                    fallbackRace = (obj["fallback_race"] as? JsonPrimitive)?.booleanOrNull ?: false,
                    specifiedModelFallback = (obj["specified_model_fallback"] as? JsonPrimitive)?.booleanOrNull ?: false,
                    raceFields = raceFields,
                    raw = obj,
                ),
            )
        } catch (t: Throwable) {
            AutoRouteFile(path, true, file.lastModified(), error = "解析失败：${t.message ?: t::class.simpleName}")
        }
    }

    /**
     * 保存 auto_route.json：保留未编辑的字段与说明键，写前备份 .bak，原子替换。
     * 返回保存后的文件修改时间（毫秒）。
     */
    fun saveAutoRoute(
        originalRaw: JsonObject,
        preference: List<String>,
        flagshipModels: List<String>,
        fallbackModels: List<String>,
        fallbackRace: Boolean,
        specifiedModelFallback: Boolean,
        raceValues: Map<String, String>,
        raceBools: Map<String, Boolean>,
    ): Result<Long> {
        val path = autoRoutePath
        if (path.isBlank()) return Result.failure(IllegalArgumentException("未找到旧网关目录"))
        val originalRace = originalRaw["race"] as? JsonObject ?: JsonObject(emptyMap())
        val nextRace = LinkedHashMap<String, JsonElement>()
        for ((key, el) in originalRace) {
            val p = el as? JsonPrimitive
            val wasBool = p != null && p.booleanOrNull != null && !p.isString
            if (wasBool) {
                nextRace[key] = JsonPrimitive(raceBools[key] ?: p!!.booleanOrNull ?: false)
            } else if (p != null && !p.isString) {
                val raw = raceValues[key]?.trim().orEmpty()
                val parsed = parseJsonNumber(raw)
                    ?: return Result.failure(IllegalArgumentException("参数 $key 需要是数字（当前：$raw）"))
                nextRace[key] = parsed
            } else {
                nextRace[key] = el
            }
        }
        val next = LinkedHashMap<String, JsonElement>(originalRaw)
        next["preference"] = stringArray(preference)
        next["flagship_models"] = stringArray(flagshipModels)
        next["fallback_models"] = stringArray(fallbackModels)
        next["fallback_race"] = JsonPrimitive(fallbackRace)
        next["specified_model_fallback"] = JsonPrimitive(specifiedModelFallback)
        next["race"] = JsonObject(nextRace)
        val text = routeJson.encodeToString(JsonObject.serializer(), JsonObject(next)) + "\n"
        if (text.toByteArray(Charsets.UTF_8).size > 200_000) {
            return Result.failure(IllegalArgumentException("配置超过 200KB，拒绝保存"))
        }
        return try {
            val target = File(path)
            val dir = target.parentFile
            if (dir != null && !dir.exists()) dir.mkdirs()
            if (target.isFile) {
                runCatching {
                    Files.copy(target.toPath(), File(dir, target.name + ".bak").toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
            }
            val tmp = File(dir, "${target.name}.tmp.${ProcessHandle.current().pid()}.${System.nanoTime()}")
            try {
                tmp.writeText(text, Charsets.UTF_8)
                runCatching {
                    Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                }.getOrElse {
                    Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
            } finally {
                if (tmp.exists()) runCatching { tmp.delete() }
            }
            Result.success(target.lastModified())
        } catch (t: Throwable) {
            Result.failure(IllegalStateException("保存 auto_route.json 失败：${t.message ?: t::class.simpleName}"))
        }
    }

    /**
     * 从旧网关 PostgreSQL 读取上游密钥（Fernet 解密）与活跃模型，聚合成新网关可用的 ProviderConfig。
     * 只读数据库，不修改旧库；调用方负责写入新网关配置。
     */
    fun importProviders(): Result<LegacyImportResult> = runCatching {
        val cfg = info
        check(cfg.available) { cfg.error ?: "旧网关数据源不可用" }
        connect().use { conn ->
            val masterKey = conn.createStatement().use { st ->
                st.executeQuery("select value from admin_settings where key = 'upstream_master_key'").use { rs ->
                    if (rs.next()) rs.getString(1).orEmpty() else ""
                }
            }
            check(masterKey.isNotBlank()) { "旧库 admin_settings 中缺少 upstream_master_key，无法解密上游密钥" }

            val modelsByProvider = HashMap<String, MutableList<String>>()
            var skippedModels = 0
            conn.createStatement().use { st ->
                st.executeQuery(
                    "select provider, model_id from model_snapshots where status <> 'removed' order by provider, model_id",
                ).use { rs ->
                    while (rs.next()) {
                        val provider = rs.getString(1).orEmpty()
                        val modelId = rs.getString(2).orEmpty()
                        if (modelId.isBlank()) continue
                        if (!isChatModel(modelId) && !isMediaModel(modelId)) {
                            skippedModels++
                            continue
                        }
                        modelsByProvider.getOrPut(provider) { ArrayList() }.add(modelId)
                    }
                }
            }

            val keysByProvider = HashMap<String, MutableList<KeyConfig>>()
            var failedKeys = 0
            conn.createStatement().use { st ->
                st.executeQuery(
                    "select id, coalesce(name,''), provider, api_key_ciphertext, coalesce(weight,1), " +
                        "coalesce(switch_threshold,0), coalesce(status,'active'), coalesce(model_type,'chat') " +
                        "from upstream_keys order by provider, id",
                ).use { rs ->
                    while (rs.next()) {
                        val id = rs.getString(1).orEmpty()
                        val name = rs.getString(2).orEmpty()
                        val provider = rs.getString(3).orEmpty()
                        val cipher = rs.getString(4).orEmpty()
                        val weight = rs.getInt(5).toFloat().coerceAtLeast(0.1f)
                        val threshold = rs.getInt(6).coerceAtLeast(0)
                        val status = rs.getString(7).orEmpty().ifBlank { "active" }
                        val modelType = rs.getString(8).orEmpty().ifBlank { "chat" }
                        val plain = runCatching { LegacyFernet.decrypt(cipher, masterKey) }.getOrNull()
                        if (plain.isNullOrBlank()) {
                            failedKeys++
                            continue
                        }
                        keysByProvider.getOrPut(provider) { ArrayList() }.add(
                            KeyConfig(
                                id = id.ifBlank { "legacy-${provider}-${keysByProvider[provider]?.size ?: 0}" },
                                label = name,
                                apiKey = plain,
                                weight = weight,
                                switchThreshold = threshold,
                                modelType = modelType,
                                enabled = status.equals("active", ignoreCase = true),
                            ),
                        )
                    }
                }
            }

            val providers = ArrayList<ProviderConfig>()
            for ((providerId, meta) in PROVIDER_META) {
                val keys = keysByProvider[providerId].orEmpty()
                val models = modelsByProvider[providerId].orEmpty().distinct().sorted()
                if (keys.isEmpty() && models.isEmpty()) continue
                providers.add(
                    ProviderConfig(
                        id = meta.configId,
                        name = meta.name,
                        protocol = ProtocolType.OPENAI,
                        baseUrl = meta.baseUrl,
                        keys = keys,
                        models = models,
                        enabled = keys.any { it.enabled } && models.isNotEmpty(),
                        upstreamModelStripPrefix = meta.stripPrefix,
                    ),
                )
            }
            val allModels = providers.flatMap { it.models }.distinct()
            val preferred = loadAutoRoute().data?.preference.orEmpty().firstOrNull { it in allModels }
            val defaultModel = preferred ?: allModels.firstOrNull().orEmpty()
            val keyCount = providers.sumOf { it.keys.size }
            if (keyCount == 0) error("旧库没有可导入的上游密钥")
            LegacyImportResult(
                providers = providers,
                keyCount = keyCount,
                failedKeys = failedKeys,
                modelCount = allModels.size,
                skippedModels = skippedModels,
                defaultModel = defaultModel,
                message = "已从旧网关导入 ${providers.size} 个上游、$keyCount 个密钥、${allModels.size} 个模型" +
                    (if (failedKeys > 0) "（$failedKeys 个密钥解密失败已跳过）" else ""),
            )
        }
    }

    private data class LogStat(
        val requests: Long,
        val success: Long,
        val failures: Long,
        val count429: Long,
        val count5xx: Long,
        val avgLatencyMs: Double,
    )

    private data class ProviderMeta(
        val configId: String,
        val name: String,
        val baseUrl: String,
        val stripPrefix: String = "",
    )

    companion object {
        private val routeJson = Json {
            prettyPrint = true
            @OptIn(ExperimentalSerializationApi::class)
            prettyPrintIndent = "  "
        }

        private val PROVIDER_META: LinkedHashMap<String, ProviderMeta> = linkedMapOf(
            "nvidia" to ProviderMeta("legacy-nvidia", "NVIDIA NIM", "https://integrate.api.nvidia.com/v1"),
            "agnes" to ProviderMeta("legacy-agnes", "Agnes AI", "https://apihub.agnes-ai.com/v1"),
            "amd" to ProviderMeta(
                "legacy-amd",
                "AMD Radeon",
                "https://developer.amd.com.cn/radeon/api/v1",
                stripPrefix = "amd/",
            ),
        )

        internal fun officialChannel(provider: ProviderConfig): String? {
            if (provider.protocol != ProtocolType.OPENAI) return null
            val url = provider.baseUrl.trim().trimEnd('/')
            return PROVIDER_META.entries.firstOrNull { it.value.baseUrl.equals(url, ignoreCase = true) }?.key
        }

        private val NON_CHAT_KEYWORDS = listOf(
            "image", "video", "embed", "rerank", "reward", "safety", "guard", "pii",
            "calibration", "translate", "parse", "tts", "whisper", "asr", "diffusion", "flux",
            "paligemma", "bge-", "clip", "clef", "decision", "decider", "sys1", "omnivoice", "mineru",
            "starcoder", "detector",
        )

        /** 旧网关已明确判定为非 chat 的模型（上游 /v1/systemone、/v1/ocr 等，网关不代理）。 */
        private val NON_CHAT_MODEL_IDS = setOf(
            "amd/d3", "amd/d3-flash", "amd/OmniVoice", "amd/MinerU2.5-Pro",
            "agnes-sys1-1.0", "nvidia/nemotron-3.5-decision-8b",
        )

        /** 旧网关官方文档已标记废弃的 Agnes 模型，不能再被上游 /models 列表重新上架。 */
        private val DEPRECATED_AGNES_MODELS = setOf(
            "agnes-2.0-flash", "agnes-2.5-pro-alpha", "agnes-3.0-flash-max", "agnes-video-v2.0",
        )

        /** 过滤图片 / 视频 / 向量 / 非 chat 端点 / 已废弃模型，避免它们进入对话模型选择列表。 */
        fun isChatModel(modelId: String): Boolean {
            val id = modelId.trim()
            val lower = id.lowercase()
            if (lower in DEPRECATED_AGNES_MODELS) return false
            if (NON_CHAT_MODEL_IDS.any { it.equals(id, ignoreCase = true) }) return false
            return NON_CHAT_KEYWORDS.none { lower.contains(it) }
        }

        /** 识别图片 / 视频生成模型（这些模型不进入对话模型列表，但保留在渠道模型里供媒体生成服务使用）。 */
        fun mediaKind(modelId: String): String {
            val id = modelId.trim().lowercase()
            if (id.isBlank()) return ""
            if (id in DEPRECATED_AGNES_MODELS) return ""
            if (id.contains("detector") || id.contains("understanding") || id.contains("embed") ||
                id.contains("rerank") || id.contains("guard") || id.contains("safety")
            ) return ""
            if (id.startsWith("agnes-image-")) return "image"
            if (id.startsWith("agnes-video-")) return "video"
            val imageKeywords = listOf(
                "flux", "stable-diffusion", "sdxl", "dall-e", "gpt-image", "seedream", "seededit",
                "qwen-image", "kolors", "imagen", "recraft", "midjourney",
            )
            if (imageKeywords.any { id.contains(it) }) return "image"
            val videoKeywords = listOf("sora", "veo-", "kling", "wan2", "seedance", "runway", "pika", "luma", "video-gen")
            if (videoKeywords.any { id.contains(it) }) return "video"
            return ""
        }

        fun isMediaModel(modelId: String): Boolean = mediaKind(modelId).isNotEmpty()

        fun isSupportedModel(modelId: String): Boolean = isChatModel(modelId) || isMediaModel(modelId)

        /** 按环境变量 ABZ_LEGACY_DIR → 系统属性 → 常见桌面路径顺序查找旧网关目录。 */
        fun discoverLegacyDir(override: String?): File? {
            val candidates = ArrayList<String>()
            override?.takeIf { it.isNotBlank() }?.let { candidates.add(it) }
            System.getenv("ABZ_LEGACY_DIR")?.takeIf { it.isNotBlank() }?.let { candidates.add(it) }
            System.getProperty("abzmdbzb.legacy.dir")?.takeIf { it.isNotBlank() }?.let { candidates.add(it) }
            val home = System.getProperty("user.home").orEmpty()
            if (home.isNotBlank()) {
                candidates.add("$home/Desktop/Abzmdbzb_Api/Abzmdbzb")
                candidates.add("$home/Desktop/Abzmdbzb_Api")
                candidates.add("$home/Abzmdbzb_Api/Abzmdbzb")
                candidates.add("$home/Desktop/Abzmdbzb")
            }
            for (raw in candidates) {
                val dir = File(raw)
                if (!dir.isDirectory) continue
                if (File(dir, ".env").isFile || File(dir, "auto_route.json").isFile) return dir
            }
            return null
        }

        private fun loadEnv(file: File?): Map<String, String> {
            if (file == null || !file.isFile) return emptyMap()
            val out = LinkedHashMap<String, String>()
            runCatching {
                file.readLines(Charsets.UTF_8).forEach { line ->
                    val trimmed = line.trim()
                    if (trimmed.isEmpty() || trimmed.startsWith("#")) return@forEach
                    val idx = trimmed.indexOf('=')
                    if (idx <= 0) return@forEach
                    val key = trimmed.substring(0, idx).trim()
                    var value = trimmed.substring(idx + 1).trim()
                    if (value.length >= 2 && ((value.startsWith("\"") && value.endsWith("\"")) || (value.startsWith("'") && value.endsWith("'")))) {
                        value = value.substring(1, value.length - 1)
                    }
                    out[key] = value
                }
            }
            return out
        }

        private fun JsonObject.stringList(key: String): List<String> {
            val arr = this[key] as? JsonArray ?: return emptyList()
            return arr.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }
        }

        private fun stringArray(list: List<String>): JsonArray = buildJsonArray {
            list.forEach { add(JsonPrimitive(it)) }
        }

        private fun parseJsonNumber(raw: String): JsonPrimitive? {
            if (raw.isEmpty()) return null
            if (Regex("^-?\\d+$").matches(raw)) {
                val long = raw.toLongOrNull() ?: return null
                return JsonPrimitive(long)
            }
            val d = raw.toDoubleOrNull() ?: return null
            if (d.isNaN() || d.isInfinite()) return null
            return JsonPrimitive(d)
        }

        private fun friendlyError(t: Throwable): String {
            val msg = t.message?.trim().orEmpty()
            return when {
                msg.contains("Connection refused", ignoreCase = true) -> "无法连接 PostgreSQL：连接被拒绝"
                msg.contains("password authentication failed", ignoreCase = true) -> "PostgreSQL 认证失败"
                msg.contains("timeout", ignoreCase = true) -> "连接 PostgreSQL 超时"
                msg.isNotBlank() -> msg.lineSequence().firstOrNull()?.take(160) ?: msg
                else -> t::class.simpleName ?: "未知错误"
            }
        }
    }
}

/** 旧网关上游密钥使用的 Fernet（AES-128-CBC + HMAC-SHA256）解密，主密钥经 HKDF-SHA256 派生。 */
internal object LegacyFernet {
    fun decrypt(token: String, masterKeyBase64: String): String {
        val master = Base64.getDecoder().decode(masterKeyBase64.trim())
        val derived = hkdfSha256(
            ikm = master,
            salt = "acu-upstream-key-derivation".toByteArray(Charsets.UTF_8),
            info = "acu-upstream-fernet-key".toByteArray(Charsets.UTF_8),
            length = 32,
        )
        val signingKey = derived.copyOfRange(0, 16)
        val encryptionKey = derived.copyOfRange(16, 32)
        val raw = Base64.getUrlDecoder().decode(token.trim())
        require(raw.size >= 1 + 8 + 16 + 16 + 32) { "Fernet token 长度不足" }
        require((raw[0].toInt() and 0xFF) == 0x80) { "不支持的 Fernet 版本" }
        val macLen = 32
        val signed = raw.copyOfRange(0, raw.size - macLen)
        val mac = raw.copyOfRange(raw.size - macLen, raw.size)
        val macAlg = Mac.getInstance("HmacSHA256")
        macAlg.init(SecretKeySpec(signingKey, "HmacSHA256"))
        val expected = macAlg.doFinal(signed)
        if (!java.security.MessageDigest.isEqual(expected, mac)) {
            throw IllegalArgumentException("Fernet HMAC 校验失败")
        }
        val iv = raw.copyOfRange(9, 25)
        val cipherText = raw.copyOfRange(25, raw.size - macLen)
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(encryptionKey, "AES"), IvParameterSpec(iv))
        return String(cipher.doFinal(cipherText), Charsets.UTF_8)
    }

    private fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(salt, "HmacSHA256"))
        val prk = mac.doFinal(ikm)
        mac.init(SecretKeySpec(prk, "HmacSHA256"))
        mac.update(info)
        mac.update(1.toByte())
        return mac.doFinal().copyOf(length)
    }
}