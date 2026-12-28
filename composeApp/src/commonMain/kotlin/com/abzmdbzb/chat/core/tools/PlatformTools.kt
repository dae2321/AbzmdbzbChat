package com.abzmdbzb.chat.core.tools

/** 平台专属工具：桌面端提供文件 / 终端 / 网页抓取，Android 端暂不提供（返回空列表）。 */
expect fun platformToolDefs(supplementSearch: () -> Boolean = { false }, workspaceDir: () -> String): List<ToolDef>

internal expect suspend fun runToolInterruptibly(action: () -> Result<ToolOutput>): Result<ToolOutput>