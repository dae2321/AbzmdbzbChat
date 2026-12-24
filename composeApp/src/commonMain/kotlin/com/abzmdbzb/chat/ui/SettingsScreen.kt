@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.abzmdbzb.chat.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.abzmdbzb.chat.AppController
import com.abzmdbzb.chat.GatewayConnectionState
import com.abzmdbzb.chat.core.model.AgentAccessMode
import com.abzmdbzb.chat.core.store.isDesktopPlatform

private data class SettingsTabDef(val id: String, val title: String, val icon: androidx.compose.ui.graphics.vector.ImageVector)

private val settingsTabs = listOf(
    SettingsTabDef("connection", "连接网关", AppIcons.Bolt),
    SettingsTabDef("models", "模型", AppIcons.Model),
    SettingsTabDef("general", "通用", AppIcons.Tune),
    SettingsTabDef("agents", "智能体", AppIcons.Chat),
    SettingsTabDef("instructions", "指令", AppIcons.Edit),
    SettingsTabDef("mcp", "MCP", AppIcons.Folder),
    SettingsTabDef("skills", "Skill", AppIcons.Spark),
    SettingsTabDef("plugins", "插件", AppIcons.More),
)

/**
 * 客户端独立设置页（对齐 Codex 信息架构）：连接网关 / 模型 / 通用 / 智能体 / 指令 / MCP / Skill / 插件。
 * 网关调度、渠道、密钥池全部在 Ubuntu 服务端的可视化程序里管理，客户端只负责接入 API。
 */
@Composable
fun SettingsScreen(controller: AppController) {
    PlatformBackHandler(enabled = true) { controller.settingsOpen = false }
    validateSettingsTab(controller)
    if (isDesktopPlatform) {
        DesktopSettingsScreen(controller)
    } else {
        MobileSettingsScreen(controller)
    }
}

private fun validateSettingsTab(controller: AppController) {
    if (settingsTabs.none { it.id == controller.settingsTab }) controller.settingsTab = "connection"
}

@Composable
private fun DesktopSettingsScreen(controller: AppController) {
    val colors = MaterialTheme.colorScheme
    val active = controller.settingsTab
    Row(Modifier.fillMaxSize().background(colors.background)) {
        Column(
            Modifier.width(244.dp).fillMaxHeight().background(colors.surfaceContainerLow)
                .padding(horizontal = 14.dp),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { controller.settingsOpen = false }, modifier = Modifier.size(36.dp)) {
                    Icon(AppIcons.Back, contentDescription = "返回", tint = colors.onSurface)
                }
                Spacer(Modifier.width(4.dp))
                Column {
                    Text("设置", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = colors.onSurface)
                    Text("客户端 · 远程模式", fontSize = 10.5.sp, color = colors.onSurfaceVariant)
                }
            }
            Spacer(Modifier.height(16.dp))
            Text("工作区与偏好", fontSize = 10.5.sp, letterSpacing = 0.8.sp, color = colors.onSurfaceVariant,
                modifier = Modifier.padding(start = 10.dp, bottom = 8.dp))
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                settingsTabs.forEach { tab ->
                    val selected = active == tab.id
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(11.dp))
                            .background(if (selected) colors.surfaceContainerHighest else Color.Transparent)
                            .clickable { controller.settingsTab = tab.id }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(tab.icon, null, Modifier.size(17.dp), tint = if (selected) colors.primary else colors.onSurfaceVariant)
                        Spacer(Modifier.width(10.dp))
                        Text(
                            tab.title, fontSize = 13.5.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (selected) colors.onSurface else colors.onSurfaceVariant,
                        )
                        if (selected) {
                            Spacer(Modifier.weight(1f))
                            Box(Modifier.size(5.dp).clip(CircleShape).background(colors.primary))
                        }
                    }
                }
            }
            GatewayMiniStatus(controller)
            Spacer(Modifier.height(14.dp))
        }
        Box(Modifier.width(1.dp).fillMaxHeight().background(colors.outlineVariant))
        Box(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) {
            Box(Modifier.widthIn(max = 760.dp).fillMaxWidth().padding(horizontal = 36.dp, vertical = 28.dp)) {
                SettingsTabContent(active, controller)
            }
        }
    }
}

