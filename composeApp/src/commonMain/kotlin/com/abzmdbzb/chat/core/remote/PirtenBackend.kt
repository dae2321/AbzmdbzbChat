package com.abzmdbzb.chat.core.remote

import com.abzmdbzb.chat.core.engine.ChatBackend
import com.abzmdbzb.chat.core.engine.ChatResult
import com.abzmdbzb.chat.core.model.KeyConfig
import com.abzmdbzb.chat.core.model.ProtocolType
import com.abzmdbzb.chat.core.model.ProviderConfig
import com.abzmdbzb.chat.core.model.generationFor
import com.abzmdbzb.chat.core.model.parseDirectModelKey
import com.abzmdbzb.chat.core.model.resolveRequestMaxTokens
import com.abzmdbzb.chat.core.model.resolveRequestTemperature
import com.abzmdbzb.chat.core.net.HttpRequest
import com.abzmdbzb.chat.core.net.HttpStatusException
import com.abzmdbzb.chat.core.net.HttpTransport
import com.abzmdbzb.chat.core.protocol.ChatDelta
import com.abzmdbzb.chat.core.protocol.ChatStream
import com.abzmdbzb.chat.core.protocol.ProtocolException
import com.abzmdbzb.chat.core.protocol.ProtocolTranslator
import com.abzmdbzb.chat.core.protocol.ToolSpec
import com.abzmdbzb.chat.core.store.nowMillis
import com.abzmdbzb.chat.model.PirtenSession
import com.abzmdbzb.chat.model.UsageInfo
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*

internal interface PirtenBackend {
    companion object {
        const val MODEL = "gpt-6.3-astra"
        const val URL = "https://api.pirten.com/v1"
        const val GEMINI_BASE_URL = "https://api.pirten.com"
        const val GEMINI_DEFAULT_MODEL = "gemini-4-neon-high"
        /** 官方 Gemini 客户端 UA 前缀：/v1beta 入口仅放行官方 Gemini CLI 与 OpenCode 客户端特征。 */
        const val GEMINI_UA = "GeminiCLI/0.20.0/gemini-4-neon-high (win32; x64)"
        val GPT_MODELS: List<Pair<String, String>> = listOf(
            "gpt-6.3-astra" to "GPT-6.3 Astra",
            "gpt-6.2-sol" to "GPT-6.2 Sol",
        )
        val CODEX_EFFORTS: List<Pair<String, String>> = listOf(
            "auto" to "自动", "low" to "低", "medium" to "中", "high" to "高",
        )
        val secret = Regex("""sk-[A-Za-z0-9_-]{20,}|-----BEGIN [A-Z ]*PRIVATE KEY-----""")
    }

    suspend fun prepare(directory: String)

    suspend fun run(
        localId: String, session: PirtenSession, key: String, text: String, readOnly: Boolean,
        model: String = MODEL, effort: String = "",
        persist: (PirtenSession) -> Unit,
        render: (String, String, UsageInfo?) -> Unit,
        approve: suspend (String, String) -> Boolean,
    )
}

/**
 * Pirten Gemini 分组：与 OpenAI 分组的 Codex CLI 流程分开，直接走官方 Gemini 原生 /v1beta 接口。
 * 密钥仅由内存回调提供，不写入任何本地配置文件；思考档位用 Gemini 3/4 的 thinkingLevel 传递。
 */
