package com.abzmdbzb.chat.core.model

import kotlinx.serialization.Serializable
import kotlin.random.Random

@Serializable
enum class ProtocolType(val label: String) {
    OPENAI("OpenAI 兼容"),
    ANTHROPIC("Anthropic Messages"),
    GEMINI("Gemini"),
    OLLAMA("Ollama"),
}

@Serializable
data class KeyConfig(
    val id: String = newId("key"),
    val label: String = "",
    val apiKey: String = "",
    val weight: Float = 1.0f,
    /** per-key RPM 软忙阈值；0 表示使用默认 38。 */
    val switchThreshold: Int = 0,
    val modelType: String = "any",
    val enabled: Boolean = true,
)

@Serializable
data class ProviderConfig(
    val id: String = newId("prov"),
    val name: String = "",
    val protocol: ProtocolType = ProtocolType.OPENAI,
    val baseUrl: String = "",
    val keys: List<KeyConfig> = emptyList(),
    val models: List<String> = emptyList(),
    val enabled: Boolean = true,
    val anthropicVersion: String = "2023-06-01",
)

@Serializable
data class AppSettings(
    val themeMode: String = "system", // dark / light / system
    val streamResumeEnabled: Boolean = true,
    val maxRetries: Int = 6,
    val systemPrompt: String = "",
)

@Serializable
data class GatewayConfig(
    val providers: List<ProviderConfig> = emptyList(),
    val settings: AppSettings = AppSettings(),
    val defaultModel: String = "",
)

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

fun newId(prefix: String): String {
    val hex = buildString {
        repeat(10) { append("0123456789abcdef"[Random.nextInt(16)]) }
    }
    return "${prefix}_$hex"
}