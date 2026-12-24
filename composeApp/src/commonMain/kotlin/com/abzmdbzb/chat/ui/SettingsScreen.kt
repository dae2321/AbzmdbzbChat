package com.abzmdbzb.chat.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import com.abzmdbzb.chat.AppController
import com.abzmdbzb.chat.GatewayConnectionState
import com.abzmdbzb.chat.core.model.AgentAccessMode
import com.abzmdbzb.chat.core.model.DEFAULT_TEMPERATURE
import com.abzmdbzb.chat.core.model.ModelMetaFormat
import com.abzmdbzb.chat.core.model.ProtocolType
import com.abzmdbzb.chat.core.model.generationFor
import com.abzmdbzb.chat.core.model.resolveContextWindowTokens
import com.abzmdbzb.chat.ui.theme.AppColors
import com.abzmdbzb.chat.ui.theme.appMonoFont

private data class SettingsNavEntry(
    val id: String,
    val label: String,
    val group: String,
    val icon: ImageVector,
)

private val settingsNavEntries = listOf(
    SettingsNavEntry("connection", "网关状态", "模型与连接", AppIcons.Bolt),
    SettingsNavEntry("autoroute", "Auto 路由", "模型与连接", AppIcons.Auto),
    SettingsNavEntry("models", "模型服务", "模型与连接", AppIcons.Model),
    SettingsNavEntry("general", "通用与外观", "偏好", AppIcons.Tune),
    SettingsNavEntry("agents", "智能体", "偏好", AppIcons.Chat),
    SettingsNavEntry("instructions", "指令", "偏好", AppIcons.Edit),
    SettingsNavEntry("mcp", "MCP 服务器", "扩展", AppIcons.Plug),
    SettingsNavEntry("skills", "Skills", "扩展", AppIcons.Spark),
    SettingsNavEntry("plugins", "插件与市场", "扩展", AppIcons.Puzzle),
)

/** 移动端同样支持插件市场与外部插件；MCP/Skills 等桌面专属能力继续隐藏。 */
private val mobileNavEntries = settingsNavEntries.filter { it.id in setOf("connection", "autoroute", "models", "general", "plugins") }

