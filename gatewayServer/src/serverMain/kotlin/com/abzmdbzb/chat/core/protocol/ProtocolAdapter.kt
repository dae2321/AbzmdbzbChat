package com.abzmdbzb.chat.core.protocol

import com.abzmdbzb.chat.core.model.KeyConfig
import com.abzmdbzb.chat.core.model.ProtocolType
import com.abzmdbzb.chat.core.model.ProviderConfig
import com.abzmdbzb.chat.core.model.ReasoningDirective
import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.Role
import com.abzmdbzb.chat.model.ToolCallItem
import com.abzmdbzb.chat.model.UsageInfo
import com.abzmdbzb.chat.core.net.HttpStatusException
import com.abzmdbzb.chat.core.tools.validateToolArguments
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

private val quotaMessage = Regex(
    """\binsufficient[ _-]+(?:user[ _-]+)?(?:quota|balance|credits?)\b|\b(?:billing_hard_limit_reached|user quota exhausted)\b|\bdaily[ _-]+(?:cost|spend|usage|quota)[ _-]+(?:limit|quota)(?:[ _-]+(?:reached|exceeded|exhausted))?\b|\bdaily[ _-]+(?:limit|quota)[ _-]+(?:reached|exceeded|exhausted)\b|\bcost[ _-]+limit[ _-]+(?:reached|exceeded)\b|\bcredits?[ _-]+(?:exhausted|exceeded|depleted)\b|余额不足|用户额度不足|账户额度已耗尽""",
    RegexOption.IGNORE_CASE,
)

internal fun exhaustedQuota(body: String): Boolean = quotaMessage.containsMatchIn(body.take(8192))

/**
 * 协议适配器接口。默认实现是 [ProtocolTranslator]（OpenAI / Anthropic / Gemini / Ollama）。
 */
interface ProtocolAdapter {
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
    ): BuiltRequest

    fun parseStreamLine(protocol: ProtocolType, rawLine: String, state: StreamParseState): List<ChatDelta>

    fun parseNonStreamResponse(protocol: ProtocolType, body: String): ChatDelta

    fun buildModelsRequest(provider: ProviderConfig, key: KeyConfig): SimpleHttpRequest

    fun parseModels(protocol: ProtocolType, body: String): List<ModelInfo>

    fun extractErrorMessage(statusCode: Int, body: String): String

    fun parseRetryAfter(headers: Map<String, String>): Int?
}

internal fun linkToolResults(messages: List<ChatMessage>): List<ChatMessage> {
    if (messages.none { it.role == Role.TOOL || it.toolCalls.isNotEmpty() }) return messages
    val pending = LinkedHashMap<String, ToolCallItem>()
    val linked = messages.map { msg ->
        when (msg.role) {
            Role.SYSTEM -> msg
            Role.TOOL -> {
                val id = msg.toolCallId.ifBlank {
                    pending.values.singleOrNull { msg.toolName.isBlank() || it.name == msg.toolName }?.id.orEmpty()
                }
                val call = pending.remove(id) ?: throw IllegalArgumentException("工具回执缺失、重复或无法匹配调用 ID")
                require(msg.toolName.isBlank() || msg.toolName == call.name) { "工具回执名称与调用不符" }
                msg.copy(toolName = call.name, toolCallId = call.id)
            }
            else -> {
                require(pending.isEmpty()) { "上一轮工具调用尚未收齐回执" }
                for (call in msg.toolCalls) {
                    require(msg.role == Role.ASSISTANT && call.id.isNotBlank() && call.name.isNotBlank() &&
                        pending.put(call.id, call) == null) { "工具调用 ID 或名称无效" }
                    require(runCatching { Json.parseToJsonElement(call.arguments) is JsonObject }.getOrDefault(false)) {
                        "工具调用参数必须是 JSON 对象"
                    }
                }
                msg
            }
        }
    }
    require(pending.isEmpty()) { "工具调用尚未收齐回执" }
    return linked
}

