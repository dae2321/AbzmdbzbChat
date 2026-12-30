package com.abzmdbzb.chat.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.abzmdbzb.chat.AppController
import com.abzmdbzb.chat.core.model.McpServerConfig
import com.abzmdbzb.chat.core.model.McpServerStatus
import com.abzmdbzb.chat.core.model.McpTransportType
import com.abzmdbzb.chat.core.model.newId
import com.abzmdbzb.chat.core.skill.SkillCatalog
import com.abzmdbzb.chat.core.skill.SkillInfo
import com.abzmdbzb.chat.ui.theme.AppColors
import com.abzmdbzb.chat.ui.theme.appMonoFont

// ---------------------------------------------------------------------------
// MCP Server 管理
// ---------------------------------------------------------------------------

@Composable
fun McpTab(controller: AppController) {
    val colors = MaterialTheme.colorScheme
    val servers = controller.config.mcpServers
    val statuses = controller.mcpStatuses
    var showEditor by remember { mutableStateOf(false) }
    var editingServer by remember { mutableStateOf<McpServerConfig?>(null) }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        StudioPageHeader(
            title = "MCP 服务器",
            subtitle = "把外部 MCP 工具接入 Agent：连接成功后自动注册为 mcp__<服务器>__<工具>，模型在需要时调用。",
            action = {
                StudioButton(
                    text = if (controller.mcpSyncing) "连接中…" else "刷新连接",
                    onClick = { controller.reloadMcp() },
                    enabled = !controller.mcpSyncing,
                    leadingIcon = AppIcons.Refresh,
                )
                StudioButton(
                    text = "添加服务器",
                    primary = true,
                    onClick = { editingServer = null; showEditor = true },
                    leadingIcon = AppIcons.Add,
                )
            },
        )

        if (servers.isEmpty()) {
            StudioPanel {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("还没有配置 MCP Server", fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
                        Spacer(Modifier.height(5.dp))
                        Text(
                            "本地 stdio 填写命令与参数（如 npx、uvx）；远程 HTTP 填写端点 URL 与可选 Token。",
                            fontSize = 12.sp, lineHeight = 19.sp, color = colors.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    StudioButton("添加", compact = true, leadingIcon = AppIcons.Add, onClick = { editingServer = null; showEditor = true })
                }
            }
        } else {
            servers.forEach { server ->
                McpServerCard(
                    server = server,
                    status = statuses[server.id],
                    syncing = controller.mcpSyncing,
                    controller = controller,
                    onEdit = { editingServer = it; showEditor = true },
                )
            }
        }

        StudioPanel(title = "运行与安全说明", contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp)) {
            Text(
                "· 配置保存在 gateway_config.json 的 mcpServers 字段，随配置持久化。\n" +
                    "· 工具默认每次调用前弹窗确认；声明只读注解（readOnlyHint）或开启「自动放行」时免确认。\n" +
                    "· STDIO 直接执行本地进程，请只添加可信服务器；HTTP Token 明文保存在本机。\n" +
                    "· 单次工具调用最长等待 300 秒；客户端退出时自动关闭 MCP 子进程。",
                fontSize = 12.sp, lineHeight = 21.sp, color = colors.onSurfaceVariant,
            )
        }
    }

    if (showEditor) {
        McpServerEditorDialog(
            initial = editingServer,
            controller = controller,
            onDismiss = { showEditor = false },
        ) { saved ->
            val list = controller.config.mcpServers
            val updated = if (list.any { it.id == saved.id }) {
                list.map { if (it.id == saved.id) saved else it }
            } else {
                list + saved
            }
            controller.updateConfig(controller.config.copy(mcpServers = updated))
            controller.notice = "已保存 MCP Server：${saved.name.ifBlank { saved.id }}"
            showEditor = false
        }
    }
}

