package com.abzmdbzb.chat.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.abzmdbzb.chat.AppController
import com.abzmdbzb.chat.core.model.McpServerConfig
import com.abzmdbzb.chat.core.model.McpTransportType
import com.abzmdbzb.chat.core.model.ModeConfig
import com.abzmdbzb.chat.core.model.ModeToolGroups
import com.abzmdbzb.chat.core.model.newId
import com.abzmdbzb.chat.core.skill.SkillCatalog
import com.abzmdbzb.chat.ui.theme.appMonoFont
import com.abzmdbzb.chat.ui.theme.AppColors
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues

/**
 * 模式管理：内置逆向 / 网站开发 / 微信小程序开发，以及用户自定义模式。
 * 模式提示词、内置工具组、专属 MCP 与 Skill 目录都在这里按模式独立配置。
 */
@Composable
fun ModesTab(controller: AppController) {
    val colors = MaterialTheme.colorScheme
    val modes = controller.modes()
    val idsKey = modes.map { it.id }
    var selectedId by remember { mutableStateOf("") }
    var initialized by remember { mutableStateOf(false) }
    LaunchedEffect(idsKey) {
        val preferred = controller.settingsModeId.takeIf { id -> modes.any { it.id == id } }
        if (!initialized) {
            selectedId = preferred ?: modes.firstOrNull()?.id.orEmpty()
            initialized = true
        } else if (selectedId.isBlank() || modes.none { it.id == selectedId }) {
            selectedId = preferred ?: modes.firstOrNull()?.id.orEmpty()
        }
    }
    LaunchedEffect(controller.settingsModeId) {
        val focus = controller.settingsModeId
        if (focus.isNotBlank() && modes.any { it.id == focus } && selectedId != focus) selectedId = focus
    }
    val selected = modes.firstOrNull { it.id == selectedId }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        StudioPageHeader(
            title = "会话模式",
            subtitle = "新建空会话时可选择模式，选择后立即锁定，不能切换或退出。模式会话只加载自己的提示词、内置工具、MCP 与 Skill，不加载公共 MCP、公共 Skill、全局智能体提示词与 AGENTS.md。",
            action = {
                StudioButton(
                    text = "新建模式",
                    primary = true,
                    compact = true,
                    leadingIcon = AppIcons.Add,
                    onClick = {
                        val id = newId("mode")
                        val created = ModeConfig(
                            id = id,
                            name = "新模式",
                            description = "自定义会话模式",
                            builtIn = false,
                            systemPrompt = "",
                            toolGroups = ModeToolGroups.defaultCustomGroups(),
                        )
                        if (controller.upsertModeConfig(created)) {
                            controller.settingsModeId = id
                            selectedId = id
                        }
                    },
                )
            },
        )

        StudioPanel(
            title = "模式列表（${modes.size}）",
            subtitle = "内置模式不可删除且工具组固定；提示词、专属 MCP 与 Skill 目录可按模式单独修改。",
        ) {
            modes.forEachIndexed { index, mode ->
                val active = mode.id == selectedId
                val inUse = controller.modeInUse(mode.id)
                if (index > 0) Spacer(Modifier.height(6.dp))
                Row(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(9.dp))
                        .background(if (active) colors.primary.copy(alpha = 0.08f) else colors.surfaceContainerLow)
                        .border(1.dp, if (active) colors.primary.copy(alpha = 0.36f) else colors.outlineVariant, RoundedCornerShape(9.dp))
                        .clickable {
                            selectedId = mode.id
                            controller.settingsModeId = mode.id
                        }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(if (active) AppIcons.Lock else AppIcons.Spark, null, Modifier.size(16.dp), tint = if (active) colors.primary else colors.onSurfaceVariant)
                    Column(Modifier.weight(1f).padding(horizontal = 10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                            Text(mode.name, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
                            if (mode.builtIn) StudioBadge("内置")
                            if (inUse) StudioBadge("使用中", color = AppColors.Emerald)
                        }
                        if (mode.description.isNotBlank()) {
                            Text(mode.description, fontSize = 11.5.sp, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    Text(
                        "${ModeToolGroups.normalize(if (mode.builtIn) ModeToolGroups.builtInGroups(mode.id) else mode.toolGroups).size} 组工具 · ${mode.mcpServers.size} MCP · ${mode.skillDirs.size} Skill 目录",
                        fontSize = 11.sp, color = colors.onSurfaceVariant,
                    )
                }
            }
        }

        if (selected != null) {
            ModeEditor(controller, selected)
        }
    }
}

@Composable
private fun ModeEditor(controller: AppController, mode: ModeConfig) {
    val colors = MaterialTheme.colorScheme
    var name by remember(mode.id) { mutableStateOf(mode.name) }
    var description by remember(mode.id) { mutableStateOf(mode.description) }
    var systemPrompt by remember(mode.id) { mutableStateOf(mode.systemPrompt) }
    var toolGroups by remember(mode.id) { mutableStateOf(mode.toolGroups) }
    var mcpServers by remember(mode.id) { mutableStateOf(mode.mcpServers) }
    var skillDirs by remember(mode.id) { mutableStateOf(mode.skillDirs) }
    var newSkillDir by remember(mode.id) { mutableStateOf("") }
    var showAddMcp by remember(mode.id) { mutableStateOf(false) }
    var editingMcp by remember(mode.id) { mutableStateOf<McpServerConfig?>(null) }
    var confirmDelete by remember(mode.id) { mutableStateOf(false) }
    var savedFlash by remember(mode.id) { mutableStateOf("") }

    val groups = if (mode.builtIn) ModeToolGroups.builtInGroups(mode.id) else ModeToolGroups.normalize(toolGroups)
    val roots = remember(mode.id, skillDirs) { SkillCatalog.modeRoots(mode.id, skillDirs) }
    val discovered = remember(mode.id, skillDirs, controller.ticker) { SkillCatalog.discoverRoots(roots) }

    fun save() {
        val trimmedName = name.trim()
        if (trimmedName.isEmpty()) {
            savedFlash = "模式名称不能为空"
            return
        }
        val updated = mode.copy(
            name = trimmedName,
            description = description.trim(),
            systemPrompt = systemPrompt,
            toolGroups = if (mode.builtIn) ModeToolGroups.builtInGroups(mode.id) else ModeToolGroups.normalize(toolGroups),
            mcpServers = mcpServers,
            skillDirs = skillDirs.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
        )
        if (controller.upsertModeConfig(updated)) savedFlash = ""
    }

    StudioPanel(
        title = "编辑模式 · ${mode.name}",
        subtitle = if (mode.builtIn) "内置模式：名称、描述、提示词、专属 MCP 与 Skill 可改；内置工具组固定且不可删除。"
            else "自定义模式：可自由选择内置工具组，并配置提示词、专属 MCP 与 Skill。",
        trailing = {
            if (mode.builtIn) {
                StudioBadge("内置 · 不可删除")
            } else {
                StudioButton("删除模式", danger = true, compact = true, onClick = { confirmDelete = true })
            }
        },
    ) {
        StudioTextField(name, { name = it; savedFlash = "" }, label = "模式名称", placeholder = "例如 WordPress 开发模式")
        Spacer(Modifier.height(10.dp))
        StudioTextField(description, { description = it; savedFlash = "" }, label = "模式说明", placeholder = "显示在模式选择列表里的一句话说明")
        Spacer(Modifier.height(10.dp))
        StudioTextField(
            systemPrompt, { systemPrompt = it; savedFlash = "" },
            label = "模式提示词（只对模式会话生效）",
            placeholder = "描述该模式的角色、工作流程与约束；不合并全局系统提示词，也不加载全局/工作区 AGENTS.md",
            singleLine = false, minLines = 6, maxLines = 16,
        )

        Spacer(Modifier.height(14.dp))
        Text(
            if (mode.builtIn) "内置工具组（固定）" else "内置工具组（白名单）",
            fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface,
        )
        Spacer(Modifier.height(4.dp))
        Text("模式会话只加载勾选的内置工具；不读取公共 MCP。", fontSize = 11.5.sp, color = colors.onSurfaceVariant)
        Spacer(Modifier.height(6.dp))
        if (mode.builtIn) {
            ModeToolGroups.all.filter { it.id in groups }.forEach { group ->
                Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(AppIcons.Lock, null, Modifier.size(12.dp), tint = colors.primary)
                    Spacer(Modifier.width(7.dp))
                    Text(group.label, fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = colors.onSurface, modifier = Modifier.width(110.dp))
                    Text(group.description, fontSize = 11.5.sp, color = colors.onSurfaceVariant)
                }
            }
        } else {
            ModeToolGroups.all.forEach { group ->
                StudioToggleRow(
                    title = group.label,
                    subtitle = group.description,
                    checked = group.id in toolGroups,
                    onCheckedChange = { checked ->
                        toolGroups = if (checked) ModeToolGroups.normalize(toolGroups + group.id) else toolGroups.filterNot { it == group.id }
                        savedFlash = ""
                    },
                )
                Spacer(Modifier.height(4.dp))
            }
        }

        Spacer(Modifier.height(10.dp))
        StudioDivider()
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("模式专属 MCP（${mcpServers.size}）", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
                Text("只对当前模式生效；模式会话不会连接公共 MCP 服务器。", fontSize = 11.5.sp, color = colors.onSurfaceVariant)
            }
            StudioButton("添加 MCP", compact = true, leadingIcon = AppIcons.Add, onClick = { editingMcp = null; showAddMcp = true })
        }
        Spacer(Modifier.height(8.dp))
        if (mcpServers.isEmpty()) {
            Text("尚未配置模式专属 MCP。", fontSize = 12.sp, color = colors.onSurfaceVariant)
        } else {
            mcpServers.forEach { server ->
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(8.dp))
                        .background(colors.surfaceContainerLow).padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(server.name.ifBlank { server.id }, fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
                            if (!server.enabled) StudioBadge("已停用", color = colors.onSurfaceVariant)
                        }
                        Text(
                            if (server.transport == McpTransportType.STDIO) {
                                (listOf(server.command) + server.args).filter { it.isNotBlank() }.joinToString(" ")
                            } else server.url,
                            fontSize = 10.5.sp, color = colors.onSurfaceVariant, fontFamily = appMonoFont(),
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    StudioButton("编辑", compact = true, onClick = { editingMcp = server; showAddMcp = false })
                    Spacer(Modifier.width(6.dp))
                    StudioIconButton(AppIcons.Delete, "删除 MCP", onClick = {
                        mcpServers = mcpServers.filterNot { it.id == server.id }
                        savedFlash = ""
                    }, size = 30.dp, tint = colors.error)
                }
            }
        }

        Spacer(Modifier.height(10.dp))
        StudioDivider()
        Spacer(Modifier.height(12.dp))
        Text("模式专属 Skills（已发现 ${discovered.size}）", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
        Spacer(Modifier.height(3.dp))
        Text(
            "模式会话只扫描下面的目录和模式固定技能目录；不会扫描全局 ~/.agents/skills、工作区 .agents/skills 或 skills/。",
            fontSize = 11.5.sp, lineHeight = 17.sp, color = colors.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        roots.forEach { root ->
            Text("· $root", fontSize = 11.sp, lineHeight = 18.sp, color = colors.onSurfaceVariant, fontFamily = appMonoFont())
        }
        val fixedRoots = remember(mode.id) { SkillCatalog.modeRoots(mode.id, emptyList()).toSet() }
        skillDirs.forEach { dir ->
            if (dir !in fixedRoots) {
                Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(dir, fontSize = 11.sp, color = colors.onSurface, fontFamily = appMonoFont(), modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    StudioIconButton(AppIcons.Close, "移除目录", onClick = {
                        skillDirs = skillDirs.filterNot { it == dir }
                        savedFlash = ""
                    }, size = 26.dp)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                StudioTextField(
                    newSkillDir, { newSkillDir = it },
                    placeholder = "额外 Skill 目录，例如 D:\\modes\\web\\skills",
                    mono = true,
                )
            }
            Spacer(Modifier.width(8.dp))
            StudioButton("添加目录", compact = true, enabled = newSkillDir.isNotBlank(), onClick = {
                val dir = newSkillDir.trim()
                if (dir.isNotEmpty()) {
                    skillDirs = (skillDirs + dir).distinct()
                    newSkillDir = ""
                    savedFlash = ""
                }
            })
        }
        if (discovered.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text(
                "已发现：" + discovered.joinToString("、") { it.name },
                fontSize = 11.5.sp, lineHeight = 18.sp, color = colors.onSurfaceVariant,
            )
        }
        if (savedFlash.isNotBlank()) {
            Spacer(Modifier.height(10.dp))
            StudioNotice(savedFlash, ok = false)
        }

        Spacer(Modifier.height(14.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            StudioButton("保存模式", primary = true, onClick = { save() })
            Spacer(Modifier.width(12.dp))
            Text("修改配置后需要保存；已绑定该模式的会话会立即使用新配置。", fontSize = 11.5.sp, color = colors.onSurfaceVariant)
        }
    }

    if (showAddMcp || editingMcp != null) {
        val editing = editingMcp
        McpServerEditorDialog(
            initial = editing,
            controller = controller,
            onDismiss = { showAddMcp = false; editingMcp = null },
            onSave = { saved ->
                mcpServers = if (editing != null) mcpServers.map { if (it.id == saved.id) saved else it } else mcpServers + saved
                showAddMcp = false
                editingMcp = null
                savedFlash = ""
            },
            saveLabel = "确定",
        )
    }
    if (confirmDelete) {
        StudioConfirmDialog(
            title = "删除模式「${mode.name}」？",
            message = "删除后该模式的提示词、专属 MCP 与 Skill 目录配置将移除；如果仍有会话绑定该模式，那些会话将无法继续发送。",
            onConfirm = {
                val deleted = controller.deleteModeConfig(mode.id)
                if (deleted) controller.settingsModeId = ""
            },
            onDismiss = { confirmDelete = false },
        )
    }
}
