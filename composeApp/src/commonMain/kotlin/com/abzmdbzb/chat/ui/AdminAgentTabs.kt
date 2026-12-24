package com.abzmdbzb.chat.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.abzmdbzb.chat.AppController
import com.abzmdbzb.chat.core.model.McpServerConfig
import com.abzmdbzb.chat.core.model.McpServerStatus
import com.abzmdbzb.chat.core.model.McpTransportType
import com.abzmdbzb.chat.core.model.newId
import com.abzmdbzb.chat.core.skill.SkillCatalog
import com.abzmdbzb.chat.core.skill.SkillInfo
import com.abzmdbzb.chat.ui.theme.AppColors

@Composable
private fun AgentCard(title: String, content: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(18.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape)
            .background(colors.surfaceContainerHigh.copy(alpha = 0.7f))
            .border(1.dp, colors.outline.copy(alpha = 0.7f), shape)
            .padding(14.dp),
    ) {
        Text(title, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
        Spacer(Modifier.height(8.dp))
        content()
    }
}

@Composable
private fun AgentEmptyCard(text: String) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(18.dp)
    Text(
        text,
        fontSize = 12.5.sp,
        lineHeight = 19.sp,
        color = colors.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().clip(shape)
            .background(colors.surfaceContainerHigh.copy(alpha = 0.5f))
            .border(1.dp, colors.outline.copy(alpha = 0.6f), shape)
            .padding(16.dp),
    )
}