@Composable
fun SettingsScreen(controller: AppController) {
    val colors = MaterialTheme.colorScheme
    val visibleEntries = if (isDesktopPlatformUi()) settingsNavEntries else mobileNavEntries
    val active = visibleEntries.firstOrNull { it.id == controller.settingsTab }?.id ?: "connection"
    PlatformBackHandler(enabled = true) { controller.settingsOpen = false }

    if (!isDesktopPlatformUi()) {
        Column(
            Modifier.fillMaxSize().background(colors.background)
                .navigationBarsPadding().imePadding()
        ) {
            Row(
                Modifier.fillMaxWidth().background(colors.surfaceContainerLowest)
                    .statusBarsPadding()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StudioIconButton(AppIcons.Back, "返回", { controller.settingsOpen = false })
                Text(
                    visibleEntries.firstOrNull { it.id == active }?.label ?: "设置",
                    fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface,
                )
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(colors.outlineVariant))
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                visibleEntries.forEach { entry ->
                    val sel = active == entry.id
                    Text(
                        entry.label, fontSize = 12.sp,
                        color = if (sel) colors.primary else colors.onSurfaceVariant,
                        fontWeight = if (sel) FontWeight.Medium else FontWeight.Normal,
                        modifier = Modifier.weight(1f).clip(RoundedCornerShape(8.dp))
                            .background(if (sel) colors.primaryContainer else colors.surfaceContainerLow)
                            .clickable { controller.settingsTab = entry.id }
                            .padding(vertical = 9.dp),
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        maxLines = 1,
                    )
                }
            }
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            ) { SettingsTabContent(controller, active) }
        }
        return
    }

    Row(Modifier.fillMaxSize().background(colors.background)) {
        // 左侧设置导航
        var navFilter by remember { mutableStateOf("") }
        Column(
            Modifier.width(246.dp).fillMaxHeight()
                .background(colors.surfaceContainerLowest),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 14.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StudioIconButton(AppIcons.Back, "返回对话", onClick = { controller.settingsOpen = false }, size = 32.dp)
                Spacer(Modifier.width(8.dp))
                Text("设置", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface, letterSpacing = (-0.2).sp)
            }
            SettingsSearchBox(
                value = navFilter,
                onValueChange = { navFilter = it },
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
            )
            Spacer(Modifier.height(8.dp))

            val filtered = settingsNavEntries.filter { it.label.contains(navFilter.trim(), ignoreCase = true) || it.id.contains(navFilter.trim(), ignoreCase = true) }
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp),
            ) {
                if (navFilter.isNotBlank()) {
                    filtered.forEach { item -> SettingsNavRow(item, active == item.id) { controller.settingsTab = item.id } }
                    if (filtered.isEmpty()) {
                        Text("未找到相关设置", fontSize = 12.sp, color = colors.onSurfaceVariant, modifier = Modifier.padding(10.dp))
                    }
                } else {
                    settingsNavEntries.map { it.group }.distinct().forEach { group ->
                        Text(
                            group,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = colors.onSurfaceVariant.copy(alpha = 0.85f),
                            modifier = Modifier.padding(start = 10.dp, top = 14.dp, bottom = 6.dp),
                        )
                        settingsNavEntries.filter { it.group == group }.forEach { item ->
                            SettingsNavRow(item, active == item.id) { controller.settingsTab = item.id }
                        }
                    }
                }
            }

            StudioDivider()
            // 底部：主题切换 + 网关状态
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                        .background(colors.surfaceContainerLow)
                        .border(1.dp, colors.outlineVariant, RoundedCornerShape(10.dp))
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    listOf("light" to AppIcons.Sun, "dark" to AppIcons.Moon, "system" to AppIcons.Auto).forEach { (mode, icon) ->
                        val selected = controller.config.settings.themeMode.equals(mode, ignoreCase = true)
                        Box(
                            Modifier.weight(1f).clip(RoundedCornerShape(8.dp))
                                .background(if (selected) studioCardSurface() else Color.Transparent)
                                .clickable { controller.updateSettings(controller.config.settings.copy(themeMode = mode)) }
                                .padding(vertical = 7.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(icon, mode, Modifier.size(15.dp), tint = if (selected) colors.primary else colors.onSurfaceVariant)
                        }
                    }
                }
                val online = controller.gatewayState == GatewayConnectionState.ONLINE
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp))
                        .clickable { controller.settingsTab = "connection" }
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StatusDot(if (online) AppColors.Emerald else colors.onSurfaceVariant.copy(alpha = 0.5f), size = 6.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (online) "网关在线" else "网关未连接",
                        fontSize = 11.5.sp, color = colors.onSurfaceVariant, modifier = Modifier.weight(1f),
                    )
                    Icon(AppIcons.ChevronRight, null, Modifier.size(13.dp), tint = colors.onSurfaceVariant.copy(alpha = 0.6f))
                }
            }
        }
        Box(Modifier.width(1.dp).fillMaxHeight().background(colors.outlineVariant))
        Box(Modifier.weight(1f).fillMaxHeight().background(colors.background), contentAlignment = Alignment.TopCenter) {
            Crossfade(targetState = active, animationSpec = tween(200), label = "settingsTab") { tabId ->
                Box(
                    Modifier.fillMaxSize(),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    Column(
                        Modifier.widthIn(max = 820.dp).fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 40.dp, vertical = 30.dp),
                    ) {
                        SettingsTabContent(controller, tabId)
                    }
                }
            }
        }
    }
}

private fun isDesktopPlatformUi(): Boolean = com.abzmdbzb.chat.core.store.isDesktopPlatform

