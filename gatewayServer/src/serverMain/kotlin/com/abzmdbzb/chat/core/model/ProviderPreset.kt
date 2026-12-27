package com.abzmdbzb.chat.core.model

import kotlinx.serialization.Serializable

@Serializable
data class ProviderPreset(
    val name: String,
    val protocol: ProtocolType,
    val baseUrl: String,
    val hint: String,
)

val PROVIDER_PRESETS: List<ProviderPreset> = listOf(
    ProviderPreset(
        name = "NVIDIA NIM",
        protocol = ProtocolType.OPENAI,
        baseUrl = "https://integrate.api.nvidia.com/v1",
        hint = "密钥池化最常见上游，OpenAI 兼容",
    ),
    ProviderPreset(
        name = "OpenAI 兼容",
        protocol = ProtocolType.OPENAI,
        baseUrl = "https://api.openai.com/v1",
        hint = "任意 OpenAI 兼容服务（DeepSeek / 硅基流动 / OneAPI 等）",
    ),
    ProviderPreset(
        name = "Anthropic",
        protocol = ProtocolType.ANTHROPIC,
        baseUrl = "https://api.anthropic.com",
        hint = "Claude Messages API",
    ),
    ProviderPreset(
        name = "Gemini",
        protocol = ProtocolType.GEMINI,
        baseUrl = "https://generativelanguage.googleapis.com",
        hint = "Google Generative Language API",
    ),
    ProviderPreset(
        name = "Ollama 本地",
        protocol = ProtocolType.OLLAMA,
        baseUrl = "http://127.0.0.1:11434",
        hint = "本机/局域网 Ollama 服务",
    ),
)