@Composable
private fun AgentStateChip(text: String, color: Color) {
    Box(
        Modifier.clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.14f))
            .border(1.dp, color.copy(alpha = 0.4f), RoundedCornerShape(50))
            .padding(horizontal = 8.dp, vertical = 2.dp),
    ) {
        Text(text, fontSize = 10.sp, fontWeight = FontWeight.Medium, color = color, maxLines = 1)
    }
}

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

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "MCP Server（Model Context Protocol）",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = colors.onSurface,
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        "把外部 MCP 服务器的工具接入 Agent：连接成功后自动注册为 mcp__<服务器>__<工具>，模型会在需要时调用。",
                        fontSize = 11.5.sp,
                        lineHeight = 16.sp,
                        color = colors.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = { controller.reloadMcp() },
                    enabled = !controller.mcpSyncing,
                    shape = RoundedCornerShape(50),
                ) { Text(if (controller.mcpSyncing) "连接中…" else "刷新连接", fontSize = 12.5.sp) }
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = {
                        editingServer = null
                        showEditor = true
                    },
                    shape = RoundedCornerShape(50),
                ) { Text("+ 添加", fontSize = 12.5.sp) }
            }
        }
        if (servers.isEmpty()) {
            item {
                AgentEmptyCard(
                    "还没有配置 MCP Server。点右上角「+ 添加」：\n" +
                        "· 本地进程（stdio）：填写命令与每行一个参数，例如 npx / uvx / python；\n" +
                        "· 远程 HTTP：填写 Streamable HTTP 端点 URL 和可选 Bearer Token。"
                )
            }
        }
        items(servers, key = { it.id }) { server ->
            McpServerCard(
                server = server,
                status = statuses[server.id],
                syncing = controller.mcpSyncing,
                controller = controller,
                onEdit = {
                    editingServer = it
                    showEditor = true
                },
            )
        }
        item {
            AgentCard("配置与安全") {
                Text(
                    "· 配置保存在 gateway_config.json 的 mcpServers 字段，随配置一起持久化。\n" +
                        "· 工具默认每次调用前弹窗确认；MCP 工具声明了只读注解（readOnlyHint）或服务器开启「自动放行」时免确认。\n" +
                        "· STDIO 启动命令直接执行本地进程，请只添加可信的 MCP Server；HTTP Token 以明文保存在本机配置中。\n" +
                        "· 工具调用在后台线程执行，最长等待 300 秒；应用退出时会自动关闭 MCP 子进程。",
                    fontSize = 11.5.sp,
                    lineHeight = 17.sp,
                    color = colors.onSurfaceVariant,
                )
            }
        }
        item { Spacer(Modifier.height(12.dp)) }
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
    val shape = RoundedCornerShape(18.dp)
    var testing by remember(server.id) { mutableStateOf(false) }
    var testMsg by remember(server.id) { mutableStateOf<String?>(null) }
    var confirmDelete by remember(server.id) { mutableStateOf(false) }

    Column(
        Modifier.fillMaxWidth().clip(shape)
            .background(colors.surfaceContainerHigh.copy(alpha = 0.7f))
            .border(1.dp, colors.outline.copy(alpha = 0.7f), shape)
            .padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(8.dp).clip(CircleShape).background(
                    when {
                        !server.enabled -> colors.outline
                        status?.connected == true -> AppColors.Emerald
                        syncing -> AppColors.Amber
                        else -> AppColors.Rose
                    }
                ),
            )
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    server.name.ifBlank { server.id },
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    server.transport.label,
                    fontSize = 10.5.sp,
                    color = colors.onSurfaceVariant,
                )
            }
            AgentStateChip(
                when {
                    !server.enabled -> "已停用"
                    status?.connected == true -> "已连接 · ${status.toolNames.size} 个工具"
                    syncing -> "连接中"
                    else -> "未连接"
                },
                when {
                    !server.enabled -> colors.onSurfaceVariant
                    status?.connected == true -> AppColors.Emerald
                    syncing -> AppColors.Amber
                    else -> AppColors.Rose
                },
            )
            Spacer(Modifier.width(8.dp))
            Switch(
                checked = server.enabled,
                onCheckedChange = { enabled ->
                    controller.updateConfig(
                        controller.config.copy(
                            mcpServers = controller.config.mcpServers.map { if (it.id == server.id) it.copy(enabled = enabled) else it }
                        )
                    )
                },
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            if (server.transport == McpTransportType.STDIO) {
                buildString {
                    append("命令：")
                    append(server.command.ifBlank { "（未填写）" })
                    if (server.args.isNotEmpty()) append(" ").append(server.args.joinToString(" "))
                    if (server.cwd.isNotBlank()) append("  ·  目录：").append(server.cwd)
                }
            } else {
                "地址：${server.url.ifBlank { "（未填写）" }}"
            },
            fontSize = 11.5.sp,
            lineHeight = 16.sp,
            color = colors.onSurfaceVariant,
            fontFamily = FontFamily.Monospace,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
        if (server.enabled && status != null && !status.connected && !status.error.isNullOrBlank()) {
            Spacer(Modifier.height(5.dp))
            Text("连接失败：${status.error}", fontSize = 11.5.sp, lineHeight = 16.sp, color = AppColors.Rose)
        }
        if (status?.connected == true && status.toolNames.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Text(
                "工具：" + status.toolNames.joinToString("、"),
                fontSize = 11.sp,
                lineHeight = 16.sp,
                color = colors.primary,
                fontFamily = FontFamily.Monospace,
            )
        }
        if (testMsg != null) {
            Spacer(Modifier.height(6.dp))
            Text(
                testMsg ?: "",
                fontSize = 11.5.sp,
                lineHeight = 16.sp,
                color = if (testMsg!!.startsWith("MCP 连接成功")) AppColors.Emerald else colors.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TextButton(onClick = { onEdit(server) }) { Text("编辑", fontSize = 12.5.sp) }
            TextButton(
                onClick = {
                    testing = true
                    testMsg = "正在连接…"
                    controller.testMcpServer(server.copy(enabled = true)) { msg ->
                        testMsg = msg
                        if (msg.startsWith("MCP 连接成功") || msg.startsWith("MCP 连接失败")) testing = false
                    }
                },
                enabled = !testing,
            ) { Text(if (testing) "测试中…" else "测试连接", fontSize = 12.5.sp) }
            Spacer(Modifier.weight(1f))
            if (confirmDelete) {
                Text(
                    "确认删除「${server.name.ifBlank { server.id }}」？",
                    fontSize = 11.5.sp,
                    color = colors.onSurfaceVariant,
                )
                TextButton(onClick = { confirmDelete = false }) { Text("取消", fontSize = 12.5.sp) }
                TextButton(onClick = {
                    controller.updateConfig(
                        controller.config.copy(mcpServers = controller.config.mcpServers.filterNot { it.id == server.id })
                    )
                    controller.notice = "已删除 MCP Server"
                }) { Text("确认删除", fontSize = 12.5.sp, color = AppColors.Rose) }
            } else {
                TextButton(onClick = { confirmDelete = true }) { Text("删除", fontSize = 12.5.sp, color = AppColors.Rose) }
            }
        }
    }
}