object DefaultProtocolAdapter : ProtocolAdapter {
    override fun buildChatRequest(
        provider: ProviderConfig,
        key: KeyConfig,
        model: String,
        messages: List<ChatMessage>,
        stream: Boolean,
        systemPrompt: String,
        temperature: Float?,
        tools: List<ToolSpec>,
        maxTokens: Int?,
        reasoningEffort: String?,
        reasoningDirective: ReasoningDirective?,
    ): BuiltRequest {
        val history = linkToolResults(messages)
        val off = reasoningDirective?.enableThinking == false ||
            ProtocolTranslator.normalizeReasoningEffort(reasoningDirective?.effort ?: reasoningEffort) == "none"
        val directive = if (off) reasoningDirective?.copy(budget = null) else reasoningDirective
        val protocol = provider.protocol
        if (protocol == ProtocolType.ANTHROPIC && !off && directive?.adaptive == true) {
            val built = ProtocolTranslator.buildChatRequest(
                provider, key, model, history, stream, systemPrompt, null, tools, maxTokens,
            )
            val body = Json.parseToJsonElement(built.body).jsonObject.toMutableMap()
            body["thinking"] = buildJsonObject { put("type", "adaptive") }
            directive.effort?.let { tier -> body["output_config"] = buildJsonObject { put("effort", tier) } }
            return built.copy(body = JsonObject(body).toString())
        }
        val built = ProtocolTranslator.buildChatRequest(
            provider, key, model, history, stream, systemPrompt, temperature, tools, maxTokens, reasoningEffort, directive,
        )
        if (protocol == ProtocolType.ANTHROPIC && (off || "\"thinking\"" in built.body)) {
            val body = Json.parseToJsonElement(built.body).jsonObject.toMutableMap()
            val thinking = body["thinking"] as? JsonObject
            val cap = maxTokens?.takeIf { it > 0 } ?: (body["max_tokens"] as? JsonPrimitive)?.intOrNull ?: 4096
            val requested = (thinking?.get("budget_tokens") as? JsonPrimitive)?.intOrNull
            body["max_tokens"] = JsonPrimitive(cap)
            when {
                off -> body["thinking"] = buildJsonObject { put("type", "disabled") }
                requested == null -> return built
                cap <= 1024 || (directive?.budget ?: 1024) < 1024 -> {
                    body.remove("thinking")
                    if (temperature != null) body["temperature"] = JsonPrimitive(temperature)
                }
                else -> body["thinking"] = buildJsonObject {
                    put("type", "enabled")
                    put("budget_tokens", requested.coerceIn(1024, cap - 1))
                }
            }
            return built.copy(body = JsonObject(body).toString())
        }
        if (protocol != ProtocolType.GEMINI || (!off && history.none { it.toolCalls.isNotEmpty() })) return built
        val body = Json.parseToJsonElement(built.body).jsonObject.toMutableMap()
        if (off) {
            val config = (body["generationConfig"] as? JsonObject).orEmpty()
            body["generationConfig"] = JsonObject(config + ("thinkingConfig" to buildJsonObject { put("thinkingBudget", 0) }))
        }
        val calls = history.flatMap { it.toolCalls }.iterator()
        val results = history.filter { it.role == Role.TOOL }.iterator()
        if (calls.hasNext()) {
            body["contents"] = JsonArray((body.getValue("contents") as JsonArray).map { message ->
                val parts = message.jsonObject.getValue("parts") as JsonArray
                val linked = parts.map { part ->
                    val item = part.jsonObject
                    val field = when {
                        "functionCall" in item -> "functionCall"
                        "functionResponse" in item -> "functionResponse"
                        else -> null
                    }
                    if (field == null) item else {
                        val id = if (field == "functionCall") calls.next().id else results.next().toolCallId
                        JsonObject(item + (field to JsonObject(item.getValue(field).jsonObject + ("id" to JsonPrimitive(id)))))
                    }
                }
                JsonObject(message.jsonObject + ("parts" to JsonArray(linked)))
            })
        }
        return built.copy(body = JsonObject(body).toString())
    }

    override fun parseStreamLine(protocol: ProtocolType, rawLine: String, state: StreamParseState): List<ChatDelta> {
        val line = rawLine.trim()
        val raw = line.removePrefix("data:").trim()
        if (!raw.startsWith('{') || (!line.startsWith('{') && !line.startsWith("data:"))) {
            return ProtocolTranslator.parseStreamLine(protocol, line, state)
        }
        val framed = if (protocol == ProtocolType.OLLAMA) raw else if (line.startsWith("data:")) line else "data: $raw"
        val special = "\"error\"" in raw || when (protocol) {
            ProtocolType.OPENAI -> "\"message\"" in raw || "\"function_call\"" in raw
            ProtocolType.ANTHROPIC -> "\"message\"" in raw && "\"content\"" in raw
            ProtocolType.GEMINI -> "\"functionCall\"" in raw
            ProtocolType.OLLAMA -> "\"tool_calls\"" in raw
        }
        if (!special) return ProtocolTranslator.parseStreamLine(protocol, framed, state)
        if (state.finished) throw ProtocolException("模型结束后又返回数据")
        val obj = runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull()
            ?: throw ProtocolException("上游流式响应格式损坏")
        val error = obj["error"] as? JsonObject
        if (error != null) {
            val code = (error["code"] as? JsonPrimitive)?.intOrNull ?: (obj["status"] as? JsonPrimitive)?.intOrNull
                ?: when (error.text("type").ifBlank { error.text("code") }) {
                    "rate_limit_error", "rate_limit_exceeded" -> 429
                    "overloaded_error" -> 529
                    "authentication_error" -> 401
                    "permission_error" -> 403
                    "invalid_request_error", "unsupported_parameter", "unsupported_value" -> 400
                    else -> null
                }
            if (code != null && code in 400..599) throw HttpStatusException(code, raw)
        }
        if (obj["error"]?.let { exhaustedQuota(it.toString()) } == true) throw HttpStatusException(403, raw)
        return when (protocol) {
            ProtocolType.OPENAI -> ProtocolTranslator.parseStreamLine(protocol, "data: ${normalizeChoice(obj)}", state)
            ProtocolType.ANTHROPIC -> if (obj.text("type") == "message") listOf(anthropicMessage(obj, state))
                else ProtocolTranslator.parseStreamLine(protocol, framed, state)
            ProtocolType.GEMINI, ProtocolType.OLLAMA -> {
                val calls = if (protocol == ProtocolType.GEMINI) {
                    val candidate = (obj["candidates"] as? JsonArray)?.firstOrNull() as? JsonObject
                    val parts = (candidate?.get("content") as? JsonObject)?.get("parts") as? JsonArray
                    parts.orEmpty().mapNotNull { (it as? JsonObject)?.get("functionCall") as? JsonObject }
                } else {
                    val tools = (obj["message"] as? JsonObject)?.get("tool_calls") as? JsonArray
                    tools.orEmpty().map { it as? JsonObject ?: throw ProtocolException("工具调用格式损坏") }
                }
                val deltas = ProtocolTranslator.parseStreamLine(protocol, framed, state)
                if (deltas.sumOf { it.toolCalls.size } != calls.size) throw ProtocolException("工具调用数量不一致")
                val ids = calls.iterator()
                deltas.map { delta -> delta.copy(toolCalls = delta.toolCalls.map { call ->
                    val id = ids.next().text("id")
                    if (id.isEmpty()) call else call.copy(id = id)
                }) }
            }
        }
    }

