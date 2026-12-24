package com.abzmdbzb.chat.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.abzmdbzb.chat.AppController
import com.abzmdbzb.chat.ActiveToolRun
import com.abzmdbzb.chat.GatewayConnectionState
import com.abzmdbzb.chat.PendingToolApproval
import com.abzmdbzb.chat.core.model.AgentAccessMode
import com.abzmdbzb.chat.core.model.WorkspaceConfig
import com.abzmdbzb.chat.core.store.isDesktopPlatform
import com.abzmdbzb.chat.model.ApprovalDecision
import com.abzmdbzb.chat.model.ChatAttachment
import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.Conversation
import com.abzmdbzb.chat.model.FileChange
import com.abzmdbzb.chat.model.Role
import com.abzmdbzb.chat.ui.theme.AppColors

@Composable
fun ChatScreen(controller: AppController) {
    val conv = controller.activeConversation()
    val desktop = isDesktopPlatform
    if (desktop) {
        DesktopChatLayout(controller, conv)
    } else {
        MobileChatLayout(controller, conv)
    }
    controller.pendingApproval?.let { approval ->
        ToolApprovalDialog(approval) { decision -> controller.resolveApproval(decision) }
    }
}

@Composable
private fun DesktopChatLayout(controller: AppController, conv: Conversation) {
    val colors = MaterialTheme.colorScheme
    var draft by remember(conv.id) { mutableStateOf("") }
    var pendingAttachments by remember(conv.id) { mutableStateOf<List<PastedAttachment>>(emptyList()) }
    var terminalOpen by remember { mutableStateOf(false) }
    var paletteOpen by remember { mutableStateOf(false) }
    var showModelPicker by remember { mutableStateOf(false) }
    var renaming by remember(conv.id) { mutableStateOf(false) }
    Row(
        Modifier.fillMaxSize().background(colors.background).onPreviewKeyEvent { e ->
            if (e.type == KeyEventType.KeyDown && e.isCtrlPressed) {
                when (e.key) {
                    Key.K -> {
                        paletteOpen = !paletteOpen
                        true
                    }
                    Key.N -> {
                        controller.newConversation()
                        true
                    }
                    else -> false
                }
            } else false
        }
    ) {
        Box(Modifier.width(288.dp).fillMaxHeight().background(colors.surfaceContainerLow)) {
            SidebarContent(controller)
        }
        Box(Modifier.width(1.dp).fillMaxHeight().background(colors.outlineVariant))
        Column(Modifier.weight(1f).fillMaxHeight().background(colors.background)) {
            DesktopTopBar(
                controller, conv, terminalOpen,
                onToggleTerminal = { terminalOpen = !terminalOpen },
                onRename = { renaming = true },
            )
            NoticeBar(controller.notice) { controller.notice = null }
            MessageList(controller, conv, Modifier.weight(1f), onSuggestion = { draft = it })
            AnimatedVisibility(
                visible = terminalOpen,
                enter = expandVertically(tween(220)) + fadeIn(tween(180)),
                exit = shrinkVertically(tween(180)) + fadeOut(tween(140)),
            ) {
                key(controller.effectiveWorkspaceDir()) {
                    TerminalPanel(
                        controller = controller,
                        workingDir = controller.effectiveWorkspaceDir(),
                        onClose = { terminalOpen = false },
                    )
                }
            }
            if (controller.activeTools.isNotEmpty()) {
                ActiveToolBar(controller.activeTools)
            }
            if (conv.plan.isNotEmpty()) {
                Box(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp), contentAlignment = Alignment.Center) {
                    PlanPanel(conv.plan, Modifier.widthIn(max = 820.dp).fillMaxWidth())
                }
            }
            DesktopComposer(
                controller, controller.generatingConversationId == conv.id, draft, { draft = it },
                pendingAttachments, { pendingAttachments = it },
                onOpenModels = { showModelPicker = true },
            )
        }
    }
    if (showModelPicker) ModelPickerDialog(controller) { showModelPicker = false }
    if (renaming) {
        TextInputDialog(
            title = "重命名对话",
            initial = conv.title,
            placeholder = "对话名称",
            confirmLabel = "保存",
            onDismiss = { renaming = false },
            onConfirm = { name ->
                controller.renameConversation(conv.id, name)
                renaming = false
            },
        )
    }
    if (paletteOpen) {
        CommandPalette(
            controller = controller,
            onDismiss = { paletteOpen = false },
            onRename = {
                paletteOpen = false
                renaming = true
            },
            onOpenModels = {
                paletteOpen = false
                showModelPicker = true
            },
            onToggleTerminal = { terminalOpen = !terminalOpen },
        )
    }
}

@Composable
private fun MobileChatLayout(controller: AppController, conv: Conversation) {
    val colors = MaterialTheme.colorScheme
    var drawerOpen by remember { mutableStateOf(false) }
    PlatformBackHandler(enabled = drawerOpen) { drawerOpen = false }
    Box(Modifier.fillMaxSize().background(colors.background)) {
        Column(Modifier.fillMaxSize().background(colors.background).statusBarsPadding().imePadding()) {
            MobileTopBar(controller, conv, onMenu = { drawerOpen = true })
            NoticeBar(controller.notice) { controller.notice = null }
            MessageList(controller, conv, Modifier.weight(1f))
            if (controller.activeTools.isNotEmpty()) {
                ActiveToolBar(controller.activeTools)
            }
            if (conv.plan.isNotEmpty()) {
                PlanPanel(conv.plan, Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp))
            }
            MobileComposer(controller, controller.generatingConversationId == conv.id)
        }
        if (drawerOpen) {
            Row(Modifier.fillMaxSize()) {
                Box(Modifier.width(296.dp).fillMaxHeight().background(colors.surface)) {
                    SidebarContent(controller, onClose = { drawerOpen = false })
                }
                Box(
                    Modifier.weight(1f).fillMaxHeight().background(Color.Black.copy(alpha = 0.45f))
                        .clickable { drawerOpen = false }
                )
            }
        }
    }
}

