package com.abzmdbzb.chat.core.protocol

import com.abzmdbzb.chat.core.model.KeyConfig
import com.abzmdbzb.chat.core.model.ProviderConfig
import com.abzmdbzb.chat.core.model.ProtocolType
import com.abzmdbzb.chat.core.model.ReasoningDirective
import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.Role
import com.abzmdbzb.chat.model.UsageInfo
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** 内部统一（OpenAI 风格）的流式增量。 */
data class ChatDelta(
    val content: String = "",
    val reasoning: String = "",
    val finishReason: String? = null,
    val usage: UsageInfo? = null,
    /** 工具调用增量：OpenAI/Anthropic 按 index 分片返回，Gemini/Ollama 一次性返回完整调用 */
    val toolCalls: List<ToolCallDelta> = emptyList(),
    val attemptId: String = "",
    val actualModel: String = "",
)

/** 工具调用增量：id/name/arguments 都可能分片到达，由调用方按 index 累积拼接。 */
data class ToolCallDelta(
    val index: Int,
    val id: String = "",
    val name: String = "",
    val arguments: String = "",
)

/** 发送给模型的工具声明（JSON Schema 描述参数）。 */
data class ToolSpec(
    val name: String,
    val description: String,
    val parameters: JsonObject,
)

data class BuiltRequest(
    val url: String,
    val headers: Map<String, String>,
    val body: String,
)

data class SimpleHttpRequest(
    val url: String,
    val headers: Map<String, String>,
)

data class ModelInfo(
    val id: String,
    val ownedBy: String = "",
)

class ProtocolException(message: String) : Exception(message)

/** 一条流内的解析状态（跨行保存）。 */
class StreamParseState {
    var sawDone: Boolean = false
    var finished: Boolean = false
    var anthropicInputTokens: Int = 0
    var anthropicCachedTokens: Int = 0
    /** Gemini / Ollama 的工具调用没有 index 字段，用自增序号区分 */
    var toolSeq: Int = 0
}

/**
 * 多协议转换器：Abzmdbzb 网关 translator.py 的 Kotlin 核心移植。
 *
 * 内部统一使用 OpenAI Chat Completions 语义（messages + 流式 delta + usage），
 * 按上游协议（OpenAI / Anthropic / Gemini / Ollama）转换请求与响应。
 */
object ProtocolTranslator {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private fun trimBase(provider: ProviderConfig): String = provider.baseUrl.trim().trimEnd('/')

    /** 归一化思考程度；保留各模型真实档位（minimal/xhigh/max），auto 返回空串（不传参）。 */
    fun normalizeReasoningEffort(raw: String?): String {
        val v = raw?.trim()?.lowercase().orEmpty()
        return when (v) {
            "", "auto" -> ""
            "off", "disabled" -> "none"
            "none", "minimal", "low", "medium", "high", "xhigh", "max" -> v
            else -> ""
        }
    }

    private fun anthropicThinkingBudget(effort: String, directive: ReasoningDirective?): Int {
        directive?.budget?.takeIf { it > 0 }?.let { return it }
        if (directive?.enableThinking == false) return 0
        return when (effort) {
            "minimal" -> 512
            "low" -> 1024
            "medium" -> 4096
            "high" -> 8192
            "xhigh" -> 16384
            "max" -> 32768
            else -> if (directive?.enableThinking == true) 4096 else 0
        }
    }

    // ------------------------------------------------------------------
    // 请求构造
    // ------------------------------------------------------------------

