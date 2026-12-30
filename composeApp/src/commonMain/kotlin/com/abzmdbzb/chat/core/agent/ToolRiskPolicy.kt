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
            val root = workspaceDir.trim()
            if (root.isNotEmpty() && path.isNotBlank() && !isInsideWorkspace(path, root)) return true
        }
        if (toolName.startsWith("computer_") && toolName !in setOf("computer_screenshot", "computer_window_list")) return true
        if (toolName.contains("submit") || toolName.contains("click") || toolName.contains("type")) return true
        return false
    }
}

/** 路径必须归一化后落在工作区内；处理 ./、../、绝对路径与 Windows 盘符/反斜杠（参考 Harness scope 契约）。 */
internal fun isInsideWorkspace(path: String, workspaceDir: String): Boolean {
    val rootNorm = normalizePath(workspaceDir)
    val candidate = if (isAbsolutePath(path)) normalizePath(path) else normalizePath("$workspaceDir/$path")
    return candidate == rootNorm || candidate.startsWith("$rootNorm/")
}

private fun isAbsolutePath(path: String): Boolean {
    val p = path.replace('\\', '/')
    return p.startsWith("/") || Regex("^[A-Za-z]:/").containsMatchIn(p)
}

private fun normalizePath(path: String): String {
    val p = path.replace('\\', '/')
    val drive = Regex("^[A-Za-z]:/").find(p)?.value
    val prefix = drive ?: if (p.startsWith("/")) "/" else ""
    val parts = p.removePrefix(prefix).split('/').fold(ArrayList<String>()) { acc, seg ->
        when {
            seg.isEmpty() || seg == "." -> acc
            seg == ".." -> { if (acc.isNotEmpty()) acc.removeAt(acc.lastIndex); acc }
            else -> { acc.add(seg); acc }
        }
    }
    return (prefix + parts.joinToString("/")).trimEnd('/').lowercase()
}
