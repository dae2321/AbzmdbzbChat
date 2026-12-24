package com.abzmdbzb.chat.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.abzmdbzb.chat.AppController
import com.abzmdbzb.chat.ui.theme.appMonoFont
import com.abzmdbzb.chat.ui.theme.appSansFont

private data class PaletteCommand(
    val id: String,
    val title: String,
    val subtitle: String = "",
    val shortcut: String = "",
    val group: String = "",
    val action: () -> Unit,
)

@Composable
fun CommandPalette(
    controller: AppController,
    onDismiss: () -> Unit,
    onRename: () -> Unit,
    onOpenModels: () -> Unit,
    onToggleTerminal: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val conv = controller.activeConversation()
    val generating = controller.generatingConversationId != null
    var keyword by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf(0) }
    val focusRequester = remember { FocusRequester() }
    val listState = rememberLazyListState()

    val commands = remember(controller.ticker, controller.config, conv.id, conv.archived, conv.title, generating, controller.config.settings.alwaysAllowTools, conv.approvedTools) {
        buildList {
            add(PaletteCommand("new", "新建对话", "在当前工作区创建空白会话", "Ctrl N", "会话") { controller.newConversation() })
            add(PaletteCommand("search", "搜索历史对话", "按语义匹配之前聊过的内容", "Ctrl F", "会话") { controller.searchOpen = true })
            add(PaletteCommand("rename", "重命名当前对话", conv.title, "", "会话") { onRename() })
            add(PaletteCommand("archive", if (conv.archived) "取消归档当前对话" else "归档当前对话", conv.title, "", "会话") { controller.archiveConversation(conv.id, archived = !conv.archived) })
            if (generating) {
                add(PaletteCommand("stop", "停止生成", "中止当前 Agent 运行", "", "会话") { controller.stopGeneration() })
            } else if (conv.messages.any { it.role == com.abzmdbzb.chat.model.Role.USER }) {
                add(PaletteCommand("retry", "重新生成上一条回复", "从最后一条用户消息重试", "", "会话") { controller.retryLast() })
            }
            add(PaletteCommand("terminal", "展开 / 收起内置终端", "在当前工作区打开本地 shell", "", "工具") { onToggleTerminal() })
            add(PaletteCommand("models", "切换模型…", "打开模型选择弹窗", "", "工具") { onOpenModels() })
            if (conv.approvedTools.isNotEmpty()) {
                add(PaletteCommand("clear-conv-tools", "清除本对话允许的工具", conv.approvedTools.joinToString("、"), "", "权限") {
                    controller.clearConversationApprovedTools(conv.id)
                })
            }
            if (controller.config.settings.alwaysAllowTools.isNotEmpty()) {
                add(PaletteCommand("clear-always-tools", "清除始终允许的工具", controller.config.settings.alwaysAllowTools.joinToString("、"), "", "权限") {
                    controller.clearAlwaysAllowedTools()
                })
            }
            controller.workspaces().forEach { ws ->
                add(PaletteCommand("ws-${ws.id}", "切换工作区：${ws.name}", ws.path, "", "工作区") { controller.selectWorkspace(ws.id) })
            }
            controller.agents().forEach { agent ->
                add(PaletteCommand("agent-${agent.id}", "切换智能体：${agent.name}", agent.description, "", "智能体") {
                    controller.selectAgentForActiveConversation(agent.id)
                })
            }
            listOf(
                "connection" to "连接网关设置",
                "models" to "模型服务设置",
                "general" to "通用与外观设置",
                "agents" to "智能体设置",
                "instructions" to "指令设置",
                "mcp" to "MCP 服务器设置",
                "skills" to "Skills 设置",
                "plugins" to "插件与内核设置",
            ).forEach { (id, title) ->
                add(PaletteCommand("settings-$id", "打开$title", "设置 · $title", "", "设置") {
                    controller.settingsOpen = true
                    controller.settingsTab = id
                })
            }
        }
    }
    val filtered = commands.filter { c ->
        keyword.isBlank() || c.title.contains(keyword, true) || c.subtitle.contains(keyword, true) || c.group.contains(keyword, true)
    }

    LaunchedEffect(Unit) { runCatching { focusRequester.requestFocus() } }
    LaunchedEffect(keyword) { selected = 0 }
    LaunchedEffect(selected) {
        if (filtered.isNotEmpty() && selected in filtered.indices) {
            runCatching { listState.animateScrollToItem(selected) }
        }
    }

    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { shown = true }
    val scale by animateFloatAsState(if (shown) 1f else 0.97f, spring(dampingRatio = 0.85f, stiffness = 520f), label = "palScale")
    val alpha by animateFloatAsState(if (shown) 1f else 0f, tween(160), label = "palAlpha")

    Dialog(onDismissRequest = onDismiss) {
        Box(Modifier.padding(24.dp)) {
            Column(
                Modifier.widthIn(max = 600.dp).fillMaxWidth()
                    .graphicsLayer { scaleX = scale; scaleY = scale; this.alpha = alpha }
                    .shadow(30.dp, RoundedCornerShape(16.dp), ambientColor = Color(0x40000000), spotColor = Color(0x66000000))
                    .clip(RoundedCornerShape(16.dp))
                    .background(studioDialogSurface())
                    .border(1.dp, colors.outline.copy(alpha = 0.85f), RoundedCornerShape(16.dp)),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(AppIcons.Command, null, Modifier.size(20.dp), tint = colors.primary)
                    Spacer(Modifier.width(12.dp))
                    BasicTextField(
                        value = keyword,
                        onValueChange = { keyword = it },
                        modifier = Modifier.weight(1f).focusRequester(focusRequester).onPreviewKeyEvent { e ->
                            if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            when (e.key) {
                                Key.DirectionDown -> { if (filtered.isNotEmpty()) selected = (selected + 1).coerceAtMost(filtered.lastIndex); true }
                                Key.DirectionUp -> { if (filtered.isNotEmpty()) selected = (selected - 1).coerceAtLeast(0); true }
                                Key.Enter -> {
                                    filtered.getOrNull(selected)?.let { c -> onDismiss(); c.action() }
                                    true
                                }
                                Key.Escape -> { onDismiss(); true }
                                else -> false
                            }
                        },
                        singleLine = true,
                        textStyle = TextStyle(fontSize = 15.sp, color = colors.onSurface, fontFamily = appSansFont()),
                        decorationBox = { inner ->
                            Box {
                                if (keyword.isEmpty()) {
                                    Text("搜索命令、工作区、智能体或设置…", fontSize = 14.sp, color = colors.onSurfaceVariant)
                                }
                                inner()
                            }
                        },
                    )
                    Spacer(Modifier.width(8.dp))
                    Kbd("Esc")
                }
                StudioDivider()

                if (filtered.isEmpty()) {
                    Text(
                        "没有匹配的指令",
                        fontSize = 12.5.sp, color = colors.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 28.dp),
                    )
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxWidth().heightIn(max = 390.dp).padding(horizontal = 8.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        itemsIndexed(filtered, key = { _, c -> c.id }) { index, c ->
                            val active = index == selected
                            Row(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp))
                                    .background(if (active) colors.primaryContainer.copy(alpha = 0.65f) else Color.Transparent)
                                    .clickable { onDismiss(); c.action() }
                                    .padding(horizontal = 12.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (c.group.isNotBlank()) {
                                    Box(
                                        Modifier.width(48.dp),
                                        contentAlignment = Alignment.CenterStart,
                                    ) {
                                        Text(c.group, fontSize = 10.5.sp, color = if (active) colors.primary else colors.onSurfaceVariant)
                                    }
                                }
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        c.title, fontSize = 13.sp,
                                        fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
                                        color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    )
                                    if (c.subtitle.isNotBlank()) {
                                        Text(c.subtitle, fontSize = 11.sp, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                                if (c.shortcut.isNotBlank()) {
                                    Spacer(Modifier.width(8.dp))
                                    Kbd(c.shortcut)
                                }
                            }
                        }
                    }
                }
                StudioDivider()
                Row(
                    Modifier.fillMaxWidth().background(colors.surfaceContainerLow).padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Kbd("↑ ↓") ; Text("选择", fontSize = 11.sp, color = colors.onSurfaceVariant)
                    Kbd("Enter"); Text("执行", fontSize = 11.sp, color = colors.onSurfaceVariant)
                    Kbd("Esc"); Text("关闭", fontSize = 11.sp, color = colors.onSurfaceVariant)
                    Spacer(Modifier.weight(1f))
                    Text("Command Palette", fontSize = 10.5.sp, color = colors.onSurfaceVariant.copy(alpha = 0.7f), fontFamily = appMonoFont())
                }
            }
        }
    }
}
