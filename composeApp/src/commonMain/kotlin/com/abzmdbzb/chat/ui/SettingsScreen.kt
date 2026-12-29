package com.abzmdbzb.chat.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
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
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import com.abzmdbzb.chat.core.model.CUSTOM_EMBEDDING_PREFIX
import com.abzmdbzb.chat.core.model.DEFAULT_TEMPERATURE
import com.abzmdbzb.chat.core.model.EmbeddingProviderConfig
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
    SettingsNavEntry("media", "媒体生成", "模型与连接", AppIcons.Image),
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
    val visibleEntries = if (controller.workspaceMode) settingsNavEntries else mobileNavEntries
    val active = visibleEntries.firstOrNull { it.id == controller.settingsTab }?.id ?: "connection"
    PlatformBackHandler(enabled = true) { controller.settingsOpen = false }

    if (!controller.workspaceMode) {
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
            val mobileScroll = rememberScrollState()
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(mobileScroll).touchDragScroll(mobileScroll)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            ) { SettingsTabContent(controller, active) }
        }
        return
    }

    var navFilter by remember { mutableStateOf("") }
    val back = { controller.settingsOpen = false }
    val entry = visibleEntries.first { it.id == active }
    val filtered = remember(navFilter) {
        val query = navFilter.trim()
        settingsNavEntries.filter { item ->
            val topics = when (item.id) {
                "connection" -> "服务器 状态 健康 首段 失败 耗时 网关"
                "autoroute" -> "自动路由 候选 强模型 竞速"
                "models" -> "第三方 服务商 API Key 直连 上下文 长度 能力 工具 图片 思考 内置"
                "media" -> "图片 视频 生图 生视频 媒体 生成 默认模型 比例 画质 清晰度 时长"
                "general" -> "主题 深色 浅色 外观 工作区 模型参数 推理 温度 上限 记忆 搜索 系统提示词 工具 权限"
                "agents" -> "Agent 模板"
                "instructions" -> "AGENTS.md CLAUDE.md 项目规则"
                "mcp" -> "协议 外部工具"
                "skills" -> "技能"
                else -> "扩展 市场"
            }
            "${item.id} ${item.label} ${item.group} $topics".contains(query, ignoreCase = true)
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(colors.background).onPreviewKeyEvent {
        when {
            it.type != KeyEventType.KeyDown -> false
            it.key == Key.Escape && navFilter.isNotBlank() -> { navFilter = ""; true }
            it.key == Key.Escape || (it.isCtrlPressed && it.key == Key.Comma) -> { back(); true }
            else -> false
        }
    }) {
        val compact = maxWidth < 1100.dp
        val focus = remember { FocusRequester() }
        val scroll = remember(active) { androidx.compose.foundation.ScrollState(0) }
        LaunchedEffect(Unit) { focus.requestFocus() }
        Row(Modifier.fillMaxSize().focusRequester(focus).focusable()) {
            Column(Modifier.width(if (compact) 219.dp else 247.dp).fillMaxHeight()
                .background(colors.surfaceContainerLowest).padding(horizontal = 12.dp)) {
                Row(Modifier.padding(vertical = 12.dp).fillMaxWidth().clip(RoundedCornerShape(7.dp))
                    .clickable(onClick = back).padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(AppIcons.Back, null, Modifier.size(17.dp), tint = colors.onSurface)
                    Text("返回工作区", fontSize = 13.sp, color = colors.onSurface, fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f).padding(start = 10.dp))
                    Kbd("Esc")
                }
                SettingsSearchBox(navFilter, { navFilter = it }, Modifier.onPreviewKeyEvent {
                    if (it.type != KeyEventType.KeyDown || it.key != Key.Enter || filtered.isEmpty()) false
                    else { controller.settingsTab = filtered.first().id; true }
                })
                val navScroll = rememberScrollState()
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(navScroll).touchDragScroll(navScroll).padding(vertical = 5.dp)) {
                    if (filtered.isEmpty()) {
                        Text("没有匹配的设置", Modifier.padding(12.dp), fontSize = 12.sp, color = colors.onSurfaceVariant)
                    }
                    filtered.groupBy { it.group }.forEach { (group, items) ->
                        Text(group, modifier = Modifier.padding(start = 10.dp, top = 16.dp, bottom = 6.dp),
                            fontSize = 11.5.sp, color = colors.onSurfaceVariant, fontWeight = FontWeight.Medium)
                        items.forEach { item ->
                            SettingsNavRow(item, item.id == active) { controller.settingsTab = item.id }
                        }
                    }
                }
                StudioDivider()
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                    BrandLogo(size = 25.dp)
                    Column(Modifier.weight(1f).padding(start = 9.dp)) {
                        Text("YunRun", color = colors.onSurface, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                        Text(com.abzmdbzb.chat.APP_VERSION_NAME, color = colors.onSurfaceVariant, fontSize = 11.sp, fontFamily = appMonoFont())
                    }
                    val theme = controller.config.settings.themeMode
                    listOf("light" to AppIcons.Sun, "dark" to AppIcons.Moon, "system" to AppIcons.Auto).forEach { (mode, icon) ->
                        val label = when (mode) { "light" -> "浅色"; "dark" -> "深色"; else -> "跟随系统" }
                        Box(Modifier.clip(RoundedCornerShape(7.dp))
                            .background(if (theme.equals(mode, true)) colors.primaryContainer else Color.Transparent)) {
                            StudioIconButton(icon, label, size = 28.dp, onClick = {
                                controller.updateSettings(controller.config.settings.copy(themeMode = mode))
                            })
                        }
                    }
                }
            }
            Box(Modifier.fillMaxHeight().width(1.dp).background(colors.outlineVariant))
            Column(Modifier.weight(1f).fillMaxHeight()) {
                Row(Modifier.height(51.dp).fillMaxWidth().padding(horizontal = 22.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("设置", fontSize = 13.sp, color = colors.onSurfaceVariant)
                    Icon(AppIcons.ChevronRight, null, Modifier.size(13.dp), tint = colors.outline)
                    Text(entry.group, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
                    Spacer(Modifier.weight(1f))
                    Row(Modifier.clip(RoundedCornerShape(6.dp)).clickable { controller.settingsTab = "connection" }
                        .padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        val checking = controller.gatewayRefreshing
                        val connected = controller.gatewayState == GatewayConnectionState.ONLINE
                        StatusDot(if (checking) colors.tertiary else if (connected) colors.primary else colors.error, size = 6.dp)
                        Text(when { checking -> "连接中"; connected -> "网关在线"; else -> "网关离线" },
                            Modifier.padding(start = 8.dp), color = colors.onSurfaceVariant, fontSize = 12.sp)
                    }
                }
                StudioDivider()
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                    key(active) {
                        Column(Modifier.widthIn(max = 920.dp).fillMaxWidth().verticalScroll(scroll).touchDragScroll(scroll)
                            .padding(horizontal = if (compact) 26.dp else 46.dp, vertical = 31.dp)) {
                            SettingsTabContent(controller, active)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun SettingsSearchBox(value: String, onValueChange: (String) -> Unit, modifier: Modifier = Modifier, hint: String = "搜索设置") {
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
                if (value.isEmpty()) Text(hint, fontSize = 12.sp, color = colors.onSurfaceVariant.copy(alpha = 0.7f))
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
    val source = remember { MutableInteractionSource() }
    val hover by source.collectIsHoveredAsState()
    val bg = when {
        selected -> colors.primaryContainer
        hover -> colors.surfaceContainerHigh
        else -> Color.Transparent
    }
    Row(
        Modifier.fillMaxWidth().padding(vertical = 1.5.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(bg)
            .hoverable(source)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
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
    }
}

@Composable
fun SettingsTabContent(controller: AppController, active: String) {
    when (active) {
        "connection" -> ConnectionTab(controller)
        "autoroute" -> AutoRouteTab(controller)
        "models" -> ModelsTab(controller)
        "media" -> MediaSettingsTab(controller)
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
internal fun SettingsCard(title: String, subtitle: String? = null, trailing: (@Composable RowScope.() -> Unit)? = null, content: @Composable () -> Unit) {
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
        subtitle = if (controller.workspaceMode) "内置模型由服务端调度。文件、终端、浏览器与 MCP 工具在这台电脑上执行。"
            else "内置模型和看图能力由服务端提供。照片和文档由你选择并发送。",
    )

    val online = controller.gatewayState == GatewayConnectionState.ONLINE
    val checking = controller.gatewayState == GatewayConnectionState.CHECKING || controller.gatewayRefreshing
    val statusColor = when {
        checking -> AppColors.Amber
        online -> AppColors.Emerald
        else -> AppColors.Rose
    }
    if (controller.workspaceMode) {
        val health = controller.gatewayHealth
        val selection = if (controller.config.defaultModel.isBlank()) "跟随服务端" else "本机指定"
        val effective = controller.activeChatModel
        val cols = listOf(
            "服务状态" to when {
                checking -> "检查中"
                !online -> "离线"
                health?.ready == false -> "未就绪"
                health?.modelStatus == "degraded" -> "近期有失败"
                health?.modelStatus == "ok" -> "最近请求成功"
                else -> "已连接"
            },
            "对话模型" to if (online) controller.remoteModels.size.toString() else "—",
            "运行中" to if (online && health != null && health.chatLimit > 0) "${health.activeChats} / ${health.chatLimit}" else "—",
        )
        Row(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 22.dp), verticalAlignment = Alignment.CenterVertically) {
            cols.forEachIndexed { index, (label, value) ->
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Text(label, fontSize = 12.sp, color = colors.onSurfaceVariant)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (index == 0) {
                            StatusDot(if (health?.ready == false || health?.modelStatus == "degraded") colors.tertiary else statusColor)
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(value, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, color = colors.onSurface)
                    }
                }
            }
            StudioButton("刷新连接", enabled = !checking, onClick = controller::refreshGateway, leadingIcon = AppIcons.Refresh)
        }
        if (online && health != null) {
            val stats = listOf(
                "服务版本" to (health.version.ifBlank { "未提供" }),
                "上游渠道" to health.providers.toString(),
                "近期请求" to "${health.recentRequests} 次",
                "失败 / 取消或断连" to "${health.recentFailures} / ${health.recentCancellations}",
                "首段耗时 P95" to (health.firstDeltaP95Ms?.let { if (it == 0L) "< 1ms" else com.abzmdbzb.chat.model.formatDurationMs(it) } ?: "暂无样本"),
            )
            stats.forEach { (key, value) ->
                StudioDivider()
                Row(Modifier.fillMaxWidth().padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(key, Modifier.weight(1f), fontSize = 13.sp, color = colors.onSurfaceVariant)
                    Text(value, fontSize = 13.sp, color = colors.onSurface, fontWeight = FontWeight.Medium)
                }
            }
        } else if (!checking) {
            Text(controller.gatewayError ?: "网关尚未连接，第三方直连仍可使用。", color = colors.error,
                fontSize = 13.sp, lineHeight = 20.sp, modifier = Modifier.padding(bottom = 18.dp))
        }
        StudioDivider()
        Row(Modifier.fillMaxWidth().padding(vertical = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("当前对话模型", fontSize = 13.sp, color = colors.onSurfaceVariant)
                Text(controller.modelLabel(effective), fontSize = 15.sp, color = colors.onSurface, fontWeight = FontWeight.Medium)
                Text(if (controller.selectedModel != effective) "由智能体指定" else selection, fontSize = 12.sp, color = colors.onSurfaceVariant)
            }
            StudioButton("管理模型", onClick = { controller.settingsTab = "models" }, leadingIcon = AppIcons.Model)
        }
        return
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
                        online -> controller.gatewayHealth?.let { "已连接 YunRun 网关 · v${it.version}" } ?: "网关在线"
                        else -> "网关未连接"
                    },
                    fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    when {
                        checking -> "正在检查健康状态与模型列表"
                        online -> "可用模型 ${controller.remoteModels.size} 个 · 渠道 ${controller.gatewayHealth?.providers ?: 0} 个 · 运行 ${controller.gatewayHealth?.uptimeSec ?: 0}s"
                        else -> controller.gatewayError ?: "远程网关暂不可用，请稍后刷新重试"
                    },
                    fontSize = 11.5.sp, color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
            StudioButton("刷新连接", onClick = { controller.refreshGateway() }, compact = true, leadingIcon = AppIcons.Refresh)
        }
    }

    SettingsCard("内置模型", "这里的选择只影响本机。可在模型服务中恢复跟随服务端。") {
        if (controller.remoteModels.isEmpty()) {
            Text(
                if (online) "服务端暂时没有可用的对话模型。"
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
    val desktopUi = controller.workspaceMode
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

    SettingsCard("联网搜索", "默认使用 Bing，搜索结果会作为参考资料交给当前模型") {
        StudioToggleRow(
            title = "开启联网搜索",
            subtitle = "开启后每次对话都会先检索实时信息，并尽量附上来源链接",
            checked = settings.webSearchEnabled,
            onCheckedChange = { controller.updateSettings(settings.copy(webSearchEnabled = it)) },
        )
        StudioToggleRow(
            title = "DuckDuckGo 补充搜索",
            subtitle = "开启后，联网搜索和智能体搜索工具会同时向 Bing 和 DuckDuckGo 发送搜索词",
            checked = settings.duckDuckGoEnabled,
            onCheckedChange = { controller.updateSettings(settings.copy(duckDuckGoEnabled = it)) },
        )
    }

    SettingsCard("语义记忆", "使用网关的嵌入模型在本地索引历史对话；换一种说法也能找到之前聊过的内容") {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            StudioToggleRow(
                title = "跨对话记忆",
                subtitle = "开启后会自动索引历史并参考其他对话。关闭后仍可手动搜索。",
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
                    Text("索引保存在本机。生成索引和语义搜索时，相关文本会经网关发给嵌入模型。", fontSize = 11.sp, lineHeight = 16.sp, color = colors.onSurfaceVariant)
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

    IndexModelSettingsCard(controller)
    SmallModelSettingsCard(controller)

    if (desktopUi) {
    CodebaseIndexSettingsCard(controller)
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
                                    AgentAccessMode.REVIEW -> "审查低风险操作"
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
    val modelKey = controller.activeChatModel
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
    val palette = if (!com.abzmdbzb.chat.ui.theme.LocalDesktopClient.current) null
        else if (isDark) com.abzmdbzb.chat.ui.theme.DesktopDark else com.abzmdbzb.chat.ui.theme.DesktopLight
    val bg = palette?.background ?: if (isDark) AppColors.BgDark else AppColors.BgLight
    val rail = palette?.surfaceContainerLowest ?: if (isDark) AppColors.RailDark else AppColors.RailLight
    val line = palette?.outlineVariant ?: if (isDark) AppColors.OutlineSoftDark else AppColors.OutlineSoftLight
    val accent = palette?.primary ?: if (isDark) Color(0xFF90B0CC) else AppColors.Accent
    Row(Modifier.fillMaxSize().background(bg)) {
        if (!compact) {
            Box(Modifier.width(26.dp).fillMaxHeight().background(rail).padding(5.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Box(Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(2.dp)).background(accent))
                    Box(Modifier.fillMaxWidth(0.8f).height(3.dp).background(line))
                    Box(Modifier.fillMaxWidth(0.6f).height(3.dp).background(line))
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxHeight().padding(8.dp)) {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center) {
                Box(Modifier.fillMaxWidth(0.55f).height(5.dp).clip(RoundedCornerShape(2.dp)).background(
                    palette?.onSurface ?: if (isDark) AppColors.TextDark else AppColors.TextLight
                ))
                Spacer(Modifier.height(5.dp))
                Box(Modifier.fillMaxWidth(0.85f).height(3.dp).background(line))
                Spacer(Modifier.height(3.dp))
                Box(Modifier.fillMaxWidth(0.7f).height(3.dp).background(line))
                Spacer(Modifier.height(7.dp))
                Box(Modifier.fillMaxWidth().height(11.dp).clip(RoundedCornerShape(3.dp)).background(
                    palette?.surface ?: if (isDark) AppColors.SurfaceDark else AppColors.SurfaceLight
                ).border(1.dp, line, RoundedCornerShape(3.dp)))
            }
        }
    }
}

@Composable
private fun CodebaseIndexSettingsCard(controller: AppController) {
    val colors = MaterialTheme.colorScheme
    val workspacePath = controller.codebaseWorkspaceDir()
    LaunchedEffect(workspacePath, controller.settingsOpen) {
        controller.refreshCodebaseIndexStats()
    }
    SettingsCard("代码库索引与检索", "按代码片段构建增量向量索引，供 codebase_search 做语义+关键词混合检索；索引仅保存在本机") {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column {
                Text(
                    if (controller.codeIndexStatus.isNotBlank()) controller.codeIndexStatus
                    else if (controller.codeIndexChunkCount > 0) "已索引 ${controller.codeIndexFileCount} 个文件、${controller.codeIndexChunkCount} 个代码片段"
                    else "尚未构建代码库索引（首次调用 codebase_search 时也会自动建立）",
                    fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = colors.onSurface,
                )
                Spacer(Modifier.height(4.dp))
                Text("工作区：$workspacePath", fontSize = 11.sp, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(4.dp))
                Text("默认使用当前索引模型（网关 auto / AMD Qwen3-Embedding-8B）生成向量；文本会发送至嵌入服务。自动排除 .git、build、node_modules 与二进制文件。", fontSize = 11.sp, lineHeight = 16.sp, color = colors.onSurfaceVariant)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                StudioButton(
                    if (controller.codeIndexChunkCount > 0) "增量更新" else "构建索引",
                    primary = true,
                    compact = true,
                    enabled = !controller.codeIndexBuilding && workspacePath.isNotBlank(),
                    onClick = { controller.buildCodebaseIndex(forceRebuild = false) },
                )
                StudioButton(
                    "重建",
                    compact = true,
                    enabled = !controller.codeIndexBuilding && workspacePath.isNotBlank(),
                    onClick = { controller.rebuildCodebaseIndex() },
                )
                StudioButton(
                    "清除",
                    compact = true,
                    danger = true,
                    enabled = controller.codeIndexChunkCount > 0 || controller.codeIndexBuilding,
                    onClick = { controller.clearCodebaseIndex() },
                )
            }
        }
    }
}

@Composable
private fun SmallModelSettingsCard(controller: AppController) {
    val colors = MaterialTheme.colorScheme
    val settings = controller.config.settings
    var menu by remember { mutableStateOf(false) }
    val options = controller.availableModelOptions()
    val resolved = com.abzmdbzb.chat.core.agent.SmallModelResolver.resolve(
        settings = settings,
        sessionModel = controller.activeChatModel,
        candidates = options,
    )
    val selectedLabel = if (settings.smallModel.isBlank()) "自动（同渠道 flash / haiku / mini 等）" else modelLabelOrKey(controller, settings.smallModel)
    SettingsCard("轻量辅助模型（Small Model）", "用于会话标题生成与「代我审批」低风险操作审查，降低延迟与成本") {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Box {
                Row(
                    Modifier.clip(RoundedCornerShape(8.dp)).background(colors.surfaceContainerLow)
                        .clickable { menu = true }.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("当前轻量模型", fontSize = 11.sp, color = colors.onSurfaceVariant)
                        Text(selectedLabel, fontSize = 12.5.sp, color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Icon(AppIcons.Expand, null, Modifier.size(14.dp), tint = colors.onSurfaceVariant)
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text("自动（同渠道 flash / haiku / mini 等）", fontSize = 12.5.sp) },
                        trailingIcon = if (settings.smallModel.isBlank()) {
                            { Icon(AppIcons.Check, null, Modifier.size(15.dp), tint = colors.primary) }
                        } else null,
                        onClick = {
                            menu = false
                            controller.updateSettings(settings.copy(smallModel = ""))
                        },
                    )
                    options.forEach { opt ->
                        DropdownMenuItem(
                            text = { Text(opt.name.ifBlank { opt.key } + " · " + opt.group, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            trailingIcon = if (settings.smallModel == opt.key) {
                                { Icon(AppIcons.Check, null, Modifier.size(15.dp), tint = colors.primary) }
                            } else null,
                            onClick = {
                                menu = false
                                controller.updateSettings(settings.copy(smallModel = opt.key))
                            },
                        )
                    }
                }
            }
            Text(
                "审查模型当前生效：" + (if (resolved.key.isBlank()) "会话当前模型" else resolved.key) + "。标题仅在配置了轻量模型或找到同渠道轻量档时自动生成，避免额外消耗主模型请求。",
                fontSize = 11.sp, lineHeight = 16.sp, color = colors.onSurfaceVariant,
            )
        }
    }
}

private fun modelLabelOrKey(controller: AppController, key: String): String =
    runCatching { controller.modelLabel(key) }.getOrDefault(key).ifBlank { key }

/** 索引 / 嵌入模型：内置跟随网关上游，用户可添加第三方 OpenAI 兼容嵌入服务。 */
@Composable
private fun IndexModelSettingsCard(controller: AppController) {
    val colors = MaterialTheme.colorScheme
    val settings = controller.config.settings
    var menu by remember { mutableStateOf(false) }
    var editor by remember { mutableStateOf<EmbeddingProviderConfig?>(null) }
    val builtinCandidates = buildList {
        add("auto")
        addAll(controller.embeddingModels)
        // 旧网关未提供 /api/embedding-models 时只列出已实测可用的 AMD 嵌入模型，不再展示 NIM 失效候选
        if (controller.embeddingModels.isEmpty()) {
            add("amd/Qwen3-Embedding-8B")
        }
    }
    val customOptions = settings.embeddingProviders.filter { it.enabled }.map { CUSTOM_EMBEDDING_PREFIX + it.id }
    val allOptions = builtinCandidates + customOptions
    val selectedLabel = when {
        settings.indexModel.startsWith(CUSTOM_EMBEDDING_PREFIX) ->
            settings.embeddingProviders.firstOrNull { it.id == settings.indexModel.removePrefix(CUSTOM_EMBEDDING_PREFIX) }
                ?.name?.let { "第三方 · $it" } ?: "第三方索引模型"
        settings.indexModel.isBlank() || settings.indexModel == "auto" -> "自动（网关选择）"
        else -> settings.indexModel
    }
    SettingsCard("索引与嵌入模型", "用于语义记忆与长附件检索；视频、音频、图片、文档优先由原生多模态模型直接处理") {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Box {
                Row(
                    Modifier.clip(RoundedCornerShape(8.dp)).background(colors.surfaceContainerLow)
                        .clickable { menu = true }.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("当前索引模型", fontSize = 11.sp, color = colors.onSurfaceVariant)
                        Text(selectedLabel, fontSize = 12.5.sp, color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Icon(AppIcons.Expand, null, Modifier.size(14.dp), tint = colors.onSurfaceVariant)
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    allOptions.forEach { key ->
                        val label = when {
                            key == "auto" -> "自动（网关选择）"
                            key.startsWith(CUSTOM_EMBEDDING_PREFIX) ->
                                "第三方 · " + (settings.embeddingProviders.firstOrNull {
                                    it.id == key.removePrefix(CUSTOM_EMBEDDING_PREFIX)
                                }?.name.orEmpty().ifBlank { "未命名" })
                            else -> key
                        }
                        DropdownMenuItem(
                            text = { Text(label, fontSize = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            trailingIcon = if (settings.indexModel == key || (key == "auto" && settings.indexModel.isBlank())) {
                                { Icon(AppIcons.Check, null, Modifier.size(15.dp), tint = colors.primary) }
                            } else null,
                            onClick = {
                                menu = false
                                controller.updateSettings(settings.copy(indexModel = key))
                            },
                        )
                    }
                }
            }
            StudioDivider()
            settings.embeddingProviders.forEach { provider ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(provider.name.ifBlank { "第三方嵌入服务" }, fontSize = 12.5.sp, color = colors.onSurface)
                        Text("${provider.model} · ${provider.baseUrl}", fontSize = 10.5.sp, color = colors.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    StudioButton("编辑", compact = true, onClick = { editor = provider })
                    Spacer(Modifier.width(6.dp))
                    StudioButton("删除", compact = true, danger = true, onClick = {
                        val remaining = settings.embeddingProviders.filterNot { it.id == provider.id }
                        val nextIndex = settings.indexModel.takeIf {
                            it != CUSTOM_EMBEDDING_PREFIX + provider.id
                        }.orEmpty()
                        controller.updateSettings(settings.copy(embeddingProviders = remaining, indexModel = nextIndex))
                    })
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                StudioButton("添加第三方索引模型", compact = true, onClick = { editor = EmbeddingProviderConfig() })
                Spacer(Modifier.width(10.dp))
                Text(
                    if (controller.embeddingModels.isEmpty()) "网关未返回实测目录，仅显示已验证的 AMD 嵌入模型"
                    else "已发现 ${controller.embeddingModels.size} 个实测可用的网关嵌入模型",
                    fontSize = 11.sp, color = colors.onSurfaceVariant,
                )
            }
        }
    }
    editor?.let { current ->
        var name by remember(current.id) { mutableStateOf(current.name) }
        var baseUrl by remember(current.id) { mutableStateOf(current.baseUrl) }
        var apiKey by remember(current.id) { mutableStateOf(current.apiKey) }
        var model by remember(current.id) { mutableStateOf(current.model) }
        var dimensions by remember(current.id) { mutableStateOf(current.dimensions.toString()) }
        val exists = settings.embeddingProviders.any { it.id == current.id }
        StudioDialog(
            title = if (exists) "编辑第三方索引模型" else "添加第三方索引模型",
            subtitle = "兼容 OpenAI /embeddings 接口，密钥仅保存在本机",
            onDismiss = { editor = null },
            width = 460.dp,
            footer = {
                Spacer(Modifier.weight(1f))
                StudioButton("取消", onClick = { editor = null }, compact = true)
                StudioButton("保存", primary = true, compact = true, onClick = {
                    val updated = current.copy(
                        name = name.trim().ifBlank { model.trim().ifBlank { "第三方嵌入服务" } },
                        baseUrl = baseUrl.trim(), apiKey = apiKey.trim(), model = model.trim(),
                        dimensions = dimensions.toIntOrNull()?.coerceIn(64, 8192) ?: 1024,
                    )
                    if (updated.baseUrl.isBlank() || updated.model.isBlank()) return@StudioButton
                    val nextProviders = if (exists) settings.embeddingProviders.map { if (it.id == updated.id) updated else it }
                    else settings.embeddingProviders + updated
                    controller.updateSettings(
                        settings.copy(
                            embeddingProviders = nextProviders,
                            indexModel = if (settings.indexModel.isBlank() || !exists) CUSTOM_EMBEDDING_PREFIX + updated.id else settings.indexModel,
                        )
                    )
                    editor = null
                })
            },
        ) {
            StudioTextField(name, { name = it }, label = "显示名称", placeholder = "例如：本地 Ollama")
            StudioTextField(baseUrl, { baseUrl = it }, label = "服务地址", placeholder = "https://api.example.com/v1", mono = true)
            StudioTextField(apiKey, { apiKey = it }, label = "API Key（可选）", mono = true)
            StudioTextField(model, { model = it }, label = "嵌入模型 ID", placeholder = "text-embedding-3-small", mono = true)
            StudioTextField(dimensions, { dimensions = it }, label = "向量维度", mono = true)
        }
    }
}