    private fun JsonObject.text(field: String): String =
        (get(field) as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content.orEmpty()

    private fun normalizeChoice(root: JsonObject): JsonObject {
        val choice = (root["choices"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return root
        val complete = choice["message"] as? JsonObject
        val delta = (complete ?: choice["delta"] as? JsonObject)?.toMutableMap() ?: return root
        val fields = choice.toMutableMap()
        val legacy = delta.remove("function_call") as? JsonObject
        if (legacy != null && "tool_calls" !in delta) {
            delta["tool_calls"] = JsonArray(listOf(buildJsonObject {
                put("index", 0)
                put("id", "call_0")
                put("function", legacy)
            }))
        }
        if (choice.text("finish_reason") == "function_call") fields["finish_reason"] = JsonPrimitive("tool_calls")
        if (complete != null) {
            val calls = complete["tool_calls"] as? JsonArray
            if (calls != null) delta["tool_calls"] = JsonArray(calls.mapIndexed { index, item ->
                val call = item as? JsonObject ?: throw ProtocolException("工具调用格式损坏")
                val fn = call["function"] as? JsonObject ?: throw ProtocolException("工具调用缺少函数")
                val normalized = call.toMutableMap()
                normalized.putIfAbsent("index", JsonPrimitive(index))
                val args = fn["arguments"]
                if (args is JsonObject) normalized["function"] = JsonObject(fn + ("arguments" to JsonPrimitive(args.toString())))
                JsonObject(normalized)
            })
            val content = complete["content"] as? JsonArray
            if (content != null) delta["content"] = JsonPrimitive(content.joinToString("") { (it as? JsonObject)?.text("text").orEmpty() })
            fields.remove("message")
        }
        fields["delta"] = JsonObject(delta)
        return JsonObject(root + ("choices" to JsonArray(listOf(JsonObject(fields)))))
    }

    private fun anthropicMessage(obj: JsonObject, state: StreamParseState): ChatDelta {
        val finish = when (val stop = obj.text("stop_reason")) {
            "end_turn", "stop_sequence" -> "stop"
            "max_tokens" -> "length"
            "tool_use" -> "tool_calls"
            "" -> throw ProtocolException("上游未返回结束原因")
            else -> stop
        }
        val text = StringBuilder()
        val thinking = StringBuilder()
        val calls = ArrayList<ToolCallDelta>()
        for (part in (obj["content"] as? JsonArray).orEmpty()) {
            val block = part as? JsonObject ?: throw ProtocolException("内容块格式损坏")
            when (block.text("type")) {
                "text" -> text.append(block.text("text"))
                "thinking" -> thinking.append(block.text("thinking"))
                "tool_use" -> {
                    val args = block["input"] as? JsonObject ?: throw ProtocolException("工具参数不是对象")
                    calls.add(ToolCallDelta(calls.size, block.text("id"), block.text("name"), args.toString()))
                }
            }
        }
        val usage = (obj["usage"] as? JsonObject)?.let {
            val input = (it["input_tokens"] as? JsonPrimitive)?.intOrNull ?: 0
            val output = (it["output_tokens"] as? JsonPrimitive)?.intOrNull ?: 0
            UsageInfo(input, output, input + output)
        }
        state.finished = true
        return ChatDelta(text.toString(), thinking.toString(), finish, usage, calls)
    }

    override fun parseNonStreamResponse(protocol: ProtocolType, body: String): ChatDelta =
        ProtocolTranslator.parseNonStreamResponse(protocol, body)

    override fun buildModelsRequest(provider: ProviderConfig, key: KeyConfig): SimpleHttpRequest =
        ProtocolTranslator.buildModelsRequest(provider, key)

    override fun parseModels(protocol: ProtocolType, body: String): List<ModelInfo> =
        ProtocolTranslator.parseModels(protocol, body)

    override fun extractErrorMessage(statusCode: Int, body: String): String =
        ProtocolTranslator.extractErrorMessage(statusCode, body)

    override fun parseRetryAfter(headers: Map<String, String>): Int? {
        fun header(name: String) = headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.trim()
        fun seconds(value: String) = runCatching {
            ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toEpochSecond()
        }.getOrNull()
        val raw = header("Retry-After") ?: return null
        raw.toIntOrNull()?.let { return it.takeIf { n -> n >= 0 } }
        val until = seconds(raw) ?: return null
        val now = header("Date")?.let(::seconds) ?: System.currentTimeMillis() / 1000L
        return (until - now).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
    }
}

internal class RejectedOutput(message: String) : Exception(message)

data class GenerationControls(
    val topP: Double? = null,
    val stop: List<String> = emptyList(),
    val choice: String? = null,
    val function: String? = null,
    val parallel: Boolean? = null,
    val format: JsonObject? = null,
    val parallelSupported: Boolean? = null,
    val stopSupported: Boolean? = null,
    val manualThinking: Boolean = false,
) {
    val forced: Boolean get() = choice == "required" || function != null
    val constrained: Boolean get() = forced || format != null || parallel == false || choice == "none"
    val requested: Boolean get() = topP != null || stop.isNotEmpty() || choice != null || parallel != null || format != null
    val schema: JsonObject? get() = (format?.get("json_schema") as? JsonObject)?.get("schema") as? JsonObject

    fun protocolError(type: ProtocolType): String? = when {
        forced && type == ProtocolType.ANTHROPIC && manualThinking ->
            "tool_choice 强制工具调用与 Claude 固定思考预算不兼容"
        forced && type == ProtocolType.OLLAMA -> "tool_choice 要求强制工具调用，Ollama 无对应控制"
        format != null && schema == null && type == ProtocolType.ANTHROPIC ->
            "response_format 的 json_object 需要在 Claude 上提供明确的 JSON Schema"
        stop.size > 4 && (type == ProtocolType.OPENAI || type == ProtocolType.GEMINI) -> "stop 最多允许 4 个停止词"
        else -> null
    }

    fun applyTo(raw: String, type: ProtocolType, hasTools: Boolean): String {
        if (!requested) return raw
        val body = Json.parseToJsonElement(raw).jsonObject.toMutableMap()
        val stops = stop.takeIf { it.isNotEmpty() && stopSupported != false }?.let { JsonArray(it.map(::JsonPrimitive)) }
        val sendChoice = hasTools && choice != "none"
        fun update(field: String, change: MutableMap<String, JsonElement>.() -> Unit) {
            val fields = (body[field] as? JsonObject).orEmpty().toMutableMap().apply(change)
            if (fields.isNotEmpty()) body[field] = JsonObject(fields)
        }
        when (type) {
            ProtocolType.OPENAI -> {
                topP?.let { body["top_p"] = JsonPrimitive(it) }
                stops?.let { body["stop"] = it }
                format?.let { body["response_format"] = it }
                if (sendChoice) {
                    if (function != null) body["tool_choice"] = buildJsonObject {
                        put("type", "function")
                        put("function", buildJsonObject { put("name", function) })
                    } else if (choice != null) body["tool_choice"] = JsonPrimitive(choice)
                    if (parallel != null && parallelSupported != false) body["parallel_tool_calls"] = JsonPrimitive(parallel)
                }
            }
            ProtocolType.ANTHROPIC -> {
                topP?.let { body["top_p"] = JsonPrimitive(it) }
                stops?.let { body["stop_sequences"] = it }
                schema?.let { shape -> update("output_config") {
                    this["format"] = buildJsonObject { put("type", "json_schema"); put("schema", shape) }
                } }
                if (sendChoice && (choice != null || parallel != null)) {
                    body["tool_choice"] = buildJsonObject {
                        put("type", when { function != null -> "tool"; forced -> "any"; else -> "auto" })
                        function?.let { put("name", it) }
                        if (parallel != null && parallelSupported != false) put("disable_parallel_tool_use", !parallel)
                    }
                }
            }
            ProtocolType.GEMINI -> {
                update("generationConfig") {
                    topP?.let { this["topP"] = JsonPrimitive(it) }
                    stops?.let { this["stopSequences"] = it }
                    if (format != null) this["responseMimeType"] = JsonPrimitive("application/json")
                    schema?.let { this["responseJsonSchema"] = it }
                }
                if (sendChoice && choice != null) update("toolConfig") {
                    this["functionCallingConfig"] = buildJsonObject {
                        put("mode", if (forced) "ANY" else "AUTO")
                        function?.let { put("allowedFunctionNames", JsonArray(listOf(JsonPrimitive(it)))) }
                    }
                }
            }
            ProtocolType.OLLAMA -> {
                update("options") {
                    topP?.let { this["top_p"] = JsonPrimitive(it) }
                    stops?.let { this["stop"] = it }
                }
                if (format != null) body["format"] = schema ?: JsonPrimitive("json")
            }
        }
        return JsonObject(body).toString()
    }

    fun checkOutput(calls: List<ToolCallItem>, content: String, tools: List<ToolSpec>) {
        if (choice == "none" && calls.isNotEmpty()) throw RejectedOutput("tool_choice 禁止调用工具，上游仍返回了调用")
        if (forced && calls.isEmpty()) throw RejectedOutput("tool_choice 要求调用工具，上游未返回工具调用")
        if (function != null && calls.any { it.name != function }) throw RejectedOutput("tool_choice 指定的工具与返回不符")
        if (parallel == false && calls.size > 1) throw RejectedOutput("parallel_tool_calls 为 false，上游返回了多个调用")
        for (call in calls) {
            val tool = tools.singleOrNull { it.name == call.name }
            val args = strictOutput(call.arguments) as? JsonObject
            if (tool == null || args == null || validateToolArguments(args, tool.parameters) != null) {
                throw RejectedOutput("tool_choice 返回了未声明的工具或无效参数")
            }
        }
        if (format == null || (calls.isNotEmpty() && content.isBlank())) return
        val value = strictOutput(content)
            ?: throw RejectedOutput("response_format 要求完整 JSON，上游返回格式无效")
        val shape = schema
        if (shape == null && value !is JsonObject) throw RejectedOutput("response_format 要求 JSON 对象")
        if (shape != null && !OutputSchema(shape).accepts(value)) {
            throw RejectedOutput("response_format 返回值不符合指定的 JSON Schema")
        }
    }
}

private val jsonNumber = Regex("""-?(0|[1-9][0-9]*+)(\.[0-9]++)?([eE][+-]?[0-9]++)?""")

private fun strictOutput(raw: String): JsonElement? {
    var quoted = false
    var escaped = false
    var fields = 0
    var depth = 0
    for (ch in raw) {
        when {
            escaped -> escaped = false
            quoted && ch == '\\' -> escaped = true
            ch == '"' -> quoted = !quoted
            quoted && ch < ' ' -> return null
            quoted -> continue
            ch == ':' -> fields++
            ch == '{' || ch == '[' -> if (++depth > 96) return null
            ch == '}' || ch == ']' -> if (--depth < 0) return null
        }
    }
    if (quoted || depth != 0) return null
    val element = runCatching { Json.parseToJsonElement(raw) }.getOrNull() ?: return null
    fun valid(v: JsonElement): Boolean = when (v) {
        is JsonPrimitive -> v.isString || v is JsonNull || v.content == "true" || v.content == "false" ||
            jsonNumber.matches(v.content)
        is JsonObject -> {
            fields -= v.size
            v.values.all { valid(it) }
        }
        is JsonArray -> v.all { valid(it) }
    }
    return element.takeIf { valid(it) && fields == 0 }
}

internal class OutputSchema(private val root: JsonObject) {
    private val types = setOf("object", "array", "string", "integer", "number", "boolean", "null")
    private val keywords = setOf("type", "description", "title", "default", "examples", "properties", "required",
        "additionalProperties", "items", "minItems", "maxItems", "minLength", "maxLength", "minimum", "maximum",
        "exclusiveMinimum", "exclusiveMaximum", "enum", "const", "anyOf", "oneOf", "allOf", "definitions",
        "\$defs", "\$ref", "\$schema", "\$comment")

    private fun reference(value: JsonElement): JsonObject? {
        val path = (value as? JsonPrimitive)?.content?.split('/') ?: return null
        if (path.size != 3 || path[0] != "#" || path[1] !in setOf("\$defs", "definitions")) return null
        return (root[path[1]] as? JsonObject)?.get(path[2]) as? JsonObject
    }

    fun checkRequest() {
        var remaining = 4096
        fun check(node: JsonElement, depth: Int) {
            require(node is JsonObject && depth <= 32 && --remaining >= 0) { "response_format 的 schema 结构或深度无效" }
            for ((key, v) in node) {
                require(key in keywords) { "response_format 无法校验 schema 关键字 $key" }
                val valid = when (key) {
                    "type" -> (if (v is JsonArray) v else listOf(v)).let { list ->
                        list.isNotEmpty() && list.all { it is JsonPrimitive && it.isString && it.content in types }
                    }
                    "required" -> v is JsonArray && v.all { it is JsonPrimitive && it.isString }
                    "properties", "definitions", "\$defs" -> v is JsonObject && v.values.all { check(it, depth + 1); true }
                    "anyOf", "oneOf", "allOf" -> v is JsonArray && v.isNotEmpty() && v.all { check(it, depth + 1); true }
                    "items" -> { check(v, depth + 1); true }
                    "additionalProperties" -> if (v is JsonObject) { check(v, depth + 1); true }
                        else v is JsonPrimitive && !v.isString && v.booleanOrNull != null
                    "enum" -> v is JsonArray && v.isNotEmpty()
                    "minItems", "maxItems", "minLength", "maxLength" -> v is JsonPrimitive && !v.isString && (v.intOrNull ?: -1) >= 0
                    "minimum", "maximum", "exclusiveMinimum", "exclusiveMaximum" ->
                        v is JsonPrimitive && !v.isString && v.doubleOrNull?.isFinite() == true
                    "\$ref" -> reference(v) != null
                    else -> true
                }
                require(valid) { "response_format 的 schema.$key 无效" }
            }
        }
        check(root, 0)
    }

    fun accepts(value: JsonElement): Boolean {
        var remaining = 100_000
        fun numeric(v: JsonElement?) = (v as? JsonPrimitive)?.takeUnless { it.isString }?.content?.toBigDecimalOrNull()
        fun same(a: JsonElement, b: JsonElement): Boolean {
            if (--remaining < 0) return false
            return when {
                a is JsonArray && b is JsonArray -> a.size == b.size && a.indices.all { same(a[it], b[it]) }
                a is JsonObject && b is JsonObject -> a.keys == b.keys && a.all { (k, x) -> same(x, b.getValue(k)) }
                a is JsonPrimitive && b is JsonPrimitive -> a == b || numeric(a)?.compareTo(numeric(b) ?: return false) == 0
                else -> false
            }
        }
        fun matches(v: JsonElement, rule: JsonObject, depth: Int): Boolean {
            if (depth > 64 || --remaining < 0) return false
            fun below(child: JsonElement, shape: JsonElement) = shape is JsonObject && matches(child, shape, depth + 1)
            rule["\$ref"]?.let { if (!below(v, reference(it) ?: return false)) return false }
            rule["const"]?.let { if (!same(it, v)) return false }
            (rule["enum"] as? JsonArray)?.let { if (it.none { choice -> same(choice, v) }) return false }
            (rule["anyOf"] as? JsonArray)?.let { if (it.none { shape -> below(v, shape) }) return false }
            (rule["oneOf"] as? JsonArray)?.let { if (it.count { shape -> below(v, shape) } != 1) return false }
            (rule["allOf"] as? JsonArray)?.let { if (it.any { shape -> !below(v, shape) }) return false }
            val number = numeric(v)
            fun hasType(type: JsonElement) = when ((type as? JsonPrimitive)?.content) {
                "null" -> v is JsonNull
                "object" -> v is JsonObject
                "array" -> v is JsonArray
                "string" -> v is JsonPrimitive && v.isString
                "boolean" -> v is JsonPrimitive && !v.isString && v.booleanOrNull != null
                "number" -> number != null
                "integer" -> number != null && runCatching { number.stripTrailingZeros().scale() <= 0 }.getOrDefault(false)
                else -> false
            }
            val type = rule["type"]
            if (type is JsonArray) {
                if (type.none { hasType(it) }) return false
            } else if (type != null && !hasType(type)) return false
            if (v is JsonObject && (rule["required"] as? JsonArray)?.any { it.jsonPrimitive.content !in v } == true) return false
            if (number != null) {
                numeric(rule["minimum"])?.let { if (number < it) return false }
                numeric(rule["maximum"])?.let { if (number > it) return false }
                numeric(rule["exclusiveMinimum"])?.let { if (number <= it) return false }
                numeric(rule["exclusiveMaximum"])?.let { if (number >= it) return false }
            }
            fun limit(key: String) = (rule[key] as? JsonPrimitive)?.intOrNull
            return when (v) {
                is JsonObject -> v.all { (key, child) ->
                    val sub = (rule["properties"] as? JsonObject)?.get(key) ?: rule["additionalProperties"]
                    sub == null || sub == JsonPrimitive(true) || below(child, sub)
                }
                is JsonArray -> v.size in (limit("minItems") ?: 0)..(limit("maxItems") ?: Int.MAX_VALUE) &&
                    (rule["items"]?.let { item -> v.all { below(it, item) } } ?: true)
                is JsonPrimitive -> if (v.isString) {
                    v.content.codePointCount(0, v.content.length) in (limit("minLength") ?: 0)..(limit("maxLength") ?: Int.MAX_VALUE)
                } else true
            }
        }
        return matches(value, root, 0)
    }
}

internal class StopMatcher(private val words: List<String>) {
    class Reached : Exception()
    var found: String? = null
        private set
    var reported: String? = null
        private set
    private class Prefix(val word: String) {
        private val next = IntArray(word.length)
        var size = 0
            private set

        init {
            for (i in 1 until word.length) {
                var n = next[i - 1]
                while (n > 0 && word[n] != word[i]) n = next[n - 1]
                if (word[n] == word[i]) n++
                next[i] = n
            }
        }

        fun advance(ch: Char) {
            while (size > 0 && word[size] != ch) size = next[size - 1]
            if (word[size] == ch) size++
        }
    }

    private val prefixes = words.map(::Prefix)
    private var pending = ""
    private var held = 0

    fun observeClaude(raw: String) {
        if ("stop_sequence" !in raw) return
        val event = runCatching { Json.parseToJsonElement(raw.trim().removePrefix("data:").trim()).jsonObject }.getOrNull() ?: return
        val finish = event["delta"] as? JsonObject ?: event
        if ((finish["stop_reason"] as? JsonPrimitive)?.content == "stop_sequence") {
            reported = (finish["stop_sequence"] as? JsonPrimitive)?.content?.takeIf { it in words }
        }
    }

    fun filter(delta: ChatDelta): ChatDelta {
        if (found != null) return ChatDelta()
        if (delta.content.isEmpty() && delta.finishReason == null) return delta
        val previous = pending
        val before = held
        var end = delta.content.length
        for ((index, ch) in delta.content.withIndex()) {
            held = 0
            for (prefix in prefixes) {
                prefix.advance(ch)
                if (prefix.size > held) {
                    held = prefix.size
                    pending = prefix.word
                }
                if (prefix.size == prefix.word.length && prefix.size > (found?.length ?: 0)) found = prefix.word
            }
            if (found != null) {
                end = index + 1
                break
            }
        }
        if (delta.finishReason != null || found != null) held = 0
        val count = before + end - held - (found?.length ?: 0)
        val output = if (count <= before) previous.take(count) else previous.take(before) + delta.content.take(count - before)
        return if (found == null) delta.copy(content = output) else
            ChatDelta(content = output, reasoning = delta.reasoning, usage = delta.usage)
    }

    fun remainder(): String = pending.take(held)
}

internal data class WireTarget(val providerId: String, val url: String, val protocol: ProtocolType, val model: String)

internal class SignedToolTurns {
    private data class Entry(val target: WireTarget, val name: String, val wireId: String?, val blocks: List<JsonObject>,
        val signature: String?, val expires: Long)

    private val entries = LinkedHashMap<String, Entry>()

    fun cleanup(now: Long) {
        synchronized(entries) { entries.entries.removeAll { it.value.expires <= now } }
    }

    private fun JsonObject.str(key: String) = (get(key) as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content.orEmpty()

    inner class Capture(private val target: WireTarget) {
        private val blocks = ArrayList<JsonObject>()
        private val parts = HashMap<Int, Pair<String?, String>>()
        private val thinking = StringBuilder()
        private val signature = StringBuilder()
        private var start: JsonObject? = null
        private var index = 0

        fun observe(raw: String) {
            val gemini = target.protocol == ProtocolType.GEMINI
            if (gemini && "functionCall" !in raw) return
            if (!gemini && "thinking" !in raw && "signature" !in raw && "content_block_stop" !in raw) return
            val json = raw.trim().removePrefix("data:").trim()
            if (!json.startsWith('{')) return
            val obj = Json.parseToJsonElement(json).jsonObject
            if (gemini) {
                val candidate = (obj["candidates"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return
                val content = candidate["content"] as? JsonObject ?: return
                for (part in content["parts"] as? JsonArray ?: return) {
                    val call = part.jsonObject["functionCall"] as? JsonObject ?: continue
                    val token = part.jsonObject.str("thoughtSignature")
                    if (token.isNotEmpty()) parts[index] = call.str("id").ifBlank { null } to token
                    index++
                }
                return
            }
            when (obj.str("type")) {
                "message" -> for (part in obj["content"] as? JsonArray ?: return) {
                    val block = part.jsonObject
                    if (block.str("type") == "redacted_thinking" ||
                        (block.str("type") == "thinking" && block.str("signature").isNotEmpty())) blocks.add(block)
                }
                "content_block_start" -> {
                    val block = obj["content_block"] as? JsonObject ?: return
                    when (block.str("type")) {
                        "redacted_thinking" -> blocks.add(block)
                        "thinking" -> {
                            start = block
                            thinking.clear().append(block.str("thinking"))
                            signature.clear().append(block.str("signature"))
                        }
                    }
                }
                "content_block_delta" -> if (start != null) {
                    val delta = obj["delta"] as? JsonObject ?: return
                    when (delta.str("type")) {
                        "thinking_delta" -> thinking.append(delta.str("thinking"))
                        "signature_delta" -> signature.append(delta.str("signature"))
                    }
                }
                "content_block_stop" -> {
                    val block = start ?: return
                    start = null
                    if (signature.isNotEmpty()) blocks.add(JsonObject(block + mapOf(
                        "thinking" to JsonPrimitive(thinking.toString()), "signature" to JsonPrimitive(signature.toString()))))
                }
            }
        }

        fun bind(calls: List<ToolCallItem>, now: Long): List<ToolCallItem> {
            if (calls.isEmpty() || (blocks.isEmpty() && parts.isEmpty())) return calls
            return calls.mapIndexed { i, call ->
                val signed = parts[i]
                val prefix = if (i == 0) blocks.toList() else emptyList()
                if (prefix.isEmpty() && signed == null) return@mapIndexed call
                val wireId = if (signed == null) call.id else signed.first
                val handle = "call_gw_" + java.util.UUID.randomUUID().toString().replace("-", "")
                val size = prefix.sumOf { it.toString().length } + (signed?.second?.length ?: 0)
                if (size > 512_000) throw ProtocolException("工具上下文签名超出限制")
                synchronized(entries) {
                    entries.entries.removeAll { it.value.expires <= now }
                    entries[handle] = Entry(target, call.name, wireId, prefix, signed?.second, now + 600_000L)
                    while (entries.size > 64) entries.remove(entries.keys.first())
                }
                call.copy(id = handle)
            }
        }
    }

    fun restore(target: WireTarget, messages: List<ChatMessage>, body: String, now: Long): String {
        if ("call_gw_" !in body) return body
        val matched = synchronized(entries) {
            entries.entries.removeAll { it.value.expires <= now }
            messages.flatMap { it.toolCalls }.mapNotNull { call ->
                val saved = entries[call.id]?.takeIf { it.target == target && it.name == call.name } ?: return@mapNotNull null
                call.id to saved
            }.toMap()
        }
        if (matched.isEmpty()) return body
        val anthropic = target.protocol == ProtocolType.ANTHROPIC
        val field = if (anthropic) "messages" else "contents"
        val parts = if (anthropic) "content" else "parts"
        val root = Json.parseToJsonElement(body).jsonObject
        val history = (root.getValue(field) as JsonArray).map { element ->
            val message = element.jsonObject
            val items = message[parts] as? JsonArray ?: return@map element
            val prefix = ArrayList<JsonObject>()
            val patched = items.map patch@{ item ->
                val block = item.jsonObject
                if (anthropic) {
                    val id = when (block.str("type")) {
                        "tool_use" -> "id"
                        "tool_result" -> "tool_use_id"
                        else -> return@patch item
                    }
                    val saved = matched[block.str(id)] ?: return@patch item
                    if (id == "id") prefix.addAll(saved.blocks)
                    JsonObject(block + (id to JsonPrimitive(saved.wireId)))
                } else {
                    val key = if ("functionCall" in block) "functionCall" else "functionResponse"
                    val call = block[key] as? JsonObject ?: return@patch item
                    val saved = matched[call.str("id")] ?: return@patch item
                    val original = if (saved.wireId == null) call - "id" else call + ("id" to JsonPrimitive(saved.wireId))
                    val part = block.toMutableMap()
                    part[key] = JsonObject(original)
                    if (key == "functionCall") part["thoughtSignature"] = JsonPrimitive(saved.signature)
                    JsonObject(part)
                }
            }
            JsonObject(message + (parts to JsonArray(prefix + patched)))
        }
        return JsonObject(root + (field to JsonArray(history))).toString()
    }
}

internal enum class WireRepair(val field: String, val parent: String = "") {
    COMPLETION("max_tokens"),
    STREAM("stream"),
    STOP("stop"),
    PARALLEL("parallel_tool_calls"),
    CLAUDE_STOP("stop_sequences"),
    CLAUDE_PARALLEL("disable_parallel_tool_use", "tool_choice"),
    GEMINI_STOP("stopSequences", "generationConfig"),
    OLLAMA_STOP("stop", "options"),
    TEMPERATURE("temperature"),
    EFFORT("reasoning_effort"),
    BUDGET("reasoning_budget"),
    TEMPLATE("chat_template_kwargs"),
    THINKING("thinking"),
    CLAUDE_EFFORT("effort", "output_config"),
    GEMINI_THINKING("thinkingConfig", "generationConfig"),
    GEMINI_TEMPERATURE("temperature", "generationConfig"),
    OLLAMA_THINK("think"),
    OLLAMA_TEMPERATURE("temperature", "options");

    fun apply(body: JsonObject): JsonObject {
        val obj = if (parent.isEmpty()) body else body[parent] as? JsonObject ?: return body
        val value = obj[field] ?: return body
        val fields = obj.toMutableMap()
        fields.remove(field)
        if (this == COMPLETION) fields["max_completion_tokens"] = value
        return when {
            parent.isEmpty() -> JsonObject(fields)
            fields.isEmpty() -> JsonObject(body - parent)
            else -> JsonObject(body + (parent to JsonObject(fields)))
        }
    }

    data class Rejection(val repair: WireRepair, val remember: Boolean)

    companion object {
        fun rejected(protocol: ProtocolType, body: String, error: String, message: String): Rejection? {
            val details = runCatching { Json.parseToJsonElement(error).jsonObject["error"] as? JsonObject }.getOrNull()
            fun detail(name: String) = (details?.get(name) as? JsonPrimitive)?.content.orEmpty().lowercase()
            val text = message.lowercase() + " " + detail("code")
            val param = detail("param").takeUnless { it.isBlank() || it == "null" }
            val unsupported = listOf("unsupported", "not supported", "not support", "unrecognized", "unknown parameter",
                "unexpected keyword", "extra fields", "extra_forbidden", "not allowed").any(text::contains)
            if (!unsupported) return null
            fun mentions(vararg names: String): Boolean {
                if (param != null) return param.removePrefix("body.") in names
                return names.any { name ->
                    Regex("(?<![a-z0-9_.])" + Regex.escape(name) + "(?![a-z0-9_]|\\.[a-z_])").containsMatchIn(text)
                }
            }
            val choice = when (protocol) {
                ProtocolType.OPENAI -> when {
                    mentions("parallel_tool_calls") -> PARALLEL
                    mentions("stop") -> STOP
                    mentions("tool_choice", "response_format", "top_p") -> null
                    mentions("max_tokens") -> COMPLETION
                    mentions("temperature") -> TEMPERATURE
                    mentions("stream") -> STREAM
                    mentions("reasoning_budget") -> BUDGET
                    mentions("reasoning_effort") -> EFFORT
                    mentions("chat_template_kwargs", "enable_thinking", "chat_template_kwargs.enable_thinking") -> TEMPLATE
                    else -> null
                }
                ProtocolType.ANTHROPIC -> when {
                    mentions("tool_choice.disable_parallel_tool_use", "disable_parallel_tool_use") -> CLAUDE_PARALLEL
                    mentions("stop_sequences") -> CLAUDE_STOP
                    mentions("output_config.format", "tool_choice", "top_p") -> null
                    mentions("temperature") -> TEMPERATURE
                    mentions("stream") -> STREAM
                    mentions("output_config.effort", "effort") -> CLAUDE_EFFORT
                    mentions("output_config") && "\"format\"" !in body -> CLAUDE_EFFORT
                    mentions("thinking", "budget_tokens", "thinking.budget_tokens") -> THINKING
                    else -> null
                }
                ProtocolType.GEMINI -> when {
                    mentions("generationconfig.stopsequences", "stopsequences") -> GEMINI_STOP
                    mentions("generationconfig.temperature", "temperature") -> GEMINI_TEMPERATURE
                    mentions("generationconfig.thinkingconfig", "generationconfig.thinkingconfig.thinkingbudget",
                        "thinkingconfig", "thinkingbudget") -> GEMINI_THINKING
                    else -> null
                }
                ProtocolType.OLLAMA -> when {
                    mentions("options.stop", "stop") -> OLLAMA_STOP
                    mentions("options.temperature", "temperature") -> OLLAMA_TEMPERATURE
                    mentions("stream") -> STREAM
                    mentions("think") -> OLLAMA_THINK
                    else -> null
                }
            } ?: return null
            val valueError = listOf("unsupported_value", "unsupported value", "invalid_value", "invalid value",
                "supported values", "must be", "only supports", "out of range").any(text::contains)
            if (choice == COMPLETION && valueError && "max_completion_tokens" !in text) return null
            val original = Json.parseToJsonElement(body).jsonObject
            if (choice.apply(original) === original) return null
            val remember = !valueError && listOf("unsupported_parameter", "unsupported parameter", "unknown parameter",
                "unrecognized request argument", "unexpected keyword", "extra_forbidden", "extra fields").any(text::contains)
            return Rejection(choice, remember)
        }
    }
}