@Composable
private fun NoticeBar(notice: String?, onDismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    AnimatedVisibility(
        visible = !notice.isNullOrBlank(),
        enter = fadeIn(tween(180)) + expandVertically(tween(200)),
        exit = fadeOut(tween(140)) + shrinkVertically(tween(180)),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 28.dp, vertical = 6.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(colors.surfaceContainerHigh)
                .padding(start = 14.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(notice.orEmpty(), fontSize = 12.sp, color = colors.onSurface, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
            IconButton(onClick = onDismiss, modifier = Modifier.size(28.dp)) {
                Icon(AppIcons.Close, null, Modifier.size(14.dp), tint = colors.onSurfaceVariant)
            }
        }
    }
}

/** 工具执行中的实时进度条：显示当前正在运行的工具（并行时显示多个）与参数摘要。 */
@Composable
private fun ActiveToolBar(tools: List<ActiveToolRun>) {
    val colors = MaterialTheme.colorScheme
    if (tools.isEmpty()) return
    Box(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp), contentAlignment = Alignment.Center) {
        Row(
            Modifier.widthIn(max = 820.dp).fillMaxWidth().clip(RoundedCornerShape(10.dp))
                .background(colors.surfaceContainerLow)
                .border(1.dp, colors.outlineVariant.copy(alpha = 0.8f), RoundedCornerShape(10.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TypingDots(alpha = 0.85f)
            Spacer(Modifier.width(8.dp))
            Text(
                if (tools.size == 1) "正在执行 ${tools[0].toolName}" else "正在并行执行 ${tools.size} 个工具",
                fontSize = 12.sp, color = colors.onSurface, fontWeight = FontWeight.Medium,
            )
            Spacer(Modifier.width(10.dp))
            Text(
                tools.joinToString("  ") { it.args.removePrefix("{").removeSuffix("}").take(70) },
                fontSize = 10.5.sp, color = colors.onSurfaceVariant, fontFamily = FontFamily.Monospace,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun SidebarContent(controller: AppController, onClose: (() -> Unit)? = null) {
    val colors = MaterialTheme.colorScheme
    val workspaces = controller.workspaces()
    val activeWs = controller.activeWorkspaceId()
    var renameWorkspace by remember { mutableStateOf<WorkspaceConfig?>(null) }
    var deleteWorkspace by remember { mutableStateOf<WorkspaceConfig?>(null) }
    var moveConv by remember { mutableStateOf<Conversation?>(null) }
    var renameConv by remember { mutableStateOf<Conversation?>(null) }
    var archivedExpanded by remember { mutableStateOf(false) }
    val activeConvId = controller.store.activeId

    Column(Modifier.fillMaxHeight()) {
        // 品牌区：只保留 Logo 与名称，状态移到侧栏底部
        Row(
            Modifier.fillMaxWidth().padding(start = 18.dp, end = 16.dp, top = 22.dp, bottom = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BrandLogo(Modifier, 28.dp)
            Spacer(Modifier.width(10.dp))
            Text("Abzmdbzb", fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface, letterSpacing = 0.1.sp)
            Spacer(Modifier.weight(1f))
        }
        // 新对话：安静的双层底色按钮，hover 有轻微过渡
        val newChatInteraction = remember { MutableInteractionSource() }
        val newChatHovered by newChatInteraction.collectIsHoveredAsState()
        val newChatBg by animateColorAsState(
            if (newChatHovered) colors.surfaceContainerHighest else colors.surfaceContainerHigh,
            tween(140), label = "new_chat_bg",
        )
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp)
                .clip(RoundedCornerShape(10.dp)).background(newChatBg)
                .hoverable(newChatInteraction)
                .clickable(interactionSource = newChatInteraction, indication = null) {
                    controller.newConversation()
                    onClose?.invoke()
                }.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(AppIcons.Add, null, Modifier.size(17.dp), tint = colors.onSurface)
            Spacer(Modifier.width(8.dp))
            Text("新对话", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
        }

        // 工作区 + 会话
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 10.dp, top = 18.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("工作区", fontSize = 11.sp, fontWeight = FontWeight.Medium, color = colors.onSurfaceVariant.copy(alpha = 0.85f), modifier = Modifier.weight(1f))
            IconButton(
                onClick = {
                    when (val r = pickDirectoryDialog("选择工作区文件夹")) {
                        is PickDirectoryResult.Picked -> {
                            val ws = controller.createWorkspace(r.path)
                            if (ws != null) controller.notice = "已创建并切换到工作区「${ws.name}」"
                        }
                        is PickDirectoryResult.Failed -> controller.notice = "无法打开目录选择器：${r.message}"
                        PickDirectoryResult.Unsupported -> controller.notice = "当前设备不支持系统目录选择，请在桌面端创建后使用"
                        PickDirectoryResult.Cancelled -> Unit
                    }
                },
                modifier = Modifier.size(28.dp),
            ) {
                Icon(AppIcons.Add, contentDescription = "新建工作区", modifier = Modifier.size(16.dp), tint = colors.onSurfaceVariant)
            }
        }
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            workspaces.forEach { ws ->
                WorkspaceHeader(
                    controller = controller,
                    workspace = ws,
                    active = ws.id == activeWs,
                    onSelect = { controller.selectWorkspace(ws.id) },
                    onRename = { renameWorkspace = ws },
                    onDelete = { deleteWorkspace = ws },
                )
                val convs = controller.conversationsInWorkspace(ws.id)
                if (convs.isEmpty()) {
                    Text(
                        "暂无对话", fontSize = 11.sp, color = colors.onSurfaceVariant.copy(alpha = 0.7f),
                        modifier = Modifier.padding(start = 34.dp, top = 4.dp, bottom = 8.dp),
                    )
                } else {
                    convs.forEach { c ->
                        ConversationRow(
                            controller = controller,
                            conv = c,
                            active = c.id == activeConvId,
                            onOpen = {
                                controller.selectConversation(c.id)
                                onClose?.invoke()
                            },
                            onRename = { renameConv = c },
                            onMove = { moveConv = c },
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
            }

            // 已归档会话
            val archived = controller.archivedConversations()
            if (archived.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                val archivedHeaderInteraction = remember { MutableInteractionSource() }
                val archivedHeaderHovered by archivedHeaderInteraction.collectIsHoveredAsState()
                val archivedHeaderBg by animateColorAsState(
                    if (archivedHeaderHovered) colors.surfaceContainerHigh.copy(alpha = 0.6f) else Color.Transparent,
                    tween(140), label = "archived_header_bg",
                )
                val archiveArrow by animateFloatAsState(
                    if (archivedExpanded) 0f else -90f,
                    spring(dampingRatio = 0.82f, stiffness = 520f), label = "archive_arrow",
                )
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(archivedHeaderBg)
                        .hoverable(archivedHeaderInteraction)
                        .clickable(interactionSource = archivedHeaderInteraction, indication = null) {
                            archivedExpanded = !archivedExpanded
                        }.padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        AppIcons.Expand, null,
                        Modifier.size(15.dp).rotate(archiveArrow),
                        tint = colors.onSurfaceVariant.copy(alpha = 0.8f),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("已归档", fontSize = 11.sp, fontWeight = FontWeight.Medium, color = colors.onSurfaceVariant.copy(alpha = 0.85f), modifier = Modifier.weight(1f))
                    Text("${archived.size}", fontSize = 10.5.sp, color = colors.onSurfaceVariant.copy(alpha = 0.65f))
                }
                if (archivedExpanded) {
                    archived.forEach { c ->
                        ConversationRow(
                            controller = controller,
                            conv = c,
                            active = c.id == activeConvId,
                            onOpen = {
                                controller.selectConversation(c.id)
                                onClose?.invoke()
                            },
                            onRename = { renameConv = c },
                            onMove = { moveConv = c },
                        )
                    }
                }
            }
        }

        // 底部：设置入口 + 网关状态（扁平行，去掉卡片和胶囊）
        Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(1.dp).background(colors.outlineVariant.copy(alpha = 0.7f)))
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val settingsInteraction = remember { MutableInteractionSource() }
            val settingsHovered by settingsInteraction.collectIsHoveredAsState()
            val settingsBg by animateColorAsState(
                if (settingsHovered) colors.surfaceContainerHigh else Color.Transparent,
                tween(140), label = "settings_bg",
            )
            Row(
                Modifier.weight(1f).clip(RoundedCornerShape(8.dp)).background(settingsBg)
                    .hoverable(settingsInteraction)
                    .clickable(interactionSource = settingsInteraction, indication = null) {
                        controller.settingsOpen = true
                        onClose?.invoke()
                    }.padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(AppIcons.Settings, null, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
                Spacer(Modifier.width(9.dp))
                Text("设置", fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
            }
            val statusInteraction = remember { MutableInteractionSource() }
            val statusHovered by statusInteraction.collectIsHoveredAsState()
            val statusBg by animateColorAsState(
                if (statusHovered) colors.surfaceContainerHigh else Color.Transparent,
                tween(140), label = "status_bg",
            )
            Row(
                Modifier.clip(RoundedCornerShape(8.dp)).background(statusBg)
                    .hoverable(statusInteraction)
                    .clickable(interactionSource = statusInteraction, indication = null) {
                        controller.settingsOpen = true
                        controller.settingsTab = "connection"
                        onClose?.invoke()
                    }.padding(horizontal = 9.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    when (controller.gatewayState) {
                        GatewayConnectionState.ONLINE -> "网关在线"
                        GatewayConnectionState.CHECKING -> "连接中"
                        else -> "未连接"
                    },
                    fontSize = 11.sp,
                    color = if (controller.gatewayState == GatewayConnectionState.OFFLINE) colors.error else colors.onSurfaceVariant,
                )
            }
        }
    }

    renameWorkspace?.let { ws ->
        TextInputDialog(
            title = "重命名工作区",
            initial = ws.name,
            placeholder = "工作区名称",
            confirmLabel = "保存",
            onDismiss = { renameWorkspace = null },
            onConfirm = { name ->
                if (controller.renameWorkspace(ws.id, name)) {
                    renameWorkspace = null
                } else {
                    controller.notice = "工作区名称不能为空"
                }
            },
        )
    }
    deleteWorkspace?.let { ws ->
        if (ws.id != "default") {
            ConfirmDialog(
                title = "删除工作区「${ws.name}」？",
                message = "工作区内的会话会移动到默认工作区，本地文件夹不会被删除。",
                confirmLabel = "删除工作区",
                danger = true,
                onDismiss = { deleteWorkspace = null },
                onConfirm = {
                    controller.deleteWorkspace(ws.id)
                    deleteWorkspace = null
                },
            )
        } else {
            deleteWorkspace = null
        }
    }
    moveConv?.let { conv ->
        MoveConversationDialog(controller, conv) { moveConv = null }
    }
    renameConv?.let { c ->
        TextInputDialog(
            title = "重命名对话",
            initial = c.title,
            placeholder = "对话名称",
            confirmLabel = "保存",
            onDismiss = { renameConv = null },
            onConfirm = { name ->
                controller.renameConversation(c.id, name)
                renameConv = null
            },
        )
    }
}

@Composable
private fun GatewayDot(controller: AppController) {
    val colors = MaterialTheme.colorScheme
    val color = when (controller.gatewayState) {
        GatewayConnectionState.ONLINE -> Color(0xFF2FA36B)
        GatewayConnectionState.CHECKING -> colors.onSurfaceVariant
        GatewayConnectionState.OFFLINE -> colors.error
    }
    Row(
        Modifier.clip(RoundedCornerShape(50)).background(colors.surfaceContainerHigh)
            .clickable {
                controller.settingsOpen = true
                controller.settingsTab = "connection"
            }.padding(horizontal = 9.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(5.dp))
        Text(
            when (controller.gatewayState) {
                GatewayConnectionState.ONLINE -> "在线"
                GatewayConnectionState.CHECKING -> "连接中"
                else -> "离线"
            },
            fontSize = 10.sp, color = colors.onSurfaceVariant,
        )
    }
}

@Composable
private fun WorkspaceHeader(
    controller: AppController,
    workspace: WorkspaceConfig,
    active: Boolean,
    onSelect: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var menu by remember(workspace.id) { mutableStateOf(false) }
    val interaction = remember(workspace.id) { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val bg by animateColorAsState(
        when {
            active -> colors.surfaceContainerHigh
            hovered -> colors.surfaceContainerLow
            else -> Color.Transparent
        },
        tween(140), label = "ws_bg",
    )
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
            .background(bg)
            .hoverable(interaction)
            .clickable(interactionSource = interaction, indication = null) { onSelect() }
            .padding(start = 8.dp, end = 2.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (active) {
            Box(Modifier.width(2.dp).height(13.dp).clip(RoundedCornerShape(1.dp)).background(colors.primary))
            Spacer(Modifier.width(6.dp))
        } else {
            Spacer(Modifier.width(8.dp))
        }
        Icon(AppIcons.Folder, null, Modifier.size(14.dp), tint = if (active) colors.onSurface else colors.onSurfaceVariant.copy(alpha = 0.8f))
        Spacer(Modifier.width(7.dp))
        Text(
            workspace.name, fontSize = 12.5.sp, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
            color = if (active) colors.onSurface else colors.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
        )
        Box {
            IconButton(onClick = { menu = true }, modifier = Modifier.size(26.dp)) {
                Icon(AppIcons.More, "工作区菜单", Modifier.size(15.dp), tint = colors.onSurfaceVariant)
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("重命名", fontSize = 13.sp) }, onClick = { menu = false; onRename() })
                if (workspace.id != "default") {
                    DropdownMenuItem(text = { Text("删除工作区", fontSize = 13.sp, color = colors.error) }, onClick = { menu = false; onDelete() })
                }
            }
        }
    }
}

@Composable
private fun ConversationRow(
    controller: AppController,
    conv: Conversation,
    active: Boolean,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onMove: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var menu by remember(conv.id) { mutableStateOf(false) }
    val interaction = remember(conv.id) { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val bg by animateColorAsState(
        when {
            active -> colors.surfaceContainerHighest
            hovered -> colors.surfaceContainerHigh.copy(alpha = 0.6f)
            else -> Color.Transparent
        },
        tween(140), label = "conv_bg",
    )
    Box(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 14.dp).clip(RoundedCornerShape(8.dp))
                .background(bg)
                .hoverable(interaction)
                .clickable(interactionSource = interaction, indication = null) { onOpen() }
                .padding(start = 10.dp, end = 2.dp, top = 7.dp, bottom = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    conv.title, fontSize = 12.5.sp,
                    fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
                    color = if (active) colors.onSurface else colors.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (conv.messages.isNotEmpty()) {
                    Text("${conv.messages.size} 条 · ${relativeTime(conv.updatedAt)}", fontSize = 9.5.sp, color = colors.onSurfaceVariant.copy(alpha = 0.65f))
                }
            }
            IconButton(onClick = { menu = true }, modifier = Modifier.size(26.dp)) {
                Icon(AppIcons.More, "会话菜单", Modifier.size(15.dp), tint = colors.onSurfaceVariant)
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("重命名", fontSize = 13.sp) }, onClick = { menu = false; onRename() })
            if (conv.archived) {
                DropdownMenuItem(text = { Text("取消归档", fontSize = 13.sp) }, onClick = {
                    menu = false
                    controller.archiveConversation(conv.id, archived = false)
                    controller.notice = "已取消归档「${conv.title}」"
                })
            } else {
                DropdownMenuItem(text = { Text("移动到工作区…", fontSize = 13.sp) }, onClick = { menu = false; onMove() })
                DropdownMenuItem(text = { Text("归档对话", fontSize = 13.sp) }, onClick = {
                    menu = false
                    controller.archiveConversation(conv.id, archived = true)
                    controller.notice = "已归档「${conv.title}」"
                })
            }
            DropdownMenuItem(text = { Text("删除会话", fontSize = 13.sp, color = colors.error) }, onClick = {
                menu = false
                controller.deleteConversation(conv.id)
            })
        }
    }
}

@Composable
private fun DesktopTopBar(
    controller: AppController,
    conv: Conversation,
    terminalOpen: Boolean,
    onToggleTerminal: () -> Unit,
    onRename: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(start = 28.dp, end = 18.dp, top = 14.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                conv.title, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, color = colors.onSurface,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.clip(RoundedCornerShape(4.dp)).clickable { onRename() },
            )
            Spacer(Modifier.height(3.dp))
            val wsName = controller.activeWorkspace().name
            if (conv.archived) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("$wsName · 已归档", fontSize = 10.5.sp, color = colors.onSurfaceVariant.copy(alpha = 0.85f))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "取消归档", fontSize = 10.5.sp, color = colors.primary,
                        modifier = Modifier.clickable {
                            controller.archiveConversation(conv.id, archived = false)
                            controller.notice = "已取消归档「${conv.title}」"
                        },
                    )
                }
            } else {
                Text(wsName, fontSize = 10.5.sp, color = colors.onSurfaceVariant.copy(alpha = 0.85f))
            }
        }
        ToolbarAction("终端", active = terminalOpen, onClick = onToggleTerminal)
        Spacer(Modifier.width(4.dp))
        if (controller.generatingConversationId == null && conv.messages.isNotEmpty()) {
            val refreshInteraction = remember { MutableInteractionSource() }
            val refreshHovered by refreshInteraction.collectIsHoveredAsState()
            val refreshBg by animateColorAsState(
                if (refreshHovered) colors.surfaceContainerHigh else Color.Transparent,
                tween(140), label = "refresh_bg",
            )
            Box(
                Modifier.size(32.dp).clip(RoundedCornerShape(8.dp)).background(refreshBg)
                    .hoverable(refreshInteraction)
                    .clickable(interactionSource = refreshInteraction, indication = null) {
                        val lastUser = conv.messages.lastOrNull { it.role == Role.USER }?.content
                        if (lastUser != null) controller.retryLast()
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(AppIcons.Refresh, "重新生成", Modifier.size(16.dp), tint = colors.onSurfaceVariant)
            }
        }
    }
}

