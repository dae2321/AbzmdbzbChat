package com.abzmdbzb.chat.core.tools

internal actual suspend fun runToolInterruptibly(action: () -> Result<ToolOutput>): Result<ToolOutput> =
    kotlinx.coroutines.runInterruptible(kotlinx.coroutines.Dispatchers.IO, action)

actual fun platformToolDefs(workspaceDir: () -> String): List<ToolDef> = emptyList()