internal class PirtenGeminiBackend(
    private val transport: HttpTransport,
    private val apiKeyProvider: () -> String,
) : ChatBackend {
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun chat(
        config: com.abzmdbzb.chat.core.model.GatewayConfig,
        model: String,
        messages: List<com.abzmdbzb.chat.model.ChatMessage>,
        systemPrompt: String,
        temperature: Float?,
        tools: List<ToolSpec>,
        maxTokens: Int?,
        maxOutputTokens: Int?,
        onDelta: suspend (ChatDelta) -> Unit,
    ): ChatResult {
        val started = nowMillis()
        val modelId = parseDirectModelKey(model)?.second ?: model
        val displayModel = "Pirten / $modelId"
        val keyValue = apiKeyProvider().trim()
        if (keyValue.isEmpty()) {
            return ChatResult(success = false, error = "请填写 Gemini 分组密钥（OpenAI 分组密钥不能用于此接口）", model = displayModel)
        }
        val provider = ProviderConfig(
            id = "pirten_gemini",
            name = "Pirten Gemini",
            protocol = ProtocolType.GEMINI,
            baseUrl = PirtenBackend.GEMINI_BASE_URL,
            keys = listOf(KeyConfig(id = "pirten_gemini_mem", label = "Gemini 分组", apiKey = keyValue)),
            models = listOf(modelId),
        )
        val gen = config.settings.generationFor(model)
        val built = ProtocolTranslator.buildChatRequest(
            provider = provider,
            key = provider.keys.first(),
            model = modelId,
            messages = messages,
            stream = true,
            systemPrompt = systemPrompt.ifBlank { config.settings.systemPrompt },
            temperature = resolveRequestTemperature(temperature, gen),
            tools = tools,
            maxTokens = resolveRequestMaxTokens(maxTokens, maxOutputTokens, gen),
            reasoningEffort = gen.reasoningEffort,
        )
        val body = patchThinkingConfig(built.body, modelId, gen.reasoningEffort)
        val stream = ChatStream(ProtocolType.GEMINI)
        return try {
            transport.stream(
                HttpRequest(
                    url = built.url,
                    method = "POST",
                    headers = built.headers + mapOf(
                        "Accept" to "text/event-stream, application/json",
                        "User-Agent" to PirtenBackend.GEMINI_UA,
                    ),
                    body = body,
                    readTimeoutMs = 300_000,
                )
            ).collect { rawLine ->
                for (delta in ProtocolTranslator.parseStreamLine(ProtocolType.GEMINI, rawLine, stream.state)) {
                    stream.append(delta, onDelta)
                }
            }
            val calls = stream.complete(onDelta)
            ChatResult(
                success = true,
                content = stream.content.toString(),
                reasoning = stream.reasoning.toString(),
                finishReason = stream.finish,
                usage = stream.usage,
                model = displayModel,
                providerName = "Pirten Gemini",
                keyLabel = "Gemini 分组",
                attempts = 1,
                elapsedMs = nowMillis() - started,
                toolCalls = calls,
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            ChatResult(
                success = false,
                content = stream.content.toString(),
                reasoning = stream.reasoning.toString(),
                error = friendlyError(t, keyValue),
                model = displayModel,
                providerName = "Pirten Gemini",
                attempts = 1,
                elapsedMs = nowMillis() - started,
            )
        }
    }

    private fun patchThinkingConfig(body: String, modelId: String, effort: String): String {
        val level = when (effort.trim().lowercase()) {
            "low", "minimal" -> "low"
            "medium" -> "medium"
            "high", "xhigh", "max" -> "high"
            "off", "none" -> "low"
            else -> null
        }
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return body
        val genObj = root["generationConfig"] as? JsonObject ?: return body
        val lower = modelId.lowercase()
        val isModernGemini = lower.startsWith("gemini-3") || lower.startsWith("gemini-4")
        if (!isModernGemini && level == null) return body
        val newGen = kotlinx.serialization.json.buildJsonObject {
            genObj.forEach { (k, v) -> if (k != "thinkingConfig") put(k, v) }
            if (level != null) {
                putJsonObject("thinkingConfig") { put("thinkingLevel", level) }
            }
        }
        return kotlinx.serialization.json.buildJsonObject {
            root.forEach { (k, v) -> if (k != "generationConfig") put(k, v) }
            put("generationConfig", newGen)
        }.toString()
    }

    private fun friendlyError(t: Throwable, key: String): String = when (t) {
        is HttpStatusException -> ProtocolTranslator.extractErrorMessage(t.code, t.responseBody).replace(key, "[已隐藏]")
        is ProtocolException -> (t.message ?: "上游协议解析失败").replace(key, "[已隐藏]")
        else -> (t.message ?: "网络错误").replace(key, "[已隐藏]")
    }
}