/** 顶栏无箭头文字按钮（如终端开关），active 时保持底色。 */
@Composable
private fun ToolbarAction(label: String, active: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val bg by animateColorAsState(
        if (hovered || active) colors.surfaceContainerHigh else Color.Transparent,
        tween(140), label = "toolbar_action_bg",
    )
    Row(
        Modifier.clip(RoundedCornerShape(8.dp)).background(bg)
            .hoverable(interaction)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label, fontSize = 12.5.sp,
            color = if (active) colors.onSurface else colors.onSurfaceVariant,
            fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
        )
    }
}

@Composable
private fun MobileTopBar(controller: AppController, conv: Conversation, onMenu: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    var showPicker by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().padding(start = 4.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onMenu) {
            Icon(AppIcons.Menu, "打开会话列表", tint = colors.onSurface)
        }
        Column(Modifier.weight(1f)) {
            Text(conv.title, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = colors.onSurface,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(controller.activeWorkspace().name, fontSize = 10.sp, color = colors.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Row(
            Modifier.clip(RoundedCornerShape(8.dp))
                .clickable { showPicker = true }.padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                controller.modelLabel(controller.selectedModel),
                fontSize = 11.5.sp, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 116.dp),
            )
            Spacer(Modifier.width(2.dp))
            Icon(AppIcons.Expand, null, Modifier.size(15.dp), tint = colors.onSurfaceVariant.copy(alpha = 0.8f))
        }
    }
    if (showPicker) ModelPickerDialog(controller) { showPicker = false }
}

