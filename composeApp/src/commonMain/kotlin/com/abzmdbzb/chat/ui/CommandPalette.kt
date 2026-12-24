package com.abzmdbzb.chat.ui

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.abzmdbzb.chat.AppController

private data class PaletteCommand(
    val id: String,
    val title: String,
    val subtitle: String = "",
    val shortcut: String = "",
    val group: String = "",
    val action: () -> Unit,
)

/** 桌面端命令面板（Ctrl+K）：快速新建、切换工作区/智能体/模型、打开设置与执行常用对话操作。 */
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
            add(PaletteCommand("new", "新建对话", "在当前工作区创建空白会话", "Ctrl+N") { controller.newConversation() })
            add(PaletteCommand("rename", "重命名当前对话", conv.title, "") { onRename() })
            add(
                PaletteCommand(
                    "archive", if (conv.archived) "取消归档当前对话" else "归档当前对话", conv.title, "",
                ) { controller.archiveConversation(conv.id, archived = !conv.archived) }
            )
            if (generating) {
                add(PaletteCommand("stop", "停止生成", "中止当前 Agent 运行", "") { controller.stopGeneration() })
            } else if (conv.messages.any { it.role == com.abzmdbzb.chat.model.Role.USER }) {
                add(PaletteCommand("retry", "重新生成上一条回复", "从最后一条用户消息重试", "") { controller.retryLast() })
            }
            add(PaletteCommand("terminal", "展开 / 收起内置终端", "在当前工作区打开本地 shell", "") { onToggleTerminal() })
            add(PaletteCommand("models", "切换模型…", "打开模型选择弹窗", "") { onOpenModels() })
            if (conv.approvedTools.isNotEmpty()) {
                add(PaletteCommand("clear-conv-tools", "清除本对话允许的工具", conv.approvedTools.joinToString("、"), "") {
                    controller.clearConversationApprovedTools(conv.id)
                })
            }
            if (controller.config.settings.alwaysAllowTools.isNotEmpty()) {
                add(PaletteCommand("clear-always-tools", "清除始终允许的工具", controller.config.settings.alwaysAllowTools.joinToString("、"), "") {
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
                "general" to "通用设置",
                "agents" to "智能体设置",
                "instructions" to "指令设置",
                "mcp" to "MCP 设置",
                "skills" to "Skill 设置",
                "plugins" to "插件设置",
            ).forEach { (id, title) ->
                add(PaletteCommand("settings-$id", "打开$title", "设置 → $title", "", "设置") {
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

    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier.widthIn(max = 560.dp).fillMaxWidth().clip(RoundedCornerShape(18.dp))
                .background(colors.surface)
                .border(1.dp, colors.outlineVariant, RoundedCornerShape(18.dp)),
        ) {
            Box(Modifier.padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 8.dp)) {
                OutlinedTextField(
                    value = keyword,
                    onValueChange = { keyword = it },
                    modifier = Modifier.fillMaxWidth().focusRequester(focusRequester).onPreviewKeyEvent { e ->
                        if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        when (e.key) {
                            Key.DirectionDown -> {
                                if (filtered.isNotEmpty()) selected = (selected + 1).coerceAtMost(filtered.lastIndex)
                                true
                            }
                            Key.DirectionUp -> {
                                if (filtered.isNotEmpty()) selected = (selected - 1).coerceAtLeast(0)
                                true
                            }
                            Key.Enter -> {
                                filtered.getOrNull(selected)?.let { c ->
                                    onDismiss()
                                    c.action()
                                }
                                true
                            }
                            Key.Escape -> {
                                onDismiss()
                                true
                            }
                            else -> false
                        }
                    },
                    singleLine = true,
                    placeholder = { Text("输入指令或搜索工作区、智能体、设置…", fontSize = 13.sp) },
                    shape = RoundedCornerShape(12.dp),
                )
            }
            if (filtered.isEmpty()) {
                Text(
                    "没有匹配的指令",
                    fontSize = 12.5.sp, color = colors.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 26.dp),
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxWidth().heightIn(max = 380.dp).padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    itemsIndexed(filtered, key = { _, c -> c.id }) { index, c ->
                        val active = index == selected
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                                .background(if (active) colors.surfaceContainerHigh else androidx.compose.ui.graphics.Color.Transparent)
                                .clickable {
                                    onDismiss()
                                    c.action()
                                }
                                .padding(horizontal = 11.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (c.group.isNotBlank()) {
                                Text(c.group, fontSize = 10.sp, color = colors.onSurfaceVariant.copy(alpha = 0.8f), modifier = Modifier.width(42.dp))
                            }
                            Column(Modifier.weight(1f)) {
                                Text(
                                    c.title, fontSize = 13.sp,
                                    fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
                                    color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                                if (c.subtitle.isNotBlank()) {
                                    Text(
                                        c.subtitle, fontSize = 10.5.sp, color = colors.onSurfaceVariant,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            if (c.shortcut.isNotBlank()) {
                                Spacer(Modifier.width(8.dp))
                                Text(c.shortcut, fontSize = 10.5.sp, color = colors.onSurfaceVariant.copy(alpha = 0.75f), fontFamily = FontFamily.Monospace)
                            }
                        }
                    }
                }
            }
            Row(
                Modifier.fillMaxWidth().background(colors.surfaceContainerLow).padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("↑↓ 选择   Enter 执行   Esc 关闭", fontSize = 10.5.sp, color = colors.onSurfaceVariant.copy(alpha = 0.75f))
                Spacer(Modifier.weight(1f))
                Text("Ctrl+K", fontSize = 10.5.sp, color = colors.onSurfaceVariant.copy(alpha = 0.75f), fontFamily = FontFamily.Monospace)
            }
        }
    }
}