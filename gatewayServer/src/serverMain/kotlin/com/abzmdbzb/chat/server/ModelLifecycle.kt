package com.abzmdbzb.chat.server

import com.abzmdbzb.chat.core.model.ProtocolType
import com.abzmdbzb.chat.core.model.ProviderConfig
import com.abzmdbzb.chat.core.protocol.ProtocolTranslator
import com.abzmdbzb.chat.core.remote.RemoteModelReasoning
import com.abzmdbzb.chat.core.store.nowMillis
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket

// ---------------------------------------------------------------------------
// 模型注册表（能力 / 参数 / 上下线状态）
// ---------------------------------------------------------------------------

@Serializable
data class ModelCapabilityRecord(
    val modelId: String,
    val providerId: String = "",
    val providerName: String = "",
    /** active / removed */
    val status: String = "active",
    val contextLength: Int? = null,
    val maxOutputTokens: Int? = null,
    val tools: Boolean? = null,
    val vision: Boolean? = null,
    val reasoning: Boolean? = null,
    /** 逐模型思考参数形态（档位 / 开关 / 预算），来自上游元数据或原网关目录 */
    val reasoningSpec: RemoteModelReasoning? = null,
    /** 上游声明的模型别名（带渠道前缀），用于请求解析到规范模型 ID */
    val aliases: List<String> = emptyList(),
    val streaming: Boolean = true,
    /** legacy / discovered / probe / learned / manual */
    val source: String = "discovered",
    val firstSeenAt: Long = 0L,
    val lastSeenAt: Long = 0L,
    val consecutiveMisses: Int = 0,
    val removedAt: Long? = null,
    val lastProbeError: String? = null,
    /** 能力拒绝计数：vision / tools / audio / video */
    val denialCounts: Map<String, Int> = emptyMap(),
    /** 最近一次能力拒绝时间（24h 窗口外计数归零重开） */
    val denialLastAt: Long = 0L,
    /** 能力自学习结论（7 天内有效，来自反复拒绝） */
    val learnedCaps: Map<String, Boolean> = emptyMap(),
    val learnedAt: Long = 0L,
    val upstreamFields: Set<String> = emptySet(),
    val aliasOf: String? = null,
    val maxInputTokens: Int? = null,
    val jsonOutput: Boolean? = null,
    val structuredOutputs: Boolean? = null,
    val toolChoice: Boolean? = null,
    val parallelTools: Boolean? = null,
    val topP: Boolean? = null,
    val stopSequences: Boolean? = null,
    val audioInput: Boolean? = null,
    val videoInput: Boolean? = null,
) {
    val active: Boolean get() = status != "removed"

    fun capability(kind: String, now: Long): Boolean? {
        val declared = when (kind) {
            "vision" -> vision
            "audio" -> audioInput
            "video" -> videoInput
            "tools" -> tools
            else -> null
        }
        if (source == "manual" && declared != null) return declared
        val learned = learnedCaps[kind]?.takeIf { learnedAt <= 0 || now - learnedAt <= CapabilityLearner.LEARNED_TTL_MS }
        return if (declared == false || learned == false) false else declared ?: learned
    }
}

@Serializable
data class AutomationNotification(
    val id: String,
    val time: Long,
    val level: String = "INFO",
    val title: String,
    val message: String,
    val emailed: Boolean = false,
    val emailError: String? = null,
)

@Serializable
data class AutomationStatus(
    val runningTask: String? = null,
    val lastDiscoveryAt: Long = 0L,
    val lastDiscoveryResult: String = "",
    val lastProbeAt: Long = 0L,
    val lastProbeResult: String = "",
    val lastError: String? = null,
    val nextDiscoveryAt: Long = 0L,
    val nextProbeAt: Long = 0L,
    val activeModels: Int = 0,
    val removedModels: Int = 0,
    val learnedModels: Int = 0,
    val totalNotifications: Int = 0,
)

@Serializable
data class AutomationStatusResponse(
    val status: AutomationStatus,
    val models: List<ModelCapabilityRecord> = emptyList(),
    val notifications: List<AutomationNotification> = emptyList(),
)