/** 顶栏工具控件：无边框、无胶囊、无状态圆点；hover 有克制的底色过渡，chevron 随展开旋转。 */
@Composable
private fun ToolbarControl(
    expanded: Boolean,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val bg by animateColorAsState(
        if (hovered || expanded) colors.surfaceContainerHigh else Color.Transparent,
        tween(140), label = "toolbar_bg",
    )
    val chevron by animateFloatAsState(
        if (expanded) 180f else 0f,
        spring(dampingRatio = 0.82f, stiffness = 520f), label = "toolbar_chevron",
    )
    Row(
        Modifier.clip(RoundedCornerShape(8.dp)).background(bg)
            .hoverable(interaction)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        content()
        Spacer(Modifier.width(4.dp))
        Icon(AppIcons.Expand, null, Modifier.size(15.dp).rotate(chevron), tint = colors.onSurfaceVariant.copy(alpha = 0.8f))
    }
}

@Composable
private fun ModelControl(controller: AppController, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    ToolbarControl(expanded = false, onClick = onClick) {
        Text(
            controller.modelLabel(controller.selectedModel),
            fontSize = 12.sp, color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 240.dp),
        )
    }
}

@Composable
private fun AgentControl(controller: AppController) {
    val colors = MaterialTheme.colorScheme
    val settings = controller.config.settings
    val conv = controller.activeConversation()
    val current = controller.agentForConversation(conv)
    val agents = controller.agents()
    var menu by remember { mutableStateOf(false) }
    Box {
        ToolbarControl(expanded = menu, onClick = { menu = true }) {
            if (settings.agentEnabled) {
                Text(current.name, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = colors.onSurface,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 112.dp))
                Spacer(Modifier.width(6.dp))
                Text(settings.agentAccessMode.label, fontSize = 11.sp, color = colors.onSurfaceVariant)
            } else {
                Text("普通对话", fontSize = 12.sp, color = colors.onSurfaceVariant)
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            agents.forEach { agent ->
                DropdownMenuItem(
                    text = {
                        Column(Modifier.widthIn(max = 240.dp)) {
                            Text(
                                agent.name, fontSize = 13.sp,
                                fontWeight = if (agent.id == current.id) FontWeight.SemiBold else FontWeight.Normal,
                            )
                            if (agent.description.isNotBlank()) {
                                Text(agent.description, fontSize = 10.sp, color = colors.onSurfaceVariant,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    },
                    trailingIcon = if (agent.id == current.id) {
                        { Icon(AppIcons.Check, null, Modifier.size(15.dp), tint = colors.primary) }
                    } else null,
                    onClick = {
                        menu = false
                        controller.selectAgentForActiveConversation(agent.id)
                    },
                )
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(colors.outlineVariant.copy(alpha = 0.7f)))
            DropdownMenuItem(
                text = { Text("管理智能体…", fontSize = 12.5.sp, color = colors.primary) },
                onClick = {
                    menu = false
                    controller.settingsOpen = true
                    controller.settingsTab = "agents"
                },
            )
            if (conv.approvedTools.isNotEmpty()) {
                DropdownMenuItem(
                    text = { Text("清除本对话允许的工具（${conv.approvedTools.size}）", fontSize = 12.5.sp) },
                    onClick = {
                        menu = false
                        controller.clearConversationApprovedTools(conv.id)
                    },
                )
            }
            if (settings.alwaysAllowTools.isNotEmpty()) {
                DropdownMenuItem(
                    text = { Text("清除始终允许的工具（${settings.alwaysAllowTools.size}）", fontSize = 12.5.sp) },
                    onClick = {
                        menu = false
                        controller.clearAlwaysAllowedTools()
                    },
                )
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(colors.outlineVariant.copy(alpha = 0.7f)))
            DropdownMenuItem(text = { Text(if (settings.agentEnabled) "切换为普通对话" else "启用 Agent 模式", fontSize = 13.sp) },
                onClick = {
                    menu = false
                    controller.updateSettings(settings.copy(agentEnabled = !settings.agentEnabled))
                })
            AgentAccessMode.entries.forEach { mode ->
                DropdownMenuItem(
                    text = {
                        Column {
                            Text("${mode.label}模式", fontSize = 13.sp, fontWeight = if (settings.agentAccessMode == mode) FontWeight.SemiBold else FontWeight.Normal)
                            Text(mode.description, fontSize = 10.sp, color = colors.onSurfaceVariant)
                        }
                    },
                    onClick = {
                        menu = false
                        controller.updateSettings(settings.copy(agentAccessMode = mode))
                    },
                )
            }
        }
    }
}

@Composable
private fun MessageList(
    controller: AppController,
    conv: Conversation,
    modifier: Modifier = Modifier,
    onSuggestion: (String) -> Unit = {},
) {
    val listState = rememberLazyListState()
    val last = conv.messages.lastOrNull()
    LaunchedEffect(conv.id, conv.messages.size, last?.content?.length, last?.reasoning?.length) {
        if (conv.messages.isNotEmpty()) {
            val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            if (lastVisible >= conv.messages.size - 3) {
                listState.scrollToItem(conv.messages.size - 1)
            }
        }
    }
    if (conv.messages.isEmpty()) {
        EmptyState(modifier, onSuggestion)
    } else {
        LazyColumn(
            state = listState,
            modifier = modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            items(conv.messages, key = { it.id }) { msg ->
                AnimatedMessageItem(controller, conv, msg)
            }
            item { Spacer(Modifier.height(8.dp)) }
        }
    }
}

@Composable
private fun AnimatedMessageItem(controller: AppController, conv: Conversation, msg: ChatMessage) {
    var shown by remember(msg.id) { mutableStateOf(false) }
    LaunchedEffect(msg.id) { shown = true }
    val alpha by animateFloatAsState(if (shown) 1f else 0f, tween(240), label = "msg_alpha")
    val offsetY by animateDpAsState(if (shown) 0.dp else 8.dp, tween(260), label = "msg_y")
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        Box(
            Modifier.widthIn(max = 820.dp).fillMaxWidth()
                .graphicsLayer { this.alpha = alpha }
                .offset(y = offsetY)
        ) {
            MessageItem(controller, conv, msg)
        }
    }
}

private data class SuggestionItem(val index: String, val title: String, val desc: String, val prompt: String)

private val emptySuggestions = listOf(
    SuggestionItem(
        "01", "读懂当前项目", "列出工作区文件结构与关键代码，说明项目怎么运行",
        "先看一下当前工作区的文件结构，说明这个项目是做什么的、怎么运行。",
    ),
    SuggestionItem(
        "02", "直接改代码", "定位相关文件并完成修改，列出改动了哪些地方",
        "读一下和这个需求相关的代码，直接修改，并告诉我改了哪些文件。",
    ),
    SuggestionItem(
        "03", "打开浏览器查资料", "访问网页提取信息，或操作本机应用完成步骤",
        "用浏览器打开相关页面，帮我查清楚并整理结论。",
    ),
)

@Composable
private fun EmptyState(modifier: Modifier = Modifier, onSuggestion: (String) -> Unit = {}) {
    val colors = MaterialTheme.colorScheme
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { shown = true }
    val blockAlpha by animateFloatAsState(if (shown) 1f else 0f, tween(420), label = "empty_alpha")
    val blockOffset by animateDpAsState(if (shown) 0.dp else 14.dp, tween(460), label = "empty_y")
    Box(modifier.fillMaxSize().fillMaxWidth(), contentAlignment = Alignment.Center) {
        Column(
            Modifier.widthIn(max = 680.dp).fillMaxWidth()
                .graphicsLayer { alpha = blockAlpha }
                .offset(y = blockOffset)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 32.dp, vertical = 24.dp),
        ) {
            Text("今天要处理什么？", fontSize = 28.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface, lineHeight = 36.sp)
            Spacer(Modifier.height(10.dp))
            Text(
                "模型走内置网关或第三方 API，文件、命令、浏览器和 MCP 都在本机运行。",
                fontSize = 13.sp, color = colors.onSurfaceVariant, lineHeight = 20.sp,
            )
            Spacer(Modifier.height(28.dp))
            emptySuggestions.forEachIndexed { i, item ->
                val rowAlpha by animateFloatAsState(
                    if (shown) 1f else 0f,
                    tween(380, delayMillis = 140 + i * 70), label = "suggestion_alpha_$i",
                )
                val rowOffset by animateDpAsState(
                    if (shown) 0.dp else 10.dp,
                    tween(400, delayMillis = 140 + i * 70), label = "suggestion_y_$i",
                )
                Box(Modifier.graphicsLayer { alpha = rowAlpha }.offset(y = rowOffset)) {
                    SuggestionRow(item) { onSuggestion(item.prompt) }
                }
                if (i != emptySuggestions.lastIndex) {
                    Box(Modifier.fillMaxWidth().padding(horizontal = 10.dp).height(1.dp).background(colors.outlineVariant.copy(alpha = 0.65f)))
                }
            }
        }
    }
}

@Composable
private fun SuggestionRow(item: SuggestionItem, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val bg by animateColorAsState(
        if (hovered) colors.surfaceContainerLow else Color.Transparent,
        tween(160), label = "suggestion_bg",
    )
    val arrowAlpha by animateFloatAsState(if (hovered) 1f else 0f, tween(160), label = "suggestion_arrow_alpha")
    val arrowShift by animateDpAsState(if (hovered) 0.dp else (-4).dp, tween(180), label = "suggestion_arrow_x")
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(bg)
            .hoverable(interaction)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            item.index, fontSize = 11.sp, fontFamily = FontFamily.Monospace,
            color = colors.onSurfaceVariant.copy(alpha = 0.55f), modifier = Modifier.width(36.dp),
        )
        Column(Modifier.weight(1f)) {
            Text(item.title, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
            Spacer(Modifier.height(3.dp))
            Text(item.desc, fontSize = 12.sp, color = colors.onSurfaceVariant, lineHeight = 18.sp)
        }
        Text(
            "→", fontSize = 15.sp, color = colors.primary,
            modifier = Modifier.padding(start = 10.dp).graphicsLayer { alpha = arrowAlpha }.offset(x = arrowShift),
        )
    }
}