@Composable
private fun GatewayMiniStatus(controller: AppController) {
    val colors = MaterialTheme.colorScheme
    val online = controller.gatewayState == GatewayConnectionState.ONLINE
    val checking = controller.gatewayState == GatewayConnectionState.CHECKING
    val dotColor = when {
        checking -> colors.onSurfaceVariant
        online -> Color(0xFF2FA36B)
        else -> MaterialTheme.colorScheme.error
    }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(colors.surfaceContainerHigh)
            .clickable { controller.settingsTab = "connection" }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(7.dp).clip(CircleShape).background(dotColor))
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(
                when {
                    checking -> "正在连接网关…"
                    online -> "网关在线"
                    else -> "网关未连接"
                },
                fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = colors.onSurface,
            )
            Text(
                controller.config.settings.gatewayUrl.removePrefix("http://").removePrefix("https://").take(28),
                fontSize = 10.sp, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun MobileSettingsScreen(controller: AppController) {
    val colors = MaterialTheme.colorScheme
    val active = controller.settingsTab
    Column(Modifier.fillMaxSize().background(colors.background).statusBarsPadding().navigationBarsPadding()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { controller.settingsOpen = false }) {
                Icon(AppIcons.Back, contentDescription = "返回", tint = colors.onSurface)
            }
            Text("设置", fontSize = 19.sp, fontWeight = FontWeight.Bold, color = colors.onSurface)
        }
        ScrollableTabRow(
            selectedTabIndex = settingsTabs.indexOfFirst { it.id == active }.coerceAtLeast(0),
            edgePadding = 12.dp,
            containerColor = colors.background,
            contentColor = colors.primary,
            divider = { Box(Modifier.fillMaxWidth().height(1.dp).background(colors.outlineVariant)) },
        ) {
            settingsTabs.forEach { tab ->
                Tab(
                    selected = active == tab.id,
                    onClick = { controller.settingsTab = tab.id },
                    text = {
                        Text(
                            tab.title, fontSize = 13.sp,
                            fontWeight = if (active == tab.id) FontWeight.SemiBold else FontWeight.Normal,
                        )
                    },
                    selectedContentColor = colors.primary,
                    unselectedContentColor = colors.onSurfaceVariant,
                )
            }
        }
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SettingsTabContent(active, controller)
        }
    }
}

