package com.abzmdbzb.chat.core.model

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
