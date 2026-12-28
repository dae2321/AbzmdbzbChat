package com.abzmdbzb.chat.core.agent

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 「代我审批」模式的硬性风险边界：命中这些规则时不允许审查模型自动放行，必须逐次询问用户。
 * 审查模型只决定低风险、工作区内的操作。
 */
object ToolRiskPolicy {
    private val destructiveCommand = Regex(
        "(?i)(?:^|[\\s;&|])" +
            "(rm\\s+-[rf]|rmdir\\s+/s|del\\s+/[fsq]|remove-item|format\\s|diskpart|shutdown|" +
            "reg\\s+delete|mkfs|dd\\s+if=|git\\s+reset\\s+--hard|git\\s+push\\s+--force|" +
            "chmod\\s+-r|chown\\s|taskkill\\s+/f|stop-process\\s+-force)",
    )
    private val networkExecute = Regex("(?i)(curl|wget|iwr|invoke-webrequest).*(\\|\\s*(sh|bash|iex|python))")

    fun requiresUserConfirmation(toolName: String, args: JsonObject, workspaceDir: String): Boolean {
        val command = args["command"]?.jsonPrimitive?.contentOrNull.orEmpty()
        if (toolName == "run_command" || toolName == "terminal_run") {
            if (destructiveCommand.containsMatchIn(command) || networkExecute.containsMatchIn(command)) return true
            if (command.contains(">") && command.contains("..")) return true
        }
        if (toolName in setOf("write_file", "replace_in_file", "create_file", "delete_file", "rename_file")) {
            val path = args["path"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val root = workspaceDir.trim().trimEnd('\\', '/')
            if (root.isNotEmpty() && path.isNotBlank()) {
                val normalized = path.replace('\\', '/')
                val rootNorm = root.replace('\\', '/')
                if (!normalized.startsWith(rootNorm, ignoreCase = true) && !normalized.startsWith("./") &&
                    !normalized.startsWith("../") && normalized != "." && !normalized.startsWith("/")
                ) return true
            }
        }
        if (toolName.startsWith("computer_") && toolName !in setOf("computer_screenshot", "computer_window_list")) return true
        if (toolName.contains("submit") || toolName.contains("click") || toolName.contains("type")) return true
        return false
    }
}