@Composable
private fun McpServerEditorDialog(
    initial: McpServerConfig?,
    controller: AppController,
    onDismiss: () -> Unit,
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

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = colors.surface,
            tonalElevation = 6.dp,
            modifier = Modifier.fillMaxWidth().fillMaxHeight(0.92f),
        ) {
            Column(Modifier.padding(18.dp)) {
                Text(
                    if (initial == null) "添加 MCP Server" else "编辑 MCP Server",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = colors.onSurface,
                )
                Spacer(Modifier.height(8.dp))
                Column(
                    Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("名称（用于工具前缀 mcp__<名称>__）", fontSize = 12.sp) },
                        placeholder = { Text("例如 filesystem / github", fontSize = 12.sp) },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                    )

                    Text("传输方式", fontSize = 12.sp, color = colors.onSurfaceVariant)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        McpTransportType.values().forEach { t ->
                            EditorChip(t.label, selected = transport == t) {
                                transport = t
                                errorMsg = null
                                testMsg = null
                            }
                        }
                    }

                    if (transport == McpTransportType.STDIO) {
                        OutlinedTextField(
                            value = command,
                            onValueChange = { command = it; errorMsg = null },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("启动命令", fontSize = 12.sp) },
                            placeholder = { Text("npx / uvx / python / node", fontSize = 12.sp) },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                        )
                        OutlinedTextField(
                            value = argsText,
                            onValueChange = { argsText = it },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("启动参数（每行一个）", fontSize = 12.sp) },
                            placeholder = { Text("-y\n@modelcontextprotocol/server-filesystem\nD:\\workspace", fontSize = 12.sp) },
                            minLines = 3,
                            maxLines = 6,
                            shape = RoundedCornerShape(14.dp),
                        )
                        OutlinedTextField(
                            value = cwd,
                            onValueChange = { cwd = it },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("工作目录（可选）", fontSize = 12.sp) },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                        )
                        OutlinedTextField(
                            value = envText,
                            onValueChange = { envText = it },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("环境变量（每行 KEY=VALUE，可选）", fontSize = 12.sp) },
                            minLines = 2,
                            maxLines = 4,
                            shape = RoundedCornerShape(14.dp),
                        )
                    } else {
                        OutlinedTextField(
                            value = url,
                            onValueChange = { url = it; errorMsg = null },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("Streamable HTTP 地址", fontSize = 12.sp) },
                            placeholder = { Text("https://example.com/mcp", fontSize = 12.sp) },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                        )
                        OutlinedTextField(
                            value = token,
                            onValueChange = { token = it },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("Bearer Token（可选）", fontSize = 12.sp) },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                        )
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("自动放行工具调用", fontSize = 13.sp, color = colors.onSurface)
                            Text(
                                "开启后该服务器所有工具无需人工确认直接执行；关闭时只读工具放行，其余每次确认。",
                                fontSize = 11.sp,
                                lineHeight = 15.sp,
                                color = colors.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Switch(checked = autoApprove, onCheckedChange = { autoApprove = it })
                    }

                    if (errorMsg != null) {
                        Text(errorMsg ?: "", fontSize = 11.5.sp, color = AppColors.Rose)
                    }
                    if (testMsg != null) {
                        Text(
                            testMsg ?: "",
                            fontSize = 11.5.sp,
                            lineHeight = 16.sp,
                            color = if (testMsg!!.startsWith("MCP 连接成功")) AppColors.Emerald else colors.onSurfaceVariant,
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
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
                            enabled = !testing,
                            shape = RoundedCornerShape(50),
                        ) { Text(if (testing) "测试中…" else "测试连接", fontSize = 12.5.sp) }
                        Text(
                            "先测试连通性，再保存生效",
                            fontSize = 11.sp,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onDismiss) { Text("取消") }
                    Spacer(Modifier.width(6.dp))
                    Button(
                        onClick = {
                            val d = draft()
                            val err = validate(d)
                            if (err != null) errorMsg = err else onSave(d)
                        },
                        shape = RoundedCornerShape(50),
                    ) { Text("保存并连接") }
                }
            }
        }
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
        val roots = ArrayList<String>()
        roots.add(SkillCatalog.defaultRoots(workspace, "", includeGlobal = true).firstOrNull().orEmpty())
        roots.add("$workspace/.agents/skills")
        roots.add("$workspace/skills")
        val extra = extraDir.trim()
        if (extra.isNotEmpty()) roots.add(extra)
        roots.filter { it.isNotBlank() }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Column {
                Text(
                    "Skills（技能包）",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    color = colors.onSurface,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    "每个技能是包含 SKILL.md 的目录。Agent 启动时会读取技能索引（名称 + 描述）写入系统提示词，需要时调用 load_skill 工具加载完整说明和目录资源。",
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                    color = colors.onSurfaceVariant,
                )
            }
        }
        item {
            AgentCard("Skill 目录") {
                Text("额外 Skill 目录（可留空）", fontSize = 12.sp, color = colors.onSurfaceVariant)
                Spacer(Modifier.height(4.dp))
                OutlinedTextField(
                    value = extraDir,
                    onValueChange = { extraDir = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("例如 D:\\skills", fontSize = 12.sp) },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                )
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            controller.updateSettings(settings.copy(skillsDir = extraDir.trim()))
                            controller.notice = "Skill 目录已保存"
                        },
                        shape = RoundedCornerShape(50),
                    ) { Text("保存目录", fontSize = 12.5.sp) }
                    Text("默认扫描以下目录：", fontSize = 11.5.sp, color = colors.onSurfaceVariant)
                }
                Spacer(Modifier.height(6.dp))
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    roots.forEach { root ->
                        Text(
                            "· $root",
                            fontSize = 10.5.sp,
                            lineHeight = 15.sp,
                            color = colors.onSurfaceVariant,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
            }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "已发现技能（${skills.size}）",
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { refreshKey++ }) { Text("重新扫描", fontSize = 12.5.sp) }
            }
        }
        if (skills.isEmpty()) {
            item {
                AgentEmptyCard(
                    "还没有发现任何 Skill。\n" +
                        "在任意扫描目录下新建文件夹，例如 <工作区>/.agents/skills/my-skill/SKILL.md，写入带 YAML frontmatter 的内容即可自动识别。"
                )
            }
        }
        items(skills, key = { it.dir }) { skill -> SkillCard(skill) }
        item {
            AgentCard("SKILL.md 格式示例") {
                Text(
                    "---\n" +
                        "name: code-review\n" +
                        "description: 审查代码改动并指出风险\n" +
                        "---\n\n" +
                        "# 代码审查\n" +
                        "这里写给 Agent 看的详细步骤、约束和示例……",
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    color = colors.onSurfaceVariant,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }
        item { Spacer(Modifier.height(12.dp)) }
    }
}