class ModelRegistryStore(dataDir: String) {
    private val file = File(dataDir, "model_registry.json")
    private val notifyFile = File(dataDir, "automation_notifications.json")
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }

    fun loadRegistry(): List<ModelCapabilityRecord> {
        if (!file.isFile) return emptyList()
        return runCatching { json.decodeFromString<List<ModelCapabilityRecord>>(file.readText(Charsets.UTF_8)) }
            .getOrElse { emptyList() }
    }

    fun saveRegistry(records: List<ModelCapabilityRecord>) {
        writeAtomic(file, json.encodeToString(records))
    }

    fun loadNotifications(): List<AutomationNotification> {
        if (!notifyFile.isFile) return emptyList()
        return runCatching { json.decodeFromString<List<AutomationNotification>>(notifyFile.readText(Charsets.UTF_8)) }
            .getOrElse { emptyList() }
    }

    fun saveNotifications(list: List<AutomationNotification>) {
        writeAtomic(notifyFile, json.encodeToString(list))
    }

    private fun writeAtomic(target: File, text: String) {
        runCatching {
            val dir = target.parentFile
            if (dir != null && !dir.exists()) dir.mkdirs()
            val tmp = File(dir, "${target.name}.tmp.${System.nanoTime()}")
            tmp.writeText(text, Charsets.UTF_8)
            runCatching {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            }.getOrElse {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 上游 /models 元数据解析（context_length / max_output_tokens / 能力）
// ---------------------------------------------------------------------------

data class ParsedModelMeta(
    val contextLength: Int? = null,
    val maxOutputTokens: Int? = null,
    val tools: Boolean? = null,
    val vision: Boolean? = null,
    val reasoning: Boolean? = null,
    val reasoningSpec: RemoteModelReasoning? = null,
    val aliases: List<String> = emptyList(),
    val streaming: Boolean? = null,
    val maxInputTokens: Int? = null,
    val jsonOutput: Boolean? = null,
    val structuredOutputs: Boolean? = null,
    val toolChoice: Boolean? = null,
    val parallelTools: Boolean? = null,
    val topP: Boolean? = null,
    val stopSequences: Boolean? = null,
    val audioInput: Boolean? = null,
    val videoInput: Boolean? = null,
)

internal object ChannelParameters {
    private fun levels(vararg values: String) = RemoteModelReasoning(
        supported = true, style = "top_enum", field = "reasoning_effort", tiers = values.toList(),
        canDisable = "none" in values, disableMode = if ("none" in values) "tier_none" else "",
        offTier = values.first { it != "none" },
    )

    private val all = levels("none", "minimal", "low", "medium", "high", "xhigh", "max")
    private val switch = RemoteModelReasoning(
        supported = true, style = "switch", field = "chat_template_kwargs.enable_thinking",
        switchField = "chat_template_kwargs.enable_thinking", canDisable = true, disableMode = "switch",
    )
    private val always = RemoteModelReasoning(true, "always")
    private val withBudget = switch.copy(budgetField = "reasoning_budget", budgetMax = 32768)
    private val nvidia = mapOf(
        "minimaxai/minimax-m3.1-flash" to ParsedModelMeta(1000000, vision = true, reasoningSpec = levels("low", "medium", "high", "xhigh", "max")),
        "nvidia/nemotron-3-nano-omni-30b-a3b-reasoning" to ParsedModelMeta(reasoningSpec = withBudget),
        "moonshotai/kimi-k3.1-pro" to ParsedModelMeta(1048576, vision = true, reasoningSpec = levels("low", "high", "max")),
        "nvidia/nemotron-3.5-super-vl-120b-a12b" to ParsedModelMeta(maxOutputTokens = 131072, reasoningSpec = levels("none", "low", "high")),
        "nvidia/nemotron-3-ultra-550b-a55b" to ParsedModelMeta(maxOutputTokens = 32768, reasoningSpec = levels("none", "medium", "high")),
        "nvidia/nemotron-3.5-bolt-e4b" to ParsedModelMeta(maxOutputTokens = 65536, reasoningSpec = switch),
        "nvidia/nemotron-3.5-lightning-30b-a3b" to ParsedModelMeta(maxOutputTokens = 32768, reasoningSpec = withBudget),
        "poolside/laguna-xs-2.1" to ParsedModelMeta(maxOutputTokens = 16384),
        "stepfun-ai/step-5-preview" to ParsedModelMeta(1048576, 1048576, reasoningSpec = always),
        "thinkingmachines/inkling-2-mini" to ParsedModelMeta(1048576, vision = true, reasoningSpec = all),
        "thinkingmachines/inkling-2-small" to ParsedModelMeta(1048576, 131072, vision = true, reasoningSpec = all),
        "z-ai/glm-5.3-flash" to ParsedModelMeta(1048576, vision = true, reasoningSpec = levels("low", "high", "max")),
        "qwen/qwen4-35b-a3b" to ParsedModelMeta(1048576, 1048576, vision = true, reasoningSpec = switch),
    )
    private val amd = mapOf(
        "DeepSeek-V4-Flash" to ParsedModelMeta(1048576, vision = false, reasoningSpec = all),
        "DeepSeek-V4.1-Flash" to ParsedModelMeta(1048576, vision = true, reasoningSpec = all),
        "Qwen4-35B-A3B" to ParsedModelMeta(524288, vision = false, reasoningSpec = all),
        "Qwen3.8-27B" to ParsedModelMeta(262144, vision = true, reasoningSpec = levels("none", "low", "medium", "xhigh")),
        "Qwen3.8-Flash-Next" to ParsedModelMeta(262144, vision = false, reasoningSpec = all),
        "Hy4.1-flash" to ParsedModelMeta(1048320, vision = true, reasoningSpec = levels("none", "medium", "high", "xhigh", "max")),
        "GLM-5.3-Flash" to ParsedModelMeta(262144, reasoningSpec = levels("low", "medium", "high")),
        "Gemma-4-31B-IT" to ParsedModelMeta(262144, vision = true, reasoningSpec = switch),
        "MiniCPM-V-4.7-1B" to ParsedModelMeta(262144, vision = true, reasoningSpec = switch),
        "MiniCPM-V-4.7-35B-A3B" to ParsedModelMeta(262144, vision = true, reasoningSpec = switch),
        "MiniCPM5-2B" to ParsedModelMeta(131072, vision = false, reasoning = false),
        "ROCm-Handbook-27B" to ParsedModelMeta(262144, vision = true, reasoning = false),
        "MiMo-V2.6-Flash" to ParsedModelMeta(1048576, vision = true, reasoningSpec = always),
        "Muse-Glimmer-1.5-30B" to ParsedModelMeta(
            1048576, vision = true,
            reasoningSpec = levels("minimal", "low", "medium", "high", "xhigh", "max").copy(
                canDisable = false, disableMode = "", offTier = "low",
            ),
        ),
    )
    private val agnes = mapOf(
        "agnes-2.5-flash" to ParsedModelMeta(524288, 65536, vision = true, reasoningSpec = switch),
        "agnes-2.5-pro" to ParsedModelMeta(1048576, 65536, vision = true, reasoningSpec = switch),
        "agnes-2.5-pro-beta" to ParsedModelMeta(1048576, 65536, vision = true, reasoningSpec = switch),
        "agnes-2.5-pro-theta" to ParsedModelMeta(vision = true, reasoningSpec = switch),
        "agnes-3.0-flash" to ParsedModelMeta(524288, 65536, vision = true, reasoningSpec = switch),
        "agnes-3.0-pro" to ParsedModelMeta(1048576, 262144, vision = true, reasoningSpec = switch),
    )

    fun lookup(provider: ProviderConfig?, model: String): ParsedModelMeta? {
        if (provider == null) return null
        val id = model.removePrefix(provider.upstreamModelStripPrefix.trim())
        return when (LegacyBridge.officialChannel(provider)) {
            "nvidia" -> nvidia[id]
            "amd" -> amd[id]
            "agnes" -> agnes[id]
            else -> null
        }
    }
}

internal fun ModelCapabilityRecord.effective(provider: ProviderConfig?): ModelCapabilityRecord {
    val manual = source == "manual"
    val profile = if (manual) null else ChannelParameters.lookup(provider, modelId)
    val unsupported = profile?.reasoning == false ||
        (reasoning == false && (profile?.reasoningSpec == null || "reasoning" in upstreamFields))
    val spec = when {
        unsupported -> RemoteModelReasoning()
        "reasoningSpec" in upstreamFields -> reasoningSpec
        else -> profile?.reasoningSpec ?: reasoningSpec
    }?.let {
        if (it.style == "top_enum" && it.tiers.isEmpty()) it.copy(style = "unknown", canDisable = false, offTier = "") else it
    }
    val output = when {
        manual || "maxOutputTokens" in upstreamFields -> maxOutputTokens
        profile != null -> profile.maxOutputTokens
        source == "legacy" || source == "seed" -> null
        else -> maxOutputTokens
    }
    return copy(
        contextLength = if ("contextLength" in upstreamFields) contextLength else profile?.contextLength ?: contextLength,
        maxOutputTokens = output,
        vision = if ("vision" in upstreamFields) vision else profile?.vision ?: vision,
        reasoning = spec?.supported ?: reasoning,
        reasoningSpec = spec,
    )
}

object ModelMetaParser {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parseIds(protocol: ProtocolType, body: String): List<String> =
        ProtocolTranslator.parseModels(protocol, body).map { it.id }.filter { it.isNotBlank() }.distinct()

    fun parse(body: String, protocol: ProtocolType? = null): Map<String, ParsedModelMeta> {
        val root = runCatching { json.parseToJsonElement(body) }.getOrNull() ?: return emptyMap()
        val items: List<JsonObject> = when (root) {
            is JsonArray -> root.filterIsInstance<JsonObject>()
            is JsonObject -> {
                val arr = (root["data"] as? JsonArray) ?: (root["models"] as? JsonArray)
                arr?.filterIsInstance<JsonObject>().orEmpty()
            }
            else -> emptyList()
        }
        val out = LinkedHashMap<String, ParsedModelMeta>()
        for (item in items) {
            val rawId = item.string("id") ?: item.string("name") ?: item.string("model") ?: continue
            val id = if (protocol == ProtocolType.GEMINI) rawId.removePrefix("models/") else rawId
            out[id] = parseItem(item, id, protocol)
        }
        return out
    }

    private fun parseItem(item: JsonObject, id: String, protocol: ProtocolType?): ParsedModelMeta {
        val providers = (item["providers"] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
        val provider = providers.firstOrNull()
        val nested = listOfNotNull(
            item["top_provider"] as? JsonObject,
            item["meta"] as? JsonObject,
            item["limits"] as? JsonObject,
            item["details"] as? JsonObject,
            item["capabilities"] as? JsonObject,
            provider,
        )
        fun intAny(names: List<String>): Int? {
            for (name in names) {
                intOf(item, name)?.let { return it }
                nested.forEach { n -> intOf(n, name)?.let { return it } }
            }
            return null
        }
        val context = intAny(
            listOf(
                "context_length", "context_window", "max_context_length", "max_model_len",
                "n_ctx", "context_size",
            ),
        ) ?: if (protocol == null) intAny(listOf("max_input_tokens")) else null
        val maxInput = intAny(listOf("max_input_tokens", "input_token_limit", "inputTokenLimit"))
        val maxOutput = intAny(
            listOf("max_output_tokens", "max_completion_tokens", "max_output_length", "output_token_limit", "outputTokenLimit"),
        ) ?: if (protocol == ProtocolType.ANTHROPIC) intOf(item, "max_tokens") else null
        val inputs = collectInputModalities(item)
        val caps = (item["capabilities"] as? JsonObject) ?: JsonObject(emptyMap())
        fun boolAny(names: List<String>): Boolean? {
            for (name in names) {
                boolOf(item, name)?.let { return it }
                nested.forEach { n -> boolOf(n, name)?.let { return it } }
            }
            return null
        }
        val tools = boolAny(
            listOf("supports_tools", "supports_function_calling", "function_calling", "tool_use", "tools"),
        ) ?: boolOf(caps, "tools") ?: boolOf(caps, "function_calling")
        val modelType = item.string("model_type")?.lowercase().orEmpty()
        val visionType = modelType in setOf("vlm", "vision", "multimodal", "image-text-to-text")
        val vision = boolAny(listOf("supports_vision", "vision", "image_input", "supports_image_input"))
            ?: caps.supports("image_input")
            ?: when {
                inputs.isNotEmpty() -> inputs.any { it.contains("image") || it == "vision" }
                visionType -> true
                else -> null
            }
        val params = buildSet {
            listOfNotNull(item["supported_parameters"], provider?.get("supported_parameters")).forEach { arr ->
                (arr as? JsonArray)?.forEach { el ->
                    (el as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }?.let(::add)
                }
            }
        }
        val spec = parseReasoningSpec(item, params)
            ?: if (protocol == ProtocolType.ANTHROPIC) anthropicReasoning(caps) else null
        val reasoning = boolAny(
            listOf("supports_reasoning", "reasoning", "thinking", "supports_thinking", "reasoning_content"),
        ) ?: spec?.supported
        val aliases = LinkedHashSet<String>()
        fun collectAliases(obj: JsonObject) {
            (obj["aliases"] as? JsonArray)?.forEach { el ->
                (el as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() && it != id }?.let(aliases::add)
            }
            obj.string("alias")?.takeIf { it != id }?.let(aliases::add)
        }
        collectAliases(item)
        providers.forEach(::collectAliases)
        return ParsedModelMeta(
            contextLength = context,
            maxOutputTokens = maxOutput,
            maxInputTokens = maxInput,
            tools = tools,
            vision = vision,
            audioInput = boolAny(listOf("supports_audio_input", "audio_input")) ?: boolOf(caps, "audio_input")
                ?: inputs.takeIf { it.isNotEmpty() }?.any { it == "audio" || it == "input_audio" },
            videoInput = boolAny(listOf("supports_video_input", "video_input")) ?: boolOf(caps, "video_input")
                ?: inputs.takeIf { it.isNotEmpty() }?.any { it == "video" || it == "video_url" },
            reasoning = reasoning,
            reasoningSpec = if (reasoning == false) RemoteModelReasoning() else spec,
            aliases = aliases.toList(),
            streaming = boolAny(listOf("supports_streaming", "streaming", "supports_stream")),
            jsonOutput = boolAny(listOf("json_output", "supports_json_output", "supports_json_object")),
            structuredOutputs = boolAny(listOf("structured_outputs", "supports_structured_output", "supports_structured_outputs", "supports_json_schema"))
                ?: caps.supports("structured_outputs"),
            toolChoice = boolAny(listOf("supports_forced_tool_use", "supports_tool_choice", "tool_choice"))
                ?: true.takeIf { "tool_choice" in params },
            parallelTools = boolAny(listOf("parallelToolCalls", "parallel_tool_calls", "supports_parallel_tool_calls"))
                ?: true.takeIf { "parallel_tool_calls" in params },
            topP = boolAny(listOf("supports_top_p")) ?: true.takeIf { "top_p" in params },
            stopSequences = boolAny(listOf("supports_stop", "supports_stop_sequences"))
                ?: true.takeIf { "stop" in params || "stop_sequences" in params },
        )
    }

    private fun JsonObject.supports(name: String): Boolean? =
        (this[name] as? JsonObject)?.let { boolOf(it, "supported") }

    private fun anthropicReasoning(caps: JsonObject): RemoteModelReasoning? {
        if (caps.supports("thinking") == false) return RemoteModelReasoning()
        val types = (caps["thinking"] as? JsonObject)?.get("types") as? JsonObject
        val adaptive = types?.supports("adaptive")
        val fixed = types?.supports("enabled") == true
        val canDisable = types?.supports("disabled") == true
        val effort = (caps["effort"] as? JsonObject)?.takeUnless { caps.supports("effort") == false }
        val tiers = listOf("low", "medium", "high", "xhigh", "max").filter { effort?.supports(it) == true }
        if (adaptive != true && !fixed && tiers.isEmpty()) {
            return if (caps.supports("thinking") == true) RemoteModelReasoning(true, "unknown", adaptive = adaptive) else null
        }
        return RemoteModelReasoning(
            supported = true, style = if (tiers.isEmpty()) "switch" else "top_enum",
            field = if (tiers.isEmpty()) "thinking.type" else "output_config.effort",
            tiers = tiers, canDisable = canDisable, disableMode = if (canDisable) "switch" else "",
            switchField = "thinking.type", budgetField = if (fixed) "thinking.budget_tokens" else "",
            adaptive = adaptive,
        )
    }

    private fun parseReasoningSpec(item: JsonObject, params: Set<String>): RemoteModelReasoning? {
        val r = item["reasoning"] as? JsonObject
        if (r != null) {
            val wrapper = r.string("wrapper")?.trim().orEmpty()
            val rawField = r.string("field") ?: r.string("param") ?: ""
            val field = if (wrapper.isNotEmpty() && rawField.isNotEmpty()) "$wrapper.$rawField" else rawField
            val disable = boolOf(r, "can_disable") ?: boolOf(r, "canDisable")
            val tiers = stringListOf(r["values"] as? JsonArray).ifEmpty { stringListOf(r["tiers"] as? JsonArray) }
                .map { it.lowercase() }.distinct().filterNot { disable == false && it == "none" }
            val style = when {
                boolOf(r, "supported") == false -> "none"
                tiers.isNotEmpty() -> "top_enum"
                field.contains("enable_thinking") || wrapper.isNotEmpty() -> "switch"
                else -> r.string("style")?.lowercase() ?: "unknown"
            }
            val canDisable = disable ?: when {
                style == "top_enum" -> "none" in tiers || (field.contains("enable_thinking") || wrapper.isNotEmpty())
                style == "switch" -> true
                else -> false
            }
            val offTier = if (style == "top_enum") tiers.filter { it != "none" }.minByOrNull {
                com.abzmdbzb.chat.core.model.ReasoningResolver.tierRank(it).let { rank -> if (rank < 0) 99 else rank }
            }.orEmpty() else ""
            val budgetMax = intOf(r, "max_budget") ?: intOf(r, "budget_max") ?: 0
            return RemoteModelReasoning(
                supported = style != "none",
                style = style,
                field = field,
                tiers = tiers,
                canDisable = canDisable,
                disableMode = when {
                    style == "top_enum" && "none" in tiers -> "tier_none"
                    canDisable -> "switch"
                    else -> ""
                },
                offTier = offTier,
                switchField = r.string("switch_field") ?: if (field.contains("enable_thinking")) field else "",
                adaptive = boolOf(r, "adaptive"),
                budgetField = r.string("budget_field").orEmpty(),
                budgetMax = budgetMax,
                note = r.string("note").orEmpty(),
            )
        }
        val providers = (item["providers"] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
        val provider = providers.firstOrNull()
        val efforts = listOfNotNull(
            provider?.get("reasoningEfforts"), provider?.get("reasoning_efforts"),
            item["reasoningEfforts"], item["reasoning_efforts"],
        ).flatMap { stringListOf(it as? JsonArray) }
            .map { it.lowercase() }
            .distinct()
        if (efforts.isNotEmpty()) {
            val canDisable = "none" in efforts
            val offTier = efforts.filter { it != "none" }.minByOrNull { tier ->
                com.abzmdbzb.chat.core.model.ReasoningResolver.tierRank(tier).let { rank -> if (rank < 0) 99 else rank }
            }.orEmpty()
            return RemoteModelReasoning(
                supported = true,
                style = "top_enum",
                field = "reasoning_effort",
                tiers = efforts,
                canDisable = canDisable,
                disableMode = if (canDisable) "tier_none" else "",
                offTier = offTier,
                note = "档位来自上游 reasoningEfforts",
            )
        }
        if ("reasoning_effort" in params) {
            return RemoteModelReasoning(
                supported = true,
                style = "top_enum",
                field = "reasoning_effort",
                note = "上游声明支持 reasoning_effort，未公布可选档位",
            )
        }
        if (boolOf(item, "supports_thinking") == true || boolOf(item, "thinking") == true) {
            return RemoteModelReasoning(
                supported = true,
                style = "top_enum",
                field = "reasoning_effort",
                note = "上游声明支持思考（supports_thinking），未公布可选档位",
            )
        }
        return null
    }

    private fun stringListOf(arr: JsonArray?): List<String> =
        arr?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }.orEmpty()

    private fun collectInputModalities(item: JsonObject): List<String> {
        val result = ArrayList<String>()
        fun collectFrom(obj: JsonObject, key: String) {
            val arr = obj[key] as? JsonArray ?: return
            arr.forEach { el -> (el as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase()?.let { result.add(it) } }
        }
        val arch = item["architecture"] as? JsonObject
        if (arch != null) {
            collectFrom(arch, "input_modalities")
            collectFrom(arch, "modalities")
        }
        val modalities = item["modalities"] as? JsonObject
        if (modalities != null) collectFrom(modalities, "input")
        collectFrom(item, "input_modalities")
        val caps = item["capabilities"] as? JsonObject
        if (caps != null) collectFrom(caps, "input_modalities")
        return result
    }

    private fun intOf(obj: JsonObject, name: String): Int? {
        val p = obj[name] as? JsonPrimitive ?: return null
        if (p.isString) {
            val parsed = p.contentOrNull?.trim()?.toLongOrNull()
            return parsed?.takeIf { it > 0 }?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt()
        }
        val v = p.longOrNull ?: p.doubleOrNull?.toLong()
        return v?.takeIf { it > 0 }?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt()
    }

    private fun boolOf(obj: JsonObject, name: String): Boolean? {
        val p = obj[name] as? JsonPrimitive ?: return null
        if (p.isString) return null
        return p.booleanOrNull
    }

    private fun JsonObject.string(name: String): String? =
        (this[name] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

    /** 从模型 ID 推断能力（官方文档/元数据缺失时的保守回退）。 */
    fun heuristicFromId(id: String): ParsedModelMeta {
        val l = id.lowercase()
        val vision = listOf(
            "-vl", "/vl", "_vl", "vision", "llava", "omni", "pixtral", "gemma-3", "gemma3",
            "qvq", "internvl", "minicpm-v", "glm-4v", "glm-4.5v", "glm-5v", "-4v", "-4.5v",
            "qwen2.5-vl", "qwen3-vl", "deepseek-vl", "vlm",
        ).any { l.contains(it) }
        val reasoning = listOf(
            "deepseek-r", "qwq", "reasoning", "thinking", "magistral", "glm-z1",
            "/r1", "-r1", "o1-", "o3-", "o4-mini", "kimi-k2-thinking",
        ).any { l.contains(it) }
        return ParsedModelMeta(vision = vision.takeIf { it }, reasoning = reasoning.takeIf { it })
    }
}

// ---------------------------------------------------------------------------
// 能力自学习：上游反复明确拒绝某项能力 → 记为不支持；成功使用 → 复位
// ---------------------------------------------------------------------------

object CapabilityLearner {
    private val NO_SUPPORT_INPUT = Regex("does\\s+not\\s+support\\s+([a-z0-9_\\- ]{2,20}?)\\s+input", RegexOption.IGNORE_CASE)
    private val NO_SUPPORT_TOOL = Regex(
        "(?:tool[\\s_\\-]?(?:call(?:ing)?|use)?|function[\\s_\\-]?call(?:ing)?)[^.\\n]{0,40}?(?:is|are)\\s+not\\s+supported" +
            "|does\\s+not\\s+support\\s+(?:tool|tools|tool\\s+use|tool\\s+calling|function\\s+calling)",
        RegexOption.IGNORE_CASE,
    )
    private val NO_SUPPORT_PARAM = Regex("['\"`](image_url|video_url|input_audio|tools)['\"`]\\s+is\\s+not\\s+supported", RegexOption.IGNORE_CASE)
    private val KIND_MAP = mapOf(
        "image" to "vision", "images" to "vision", "image_url" to "vision", "image input" to "vision",
        "vision" to "vision", "picture" to "vision",
        "video" to "video", "videos" to "video", "video_url" to "video",
        "audio" to "audio", "audios" to "audio", "input_audio" to "audio",
    )
    const val DENIAL_THRESHOLD = 3
    const val DENIAL_WINDOW_MS = 24L * 3600 * 1000
    const val LEARNED_TTL_MS = 7L * 24 * 3600 * 1000

    /** 只认明确的能力拒绝文案，猜不到时返回 null。 */
    fun detectDenialKind(errorText: String): String? {
        val t = errorText.trim()
        if (t.isEmpty()) return null
        NO_SUPPORT_INPUT.find(t)?.let { m ->
            val w = m.groupValues[1].trim().lowercase()
            KIND_MAP[w]?.let { return it }
        }
        if (listOf("tool_choice", "parallel_tool_calls", "disable_parallel_tool_use", "parallel tool", "forced tool")
                .any { t.contains(it, ignoreCase = true) }) return null
        if (NO_SUPPORT_TOOL.containsMatchIn(t)) return "tools"
        NO_SUPPORT_PARAM.find(t)?.let { m ->
            val p = m.groupValues[1].lowercase()
            if (p == "tools") return "tools"
            KIND_MAP[p]?.let { return it }
        }
        return null
    }

    /** 检测参数不兼容提示（用于在错误文案中提示已学习到的限制）。 */
    fun detectParamHint(errorText: String): String? {
        val t = errorText.lowercase()
        return when {
            t.contains("max_tokens") && (t.contains("not supported") || t.contains("unsupported")) -> "max_tokens"
            t.contains("temperature") && (t.contains("not supported") || t.contains("unsupported") || t.contains("range")) -> "temperature"
            t.contains("top_p") && (t.contains("not supported") || t.contains("unsupported") || t.contains("range")) -> "top_p"
            else -> null
        }
    }
}

// ---------------------------------------------------------------------------
// SMTP 邮件通知（纯 JDK Socket 实现，支持 STARTTLS / SSL / AUTH LOGIN/PLAIN）
// ---------------------------------------------------------------------------

data class SmtpConfig(
    val host: String = "",
    val port: Int = 587,
    val user: String = "",
    val password: String = "",
    val from: String = "",
    val recipient: String = "",
    /** starttls / ssl / none */
    val security: String = "starttls",
) {
    val configured: Boolean get() = host.isNotBlank() && recipients().isNotEmpty()

    /** 收件邮箱未填时回退到 SMTP 账号本身（与旧网关 NEW_MODEL_NOTIFY_EMAIL 回退 SMTP_USER 保持一致）。 */
    fun recipients(): List<String> {
        val explicit = recipient.split(',', ';', '\n').map { it.trim() }.filter { it.isNotEmpty() }
        if (explicit.isNotEmpty()) return explicit
        return user.split(',', ';', '\n').map { it.trim() }.filter { it.isNotEmpty() }
    }

    fun sender(): String = from.trim().ifBlank { user.trim().ifBlank { "abzmdbzb-gateway@localhost" } }
}

class SmtpNotifier {
    suspend fun send(cfg: SmtpConfig, subject: String, body: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching { sendBlocking(cfg, subject, body) }
    }

    private fun sendBlocking(cfg: SmtpConfig, subject: String, body: String) {
        require(cfg.host.isNotBlank()) { "未配置 SMTP 服务器" }
        val recipients = cfg.recipients()
        require(recipients.isNotEmpty()) { "未配置收件邮箱" }
        val port = cfg.port.coerceIn(1, 65535)
        val security = cfg.security.trim().lowercase()
        val sender = cfg.sender()

        var socket: Socket = Socket()
        socket.connect(InetSocketAddress(cfg.host, port), 10_000)
        socket.soTimeout = 15_000
        if (security == "ssl") {
            socket = upgradeTls(socket, cfg.host, port)
        }
        var reader: BufferedReader = socket.getInputStream().bufferedReader(Charsets.UTF_8)
        var writer: BufferedWriter = socket.getOutputStream().bufferedWriter(Charsets.UTF_8)

        fun readReply(): String {
            val sb = StringBuilder()
            while (true) {
                val line = reader.readLine() ?: throw IllegalStateException("SMTP 服务器提前断开连接")
                sb.appendLine(line)
                if (line.length < 4 || line[3] != '-') break
            }
            return sb.toString().trim()
        }
        fun expect(code: Int, stage: String): String {
            val reply = readReply()
            val actual = reply.take(3).toIntOrNull() ?: -1
            if (actual != code) throw IllegalStateException("SMTP $stage 失败：${reply.lineSequence().firstOrNull()?.take(160).orEmpty()}")
            return reply
        }
        fun cmd(line: String, code: Int, stage: String): String {
            writer.write(line)
            writer.write("\r\n")
            writer.flush()
            return expect(code, stage)
        }

        try {
            expect(220, "握手")
            var ehlo = cmd("EHLO abzmdbzb-gateway", 250, "EHLO")
            if (security == "starttls") {
                if (!ehlo.uppercase().contains("STARTTLS")) throw IllegalStateException("SMTP 服务器不支持 STARTTLS，请改用 SSL 或关闭加密")
                cmd("STARTTLS", 220, "STARTTLS")
                socket = upgradeTls(socket, cfg.host, port)
                reader = socket.getInputStream().bufferedReader(Charsets.UTF_8)
                writer = socket.getOutputStream().bufferedWriter(Charsets.UTF_8)
                ehlo = cmd("EHLO abzmdbzb-gateway", 250, "EHLO(TLS)")
            }
            if (cfg.user.isNotBlank()) {
                val caps = ehlo.uppercase()
                if (caps.contains("PLAIN") && !caps.contains("LOGIN")) {
                    val token = Base64.getEncoder().encodeToString("\u0000${cfg.user}\u0000${cfg.password}".toByteArray(Charsets.UTF_8))
                    cmd("AUTH PLAIN $token", 235, "AUTH PLAIN")
                } else {
                    cmd("AUTH LOGIN", 334, "AUTH LOGIN")
                    cmd(Base64.getEncoder().encodeToString(cfg.user.toByteArray(Charsets.UTF_8)), 334, "AUTH 用户名")
                    cmd(Base64.getEncoder().encodeToString(cfg.password.toByteArray(Charsets.UTF_8)), 235, "AUTH 密码")
                }
            }
            cmd("MAIL FROM:<$sender>", 250, "MAIL FROM")
            for (rcpt in recipients) cmd("RCPT TO:<$rcpt>", 250, "RCPT TO")
            cmd("DATA", 354, "DATA")

            val date = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss Z", Locale.US).format(Date())
            val subjectEncoded = "=?UTF-8?B?${Base64.getEncoder().encodeToString(subject.toByteArray(Charsets.UTF_8))}?="
            val bodyB64 = wrapBase64(Base64.getEncoder().encodeToString(body.toByteArray(Charsets.UTF_8)), 76)
            val message = buildString {
                append("From: <$sender>\r\n")
                append("To: ${recipients.joinToString(", ") { "<$it>" }}\r\n")
                append("Subject: $subjectEncoded\r\n")
                append("Date: $date\r\n")
                append("MIME-Version: 1.0\r\n")
                append("Content-Type: text/plain; charset=UTF-8\r\n")
                append("Content-Transfer-Encoding: base64\r\n")
                append("\r\n")
                append(bodyB64)
                append("\r\n")
            }
            writer.write(message)
            writer.write(".\r\n")
            writer.flush()
            expect(250, "发送邮件内容")
            runCatching {
                writer.write("QUIT\r\n")
                writer.flush()
                readReply()
            }
        } finally {
            runCatching { socket.close() }
        }
    }

    private fun upgradeTls(socket: Socket, host: String, port: Int): SSLSocket {
        val ssl = SSLContext.getDefault().socketFactory.createSocket(socket, host, port, true) as SSLSocket
        ssl.soTimeout = 15_000
        ssl.startHandshake()
        return ssl
    }

    private fun wrapBase64(raw: String, width: Int): String {
        if (raw.isEmpty()) return ""
        val sb = StringBuilder()
        var i = 0
        while (i < raw.length) {
            val end = minOf(i + width, raw.length)
            sb.append(raw, i, end)
            if (end < raw.length) sb.append("\r\n")
            i = end
        }
        return sb.toString()
    }
}

/** 当前时间格式（通知正文用）。 */
internal fun formatTime(ms: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(Date(ms))

internal fun nowSec(): Long = nowMillis() / 1000