@Composable
private fun MessageItem(controller: AppController, conv: Conversation, msg: ChatMessage) {
    when (msg.role) {
        Role.USER -> Column(
            Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (msg.attachments.isNotEmpty()) {
                val images = msg.attachments.filter { it.kind == "image" }
                val files = msg.attachments.filter { it.kind != "image" }
                if (images.isNotEmpty()) {
                    Row(
                        Modifier.widthIn(max = 560.dp).horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        images.forEach { UserAttachmentImage(it) }
                    }
                }
                files.forEach { UserAttachmentFile(it) }
            }
            if (msg.content.isNotBlank()) {
                Box(
                    Modifier.widthIn(max = 560.dp).clip(RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .padding(horizontal = 15.dp, vertical = 10.dp),
                ) {
                    Text(msg.content, fontSize = 14.5.sp, lineHeight = 22.sp, color = MaterialTheme.colorScheme.onSurface)
                }
            }
        }
        Role.ASSISTANT -> AssistantMessage(controller, conv, msg)
        Role.TOOL -> ToolMessageCard(controller, conv, msg)
        else -> Unit
    }
}

@Composable
private fun UserAttachmentImage(image: ChatAttachment) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(14.dp)
    val bitmap = remember(image.imageBase64) { decodeImageBase64(image.imageBase64) }
    if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = image.name,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(width = 172.dp, height = 126.dp).clip(shape)
                .background(colors.surfaceContainerHigh).border(1.dp, colors.outlineVariant.copy(alpha = 0.7f), shape),
        )
    } else {
        UserAttachmentFile(image)
    }
}