    fun buildChatRequest(
        provider: ProviderConfig,
        key: KeyConfig,
        model: String,
        messages: List<ChatMessage>,
        stream: Boolean = true,
        systemPrompt: String = "",
        temperature: Float? = null,
        tools: List<ToolSpec> = emptyList(),
        maxTokens: Int? = null,
        reasoningEffort: String? = null,
        reasoningDirective: ReasoningDirective? = null,
    ): BuiltRequest {
        val effort = normalizeReasoningEffort(
            reasoningDirective?.effort?.let { normalizeReasoningEffort(it).ifEmpty { it } } ?: reasoningEffort,
        )
        val system = buildString {
            if (systemPrompt.isNotBlank()) append(systemPrompt.trim())
            messages.filter { it.role == Role.SYSTEM }.forEach {
                if (isNotEmpty()) append("\n\n")
                append(it.content)
            }
        }
        val chatMessages = messages.filter { it.role != Role.SYSTEM }
        val stripPrefix = provider.upstreamModelStripPrefix.trim()
        val wireModel = if (stripPrefix.isNotEmpty() && model.startsWith(stripPrefix)) {
            model.removePrefix(stripPrefix)
        } else {
            model
        }

        return when (provider.protocol) {
            ProtocolType.OPENAI -> {
                val arr = buildJsonArray {
                    if (system.isNotBlank()) addJsonObject {
                        put("role", "system")
                        put("content", system)
                    }
                    chatMessages.forEachIndexed { idx, m ->
                        addJsonObject {
                            put("role", m.role.openAiName())
                            val userImages = userImageBase64(m)
                            val userAudios = userAudioAttachments(m)
                            val userVideos = m.attachments.filter { it.kind == "video" && it.videoBase64.isNotBlank() &&
                                (model == "nvidia/nemotron-3-nano-omni-30b-a3b-reasoning" ||
                                    (it.videoTargetModel.isNotBlank() && (it.videoTargetModel == model || it.videoTargetModel.endsWith("/$model"))))
                            }
                            if (m.role == Role.USER && (userImages.isNotEmpty() || userAudios.isNotEmpty() || userVideos.isNotEmpty())) {
                                putJsonArray("content") {
                                    val text = modelContent(m)
                                    if (text.isNotBlank()) addJsonObject {
                                        put("type", "text")
                                        put("text", text)
                                    }
                                    userImages.forEach { b64 ->
                                        addJsonObject {
                                            put("type", "image_url")
                                            putJsonObject("image_url") { put("url", "data:image/png;base64,$b64") }
                                        }
                                    }
                                    // 原生支持音频输入的模型（如 omni 系列）直接接收 input_audio，不做本地转写
                                    userVideos.forEach { video ->
                                        addJsonObject {
                                            put("type", "video_url")
                                            putJsonObject("video_url") { put("url", "data:video/mp4;base64,${video.videoBase64}") }
                                        }
                                    }
                                    userAudios.forEach { audio ->
                                        addJsonObject {
                                            put("type", "input_audio")
                                            putJsonObject("input_audio") {
                                                put("data", audio.audioBase64)
                                                put("format", audioFormat(audio))
                                            }
                                        }
                                    }
                                }
                            } else {
                                put("content", modelContent(m))
                            }
                            if (m.role == Role.ASSISTANT && m.toolCalls.isNotEmpty()) {
                                // DeepSeek / Kimi / MiniMax 等思考模型在工具调用循环中需要带回 reasoning_content，
                                // 否则会丢失上一轮的思考状态，表现为工具选择变差或直接报缺少字段。
                                // OpenAI / Azure 官方接口不接受该扩展字段，对它们保持原始协议。
                                if (m.reasoning.isNotBlank() && !isOfficialOpenAiHost(provider.baseUrl)) {
                                    put("reasoning_content", m.reasoning)
                                }
                                putJsonArray("tool_calls") {
                                    m.toolCalls.forEach { tc ->
                                        addJsonObject {
                                            put("id", tc.id)
                                            put("type", "function")
                                            putJsonObject("function") {
                                                put("name", tc.name)
                                                put("arguments", tc.arguments.ifBlank { "{}" })
                                            }
                                        }
                                    }
                                }
                            }
                            if (m.role == Role.TOOL) {
                                put("tool_call_id", m.toolCallId)
                            }
                        }
                        if (m.role == Role.TOOL && isLastToolInRun(chatMessages, idx)) {
                            // OpenAI 的 tool 消息只支持文本：所有连续 tool 结果之后再追加一条带 image_url 的 user 消息
                            val withImages = trailingToolImages(chatMessages, idx)
                            if (withImages.isNotEmpty()) {
                                addJsonObject {
                                    put("role", "user")
                                    putJsonArray("content") {
                                        withImages.forEach { tm ->
                                            addJsonObject {
                                                put("type", "text")
                                                put("text", "工具 ${tm.toolName} 返回的屏幕截图：")
                                            }
                                            tm.imagesBase64.forEach { b64 ->
                                                addJsonObject {
                                                    put("type", "image_url")
                                                    putJsonObject("image_url") { put("url", "data:image/png;base64,$b64") }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                val body = buildJsonObject {
                    put("model", wireModel)
                    put("messages", arr)
                    put("stream", stream)
                    if (stream) putJsonObject("stream_options") { put("include_usage", true) }
                    if (temperature != null) put("temperature", temperature)
                    if (maxTokens != null && maxTokens > 0) put("max_tokens", maxTokens)
                    if (effort.isNotEmpty()) put("reasoning_effort", effort)
                    reasoningDirective?.enableThinking?.let { enabled ->
                        putJsonObject("chat_template_kwargs") { put("enable_thinking", enabled) }
                    }
                    reasoningDirective?.budget?.takeIf { it > 0 }?.let { put("reasoning_budget", it) }
                    if (tools.isNotEmpty()) {
                        putJsonArray("tools") {
                            tools.forEach { t ->
                                addJsonObject {
                                    put("type", "function")
                                    putJsonObject("function") {
                                        put("name", t.name)
                                        put("description", t.description)
                                        put("parameters", t.parameters)
                                    }
                                }
                            }
                        }
                    }
                }.toString()
                BuiltRequest(
                    url = "${trimBase(provider)}/chat/completions",
                    headers = mapOf(
                        "Content-Type" to "application/json",
                        "Authorization" to "Bearer ${key.apiKey}",
                    ),
                    body = body,
                )
            }

            ProtocolType.ANTHROPIC -> {
                val arr = buildJsonArray {
                    var i = 0
                    while (i < chatMessages.size) {
                        val m = chatMessages[i]
                        if (m.role == Role.TOOL) {
                            // 连续的 tool 结果合并为一条 user 消息的多个 tool_result 块
                            addJsonObject {
                                put("role", "user")
                                putJsonArray("content") {
                                    while (i < chatMessages.size && chatMessages[i].role == Role.TOOL) {
                                        val tm = chatMessages[i]
                                        addJsonObject {
                                            put("type", "tool_result")
                                            put("tool_use_id", tm.toolCallId)
                                            if (tm.imagesBase64.isEmpty()) {
                                                put("content", tm.content)
                                            } else {
                                                putJsonArray("content") {
                                                    addJsonObject {
                                                        put("type", "text")
                                                        put("text", tm.content)
                                                    }
                                                    tm.imagesBase64.forEach { b64 ->
                                                        addJsonObject {
                                                            put("type", "image")
                                                            putJsonObject("source") {
                                                                put("type", "base64")
                                                                put("media_type", "image/png")
                                                                put("data", b64)
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                        i++
                                    }
                                }
                            }
                            continue
                        }
                        addJsonObject {
                            put("role", if (m.role == Role.ASSISTANT) "assistant" else "user")
                            if (m.role == Role.ASSISTANT && m.toolCalls.isNotEmpty()) {
                                putJsonArray("content") {
                                    if (m.content.isNotBlank()) addJsonObject {
                                        put("type", "text")
                                        put("text", m.content)
                                    }
                                    m.toolCalls.forEach { tc ->
                                        addJsonObject {
                                            put("type", "tool_use")
                                            put("id", tc.id)
                                            put("name", tc.name)
                                            put("input", parseArgsObject(tc.arguments))
                                        }
                                    }
                                }
                            } else if (m.role == Role.USER && userImageBase64(m).isNotEmpty()) {
                                putJsonArray("content") {
                                    val text = modelContent(m)
                                    if (text.isNotBlank()) addJsonObject {
                                        put("type", "text")
                                        put("text", text)
                                    }
                                    userImageBase64(m).forEach { b64 ->
                                        addJsonObject {
                                            put("type", "image")
                                            putJsonObject("source") {
                                                put("type", "base64")
                                                put("media_type", "image/png")
                                                put("data", b64)
                                            }
                                        }
                                    }
                                }
                            } else {
                                put("content", modelContent(m))
                            }
                        }
                        i++
                    }
                }
                // 对齐 OpenCode 提示词缓存：system 与最近 2 条消息的最后一个内容块标 ephemeral
                val cachedMessages = JsonArray(arr.mapIndexed { idx, el ->
                    if (idx < arr.size - 2 || el !is JsonObject) return@mapIndexed el
                    val blocks = when (val content = el["content"]) {
                        is JsonArray -> content.toMutableList().also { list ->
                            val last = list.lastOrNull() as? JsonObject ?: return@mapIndexed el
                            list[list.lastIndex] = JsonObject(last.toMutableMap().apply {
                                put("cache_control", buildJsonObject { put("type", "ephemeral") })
                            })
                        }
                        is JsonPrimitive -> listOf(buildJsonObject {
                            put("type", "text")
                            put("text", content.content)
                            putJsonObject("cache_control") { put("type", "ephemeral") }
                        })
                        else -> return@mapIndexed el
                    }
                    JsonObject(el.toMutableMap().apply { put("content", JsonArray(blocks)) })
                })
                val body = buildJsonObject {
                    put("model", wireModel)
                    val thinkingBudget = anthropicThinkingBudget(effort, reasoningDirective)
                    val baseMaxTokens = maxTokens?.takeIf { it > 0 } ?: 4096
                    put("max_tokens", if (thinkingBudget > 0) maxOf(baseMaxTokens, thinkingBudget + 1024) else baseMaxTokens)
                    if (system.isNotBlank()) putJsonArray("system") {
                        addJsonObject {
                            put("type", "text")
                            put("text", system)
                            putJsonObject("cache_control") { put("type", "ephemeral") }
                        }
                    }
                    put("messages", cachedMessages)
                    put("stream", stream)
                    if (temperature != null && thinkingBudget == 0) put("temperature", temperature)
                    if (thinkingBudget > 0) {
                        putJsonObject("thinking") {
                            put("type", "enabled")
                            put("budget_tokens", thinkingBudget)
                        }
                    }
                    if (tools.isNotEmpty()) {
                        putJsonArray("tools") {
                            tools.forEach { t ->
                                addJsonObject {
                                    put("name", t.name)
                                    put("description", t.description)
                                    put("input_schema", t.parameters)
                                }
                            }
                        }
                    }
                }.toString()
                val base = trimBase(provider)
                val url = if (base.endsWith("/v1")) "$base/messages" else "$base/v1/messages"
                BuiltRequest(
                    url = url,
                    headers = mapOf(
                        "Content-Type" to "application/json",
                        "x-api-key" to key.apiKey,
                        "anthropic-version" to provider.anthropicVersion,
                    ),
                    body = body,
                )
            }

            ProtocolType.GEMINI -> {
                val contents = buildJsonArray {
                    var gi = 0
                    while (gi < chatMessages.size) {
                        val m = chatMessages[gi]
                        when (m.role) {
                            Role.ASSISTANT -> addJsonObject {
                                put("role", "model")
                                putJsonArray("parts") {
                                    if (m.content.isNotBlank()) addJsonObject { put("text", m.content) }
                                    m.toolCalls.forEach { tc ->
                                        addJsonObject {
                                            putJsonObject("functionCall") {
                                                put("name", tc.name)
                                                put("args", parseArgsObject(tc.arguments))
                                            }
                                        }
                                    }
                                }
                            }
                            Role.TOOL -> {
                                // 连续的 tool 结果合并为同一条 user content 的多个 functionResponse，截图 inlineData 一并放入该轮
                                val withImages = ArrayList<ChatMessage>()
                                addJsonObject {
                                    put("role", "user")
                                    putJsonArray("parts") {
                                        while (gi < chatMessages.size && chatMessages[gi].role == Role.TOOL) {
                                            val tm = chatMessages[gi]
                                            addJsonObject {
                                                putJsonObject("functionResponse") {
                                                    put("name", tm.toolName)
                                                    putJsonObject("response") { put("result", tm.content) }
                                                }
                                            }
                                            if (tm.imagesBase64.isNotEmpty()) withImages.add(tm)
                                            gi++
                                        }
                                        withImages.forEach { tm ->
                                            addJsonObject { put("text", "工具 ${tm.toolName} 返回的屏幕截图：") }
                                            tm.imagesBase64.forEach { b64 ->
                                                addJsonObject {
                                                    putJsonObject("inlineData") {
                                                        put("mimeType", "image/png")
                                                        put("data", b64)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                                continue
                            }
                            else -> addJsonObject {
                                put("role", "user")
                                val text = modelContent(m)
                                val images = userImageBase64(m)
                                putJsonArray("parts") {
                                    if (text.isNotBlank() || images.isEmpty()) addJsonObject { put("text", text) }
                                    images.forEach { b64 ->
                                        addJsonObject {
                                            putJsonObject("inlineData") {
                                                put("mimeType", "image/png")
                                                put("data", b64)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        gi++
                    }
                }
                val body = buildJsonObject {
                    if (system.isNotBlank()) {
                        putJsonObject("systemInstruction") {
                            putJsonArray("parts") { addJsonObject { put("text", system) } }
                        }
                    }
                    put("contents", contents)
                    val geminiBudget = anthropicThinkingBudget(effort, reasoningDirective)
                    if (temperature != null || (maxTokens != null && maxTokens > 0) || geminiBudget > 0 || effort.isNotEmpty()) {
                        putJsonObject("generationConfig") {
                            if (temperature != null) put("temperature", temperature)
                            if (maxTokens != null && maxTokens > 0) put("maxOutputTokens", maxTokens)
                            if (geminiBudget > 0 || effort.isNotEmpty() || reasoningDirective?.enableThinking != null) {
                                putJsonObject("thinkingConfig") {
                                    if (geminiBudget <= 0) {
                                        put("thinkingBudget", 0)
                                    } else {
                                        put("thinkingBudget", geminiBudget)
                                        put("includeThoughts", true)
                                    }
                                }
                            }
                        }
                    }
                    if (tools.isNotEmpty()) {
                        putJsonArray("tools") {
                            addJsonObject {
                                putJsonArray("functionDeclarations") {
                                    tools.forEach { t ->
                                        addJsonObject {
                                            put("name", t.name)
                                            put("description", t.description)
                                            put("parameters", t.parameters)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }.toString()
                val base = trimBase(provider).removeSuffix("/v1beta")
                val action = if (stream) {
                    "streamGenerateContent?alt=sse&key=${key.apiKey}"
                } else {
                    "generateContent?key=${key.apiKey}"
                }
                BuiltRequest(
                    url = "$base/v1beta/models/$wireModel:$action",
                    headers = mapOf("Content-Type" to "application/json"),
                    body = body,
                )
            }

            ProtocolType.OLLAMA -> {
                val arr = buildJsonArray {
                    if (system.isNotBlank()) addJsonObject {
                        put("role", "system")
                        put("content", system)
                    }
                    chatMessages.forEachIndexed { idx, m ->
                        addJsonObject {
                            put("role", m.role.openAiName())
                            put("content", modelContent(m))
                            if (m.role == Role.USER) {
                                val images = userImageBase64(m)
                                if (images.isNotEmpty()) putJsonArray("images") {
                                    images.forEach { add(JsonPrimitive(it)) }
                                }
                            }
                            if (m.role == Role.ASSISTANT && m.toolCalls.isNotEmpty()) {
                                putJsonArray("tool_calls") {
                                    m.toolCalls.forEach { tc ->
                                        addJsonObject {
                                            putJsonObject("function") {
                                                put("name", tc.name)
                                                put("arguments", parseArgsObject(tc.arguments))
                                            }
                                        }
                                    }
                                }
                            }
                            if (m.role == Role.TOOL && m.toolName.isNotBlank()) {
                                put("tool_name", m.toolName)
                            }
                        }
                        if (m.role == Role.TOOL && isLastToolInRun(chatMessages, idx)) {
                            val withImages = trailingToolImages(chatMessages, idx)
                            if (withImages.isNotEmpty()) {
                                addJsonObject {
                                    put("role", "user")
                                    put("content", withImages.joinToString("\n") { "工具 ${it.toolName} 返回的屏幕截图：" })
                                    putJsonArray("images") { withImages.forEach { tm -> tm.imagesBase64.forEach { add(JsonPrimitive(it)) } } }
                                }
                            }
                        }
                    }
                }
                val body = buildJsonObject {
                    put("model", wireModel)
                    put("messages", arr)
                    put("stream", stream)
                    if (effort.isNotEmpty() || reasoningDirective?.enableThinking != null) {
                        val think: Any = when {
                            reasoningDirective?.enableThinking != null -> reasoningDirective.enableThinking
                            effort == "none" || effort == "off" -> false
                            effort == "minimal" || effort == "low" -> "low"
                            effort == "medium" -> "medium"
                            else -> "high"
                        }
                        if (think is Boolean) put("think", think) else put("think", think.toString())
                    }
                    if (temperature != null || (maxTokens != null && maxTokens > 0)) {
                        putJsonObject("options") {
                            if (temperature != null) put("temperature", temperature)
                            if (maxTokens != null && maxTokens > 0) put("num_predict", maxTokens)
                        }
                    }
                    if (tools.isNotEmpty()) {
                        putJsonArray("tools") {
                            tools.forEach { t ->
                                addJsonObject {
                                    put("type", "function")
                                    putJsonObject("function") {
                                        put("name", t.name)
                                        put("description", t.description)
                                        put("parameters", t.parameters)
                                    }
                                }
                            }
                        }
                    }
                }.toString()
                BuiltRequest(
                    url = "${trimBase(provider)}/api/chat",
                    headers = mapOf("Content-Type" to "application/json"),
                    body = body,
                )
            }
        }
    }

    // ------------------------------------------------------------------
    // 流式解析
    // ------------------------------------------------------------------

    fun parseStreamLine(
        protocol: ProtocolType,
        rawLine: String,
        state: StreamParseState,
    ): List<ChatDelta> {
        val line = rawLine.trim()
        if (line.isEmpty()) return emptyList()
        if (state.finished && (line.startsWith("data:") || protocol == ProtocolType.OLLAMA)) {
            throw ProtocolException("模型结束后又返回数据")
        }
        return when (protocol) {
            ProtocolType.OPENAI -> parseOpenAiStreamLine(line, state)
            ProtocolType.ANTHROPIC -> parseAnthropicStreamLine(line, state)
            ProtocolType.GEMINI -> parseGeminiStreamLine(line, state)
            ProtocolType.OLLAMA -> parseOllamaStreamLine(line, state)
        }
    }

    private fun streamObject(payload: String): JsonObject = try {
        Json.parseToJsonElement(payload).jsonObject
    } catch (_: IllegalArgumentException) {
        throw ProtocolException("上游流式响应格式损坏")
    }

    private fun parseOpenAiStreamLine(line: String, state: StreamParseState): List<ChatDelta> {
        if (!line.startsWith("data:")) return emptyList()
        val payload = line.removePrefix("data:").trim()
        if (payload.isBlank()) return emptyList()
        if (payload == "[DONE]") {
            state.sawDone = true
            state.finished = true
            return emptyList()
        }
        val obj = streamObject(payload)
        obj["error"]?.takeIf { it !is JsonNull }?.let { throw ProtocolException(extractErrorText(it)) }
        val usage = (obj["usage"] as? JsonObject)?.toUsage()
        val choice = (obj["choices"] as? JsonArray)?.firstOrNull() as? JsonObject
            ?: return if (usage == null) emptyList() else listOf(ChatDelta(usage = usage))
        val delta = choice["delta"]?.let { it as? JsonObject }
        val content = delta?.str("content") ?: ""
        val reasoning = delta?.str("reasoning_content").takeIf { !it.isNullOrEmpty() } ?: delta?.str("reasoning") ?: ""
        val finish = choice.str("finish_reason").takeIf { it.isNotEmpty() }
        val toolCalls = (delta?.get("tool_calls") as? JsonArray)?.map { el ->
            val o = el as? JsonObject ?: throw ProtocolException("工具调用格式损坏")
            val fn = o["function"] as? JsonObject
            ToolCallDelta(
                index = (o["index"] as? JsonPrimitive)?.intOrNull ?: throw ProtocolException("工具分片缺少有效索引"),
                id = o.str("id"),
                name = fn?.str("name") ?: "",
                arguments = fn?.str("arguments") ?: "",
            )
        } ?: emptyList()
        if (content.isEmpty() && reasoning.isEmpty() && finish == null && usage == null && toolCalls.isEmpty()) return emptyList()
        return listOf(ChatDelta(content, reasoning, finish, usage, toolCalls))
    }

    private fun parseAnthropicStreamLine(line: String, state: StreamParseState): List<ChatDelta> {
        if (line.startsWith("event:") || line.startsWith(":")) return emptyList()
        if (!line.startsWith("data:")) return emptyList()
        val payload = line.removePrefix("data:").trim()
        val obj = streamObject(payload)
        return when (obj.str("type")) {
            "content_block_start" -> {
                val cb = obj["content_block"] as? JsonObject
                if (cb?.str("type") == "tool_use") {
                    listOf(
                        ChatDelta(
                            toolCalls = listOf(
                                ToolCallDelta(
                                    index = obj.int("index"),
                                    id = cb.str("id"),
                                    name = cb.str("name"),
                                    arguments = (cb["input"] as? JsonObject)?.takeIf { it.isNotEmpty() }?.toString().orEmpty(),
                                )
                            )
                        )
                    )
                } else emptyList()
            }
            "content_block_delta" -> {
                val delta = obj["delta"]?.let { it as? JsonObject } ?: return emptyList()
                when (delta.str("type")) {
                    "text_delta" -> listOf(ChatDelta(content = delta.str("text")))
                    "thinking_delta" -> listOf(ChatDelta(reasoning = delta.str("thinking")))
                    "input_json_delta" -> listOf(
                        ChatDelta(
                            toolCalls = listOf(
                                ToolCallDelta(
                                    index = obj.int("index"),
                                    arguments = delta.str("partial_json"),
                                )
                            )
                        )
                    )
                    else -> emptyList()
                }
            }
            "message_start" -> {
                val usage = obj["message"]?.let { it as? JsonObject }?.get("usage")?.let { it as? JsonObject }
                state.anthropicInputTokens = usage?.anthropicPromptTokens() ?: 0
                state.anthropicCachedTokens = usage?.anthropicCachedTokens() ?: 0
                emptyList()
            }
            "message_delta" -> {
                val delta = obj["delta"]?.let { it as? JsonObject }
                val finish = when (val stop = delta?.str("stop_reason")) {
                    "end_turn", "stop_sequence" -> "stop"
                    "max_tokens" -> "length"
                    "tool_use" -> "tool_calls"
                    "", null -> null
                    else -> stop
                }
                val out = obj["usage"]?.let { it as? JsonObject }?.int("output_tokens") ?: 0
                listOf(
                    ChatDelta(
                        finishReason = finish,
                        usage = UsageInfo(state.anthropicInputTokens, out, state.anthropicInputTokens + out, state.anthropicCachedTokens),
                    )
                )
            }
            "message_stop" -> {
                state.sawDone = true
                state.finished = true
                emptyList()
            }
            "error" -> {
                val err = obj["error"] ?: obj
                throw ProtocolException(extractErrorText(err))
            }
            else -> emptyList()
        }
    }

    private fun parseGeminiStreamLine(line: String, state: StreamParseState): List<ChatDelta> {
        if (!line.startsWith("data:")) return emptyList()
        val payload = line.removePrefix("data:").trim()
        if (payload.isEmpty() || payload == "[DONE]") return emptyList()
        val obj = streamObject(payload)
        obj["error"]?.takeIf { it !is JsonNull }?.let { throw ProtocolException(extractErrorText(it)) }
        val cand = obj["candidates"]?.let { it as? JsonArray }?.firstOrNull()?.let { it as? JsonObject } ?: return emptyList()
        val parts = cand["content"]?.let { it as? JsonObject }?.get("parts")?.let { it as? JsonArray } ?: emptyList()
        val content = StringBuilder()
        val reasoning = StringBuilder()
        val toolDeltas = ArrayList<ToolCallDelta>()
        parts.forEach { p ->
            val po = p as? JsonObject ?: return@forEach
            val text = po.str("text")
            if (text.isNotEmpty()) {
                if (po["thought"]?.let { (it as? JsonPrimitive)?.booleanOrNull } == true) {
                    reasoning.append(text)
                } else {
                    content.append(text)
                }
            }
            val fc = po["functionCall"] as? JsonObject
            if (fc != null) {
                val idx = state.toolSeq++
                toolDeltas.add(
                    ToolCallDelta(
                        index = idx,
                        id = "call_$idx",
                        name = fc.str("name"),
                        arguments = fc["args"]?.toString() ?: "{}",
                    )
                )
            }
        }
        val finish = when (val raw = cand.str("finishReason")) {
            "STOP" -> "stop"
            "MAX_TOKENS" -> "length"
            "", "FINISH_REASON_UNSPECIFIED" -> null
            else -> raw.lowercase()
        }
        val usage = obj["usageMetadata"]?.let { it as? JsonObject }?.toUsage()
        if (content.isEmpty() && reasoning.isEmpty() && finish == null && usage == null && toolDeltas.isEmpty()) return emptyList()
        return listOf(ChatDelta(content.toString(), reasoning.toString(), finish, usage, toolDeltas))
    }

    private fun parseOllamaStreamLine(line: String, state: StreamParseState): List<ChatDelta> {
        val obj = streamObject(line)
        obj["error"]?.takeIf { it !is JsonNull }?.let { throw ProtocolException(extractErrorText(it)) }
        val msg = obj["message"]?.let { it as? JsonObject }
        val content = msg?.str("content") ?: ""
        val thinking = msg?.str("thinking") ?: ""
        val toolDeltas = (msg?.get("tool_calls") as? JsonArray)?.mapNotNull { el ->
            val fn = (el as? JsonObject)?.get("function") as? JsonObject ?: return@mapNotNull null
            val idx = state.toolSeq++
            ToolCallDelta(
                index = idx,
                id = "call_$idx",
                name = fn.str("name"),
                arguments = fn["arguments"]?.toString() ?: "{}",
            )
        } ?: emptyList()
        val done = obj["done"]?.let { (it as? JsonPrimitive)?.booleanOrNull } ?: false
        if (done) {
            state.sawDone = true
            state.finished = true
        }
        val usage = if (done) {
            val p = obj.int("prompt_eval_count")
            val e = obj.int("eval_count")
            UsageInfo(p, e, p + e)
        } else null
        if (content.isEmpty() && thinking.isEmpty() && !done && toolDeltas.isEmpty()) return emptyList()
        val reason = if (!done) null else obj.str("done_reason").ifBlank { "stop" }
        return listOf(ChatDelta(content, thinking, reason, usage, toolDeltas))
    }

    // ------------------------------------------------------------------
    // 非流式响应解析
    // ------------------------------------------------------------------

    fun parseNonStreamResponse(protocol: ProtocolType, body: String): ChatDelta {
        val obj = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
            ?: throw ProtocolException("响应不是合法 JSON: ${body.take(200)}")
        obj["error"]?.takeIf { it !is JsonNull }?.let { throw ProtocolException(extractErrorText(it)) }
        return when (protocol) {
            ProtocolType.OPENAI -> {
                val choice = obj["choices"]?.let { it as? JsonArray }?.firstOrNull()?.let { it as? JsonObject }
                val msg = choice?.get("message")?.let { it as? JsonObject }
                ChatDelta(
                    content = msg?.str("content") ?: "",
                    reasoning = (msg?.str("reasoning_content") ?: "").ifEmpty { msg?.str("reasoning") ?: "" },
                    finishReason = choice?.str("finish_reason")?.takeIf { it.isNotEmpty() } ?: "stop",
                    usage = obj["usage"]?.let { it as? JsonObject }?.toUsage(),
                )
            }
            ProtocolType.ANTHROPIC -> {
                val content = StringBuilder()
                val reasoning = StringBuilder()
                obj["content"]?.let { it as? JsonArray }?.forEach { block ->
                    val bo = block as? JsonObject ?: return@forEach
                    when (bo.str("type")) {
                        "text" -> content.append(bo.str("text"))
                        "thinking" -> reasoning.append(bo.str("thinking"))
                    }
                }
                val u = obj["usage"]?.let { it as? JsonObject }
                ChatDelta(
                    content = content.toString(),
                    reasoning = reasoning.toString(),
                    finishReason = when (obj.str("stop_reason")) {
                        "max_tokens" -> "length"
                        "tool_use" -> "tool_calls"
                        else -> "stop"
                    },
                    usage = u?.toUsage(),
                )
            }
            ProtocolType.GEMINI -> {
                val cand = obj["candidates"]?.let { it as? JsonArray }?.firstOrNull()?.let { it as? JsonObject }
                val parts = cand?.get("content")?.let { it as? JsonObject }?.get("parts")?.let { it as? JsonArray } ?: emptyList()
                val content = StringBuilder()
                val reasoning = StringBuilder()
                parts.forEach { p ->
                    val po = p as? JsonObject ?: return@forEach
                    val text = po.str("text")
                    if (po["thought"]?.let { (it as? JsonPrimitive)?.booleanOrNull } == true) reasoning.append(text)
                    else content.append(text)
                }
                val um = obj["usageMetadata"]?.let { it as? JsonObject }
                ChatDelta(
                    content = content.toString(),
                    reasoning = reasoning.toString(),
                    finishReason = if (cand?.str("finishReason") == "MAX_TOKENS") "length" else "stop",
                    usage = um?.toUsage(),
                )
            }
            ProtocolType.OLLAMA -> {
                val msg = obj["message"]?.let { it as? JsonObject }
                val p = obj.int("prompt_eval_count")
                val e = obj.int("eval_count")
                ChatDelta(
                    content = msg?.str("content") ?: "",
                    reasoning = msg?.str("thinking") ?: "",
                    finishReason = "stop",
                    usage = UsageInfo(p, e, p + e),
                )
            }
        }
    }

    // ------------------------------------------------------------------
    // 模型列表
    // ------------------------------------------------------------------

    fun buildModelsRequest(provider: ProviderConfig, key: KeyConfig): SimpleHttpRequest {
        val base = trimBase(provider)
        return when (provider.protocol) {
            ProtocolType.OPENAI -> SimpleHttpRequest(
                url = "$base/models",
                headers = mapOf("Authorization" to "Bearer ${key.apiKey}"),
            )
            ProtocolType.ANTHROPIC -> {
                val url = if (base.endsWith("/v1")) "$base/models" else "$base/v1/models"
                SimpleHttpRequest(
                    url = url,
                    headers = mapOf(
                        "x-api-key" to key.apiKey,
                        "anthropic-version" to provider.anthropicVersion,
                    ),
                )
            }
            ProtocolType.GEMINI -> SimpleHttpRequest(
                url = "${base.removeSuffix("/v1beta")}/v1beta/models?key=${key.apiKey}",
                headers = emptyMap(),
            )
            ProtocolType.OLLAMA -> SimpleHttpRequest(url = "$base/api/tags", headers = emptyMap())
        }
    }

    fun parseModels(protocol: ProtocolType, body: String): List<ModelInfo> {
        val obj = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return emptyList()
        return when (protocol) {
            ProtocolType.OPENAI, ProtocolType.ANTHROPIC -> {
                val arr = obj["data"] as? JsonArray ?: return emptyList()
                arr.mapNotNull { el ->
                    val o = el as? JsonObject ?: return@mapNotNull null
                    val id = o.str("id")
                    if (id.isEmpty()) null else ModelInfo(id, o.str("owned_by"))
                }
            }
            ProtocolType.GEMINI -> {
                val arr = obj["models"] as? JsonArray ?: return emptyList()
                arr.mapNotNull { el ->
                    val o = el as? JsonObject ?: return@mapNotNull null
                    val id = o.str("name").removePrefix("models/")
                    if (id.isEmpty()) null else ModelInfo(id, o.str("displayName"))
                }
            }
            ProtocolType.OLLAMA -> {
                val arr = obj["models"] as? JsonArray ?: return emptyList()
                arr.mapNotNull { el ->
                    val o = el as? JsonObject ?: return@mapNotNull null
                    val id = o.str("name")
                    if (id.isEmpty()) null else ModelInfo(id, o.str("details"))
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // 错误提取 / Retry-After
    // ------------------------------------------------------------------

    fun extractErrorMessage(statusCode: Int, body: String): String {
        val parsed = runCatching { json.parseToJsonElement(body) }.getOrNull()
        if (parsed is JsonObject) {
            val direct = extractErrorText(parsed)
            if (direct.isNotBlank() && direct != parsed.toString()) {
                return "HTTP $statusCode: ${direct.take(300)}"
            }
        }
        val snippet = body.trim().take(300)
        return if (snippet.isEmpty()) "HTTP $statusCode" else "HTTP $statusCode: $snippet"
    }

    private fun extractErrorText(el: JsonElement): String {
        if (el is JsonObject) {
            val error = el["error"]
            if (error is JsonObject) {
                val msg = error.str("message")
                if (msg.isNotEmpty()) return msg
            }
            if (error is JsonPrimitive && error !is JsonNull) return error.content
            val msg = el.str("message")
            if (msg.isNotEmpty()) return msg
            val detail = el.str("detail")
            if (detail.isNotEmpty()) return detail
        }
        return el.toString().take(300)
    }

    fun parseRetryAfter(headers: Map<String, String>): Int? {
        val raw = headers.entries.firstOrNull { it.key.equals("retry-after", ignoreCase = true) }?.value?.trim() ?: return null
        return raw.toIntOrNull()
    }
}

private fun modelContent(m: ChatMessage): String =
    if (m.attachmentContext.isBlank()) m.content
    else if (m.content.isBlank()) m.attachmentContext
    else m.content + "\n\n" + m.attachmentContext

private fun isOfficialOpenAiHost(baseUrl: String): Boolean {
    val text = baseUrl.trim().lowercase()
    val host = text.substringAfter("://", text)
        .substringBefore('/')
        .substringBefore('?')
        .substringBefore('#')
        .substringBefore(':')
    return host == "api.openai.com" || host.endsWith(".openai.azure.com") || host.endsWith(".openai.com")
}

private fun userImageBase64(m: ChatMessage): List<String> =
    if (m.role != Role.USER) emptyList()
    else m.attachments.mapNotNull { it.imageBase64.takeIf(String::isNotBlank) }

private fun userAudioAttachments(m: ChatMessage): List<com.abzmdbzb.chat.model.ChatAttachment> =
    if (m.role != Role.USER) emptyList()
    else m.attachments.filter { it.kind == "audio" && it.audioBase64.isNotBlank() }

/** input_audio.format 取 mime 或文件扩展名（mp3 / wav / m4a / aac / ogg / flac / opus）。 */
private fun audioFormat(audio: com.abzmdbzb.chat.model.ChatAttachment): String {
    val mime = audio.mime.lowercase()
    val fromMime = when {
        mime.contains("mpeg") || mime.contains("mp3") -> "mp3"
        mime.contains("wav") -> "wav"
        mime.contains("mp4") || mime.contains("m4a") -> "m4a"
        mime.contains("aac") -> "aac"
        mime.contains("ogg") -> "ogg"
        mime.contains("flac") -> "flac"
        mime.contains("opus") -> "opus"
        else -> ""
    }
    if (fromMime.isNotEmpty()) return fromMime
    val ext = audio.name.substringAfterLast('.', "").lowercase()
    return ext.ifBlank { "wav" }
}

private fun isLastToolInRun(messages: List<ChatMessage>, index: Int): Boolean =
        messages[index].role == Role.TOOL && (index == messages.lastIndex || messages[index + 1].role != Role.TOOL)

    /** 取出以 index 结尾的连续 tool 结果中所有带图片的消息（按原顺序），用于在整组 tool 结果之后附加视觉输入。 */
    private fun trailingToolImages(messages: List<ChatMessage>, lastToolIndex: Int): List<ChatMessage> {
        val out = ArrayList<ChatMessage>()
        var i = lastToolIndex
        while (i >= 0 && messages[i].role == Role.TOOL) {
            if (messages[i].imagesBase64.isNotEmpty()) out.add(messages[i])
            i--
        }
        out.reverse()
        return out
    }

    private fun Role.openAiName(): String = when (this) {
    Role.SYSTEM -> "system"
    Role.USER -> "user"
    Role.ASSISTANT -> "assistant"
    Role.TOOL -> "tool"
}

/** 把工具调用参数字符串解析为 JsonObject；不是合法对象时退回空对象，避免构造请求时崩溃。 */
private fun parseArgsObject(raw: String): JsonObject {
    val t = raw.trim()
    if (t.isEmpty()) return JsonObject(emptyMap())
    return runCatching { Json.parseToJsonElement(t) as? JsonObject }.getOrNull() ?: JsonObject(emptyMap())
}

private fun JsonObject.str(key: String): String =
    this[key]?.let { if (it is JsonPrimitive && it !is JsonNull) it.content else "" } ?: ""

private fun JsonObject.int(key: String): Int =
    (this[key] as? JsonPrimitive)?.intOrNull ?: 0

/** Anthropic 的 input_tokens 不含缓存读取/写入，上下文实际输入需合并 cache_read_input_tokens 与 cache_creation_input_tokens。 */
private fun JsonObject.anthropicPromptTokens(): Int =
    int("input_tokens") + int("cache_read_input_tokens") + int("cache_creation_input_tokens")

private fun JsonObject.anthropicCachedTokens(): Int = int("cache_read_input_tokens")

/**
 * 解析上游用量：兼容 OpenAI（prompt_tokens / prompt_tokens_details.cached_tokens / prompt_cache_hit_tokens）、
 * Anthropic（input_tokens + 缓存读写 / cache_read_input_tokens）、Gemini（promptTokenCount / cachedContentTokenCount）。
 */
private fun JsonObject.toUsage(): UsageInfo {
    val cacheRead = int("cache_read_input_tokens")
    val cacheWrite = int("cache_creation_input_tokens")
    val prompt = int("prompt_tokens").takeIf { it > 0 } ?: run {
        val input = int("input_tokens")
        if (input > 0 || cacheRead > 0 || cacheWrite > 0) input + cacheRead + cacheWrite else int("promptTokenCount")
    }
    val completion = int("completion_tokens").takeIf { it > 0 }
        ?: int("output_tokens").takeIf { it > 0 }
        ?: int("candidatesTokenCount")
    val total = int("total_tokens").takeIf { it > 0 } ?: (prompt + completion)
    val promptDetails = this["prompt_tokens_details"] as? JsonObject
    val inputDetails = this["input_tokens_details"] as? JsonObject
    val cached = maxOf(
        promptDetails?.int("cached_tokens") ?: 0,
        inputDetails?.int("cached_tokens") ?: 0,
        int("prompt_cache_hit_tokens"),
        cacheRead,
        int("cachedContentTokenCount"),
    ).coerceIn(0, prompt.coerceAtLeast(0))
    val completionDetails = this["completion_tokens_details"] as? JsonObject
    val outputDetails = this["output_tokens_details"] as? JsonObject
    val reasoningTokens = completionDetails?.intOrNull("reasoning_tokens")
        ?: outputDetails?.intOrNull("reasoning_tokens")
        ?: this.intOrNull("thoughtsTokenCount")
    val cacheWriteTokens = if (containsKey("cache_creation_input_tokens")) cacheWrite else null
    return UsageInfo(prompt, completion, total, cached, reasoningTokens, cacheWriteTokens)
}

private fun JsonObject.intOrNull(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull