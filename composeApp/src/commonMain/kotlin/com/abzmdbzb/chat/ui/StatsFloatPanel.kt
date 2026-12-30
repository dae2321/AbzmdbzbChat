package com.abzmdbzb.chat.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.abzmdbzb.chat.AppController
import com.abzmdbzb.chat.core.model.McpServerConfig
import com.abzmdbzb.chat.core.skill.SkillCatalog
import com.abzmdbzb.chat.core.store.nowMillis
import com.abzmdbzb.chat.model.ContextUsageSnapshot
import com.abzmdbzb.chat.model.Role
import com.abzmdbzb.chat.model.TurnDetailStats
import com.abzmdbzb.chat.model.conversationTurnDetail
import com.abzmdbzb.chat.model.formatDurationMs
import com.abzmdbzb.chat.model.formatIntGrouped
import com.abzmdbzb.chat.model.formatTokensPerSecond
import com.abzmdbzb.chat.ui.theme.AppColors
import com.abzmdbzb.chat.ui.theme.appMonoFont
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** 侧栏「上下文」面板：复用 ContextPanelScaffold，与圆环悬浮卡片窗展示同一套真实数据。 */
@Composable
internal fun ContextSidebarPanel(
    controller: AppController,
    onClose: () -> Unit,
    onOpenGit: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val conv = controller.activeConversation()
    Column(Modifier.fillMaxSize().background(colors.background)) {
        Row(
            Modifier.fillMaxWidth().height(46.dp).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(AppIcons.PieChart, null, Modifier.size(17.dp), tint = colors.primary)
            Spacer(Modifier.width(8.dp))
            Text("上下文", Modifier.weight(1f), fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold,
                color = colors.onSurface)
            StudioButton(
                "会话洞察",
                onClick = { openSessionInsights(controller, conv.id) },
                compact = true,
            )
            Spacer(Modifier.width(4.dp))
            StudioIconButton(AppIcons.Close, "关闭面板", onClose, size = 28.dp)
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(colors.outlineVariant.copy(alpha = 0.6f)))
        ContextPanelScaffold(controller, Modifier.weight(1f).fillMaxWidth(), onOpenGit = onOpenGit)
    }
}

/** 上下文数据主体：工作区 Git 与上下文卡、上下文来源、轮次统计与 MCP 列表（侧栏与悬浮卡片共用）。 */
@Composable
internal fun ContextPanelScaffold(
    controller: AppController,
    modifier: Modifier = Modifier,
    onOpenGit: (() -> Unit)? = null,
) {
    val conv = controller.activeConversation()
    val running = controller.generatingConversationId == conv.id
    var nowMs by remember(conv.id) { mutableStateOf(nowMillis()) }
    val lastMessage = conv.messages.lastOrNull()
    LaunchedEffect(conv.id, running, conv.messages.size, lastMessage?.id, lastMessage?.createdAt) {
        nowMs = nowMillis()
        while (running) {
            delay(250)
            nowMs = nowMillis()
        }
    }
    val images = remember(conv.messages) {
        val lastUser = conv.messages.lastOrNull { it.role == Role.USER && !it.guidance }
        lastUser?.attachments.orEmpty()
            .filter { it.kind == "image" || it.imageBase64.isNotBlank() }
            .map { it.name.ifBlank { "图片" } }
    }
    val workspace = controller.workspaceFor(conv)
    val workspaceDir = workspace.path.trim().ifBlank { controller.effectiveWorkspaceDir() }
    val skillsDir = controller.config.settings.skillsDir
    val skills by produceState(initialValue = emptyList<String>(), workspaceDir, skillsDir) {
        value = withContext(Dispatchers.Default) {
            runCatching { SkillCatalog.discover(workspaceDir, skillsDir).map { it.name } }.getOrDefault(emptyList())
        }
    }
    val connectedMcpIds = remember(controller.mcpStatuses) {
        controller.mcpStatuses.values.filter { it.connected }.map { it.serverId }.toSet()
    }
    val connectedMcpNames = remember(controller.mcpStatuses, controller.config.mcpServers) {
        controller.mcpStatuses.values.filter { it.connected }.map { status ->
            controller.config.mcpServers.firstOrNull { it.id == status.serverId }?.name?.takeIf { it.isNotBlank() }
                ?: status.serverId
        }
    }

    val gitView = LocalDesktopGit.current
    var gitRefresh by remember { mutableStateOf(0) }
    var gitSummary by remember(workspaceDir) { mutableStateOf<WorkspaceGitSummary?>(null) }
    var gitChecked by remember(workspaceDir) { mutableStateOf(false) }
    LaunchedEffect(workspaceDir, gitView, gitRefresh) {
        gitChecked = false
        gitSummary = gitView?.summary(workspaceDir)
        gitChecked = true
    }

    Box(modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
        ContextPanelContent(
            usage = controller.contextUsageFor(conv.id),
            images = images,
            skills = skills,
            mcpNames = connectedMcpNames,
            turn = conversationTurnDetail(conv, running, nowMs),
            workspaceName = workspace.name,
            git = gitSummary,
            gitChecked = gitChecked,
            onRefreshGit = if (gitView != null) ({ gitRefresh++ }) else null,
            onOpenGit = onOpenGit,
            mcpServers = controller.config.mcpServers,
            connectedMcpIds = connectedMcpIds,
            onMcpToggle = { server, enabled ->
                controller.updateConfig(
                    controller.config.copy(
                        mcpServers = controller.config.mcpServers.map {
                            if (it.id == server.id) it.copy(enabled = enabled) else it
                        },
                    ),
                )
            },
            onOpenMcpSettings = {
                controller.settingsOpen = true
                controller.settingsTab = "mcp"
            },
        )
    }
}

/** 点输入框左侧上下文圆环弹出的悬浮卡片窗：图2分块卡片样式，顶部标题栏 + 关闭按钮（固定位置不可拖动）。 */
@Composable
internal fun ContextFloatingCard(
    controller: AppController,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenGit: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val conv = controller.activeConversation()
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier.width(356.dp).shadow(24.dp, shape).clip(shape)
            .background(colors.background)
            .border(1.dp, colors.outlineVariant, shape),
    ) {
        Row(
            Modifier.fillMaxWidth().height(42.dp).padding(start = 14.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("上下文", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
            Spacer(Modifier.weight(1f))
            StudioButton(
                "会话洞察",
                onClick = { openSessionInsights(controller, conv.id); onDismiss() },
                compact = true,
            )
            Spacer(Modifier.width(4.dp))
            StudioIconButton(AppIcons.Close, "关闭悬浮窗", onDismiss, size = 28.dp)
        }
        ContextPanelScaffold(
            controller,
            Modifier.fillMaxWidth().heightIn(max = 600.dp),
            onOpenGit = onOpenGit,
        )
    }
}

/** 会话统计侧栏主体（图1）：工作区 Git 与上下文卡、上下文来源、轮次统计、MCP 开关列表。 */
@Composable
internal fun ContextPanelContent(
    usage: ContextUsageSnapshot?,
    images: List<String>,
    skills: List<String>,
    mcpNames: List<String>,
    turn: TurnDetailStats,
    workspaceName: String = "",
    git: WorkspaceGitSummary? = null,
    gitChecked: Boolean = false,
    onRefreshGit: (() -> Unit)? = null,
    onOpenGit: (() -> Unit)? = null,
    mcpServers: List<McpServerConfig> = emptyList(),
    connectedMcpIds: Set<String> = emptySet(),
    onMcpToggle: (McpServerConfig, Boolean) -> Unit = { _, _ -> },
    onOpenMcpSettings: () -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    var sourcesOpen by remember { mutableStateOf(true) }
    var imagesOpen by remember { mutableStateOf(false) }
    var skillsOpen by remember { mutableStateOf(false) }
    var turnOpen by remember { mutableStateOf(true) }
    var mcpOpen by remember { mutableStateOf(true) }
    Column(
        Modifier.fillMaxWidth().background(colors.background)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        StatCard {
            if (workspaceName.isNotBlank() || git != null || gitChecked) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Icon(AppIcons.Folder, null, Modifier.size(14.dp), tint = colors.onSurfaceVariant)
                    Spacer(Modifier.width(7.dp))
                    Text(
                        workspaceName.ifBlank { "当前工作区" },
                        Modifier.weight(1f), fontSize = 12.5.sp, fontWeight = FontWeight.Medium,
                        color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    if (onRefreshGit != null) {
                        StudioIconButton(AppIcons.Refresh, "刷新 Git 状态", onRefreshGit, size = 26.dp)
                    }
                    if (onOpenGit != null) {
                        StudioIconButton(AppIcons.GitBranch, "打开 Git 面板", onOpenGit, size = 26.dp)
                    }
                }
                when {
                    git != null -> {
                        Spacer(Modifier.height(7.dp))
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Icon(AppIcons.GitBranch, null, Modifier.size(14.dp), tint = colors.onSurfaceVariant)
                            Spacer(Modifier.width(7.dp))
                            Text(git.branch, fontSize = 12.sp, fontFamily = appMonoFont(), color = colors.onSurface,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (git.repoName.isNotBlank() && git.repoName != workspaceName) {
                            Spacer(Modifier.height(5.dp))
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Icon(AppIcons.Folder, null, Modifier.size(13.dp), tint = colors.onSurfaceVariant)
                                Spacer(Modifier.width(7.dp))
                                Text(git.repoName, fontSize = 11.5.sp, color = colors.onSurfaceVariant, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis)
                            }
                        }
                        Spacer(Modifier.height(7.dp))
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("已更改 ${git.changedFiles} 个文件", fontSize = 11.5.sp, color = colors.onSurfaceVariant,
                                modifier = Modifier.weight(1f))
                            Text("+${git.additions}", fontSize = 11.5.sp, fontFamily = appMonoFont(), color = AppColors.Emerald)
                            Spacer(Modifier.width(8.dp))
                            Text("-${git.deletions}", fontSize = 11.5.sp, fontFamily = appMonoFont(), color = AppColors.Rose)
                        }
                    }
                    !gitChecked -> {
                        Spacer(Modifier.height(6.dp))
                        Text("正在读取 Git 状态…", fontSize = 11.5.sp, color = colors.onSurfaceVariant)
                    }
                    else -> {
                        Spacer(Modifier.height(6.dp))
                        Text("非 Git 仓库或未安装 Git", fontSize = 11.5.sp, color = colors.onSurfaceVariant)
                    }
                }
                Spacer(Modifier.height(11.dp))
            }
            val ratio = usage?.ratio ?: 0f
            val barColor = if (ratio >= 0.85f) colors.error else colors.onSurfaceVariant
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("上下文", fontSize = 12.5.sp, color = colors.onSurface)
                Spacer(Modifier.width(12.dp))
                Box(
                    Modifier.weight(1f).height(5.dp).clip(RoundedCornerShape(3.dp))
                        .background(colors.surfaceContainerHighest),
                ) {
                    if (ratio > 0f) Box(Modifier.fillMaxHeight().fillMaxWidth(ratio).background(barColor))
                }
                Spacer(Modifier.width(12.dp))
                Text(
                    usage?.percentText ?: "0%",
                    fontSize = 12.sp,
                    fontFamily = appMonoFont(),
                    color = if (ratio >= 0.85f) colors.error else colors.onSurface,
                )
            }
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("缓存 ${usage?.cacheHitText ?: "0%"}", fontSize = 11.sp, color = colors.onSurfaceVariant,
                    modifier = Modifier.weight(1f))
                if (usage != null && usage.limitTokens > 0) {
                    Text(
                        "${formatIntGrouped(usage.totalTokens)} / ${formatIntGrouped(usage.limitTokens)}",
                        fontSize = 10.5.sp, fontFamily = appMonoFont(), color = colors.onSurfaceVariant,
                    )
                }
            }
        }

        StatCard {
            SectionHeader("上下文来源", expanded = sourcesOpen) { sourcesOpen = !sourcesOpen }
            if (sourcesOpen) {
                Spacer(Modifier.height(6.dp))
                SourceRow(
                    icon = AppIcons.Image,
                    title = "图片 · ${images.size}",
                    expandable = images.isNotEmpty(),
                    expanded = imagesOpen,
                    onToggle = { imagesOpen = !imagesOpen },
                ) {
                    Column(
                        Modifier.heightIn(max = 104.dp).verticalScroll(rememberScrollState())
                            .padding(start = 22.dp, top = 2.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        images.forEach { name ->
                            Text(name, fontSize = 11.5.sp, color = colors.onSurfaceVariant, maxLines = 1,
                                overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                Spacer(Modifier.height(2.dp))
                SourceRow(
                    icon = AppIcons.Puzzle,
                    title = "${skills.size} 个技能 · ${mcpNames.size} 个 MCP",
                    expandable = skills.isNotEmpty() || mcpNames.isNotEmpty(),
                    expanded = skillsOpen,
                    onToggle = { skillsOpen = !skillsOpen },
                ) {
                    Column(
                        Modifier.heightIn(max = 128.dp).verticalScroll(rememberScrollState())
                            .padding(start = 22.dp, top = 2.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        skills.forEach { Text("技能 · $it", fontSize = 11.5.sp, color = colors.onSurfaceVariant, maxLines = 1,
                            overflow = TextOverflow.Ellipsis) }
                        mcpNames.forEach { Text("MCP · $it", fontSize = 11.5.sp, color = colors.onSurfaceVariant, maxLines = 1,
                            overflow = TextOverflow.Ellipsis) }
                    }
                }
            }
        }

        StatCard {
            SectionHeader(
                "轮次统计",
                expanded = turnOpen,
                trailing = (if (turn.elapsedMs > 0) "上一轮 · " else "") + statDuration(turn.elapsedMs),
            ) {
                turnOpen = !turnOpen
            }
            if (turnOpen) {
                Spacer(Modifier.height(4.dp))
                StatRow("整个请求 tok/s", turn.throughputTps?.let { "${formatTokensPerSecond(it)} tok/s" } ?: "—")
                StatRow("已用时间", statDuration(turn.elapsedMs), emphasize = true)
                StatRow("模型耗时", statDuration(turn.modelMs))
                StatRow("工具耗时", statDuration(turn.toolMs))
                StatRow("平均首字延迟", turn.avgFirstDeltaMs?.let { formatDurationMs(it) } ?: "—")
                StatRow("步骤", turn.steps.toString())
                StatRow(
                    "Token",
                    if (turn.hasUsage) "${compactTokenCount(turn.promptTokens)} ↑ · ${compactTokenCount(turn.completionTokens)} ↓" else "—",
                )
                StatRow("缓存命中率", turn.cacheHitPercentText)
                StatRow("费用", "—")
            }
        }

        StatCard {
            val enabledCount = mcpServers.count { it.enabled }
            SectionHeader("MCP", expanded = mcpOpen, trailing = "$enabledCount/${mcpServers.size}") {
                mcpOpen = !mcpOpen
            }
            if (mcpOpen) {
                if (mcpServers.isEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Text("尚未配置 MCP 服务器", fontSize = 12.sp, color = colors.onSurfaceVariant)
                    Spacer(Modifier.height(6.dp))
                    StudioButton("配置 MCP", onClick = onOpenMcpSettings, compact = true)
                } else {
                    Spacer(Modifier.height(4.dp))
                    mcpServers.forEach { server ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            StudioSwitch(checked = server.enabled, onCheckedChange = { onMcpToggle(server, it) })
                            Spacer(Modifier.width(10.dp))
                            Text(server.name.ifBlank { server.id }, Modifier.weight(1f), fontSize = 12.5.sp,
                                color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (server.enabled && server.id in connectedMcpIds) {
                                Text("已连接", fontSize = 10.5.sp, color = AppColors.Emerald)
                            }
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "管理 MCP…",
                        fontSize = 11.5.sp, color = colors.primary,
                        modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable(onClick = onOpenMcpSettings)
                            .padding(horizontal = 4.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun StatCard(content: @Composable ColumnScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .background(colors.surfaceContainer)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        content = content,
    )
}

@Composable
private fun SectionHeader(title: String, expanded: Boolean, trailing: String = "", onToggle: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp))
            .clickable(onClickLabel = if (expanded) "收起" else "展开", onClick = onToggle)
            .padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, Modifier.weight(1f), fontSize = 13.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
        if (trailing.isNotBlank()) {
            Text(trailing, Modifier.padding(end = 8.dp), fontSize = 12.sp, fontFamily = appMonoFont(),
                color = colors.onSurfaceVariant)
        }
        Icon(
            AppIcons.Expand,
            if (expanded) "收起" else "展开",
            Modifier.size(14.dp).rotate(if (expanded) 180f else 0f),
            tint = colors.onSurfaceVariant,
        )
    }
}

@Composable
private fun SourceRow(
    icon: ImageVector,
    title: String,
    expandable: Boolean,
    expanded: Boolean,
    onToggle: () -> Unit,
    body: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth()
                .then(if (expandable) Modifier.clip(RoundedCornerShape(6.dp)).clickable(onClick = onToggle) else Modifier)
                .padding(vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (expandable) {
                Icon(
                    AppIcons.ChevronRight,
                    if (expanded) "收起" else "展开",
                    Modifier.size(13.dp).rotate(if (expanded) 90f else 0f),
                    tint = colors.onSurfaceVariant,
                )
                Spacer(Modifier.width(5.dp))
            }
            Icon(icon, null, Modifier.size(15.dp), tint = colors.onSurfaceVariant)
            Spacer(Modifier.width(8.dp))
            Text(title, Modifier.weight(1f), fontSize = 13.sp, color = colors.onSurface, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        }
        if (expandable && expanded) body()
    }
}

@Composable
private fun StatRow(label: String, value: String, emphasize: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            label,
            Modifier.weight(1f),
            fontSize = 12.5.sp,
            color = if (emphasize) colors.onSurface else colors.onSurfaceVariant,
        )
        Text(
            value,
            fontSize = 12.5.sp,
            fontFamily = appMonoFont(),
            fontWeight = if (emphasize) FontWeight.Medium else FontWeight.Normal,
            color = colors.onSurface,
        )
    }
}

private fun statDuration(ms: Long): String = if (ms <= 0L) "0.0s" else formatDurationMs(ms)

private fun compactTokenCount(n: Int): String = when {
    n < 10_000 -> n.toString()
    n < 1_000_000 -> {
        val tenths = n / 100
        if (tenths % 10 == 0) "${tenths / 10}K" else "${tenths / 10}.${tenths % 10}K"
    }
    else -> {
        val tenths = n / 100_000
        if (tenths % 10 == 0) "${tenths / 10}M" else "${tenths / 10}.${tenths % 10}M"
    }
}