@Composable
private fun SettingsSearchBox(value: String, onValueChange: (String) -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = modifier.fillMaxWidth().height(35.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(colors.surfaceContainerLow)
            .border(1.dp, colors.outlineVariant, RoundedCornerShape(9.dp))
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(AppIcons.Search, null, Modifier.size(14.dp), tint = colors.onSurfaceVariant.copy(alpha = 0.75f))
        Spacer(Modifier.width(7.dp))
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.weight(1f),
            singleLine = true,
            textStyle = androidx.compose.ui.text.TextStyle(fontSize = 12.sp, color = colors.onSurface, fontFamily = com.abzmdbzb.chat.ui.theme.appSansFont()),
            decorationBox = { inner ->
                if (value.isEmpty()) Text("筛选设置…", fontSize = 12.sp, color = colors.onSurfaceVariant.copy(alpha = 0.7f))
                inner()
            },
        )
        if (value.isNotEmpty()) {
            Icon(
                AppIcons.Close, null, Modifier.size(13.dp).clickable { onValueChange("") },
                tint = colors.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SettingsNavRow(item: SettingsNavEntry, selected: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val bg by animateColorAsState(
        if (selected) studioElevatedHover() else Color.Transparent,
        tween(150), label = "settingsNavBg",
    )
    Row(
        Modifier.fillMaxWidth().padding(vertical = 1.5.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            item.icon, null, Modifier.size(16.dp),
            tint = if (selected) colors.primary else colors.onSurfaceVariant,
        )
        Spacer(Modifier.width(10.dp))
        Text(
            item.label,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) colors.onSurface else colors.onSurfaceVariant,
            modifier = Modifier.weight(1f),
            maxLines = 1,
        )
        if (selected) {
            Box(Modifier.width(4.dp).height(4.dp).clip(CircleShape).background(colors.primary))
        }
    }
}

@Composable
fun SettingsTabContent(controller: AppController, active: String) {
    when (active) {
        "connection" -> ConnectionTab(controller)
        "autoroute" -> AutoRouteTab(controller)
        "models" -> ModelsTab(controller)
        "general" -> GeneralSettingsTab(controller)
        "agents" -> AgentsTab(controller)
        "instructions" -> InstructionsTab(controller)
        "mcp" -> McpTab(controller)
        "skills" -> SkillsTab(controller)
        "plugins" -> PluginsTab(controller)
        else -> ConnectionTab(controller)
    }
}

@Composable
private fun SettingsCard(title: String, subtitle: String? = null, trailing: (@Composable RowScope.() -> Unit)? = null, content: @Composable () -> Unit) {
    StudioPanel(
        modifier = Modifier.padding(bottom = 14.dp),
        title = title,
        subtitle = subtitle,
        trailing = trailing,
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 18.dp),
        content = { content() },
    )
}

@Composable
private fun ConnectionTab(controller: AppController) {
    val colors = MaterialTheme.colorScheme

    StudioPageHeader(
        title = "网关状态",
        subtitle = "内置网关自动连接，模型列表由网关统一下发；文件、终端、浏览器与 MCP 均在本机执行。",
    )

    val online = controller.gatewayState == GatewayConnectionState.ONLINE
    val checking = controller.gatewayState == GatewayConnectionState.CHECKING || controller.gatewayRefreshing
    val statusColor = when {
        checking -> AppColors.Amber
        online -> AppColors.Emerald
        else -> AppColors.Rose
    }
    SettingsCard("服务状态") {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(11.dp))
                .background(colors.surfaceContainerLow)
                .border(1.dp, colors.outlineVariant, RoundedCornerShape(11.dp))
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatusDot(statusColor)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    when {
                        checking -> "正在连接远程网关…"
                        online -> controller.gatewayHealth?.let { "已连接 ${it.name} · v${it.version}" } ?: "网关在线"
                        else -> "网关未连接"
                    },
                    fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    when {
                        checking -> "正在检查健康状态与模型列表"
                        online -> "可用模型 ${controller.remoteModels.size} 个 · 渠道 ${controller.gatewayHealth?.providers ?: 0} 个 · 运行 ${controller.gatewayHealth?.uptimeSec ?: 0}s"
                        else -> controller.gatewayError ?: "内置网关暂不可用，请稍后刷新重试"
                    },
                    fontSize = 11.5.sp, color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
            StudioButton("刷新连接", onClick = { controller.refreshGateway() }, compact = true, leadingIcon = AppIcons.Refresh)
        }
    }

    SettingsCard("远程模型", "模型列表由内置网关实时下发，切换模型只影响客户端当前选择") {
        if (controller.remoteModels.isEmpty()) {
            Text(
                if (online) "服务端尚未配置可用模型，请到 Ubuntu 网关界面的「上游渠道」添加渠道与密钥。"
                else "连接网关后会自动拉取可用模型列表。",
                fontSize = 12.5.sp, color = colors.onSurfaceVariant, lineHeight = 20.sp,
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                controller.remoteModels.forEach { m ->
                    val selected = controller.selectedModel == m.id
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp))
                            .background(if (selected) colors.primaryContainer.copy(alpha = 0.65f) else Color.Transparent)
                            .clickable { controller.chooseModel(m.id) }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val brief = if (m.id == "auto") "自动路由：按实际命中模型适配参数"
                            else ModelMetaFormat.modelBrief(m.contextLength, m.maxOutputTokens, m.reasoning)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                m.id, fontSize = 13.sp, color = if (selected) colors.primary else colors.onSurface,
                                fontFamily = appMonoFont(), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            if (brief.isNotBlank()) {
                                Text(
                                    brief, fontSize = 10.5.sp, color = colors.onSurfaceVariant,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        Spacer(Modifier.width(10.dp))
                        Text(m.provider, fontSize = 11.sp, color = colors.onSurfaceVariant)
                        if (selected) {
                            Spacer(Modifier.width(8.dp))
                            Icon(AppIcons.Check, null, Modifier.size(15.dp), tint = colors.primary)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GeneralSettingsTab(controller: AppController) {
    val colors = MaterialTheme.colorScheme
    val settings = controller.config.settings
    val desktopUi = isDesktopPlatformUi()
    var workspaceDir by remember(settings.workspaceDir) { mutableStateOf(controller.effectiveWorkspaceDir()) }
    var prompt by remember(settings.systemPrompt) { mutableStateOf(settings.systemPrompt) }
    var savedHint by remember { mutableStateOf<String?>(null) }

    StudioPageHeader(
        "通用",
        if (desktopUi) "外观主题、对话参数、联网搜索、Agent 权限与工作区默认行为。" else "外观主题、对话参数、联网搜索与系统提示词。",
    )

    SettingsCard("外观", "支持浅色、深色与跟随系统，切换时平滑过渡") {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ThemePreviewCard(
                label = "浅色",
                mode = "light",
                icon = AppIcons.Sun,
                selected = settings.themeMode.equals("light", true),
                modifier = Modifier.weight(1f),
            ) { controller.updateSettings(settings.copy(themeMode = "light")) }
            ThemePreviewCard(
                label = "深色",
                mode = "dark",
                icon = AppIcons.Moon,
                selected = settings.themeMode.equals("dark", true),
                modifier = Modifier.weight(1f),
            ) { controller.updateSettings(settings.copy(themeMode = "dark")) }
            ThemePreviewCard(
                label = "跟随系统",
                mode = "system",
                icon = AppIcons.Auto,
                selected = settings.themeMode.equals("system", true),
                modifier = Modifier.weight(1f),
            ) { controller.updateSettings(settings.copy(themeMode = "system")) }
        }
    }

    ModelGenerationCard(controller)

    ClientUpdateCard(controller)

    SettingsCard("联网搜索", "使用免费 Bing 搜索，结果会作为上下文交给当前模型，不需要额外 API Key") {
        StudioToggleRow(
            title = "开启联网搜索",
            subtitle = "开启后每次对话都会先检索实时信息，并尽量附上来源链接",
            checked = settings.webSearchEnabled,
            onCheckedChange = { controller.updateSettings(settings.copy(webSearchEnabled = it)) },
        )
    }

    SettingsCard("语义记忆", "使用网关的嵌入模型在本地索引历史对话；换一种说法也能找到之前聊过的内容") {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            StudioToggleRow(
                title = "跨对话记忆",
                subtitle = "新提问会自动参考其他对话里的相关片段；关闭后仍可用语义搜索历史对话",
                checked = settings.semanticMemoryEnabled,
                onCheckedChange = { controller.updateSettings(settings.copy(semanticMemoryEnabled = it)) },
            )
            StudioDivider()
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(
                        if (controller.memoryIndexing) "正在后台索引…" else "本地索引：${controller.memoryIndexCount} 条片段",
                        fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = colors.onSurface,
                    )
                    Text("索引保存在本机，不随对话内容上传；仅嵌入请求经网关发往上游模型", fontSize = 11.sp, lineHeight = 16.sp, color = colors.onSurfaceVariant)
                }
                StudioButton(
                    "搜索对话",
                    compact = true,
                    onClick = {
                        controller.settingsOpen = false
                        controller.searchOpen = true
                    },
                )
                StudioButton("重建", compact = true, onClick = { controller.rebuildSemanticIndex() })
                StudioButton(
                    "清除",
                    compact = true,
                    danger = true,
                    enabled = controller.memoryIndexCount > 0 || controller.memoryIndexing,
                    onClick = { controller.clearSemanticMemory() },
                )
            }
        }
    }

    if (desktopUi) {
    SettingsCard("Agent 模式", "工具在本地客户端执行（文件、命令、浏览器、电脑操控、MCP、Skill）") {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            StudioToggleRow(
                title = "启用 Agent 工具调用",
                subtitle = "允许多步工具调用循环；关闭后只进行普通对话",
                checked = settings.agentEnabled,
                onCheckedChange = { controller.updateSettings(settings.copy(agentEnabled = it)) },
            )
            StudioDivider()
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("默认权限模式", fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    AgentAccessMode.entries.forEach { mode ->
                        val selected = settings.agentAccessMode == mode
                        Column(
                            Modifier.weight(1f).clip(RoundedCornerShape(10.dp))
                                .background(if (selected) colors.primaryContainer.copy(alpha = 0.45f) else colors.surfaceContainerLow)
                                .border(1.dp, if (selected) colors.primary.copy(alpha = 0.7f) else colors.outlineVariant, RoundedCornerShape(10.dp))
                                .clickable { controller.updateSettings(settings.copy(agentAccessMode = mode)) }
                                .padding(13.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(mode.label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = if (selected) colors.primary else colors.onSurface, modifier = Modifier.weight(1f))
                                Box(
                                    Modifier.size(15.dp).clip(CircleShape)
                                        .border(1.5.dp, if (selected) colors.primary else colors.outline, CircleShape)
                                        .padding(3.dp),
                                ) {
                                    if (selected) Box(Modifier.fillMaxSize().clip(CircleShape).background(colors.primary))
                                }
                            }
                            Spacer(Modifier.height(5.dp))
                            Text(
                                when (mode) {
                                    AgentAccessMode.READ_ONLY -> "仅执行读取与查询"
                                    AgentAccessMode.ASK -> "写入与执行前确认"
                                    AgentAccessMode.AUTO -> "自动执行所有工具"
                                },
                                fontSize = 11.sp, color = colors.onSurfaceVariant, lineHeight = 16.sp,
                            )
                        }
                    }
                }
            }
        }
    }

    SettingsCard("当前工作区目录", "文件与命令工具的相对路径基于该目录解析，自动读取 AGENTS.md / CLAUDE.md") {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            StudioTextField(workspaceDir, { workspaceDir = it; savedHint = null }, label = "目录路径", mono = true)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StudioButton(
                    "保存目录",
                    primary = true,
                    onClick = {
                        controller.updateActiveWorkspacePath(workspaceDir.trim())
                        savedHint = "已更新当前工作区目录"
                    },
                )
                if (supportsFileDialogs) {
                    StudioButton("选择文件夹…", onClick = {
                        when (val r = pickDirectoryDialog("选择默认工作区文件夹")) {
                            is PickDirectoryResult.Picked -> workspaceDir = r.path
                            else -> Unit
                        }
                    })
                }
                Text(
                    savedHint ?: "当前工作区：${controller.activeWorkspace()?.name ?: "默认工作区"}",
                    fontSize = 11.5.sp, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
    }

    SettingsCard("系统提示词", "覆盖服务端默认系统提示词；留空则使用服务端配置") {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            StudioTextField(
                prompt, { prompt = it; savedHint = null },
                label = "System Prompt",
                placeholder = "例如：你是一名严谨的工程助手，回答尽量简洁。",
                singleLine = false, minLines = 3, maxLines = 7,
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                StudioButton("保存提示词", primary = true, onClick = {
                    controller.updateSettings(settings.copy(systemPrompt = prompt))
                    savedHint = "已保存系统提示词"
                })
                savedHint?.let { Text(it, fontSize = 12.sp, color = AppColors.Emerald) }
            }
        }
    }
}

