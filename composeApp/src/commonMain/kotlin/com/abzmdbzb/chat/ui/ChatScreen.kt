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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.abzmdbzb.chat.AppController
import com.abzmdbzb.chat.ActiveToolRun
import com.abzmdbzb.chat.GatewayConnectionState
import com.abzmdbzb.chat.PendingToolApproval
import com.abzmdbzb.chat.core.model.AgentAccessMode
import com.abzmdbzb.chat.core.model.ModelMetaFormat
import com.abzmdbzb.chat.core.model.WorkspaceConfig
import com.abzmdbzb.chat.core.model.generationFor
import com.abzmdbzb.chat.core.store.isDesktopPlatform
import com.abzmdbzb.chat.model.ApprovalDecision
import com.abzmdbzb.chat.model.ChatAttachment
import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.Conversation
import com.abzmdbzb.chat.model.FileChange
import com.abzmdbzb.chat.model.Role
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.Spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.input.ImeAction
import com.abzmdbzb.chat.ui.theme.appDisplayFont
import com.abzmdbzb.chat.ui.theme.appMonoFont
import com.abzmdbzb.chat.ui.theme.appSansFont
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
    if (controller.searchOpen) {
        SemanticSearchDialog(controller) { controller.searchOpen = false }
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
                    Key.F -> {
                        controller.searchOpen = true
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
        Box(Modifier.width(256.dp).fillMaxHeight().background(colors.surfaceContainerLowest)) {
            SidebarContent(controller, onOpenPalette = { paletteOpen = true })
        }
        Box(Modifier.width(1.dp).fillMaxHeight().background(colors.outlineVariant.copy(alpha = 0.85f)))
        Column(Modifier.weight(1f).fillMaxHeight().background(colors.background)) {
            DesktopTopBar(
                controller, conv, terminalOpen,
                onToggleTerminal = { terminalOpen = !terminalOpen },
                onRename = { renaming = true },
                onOpenPalette = { paletteOpen = true },
            )
            NoticeBar(controller.notice) { controller.notice = null }
            UpdateBanner(controller)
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
            QueuedMessagesPanel(controller, conv.id)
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
            UpdateBanner(controller)
            MessageList(controller, conv, Modifier.weight(1f))
            if (controller.activeTools.isNotEmpty()) {
                ActiveToolBar(controller.activeTools)
            }
            if (conv.plan.isNotEmpty()) {
                PlanPanel(conv.plan, Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp))
            }
            QueuedMessagesPanel(controller, conv.id)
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
                .background(colors.surfaceContainerLow)
                .border(1.dp, colors.outlineVariant, RoundedCornerShape(10.dp))
                .padding(start = 14.dp, end = 8.dp, top = 5.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(notice.orEmpty(), fontSize = 12.sp, color = colors.onSurface, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
            StudioIconButton(AppIcons.Close, "关闭提示", onClick = onDismiss, size = 26.dp)
        }
    }
}

/** 生成中排队等待发送的消息：可单条移除或清空，当前轮结束后自动继续发送。 */
@Composable
private fun QueuedMessagesPanel(controller: AppController, conversationId: String) {
    val colors = MaterialTheme.colorScheme
    val items = controller.queuedMessagesFor(conversationId)
    val desktop = isDesktopPlatform
    AnimatedVisibility(
        visible = items.isNotEmpty(),
        enter = fadeIn(tween(160)) + expandVertically(tween(200)),
        exit = fadeOut(tween(120)) + shrinkVertically(tween(160)),
    ) {
        Box(
            Modifier.fillMaxWidth().padding(horizontal = if (desktop) 24.dp else 12.dp, vertical = 4.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                Modifier.widthIn(max = 820.dp).fillMaxWidth().clip(RoundedCornerShape(10.dp))
                    .background(colors.surfaceContainerLow)
                    .border(1.dp, colors.outlineVariant.copy(alpha = 0.8f), RoundedCornerShape(10.dp))
                    .padding(start = 12.dp, end = 4.dp, top = 7.dp, bottom = 7.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(AppIcons.Clock, null, tint = colors.primary, modifier = Modifier.size(13.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("排队中 ${items.size} 条", fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
                    Spacer(Modifier.weight(1f))
                    Text(
                        "清空",
                        fontSize = 11.sp, color = colors.onSurfaceVariant,
                        modifier = Modifier.clip(RoundedCornerShape(5.dp))
                            .clickable { controller.clearQueuedMessages(conversationId) }
                            .padding(horizontal = 7.dp, vertical = 4.dp),
                    )
                }
                items.take(3).forEachIndexed { index, item ->
                    Row(
                        Modifier.fillMaxWidth().padding(top = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "${index + 1}",
                            fontSize = 10.sp, color = colors.onSurfaceVariant, fontFamily = appMonoFont(),
                            modifier = Modifier.width(16.dp),
                        )
                        val preview = item.text.replace('\n', ' ').trim()
                            .ifBlank { item.attachments.joinToString("、") { it.name }.ifBlank { "附件" } }
                        Text(
                            preview,
                            fontSize = 12.sp, color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (item.attachments.isNotEmpty()) {
                            Text(
                                "${item.attachments.size} 个附件",
                                fontSize = 10.sp, color = colors.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 6.dp),
                            )
                        }
                        StudioIconButton(
                            AppIcons.Close,
                            "移除排队消息",
                            onClick = { controller.removeQueuedMessage(item.id) },
                            size = 22.dp,
                        )
                    }
                }
                if (items.size > 3) {
                    Text(
                        "… 另有 ${items.size - 3} 条排队消息",
                        fontSize = 10.5.sp, color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(start = 16.dp, top = 3.dp),
                    )
                }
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
private fun SidebarContent(
    controller: AppController,
    onClose: (() -> Unit)? = null,
    onOpenPalette: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val workspaces = controller.workspaces()
    val activeWs = controller.activeWorkspaceId()
    val desktopUi = isDesktopPlatform
    var renameWorkspace by remember { mutableStateOf<WorkspaceConfig?>(null) }
    var deleteWorkspace by remember { mutableStateOf<WorkspaceConfig?>(null) }
    var moveConv by remember { mutableStateOf<Conversation?>(null) }
    var renameConv by remember { mutableStateOf<Conversation?>(null) }
    var archivedExpanded by remember { mutableStateOf(false) }
    var themeMenu by remember { mutableStateOf(false) }
    val activeConvId = controller.store.activeId
    val touchMode = onClose != null

    Column(
        Modifier.fillMaxHeight()
            .then(if (touchMode) Modifier.statusBarsPadding().navigationBarsPadding() else Modifier)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 18.dp, end = 12.dp, top = 16.dp, bottom = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BrandLogo(Modifier, 28.dp)
            Spacer(Modifier.width(10.dp))
            Text("Abzmdbzb", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface, letterSpacing = (-0.2).sp, modifier = Modifier.weight(1f))
            StudioIconButton(
                icon = AppIcons.Search,
                contentDescription = "搜索历史对话",
                onClick = {
                    controller.searchOpen = true
                    onClose?.invoke()
                },
                size = 30.dp,
            )
            if (onOpenPalette != null) {
                StudioIconButton(AppIcons.Command, "命令面板 Ctrl K", onClick = onOpenPalette, size = 30.dp)
            }
        }

        // 主按钮：品牌蓝 + 快捷键键帽
        val newChatInteraction = remember { MutableInteractionSource() }
        val newChatPressed by newChatInteraction.collectIsPressedAsState()
        val newChatHovered by newChatInteraction.collectIsHoveredAsState()
        val newChatScale by animateFloatAsState(if (newChatPressed) 0.975f else 1f, spring(stiffness = 650f, dampingRatio = 0.82f), label = "newChatScale")
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp)
                .graphicsLayer { scaleX = newChatScale; scaleY = newChatScale }
                .clip(RoundedCornerShape(10.dp))
                .background(if (newChatHovered) AppColors.AccentHover else AppColors.Accent)
                .hoverable(newChatInteraction)
                .clickable(interactionSource = newChatInteraction, indication = null) {
                    controller.newConversation()
                    onClose?.invoke()
                }.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(AppIcons.Add, null, Modifier.size(16.dp), tint = Color.White)
            Spacer(Modifier.width(8.dp))
            Text("新对话", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = Color.White, modifier = Modifier.weight(1f))
            if (!touchMode) Kbd("Ctrl N", translucent = true)
        }

        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 18.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                if (desktopUi) "工作区" else "对话",
                fontSize = 11.sp, fontWeight = FontWeight.Medium,
                color = colors.onSurfaceVariant.copy(alpha = 0.85f), modifier = Modifier.weight(1f),
            )
            if (desktopUi) {
                StudioIconButton(
                    icon = AppIcons.Add,
                    contentDescription = "新建工作区",
                    size = 26.dp,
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
                )
            }
        }
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 10.dp),
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            if (desktopUi) {
                workspaces.forEach { ws ->
                    WorkspaceHeader(
                        controller = controller,
                        workspace = ws,
                        active = ws.id == activeWs,
                        onSelect = { controller.selectWorkspace(ws.id) },
                        onRename = { renameWorkspace = ws },
                        onDelete = { deleteWorkspace = ws },
                        hoverActions = !touchMode,
                    )
                    val convs = controller.conversationsInWorkspace(ws.id)
                    if (convs.isEmpty()) {
                        Text(
                            "暂无对话", fontSize = 11.sp, color = colors.onSurfaceVariant.copy(alpha = 0.55f),
                            modifier = Modifier.padding(start = 32.dp, top = 4.dp, bottom = 8.dp),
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
                                hoverActions = !touchMode,
                            )
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                }
            } else {
                val convs = controller.allConversations()
                if (convs.isEmpty()) {
                    Text(
                        "暂无对话", fontSize = 11.sp, color = colors.onSurfaceVariant.copy(alpha = 0.55f),
                        modifier = Modifier.padding(start = 12.dp, top = 6.dp, bottom = 8.dp),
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
                            onMove = {},
                            allowMove = false,
                            hoverActions = !touchMode,
                        )
                    }
                }
            }

            val archived = controller.archivedConversations()
            if (archived.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                val archiveArrow by animateFloatAsState(
                    if (archivedExpanded) 0f else -90f,
                    spring(dampingRatio = 0.82f, stiffness = 520f), label = "archive_arrow",
                )
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                            archivedExpanded = !archivedExpanded
                        }.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(AppIcons.Expand, null, Modifier.size(14.dp).rotate(archiveArrow), tint = colors.onSurfaceVariant)
                    Spacer(Modifier.width(8.dp))
                    Text("已归档", fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = colors.onSurfaceVariant, modifier = Modifier.weight(1f))
                    Text("${archived.size}", fontSize = 11.sp, color = colors.onSurfaceVariant.copy(alpha = 0.7f), fontFamily = appMonoFont())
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
                            allowMove = desktopUi,
                            hoverActions = !touchMode,
                        )
                    }
                }
            }
        }

        StudioDivider()
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier.weight(1f).clip(RoundedCornerShape(8.dp))
                    .clickable {
                        controller.settingsOpen = true
                        onClose?.invoke()
                    }.padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(AppIcons.Settings, null, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
                Spacer(Modifier.width(9.dp))
                Text("设置", fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
            }
            Box {
                StudioIconButton(
                    icon = when {
                        controller.config.settings.themeMode.equals("light", true) -> AppIcons.Sun
                        controller.config.settings.themeMode.equals("dark", true) -> AppIcons.Moon
                        else -> AppIcons.Auto
                    },
                    contentDescription = "切换主题",
                    onClick = { themeMenu = true },
                    size = 30.dp,
                )
                ThemeModeMenu(expanded = themeMenu, onDismiss = { themeMenu = false }, controller = controller)
            }
            val statusColor = when (controller.gatewayState) {
                GatewayConnectionState.ONLINE -> AppColors.Emerald
                GatewayConnectionState.CHECKING -> AppColors.Amber
                GatewayConnectionState.OFFLINE -> AppColors.Rose
            }
            StudioIconButton(
                icon = AppIcons.Bolt,
                contentDescription = "网关状态：点击查看连接设置",
                onClick = {
                    controller.settingsOpen = true
                    controller.settingsTab = "connection"
                    onClose?.invoke()
                },
                size = 30.dp,
                tint = statusColor,
            )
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
    hoverActions: Boolean = true,
) {
    val colors = MaterialTheme.colorScheme
    var menu by remember(workspace.id) { mutableStateOf(false) }
    val interaction = remember(workspace.id) { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val bg by animateColorAsState(
        when {
            active -> studioElevatedHover()
            hovered -> colors.surfaceContainerLow
            else -> Color.Transparent
        },
        tween(150), label = "ws_bg",
    )
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
            .background(bg)
            .hoverable(interaction)
            .clickable(interactionSource = interaction, indication = null) { onSelect() }
            .padding(start = 9.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(AppIcons.Folder, null, Modifier.size(15.dp), tint = if (active) colors.primary else colors.onSurfaceVariant)
        Spacer(Modifier.width(8.dp))
        Text(
            workspace.name, fontSize = 12.5.sp, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
            color = if (active) colors.onSurface else colors.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
        )
        Box {
            Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                if (hovered || menu || !hoverActions) {
                    Icon(
                        AppIcons.More, "工作区菜单", Modifier.size(14.dp).clip(RoundedCornerShape(4.dp))
                            .clickable { menu = true },
                        tint = colors.onSurfaceVariant,
                    )
                }
            }
            DropdownMenu(
                expanded = menu, onDismissRequest = { menu = false },
                shape = RoundedCornerShape(11.dp), containerColor = studioDialogSurface(),
            ) {
                DropdownMenuItem(text = { Text("重命名工作区", fontSize = 12.5.sp) }, leadingIcon = { Icon(AppIcons.Edit, null, Modifier.size(14.dp)) }, onClick = { menu = false; onRename() })
                if (workspace.id != "default") {
                    DropdownMenuItem(text = { Text("删除工作区", fontSize = 12.5.sp, color = colors.error) }, leadingIcon = { Icon(AppIcons.Delete, null, Modifier.size(14.dp), tint = colors.error) }, onClick = { menu = false; onDelete() })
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
    allowMove: Boolean = true,
    hoverActions: Boolean = true,
) {
    val colors = MaterialTheme.colorScheme
    var menu by remember(conv.id) { mutableStateOf(false) }
    val interaction = remember(conv.id) { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val bg by animateColorAsState(
        when {
            active -> colors.primaryContainer.copy(alpha = 0.52f)
            hovered -> studioElevatedHover().copy(alpha = 0.7f)
            else -> Color.Transparent
        },
        tween(150), label = "conv_bg",
    )
    Box(Modifier.fillMaxWidth().padding(start = 12.dp)) {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                .background(bg)
                .hoverable(interaction)
                .clickable(interactionSource = interaction, indication = null) { onOpen() }
                .padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                conv.title, fontSize = 12.5.sp,
                fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
                color = if (active) colors.onSurface else colors.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Box(Modifier.size(22.dp), contentAlignment = Alignment.Center) {
                if (hovered || menu || !hoverActions) {
                    Icon(
                        AppIcons.More, "会话菜单", Modifier.size(14.dp).clip(RoundedCornerShape(4.dp))
                            .clickable { menu = true },
                        tint = colors.onSurfaceVariant,
                    )
                } else if (active) {
                    Box(Modifier.size(5.dp).clip(CircleShape).background(colors.primary))
                }
            }
        }
        DropdownMenu(
            expanded = menu, onDismissRequest = { menu = false },
            shape = RoundedCornerShape(11.dp), containerColor = studioDialogSurface(),
        ) {
            DropdownMenuItem(text = { Text("重命名", fontSize = 12.5.sp) }, leadingIcon = { Icon(AppIcons.Edit, null, Modifier.size(14.dp)) }, onClick = { menu = false; onRename() })
            if (conv.archived) {
                DropdownMenuItem(text = { Text("取消归档", fontSize = 12.5.sp) }, onClick = {
                    menu = false
                    controller.archiveConversation(conv.id, archived = false)
                    controller.notice = "已取消归档「${conv.title}」"
                })
            } else {
                if (allowMove) {
                    DropdownMenuItem(text = { Text("移动到工作区…", fontSize = 12.5.sp) }, leadingIcon = { Icon(AppIcons.Folder, null, Modifier.size(14.dp)) }, onClick = { menu = false; onMove() })
                }
                DropdownMenuItem(text = { Text("归档对话", fontSize = 12.5.sp) }, onClick = {
                    menu = false
                    controller.archiveConversation(conv.id, archived = true)
                    controller.notice = "已归档「${conv.title}」"
                })
            }
            DropdownMenuItem(text = { Text("删除会话", fontSize = 12.5.sp, color = colors.error) }, leadingIcon = { Icon(AppIcons.Delete, null, Modifier.size(14.dp), tint = colors.error) }, onClick = {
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
    onOpenPalette: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var themeMenu by remember { mutableStateOf(false) }
    val wsName = controller.activeWorkspace().name
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().height(58.dp).padding(horizontal = 26.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Icon(AppIcons.Folder, null, Modifier.size(14.dp), tint = colors.onSurfaceVariant.copy(alpha = 0.8f))
                Spacer(Modifier.width(6.dp))
                Text(wsName, fontSize = 12.sp, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("  /  ", fontSize = 12.sp, color = colors.outline)
                Text(
                    conv.title, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = colors.onSurface,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.clip(RoundedCornerShape(5.dp)).clickable { onRename() },
                )
                if (conv.archived) {
                    Spacer(Modifier.width(10.dp))
                    StudioBadge("已归档", color = AppColors.Amber)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "取消归档", fontSize = 11.sp, color = colors.primary,
                        modifier = Modifier.clip(RoundedCornerShape(4.dp)).clickable {
                            controller.archiveConversation(conv.id, archived = false)
                            controller.notice = "已取消归档「${conv.title}」"
                        }.padding(horizontal = 4.dp, vertical = 2.dp),
                    )
                }
            }
            Spacer(Modifier.width(14.dp))
            Row(
                Modifier.clip(RoundedCornerShape(10.dp))
                    .background(colors.surfaceContainerLow)
                    .border(1.dp, colors.outlineVariant, RoundedCornerShape(10.dp))
                    .padding(3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val termBg by animateColorAsState(
                    if (terminalOpen) studioElevatedHover() else Color.Transparent,
                    tween(150), label = "termTabBg",
                )
                Row(
                    Modifier.clip(RoundedCornerShape(8.dp)).background(termBg)
                        .clickable(onClick = onToggleTerminal)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(AppIcons.Terminal, null, Modifier.size(15.dp), tint = if (terminalOpen) colors.primary else colors.onSurfaceVariant)
                    Spacer(Modifier.width(6.dp))
                    Text("终端", fontSize = 12.sp, fontWeight = if (terminalOpen) FontWeight.Medium else FontWeight.Normal, color = if (terminalOpen) colors.onSurface else colors.onSurfaceVariant)
                }
                Box(Modifier.width(1.dp).height(16.dp).background(colors.outlineVariant).padding(horizontal = 4.dp))
                Spacer(Modifier.width(6.dp))
                StudioIconButton(AppIcons.Command, "命令面板 Ctrl K", onClick = onOpenPalette, size = 30.dp)
                Box {
                    StudioIconButton(
                        icon = when {
                            controller.config.settings.themeMode.equals("light", true) -> AppIcons.Sun
                            controller.config.settings.themeMode.equals("dark", true) -> AppIcons.Moon
                            else -> AppIcons.Auto
                        },
                        contentDescription = "主题外观",
                        onClick = { themeMenu = true },
                        size = 30.dp,
                    )
                    ThemeModeMenu(expanded = themeMenu, onDismiss = { themeMenu = false }, controller = controller)
                }
                if (controller.generatingConversationId == null && conv.messages.any { it.role == Role.USER }) {
                    StudioIconButton(AppIcons.Refresh, "重新生成回复", onClick = {
                        if (conv.messages.lastOrNull { it.role == Role.USER } != null) controller.retryLast()
                    }, size = 30.dp)
                }
                StudioIconButton(AppIcons.NewChat, "新建对话 Ctrl N", onClick = { controller.newConversation() }, size = 30.dp)
            }
        }
        StudioDivider()
    }
}

/** 顶栏无箭头文字按钮。 */
@Composable
private fun ToolbarAction(label: String, active: Boolean, onClick: () -> Unit) {
    StudioButton(label, onClick = onClick, compact = true, primary = active)
}

@Composable
private fun MobileTopBar(controller: AppController, conv: Conversation, onMenu: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().height(50.dp).padding(start = 4.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onMenu) {
            Icon(AppIcons.Menu, "打开会话列表", tint = colors.onSurface)
        }
        Text(
            conv.title, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = colors.onSurface,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
        )
        IconButton(onClick = { controller.newConversation() }) {
            Icon(AppIcons.NewChat, "新建对话", tint = colors.onSurfaceVariant)
        }
    }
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
private fun ModelControl(controller: AppController, onClick: () -> Unit, maxWidth: Dp = 240.dp) {
    val colors = MaterialTheme.colorScheme
    ToolbarControl(expanded = false, onClick = onClick) {
        Text(
            controller.modelLabel(controller.selectedModel),
            fontSize = 12.sp, color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = maxWidth),
        )
    }
}

/** 思考程度快捷选择：点开直接切换当前模型支持的真实档位，无需进入设置页。 */
@Composable
private fun GenerationParamControl(controller: AppController) {
    val colors = MaterialTheme.colorScheme
    val modelKey = controller.selectedModel.trim()
    val info = controller.modelInfo(modelKey)
    val isAuto = modelKey == "auto"
    val spec = if (isAuto) null else info?.reasoning
    val gen = controller.config.settings.generationFor(modelKey)
    val options = if (isAuto) emptyList() else ModelMetaFormat.thinkingOptions(spec)
    val label = when {
        isAuto -> "自动"
        spec != null && (!spec.supported || spec.style == "none") -> "不支持"
        spec != null && (spec.style == "always" || (spec.style == "switch" && !spec.canDisable)) -> "常开"
        else -> ModelMetaFormat.thinkingLabel(spec, gen.reasoningEffort)
    }
    val normalizedSelected = when {
        gen.reasoningEffort.isBlank() || gen.reasoningEffort == "auto" -> "auto"
        gen.reasoningEffort == "none" || gen.reasoningEffort == "off" -> "off"
        spec?.style == "switch" -> "high"
        else -> gen.reasoningEffort
    }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val bg by animateColorAsState(if (hovered) colors.surfaceContainerHigh else Color.Transparent, tween(140), label = "param_bg")
    var menu by remember(modelKey) { mutableStateOf(false) }
    val openSettings = {
        controller.settingsTab = if (isAuto) "autoroute" else "general"
        controller.settingsOpen = true
    }
    Box {
        Row(
            Modifier.clip(RoundedCornerShape(8.dp)).background(bg).hoverable(interaction)
                .clickable(interactionSource = interaction, indication = null) {
                    if (options.isNotEmpty()) menu = true else openSettings()
                }
                .padding(horizontal = 8.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(AppIcons.Tune, null, Modifier.size(14.dp), tint = colors.onSurfaceVariant)
            Spacer(Modifier.width(4.dp))
            Text("思考 $label", fontSize = 12.sp, color = colors.onSurfaceVariant, maxLines = 1)
        }
        if (options.isNotEmpty()) {
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                Text(
                    "思考程度",
                    fontSize = 11.sp, color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                )
                options.forEach { (value, optLabel) ->
                    val selected = normalizedSelected == value
                    DropdownMenuItem(
                        text = {
                            Text(
                                optLabel, fontSize = 13.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (selected) colors.primary else colors.onSurface,
                            )
                        },
                        trailingIcon = if (selected) {
                            { Icon(AppIcons.Check, null, Modifier.size(15.dp), tint = colors.primary) }
                        } else null,
                        onClick = {
                            menu = false
                            controller.updateCurrentModelGeneration { it.copy(reasoningEffort = value) }
                        },
                    )
                }
                Box(Modifier.fillMaxWidth().height(1.dp).background(colors.outlineVariant.copy(alpha = 0.7f)))
                DropdownMenuItem(
                    text = { Text("更多参数…", fontSize = 12.5.sp, color = colors.primary) },
                    onClick = {
                        menu = false
                        openSettings()
                    },
                )
            }
        }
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
        EmptyState(modifier, onSuggestion, controller.activeWorkspace().name)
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

private val mobileSuggestions = listOf(
    SuggestionItem(
        "01", "搜索最新资讯", "联网搜索并整理成清晰要点",
        "搜索一下今天的科技新闻，整理成三条要点",
    ),
    SuggestionItem(
        "02", "帮我写点什么", "文案、邮件、总结都可以",
        "帮我写一段简洁的新品发布文案",
    ),
    SuggestionItem(
        "03", "解释一个概念", "用通俗的话讲清楚",
        "用通俗的话解释一下什么是大语言模型",
    ),
)

@Composable
private fun EmptyState(
    modifier: Modifier = Modifier,
    onSuggestion: (String) -> Unit = {},
    workspaceName: String = "",
) {
    val colors = MaterialTheme.colorScheme
    val mobile = !isDesktopPlatform
    val suggestions = if (mobile) mobileSuggestions else emptySuggestions
    val wsName = workspaceName.ifBlank { "默认工作区" }
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { shown = true }
    val blockAlpha by animateFloatAsState(if (shown) 1f else 0f, tween(460), label = "empty_alpha")
    val blockOffset by animateDpAsState(if (shown) 0.dp else 16.dp, tween(520), label = "empty_y")
    Box(modifier.fillMaxSize().fillMaxWidth(), contentAlignment = Alignment.Center) {
        Column(
            Modifier.widthIn(max = 660.dp).fillMaxWidth()
                .graphicsLayer { alpha = blockAlpha }
                .offset(y = blockOffset)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 36.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            HeroEmblem()
            Spacer(Modifier.height(24.dp))
            Text(
                if (mobile) "今天想聊点什么？" else "今天要处理什么？",
                fontSize = if (mobile) 28.sp else 32.sp,
                fontWeight = FontWeight.Medium,
                fontFamily = appDisplayFont(),
                color = colors.onSurface,
                letterSpacing = (-0.4).sp,
                lineHeight = if (mobile) 36.sp else 42.sp,
            )
            Spacer(Modifier.height(10.dp))
            Text(
                if (mobile) "提问、写作、翻译、查资料，直接说就好。" else "直接读写当前工作区文件、运行命令，或调用浏览器与电脑工具。",
                fontSize = 13.sp, color = colors.onSurfaceVariant, lineHeight = 21.sp, textAlign = TextAlign.Center,
            )
            if (!mobile) {
                Spacer(Modifier.height(10.dp))
                Box(
                    Modifier.clip(RoundedCornerShape(6.dp)).background(colors.surfaceContainerLow)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(
                        "工作区 $wsName",
                        fontSize = 11.sp, color = colors.onSurfaceVariant, fontFamily = appMonoFont(),
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.height(if (mobile) 20.dp else 30.dp))
            Column(
                Modifier.widthIn(max = 580.dp).fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(colors.surfaceContainerLow.copy(alpha = 0.55f))
                    .border(1.dp, colors.outlineVariant.copy(alpha = 0.8f), RoundedCornerShape(14.dp))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            ) {
                suggestions.forEachIndexed { i, item ->
                    val rowAlpha by animateFloatAsState(
                        if (shown) 1f else 0f,
                        tween(380, delayMillis = 120 + i * 70), label = "suggestion_alpha_$i",
                    )
                    Box(Modifier.graphicsLayer { alpha = rowAlpha }) {
                        SuggestionRow(item) { onSuggestion(item.prompt) }
                    }
                    if (i != suggestions.lastIndex) {
                        StudioDivider(indent = 46.dp)
                    }
                }
            }
        }
    }
}

@Composable
private fun HeroEmblem() {
    val colors = MaterialTheme.colorScheme
    var logoIn by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { logoIn = true }
    val logoScale by animateFloatAsState(
        if (logoIn) 1f else 0.72f,
        spring(dampingRatio = 0.64f, stiffness = 360f),
        label = "heroLogoScale",
    )
    val infinite = rememberInfiniteTransition(label = "heroRing")
    val angle by infinite.animateFloat(
        initialValue = 0f, targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(11000), RepeatMode.Restart),
        label = "heroAngle",
    )
    val pulse by infinite.animateFloat(
        initialValue = 0.85f, targetValue = 1.15f,
        animationSpec = infiniteRepeatable(tween(3600), RepeatMode.Reverse),
        label = "heroPulse",
    )
    Box(Modifier.size(104.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val c = center
            val r = size.minDimension * 0.47f
            // 柔和呼吸光晕（极低透明度）
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(AppColors.Accent.copy(alpha = 0.13f * pulse), Color.Transparent),
                    center = c, radius = size.minDimension * 0.52f,
                ),
                radius = size.minDimension * 0.52f, center = c,
            )
            // 精密轨道细环
            drawCircle(color = colors.outline.copy(alpha = 0.7f), radius = r, center = c, style = Stroke(width = 1.dp.toPx()))
            drawCircle(color = colors.outlineVariant, radius = r * 0.82f, center = c, style = Stroke(width = 1.dp.toPx()))
            // 旋转扫描弧（品牌蓝渐变）
            drawArc(
                brush = Brush.sweepGradient(
                    colors = listOf(Color.Transparent, AppColors.Accent.copy(alpha = 0.85f)),
                    center = c,
                ),
                startAngle = angle, sweepAngle = 64f, useCenter = false,
                style = Stroke(width = 2.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round),
            )
            // 四个方位刻度
            for (i in 0 until 4) {
                val a = Math.toRadians((i * 90).toDouble())
                val inner = (r - 5.dp.toPx()).toFloat()
                val outer = (r + 3.dp.toPx()).toFloat()
                drawLine(
                    color = colors.onSurfaceVariant.copy(alpha = 0.5f),
                    start = androidx.compose.ui.geometry.Offset((c.x + Math.cos(a) * inner).toFloat(), (c.y + Math.sin(a) * inner).toFloat()),
                    end = androidx.compose.ui.geometry.Offset((c.x + Math.cos(a) * outer).toFloat(), (c.y + Math.sin(a) * outer).toFloat()),
                    strokeWidth = 1.3.dp.toPx(),
                )
            }
        }
        Box(Modifier.graphicsLayer { scaleX = logoScale; scaleY = logoScale }) {
            BrandLogo(size = 50.dp)
        }
    }
}

@Composable
private fun SuggestionRow(item: SuggestionItem, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val bg by animateColorAsState(
        if (hovered) studioElevatedHover() else Color.Transparent,
        tween(150), label = "suggestion_bg",
    )
    val arrowAlpha by animateFloatAsState(if (hovered) 1f else 0f, tween(150), label = "suggestion_arrow_alpha")
    val arrowShift by animateDpAsState(if (hovered) 0.dp else (-6).dp, tween(180), label = "suggestion_arrow_x")
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(bg)
            .hoverable(interaction)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            item.index, fontSize = 11.sp, fontFamily = appMonoFont(),
            color = if (hovered) colors.primary else colors.onSurfaceVariant.copy(alpha = 0.6f),
            modifier = Modifier.width(34.dp),
        )
        Column(Modifier.weight(1f)) {
            Text(item.title, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
            Spacer(Modifier.height(3.dp))
            Text(item.desc, fontSize = 12.sp, color = colors.onSurfaceVariant, lineHeight = 18.sp)
        }
        Icon(
            AppIcons.ChevronRight, null, Modifier.size(16.dp)
                .graphicsLayer { alpha = arrowAlpha }.offset(x = arrowShift),
            tint = colors.primary,
        )
    }
}

@Composable
private fun MessageItem(controller: AppController, conv: Conversation, msg: ChatMessage) {
    when (msg.role) {
        Role.USER -> {
            val colors = MaterialTheme.colorScheme
            Column(
                Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (msg.guidance) {
                    Row(
                        Modifier.clip(RoundedCornerShape(6.dp)).background(colors.primary.copy(alpha = 0.12f))
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(AppIcons.Bolt, null, tint = colors.primary, modifier = Modifier.size(11.dp))
                        Text("运行中引导", fontSize = 10.5.sp, fontWeight = FontWeight.Medium, color = colors.primary)
                    }
                }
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
                            .background(colors.surfaceContainerHigh)
                            .padding(horizontal = 15.dp, vertical = 10.dp),
                    ) {
                        Text(msg.content, fontSize = 14.5.sp, lineHeight = 22.sp, color = colors.onSurface)
                    }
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
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(13.dp)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                Modifier.padding(top = 1.dp).size(32.dp).clip(RoundedCornerShape(9.dp))
                    .background(colors.surfaceContainerLow)
                    .border(1.dp, if (generating) colors.primary.copy(alpha = 0.55f) else colors.outlineVariant, RoundedCornerShape(9.dp)),
                contentAlignment = Alignment.Center,
            ) {
                BrandLogo(size = 21.dp)
            }
            if (generating) {
                Spacer(Modifier.height(8.dp))
                Box(Modifier.width(1.dp).height(28.dp).background(colors.primary.copy(alpha = 0.35f)))
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Abzmdbzb", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
                if (msg.model.isNotBlank()) {
                    Text(msg.model, fontSize = 10.5.sp, fontFamily = appMonoFont(), color = colors.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 260.dp))
                }
                if (generating && msg.content.isBlank()) {
                    Spacer(Modifier.width(2.dp))
                    TypingDots(alpha = 0.8f)
                }
            }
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
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    msg.usage?.let { u ->
                        if (u.totalTokens > 0) {
                            Text("${u.totalTokens} tokens", fontSize = 10.5.sp, fontFamily = appMonoFont(), color = colors.onSurfaceVariant.copy(alpha = 0.75f))
                        }
                    }
                    if (msg.content.isNotBlank()) CopyChip(msg.content)
                    if (isLast && !generating && controller.generatingConversationId == null) {
                        Row(
                            Modifier.clip(RoundedCornerShape(50)).clickable { controller.retryLast() }
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(AppIcons.Refresh, null, Modifier.size(14.dp), tint = colors.onSurfaceVariant)
                            Spacer(Modifier.width(4.dp))
                            Text("重新生成", fontSize = 11.sp, color = colors.onSurfaceVariant)
                        }
                    }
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
    val expandRotation by animateFloatAsState(if (expanded) 180f else 0f, tween(180), label = "tool_chev")
    Column(
        Modifier.fillMaxWidth().padding(start = 45.dp).clip(RoundedCornerShape(11.dp))
            .background(colors.surfaceContainerLow).border(1.dp, colors.outlineVariant, RoundedCornerShape(11.dp))
            .padding(horizontal = 12.dp, vertical = 9.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { expanded = !expanded },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(AppIcons.Terminal, null, Modifier.size(14.dp), tint = if (msg.toolOk) colors.primary else AppColors.Rose)
            Spacer(Modifier.width(8.dp))
            Text(
                msg.toolName.ifBlank { "工具" },
                fontSize = 12.sp, fontWeight = FontWeight.Medium, fontFamily = appMonoFont(), color = colors.onSurface,
            )
            Spacer(Modifier.width(8.dp))
            StudioBadge(if (msg.toolOk) "成功" else "失败", color = if (msg.toolOk) AppColors.Emerald else AppColors.Rose)
            if (durationText.isNotBlank()) {
                Spacer(Modifier.width(7.dp))
                Text(durationText, fontSize = 10.5.sp, color = colors.onSurfaceVariant.copy(alpha = 0.8f), fontFamily = appMonoFont())
            }
            Spacer(Modifier.weight(1f))
            Icon(AppIcons.Expand, null, Modifier.size(14.dp).rotate(expandRotation), tint = colors.onSurfaceVariant)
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
    val picker = rememberAttachmentPicker { picked ->
        onAttachmentsChange((attachments + picked).take(MAX_PENDING_ATTACHMENTS))
    }
    val canGuide = generating && controller.guidanceAvailable
    fun submit() {
        val t = text.trim()
        if (t.isNotEmpty() || attachments.isNotEmpty()) {
            controller.sendMessage(t, attachments)
            onTextChange("")
            onAttachmentsChange(emptyList())
        }
    }
    fun submitGuidance() {
        val t = text.trim()
        if (t.isNotEmpty() || attachments.isNotEmpty()) {
            controller.sendGuidance(t, attachments)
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
            onPickAttachment = { picker.launch() },
            onSubmitGuidance = if (canGuide) ({ submitGuidance() }) else null,
            modifier = Modifier.widthIn(max = 820.dp).fillMaxWidth(),
        )
        Spacer(Modifier.height(7.dp))
        Text("内容由模型生成，请注意核实", fontSize = 10.sp, color = colors.onSurfaceVariant.copy(alpha = 0.55f))
    }
}

@Composable
private fun MobileComposer(controller: AppController, generating: Boolean) {
    var text by remember { mutableStateOf("") }
    var attachments by remember { mutableStateOf<List<PastedAttachment>>(emptyList()) }
    var showModelPicker by remember { mutableStateOf(false) }
    val picker = rememberAttachmentPicker { picked ->
        attachments = (attachments + picked).take(MAX_PENDING_ATTACHMENTS)
    }
    fun submit() {
        val t = text.trim()
        if (t.isNotEmpty() || attachments.isNotEmpty()) {
            controller.sendMessage(t, attachments)
            text = ""
            attachments = emptyList()
        }
    }
    ComposerField(
        controller = controller,
        text = text,
        onTextChange = { text = it },
        generating = generating,
        onSubmit = { submit() },
        desktop = false,
        onOpenModels = { showModelPicker = true },
        attachments = attachments,
        onAttachmentsChange = { attachments = it },
        onPickAttachment = { picker.launch() },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp).navigationBarsPadding(),
    )
    if (showModelPicker) ModelPickerDialog(controller) { showModelPicker = false }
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
    onPickAttachment: (() -> Unit)? = null,
    onSubmitGuidance: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(18.dp)
    val hasContent = text.isNotBlank() || attachments.isNotEmpty()
    val borderColor by animateColorAsState(
        if (focused) colors.primary.copy(alpha = 0.5f) else colors.outlineVariant,
        tween(180), label = "composer_border",
    )
    val containerColor by animateColorAsState(
        if (focused) colors.surface else colors.surfaceContainerLow,
        tween(180), label = "composer_bg",
    )
    val elevation by animateDpAsState(if (focused) 8.dp else 0.dp, tween(200), label = "composer_elev")
    Column(
        modifier.shadow(elevation, shape, ambientColor = Color.Black.copy(alpha = 0.18f), spotColor = Color.Black.copy(alpha = 0.22f))
            .clip(shape).background(containerColor).border(1.dp, borderColor, shape)
            .padding(start = 18.dp, end = 12.dp, top = 13.dp, bottom = 10.dp),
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
            modifier = Modifier.fillMaxWidth().heightIn(min = 30.dp, max = if (desktop) 180.dp else 120.dp)
                .onFocusChanged { focused = it.isFocused }
                .let { m ->
                    if (desktop) m.onPreviewKeyEvent { e ->
                        if (e.type == KeyEventType.KeyDown && (e.isCtrlPressed || e.isMetaPressed) && e.key == Key.V) {
                            val pasted = readClipboardAttachments()
                            if (pasted.isNotEmpty()) {
                                onAttachmentsChange((attachments + pasted).take(MAX_PENDING_ATTACHMENTS))
                                true
                            } else false
                        } else if (e.type == KeyEventType.KeyDown && e.key == Key.Enter && !e.isShiftPressed) {
                            if ((e.isCtrlPressed || e.isMetaPressed) && generating && onSubmitGuidance != null) {
                                onSubmitGuidance()
                            } else {
                                onSubmit()
                            }
                            true
                        } else false
                    } else m
                },
            textStyle = TextStyle(fontSize = 14.5.sp, lineHeight = 23.sp, color = colors.onSurface, fontFamily = appSansFont()),
            cursorBrush = SolidColor(colors.primary),
            decorationBox = { inner ->
                Box {
                    if (text.isEmpty()) {
                        Text(
                            when {
                                !desktop -> if (generating) "生成中：输入消息将排队发送…" else "给 Abzmdbzb 发送消息…"
                                generating && onSubmitGuidance != null -> "生成中：Enter 排队，Ctrl+Enter 立即引导…"
                                generating -> "生成中：Enter 排队，当前回复结束后自动发送…"
                                attachments.isEmpty() -> "输入消息，Ctrl+V 直接粘贴文件或图片…"
                                else -> "补充说明，或直接发送附件…"
                            },
                            fontSize = 14.sp, color = colors.onSurfaceVariant.copy(alpha = 0.62f),
                        )
                    }
                    inner()
                }
            },
        )
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (onPickAttachment != null) {
                StudioIconButton(AppIcons.Paperclip, "添加文件或图片", onClick = onPickAttachment, size = if (desktop) 28.dp else 30.dp)
                Spacer(Modifier.width(if (desktop) 4.dp else 2.dp))
            }
            if (desktop) {
                ModelControl(controller, onOpenModels)
                Spacer(Modifier.width(4.dp))
                Box(Modifier.width(1.dp).height(13.dp).background(colors.outlineVariant))
                Spacer(Modifier.width(4.dp))
                AgentControl(controller)
                Spacer(Modifier.width(4.dp))
                GenerationParamControl(controller)
                Spacer(Modifier.weight(1f))
                Text("Shift+Enter 换行", fontSize = 10.sp, color = colors.onSurfaceVariant.copy(alpha = 0.5f))
                Spacer(Modifier.width(12.dp))
            } else {
                ModelControl(controller, onOpenModels, maxWidth = 132.dp)
                Spacer(Modifier.width(2.dp))
                GenerationParamControl(controller)
                Spacer(Modifier.weight(1f))
                Spacer(Modifier.width(6.dp))
            }
            if (generating) {
                if (hasContent && onSubmitGuidance != null) {
                    onSubmitGuidance?.let { guide ->
                        Row(
                            Modifier.height(32.dp).clip(RoundedCornerShape(9.dp))
                                .background(colors.primary.copy(alpha = 0.12f))
                                .clickable(onClick = guide)
                                .padding(horizontal = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("引导", fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = colors.primary)
                        }
                    }
                    Spacer(Modifier.width(6.dp))
                }
                if (hasContent) {
                    SendArrowButton(enabled = true, onClick = onSubmit, contentDescription = "排队发送")
                    Spacer(Modifier.width(6.dp))
                }
                Box(
                    Modifier.size(34.dp).clip(RoundedCornerShape(10.dp))
                        .background(colors.surfaceContainerHighest)
                        .clickable(onClick = { controller.stopGeneration() }),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(AppIcons.Stop, "停止生成", modifier = Modifier.size(15.dp), tint = colors.onSurface)
                }
            } else {
                SendArrowButton(enabled = hasContent, onClick = onSubmit, contentDescription = "发送")
            }
        }
    }
}

@Composable
private fun SendArrowButton(enabled: Boolean, onClick: () -> Unit, contentDescription: String) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        when {
            pressed && enabled -> 0.88f
            hovered && enabled -> 1.06f
            else -> 1f
        },
        spring(dampingRatio = 0.65f, stiffness = 620f), label = "send_scale",
    )
    val bg by animateColorAsState(
        when {
            enabled -> if (hovered) AppColors.AccentHover else colors.primary
            else -> colors.surfaceContainerHigh
        },
        tween(160), label = "send_bg",
    )
    Box(
        Modifier.size(34.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .hoverable(interaction)
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            AppIcons.ArrowUp,
            contentDescription = contentDescription,
            modifier = Modifier.size(17.dp),
            tint = if (enabled) Color.White else colors.onSurfaceVariant.copy(alpha = 0.6f),
        )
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
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focusRequester.requestFocus() } }

    StudioDialog(
        title = "选择模型",
        subtitle = "内置网关与第三方 API 直连服务",
        onDismiss = onDismiss,
        width = 500.dp,
        icon = AppIcons.Model,
        footer = {
            StudioButton(
                if (controller.gatewayRefreshing) "刷新中…" else "刷新网关模型",
                onClick = { controller.refreshGateway() },
                compact = true,
                leadingIcon = AppIcons.Refresh,
            )
            Spacer(Modifier.weight(1f))
            StudioButton("管理模型服务", onClick = {
                onDismiss()
                controller.settingsOpen = true
                controller.settingsTab = "models"
            }, compact = true)
            StudioButton("完成", onClick = onDismiss, primary = true, compact = true)
        },
    ) {
        StudioTextField(
            value = keyword,
            onValueChange = { keyword = it },
            modifier = Modifier.focusRequester(focusRequester),
            placeholder = "搜索模型名称、服务商…",
            leadingIcon = { Icon(AppIcons.Search, null, Modifier.size(16.dp)) },
            trailingIcon = {
                if (keyword.isNotEmpty()) StudioIconButton(AppIcons.Close, "清空", onClick = { keyword = "" }, size = 28.dp)
            },
        )
        if (filtered.isEmpty()) {
            StudioNotice(
                text = when {
                    keyword.isNotBlank() -> "没有匹配「$keyword」的模型"
                    options.isEmpty() && controller.gatewayState == GatewayConnectionState.ONLINE ->
                        "暂无可用模型：请在服务端配置渠道，或添加第三方 API"
                    options.isEmpty() && controller.gatewayState == GatewayConnectionState.CHECKING -> "正在连接网关，请稍候…"
                    options.isEmpty() -> "暂无可用模型：请连接网关，或添加第三方 API 直连"
                    else -> "没有匹配的模型"
                },
                ok = if (options.isEmpty()) false else null,
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                grouped.forEach { (group, list) ->
                    Text(
                        group,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(start = 6.dp, top = 8.dp, bottom = 4.dp),
                    )
                    list.forEach { m ->
                        val selected = controller.selectedModel == m.key
                        val itemInteraction = remember(m.key) { MutableInteractionSource() }
                        val itemHovered by itemInteraction.collectIsHoveredAsState()
                        val itemBg by animateColorAsState(
                            when {
                                selected -> colors.primaryContainer.copy(alpha = 0.62f)
                                itemHovered -> studioElevatedHover()
                                else -> Color.Transparent
                            },
                            tween(130), label = "modelRowBg",
                        )
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp))
                                .background(itemBg)
                                .hoverable(itemInteraction)
                                .clickable(interactionSource = itemInteraction, indication = null) {
                                    controller.chooseModel(m.key)
                                    onDismiss()
                                }.padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        m.name, fontSize = 13.sp,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                        color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    )
                                    if (m.isDirect) StudioBadge("直连", color = AppColors.Emerald)
                                }
                                val brief = if (m.key == "auto") "按实际命中模型适配参数"
                                    else ModelMetaFormat.modelBrief(m.contextLength, m.maxOutputTokens, m.reasoning)
                                Text(
                                    (listOf(m.provider) + listOfNotNull(brief.takeIf { it.isNotBlank() })).joinToString(" · "),
                                    fontSize = 10.5.sp, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (selected) Icon(AppIcons.Check, null, Modifier.size(16.dp), tint = colors.primary)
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
    StudioDialog(
        title = "移动到工作区",
        subtitle = "选择「${conv.title}」的目标工作区",
        onDismiss = onDismiss,
        width = 400.dp,
        icon = AppIcons.Folder,
        contentScrollable = true,
        footer = { StudioButton("取消", onClick = onDismiss) },
    ) {
        controller.workspaces().forEach { ws ->
            val current = controller.workspaceFor(conv).id == ws.id
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp))
                    .background(if (current) colors.primaryContainer.copy(alpha = 0.55f) else colors.surfaceContainerLow)
                    .clickable(enabled = !current) {
                        if (controller.moveConversationToWorkspace(conv.id, ws.id)) onDismiss()
                    }.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(AppIcons.Folder, null, Modifier.size(16.dp), tint = if (current) colors.primary else colors.onSurfaceVariant)
                Spacer(Modifier.width(10.dp))
                Text(ws.name, fontSize = 13.sp, color = colors.onSurface, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (current) StudioBadge("当前", color = AppColors.Accent)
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
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focusRequester.requestFocus() } }
    StudioDialog(
        title = title,
        onDismiss = onDismiss,
        width = 420.dp,
        icon = AppIcons.Edit,
        contentScrollable = false,
        footer = {
            StudioButton("取消", onClick = onDismiss)
            StudioButton(confirmLabel, onClick = { onConfirm(value) }, primary = true)
        },
    ) {
        StudioTextField(
            value = value,
            onValueChange = { value = it },
            modifier = Modifier.focusRequester(focusRequester),
            placeholder = placeholder,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { onConfirm(value) }),
        )
    }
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
    val colors = MaterialTheme.colorScheme
    StudioDialog(
        title = title,
        onDismiss = onDismiss,
        width = 420.dp,
        icon = if (danger) AppIcons.Delete else AppIcons.Shield,
        headerTint = if (danger) colors.error else colors.primary,
        contentScrollable = false,
        footer = {
            StudioButton("取消", onClick = onDismiss)
            StudioButton(confirmLabel, onClick = { onDismiss(); onConfirm() }, primary = !danger, danger = danger)
        },
    ) {
        Text(message, fontSize = 13.sp, lineHeight = 21.sp, color = colors.onSurface)
    }
}

@Composable
private fun ToolApprovalDialog(approval: PendingToolApproval, onDecision: (ApprovalDecision) -> Unit) {
    val colors = MaterialTheme.colorScheme
    StudioDialog(
        title = "允许执行工具调用？",
        subtitle = "智能体请求在本机执行以下操作，请审查参数与改动范围",
        onDismiss = { onDecision(ApprovalDecision.REJECT) },
        width = 580.dp,
        icon = AppIcons.Shield,
        headerTint = AppColors.Amber,
        footer = {
            StudioButton("拒绝", onClick = { onDecision(ApprovalDecision.REJECT) }, danger = true, compact = true)
            Spacer(Modifier.weight(1f))
            StudioButton("本次允许", onClick = { onDecision(ApprovalDecision.ALLOW_ONCE) }, compact = true)
            StudioButton("本对话允许", onClick = { onDecision(ApprovalDecision.ALLOW_CONVERSATION) }, compact = true)
            StudioButton("始终允许", onClick = { onDecision(ApprovalDecision.ALLOW_ALWAYS) }, primary = true, compact = true)
        },
    ) {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(colors.surfaceContainerLow)
                .border(1.dp, colors.outlineVariant, RoundedCornerShape(10.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(AppIcons.Terminal, null, Modifier.size(16.dp), tint = colors.primary)
            Spacer(Modifier.width(9.dp))
            Text(approval.toolName, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface, fontFamily = appMonoFont())
            if (approval.description.isNotBlank()) {
                Spacer(Modifier.width(10.dp))
                Text(approval.description, fontSize = 11.5.sp, color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            }
        }
        val preview = approval.diffPreview
        if (preview != null) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(preview.path, fontSize = 12.sp, color = colors.onSurface, fontFamily = appMonoFont(),
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(8.dp))
                    ChangeStats(preview)
                }
                DiffBlock(preview, Modifier.fillMaxWidth(), maxHeight = 240.dp)
            }
        } else {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 170.dp).clip(RoundedCornerShape(10.dp))
                    .background(colors.surfaceContainerLow).verticalScroll(rememberScrollState())
                    .padding(12.dp),
            ) {
                Text(
                    approval.args, fontSize = 11.5.sp, fontFamily = appMonoFont(), lineHeight = 17.sp,
                    color = colors.onSurfaceVariant,
                )
            }
        }
        Text(
            "选择「本对话允许」或「始终允许」后，后续该工具不再弹窗，可在智能体菜单中清除授权。",
            fontSize = 11.sp, lineHeight = 16.sp, color = colors.onSurfaceVariant,
        )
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