@Composable
private fun UserAttachmentFile(file: ChatAttachment) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    Row(
        Modifier.widthIn(max = 320.dp).clip(shape).background(colors.surfaceContainerHigh)
            .border(1.dp, colors.outlineVariant.copy(alpha = 0.7f), shape)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        Icon(AppIcons.File, contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(18.dp))
        Column(Modifier.weight(1f, fill = false)) {
            Text(file.name, fontSize = 12.5.sp, color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val meta = listOf(formatAttachmentSize(file.size), if (file.kind == "text") "文本文件" else "").filter { it.isNotBlank() }.joinToString(" · ")
            if (meta.isNotBlank()) Text(meta, fontSize = 10.5.sp, color = colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun AssistantMessage(controller: AppController, conv: Conversation, msg: ChatMessage) {
    val colors = MaterialTheme.colorScheme
    val generating = controller.generatingConversationId == conv.id && controller.generatingMessageId == msg.id
    val isLast = conv.messages.lastOrNull()?.id == msg.id
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        BrandLogo(Modifier.padding(top = 2.dp), 28.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (msg.reasoning.isNotBlank()) {
                ReasoningPanel(msg.reasoning, thinking = generating && msg.content.isBlank())
            }
            if (msg.content.isNotBlank()) {
                MarkdownContent(msg.content)
            } else if (generating && msg.error == null) {
                TypingDots()
            }
            if (msg.toolCalls.isNotEmpty()) {
                val answeredIds = conv.messages.filter { it.role == Role.TOOL }.map { it.toolCallId }.toSet()
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    msg.toolCalls.forEach { tc ->
                        val done = tc.id in answeredIds
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                Modifier.width(2.dp).height(12.dp).clip(RoundedCornerShape(1.dp))
                                    .background(if (done) colors.outline else colors.primary.copy(alpha = 0.7f))
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                tc.name, fontSize = 11.sp,
                                color = if (done) colors.onSurfaceVariant else colors.onSurface,
                                fontWeight = if (done) FontWeight.Normal else FontWeight.Medium,
                                fontFamily = FontFamily.Monospace,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                tc.arguments.take(90), fontSize = 10.5.sp,
                                color = colors.onSurfaceVariant.copy(alpha = 0.6f),
                                fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (tc.name != "update_plan") {
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    when {
                                        done -> "已完成"
                                        generating && isLast -> "执行中"
                                        else -> "未执行"
                                    },
                                    fontSize = 10.sp,
                                    color = if (done) colors.onSurfaceVariant.copy(alpha = 0.75f) else colors.primary,
                                )
                            }
                        }
                    }
                }
            }
            if (msg.error != null) {
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                        .background(colors.errorContainer.copy(alpha = 0.55f))
                        .border(1.dp, colors.error.copy(alpha = 0.25f), RoundedCornerShape(14.dp))
                        .padding(horizontal = 13.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(msg.error, fontSize = 12.5.sp, color = colors.onErrorContainer, modifier = Modifier.weight(1f), lineHeight = 18.sp)
                    if (isLast && controller.generatingConversationId == null) {
                        TextButton(onClick = { controller.retryLast() }) {
                            Text("重试", fontSize = 12.sp, color = colors.primary)
                        }
                    }
                }
            }
            if (msg.content.isNotBlank() || msg.usage != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (msg.model.isNotBlank()) {
                        Text(msg.model, fontSize = 10.5.sp, color = colors.onSurfaceVariant.copy(alpha = 0.8f),
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 240.dp))
                        Spacer(Modifier.width(8.dp))
                    }
                    msg.usage?.let { u ->
                        if (u.totalTokens > 0) {
                            Text("${u.totalTokens} tokens", fontSize = 10.5.sp, color = colors.onSurfaceVariant.copy(alpha = 0.75f))
                            Spacer(Modifier.width(8.dp))
                        }
                    }
                    if (msg.content.isNotBlank()) CopyChip(msg.content)
                }
            }
        }
    }
}

@Composable
private fun ToolMessageCard(controller: AppController, conv: Conversation, msg: ChatMessage) {
    val colors = MaterialTheme.colorScheme
    val okColor = if (msg.toolOk) AppColors.Emerald else colors.error
    var expanded by remember(msg.id) { mutableStateOf(false) }
    var showDiffs by remember(msg.id) { mutableStateOf(false) }
    val durationText = when {
        msg.toolDurationMs <= 0L -> ""
        msg.toolDurationMs < 1000L -> "${msg.toolDurationMs}ms"
        else -> "${msg.toolDurationMs / 1000}.${(msg.toolDurationMs % 1000) / 100}s"
    }
    Column(
        Modifier.fillMaxWidth().padding(start = 40.dp).clip(RoundedCornerShape(14.dp))
            .background(colors.surfaceContainerLow).border(1.dp, colors.outlineVariant, RoundedCornerShape(14.dp))
            .padding(horizontal = 13.dp, vertical = 10.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().clickable { expanded = !expanded },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(if (msg.toolOk) AppIcons.Check else AppIcons.Close, null, Modifier.size(14.dp), tint = okColor)
            Spacer(Modifier.width(7.dp))
            Text(
                "${msg.toolName.ifBlank { "工具" }} · ${if (msg.toolOk) "执行成功" else "执行失败"}",
                fontSize = 12.sp, fontWeight = FontWeight.Medium, color = colors.onSurface,
            )
            if (durationText.isNotBlank()) {
                Spacer(Modifier.width(7.dp))
                Text(durationText, fontSize = 10.sp, color = colors.onSurfaceVariant.copy(alpha = 0.75f), fontFamily = FontFamily.Monospace)
            }
            Spacer(Modifier.weight(1f))
            Text(
                if (msg.toolArgs.isNotBlank()) msg.toolArgs.take(60) else "",
                fontSize = 10.sp, color = colors.onSurfaceVariant, fontFamily = FontFamily.Monospace,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 260.dp),
            )
        }
        if (msg.content.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(
                if (expanded) msg.content else msg.content.take(260),
                fontSize = 11.5.sp, lineHeight = 17.sp, color = colors.onSurfaceVariant, fontFamily = FontFamily.Monospace,
                modifier = Modifier.fillMaxWidth().clickable { expanded = !expanded },
            )
            if (msg.content.length > 260) {
                Text(
                    if (expanded) "收起" else "展开全部 (${msg.content.length} 字)",
                    fontSize = 10.5.sp, color = colors.primary,
                    modifier = Modifier.padding(top = 4.dp).clip(RoundedCornerShape(4.dp)).clickable { expanded = !expanded },
                )
            }
        }
        if (msg.fileChanges.isNotEmpty()) {
            Spacer(Modifier.height(9.dp))
            Box(Modifier.fillMaxWidth().height(1.dp).background(colors.outlineVariant.copy(alpha = 0.75f)))
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("改动 ${msg.fileChanges.size} 个文件", fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
                Spacer(Modifier.weight(1f))
                Text(
                    if (showDiffs) "收起 diff" else "查看 diff",
                    fontSize = 10.5.sp, color = colors.primary,
                    modifier = Modifier.clip(RoundedCornerShape(4.dp)).clickable { showDiffs = !showDiffs }.padding(horizontal = 4.dp, vertical = 2.dp),
                )
            }
            Spacer(Modifier.height(4.dp))
            msg.fileChanges.forEach { change ->
                Column(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            change.path, fontSize = 11.5.sp, color = colors.onSurface, fontFamily = FontFamily.Monospace,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        ChangeStats(change)
                        Spacer(Modifier.width(8.dp))
                        if (change.undone) {
                            Text("已撤销", fontSize = 10.5.sp, color = colors.onSurfaceVariant)
                        } else {
                            Text(
                                "撤销",
                                fontSize = 10.5.sp, color = colors.error,
                                modifier = Modifier.clip(RoundedCornerShape(4.dp))
                                    .clickable { controller.rollbackMessageChanges(conv.id, msg.id) }
                                    .padding(horizontal = 5.dp, vertical = 2.dp),
                            )
                        }
                    }
                    AnimatedVisibility(visible = showDiffs, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
                        DiffBlock(change, Modifier.fillMaxWidth().padding(top = 5.dp), maxHeight = 240.dp)
                    }
                }
            }
        }
    }
}

@Composable
private fun DesktopComposer(
    controller: AppController,
    generating: Boolean,
    text: String,
    onTextChange: (String) -> Unit,
    attachments: List<PastedAttachment>,
    onAttachmentsChange: (List<PastedAttachment>) -> Unit,
    onOpenModels: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    fun submit() {
        val t = text.trim()
        if ((t.isNotEmpty() || attachments.isNotEmpty()) && !generating) {
            controller.sendMessage(t, attachments)
            onTextChange("")
            onAttachmentsChange(emptyList())
        }
    }
    Column(
        Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 14.dp, top = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ComposerField(
            controller = controller,
            text = text,
            onTextChange = onTextChange,
            attachments = attachments,
            onAttachmentsChange = onAttachmentsChange,
            generating = generating,
            onSubmit = { submit() },
            desktop = true,
            onOpenModels = onOpenModels,
            modifier = Modifier.widthIn(max = 820.dp).fillMaxWidth(),
        )
        Spacer(Modifier.height(7.dp))
        Text("内容由模型生成，请注意核实", fontSize = 10.sp, color = colors.onSurfaceVariant.copy(alpha = 0.55f))
    }
}