@Composable
private fun ModelGenerationCard(controller: AppController) {
    val colors = MaterialTheme.colorScheme
    val settings = controller.config.settings
    val modelKey = controller.selectedModel.trim()
    val info = controller.modelInfo(modelKey)
    val spec = info?.reasoning
    val gen = settings.generationFor(modelKey)
    val isAuto = modelKey == "auto"
    val reasoningOptions = if (isAuto) emptyList() else ModelMetaFormat.thinkingOptions(spec)
    val normalizedSelected = when {
        gen.reasoningEffort.isBlank() || gen.reasoningEffort == "auto" -> "auto"
        gen.reasoningEffort == "none" || gen.reasoningEffort == "off" -> "off"
        spec?.style == "switch" -> "high"
        else -> gen.reasoningEffort
    }
    var showAdvanced by remember(modelKey) { mutableStateOf(false) }
    var tempValue by remember(modelKey, gen.temperature) {
        mutableFloatStateOf(gen.temperature ?: DEFAULT_TEMPERATURE)
    }

    SettingsCard(
        "对话与思考",
        "按当前模型保存思考程度；温度等高级参数已采用推荐默认值，通常无需调整",
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("当前模型", fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
                    Spacer(Modifier.weight(1f))
                    Text(
                        controller.modelLabel(modelKey),
                        fontSize = 12.sp, color = colors.primary, fontWeight = FontWeight.Medium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 320.dp),
                    )
                }
                when {
                    isAuto -> Text(
                        "Auto 会按实际命中的模型自动适配思考参数；需要固定思考程度时，请选择具体模型后再调整。",
                        fontSize = 11.5.sp, color = colors.onSurfaceVariant, lineHeight = 17.sp,
                    )
                    info != null -> {
                        val brief = ModelMetaFormat.modelBrief(info.contextLength, info.maxOutputTokens, info.reasoning)
                        if (brief.isNotBlank()) {
                            Text(brief, fontSize = 11.5.sp, color = colors.onSurfaceVariant, lineHeight = 17.sp)
                        }
                        val caps = buildList {
                            if (info.tools == true) add("工具调用")
                            if (info.vision == true) add("图像理解")
                        }
                        if (caps.isNotEmpty()) {
                            Text(caps.joinToString(" · "), fontSize = 11.sp, color = colors.onSurfaceVariant)
                        }
                    }
                    else -> Text(
                        "第三方直连模型没有逐模型元数据；思考档位会按当前协议能力映射。",
                        fontSize = 11.5.sp, color = colors.onSurfaceVariant, lineHeight = 17.sp,
                    )
                }
            }

            StudioDivider()

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("思考程度", fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
                    Spacer(Modifier.weight(1f))
                    if (!isAuto && (spec?.budgetMax ?: 0) > 0) {
                        Text("可用预算上限 ${ModelMetaFormat.tokens(spec?.budgetMax)}", fontSize = 11.sp, color = colors.onSurfaceVariant)
                    }
                }
                when {
                    isAuto -> Text(
                        "当前使用 Auto 路由；选择具体模型后可单独设置该模型的思考档位。",
                        fontSize = 11.5.sp, color = colors.onSurfaceVariant, lineHeight = 17.sp,
                    )
                    reasoningOptions.isEmpty() -> Text(
                        ModelMetaFormat.thinkingNote(spec),
                        fontSize = 11.5.sp, color = colors.onSurfaceVariant, lineHeight = 17.sp,
                    )
                    else -> {
                        ChoiceGrid(reasoningOptions, normalizedSelected) { value ->
                            controller.updateCurrentModelGeneration { it.copy(reasoningEffort = value) }
                        }
                        Text(
                            ModelMetaFormat.thinkingNote(spec),
                            fontSize = 11.sp, color = colors.onSurfaceVariant, lineHeight = 16.sp,
                        )
                    }
                }
            }

            StudioDivider()

            Column {
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                        .clickable { showAdvanced = !showAdvanced }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("高级设置", fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "上下文长度、温度与思考预算，通常保持默认即可",
                            fontSize = 11.5.sp, lineHeight = 17.sp, color = colors.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Icon(
                        AppIcons.Expand,
                        contentDescription = if (showAdvanced) "收起高级设置" else "展开高级设置",
                        modifier = Modifier.size(16.dp).rotate(if (showAdvanced) 180f else 0f),
                        tint = colors.onSurfaceVariant,
                    )
                }
                AnimatedVisibility(visible = showAdvanced, enter = fadeIn(tween(160)), exit = fadeOut(tween(120))) {
                    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        Spacer(Modifier.height(4.dp))

                        val modelContextMax = info?.contextLength?.takeIf { it > 0 }
                        if (isAuto) {
                            Text(
                                "Auto 会按实际命中的模型自动使用其最大上下文；选择具体模型后可单独调小。",
                                fontSize = 11.5.sp, lineHeight = 17.sp, color = colors.onSurfaceVariant,
                            )
                            StudioDivider()
                        } else if (modelContextMax != null) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text("上下文长度", fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
                                    Spacer(Modifier.weight(1f))
                                    Text("模型上限 ${ModelMetaFormat.tokens(modelContextMax)}", fontSize = 11.sp, color = colors.onSurfaceVariant)
                                }
                                val contextOptions = listOf("0" to "最大 ${ModelMetaFormat.tokens(modelContextMax)}") +
                                    ModelMetaFormat.contextChoices(modelContextMax).map { it.toString() to ModelMetaFormat.tokens(it) }
                                val effectiveContext = resolveContextWindowTokens(gen.contextWindowTokens, modelContextMax)
                                val selectedContext = if (effectiveContext <= 0 || effectiveContext >= modelContextMax) "0" else effectiveContext.toString()
                                ChoiceGrid(contextOptions, selectedContext) { value ->
                                    controller.updateCurrentModelGeneration { it.copy(contextWindowTokens = value.toIntOrNull() ?: 0) }
                                }
                                Text(
                                    "默认使用模型支持的最大上下文，也可以调小到 512K、256K 等更小档位；不会超过模型上限。",
                                    fontSize = 11.sp, color = colors.onSurfaceVariant, lineHeight = 16.sp,
                                )
                            }
                            StudioDivider()
                        }

                        if (!isAuto && (spec?.budgetMax ?: 0) > 0) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text("思考预算", fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
                                    Spacer(Modifier.weight(1f))
                                    Text("模型上限 ${ModelMetaFormat.tokens(spec?.budgetMax)}", fontSize = 11.sp, color = colors.onSurfaceVariant)
                                }
                                val budgetOptions = listOf("default" to "默认") +
                                    ModelMetaFormat.budgetChoices(spec?.budgetMax ?: 0).map { it.toString() to ModelMetaFormat.tokens(it) }
                                ChoiceGrid(budgetOptions, gen.reasoningBudget?.toString() ?: "default") { value ->
                                    controller.updateCurrentModelGeneration {
                                        it.copy(reasoningBudget = value.toIntOrNull())
                                    }
                                }
                                Text("控制推理阶段最多消耗的 token；选「默认」时不传 reasoning_budget。", fontSize = 11.sp, color = colors.onSurfaceVariant, lineHeight = 16.sp)
                            }
                            StudioDivider()
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("温度", fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
                                Spacer(Modifier.weight(1f))
                                val shownTemp = (tempValue * 100).roundToInt() / 100f
                                Text(
                                    if (gen.temperature == null) "$shownTemp · 推荐默认" else "$shownTemp",
                                    fontSize = 12.sp, color = colors.primary, fontFamily = appMonoFont(),
                                )
                                if (gen.temperature != null) {
                                    Spacer(Modifier.width(10.dp))
                                    Text(
                                        "恢复默认",
                                        fontSize = 11.5.sp, color = colors.onSurfaceVariant,
                                        modifier = Modifier.clip(RoundedCornerShape(6.dp))
                                            .clickable { controller.updateCurrentModelGeneration { it.copy(temperature = null) } }
                                            .padding(horizontal = 4.dp, vertical = 2.dp),
                                    )
                                }
                            }
                            Slider(
                                value = tempValue,
                                onValueChange = { tempValue = it },
                                onValueChangeFinished = {
                                    val rounded = (tempValue * 20).roundToInt() / 20f
                                    controller.updateCurrentModelGeneration {
                                        it.copy(
                                            temperature = if (kotlin.math.abs(rounded - DEFAULT_TEMPERATURE) < 0.001f) null else rounded
                                        )
                                    }
                                },
                                valueRange = 0f..1.5f,
                                steps = 29,
                            )
                            Row {
                                Text("更稳定", fontSize = 10.5.sp, color = colors.onSurfaceVariant)
                                Spacer(Modifier.weight(1f))
                                Text("推荐 0.7", fontSize = 10.5.sp, color = colors.primary)
                                Spacer(Modifier.weight(1f))
                                Text("更发散", fontSize = 10.5.sp, color = colors.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChoiceGrid(options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
    val rows = options.chunked(4)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        rows.forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { (value, label) ->
                    SettingsChoiceChip(
                        label = label,
                        selected = selected == value,
                        onClick = { onSelect(value) },
                        modifier = Modifier.weight(1f),
                    )
                }
                repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun SettingsChoiceChip(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(8.dp)
    Box(
        modifier.clip(shape)
            .background(if (selected) colors.primaryContainer.copy(alpha = 0.65f) else colors.surfaceContainerLow)
            .border(1.dp, if (selected) colors.primary.copy(alpha = 0.7f) else colors.outlineVariant, shape)
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp, horizontal = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label, fontSize = 12.sp, maxLines = 1,
            color = if (selected) colors.primary else colors.onSurfaceVariant,
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
        )
    }
}

@Composable
private fun ThemePreviewCard(label: String, mode: String, icon: ImageVector, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier = modifier
            .clip(shape)
            .background(if (selected) colors.primaryContainer.copy(alpha = 0.35f) else colors.surfaceContainerLow)
            .border(1.5.dp, if (selected) colors.primary else colors.outlineVariant, shape)
            .clickable(onClick = onClick)
            .padding(10.dp),
    ) {
        // 迷你窗口预览
        Box(
            Modifier.fillMaxWidth().height(74.dp)
                .clip(RoundedCornerShape(7.dp))
                .border(1.dp, colors.outline.copy(alpha = 0.8f), RoundedCornerShape(7.dp)),
        ) {
            when (mode) {
                "light" -> MiniWindow(isDark = false)
                "dark" -> MiniWindow(isDark = true)
                else -> Row(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f).fillMaxHeight()) { MiniWindow(isDark = false, compact = true) }
                    Box(Modifier.weight(1f).fillMaxHeight()) { MiniWindow(isDark = true, compact = true) }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(14.dp), tint = if (selected) colors.primary else colors.onSurfaceVariant)
            Spacer(Modifier.width(6.dp))
            Text(label, fontSize = 12.5.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal, color = colors.onSurface, modifier = Modifier.weight(1f))
            if (selected) Icon(AppIcons.Check, null, Modifier.size(14.dp), tint = colors.primary)
        }
    }
}

