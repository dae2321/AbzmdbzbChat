package com.abzmdbzb.chat.core.mcp

import com.abzmdbzb.chat.core.model.McpServerConfig
import com.abzmdbzb.chat.core.model.McpSyncResult
import kotlinx.serialization.json.JsonObject

/**
 * 平台 MCP 运行时：负责与 MCP Server 建立连接、列出工具并调用工具。
 * 桌面端支持 stdio 与 Streamable HTTP；Android 端未实现（返回不支持错误）。
 * 所有方法均为阻塞调用，界面/Agent 应在后台线程调用。
 */
interface McpRuntime {
    /** 连接（或重连）服务器并拉取 tools/list；失败返回 ok=false 与 error。 */
    fun sync(server: McpServerConfig): McpSyncResult

    /** 调用工具；失败抛出带说明的异常。 */
    fun call(server: McpServerConfig, toolName: String, arguments: JsonObject): String

    /** 断开指定服务器连接与子进程。 */
    fun disconnect(serverId: String)

    /** 断开不在保留集合中的连接（配置删除/停用时调用）。 */
    fun retain(serverIds: Set<String>) {}

    /** 退出时关闭所有连接与子进程。 */
    fun shutdown()
}

expect fun createMcpRuntime(): McpRuntime