@Composable
private fun McpServerCard(
    server: McpServerConfig,
    status: McpServerStatus?,
    syncing: Boolean,
    controller: AppController,
    onEdit: (McpServerConfig) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var testing by remember(server.id) { mutableStateOf(false) }
    var testMsg by remember(server.id) { mutableStateOf<String?>(null) }
    var confirmDelete by remember(server.id) { mutableStateOf(false) }

    val stateColor = when {
        !server.enabled -> colors.onSurfaceVariant
        status?.connected == true -> AppColors.Emerald
        syncing -> AppColors.Amber
        else -> AppColors.Rose
    }
    val stateLabel = when {
        !server.enabled -> "已停用"
        status?.connected == true -> "已连接 · ${status.toolNames.size} 个工具"
        syncing -> "连接中"
        else -> "未连接"
    }

    StudioPanel {
        Column(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(AppIcons.Plug, null, Modifier.size(14.dp), tint = stateColor)
                Spacer(Modifier.width(8.dp))
                Text(
                    server.name.ifBlank { server.id },
                    fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                )
                StudioBadge(stateLabel, color = stateColor)
                Spacer(Modifier.width(12.dp))
                StudioSwitch(
                    checked = server.enabled,
                    onCheckedChange = { enabled ->
                        controller.updateConfig(
                            controller.config.copy(
                                mcpServers = controller.config.mcpServers.map { if (it.id == server.id) it.copy(enabled = enabled) else it },
                            ),
                        )
                    },
                )
            }

            Spacer(Modifier.height(10.dp))
            Text(
                if (server.transport == McpTransportType.STDIO) {
                    buildString {
                        append(server.command.ifBlank { "（未填写命令）" })
                        if (server.args.isNotEmpty()) append(" ").append(server.args.joinToString(" "))
                        if (server.cwd.isNotBlank()) append("  ·  ").append(server.cwd)
                    }
                } else {
                    server.url.ifBlank { "（未填写地址）" }
                },
                fontSize = 11.5.sp, lineHeight = 18.sp, color = colors.onSurfaceVariant, fontFamily = appMonoFont(),
                maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                    .background(colors.surfaceContainerLow).padding(horizontal = 10.dp, vertical = 8.dp),
            )

            if (server.enabled && status != null && !status.connected && !status.error.isNullOrBlank()) {
                Spacer(Modifier.height(8.dp))
                StudioNotice("连接失败：${status.error}", ok = false)
            }
            if (status?.connected == true && status.toolNames.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "已注册工具：" + status.toolNames.joinToString("  ·  "),
                    fontSize = 11.sp, lineHeight = 17.sp, color = colors.onSurfaceVariant, fontFamily = appMonoFont(),
                    maxLines = 3, overflow = TextOverflow.Ellipsis,
                )
            }
            testMsg?.let {
                Spacer(Modifier.height(8.dp))
                StudioNotice(it, ok = it.startsWith("MCP 连接成功"))
            }

            Spacer(Modifier.height(8.dp))
            StudioDivider()
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                StudioButton(
                    text = if (testing) "测试中…" else "测试连接",
                    compact = true,
                    enabled = !testing,
                    onClick = {
                        testing = true
                        testMsg = "正在连接…"
                        controller.testMcpServer(server.copy(enabled = true)) { msg ->
                            testMsg = msg
                            if (msg.startsWith("MCP 连接成功") || msg.startsWith("MCP 连接失败")) testing = false
                        }
                    },
                )
                Spacer(Modifier.weight(1f))
                StudioButton("编辑", compact = true, onClick = { onEdit(server) })
                Spacer(Modifier.width(6.dp))
                StudioIconButton(AppIcons.Delete, "删除", onClick = { confirmDelete = true }, size = 30.dp, tint = colors.error)
            }
        }
    }

    if (confirmDelete) {
        StudioConfirmDialog(
            title = "删除 MCP Server「${server.name.ifBlank { server.id }}」？",
            message = "保存后将从配置中移除该服务器，它提供的 MCP 工具也会从 Agent 注销。",
            onConfirm = {
                controller.updateConfig(
                    controller.config.copy(mcpServers = controller.config.mcpServers.filterNot { it.id == server.id }),
                )
                controller.notice = "已删除 MCP Server"
            },
            onDismiss = { confirmDelete = false },
        )
    }
}