@Composable
private fun SettingsTabContent(tab: String, controller: AppController) {
    when (tab) {
        "connection" -> ConnectionTab(controller)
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
private fun SettingsCard(
    title: String,
    subtitle: String? = null,
    content: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(18.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(colors.surfaceContainerLow)
            .border(1.dp, colors.outlineVariant, shape).padding(18.dp),
    ) {
        Text(title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
        if (subtitle != null) {
            Spacer(Modifier.height(3.dp))
            Text(subtitle, fontSize = 11.5.sp, color = colors.onSurfaceVariant, lineHeight = 17.sp)
        }
        Spacer(Modifier.height(14.dp))
        content()
    }
}

@Composable
private fun ConnectionTab(controller: AppController) {
    val colors = MaterialTheme.colorScheme
    val settings = controller.config.settings
    var url by remember(settings.gatewayUrl) { mutableStateOf(settings.gatewayUrl) }
    var token by remember(settings.gatewayToken) { mutableStateOf(settings.gatewayToken) }
    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<String?>(null) }
    var testOk by remember { mutableStateOf<Boolean?>(null) }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("连接网关", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = colors.onSurface)
        Text(
            "客户端不再内置网关。在 Ubuntu arm64 服务端运行 Abzmdbzb Gateway 后，在这里填入它的地址即可开始对话。",
            fontSize = 12.5.sp, color = colors.onSurfaceVariant, lineHeight = 19.sp,
        )

        // 当前连接状态
        val online = controller.gatewayState == GatewayConnectionState.ONLINE
        val checking = controller.gatewayState == GatewayConnectionState.CHECKING || controller.gatewayRefreshing
        val statusColor = when {
            checking -> colors.onSurfaceVariant
            online -> Color(0xFF2FA36B)
            else -> MaterialTheme.colorScheme.error
        }
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                .background(statusColor.copy(alpha = 0.08f))
                .border(1.dp, statusColor.copy(alpha = 0.28f), RoundedCornerShape(16.dp))
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(9.dp).clip(CircleShape).background(statusColor))
            Spacer(Modifier.width(11.dp))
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
                        online -> {
                            val h = controller.gatewayHealth
                            "可用模型 ${controller.remoteModels.size} 个 · 渠道 ${h?.providers ?: 0} 个 · 运行 ${h?.uptimeSec ?: 0}s"
                        }
                        else -> controller.gatewayError ?: "请检查地址、端口、访问令牌与防火墙"
                    },
                    fontSize = 11.sp, color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
            if (!checking) {
                OutlinedButton(
                    onClick = { controller.refreshGateway() },
                    shape = RoundedCornerShape(50),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.onSurface),
                ) { Text("刷新连接", fontSize = 11.5.sp) }
            }
        }

        SettingsCard("服务端地址", "Ubuntu arm64 网关上显示的 HTTP 地址，例如 http://192.168.0.109:8787") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text("http://192.168.0.109:8787", fontSize = 13.sp) },
                    shape = RoundedCornerShape(12.dp),
                )
                OutlinedTextField(
                    value = token,
                    onValueChange = { token = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("访问令牌（服务端未设置可留空）", fontSize = 12.sp) },
                    shape = RoundedCornerShape(12.dp),
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = {
                            controller.saveGatewayConnection(url, token)
                            testResult = null
                            testOk = null
                        },
                        shape = RoundedCornerShape(50),
                        colors = ButtonDefaults.buttonColors(containerColor = colors.primary, contentColor = Color.White),
                    ) { Text("保存并连接", fontSize = 12.5.sp) }
                    OutlinedButton(
                        onClick = {
                            testing = true
                            testResult = null
                            testOk = null
                            controller.testGatewayConnection(url, token) { res ->
                                testing = false
                                res.onSuccess { h ->
                                    testOk = true
                                    testResult = "连接成功：${h.name} v${h.version}，${h.models} 个模型"
                                }.onFailure { t ->
                                    testOk = false
                                    testResult = t.message ?: "连接失败"
                                }
                            }
                        },
                        enabled = !testing && url.isNotBlank(),
                        shape = RoundedCornerShape(50),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.onSurface),
                    ) { Text(if (testing) "测试中…" else "测试连接", fontSize = 12.5.sp) }
                    testResult?.let { msg ->
                        Text(
                            msg, fontSize = 11.5.sp,
                            color = if (testOk == true) Color(0xFF2FA36B) else MaterialTheme.colorScheme.error,
                            maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }

        SettingsCard("远程模型", "模型列表由网关实时下发，切换模型只影响客户端当前选择") {
            if (controller.remoteModels.isEmpty()) {
                Text(
                    if (online) "服务端尚未配置可用模型，请到 Ubuntu 网关界面的「上游渠道」添加渠道与密钥。"
                    else "连接网关后会自动拉取可用模型列表。",
                    fontSize = 12.sp, color = colors.onSurfaceVariant, lineHeight = 18.sp,
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    controller.remoteModels.forEach { m ->
                        val selected = controller.selectedModel == m.id
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(11.dp))
                                .background(if (selected) colors.primaryContainer.copy(alpha = 0.6f) else colors.surfaceContainerHigh)
                                .clickable { controller.chooseModel(m.id) }
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier.size(6.dp).clip(CircleShape).background(if (selected) colors.primary else colors.outline)
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(m.id, fontSize = 12.5.sp, color = colors.onSurface, modifier = Modifier.weight(1f),
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(m.provider, fontSize = 10.5.sp, color = colors.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun GeneralSettingsTab(controller: AppController) {
    val colors = MaterialTheme.colorScheme
    val settings = controller.config.settings
    var workspaceDir by remember(settings.workspaceDir) { mutableStateOf(controller.effectiveWorkspaceDir()) }
    var prompt by remember(settings.systemPrompt) { mutableStateOf(settings.systemPrompt) }
    var savedHint by remember { mutableStateOf<String?>(null) }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("通用", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = colors.onSurface)

        SettingsCard("外观", "深色 / 浅色 / 跟随系统，立即生效") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("system" to "跟随系统", "light" to "浅色", "dark" to "深色").forEach { (mode, label) ->
                    val selected = settings.themeMode.equals(mode, ignoreCase = true)
                    Row(
                        Modifier.weight(1f).clip(RoundedCornerShape(11.dp))
                            .background(if (selected) colors.primaryContainer.copy(alpha = 0.7f) else colors.surfaceContainerHigh)
                            .border(1.dp, if (selected) colors.primary.copy(alpha = 0.5f) else Color.Transparent, RoundedCornerShape(11.dp))
                            .clickable { controller.updateSettings(settings.copy(themeMode = mode)) }
                            .padding(vertical = 10.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val icon = when (mode) {
                            "dark" -> AppIcons.Moon
                            "light" -> AppIcons.Sun
                            else -> AppIcons.Auto
                        }
                        Icon(icon, null, Modifier.size(16.dp), tint = if (selected) colors.primary else colors.onSurfaceVariant)
                        Spacer(Modifier.width(7.dp))
                        Text(label, fontSize = 12.5.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (selected) colors.onSurface else colors.onSurfaceVariant)
                    }
                }
            }
        }

        SettingsCard("Agent 模式", "工具在本地客户端执行（文件、命令、浏览器、电脑操控、MCP、Skill），只把模型请求发给网关") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("启用 Agent", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
                        Text("允许多步工具调用循环；关闭后只进行普通对话", fontSize = 11.sp, color = colors.onSurfaceVariant)
                    }
                    Switch(checked = settings.agentEnabled, onCheckedChange = { controller.updateSettings(settings.copy(agentEnabled = it)) })
                }
                Spacer(Modifier.height(2.dp))
                Text("权限模式", fontSize = 11.5.sp, color = colors.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AgentAccessMode.entries.forEach { mode ->
                        val selected = settings.agentAccessMode == mode
                        Column(
                            Modifier.weight(1f).clip(RoundedCornerShape(11.dp))
                                .background(if (selected) colors.primaryContainer.copy(alpha = 0.7f) else colors.surfaceContainerHigh)
                                .border(1.dp, if (selected) colors.primary.copy(alpha = 0.5f) else Color.Transparent, RoundedCornerShape(11.dp))
                                .clickable { controller.updateSettings(settings.copy(agentAccessMode = mode)) }
                                .padding(horizontal = 10.dp, vertical = 9.dp),
                        ) {
                            Text(mode.label, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
                            Spacer(Modifier.height(2.dp))
                            Text(
                                when (mode) {
                                    AgentAccessMode.READ_ONLY -> "只读工具"
                                    AgentAccessMode.ASK -> "写入前确认"
                                    AgentAccessMode.AUTO -> "全部自动执行"
                                },
                                fontSize = 10.sp, color = colors.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        SettingsCard("当前工作区目录", "Agent 文件与命令工具的相对路径基于该目录解析；项目指令自动读取 AGENTS.md / CLAUDE.md") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = workspaceDir,
                    onValueChange = { workspaceDir = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(
                        onClick = {
                            controller.updateActiveWorkspacePath(workspaceDir.trim())
                            savedHint = "已更新当前工作区目录"
                        },
                        shape = RoundedCornerShape(50),
                        colors = ButtonDefaults.buttonColors(containerColor = colors.primary, contentColor = Color.White),
                    ) { Text("保存目录", fontSize = 12.sp) }
                    Spacer(Modifier.width(10.dp))
                    Text(savedHint ?: "当前工作区：${controller.activeWorkspace()?.name ?: "默认工作区"}",
                        fontSize = 11.sp, color = colors.onSurfaceVariant)
                }
            }
        }

        SettingsCard("系统提示词", "覆盖服务端默认系统提示词；留空则使用服务端配置") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = prompt,
                    onValueChange = { prompt = it },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 3,
                    maxLines = 6,
                    placeholder = { Text("例如：你是一名严谨的工程助手，回答尽量简洁。", fontSize = 12.sp) },
                    shape = RoundedCornerShape(12.dp),
                )
                Button(
                    onClick = {
                        controller.updateSettings(settings.copy(systemPrompt = prompt))
                        savedHint = "已保存系统提示词"
                    },
                    shape = RoundedCornerShape(50),
                    colors = ButtonDefaults.buttonColors(containerColor = colors.primary, contentColor = Color.White),
                ) { Text("保存提示词", fontSize = 12.sp) }
            }
        }
    }
}