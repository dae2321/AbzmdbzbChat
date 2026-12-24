package com.abzmdbzb.chat.core.mcp

import com.abzmdbzb.chat.core.model.McpServerConfig
import com.abzmdbzb.chat.core.model.McpSyncResult
import kotlinx.serialization.json.JsonObject

actual fun createMcpRuntime(): McpRuntime = AndroidMcpRuntime()

/** Android 端暂不提供 MCP 客户端（stdio 子进程与桌面工作区工具仅桌面端支持）。 */
private class AndroidMcpRuntime : McpRuntime {
    override fun sync(server: McpServerConfig): McpSyncResult =
        McpSyncResult(server.id, false, error = "MCP 目前仅支持桌面端（Windows）")

    override fun call(server: McpServerConfig, toolName: String, arguments: JsonObject): String =
        throw UnsupportedOperationException("MCP 目前仅支持桌面端（Windows）")

    override fun disconnect(serverId: String) {}

    override fun retain(serverIds: Set<String>) {}

    override fun shutdown() {}
}