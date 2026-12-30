package com.abzmdbzb.chat.core.model

const val DIRECT_MODEL_PREFIX = "direct:"

/** 直连模型在客户端内部的选择键：direct:<providerId>:<modelId>。 */
fun directModelKey(providerId: String, modelId: String): String = "$DIRECT_MODEL_PREFIX$providerId:$modelId"

/** 解析直连模型选择键；普通网关模型 ID 返回 null。 */
fun parseDirectModelKey(key: String): Pair<String, String>? {
    if (!key.startsWith(DIRECT_MODEL_PREFIX)) return null
    val rest = key.removePrefix(DIRECT_MODEL_PREFIX)
    val idx = rest.indexOf(':')
    if (idx <= 0 || idx >= rest.length - 1) return null
    return rest.substring(0, idx) to rest.substring(idx + 1)
}

val DEFAULT_AGENTS: List<AgentConfig> = listOf(
    AgentConfig(
        id = "general",
        name = "通用助手",
        description = "日常问答、写作与通用任务",
        systemPrompt = "",
    ),
    AgentConfig(
        id = "coder",
        name = "代码工程师",
        description = "阅读项目、直接修改代码并说明改动",
        systemPrompt = "优先阅读现有项目结构与代码，直接完成修改，并用简洁的中文说明改了哪些文件、做了什么。",
    ),
    AgentConfig(
        id = "researcher",
        name = "资料研究员",
        description = "查网页、核对事实并整理结论",
        systemPrompt = "先用内置浏览器与网页工具查证事实，再给出结构清晰的结论；不确定的信息要明确标注。",
    ),
)

/** 补齐智能体配置：首次升级时写入默认智能体，并校正当前选中的智能体 ID。 */
fun ensureAgents(settings: AppSettings): AppSettings {
    val list = settings.agents.ifEmpty { DEFAULT_AGENTS }
    val active = settings.activeAgentId.takeIf { id -> list.any { it.id == id } } ?: list.first().id
    if (list == settings.agents && active == settings.activeAgentId) return settings
    return settings.copy(agents = list, activeAgentId = active)
}

/** 从目录路径取工作区默认名称（取最后一级目录名）。 */
fun workspaceNameFromPath(path: String): String {
    val trimmed = path.trim().trimEnd('/', '\\')
    val name = trimmed.substringAfterLast('/').substringAfterLast('\\').trim()
    return name.ifBlank { "工作区" }
}

/**
 * 补齐 / 校正工作区配置：
 * - 始终包含「默认工作区」；旧版本没有 workspaces 字段时，用此前手动设置的 workspaceDir 迁移为默认工作区目录；
 * - activeWorkspaceId 无效时回落到默认工作区；
 * - workspaceDir 始终与当前选中的工作区目录保持一致。
 */
fun ensureWorkspaces(settings: AppSettings, fallbackDir: String): AppSettings {
    val fallback = fallbackDir.trim().ifBlank { "." }
    val list = settings.workspaces.map { ws ->
        val path = ws.path.trim().ifBlank { fallback }
        ws.copy(path = path, name = ws.name.trim().ifBlank { workspaceNameFromPath(path) })
    }.toMutableList()
    if (list.none { it.id == DEFAULT_WORKSPACE_ID }) {
        val defaultPath = if (list.isEmpty()) settings.workspaceDir.trim().ifBlank { fallback } else fallback
        list.add(0, WorkspaceConfig(id = DEFAULT_WORKSPACE_ID, name = DEFAULT_WORKSPACE_NAME, path = defaultPath))
    }
    val activeId = settings.activeWorkspaceId.takeIf { id -> list.any { it.id == id } } ?: DEFAULT_WORKSPACE_ID
    val activePath = list.first { it.id == activeId }.path
    return settings.copy(workspaces = list, activeWorkspaceId = activeId, workspaceDir = activePath)
}

/** 旧版桌面端默认工作区是用户主目录；升级后把仍指向该目录的默认工作区迁到安装目录 data/workspace。 */
fun AppSettings.migrateLegacyDefaultWorkspace(legacyDir: String, newDefaultDir: String): AppSettings {
    val legacy = legacyDir.trim().trimEnd('/', '\\')
    val target = newDefaultDir.trim()
    if (legacy.isBlank() || target.isBlank() || legacy.equals(target, ignoreCase = true)) return this
    fun isLegacy(path: String): Boolean = path.trim().trimEnd('/', '\\').equals(legacy, ignoreCase = true)
    var changed = false
    val migratedWorkspaces = workspaces.map { ws ->
        if (ws.id == DEFAULT_WORKSPACE_ID && isLegacy(ws.path)) {
            changed = true
            ws.copy(path = target)
        } else ws
    }
    val migratedWorkspaceDir = if (isLegacy(workspaceDir)) {
        changed = true
        target
    } else workspaceDir
    return if (changed) copy(workspaces = migratedWorkspaces, workspaceDir = migratedWorkspaceDir) else this
}

/** 旧版本通过 Tailscale Funnel 的 ts.net 地址访问网关，升级后自动迁到自有域名。 */
fun AppSettings.migrateLegacyGatewayUrl(): AppSettings {
    val current = gatewayUrl.trim().trimEnd('/')
    if (current.isNotEmpty() && !current.contains(".ts.net", ignoreCase = true)) return this
    return copy(gatewayUrl = DEFAULT_REMOTE_GATEWAY_URL)
}