@Composable
private fun MiniWindow(isDark: Boolean, compact: Boolean = false) {
    val bg = if (isDark) Color(0xFF10141D) else Color(0xFFF7F8FB)
    val rail = if (isDark) Color(0xFF181E2A) else Color(0xFFE9ECF3)
    val line = if (isDark) Color(0xFF2A3446) else Color(0xFFD8DDE8)
    Row(Modifier.fillMaxSize().background(bg)) {
        if (!compact) {
            Box(Modifier.width(26.dp).fillMaxHeight().background(rail).padding(5.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Box(Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(2.dp)).background(AppColors.Accent))
                    Box(Modifier.fillMaxWidth(0.8f).height(3.dp).background(line))
                    Box(Modifier.fillMaxWidth(0.6f).height(3.dp).background(line))
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxHeight().padding(8.dp)) {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center) {
                Box(Modifier.fillMaxWidth(0.55f).height(5.dp).clip(RoundedCornerShape(2.dp)).background(if (isDark) Color(0xFFCBD5E1) else Color(0xFF1E293B)))
                Spacer(Modifier.height(5.dp))
                Box(Modifier.fillMaxWidth(0.85f).height(3.dp).background(line))
                Spacer(Modifier.height(3.dp))
                Box(Modifier.fillMaxWidth(0.7f).height(3.dp).background(line))
                Spacer(Modifier.height(7.dp))
                Box(Modifier.fillMaxWidth().height(11.dp).clip(RoundedCornerShape(3.dp)).background(if (isDark) Color(0xFF1D2534) else Color.White).border(1.dp, line, RoundedCornerShape(3.dp)))
            }
        }
    }
}
