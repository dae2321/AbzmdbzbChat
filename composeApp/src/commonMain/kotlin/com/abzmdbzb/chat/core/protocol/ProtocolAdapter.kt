package com.abzmdbzb.chat.core.protocol

import com.abzmdbzb.chat.core.model.KeyConfig
import com.abzmdbzb.chat.core.model.ProtocolType
import com.abzmdbzb.chat.core.model.ProviderConfig
import com.abzmdbzb.chat.core.model.ReasoningDirective
import com.abzmdbzb.chat.model.ChatMessage

/**
 * 协议适配器接口。默认实现是 [ProtocolTranslator]（OpenAI / Anthropic / Gemini / Ollama）。
 * 作为名为 `models` 的服务由插件提供，可被其他实现替换。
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
    ): BuiltRequest = ProtocolTranslator.buildChatRequest(
        provider, key, model, messages, stream, systemPrompt, temperature, tools, maxTokens, reasoningEffort,
        reasoningDirective,
    )

    override fun parseStreamLine(protocol: ProtocolType, rawLine: String, state: StreamParseState): List<ChatDelta> =
        ProtocolTranslator.parseStreamLine(protocol, rawLine, state)

    override fun parseNonStreamResponse(protocol: ProtocolType, body: String): ChatDelta =
        ProtocolTranslator.parseNonStreamResponse(protocol, body)

    override fun buildModelsRequest(provider: ProviderConfig, key: KeyConfig): SimpleHttpRequest =
        ProtocolTranslator.buildModelsRequest(provider, key)

    override fun parseModels(protocol: ProtocolType, body: String): List<ModelInfo> =
        ProtocolTranslator.parseModels(protocol, body)

    override fun extractErrorMessage(statusCode: Int, body: String): String =
        ProtocolTranslator.extractErrorMessage(statusCode, body)

    override fun parseRetryAfter(headers: Map<String, String>): Int? =
        ProtocolTranslator.parseRetryAfter(headers)
}