@Composable
private fun MobileComposer(controller: AppController, generating: Boolean) {
    var text by remember { mutableStateOf("") }
    fun submit() {
        val t = text.trim()
        if (t.isNotEmpty() && !generating) {
            controller.sendMessage(t)
            text = ""
        }
    }
    ComposerField(
        controller = controller,
        text = text,
        onTextChange = { text = it },
        generating = generating,
        onSubmit = { submit() },
        desktop = false,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp).navigationBarsPadding(),
    )
}

@Composable
private fun ComposerField(
    controller: AppController,
    text: String,
    onTextChange: (String) -> Unit,
    generating: Boolean,
    onSubmit: () -> Unit,
    desktop: Boolean,
    modifier: Modifier = Modifier,
    attachments: List<PastedAttachment> = emptyList(),
    onAttachmentsChange: (List<PastedAttachment>) -> Unit = {},
    onOpenModels: () -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(16.dp)
    val hasContent = text.isNotBlank() || attachments.isNotEmpty()
    val borderColor by animateColorAsState(
        if (focused) colors.primary.copy(alpha = 0.55f) else colors.outlineVariant,
        tween(180), label = "composer_border",
    )
    val containerColor by animateColorAsState(
        if (focused) colors.surfaceContainer else colors.surfaceContainerLow,
        tween(180), label = "composer_bg",
    )
    val sendInteraction = remember { MutableInteractionSource() }
    val sendHovered by sendInteraction.collectIsHoveredAsState()
    val sendScale by animateFloatAsState(
        if (sendHovered && hasContent && !generating) 1.06f else 1f,
        spring(dampingRatio = 0.7f, stiffness = 600f), label = "send_scale",
    )
    val sendBg by animateColorAsState(
        when {
            generating -> colors.surfaceContainerHighest
            hasContent -> colors.primary
            else -> colors.surfaceContainerHigh
        },
        tween(160), label = "send_bg",
    )
    Column(
        modifier.clip(shape).background(containerColor).border(1.dp, borderColor, shape)
            .padding(start = 16.dp, end = 10.dp, top = 12.dp, bottom = 8.dp),
    ) {
        if (attachments.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                attachments.forEachIndexed { index, item ->
                    PendingAttachmentChip(item) {
                        onAttachmentsChange(attachments.filterIndexed { i, _ -> i != index })
                    }
                }
            }
        }
        BasicTextField(
            value = text,
            onValueChange = onTextChange,
            modifier = Modifier.fillMaxWidth().heightIn(min = 28.dp, max = if (desktop) 180.dp else 120.dp)
                .onFocusChanged { focused = it.isFocused }
                .let { m ->
                    if (desktop) m.onPreviewKeyEvent { e ->
                        if (e.type == KeyEventType.KeyDown && (e.isCtrlPressed || e.isMetaPressed) && e.key == Key.V) {
                            val pasted = readClipboardAttachments()
                            if (pasted.isNotEmpty()) {
                                onAttachmentsChange((attachments + pasted).take(8))
                                true
                            } else false
                        } else if (e.type == KeyEventType.KeyDown && e.key == Key.Enter && !e.isShiftPressed) {
                            onSubmit()
                            true
                        } else false
                    } else m
                },
            textStyle = TextStyle(fontSize = 14.5.sp, lineHeight = 22.sp, color = colors.onSurface),
            cursorBrush = SolidColor(colors.primary),
            decorationBox = { inner ->
                Box {
                    if (text.isEmpty()) {
                        Text(
                            if (attachments.isEmpty()) "给 Abzmdbzb 发送消息…" else "补充说明，或直接发送附件…",
                            fontSize = 14.5.sp, color = colors.onSurfaceVariant.copy(alpha = 0.6f),
                        )
                    }
                    inner()
                }
            },
        )
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (desktop) {
                ModelControl(controller, onOpenModels)
                Spacer(Modifier.width(6.dp))
                Box(Modifier.width(1.dp).height(12.dp).background(colors.outlineVariant))
                Spacer(Modifier.width(2.dp))
                AgentControl(controller)
                Spacer(Modifier.weight(1f))
                Text(
                    "Ctrl+K · Enter 发送",
                    fontSize = 10.sp, color = colors.onSurfaceVariant.copy(alpha = 0.6f),
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.width(10.dp))
            } else {
                Spacer(Modifier.weight(1f))
            }
            Box(
                Modifier.size(34.dp).clip(CircleShape)
                    .graphicsLayer { scaleX = sendScale; scaleY = sendScale }
                    .background(sendBg)
                    .hoverable(sendInteraction)
                    .clickable(enabled = generating || hasContent) {
                        if (generating) controller.stopGeneration() else onSubmit()
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (generating) AppIcons.Stop else AppIcons.ArrowUp,
                    contentDescription = if (generating) "停止生成" else "发送",
                    modifier = Modifier.size(17.dp),
                    tint = if (generating) colors.onSurface else if (hasContent) colors.onPrimary else colors.onSurfaceVariant.copy(alpha = 0.6f),
                )
            }
        }
    }
}