@Composable
internal fun McpServerEditorDialog(
    initial: McpServerConfig?,
    controller: AppController,
    onDismiss: () -> Unit,
    saveLabel: String = "保存并连接",
    onSave: (McpServerConfig) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var name by remember { mutableStateOf(initial?.name.orEmpty()) }
    var transport by remember { mutableStateOf(initial?.transport ?: McpTransportType.STDIO) }
    var command by remember { mutableStateOf(initial?.command.orEmpty()) }
    var argsText by remember { mutableStateOf(initial?.args?.joinToString("\n").orEmpty()) }
    var envText by remember { mutableStateOf(initial?.env?.entries?.joinToString("\n") { "${it.key}=${it.value}" }.orEmpty()) }
    var cwd by remember { mutableStateOf(initial?.cwd.orEmpty()) }
    var url by remember { mutableStateOf(initial?.url.orEmpty()) }
    var token by remember { mutableStateOf(initial?.token.orEmpty()) }
    var autoApprove by remember { mutableStateOf(initial?.autoApprove ?: false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }
    var testMsg by remember { mutableStateOf<String?>(null) }

    fun draft(): McpServerConfig {
        val args = argsText.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val env = LinkedHashMap<String, String>()
        for (line in envText.lines()) {
            val t = line.trim()
            if (t.isEmpty() || t.startsWith("#")) continue
            val idx = t.indexOf('=')
            if (idx > 0) env[t.substring(0, idx).trim()] = t.substring(idx + 1).trim()
        }
        return McpServerConfig(
            id = initial?.id ?: newId("mcp"),
            name = name.trim().ifBlank { command.trim().substringAfterLast('/').substringAfterLast('\\').ifBlank { "MCP Server" } },
            enabled = initial?.enabled ?: true,
            transport = transport,
            command = command.trim(),
            args = args,
            env = env,
            cwd = cwd.trim(),
            url = url.trim(),
            token = token.trim(),
            autoApprove = autoApprove,
        )
    }

    fun validate(d: McpServerConfig): String? = when {
        d.transport == McpTransportType.STDIO && d.command.isBlank() -> "请填写启动命令（如 npx、uvx、python）"
        d.transport == McpTransportType.HTTP && d.url.isBlank() -> "请填写 Streamable HTTP 地址"
        d.transport == McpTransportType.HTTP && !d.url.startsWith("http://", true) && !d.url.startsWith("https://", true) ->
            "地址必须以 http:// 或 https:// 开头"
        else -> null
    }

    StudioDialog(
        title = if (initial == null) "添加 MCP Server" else "编辑 MCP Server",
        subtitle = "连接外部进程或 HTTP 服务，把它们的工具暴露给 Agent。",
        onDismiss = onDismiss,
        width = 620.dp,
        icon = AppIcons.Plug,
        footer = {
            StudioButton(
                text = if (testing) "测试中…" else "测试连接",
                compact = true,
                enabled = !testing,
                leadingIcon = AppIcons.Bolt,
                onClick = {
                    val d = draft()
                    val err = validate(d)
                    if (err != null) {
                        errorMsg = err
                    } else {
                        errorMsg = null
                        testing = true
                        testMsg = "正在连接…"
                        controller.testMcpServer(d) { msg ->
                            testMsg = msg
                            if (msg.startsWith("MCP 连接成功") || msg.startsWith("MCP 连接失败")) testing = false
                        }
                    }
                },
            )
            Spacer(Modifier.weight(1f))
            StudioButton("取消", onClick = onDismiss, compact = true)
            StudioButton(
                text = saveLabel,
                primary = true,
                compact = true,
                onClick = {
                    val d = draft()
                    val err = validate(d)
                    if (err != null) errorMsg = err else onSave(d)
                },
            )
        },
    ) {
        StudioTextField(name, { name = it }, label = "名称（工具前缀 mcp__<名称>__）", placeholder = "例如 filesystem / github")

        Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Text("传输方式", fontSize = 12.sp, color = colors.onSurfaceVariant)
            StudioSegmentedRow(
                items = McpTransportType.values().map { it.name to it.label },
                selectedKey = transport.name,
                onSelect = { key -> transport = McpTransportType.valueOf(key); errorMsg = null; testMsg = null },
            )
        }

        if (transport == McpTransportType.STDIO) {
            StudioTextField(command, { command = it; errorMsg = null }, label = "启动命令", placeholder = "npx / uvx / python / node", mono = true)
            StudioTextField(
                argsText, { argsText = it },
                label = "启动参数（每行一个）",
                placeholder = "-y\n@modelcontextprotocol/server-filesystem\nD:\\workspace",
                singleLine = false, minLines = 3, maxLines = 6, mono = true,
            )
            StudioTextField(cwd, { cwd = it }, label = "工作目录（可选）", placeholder = "D:\\workspace", mono = true)
            StudioTextField(
                envText, { envText = it },
                label = "环境变量（每行 KEY=VALUE，可选）",
                placeholder = "API_KEY=xxx",
                singleLine = false, minLines = 2, maxLines = 5, mono = true,
            )
        } else {
            StudioTextField(url, { url = it; errorMsg = null }, label = "Streamable HTTP 地址", placeholder = "https://example.com/mcp", mono = true)
            StudioTextField(token, { token = it }, label = "Bearer Token（可选）", placeholder = "留空表示无需鉴权", mono = true)
        }

        StudioPanel(contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)) {
            StudioToggleRow(
                title = "自动放行工具调用",
                subtitle = "开启后该服务器的所有工具直接执行；关闭时只读工具放行，其余每次确认。",
                checked = autoApprove,
                onCheckedChange = { autoApprove = it },
            )
        }

        errorMsg?.let { StudioNotice(it, ok = false) }
        testMsg?.let { StudioNotice(it, ok = if (it.startsWith("MCP 连接成功")) true else if (it.startsWith("MCP 连接失败")) false else null) }
    }
}

// ---------------------------------------------------------------------------
// Skill 管理
// ---------------------------------------------------------------------------