@Composable
private fun SkillCard(skill: SkillInfo) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(18.dp)
    var expanded by remember(skill.dir) { mutableStateOf(false) }
    var content by remember(skill.dir) { mutableStateOf<String?>(null) }

    Column(
        Modifier.fillMaxWidth().clip(shape)
            .background(colors.surfaceContainerHigh.copy(alpha = 0.7f))
            .border(1.dp, colors.outline.copy(alpha = 0.7f), shape)
            .padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    skill.name,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    skill.description.ifBlank { "（无描述）" },
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = colors.onSurfaceVariant,
                    maxLines = if (expanded) 6 else 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            TextButton(onClick = {
                if (!expanded && content == null) {
                    content = runCatching { SkillCatalog.readContent(skill) }.getOrNull()
                }
                expanded = !expanded
            }) { Text(if (expanded) "收起" else "查看", fontSize = 12.5.sp) }
        }
        Spacer(Modifier.height(5.dp))
        Text(
            "来源：${skill.source}\n路径：${skill.path}",
            fontSize = 10.5.sp,
            lineHeight = 15.sp,
            color = colors.onSurfaceVariant,
            fontFamily = FontFamily.Monospace,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (expanded) {
            Spacer(Modifier.height(8.dp))
            val text = content
            Text(
                if (text.isNullOrBlank()) "（无法读取 SKILL.md 内容）" else text.take(4000),
                fontSize = 11.5.sp,
                lineHeight = 17.sp,
                color = colors.onSurface,
                fontFamily = FontFamily.Monospace,
            )
        }
    }
}