@Composable
private fun PendingAttachmentChip(item: PastedAttachment, onRemove: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(10.dp)
    if (item.kind == "image") {
        Box(Modifier.size(58.dp).clip(shape).background(colors.surfaceContainerHigh).border(1.dp, colors.outlineVariant, shape)) {
            val bitmap = remember(item.imageBase64) { decodeImageBase64(item.imageBase64) }
            if (bitmap != null) {
                Image(
                    bitmap = bitmap, contentDescription = item.name,
                    contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(AppIcons.File, contentDescription = item.name, tint = colors.onSurfaceVariant, modifier = Modifier.size(20.dp).align(Alignment.Center))
            }
            Box(
                Modifier.align(Alignment.TopEnd).padding(3.dp).size(16.dp).clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.58f)).clickable(onClick = onRemove),
                contentAlignment = Alignment.Center,
            ) {
                Text("×", fontSize = 12.sp, color = Color.White, lineHeight = 12.sp)
            }
        }
    } else {
        Row(
            Modifier.height(44.dp).widthIn(max = 210.dp).clip(shape)
                .background(colors.surfaceContainerHigh).border(1.dp, colors.outlineVariant, shape)
                .padding(start = 10.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Icon(AppIcons.File, contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(16.dp))
            Column(Modifier.weight(1f, fill = false)) {
                Text(item.name, fontSize = 12.sp, color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val sizeText = formatAttachmentSize(item.size)
                if (sizeText.isNotBlank()) Text(sizeText, fontSize = 10.sp, color = colors.onSurfaceVariant)
            }
            Box(Modifier.size(22.dp).clip(CircleShape).clickable(onClick = onRemove), contentAlignment = Alignment.Center) {
                Text("×", fontSize = 14.sp, color = colors.onSurfaceVariant, lineHeight = 14.sp)
            }
        }
    }
}

@Composable
private fun ModelPickerDialog(controller: AppController, onDismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    var keyword by remember { mutableStateOf("") }
    val options = controller.availableModelOptions()
    val filtered = options.filter {
        keyword.isBlank() || it.name.contains(keyword, true) || it.provider.contains(keyword, true) || it.group.contains(keyword, true)
    }
    val grouped = filtered.groupBy { it.group }
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier.widthIn(max = 440.dp).fillMaxWidth().clip(RoundedCornerShape(22.dp))
                .background(colors.surface).border(1.dp, colors.outlineVariant, RoundedCornerShape(22.dp)).padding(18.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("选择模型", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = colors.onSurface)
                    Text("内置网关与第三方 API", fontSize = 11.sp, color = colors.onSurfaceVariant)
                }
                TextButton(onClick = { controller.refreshGateway() }) {
                    Text(if (controller.gatewayRefreshing) "刷新中…" else "刷新", fontSize = 12.sp, color = colors.onSurfaceVariant)
                }
                TextButton(onClick = {
                    onDismiss()
                    controller.settingsOpen = true
                    controller.settingsTab = "models"
                }) {
                    Text("管理模型", fontSize = 12.sp, color = colors.primary)
                }
            }
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = keyword, onValueChange = { keyword = it }, modifier = Modifier.fillMaxWidth(),
                singleLine = true, placeholder = { Text("搜索模型或服务", fontSize = 12.sp) },
                shape = RoundedCornerShape(12.dp),
            )
            Spacer(Modifier.height(10.dp))
            if (filtered.isEmpty()) {
                Column(
                    Modifier.fillMaxWidth().padding(vertical = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        when {
                            keyword.isNotBlank() -> "没有匹配的模型"
                            options.isEmpty() && controller.gatewayState == GatewayConnectionState.ONLINE ->
                                "暂无可用模型：请在服务端配置渠道，或添加第三方 API"
                            options.isEmpty() && controller.gatewayState == GatewayConnectionState.CHECKING -> "正在连接网关…"
                            options.isEmpty() -> "暂无可用模型：请连接网关，或添加第三方 API"
                            else -> "没有匹配的模型"
                        },
                        fontSize = 12.sp, color = colors.onSurfaceVariant, textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(8.dp))
                    TextButton(onClick = {
                        onDismiss()
                        controller.settingsOpen = true
                        controller.settingsTab = "models"
                    }) { Text("打开模型设置", fontSize = 12.sp, color = colors.primary) }
                }
            } else {
                LazyColumn(Modifier.heightIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    grouped.forEach { (group, list) ->
                        item(key = "group:$group") {
                            Text(
                                group,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.onSurfaceVariant,
                                modifier = Modifier.padding(start = 4.dp, top = 6.dp, bottom = 2.dp),
                            )
                        }
                        items(list, key = { it.key }) { m ->
                            val selected = controller.selectedModel == m.key
                            Row(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                    .background(if (selected) colors.primaryContainer.copy(alpha = 0.65f) else colors.surfaceContainerLow)
                                    .clickable {
                                        controller.chooseModel(m.key)
                                        onDismiss()
                                    }.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        m.name, fontSize = 12.5.sp,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                        color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        if (m.isDirect) "直连 API · ${m.provider}" else m.provider,
                                        fontSize = 10.5.sp, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (selected) Icon(AppIcons.Check, null, Modifier.size(17.dp), tint = colors.primary)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MoveConversationDialog(controller: AppController, conv: Conversation, onDismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier.widthIn(max = 380.dp).fillMaxWidth().clip(RoundedCornerShape(22.dp))
                .background(colors.surface).border(1.dp, colors.outlineVariant, RoundedCornerShape(22.dp)).padding(18.dp),
        ) {
            Text("移动到工作区", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = colors.onSurface)
            Spacer(Modifier.height(4.dp))
            Text("选择「${conv.title}」的目标工作区", fontSize = 11.5.sp, color = colors.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(12.dp))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                controller.workspaces().forEach { ws ->
                    val current = controller.workspaceFor(conv).id == ws.id
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                            .background(if (current) colors.primaryContainer.copy(alpha = 0.6f) else colors.surfaceContainerLow)
                            .clickable(enabled = !current) {
                                if (controller.moveConversationToWorkspace(conv.id, ws.id)) onDismiss()
                            }.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(AppIcons.Folder, null, Modifier.size(16.dp), tint = if (current) colors.primary else colors.onSurfaceVariant)
                        Spacer(Modifier.width(9.dp))
                        Text(ws.name, fontSize = 13.sp, color = colors.onSurface, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (current) Text("当前", fontSize = 10.5.sp, color = colors.primary)
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onDismiss) { Text("取消", color = colors.onSurfaceVariant) }
            }
        }
    }
}

@Composable
private fun TextInputDialog(
    title: String,
    initial: String,
    placeholder: String,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var value by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, fontSize = 17.sp, fontWeight = FontWeight.Bold) },
        text = {
            OutlinedTextField(
                value = value, onValueChange = { value = it }, singleLine = true,
                placeholder = { Text(placeholder, fontSize = 13.sp) }, shape = RoundedCornerShape(12.dp),
            )
        },
        confirmButton = { TextButton(onClick = { onConfirm(value) }) { Text(confirmLabel) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun ConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String,
    danger: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, fontSize = 17.sp, fontWeight = FontWeight.Bold) },
        text = { Text(message, fontSize = 13.sp, lineHeight = 20.sp) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(confirmLabel, color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun ToolApprovalDialog(approval: PendingToolApproval, onDecision: (ApprovalDecision) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Dialog(onDismissRequest = { onDecision(ApprovalDecision.REJECT) }) {
        Column(
            Modifier.widthIn(max = 560.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp))
                .background(colors.surface).border(1.dp, colors.outlineVariant, RoundedCornerShape(20.dp))
                .padding(20.dp),
        ) {
            Text("允许执行工具调用？", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = colors.onSurface)
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("工具", fontSize = 11.5.sp, color = colors.onSurfaceVariant)
                Spacer(Modifier.width(8.dp))
                Text(approval.toolName, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface, fontFamily = FontFamily.Monospace)
            }
            if (approval.description.isNotBlank()) {
                Spacer(Modifier.height(5.dp))
                Text(approval.description, fontSize = 12.sp, lineHeight = 18.sp, color = colors.onSurfaceVariant)
            }
            Spacer(Modifier.height(11.dp))
            val preview = approval.diffPreview
            if (preview != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(preview.path, fontSize = 12.sp, color = colors.onSurface, fontFamily = FontFamily.Monospace,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(8.dp))
                    ChangeStats(preview)
                }
                Spacer(Modifier.height(6.dp))
                DiffBlock(preview, Modifier.fillMaxWidth(), maxHeight = 240.dp)
            } else {
                Column(
                    Modifier.fillMaxWidth().heightIn(max = 170.dp).clip(RoundedCornerShape(10.dp))
                        .background(colors.surfaceContainerHigh).verticalScroll(rememberScrollState())
                        .padding(10.dp),
                ) {
                    Text(
                        approval.args, fontSize = 11.5.sp, fontFamily = FontFamily.Monospace, lineHeight = 17.sp,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                "选择「本对话允许」或「始终允许」后，后续该工具不再弹窗，可在智能体菜单中清除授权。",
                fontSize = 11.sp, lineHeight = 16.sp, color = colors.onSurfaceVariant.copy(alpha = 0.85f),
            )
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = { onDecision(ApprovalDecision.REJECT) }) {
                    Text("拒绝", fontSize = 12.5.sp, color = colors.error)
                }
                TextButton(onClick = { onDecision(ApprovalDecision.ALLOW_ONCE) }) {
                    Text("本次允许", fontSize = 12.5.sp, color = colors.onSurfaceVariant)
                }
                TextButton(onClick = { onDecision(ApprovalDecision.ALLOW_CONVERSATION) }) {
                    Text("本对话允许", fontSize = 12.5.sp, color = colors.primary)
                }
                TextButton(onClick = { onDecision(ApprovalDecision.ALLOW_ALWAYS) }) {
                    Text("始终允许", fontSize = 12.5.sp, color = colors.primary, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}

fun relativeTime(ms: Long): String {
    val diff = (com.abzmdbzb.chat.core.store.nowMillis() - ms).coerceAtLeast(0)
    val min = diff / 60_000
    val hour = diff / 3_600_000
    val day = diff / 86_400_000
    return when {
        min < 1 -> "刚刚"
        min < 60 -> "${min} 分钟前"
        hour < 24 -> "${hour} 小时前"
        day < 30 -> "${day} 天前"
        else -> "${day / 30} 个月前"
    }
}