@Composable
fun SkillsTab(controller: AppController) {
    val colors = MaterialTheme.colorScheme
    val settings = controller.config.settings
    val workspace = controller.effectiveWorkspaceDir()
    var extraDir by remember(settings.skillsDir) { mutableStateOf(settings.skillsDir) }
    var refreshKey by remember { mutableIntStateOf(0) }
    val skills = remember(workspace, settings.skillsDir, refreshKey) {
        SkillCatalog.discover(workspace, settings.skillsDir)
    }
    val roots = remember(workspace, extraDir, settings.skillsDir) {
        val list = ArrayList<String>()
        list.add(SkillCatalog.defaultRoots(workspace, "", includeGlobal = true).firstOrNull().orEmpty())
        list.add("$workspace/.agents/skills")
        list.add("$workspace/skills")
        val extra = extraDir.trim()
        if (extra.isNotEmpty()) list.add(extra)
        list.filter { it.isNotBlank() }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        StudioPageHeader(
            title = "Skills（技能包）",
            subtitle = "每个技能是包含 SKILL.md 的目录。Agent 启动时注入名称与描述，需要时调用 load_skill 加载完整说明和资源。",
            action = {
                StudioButton("重新扫描", compact = true, leadingIcon = AppIcons.Refresh, onClick = { refreshKey++ })
            },
        )

        StudioPanel(title = "扫描目录", subtitle = "默认扫描 .agents/skills 等内置目录，也可指定额外目录") {
            StudioTextField(extraDir, { extraDir = it }, label = "额外 Skill 目录（可留空）", placeholder = "例如 D:\\skills", mono = true)
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                StudioButton("保存目录", primary = true, compact = true, onClick = {
                    controller.updateSettings(settings.copy(skillsDir = extraDir.trim()))
                    controller.notice = "Skill 目录已保存"
                })
                Spacer(Modifier.width(12.dp))
                Text("共 ${skills.size} 个已发现技能", fontSize = 12.sp, color = colors.onSurfaceVariant)
            }
            Spacer(Modifier.height(10.dp))
            StudioDivider()
            Spacer(Modifier.height(8.dp))
            roots.forEach { root ->
                Text("· $root", fontSize = 11.sp, lineHeight = 18.sp, color = colors.onSurfaceVariant, fontFamily = appMonoFont())
            }
        }

        Text("已发现技能（${skills.size}）", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)

        if (skills.isEmpty()) {
            StudioPanel {
                Text(
                    "还没有发现 Skill。在扫描目录下创建 <目录>/<skill-name>/SKILL.md，写入 YAML frontmatter（name、description）即可自动识别。",
                    fontSize = 12.5.sp, lineHeight = 20.sp, color = colors.onSurfaceVariant,
                )
            }
        } else {
            skills.forEach { skill -> SkillCard(skill) }
        }

        StudioPanel(title = "SKILL.md 格式参考") {
            Box(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp)).background(colors.surfaceContainerLow).padding(12.dp),
            ) {
                Text(
                    "---\nname: code-review\ndescription: 审查代码改动并指出风险\n---\n\n# 代码审查\n这里写给 Agent 看的详细步骤、约束和示例……",
                    fontSize = 11.5.sp, lineHeight = 19.sp, color = colors.onSurfaceVariant, fontFamily = appMonoFont(),
                )
            }
        }
    }
}

@Composable
private fun SkillCard(skill: SkillInfo) {
    val colors = MaterialTheme.colorScheme
    var expanded by remember(skill.dir) { mutableStateOf(false) }
    var content by remember(skill.dir) { mutableStateOf<String?>(null) }
    val rotation by animateFloatAsState(if (expanded) 180f else 0f, tween(180), label = "skillChevron")

    StudioPanel(contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp)) {
        Column(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(skill.name, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        StudioBadge(skill.source, color = colors.onSurfaceVariant)
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        skill.description.ifBlank { "（无描述）" },
                        fontSize = 12.sp, lineHeight = 18.sp, color = colors.onSurfaceVariant,
                        maxLines = if (expanded) 6 else 2, overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(10.dp))
                StudioButton(if (expanded) "收起" else "查看内容", compact = true, onClick = {
                    if (!expanded && content == null) {
                        content = runCatching { SkillCatalog.readContent(skill) }.getOrNull()
                    }
                    expanded = !expanded
                }, leadingIcon = null)
            }
            Spacer(Modifier.height(6.dp))
            Text(skill.path, fontSize = 10.5.sp, lineHeight = 15.sp, color = colors.onSurfaceVariant.copy(alpha = 0.8f), fontFamily = appMonoFont(), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (expanded) {
                Spacer(Modifier.height(10.dp))
                val text = content
                Box(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp)).background(colors.surfaceContainerLow).padding(12.dp),
                ) {
                    Text(
                        if (text.isNullOrBlank()) "（无法读取 SKILL.md 内容）" else text.take(4000),
                        fontSize = 11.5.sp, lineHeight = 18.sp, color = colors.onSurface, fontFamily = appMonoFont(),
                    )
                }
            }
        }
    }
}
