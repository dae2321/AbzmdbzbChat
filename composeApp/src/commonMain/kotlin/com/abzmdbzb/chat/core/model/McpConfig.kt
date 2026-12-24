package com.abzmdbzb.chat.core.model

import kotlinx.serialization.Serializable

/** MCP 传输方式：本地进程 stdio 或远程 Streamable HTTP。 */
@Serializable
enum class McpTransportType(val label: String) {
    STDIO("本地进程 (stdio)"),
    HTTP("远程 HTTP"),
}

/** 一个 MCP Server 配置，持久化在 gateway_config.json 的 mcpServers 字段。 */
@Serializable
data class McpServerConfig(
    val id: String = newId("mcp"),
    val name: String = "",
    val enabled: Boolean = true,
    val transport: McpTransportType = McpTransportType.STDIO,
    /** STDIO：启动命令（如 npx / uvx / python） */
    val command: String = "",
    val args: List<String> = emptyList(),
    val env: Map<String, String> = emptyMap(),
    val cwd: String = "",
    /** HTTP：Streamable HTTP 端点地址（如 https://example.com/mcp） */
    val url: String = "",
    /** HTTP：可选 Bearer Token */
    val token: String = "",
    /** true 时该服务器的工具无需审批直接执行；false 时只读工具自动放行、其余每次确认 */
    val autoApprove: Boolean = false,
)

/** 从 MCP 服务器发现的工具。 */
data class McpToolInfo(
    val name: String,
    val description: String,
    val inputSchema: String,
    val readOnly: Boolean = false,
)

/** 连接/刷新一个 MCP Server 的结果。 */
data class McpSyncResult(
    val serverId: String,
    val ok: Boolean,
    val tools: List<McpToolInfo> = emptyList(),
    val protocolVersion: String = "",
    val error: String? = null,
)

/** 供界面展示的 MCP Server 状态。 */
data class McpServerStatus(
    val serverId: String,
    val connected: Boolean,
    val toolNames: List<String> = emptyList(),
    val error: String? = null,
)