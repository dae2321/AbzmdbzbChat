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

/** Agent 权限模式（对齐 Codex 的审批 / 沙箱档位思路）：只读 / 每次询问 / 全部自动。 */
@Serializable
enum class AgentAccessMode(val label: String, val description: String) {
    READ_ONLY("只读", "只向模型提供只读工具，写文件、改文件、执行命令与浏览器点击输入等不可用"),
    ASK("询问", "只读工具自动执行；写文件、改文件、执行命令、浏览器点击输入等每次弹窗确认"),
    AUTO("自动", "所有工具自动执行，不再弹窗确认，请确认工作目录与 MCP Server 可信"),
}

@Serializable
data class AppSettings(
    val themeMode: String = "system", // dark / light / system
    val streamResumeEnabled: Boolean = true,
    val maxRetries: Int = 6,
    val systemPrompt: String = "",
    /** Agent 模式：允许模型调用工具（多步循环）；桌面端提供文件、命令、网页工具 */
    val agentEnabled: Boolean = true,
    /** Agent 权限模式：READ_ONLY / ASK / AUTO */
    val agentAccessMode: AgentAccessMode = AgentAccessMode.ASK,
    /** Agent 工作目录（相对路径基于此解析）；留空使用平台默认目录 */
    val workspaceDir: String = "",
    /** 额外 Skill 扫描目录（SKILL.md 所在技能的父目录）；留空只扫默认目录 */
    val skillsDir: String = "",
)

@Serializable
data class GatewayConfig(
    val providers: List<ProviderConfig> = emptyList(),
    val settings: AppSettings = AppSettings(),
    val defaultModel: String = "",
    /** MCP Servers：启用后自动连接并把工具注册进 Agent */
    val mcpServers: List<McpServerConfig> = emptyList(),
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