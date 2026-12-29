package com.abzmdbzb.chat.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.PopupPositionProvider
import kotlin.math.roundToInt
import androidx.compose.animation.animateColorAsState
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
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.abzmdbzb.chat.AppController
import com.abzmdbzb.chat.SendResult
import com.abzmdbzb.chat.model.TaskStage
import com.abzmdbzb.chat.model.ToolStatus
import com.abzmdbzb.chat.model.currentRun
import com.abzmdbzb.chat.ActiveToolRun
import com.abzmdbzb.chat.GATEWAY_NOT_SENT
import com.abzmdbzb.chat.GatewayConnectionState
import com.abzmdbzb.chat.PendingToolApproval
import com.abzmdbzb.chat.core.agent.SubagentRunStatus
import com.abzmdbzb.chat.core.model.AgentAccessMode
import com.abzmdbzb.chat.core.model.ModelMetaFormat
import com.abzmdbzb.chat.core.model.WorkspaceConfig
import com.abzmdbzb.chat.core.model.generationFor
import com.abzmdbzb.chat.core.remote.RemoteMediaModel
import com.abzmdbzb.chat.core.store.nowMillis
import com.abzmdbzb.chat.model.ApprovalDecision
import com.abzmdbzb.chat.model.ChatAttachment
import com.abzmdbzb.chat.model.ChatMedia
import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.Conversation
import com.abzmdbzb.chat.model.FileChange
import com.abzmdbzb.chat.model.Role
import com.abzmdbzb.chat.model.formatDurationMs
import com.abzmdbzb.chat.model.formatTokensPerSecond
import com.abzmdbzb.chat.model.generationSpeedTokensPerSecond
import kotlinx.coroutines.delay
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.input.ImeAction
import com.abzmdbzb.chat.ui.theme.appDisplayFont
import com.abzmdbzb.chat.ui.theme.appMonoFont
import com.abzmdbzb.chat.ui.theme.appSansFont
import com.abzmdbzb.chat.ui.theme.AppColors
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

@Composable
fun ChatScreen(controller: AppController) {
    val conv = controller.activeConversation()
    if (controller.workspaceMode) {
        DesktopChatLayout(controller, conv)
    } else {
        MobileChatLayout(controller, conv)
    }
    if (controller.searchOpen) {
        SemanticSearchDialog(controller) { controller.searchOpen = false }
    }
    controller.pendingApproval?.let { approval ->
        key(approval.id) {
            ToolApprovalDialog(approval, onStop = {
                if (controller.pendingApproval?.id == approval.id) controller.stopGeneration()
            }) { decision -> controller.resolveApproval(decision, approval.id) }
        }
    }
}

internal class ConversationDraft {
    var value by mutableStateOf(TextFieldValue())
    var attachments by mutableStateOf<List<PastedAttachment>>(emptyList())
    var listState = LazyListState()
        private set

    fun attachList(): LazyListState {
        listState = LazyListState(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset)
        return listState
    }

    var follow by mutableStateOf(true)

    fun insertText(text: String) {
        if (text.isBlank()) return
        val range = value.selection
        val updated = value.text.replaceRange(range.min, range.max, text)
        value = TextFieldValue(updated, TextRange(range.min + text.length))
    }

    fun appendReference(text: String) {
        if (text.isBlank()) return
        val before = value.text
        val updated = before + (if (before.isEmpty() || before.endsWith("\n")) "" else "\n") + text + "\n"
        value = TextFieldValue(updated, TextRange(updated.length))
    }

    fun submit(controller: AppController, mode: String, guide: Boolean = false): SendResult {
        // 桌面端普通对话统一交给模型决策：是否生成图片/视频由模型调用生成工具，不再用正则拦截或手动切换生成模式。
        // Android 移动端仍是无 Agent 工具循环的纯对话客户端，保留原有按文本意图直接生成的兜底。
        val intent = if (guide || controller.workspaceMode) null else when {
            mode == "image" || mode == "video" -> mode
            else -> com.abzmdbzb.chat.core.media.MediaIntent.detect(value.text)
        }
        val result = when {
            intent != null -> controller.generateMedia(value.text, intent)
            guide -> controller.sendGuidance(value.text, attachments)
            else -> controller.sendMessage(value.text, attachments)
        }
        if (result != SendResult.REJECTED) {
            value = TextFieldValue()
            attachments = emptyList()
            follow = true
        }
        return result
    }
}

internal interface DesktopGitView {
    val icon: androidx.compose.ui.graphics.vector.ImageVector
    @Composable fun Panel(directory: String, onClose: () -> Unit)
}

internal val LocalDesktopGit = staticCompositionLocalOf<DesktopGitView?> { null }

private val desktopThreadWidth = 800.dp

@Composable
private fun DesktopChatLayout(controller: AppController, conv: Conversation) {
    val colors = MaterialTheme.colorScheme
    val draft = controller.draftFor(conv.id)
    val view = LocalWorkspaceView.current ?: rememberWorkspaceView()
    val workspace = controller.workspaceFor(conv)
    val directory = workspace.path.trim().ifBlank { controller.effectiveWorkspaceDir() }
    val git = LocalDesktopGit.current
    val explorer = LocalExplorer.current
    var showModelPicker by remember { mutableStateOf(false) }
    var renaming by remember(conv.id) { mutableStateOf(false) }
    val input = remember(conv.id) { FocusRequester() }
    val root = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    var drawerMode by remember { mutableStateOf(false) }
    var panelOverlay by remember { mutableStateOf(false) }
    val toggleSidebar = { if (drawerMode) view.drawer = !view.drawer else view.sidebar = !view.sidebar }
    val closePanel = { view.pane = null }
    val quote: (String) -> Unit = remember(conv.id, directory, draft) {
        { text ->
            if (controller.activeConversation().id == conv.id && controller.workspaceFor(conv).path == workspace.path) {
                if (controller.composerMode != "chat") controller.selectComposerMode("chat")
                draft.appendReference(text)
                if (panelOverlay) closePanel()
                input.requestFocus()
            }
        }
    }
    LaunchedEffect(conv.id, view.pane, view.palette, view.shortcuts, view.terminal, focused, view.drawer) {
        if (!view.palette && !view.shortcuts && !view.drawer) {
            androidx.compose.runtime.withFrameNanos { }
            if (!focused) root.requestFocus()
        }
    }
    val shortcuts = Modifier.onPreviewKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown || controller.pendingApproval != null ||
            view.palette || showModelPicker || controller.searchOpen || view.shortcuts || renaming) return@onPreviewKeyEvent false
        if (event.key == Key.Escape) {
            when {
                view.drawer -> view.drawer = false
                view.pane != null -> view.pane = null
                view.terminal -> view.terminal = false
                else -> return@onPreviewKeyEvent false
            }
            return@onPreviewKeyEvent true
        }
        if (!event.isCtrlPressed) return@onPreviewKeyEvent false
        when (event.key) {
            Key.Period -> if (controller.generatingConversationId == conv.id) controller.stopGeneration()
                else return@onPreviewKeyEvent false
            Key.R -> {
                if (!event.isShiftPressed || controller.generatingConversationId != null) return@onPreviewKeyEvent false
                val run = conv.currentRun()
                when {
                    run?.stage == TaskStage.REVIEW -> view.pane = DesktopSidePanel.OVERVIEW
                    run?.stage?.resumable == true -> controller.continueTask()
                    run == null && conv.messages.lastOrNull()?.error != null -> controller.retryLast()
                    else -> return@onPreviewKeyEvent false
                }
            }
            Key.K -> view.palette = true
            Key.P -> if (event.isShiftPressed) view.palette = true else if (explorer != null)
                view.files(ProjectFileMode.NAMES) else return@onPreviewKeyEvent false
            Key.F -> if (event.isShiftPressed && explorer != null) view.files(ProjectFileMode.CONTENT)
                else controller.searchOpen = true
            Key.G -> if (event.isShiftPressed && git != null) view.toggle(DesktopSidePanel.GIT)
                else return@onPreviewKeyEvent false
            Key.B -> toggleSidebar()
            Key.N -> controller.newConversation()
            Key.L -> input.requestFocus()
            Key.Comma -> controller.settingsOpen = true
            Key.Slash -> view.shortcuts = true
            Key.Grave -> view.toggleTerminal()
            else -> return@onPreviewKeyEvent false
        }
        true
    }
    CompositionLocalProvider(LocalWorkspaceView provides view, LocalComposerFocus provides input, LocalQuote provides quote) {
        BoxWithConstraints(Modifier.fillMaxSize().background(colors.background).then(shortcuts)
            .focusRequester(root).onFocusChanged { focused = it.hasFocus }.focusable()) {
            LaunchedEffect(view) {
                if (maxWidth >= 1360.dp && view.pane == null && conv.messages.isNotEmpty()) view.pane = DesktopSidePanel.OVERVIEW
            }
            val pane = view.pane
            val overlay = maxWidth < 920.dp
            val drawer = maxWidth < 870.dp || (pane != null && maxWidth < 1240.dp)
            SideEffect { panelOverlay = overlay; drawerMode = drawer; if (!drawer) view.drawer = false }
            val rail = if (drawer || !view.sidebar) 0.dp else (maxWidth * 0.19f).coerceIn(228.dp, 272.dp)
            val inner = maxWidth - rail
            val wanted = if (pane == DesktopSidePanel.GIT) inner * .54f else if (pane == DesktopSidePanel.OVERVIEW) inner * .23f else inner * .42f
            val right = if (overlay) (inner - 40.dp).coerceIn(1.dp, 720.dp)
                else (view.panelSize.takeIf { it > 0.dp } ?: wanted).coerceIn(310.dp, (inner - 456.dp).coerceAtLeast(310.dp))
            val panel: @Composable (Modifier) -> Unit = { bounds ->
                Box(bounds.background(colors.surface)) {
                    key(workspace.id, directory, conv.id) {
                        when (pane) {
                            DesktopSidePanel.GIT -> git?.Panel(directory, closePanel)
                            DesktopSidePanel.FILES -> explorer?.Panel(directory, view.filesMode, view.focusId, closePanel)
                            DesktopSidePanel.OVERVIEW, DesktopSidePanel.CHANGES -> TaskOverviewPanel(
                                controller, Modifier.fillMaxSize(), initialReview = pane == DesktopSidePanel.CHANGES,
                                onClose = closePanel,
                            )
                            DesktopSidePanel.BROWSER -> BrowserPanel(onQuote = quote, onClose = closePanel)
                            null -> Unit
                        }
                    }
                }
            }
            Row(Modifier.fillMaxSize()) {
                if (rail > 0.dp) {
                    Box(Modifier.width(rail - 1.dp).fillMaxHeight().background(colors.surfaceContainerLowest)) {
                        SidebarContent(controller, onOpenPalette = { view.palette = true })
                    }
                    Box(Modifier.width(1.dp).fillMaxHeight().background(colors.outlineVariant.copy(alpha = 0.6f)))
                }
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    DesktopHeader(controller, conv, view, toggleSidebar, { renaming = true }, { chooseProject(controller) })
                    Row(Modifier.fillMaxWidth().weight(1f)) {
                        BoxWithConstraints(Modifier.weight(1f).fillMaxHeight()) {
                            val gutter = if (maxWidth < 560.dp) 14.dp else 24.dp
                            val terminalMax = (maxHeight - 220.dp).coerceAtLeast(132.dp)
                            val terminalHeight = view.terminalSize.coerceIn(132.dp, terminalMax)
                            Column(Modifier.fillMaxSize()) {
                                Column(Modifier.weight(1f).fillMaxWidth()) {
                                    NoticeBar(controller)
                                    UpdateBanner(controller)
                                    val running = controller.generatingConversationId == conv.id
                                    if (controller.generatingConversationId != null && !running) BackgroundTaskBanner(controller)
                                    val blank = conv.messages.isEmpty() && conv.currentRun() == null && controller.queuedMessagesFor(conv.id).isEmpty()
                                    if (blank) {
                                        DesktopEmptyState(controller, Modifier.weight(1f).padding(horizontal = gutter), draft,
                                            { showModelPicker = true })
                                    } else {
                                        MessageList(controller, conv, Modifier.weight(1f), gutter)
                                        if (running && controller.activeTools.isNotEmpty()) ActiveToolBar(controller.activeTools)
                                        SubagentStatusBar(controller, conv.id)
                                        if (conv.plan.isNotEmpty()) {
                                            Box(Modifier.fillMaxWidth().padding(horizontal = gutter, vertical = 4.dp),
                                                contentAlignment = Alignment.Center) {
                                                PlanPanel(conv.plan, Modifier.widthIn(max = desktopThreadWidth).fillMaxWidth())
                                            }
                                        }
                                        QueuedMessagesPanel(controller, conv.id)
                                        TaskProgressStrip(controller) { changes ->
                                            view.pane = if (changes) DesktopSidePanel.CHANGES else DesktopSidePanel.OVERVIEW
                                        }
                                        key(conv.id) {
                                            DesktopComposer(controller, running, draft,
                                                modifier = Modifier.padding(horizontal = gutter).padding(top = 8.dp, bottom = 18.dp),
                                                onOpenModels = { showModelPicker = true })
                                        }
                                    }
                                }
                                if (view.terminal) WorkspaceDivider(false) {
                                    view.terminalSize = (terminalHeight - it).coerceIn(132.dp, terminalMax)
                                }
                                if (view.terminalStarted) key(directory) {
                                    Box(if (view.terminal) Modifier.fillMaxWidth().height(terminalHeight) else Modifier.size(0.dp)) {
                                        TerminalPanel(quote, view.console, directory, visible = view.terminal,
                                            onHide = { view.terminal = false; input.requestFocus() },
                                            onClose = { view.console.close(); view.terminal = false; view.terminalStarted = false; input.requestFocus() })
                                    }
                                }
                            }
                        }
                        if (pane != null && !overlay) {
                            WorkspaceDivider(true) {
                                view.panelSize = (right - it).coerceIn(310.dp, (inner - 456.dp).coerceAtLeast(310.dp))
                            }
                            panel(Modifier.width(right).fillMaxHeight())
                        }
                    }
                }
            }
            if (pane != null && overlay) {
                Box(Modifier.fillMaxSize().background(colors.scrim.copy(alpha = .27f)).clickable(onClick = closePanel))
                panel(Modifier.align(Alignment.CenterEnd).width(right).fillMaxHeight())
            }
            if (drawer && view.drawer) {
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .22f)).clickable { view.drawer = false })
                Box(Modifier.width(257.dp).fillMaxHeight().background(colors.surfaceContainerLowest)) {
                    SidebarContent(controller, onClose = { view.drawer = false }, onOpenPalette = { view.drawer = false; view.palette = true })
                }
            }
        }
    }
    if (showModelPicker) {
        ModelPickerDialog(controller, mediaKind = controller.composerMode.takeIf { it != "chat" }.orEmpty()) {
            showModelPicker = false
        }
    }
    if (renaming) TextInputDialog("重命名对话", conv.title, placeholder = "对话标题", confirmLabel = "保存",
        onDismiss = { renaming = false },
        onConfirm = { name -> controller.renameConversation(conv.id, name); renaming = false })
    if (view.palette) {
        CommandPalette(controller, onDismiss = { view.palette = false }, onRename = { renaming = true },
            onOpenModels = { showModelPicker = true }, onToggleTerminal = view::toggleTerminal,
            onToggleGit = git?.let { { view.toggle(DesktopSidePanel.GIT) } },
            onFiles = explorer?.let { view::files }, onSidebar = toggleSidebar,
            onOverview = { view.toggle(DesktopSidePanel.OVERVIEW) }, onShortcuts = { view.shortcuts = true })
    }
    if (view.shortcuts) WorkspaceShortcuts { view.shortcuts = false }
}

@Composable
private fun MobileChatLayout(controller: AppController, conv: Conversation) {
    val colors = MaterialTheme.colorScheme
    var drawerOpen by remember { mutableStateOf(false) }
    var showModels by remember { mutableStateOf(false) }
    if (showModels) {
        ModelPickerDialog(controller, controller.composerMode.takeUnless { it == "chat" }.orEmpty()) { showModels = false }
    }
    PlatformBackHandler(enabled = drawerOpen) { drawerOpen = false }
    Box(Modifier.fillMaxSize().background(colors.background)) {
        Column(Modifier.fillMaxSize().background(colors.background).statusBarsPadding().imePadding()) {
            MobileTopBar(controller, conv, onMenu = { drawerOpen = true }, onModels = { showModels = true })
            NoticeBar(controller)
            UpdateBanner(controller)
            MessageList(controller, conv, Modifier.weight(1f))
            if (controller.generatingConversationId != null && controller.generatingConversationId != conv.id) {
                BackgroundTaskBanner(controller)
            }
            QueuedMessagesPanel(controller, conv.id)
            key(conv.id) { MobileComposer(controller, controller.generatingConversationId == conv.id) }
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
private fun NoticeBar(controller: AppController) {
    val notice = controller.notice
    val reconnect = notice == GATEWAY_NOT_SENT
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
            Text(if (reconnect && controller.gatewayRefreshing) "正在检查网关，消息未发送" else notice.orEmpty(),
                fontSize = 12.sp, color = colors.onSurface, modifier = Modifier.weight(1f), maxLines = 2,
                overflow = TextOverflow.Ellipsis)
            if (reconnect) {
                StudioButton("重新连接", onClick = controller::refreshGateway,
                    enabled = !controller.gatewayRefreshing, compact = true)
            }
            StudioIconButton(AppIcons.Close, "关闭提示", onClick = { controller.notice = null }, size = 26.dp)
        }
    }
}

/** 生成中排队等待发送的消息：可单条移除或清空，当前轮结束后自动继续发送。 */
@Composable
private fun QueuedMessagesPanel(controller: AppController, conversationId: String) {
    val colors = MaterialTheme.colorScheme
    val items = controller.queuedMessagesFor(conversationId)
    var editing by remember(conversationId) { mutableStateOf("") }
    items.firstOrNull { it.id == editing }?.let { item ->
        TextInputDialog("编辑排队消息", item.text, placeholder = "消息内容", confirmLabel = "保存",
            onDismiss = { editing = "" }, onConfirm = { text -> controller.editQueuedMessage(item.id, text); editing = "" })
    }
    val desktop = controller.workspaceMode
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
                Modifier.widthIn(max = if (desktop) desktopThreadWidth else 872.dp).fillMaxWidth().clip(RoundedCornerShape(10.dp))
                    .background(colors.surfaceContainerLow)
                    .border(1.dp, colors.outlineVariant.copy(alpha = 0.8f), RoundedCornerShape(10.dp))
                    .padding(start = 12.dp, end = 4.dp, top = 7.dp, bottom = 7.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(AppIcons.Clock, null, tint = colors.primary, modifier = Modifier.size(13.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (controller.queuePaused) "已暂停 · ${items.size} 条" else "排队中 ${items.size} 条", fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium, color = colors.onSurface)
                    Spacer(Modifier.weight(1f))
                    if (!controller.queuePaused) {
                        Text("暂停", fontSize = 11.sp, color = colors.primary,
                            modifier = Modifier.clickable { controller.pauseQueue() }.padding(7.dp))
                    }
                    if (controller.queuePaused && controller.generatingConversationId == null) {
                        Text("继续发送", fontSize = 11.sp, color = colors.primary,
                            modifier = Modifier.clickable { controller.resumeQueue() }.padding(horizontal = 7.dp, vertical = 4.dp))
                    }
                    Text(
                        "清空",
                        fontSize = 11.sp, color = colors.onSurfaceVariant,
                        modifier = Modifier.clip(RoundedCornerShape(5.dp))
                            .clickable { controller.clearQueuedMessages(conversationId) }
                            .padding(horizontal = 7.dp, vertical = 4.dp),
                    )
                }
                val queueScroll = rememberScrollState()
                Column(Modifier.heightIn(max = 132.dp).verticalScroll(queueScroll).touchDragScroll(queueScroll)) {
                    items.forEachIndexed { index, item ->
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
                            if (index > 0) Text("置顶", fontSize = 11.sp, color = colors.primary,
                                modifier = Modifier.clickable { controller.prioritizeQueuedMessage(item.id) }.padding(6.dp))
                            StudioIconButton(AppIcons.Edit, "编辑排队消息", onClick = {
                                controller.pauseQueue()
                                editing = item.id
                            }, size = 26.dp)
                            StudioIconButton(
                                AppIcons.Close,
                                "移除排队消息",
                                onClick = { controller.removeQueuedMessage(item.id) },
                                size = 22.dp,
                            )
                        }
                    }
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
            Modifier.widthIn(max = desktopThreadWidth).fillMaxWidth().clip(RoundedCornerShape(10.dp))
                .background(colors.surfaceContainerLow)
                .border(1.dp, colors.outlineVariant.copy(alpha = 0.8f), RoundedCornerShape(10.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TypingDots(alpha = 0.85f, label = "")
            Spacer(Modifier.width(8.dp))
            val single = tools.singleOrNull()
            val title = when {
                single != null && single.status.isNotBlank() ->
                    single.status + (single.progress?.let { " $it%" } ?: "")
                single != null -> when (single.toolName) {
                    "generate_image" -> "正在生成图片"
                    "generate_video" -> "正在生成视频"
                    else -> "正在执行 ${single.toolName}"
                }
                else -> "正在并行执行 ${tools.size} 个工具"
            }
            Text(
                title,
                fontSize = 12.sp, color = colors.onSurface, fontWeight = FontWeight.Medium,
            )
            Spacer(Modifier.width(10.dp))
            Text(
                if (single != null && single.toolName in setOf("generate_image", "generate_video")) {
                    val prompt = runCatching {
                        val obj = kotlinx.serialization.json.Json.parseToJsonElement(single.args) as? kotlinx.serialization.json.JsonObject
                        (obj?.get("prompt") as? kotlinx.serialization.json.JsonPrimitive)?.content
                    }.getOrNull()
                    prompt?.let { "提示词：${it.take(64)}" } ?: single.args.take(70)
                } else {
                    tools.joinToString("  ") { it.args.removePrefix("{").removeSuffix("}").take(70) }
                },
                fontSize = 10.5.sp, color = colors.onSurfaceVariant, fontFamily = if (single != null && single.toolName in setOf("generate_image", "generate_video")) FontFamily.Default else FontFamily.Monospace,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun SubagentStatusBar(controller: AppController, conversationId: String) {
    val colors = MaterialTheme.colorScheme
    val runningSubagents = controller.subagentRuns.filter {
        it.parentConversationId == conversationId && it.status == SubagentRunStatus.RUNNING
    }
    if (runningSubagents.isEmpty()) return
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 3.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        runningSubagents.take(4).forEach { run ->
            Row(
                Modifier.widthIn(max = desktopThreadWidth).fillMaxWidth().clip(RoundedCornerShape(10.dp))
                    .background(colors.surfaceContainerLow)
                    .border(1.dp, colors.outlineVariant.copy(alpha = 0.8f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TypingDots(alpha = 0.85f, label = "")
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "子智能体 ${run.typeName} · ${run.progress}" + (if (run.toolCount > 0) "（${run.toolCount} 次工具）" else ""),
                        fontSize = 12.sp, color = colors.onSurface, fontWeight = FontWeight.Medium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        run.task.take(90),
                        fontSize = 10.5.sp, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(8.dp))
                StudioButton("取消", compact = true, onClick = { controller.cancelSubagent(run.id) })
            }
        }
    }
}

/** 其他对话正在后台执行时，在当前对话输入区上方显示一条状态行，可一键切回。 */
@Composable
private fun BackgroundTaskBanner(controller: AppController) {
    val colors = MaterialTheme.colorScheme
    val runningId = controller.generatingConversationId ?: return
    val runningConv = controller.store.conversations.firstOrNull { it.id == runningId } ?: return
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.Center,
    ) {
        Row(
            Modifier.widthIn(max = if (controller.workspaceMode) desktopThreadWidth else 872.dp).fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(if (controller.workspaceMode) "后台任务运行中" else "正在回复", fontSize = 11.sp, color = colors.onSurfaceVariant)
            Spacer(Modifier.width(8.dp))
            Box(Modifier.width(1.dp).height(11.dp).background(colors.outlineVariant))
            Spacer(Modifier.width(8.dp))
            Text(
                runningConv.title.ifBlank { "未命名对话" },
                fontSize = 11.sp, color = colors.onSurface,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(10.dp))
            Text(
                "查看", fontSize = 11.sp, color = colors.primary,
                modifier = Modifier.clickable { controller.selectConversation(runningId) }
                    .padding(horizontal = 4.dp, vertical = 3.dp),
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
    val desktopUi = controller.workspaceMode
    var renameWorkspace by remember { mutableStateOf<WorkspaceConfig?>(null) }
    var deleteWorkspace by remember { mutableStateOf<WorkspaceConfig?>(null) }
    var moveConv by remember { mutableStateOf<Conversation?>(null) }
    var renameConv by remember { mutableStateOf<Conversation?>(null) }
    var archivedExpanded by remember { mutableStateOf(false) }
    var themeMenu by remember { mutableStateOf(false) }
    var showPirten by remember { mutableStateOf(false) }
    if (showPirten) {
        var key by remember(controller.store.activeId) { mutableStateOf("") }
        val project = if (controller.pirtenActive) controller.workspaceFor(controller.activeConversation()).path else controller.activeWorkspace().path
        var preparing by remember(project) { mutableStateOf(true) }
        var installError by remember(project) { mutableStateOf("") }
        LaunchedEffect(project) {
            try {
                checkNotNull(controller.pirtenBackend) { "当前平台不支持本机 Codex CLI" }.prepare(project.trim())
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                installError = if (e is IllegalStateException) e.message ?: "Codex CLI 不可用"
                    else "无法下载或安装 Codex CLI，请检查网络与磁盘空间后重新打开此入口"
            } finally {
                preparing = false
            }
        }
        val ready = !preparing && installError.isEmpty()
        val valid = ready && key.isNotBlank() && key.trim().none { it.isWhitespace() }
        fun open(create: Boolean) {
            controller.openPirten(key, create)
            showPirten = false
            onClose?.invoke()
        }
        AlertDialog(
            onDismissRequest = { showPirten = false },
            title = { Text("Pirten 编程 · 本机 Codex CLI") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("仅限可公开的小型个人项目。Pirten 会记录对话、代码和工具结果，用于训练及第三方商业授权。禁止提交工作项目、客户资料和凭据。")
                    Text("请确认已在 Pirten 授权。由本机 Codex CLI 执行和请求审批。交接后仍在此窗口继续，旧消息留在本机。")
                    if (controller.pirtenActive) {
                        val current = controller.activeConversation()
                        if (current.pirten == null && current.messages.isNotEmpty()) {
                            Text("旧版直连记录没有原生线程。下一条消息将启动 Codex 线程，不上传旧历史。")
                        } else if (current.pirten?.handoff?.isNotEmpty() == true) {
                            Text("交接已就绪，直接在原对话发送下一条消息。")
                        }
                    }
                    Text("项目目录  " + project)
                    if (preparing) Text("正在检查 Codex CLI，缺失时自动下载安装官方版本…")
                    if (installError.isNotEmpty()) Text(installError, color = colors.error)
                    Text("仅使用 OpenAI 分组密钥。Gemini 4 Neon 限 Gemini CLI 或 OpenCode。")
                    if (!controller.pirtenConnected) OutlinedTextField(
                        enabled = ready,
                        value = key, onValueChange = { key = it }, singleLine = true,
                        label = { Text("Pirten OpenAI 密钥 · 仅保留在内存") },
                        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (controller.pirtenActive) {
                        if (controller.pirtenConnected) {
                            TextButton(onClick = { controller.disconnectPirten(); showPirten = false }) {
                                Text("断开当前会话并移除密钥")
                            }
                        } else {
                            TextButton(enabled = valid, onClick = { open(false) }) { Text("恢复当前 Pirten 会话") }
                        }
                    }
                }
            },
            confirmButton = {
                if (controller.pirtenConnected) {
                    Button(enabled = ready, onClick = { showPirten = false }) { Text("继续当前对话") }
                } else if (!controller.pirtenActive) {
                    Button(enabled = valid, onClick = { open(true) }) { Text("新建 Pirten 会话") }
                }
            },
            dismissButton = { TextButton(onClick = { showPirten = false }) { Text("取消") } },
        )
    }
    val activeConvId = controller.store.activeId
    val touchMode = onClose != null

    Column(
        Modifier.fillMaxHeight()
            .then(if (touchMode) Modifier.statusBarsPadding().navigationBarsPadding() else Modifier)
    ) {
        if (desktopUi) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp).padding(top = 12.dp, bottom = 6.dp),
                verticalArrangement = Arrangement.spacedBy(1.dp)) {
                NavItem(AppIcons.NewChat, "新对话", "Ctrl N") { controller.newConversation(); onClose?.invoke() }
                NavItem(AppIcons.Search, "搜索对话", "Ctrl F") { controller.searchOpen = true; onClose?.invoke() }
                if (onOpenPalette != null) NavItem(AppIcons.Command, "命令面板", "Ctrl K", onOpenPalette)
                Spacer(Modifier.height(6.dp))
                NavItem(AppIcons.Terminal, "Pirten 编程", "临时") {
                    if (!controller.pirtenActive) {
                        controller.conversationsInWorkspace(controller.activeWorkspaceId())
                            .filter { !it.archived && it.id.startsWith("pirten_") }
                            .maxByOrNull { it.updatedAt }?.let { controller.selectConversation(it.id) }
                    }
                    showPirten = true
                }
                LocalWorkspaceView.current?.let { workspace ->
                    if (LocalDesktopGit.current != null) NavItem(AppIcons.Overview, "代码审查", "Ctrl Shift G") { workspace.toggle(DesktopSidePanel.GIT); onClose?.invoke() }
                    NavItem(AppIcons.Globe, "浏览器", "") { workspace.toggle(DesktopSidePanel.BROWSER); onClose?.invoke() }
                }
            }
        } else {
            // 移动端抽屉保留品牌抬头与主按钮。
            Row(
                Modifier.fillMaxWidth().padding(start = 18.dp, end = 12.dp, top = 16.dp, bottom = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BrandLogo(Modifier, 28.dp)
                Spacer(Modifier.width(10.dp))
                Text("YunRun", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface, letterSpacing = (-0.2).sp, modifier = Modifier.weight(1f))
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
        }

        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = if (desktopUi) 16.dp else 18.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                if (desktopUi) "项目" else "对话",
                fontSize = if (desktopUi) 12.sp else 11.sp, fontWeight = FontWeight.Medium,
                color = if (desktopUi) colors.onSurfaceVariant else colors.onSurfaceVariant.copy(alpha = 0.8f),
                modifier = Modifier.weight(1f),
            )
            if (desktopUi) {
                StudioIconButton(
                    icon = AppIcons.Add,
                    contentDescription = "新建工作区",
                    size = 26.dp,
                    onClick = { chooseProject(controller) },
                )
            }
        }
        val sidebar = rememberLazyListState()
        var folded by remember { mutableStateOf(emptySet<String>()) }
        val archived = controller.archivedConversations()
        val recent = if (desktopUi) controller.store.conversations.filterNot { it.archived } else controller.allConversations()
        val groups = if (desktopUi) recent.groupBy { controller.workspaceFor(it).id } else emptyMap()
        val activeArchive = archived.indexOfFirst { it.id == activeConvId }
        LaunchedEffect(activeConvId, activeWs, activeArchive >= 0) {
            if (activeArchive >= 0) archivedExpanded = true
            if (activeWs in folded) folded = folded - activeWs
            var index = 0
            if (desktopUi) {
                for (ws in workspaces) {
                    index++
                    if (ws.id in folded) continue
                    val conversations = groups[ws.id].orEmpty()
                    if (activeArchive < 0 && ws.id == activeWs) {
                        index += conversations.indexOfFirst { it.id == activeConvId }.coerceAtLeast(0)
                        break
                    }
                    index += conversations.size.coerceAtLeast(1)
                }
            } else {
                index = if (activeArchive >= 0) recent.size.coerceAtLeast(1) else recent.indexOfFirst { it.id == activeConvId }
            }
            if (activeArchive >= 0) index += 1 + activeArchive
            if (sidebar.layoutInfo.visibleItemsInfo.none { it.key == "conversation:$activeConvId" }) {
                sidebar.requestScrollToItem((index - 3).coerceAtLeast(0))
            }
        }
        fun LazyListScope.conversations(list: List<Conversation>) {
            if (list.isEmpty()) {
                item {
                    Text("暂无对话", fontSize = 11.sp, color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(start = if (desktopUi) 32.dp else 12.dp, top = 4.dp, bottom = 8.dp))
                }
            }
            items(list, key = { "conversation:${it.id}" }, contentType = { "conversation" }) { c ->
                ConversationRow(
                    controller = controller, conv = c, active = c.id == activeConvId,
                    onOpen = { controller.selectConversation(c.id); onClose?.invoke() },
                    onRename = { renameConv = c }, onMove = { moveConv = c },
                    allowMove = desktopUi, hoverActions = !touchMode,
                )
            }
        }
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth().padding(horizontal = 10.dp).touchDragScroll(sidebar),
            state = sidebar, verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            if (desktopUi) {
                workspaces.forEach { ws ->
                    val collapsed = ws.id in folded
                    item(key = "project:${ws.id}", contentType = "project") {
                        WorkspaceHeader(
                            controller = controller, workspace = ws, active = ws.id == activeWs,
                            collapsed = collapsed,
                            onFold = { folded = if (collapsed) folded - ws.id else folded + ws.id },
                            onNew = { folded = folded - ws.id; controller.newConversation(ws.id); onClose?.invoke() },
                            onSelect = { folded = folded - ws.id; controller.selectWorkspace(ws.id); onClose?.invoke() },
                            onRename = { renameWorkspace = ws }, onDelete = { deleteWorkspace = ws },
                            hoverActions = !touchMode,
                        )
                    }
                    if (!collapsed) conversations(groups[ws.id].orEmpty())
                }
            } else conversations(recent)

            if (archived.isNotEmpty()) {
                item(key = "archive") {
                    val archiveArrow by animateFloatAsState(
                        if (archivedExpanded) 0f else -90f,
                        spring(dampingRatio = 0.82f, stiffness = 520f), label = "archive_arrow",
                    )
                    Row(
                        Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(8.dp))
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
                }
                if (archivedExpanded) conversations(archived)
            }
        }

        if (!desktopUi) StudioDivider()
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier.weight(1f).clip(RoundedCornerShape(6.dp))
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
            GatewayStatusButton(controller) {
                controller.settingsOpen = true
                controller.settingsTab = "connection"
                onClose?.invoke()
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
private fun GatewayStatusButton(controller: AppController, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val indicator = when (controller.gatewayState) {
        GatewayConnectionState.ONLINE -> Color(0xFF7E9C82)
        GatewayConnectionState.CHECKING -> colors.onSurfaceVariant.copy(alpha = 0.55f)
        GatewayConnectionState.OFFLINE -> Color(0xFFC68073)
    }
    val label = when (controller.gatewayState) {
        GatewayConnectionState.ONLINE -> "在线"
        GatewayConnectionState.CHECKING -> "连接中"
        else -> "离线"
    }
    Row(
        Modifier.clip(RoundedCornerShape(6.dp))
            .background(if (hovered) colors.surfaceContainerHigh else Color.Transparent)
            .hoverable(interaction)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(indicator))
        Spacer(Modifier.width(5.dp))
        Text(label, fontSize = 11.sp, color = colors.onSurfaceVariant)
    }
}

@Composable
private fun WorkspaceHeader(
    controller: AppController,
    workspace: WorkspaceConfig,
    active: Boolean,
    collapsed: Boolean,
    onFold: () -> Unit,
    onNew: () -> Unit,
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
        if (hovered) colors.surfaceContainer else Color.Transparent,
        tween(140), label = "ws_bg",
    )
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp))
            .background(bg)
            .hoverable(interaction)
            .clickable(interactionSource = interaction, indication = null) { onSelect() }
            .padding(start = 2.dp, end = 4.dp, top = 5.dp, bottom = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(AppIcons.ChevronRight, if (collapsed) "展开项目" else "折叠项目",
            Modifier.size(19.dp).clickable(onClick = onFold).padding(3.dp).rotate(if (collapsed) 0f else 90f),
            tint = colors.onSurfaceVariant)
        Spacer(Modifier.width(4.dp))
        Icon(AppIcons.Folder, null, Modifier.size(15.dp), tint = if (active) colors.primary else colors.onSurfaceVariant)
        Spacer(Modifier.width(8.dp))
        Text(
            workspace.name, fontSize = 13.sp, fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
            color = if (active) colors.onSurface else colors.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
        )
        if (active || hovered || !hoverActions) StudioIconButton(AppIcons.Add, "在项目中新建对话", onNew, size = 24.dp)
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
    val running = controller.generatingConversationId == conv.id
    val interaction = remember(conv.id) { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val desktop = controller.workspaceMode
    val bg by animateColorAsState(
        when {
            active && desktop -> colors.surfaceContainerHigh
            (hovered || menu) && desktop -> colors.surfaceContainer
            active -> colors.surfaceContainer
            hovered -> colors.surfaceContainerLow
            else -> Color.Transparent
        },
        tween(140), label = "conv_bg",
    )
    Box(Modifier.fillMaxWidth().padding(start = if (desktop) 16.dp else 22.dp)) {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp))
                .background(bg)
                .hoverable(interaction)
                .clickable(interactionSource = interaction, indication = null) { onOpen() }
                .padding(start = 9.dp, end = 4.dp).padding(vertical = if (desktop) 6.dp else 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                conv.title, fontSize = if (desktop) 13.sp else 12.5.sp,
                fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
                color = if (active) colors.onSurface else colors.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            val stage = if (controller.workspaceMode) conv.currentRun()?.stage else null
            val queued = controller.queuedMessagesFor(conv.id).isNotEmpty()
            val state = when {
                running && controller.stopping -> "正在停止"
                running && stage == TaskStage.APPROVAL -> "待确认"
                running && controller.generationStatus == "连接中断，正在续传" -> "续传中"
                running -> "运行中"
                queued && controller.queuePaused -> "已暂停"
                queued -> "排队中"
                !active && stage?.resumable == true -> stage.label
                !active && conv.messages.lastOrNull()?.error != null ->
                    if (conv.messages.last().error == "已停止生成") "已停止" else "已中断"
                else -> null
            }
            if (state != null) {
                Text(
                    state, fontSize = 10.5.sp, maxLines = 1,
                    color = when {
                        running -> colors.primary
                        stage == TaskStage.REVIEW || stage == TaskStage.FAILED -> colors.error
                        else -> colors.onSurfaceVariant
                    },
                    modifier = Modifier.padding(end = 4.dp),
                )
            }
            Box(Modifier.size(22.dp), contentAlignment = Alignment.Center) {
                if (hovered || menu || !hoverActions) {
                    Icon(
                        AppIcons.More, "会话菜单", Modifier.size(14.dp).clip(RoundedCornerShape(4.dp))
                            .clickable { menu = true },
                        tint = colors.onSurfaceVariant,
                    )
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
private fun MobileTopBar(controller: AppController, conv: Conversation, onMenu: () -> Unit, onModels: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val mode = controller.composerMode
    val label = when {
        mode != "chat" -> controller.effectiveMediaModel(mode)?.id ?: "选择生成模型"
        controller.selectedModel.isBlank() && controller.gatewayRefreshing -> "正在获取模型"
        controller.config.defaultModel.isBlank() && controller.selectedModel.isNotBlank() -> "内置 · " + controller.selectedModel
        else -> controller.modelLabel(controller.selectedModel)
    }
    Row(Modifier.fillMaxWidth().height(58.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onMenu) { Icon(AppIcons.Menu, "打开会话列表", tint = colors.onSurface) }
        Column(Modifier.weight(1f).clickable(onClick = onModels).padding(horizontal = 5.dp, vertical = 4.dp)) {
            Text(
                if (conv.messages.isEmpty()) "YunRun" else conv.title,
                fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(label, fontSize = 12.sp, color = colors.onSurfaceVariant, modifier = Modifier.weight(1f, fill = false),
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(AppIcons.Expand, "选择模型", Modifier.padding(start = 4.dp).size(14.dp), tint = colors.onSurfaceVariant)
            }
        }
        if (mode == "chat") GenerationParamControl(controller, compact = true)
        IconButton(onClick = { controller.newConversation() }) { Icon(AppIcons.NewChat, "新建对话", tint = colors.onSurface) }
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
private fun DesktopModelControls(controller: AppController, manage: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val key = controller.activeChatModel
    val dark = colors.surface.luminance() < 0.5f
    val ink = if (dark) Color(0xFFF6F6F6) else colors.onSurface
    val muted = if (dark) Color(0xFF9B9D9F) else colors.onSurfaceVariant
    val panel = if (dark) Color(0xFF2C2E30) else colors.surface
    val options = controller.availableModelOptions()
    val model = modelDisplayName(options.firstOrNull { it.key == key }?.name ?: controller.modelLabel(key))
    val spec = controller.modelInfo(key)?.reasoning
    val levels = ModelMetaFormat.thinkingOptions(spec).sortedBy {
        when (it.first) { "auto" -> -2; "off" -> -1; else -> 0 }
    }
    val effort = controller.config.settings.generationFor(key).reasoningEffort
    val selected = levels.indexOfFirst { it.first == effort }.takeIf { it >= 0 }
        ?: levels.indexOfFirst { it.second == ModelMetaFormat.thinkingLabel(spec, effort) }.coerceAtLeast(0)
    var menu by remember(controller.store.activeId, key) { mutableStateOf("") }
    val close = { menu = "" }
    Box {
        ContextUsageChip(controller.contextUsage, expanded = menu == "usage") { menu = "usage" }
        if (menu == "usage") {
            Popup(
                alignment = Alignment.BottomEnd,
                offset = with(density) { IntOffset(6.dp.toPx().toInt(), (-16).dp.toPx().toInt()) },
                onDismissRequest = close,
                properties = PopupProperties(focusable = true),
            ) {
                ContextUsageDetails(controller.contextUsage, close)
            }
        }
    }
    Spacer(Modifier.width(3.dp))
    Box {
        val locked = controller.pirtenActive
        val chat = controller.composerMode == "chat"
        val label = when {
            locked -> if (controller.pirtenConnected) "Pirten · $model" else "Pirten · 已断开"
            !chat -> controller.effectiveMediaModel(controller.composerMode)?.id ?: "选择模型"
            else -> model
        }
        val adjustable = chat && !locked && levels.size > 1
        val hover = remember { MutableInteractionSource() }
        val hovered by hover.collectIsHoveredAsState()
        Row(Modifier.height(28.dp).clip(CircleShape).hoverable(hover)
            .background(if (hovered || menu.isNotEmpty()) {
                if (dark) Color(0xFF444547) else colors.surfaceContainerHigh
            } else Color.Transparent), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f, fill = false).fillMaxHeight().clickable(enabled = !locked, onClickLabel = "选择模型") {
                if (!chat || options.isEmpty()) manage() else menu = "models"
            }.padding(start = 9.dp, end = if (adjustable) 2.dp else 9.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(label, fontSize = 13.sp, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false).widthIn(max = 232.dp))
                if (!locked) Icon(AppIcons.Expand, null, Modifier.padding(start = 4.dp).size(13.dp), tint = muted)
            }
            if (adjustable) {
                Box(Modifier.fillMaxHeight().clickable(onClickLabel = "思考程度") { menu = "effort" }
                    .padding(start = 2.dp, end = 9.dp), contentAlignment = Alignment.Center) {
                    Text(levels[selected].second, Modifier.widthIn(max = 56.dp), fontSize = 12.sp, color = muted,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (menu == "models" || menu == "effort") {
            val gap = with(density) { 8.dp.roundToPx() }
            val position = remember(gap) {
                object : PopupPositionProvider {
                    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize,
                        layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
                        val x = anchorBounds.right - popupContentSize.width
                        val above = anchorBounds.top - gap - popupContentSize.height
                        val below = anchorBounds.bottom + gap
                        val y = if (above < gap && below + popupContentSize.height <= windowSize.height) below else above
                        return IntOffset(x.coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0)), y.coerceAtLeast(0))
                    }
                }
            }
            Popup(popupPositionProvider = position, onDismissRequest = close, properties = PopupProperties(focusable = true)) {
                val shape = RoundedCornerShape(16.dp)
                Column(Modifier.width(254.dp).shadow(8.dp, shape).clip(shape).background(panel)
                    .border(0.7.dp, ink.copy(alpha = 0.075f), shape)) {
                    if (menu == "models") {
                        Text("选择模型", Modifier.fillMaxWidth().clickable(onClickLabel = "管理模型") { close(); manage() }
                            .padding(start = 12.dp, top = 9.dp, bottom = 5.dp), color = muted,
                            fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.Medium)
                        val bound = controller.config.settings.agentEnabled &&
                            controller.agentForConversation(controller.activeConversation()).model.isNotBlank()
                        if (bound) Text("智能体已绑定模型，此处仅更改默认模型", Modifier.padding(horizontal = 12.dp),
                            fontSize = 11.sp, color = muted)
                        val duplicates = options.groupingBy { modelDisplayName(it.name) }.eachCount()
                        Column(Modifier.padding(horizontal = 4.dp).padding(bottom = 4.dp)
                            .heightIn(max = 258.dp).verticalScroll(rememberScrollState())) {
                            options.forEach { option ->
                                val interaction = remember(option.key) { MutableInteractionSource() }
                                val over by interaction.collectIsHoveredAsState()
                                val name = modelDisplayName(option.name)
                                Row(Modifier.fillMaxWidth().height(28.65.dp).clip(RoundedCornerShape(12.dp))
                                    .background(if (over) ink.copy(alpha = 0.08f) else Color.Transparent)
                                    .hoverable(interaction).clickable(interactionSource = interaction, indication = null) {
                                        controller.chooseModel(option.key)
                                        close()
                                    }.padding(start = 8.dp, end = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(if ((duplicates[name] ?: 0) > 1) "$name · ${option.provider}" else name,
                                        Modifier.weight(1f), color = ink, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    if (option.key == controller.selectedModel) {
                                        Icon(AppIcons.Check, "当前模型", Modifier.size(14.dp), tint = ink.copy(alpha = 0.82f))
                                    }
                                }
                            }
                        }
                    } else if (adjustable) {
                        ThinkingPanel(model, levels, selected, dark, muted, onModels = { menu = "models" },
                            onSettings = { close(); controller.settingsTab = "general"; controller.settingsOpen = true },
                            onSelect = { tier -> controller.updateCurrentModelGeneration { it.copy(reasoningEffort = tier) } })
                    }
                }
            }
        }
    }
}

private fun modelDisplayName(name: String): String {
    val match = Regex("""(?i)^gpt-(\d+(?:\.\d+)?)-(astra|terra|sol|luna)$""").matchEntire(name) ?: return name
    return "GPT-${match.groupValues[1]} " + match.groupValues[2].lowercase().replaceFirstChar { it.uppercase() }
}

@Composable
private fun ThinkingPanel(
    model: String, levels: List<Pair<String, String>>, selected: Int, dark: Boolean, muted: Color,
    onModels: () -> Unit, onSettings: () -> Unit, onSelect: (String) -> Unit,
) {
    var preview by remember(levels, selected) { mutableStateOf(selected) }
    val blue = Color(0xFF008BFF)
    val track = if (dark) Color(0xFF424445) else Color(0xFFE5E6E7)
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.fillMaxWidth().height(20.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.align(Alignment.CenterStart).size(20.dp).clickable(onClickLabel = "更多参数", onClick = onSettings)
                .padding(3.dp)) {
                val path = Path().apply {
                    moveTo(size.width * .59f, size.height * .05f)
                    lineTo(size.width * .13f, size.height * .58f)
                    lineTo(size.width * .45f, size.height * .58f)
                    lineTo(size.width * .37f, size.height * .95f)
                    lineTo(size.width * .88f, size.height * .39f)
                    lineTo(size.width * .55f, size.height * .39f)
                    close()
                }
                drawPath(path, muted, style = Stroke(1.1.dp.toPx(), join = StrokeJoin.Round))
            }
            Text(levels[preview].second, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                color = if (dark) Color(0xFF98D1FF) else Color(0xFF006BC2))
        }
        Row(Modifier.height(18.dp).clickable(onClick = onModels), verticalAlignment = Alignment.CenterVertically) {
            Text(model, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (dark) Color(0xFFB2B3B5) else muted, modifier = Modifier.weight(1f, fill = false))
            Icon(AppIcons.Expand, "选择模型", Modifier.size(11.dp).rotate(-90f), tint = muted)
        }
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth().height(28.dp), verticalAlignment = Alignment.CenterVertically) {
            Canvas(Modifier.weight(1f).fillMaxHeight().onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val step = when (event.key) {
                    Key.DirectionLeft -> -1
                    Key.DirectionRight -> 1
                    else -> return@onPreviewKeyEvent false
                }
                preview = (preview + step).coerceIn(levels.indices)
                onSelect(levels[preview].first)
                true
            }.focusable().pointerInput(levels, selected) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    val inset = 13.dp.toPx()
                    fun index(x: Float) = (((x - inset) / (size.width - 2 * inset).coerceAtLeast(1f))
                        .coerceIn(0f, 1f) * levels.lastIndex).roundToInt()
                    preview = index(down.position.x)
                    while (true) {
                        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        preview = index(change.position.x)
                        change.consume()
                        if (!change.pressed) {
                            onSelect(levels[preview].first)
                            break
                        }
                    }
                }
            }) {
                val inset = 13.dp.toPx()
                val step = (size.width - 2 * inset) / levels.lastIndex
                val thumb = Offset(inset + step * preview, center.y)
                drawLine(track, Offset(12.dp.toPx(), center.y), Offset(size.width - 12.dp.toPx(), center.y),
                    strokeWidth = 24.dp.toPx(), cap = StrokeCap.Round)
                drawLine(blue, Offset(12.dp.toPx(), center.y), thumb, strokeWidth = 24.dp.toPx(), cap = StrokeCap.Round)
                levels.indices.forEach { i ->
                    drawCircle(if (i <= preview) Color.White.copy(alpha = .35f) else muted.copy(alpha = .55f),
                        2.dp.toPx(), Offset(inset + step * i, center.y))
                }
                drawCircle(Color.White, 14.dp.toPx(), thumb)
            }
            Spacer(Modifier.width(8.dp))
            Box(Modifier.size(28.dp).clip(CircleShape).background(Color.White)
                .clickable(onClickLabel = levels.last().second) { onSelect(levels.last().first) }, contentAlignment = Alignment.Center) {
                Canvas(Modifier.size(16.dp)) {
                    val loop = Path().apply {
                        moveTo(center.x, center.y)
                        cubicTo(-size.width * .09f, -size.height * .12f, -size.width * .09f, size.height * 1.12f, center.x, center.y)
                        cubicTo(size.width * 1.09f, -size.height * .12f, size.width * 1.09f, size.height * 1.12f, center.x, center.y)
                    }
                    drawPath(loop, Color(0xFF646464), style = Stroke(1.dp.toPx()))
                }
            }
        }
    }
}

private fun mediaModeIcon(mode: String) = when (mode) {
    "image" -> AppIcons.Image
    "video" -> AppIcons.Video
    else -> AppIcons.Chat
}

/** 一体化对话下的生成参数设置：图片与视频参数在同一输入框内按需调整，不再切换生成入口。 */
@Composable
private fun MediaSettingsControl(controller: AppController, compact: Boolean) {
    val colors = MaterialTheme.colorScheme
    var show by remember { mutableStateOf(false) }
    var kind by remember { mutableStateOf("image") }
    ToolbarControl(expanded = show, onClick = { show = true }) {
        if (!compact) Icon(AppIcons.Spark, null, Modifier.size(13.dp), tint = colors.onSurfaceVariant)
        if (!compact) Spacer(Modifier.width(4.dp))
        Text("生成参数", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = colors.onSurface, maxLines = 1)
    }
    if (show) {
        StudioDialog(
            title = "生成参数",
            subtitle = "在对话中直接说「生成一张图片」或「生成一段视频」即可生成产物",
            onDismiss = { show = false },
            width = 400.dp,
            icon = AppIcons.Spark,
            footer = {
                Spacer(Modifier.weight(1f))
                StudioButton("完成", onClick = { show = false }, primary = true, compact = true)
            },
        ) {
            ParamChip("类型", if (kind == "image") "图片" else "视频", listOf("图片" to "image", "视频" to "video")) { kind = it }
            MediaParamEditor(controller, kind)
        }
    }
}

private fun videoDurationOptions(selected: Int, model: RemoteMediaModel): List<Int> {
    val min = model.minSeconds.takeIf { it > 0 } ?: 4
    val max = model.maxSeconds.takeIf { it > 0 } ?: 12
    val standard = listOf(4, 5, 6, 8, 10, 12).filter { it in min..max }.toMutableList()
    if (standard.isEmpty()) standard.addAll(min..max)
    if (selected in min..max && selected !in standard) standard.add(selected)
    return standard.sorted()
}

@Composable
private fun ParamChip(
    title: String,
    current: String,
    options: List<Pair<String, String>>,
    onSelect: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var menu by remember { mutableStateOf(false) }
    Box {
        ToolbarControl(expanded = menu, onClick = { menu = true }) {
            Text("$title $current", fontSize = 12.sp, color = colors.onSurfaceVariant, maxLines = 1)
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            Text(
                title,
                fontSize = 11.sp, color = colors.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
            )
            options.forEach { (label, value) ->
                val selected = label == current
                DropdownMenuItem(
                    text = {
                        Text(
                            label, fontSize = 13.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (selected) colors.primary else colors.onSurface,
                        )
                    },
                    trailingIcon = if (selected) {
                        { Icon(AppIcons.Check, null, Modifier.size(15.dp), tint = colors.primary) }
                    } else null,
                    onClick = {
                        menu = false
                        onSelect(value)
                    },
                )
            }
        }
    }
}

/** 简单选项组：options 为展示文案，回调直接回传选中的文案。 */
@Composable
private fun ParamOptionChip(
    title: String,
    current: String,
    options: List<String>,
    onSelect: (String) -> Unit,
) {
    ParamChip(title, current, options.map { it to it }, onSelect)
}

@Composable
private fun MediaParamEditor(controller: AppController, mode: String) {
    val colors = MaterialTheme.colorScheme
    val model = controller.effectiveMediaModel(mode) ?: return
    val ratios = model.aspectRatios.ifEmpty { listOf("1:1", "3:4", "4:3", "16:9", "9:16") }
    if (mode == "image") {
        ParamSectionLabel("画面比例")
        ChoiceGrid(ratios, controller.imageAspectRatio()) { controller.setImageAspectRatio(it) }
        ParamSectionLabel("画质")
        ChoiceGrid(model.sizes.ifEmpty { listOf("1K", "2K", "3K", "4K") }, controller.imageSize()) { controller.setImageSize(it) }
    } else {
        ParamSectionLabel("画面比例")
        ChoiceGrid(ratios, controller.videoAspectRatio()) { controller.setVideoAspectRatio(it) }
        ParamSectionLabel("清晰度")
        ChoiceGrid(model.sizes.ifEmpty { listOf("720P", "1080P", "1K", "2K") }, controller.videoSize()) { controller.setVideoSize(it) }
        val selectedSeconds = controller.videoSeconds()
        ParamSectionLabel("时长")
        ChoiceGrid(
            videoDurationOptions(selectedSeconds, model).map { "${it}s" },
            "${selectedSeconds}s",
        ) { label ->
            controller.setVideoSeconds(label.removeSuffix("s").toIntOrNull() ?: selectedSeconds)
        }
    }
}

@Composable
private fun ParamSectionLabel(text: String) {
    Text(
        text,
        fontSize = 11.sp,
        fontWeight = FontWeight.Medium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 4.dp),
    )
}

@Composable
private fun ChoiceGrid(options: List<String>, selected: String, columns: Int = 4, onSelect: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        options.chunked(columns).forEach { rowItems ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                rowItems.forEach { option ->
                    val isSelected = option == selected
                    Box(
                        Modifier.weight(1f).height(36.dp).clip(RoundedCornerShape(10.dp))
                            .background(if (isSelected) colors.primary.copy(alpha = 0.14f) else colors.surfaceContainerHigh)
                            .border(1.dp, if (isSelected) colors.primary.copy(alpha = 0.7f) else colors.outlineVariant, RoundedCornerShape(10.dp))
                            .clickable { onSelect(option) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            option,
                            fontSize = 12.5.sp,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (isSelected) colors.primary else colors.onSurface,
                            maxLines = 1,
                        )
                    }
                }
                repeat((columns - rowItems.size).coerceAtLeast(0)) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

/** 思考程度快捷选择：点开直接切换当前模型支持的真实档位，无需进入设置页。 */
@Composable
private fun GenerationParamControl(controller: AppController, compact: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val modelKey = controller.activeChatModel
    val info = controller.modelInfo(modelKey)
    val isAuto = modelKey == "auto"
    val spec = if (isAuto) null else info?.reasoning
    val gen = controller.config.settings.generationFor(modelKey)
    val options = if (isAuto) listOf(
        "auto" to "自动（均衡）",
        "low" to "低 · 更快出字",
        "medium" to "中 · 均衡",
        "high" to "高 · 更深入",
        "off" to "关闭思考",
    ) else ModelMetaFormat.thinkingOptions(spec)
    val label = when {
        isAuto -> if (gen.reasoningEffort.isBlank() || gen.reasoningEffort == "auto") "自动" else ModelMetaFormat.thinkingLabel(null, gen.reasoningEffort)
        spec != null && (!spec.supported || spec.style == "none") -> "不支持"
        spec != null && (spec.style == "always" || (spec.style == "switch" && !spec.canDisable)) -> "常开"
        else -> ModelMetaFormat.thinkingLabel(spec, gen.reasoningEffort)
    }
    val normalizedSelected = when {
        gen.reasoningEffort.isBlank() || gen.reasoningEffort == "auto" -> "auto"
        gen.reasoningEffort == "none" || gen.reasoningEffort == "off" -> "off"
        !isAuto && spec?.style == "switch" -> "high"
        else -> gen.reasoningEffort
    }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val bg by animateColorAsState(if (hovered) colors.surfaceContainerHigh else Color.Transparent, tween(140), label = "param_bg")
    var menu by remember(modelKey) { mutableStateOf(false) }
    val openSettings = {
        controller.settingsTab = if (isAuto && controller.workspaceMode) "autoroute" else "general"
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
            if (compact) {
                Icon(AppIcons.Tune, "思考 $label", Modifier.size(if (controller.workspaceMode) 17.dp else 22.dp), tint = colors.onSurfaceVariant)
            } else {
                Icon(AppIcons.Tune, null, Modifier.size(14.dp), tint = colors.onSurfaceVariant)
                Spacer(Modifier.width(4.dp))
                Text("思考 $label", fontSize = 12.sp, color = colors.onSurfaceVariant, maxLines = 1)
            }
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
private fun AgentControl(controller: AppController, small: Boolean, tight: Boolean) {
    val colors = MaterialTheme.colorScheme
    val settings = controller.config.settings
    val conv = controller.activeConversation()
    val current = controller.agentForConversation(conv)
    val agents = controller.agents()
    var menu by remember { mutableStateOf(false) }
    Box {
        ToolbarControl(expanded = menu, onClick = { menu = true }) {
            if (settings.agentEnabled) {
                if (!tight) {
                    Text(current.name, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = colors.onSurface,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = if (small) 76.dp else 112.dp))
                } else {
                    Text("助手", fontSize = 12.sp, color = colors.onSurfaceVariant)
                }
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
        }
    }
}

/** Codex 风格权限入口：请求审批 / 代我审批 / 完全访问，附带完全访问风险提示。 */
@Composable
private fun PermissionControl(controller: AppController) {
    val colors = MaterialTheme.colorScheme
    val settings = controller.config.settings
    val mode = settings.agentAccessMode
    var menu by remember { mutableStateOf(false) }
    var warnFull by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val label = when (mode) {
        AgentAccessMode.AUTO -> "允许完全访问"
        AgentAccessMode.REVIEW -> "代我审批"
        AgentAccessMode.ASK -> "请求审批"
        AgentAccessMode.READ_ONLY -> "只读"
    }
    Box {
        Row(
            Modifier.clip(RoundedCornerShape(7.dp))
                .background(if (hovered || menu) colors.surfaceContainerHigh else Color.Transparent)
                .hoverable(interaction)
                .clickable(interactionSource = interaction, indication = null) { menu = true }
                .padding(horizontal = 8.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(6.dp).clip(CircleShape).background(
                if (mode == AgentAccessMode.AUTO) Color(0xFFC4685E) else colors.primary
            ))
            Spacer(Modifier.width(5.dp))
            Text(label, fontSize = 12.sp, fontFamily = appSansFont(), color = colors.onSurface, maxLines = 1)
            Spacer(Modifier.width(2.dp))
            Icon(AppIcons.Expand, null, Modifier.size(11.dp), tint = colors.onSurfaceVariant)
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(
                text = {
                    Column {
                        Text("请求批准", fontSize = 13.sp, fontWeight = if (mode == AgentAccessMode.ASK) FontWeight.SemiBold else FontWeight.Normal)
                        Text("仅对检测到的风险操作请求批准", fontSize = 10.5.sp, color = colors.onSurfaceVariant)
                    }
                },
                trailingIcon = if (mode == AgentAccessMode.ASK) {
                    { Icon(AppIcons.Check, null, Modifier.size(15.dp), tint = colors.primary) }
                } else null,
                onClick = {
                    menu = false
                    controller.updateSettings(settings.copy(agentAccessMode = AgentAccessMode.ASK))
                },
            )
            DropdownMenuItem(
                text = {
                    Column {
                        Text("代我审批", fontSize = 13.sp, fontWeight = if (mode == AgentAccessMode.REVIEW) FontWeight.SemiBold else FontWeight.Normal)
                        Text("审查模型自动放行低风险操作，高风险仍逐次确认", fontSize = 10.5.sp, color = colors.onSurfaceVariant)
                    }
                },
                trailingIcon = if (mode == AgentAccessMode.REVIEW) {
                    { Icon(AppIcons.Check, null, Modifier.size(15.dp), tint = colors.primary) }
                } else null,
                onClick = {
                    menu = false
                    controller.updateSettings(settings.copy(agentAccessMode = AgentAccessMode.REVIEW))
                },
            )
            DropdownMenuItem(
                text = {
                    Column {
                        Text("完全访问权限", fontSize = 13.sp, fontWeight = if (mode == AgentAccessMode.AUTO) FontWeight.SemiBold else FontWeight.Normal,
                            color = Color(0xFFC47D54))
                        Text("可不受限制地访问互联网和你电脑上的任何文件", fontSize = 10.5.sp, color = colors.onSurfaceVariant)
                    }
                },
                trailingIcon = if (mode == AgentAccessMode.AUTO) {
                    { Icon(AppIcons.Check, null, Modifier.size(15.dp), tint = colors.primary) }
                } else null,
                onClick = {
                    menu = false
                    controller.updateSettings(settings.copy(agentAccessMode = AgentAccessMode.AUTO))
                    warnFull = true
                },
            )
            Box(Modifier.fillMaxWidth().height(1.dp).background(colors.outlineVariant.copy(alpha = 0.7f)))
            DropdownMenuItem(
                text = { Text("只读模式", fontSize = 12.5.sp) },
                trailingIcon = if (mode == AgentAccessMode.READ_ONLY) {
                    { Icon(AppIcons.Check, null, Modifier.size(15.dp), tint = colors.primary) }
                } else null,
                onClick = {
                    menu = false
                    controller.updateSettings(settings.copy(agentAccessMode = AgentAccessMode.READ_ONLY))
                },
            )
        }
    }
    if (warnFull) {
        StudioDialog(
            title = "权限已切换",
            onDismiss = { warnFull = false },
            width = 360.dp,
            icon = AppIcons.Shield,
            footer = {
                Spacer(Modifier.weight(1f))
                StudioButton("关闭", onClick = { warnFull = false }, compact = true)
            },
        ) {
            Text(
                "当前权限为允许完全访问，请注意数据安全，建议执行可信任的任务。",
                fontSize = 13.sp, color = colors.onSurface,
            )
            Row(Modifier.fillMaxWidth().clickable {
                controller.updateSettings(controller.config.settings.copy(agentAccessMode = AgentAccessMode.ASK))
                warnFull = false
            }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("允许完全访问", fontSize = 13.5.sp, modifier = Modifier.weight(1f), color = colors.onSurface)
                Box(Modifier.width(38.dp).height(21.dp).clip(CircleShape).background(Color(0xFFC4685E)),
                    contentAlignment = Alignment.CenterEnd) {
                    Box(Modifier.size(15.dp).padding(2.dp).clip(CircleShape).background(Color.White))
                }
            }
        }
    }
}

@Composable
private fun MessageList(
    controller: AppController,
    conv: Conversation,
    modifier: Modifier = Modifier,
    gutter: Dp = 16.dp,
) {
    val draft = controller.draftFor(conv.id)
    val listState = remember(draft) { draft.attachList() }
    val rows = remember(conv.messages) {
        val groups = mutableListOf<MutableList<ChatMessage>>()
        for (message in conv.messages) {
            if (message.role == Role.ASSISTANT && message.toolCalls.isNotEmpty() &&
                message.reasoning.isBlank() && message.content.isBlank() && message.error == null) continue
            val last = groups.lastOrNull()?.lastOrNull()
            val group = message.role == Role.TOOL && message.toolReceipt?.readOnly == true && message.toolOk &&
                message.stepId.isNotBlank() && last?.role == Role.TOOL && last.stepId == message.stepId &&
                last.toolReceipt?.readOnly == true && last.toolOk
            if (group) groups.last().add(message) else groups.add(mutableListOf(message))
        }
        groups
    }
    val last = conv.messages.lastOrNull()
    val observer = remember(draft) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y > 0f) draft.follow = false
                return Offset.Zero
            }
        }
    }
    LaunchedEffect(listState) {
        snapshotFlow { listState.canScrollForward to listState.isScrollInProgress }.collect { (canScroll, moving) ->
            if (!canScroll && !moving && listState.layoutInfo.totalItemsCount > 0) draft.follow = true
        }
    }
    val viewport by remember(listState) { derivedStateOf { listState.layoutInfo.viewportSize } }
    LaunchedEffect(draft, draft.follow, viewport, conv.messages.size, last?.content?.length, last?.reasoning?.length, last?.error) {
        if (draft.follow && conv.messages.isNotEmpty() && !listState.isScrollInProgress) {
            listState.requestScrollToItem(rows.size)
        }
    }
    if (conv.messages.isEmpty()) {
        if (controller.workspaceMode) {
            Spacer(modifier)
        } else {
            MobileEmptyState(modifier, draft::insertText)
        }
    } else {
        Box(modifier.fillMaxWidth()) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize().nestedScroll(observer).touchDragScroll(listState) { dy ->
                    if (dy > 0f) draft.follow = false
                },
                contentPadding = if (controller.workspaceMode) PaddingValues(start = gutter, end = gutter, top = 24.dp, bottom = 20.dp)
                    else PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 44.dp),
                verticalArrangement = Arrangement.spacedBy(if (controller.workspaceMode) 22.dp else 20.dp),
            ) {
                items(rows, key = { it.first().id }) { group ->
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                        Column(Modifier.widthIn(max = if (controller.workspaceMode) desktopThreadWidth else 872.dp).fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            var expanded by remember(group.first().id) { mutableStateOf(false) }
                            if (group.size > 1) TextButton(onClick = { expanded = !expanded }) {
                                Text("${group.size} 项只读操作  ·  " + if (expanded) "收起" else "查看结果", fontSize = 12.sp)
                            }
                            if (group.size == 1 || expanded) group.forEach { msg ->
                                key(msg.id) { MessageItem(controller, conv, msg, draft) }
                            }
                        }
                    }
                }
                item { Spacer(Modifier.height(10.dp)) }
            }
            if (!draft.follow && listState.canScrollForward) {
                Row(
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.94f))
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(999.dp))
                        .clickable { draft.follow = true }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(AppIcons.Expand, null, Modifier.size(13.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("回到最新", fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurface)
                }
            }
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
        "02", "实现一项改动", "定位相关代码，完成修改并运行检查",
        "请按下面的需求修改项目，运行相关测试，说明变更文件和验证结果。\n",
    ),
    SuggestionItem(
        "03", "审阅项目代码", "按文件指出可能导致错误的逻辑和缺少的验证",
        "先只读检查以下代码，按影响程度列出问题、文件位置和验证方法。\n",
    ),
    SuggestionItem(
        "04", "生成图片或视频", "直接在对话里产出媒体文件",
        "生成一张电影感画面：雨夜霓虹街道，人物撑着透明雨伞，冷暖光影对比",
    ),
)

private val mobileSuggestions = listOf(
    SuggestionItem("01", "把一段话改得更自然", "", "帮我把下面这段话改得更自然，保留原意。\n"),
    SuggestionItem("02", "从照片里提取文字", "", "请按原来的顺序整理图片里的文字，看不清的地方请标出来。"),
    SuggestionItem("03", "生成图片或视频", "", "生成一张治愈系插画：窗边晒太阳的橘猫，暖色阳光，手绘水彩质感"),
)

private fun chooseProject(controller: AppController) {
    when (val result = pickDirectoryDialog("选择项目文件夹")) {
        is PickDirectoryResult.Picked -> controller.createWorkspace(result.path)
        is PickDirectoryResult.Failed -> controller.notice = "无法打开目录选择器 · " + result.message
        PickDirectoryResult.Unsupported -> controller.notice = "无法在这里选择文件夹"
        PickDirectoryResult.Cancelled -> Unit
    }
}

@Composable
private fun DesktopEmptyState(
    controller: AppController, modifier: Modifier, draft: ConversationDraft, onOpenModels: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val settings = controller.config.settings
    val mode = controller.composerMode
    val project = mode == "chat" && settings.agentEnabled
    val suggestions = when {
        !project -> mobileSuggestions
        settings.agentAccessMode == AgentAccessMode.READ_ONLY -> emptySuggestions.filterNot { it.index == "02" }
        else -> emptySuggestions
    }
    val heading = if (project) "开始新任务" else "开始新对话"
    val input = LocalComposerFocus.current
    BoxWithConstraints(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val height = maxHeight
        val small = height < 440.dp || maxWidth < 540.dp
        val columns = when {
            maxWidth >= 540.dp -> suggestions.size
            suggestions.size == 4 -> 2
            maxWidth >= 448.dp -> 3
            else -> 1
        }
        val withReference = draft.value.text.length > 120 || draft.attachments.isNotEmpty()
        val emptyScroll = rememberScrollState()
        Column(
            Modifier.widthIn(max = desktopThreadWidth).fillMaxWidth().verticalScroll(emptyScroll).touchDragScroll(emptyScroll)
                .padding(top = if (small) 10.dp else 20.dp, bottom = if (small) 10.dp else 64.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (!withReference && height >= 310.dp) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    BrandLogo(size = if (small) 26.dp else 32.dp)
                    Text(heading, fontSize = if (small) 22.sp else 27.sp, fontWeight = FontWeight.SemiBold,
                        color = colors.onSurface, letterSpacing = (-.4).sp)
                }
                if (mode == "chat") {
                    Spacer(Modifier.height(6.dp))
                    WorkspaceAction(AppIcons.Folder, controller.activeWorkspace().name) { chooseProject(controller) }
                }
                Spacer(Modifier.height(if (small) 12.dp else 20.dp))
            }
            key(draft) {
                DesktopComposer(controller, false, draft, onOpenModels)
            }
            if (!withReference && height >= 320.dp) {
                Spacer(Modifier.height(if (small) 10.dp else 16.dp))
                suggestions.chunked(columns).forEach { group ->
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        group.forEach { item ->
                            val icon = when {
                                project && item.index == "01" -> AppIcons.Search
                                project && item.index == "03" -> AppIcons.Overview
                                !project && item.index == "02" -> AppIcons.Camera
                                item.index == "04" || (!project && item.index == "03") -> AppIcons.Image
                                else -> AppIcons.Edit
                            }
                            WorkspaceAction(icon, item.title) {
                                draft.insertText(item.prompt)
                                input?.requestFocus()
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MobileEmptyState(modifier: Modifier, onSuggestion: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val items = mobileSuggestions
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Column(
            Modifier.widthIn(max = 480.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 28.dp, vertical = 24.dp),
        ) {
            BrandLogo(size = 50.dp)
            Spacer(Modifier.height(18.dp))
            Text(
                "今天想聊点什么？",
                fontSize = 26.sp, lineHeight = 35.sp, fontWeight = FontWeight.SemiBold, fontFamily = appDisplayFont(),
                color = colors.onSurface,
            )
            Spacer(Modifier.height(24.dp))
            items.forEach { item ->
                Box(Modifier.fillMaxWidth().height(1.dp).background(colors.outlineVariant))
                Row(
                    Modifier.fillMaxWidth().clickable { onSuggestion(item.prompt) }.padding(vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(item.title, fontSize = 15.sp, lineHeight = 22.sp, color = colors.onSurface, modifier = Modifier.weight(1f))
                    Icon(AppIcons.Forward, "填入输入框", Modifier.size(17.dp), tint = colors.primary)
                }
            }
        }
    }
}

@Composable
private fun MessageItem(controller: AppController, conv: Conversation, msg: ChatMessage, draft: ConversationDraft) {
    var confirmAction by remember(msg.id) { mutableStateOf<String?>(null) }
    var editing by remember(msg.id) { mutableStateOf(false) }
    when (msg.role) {
        Role.USER -> {
            val colors = MaterialTheme.colorScheme
            val desktop = controller.workspaceMode
            val editable = !msg.guidance && controller.generatingConversationId != conv.id
            val composerFocus = LocalComposerFocus.current
            Column(
                Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(if (desktop) 4.dp else 6.dp),
            ) {
                if (msg.guidance) {
                    Row(
                        Modifier.padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(Modifier.width(2.dp).height(11.dp).clip(RoundedCornerShape(1.dp)).background(colors.primary))
                        Text(if (msg.stepId.isBlank()) "引导 · 待应用" else "引导 · 已提交", fontSize = 10.5.sp, fontWeight = FontWeight.Medium, color = colors.primary)
                    }
                }
                if (msg.mediaMode.isNotBlank()) {
                    Row(
                        Modifier.padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(mediaModeIcon(msg.mediaMode), null, tint = colors.onSurfaceVariant, modifier = Modifier.size(12.dp))
                        Text(
                            if (msg.mediaMode == "video") "生成视频" else "生成图片",
                            fontSize = 10.5.sp, color = colors.onSurfaceVariant,
                        )
                    }
                }
                if (msg.attachments.isNotEmpty()) {
                    val images = msg.attachments.filter { it.kind == "image" }
                    val files = msg.attachments.filter { it.kind != "image" }
                    if (images.isNotEmpty()) {
                        Row(
                            Modifier.widthIn(max = 560.dp).horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            images.forEach { UserAttachmentImage(it) }
                        }
                    }
                    files.forEach { UserAttachmentFile(it) }
                }
                if (msg.content.isNotBlank()) {
                    Box(
                        Modifier.padding(start = if (desktop) 28.dp else 0.dp)
                            .widthIn(max = 560.dp).clip(RoundedCornerShape(if (desktop) 14.dp else 10.dp))
                            .background(if (desktop) colors.surfaceContainer else colors.surfaceContainerHigh)
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                    ) {
                        Text(msg.content, fontSize = if (desktop) 15.sp else 14.5.sp,
                            lineHeight = if (desktop) 24.sp else 23.sp, color = colors.onSurface)
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(if (desktop) 3.dp else 6.dp),
                ) {
                    if (msg.content.isNotBlank()) CopyChip(msg.content)
                    if (editable) MediaActionChip("编辑", AppIcons.Edit) { editing = true }
                    if (desktop && msg.error == null) BranchAction { controller.forkConversation(msg.id) }
                    if (desktop && editable) {
                        var menu by remember(msg.id) { mutableStateOf(false) }
                        Box {
                            StudioIconButton(AppIcons.More, "更多消息操作", { menu = true }, size = 28.dp)
                            DropdownMenu(menu, { menu = false }, containerColor = colors.surface) {
                                DropdownMenuItem(text = { Text("回退到此处", fontSize = 13.sp) },
                                    leadingIcon = { Icon(AppIcons.Back, null, Modifier.size(15.dp)) },
                                    onClick = { menu = false; confirmAction = "rewind" })
                                DropdownMenuItem(text = { Text("删除消息", fontSize = 13.sp, color = colors.error) },
                                    leadingIcon = { Icon(AppIcons.Delete, null, Modifier.size(15.dp), tint = colors.error) },
                                    onClick = { menu = false; confirmAction = "delete" })
                            }
                        }
                    } else if (editable) {
                        MediaActionChip("回退", AppIcons.Back) { confirmAction = "rewind" }
                        MediaActionChip("删除", AppIcons.Delete, tint = colors.error) { confirmAction = "delete" }
                    }
                }
            }
            if (confirmAction == "rewind") {
                ConfirmDialog(
                    title = "回退到这条提问之前？",
                    message = "将删除这条提问及其之后的所有消息，并把原文放回输入框。",
                    confirmLabel = "回退",
                    danger = true,
                    onDismiss = { confirmAction = null },
                    onConfirm = {
                        if (controller.rewindUserMessage(conv.id, msg.id)) {
                            draft.value = TextFieldValue(msg.content, TextRange(msg.content.length))
                            composerFocus?.requestFocus()
                        }
                    },
                )
            }
            if (confirmAction == "delete") {
                ConfirmDialog(
                    title = "删除这条提问？",
                    message = "将删除这条提问及其本轮回复，更早的对话会保留。",
                    confirmLabel = "删除",
                    danger = true,
                    onDismiss = { confirmAction = null },
                    onConfirm = { controller.deleteUserMessage(conv.id, msg.id) },
                )
            }
            if (editing) {
                TextInputDialog(
                    title = "编辑提问",
                    initial = msg.content,
                    placeholder = "消息内容",
                    confirmLabel = "保存并重新发送",
                    onDismiss = { editing = false },
                    onConfirm = { text ->
                        editing = false
                        controller.editUserMessage(conv.id, msg.id, text)
                    },
                )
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
    val shape = RoundedCornerShape(10.dp)
    val bitmap = rememberThumbBitmap(image.imageBase64, maxDimPx = 600)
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
    val shape = RoundedCornerShape(8.dp)
    Row(
        Modifier.widthIn(max = 320.dp).clip(shape).background(colors.surfaceContainerLow)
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
    var liveNowMs by remember(msg.id) { mutableStateOf(nowMillis()) }
    LaunchedEffect(generating, msg.id) {
        if (generating) {
            while (true) {
                liveNowMs = nowMillis()
                delay(250)
            }
        } else {
            liveNowMs = nowMillis()
        }
    }
    val liveDurationMs = when {
        !generating -> msg.generationDurationMs
        msg.generationStartedAtMs > 0L -> (liveNowMs - msg.generationStartedAtMs).coerceAtLeast(0L)
        else -> msg.generationDurationMs
    }
    val liveSpeed = if (generating) {
        msg.usage?.completionTokens?.takeIf { it > 0 }?.let { tokens ->
            liveDurationMs.takeIf { it >= 300L }?.let { tokens * 1000.0 / it }
        }
    } else generationSpeedTokensPerSecond(msg)
    // 回复不再带重复的头像与品牌名，直接以正文列呈现；模型、速度、耗时与用量信息收进底部元信息行。
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (msg.reasoning.isNotBlank()) {
            ReasoningPanel(msg.reasoning, thinking = generating && msg.content.isBlank(), startedAtMs = msg.generationStartedAtMs)
        }
        if (msg.mediaMode.isNotBlank()) {
            if (msg.media.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    msg.media.forEachIndexed { index, media ->
                        GeneratedMediaCard(controller, conv.id, msg.id, index, media)
                    }
                }
            }
            if (msg.mediaStatus == "queued" || msg.mediaStatus == "in_progress") {
                MediaProgressCard(msg)
            }
            if (msg.mediaStatus == "canceled" && msg.media.isEmpty()) {
                Text("已取消生成", fontSize = 12.sp, color = colors.onSurfaceVariant)
            }
        }
        if (msg.content.isNotBlank()) {
            MarkdownContent(msg.content, cacheKey = msg.id)
        } else if (generating && msg.error == null && msg.mediaMode.isBlank()) {
            val phase = when {
                controller.stopping -> "正在停止"
                msg.reasoning.isNotBlank() && controller.generationStatus != "连接中断，正在续传" -> "正在思考"
                else -> controller.generationStatus.ifBlank { "准备上下文" }
            }
            TypingDots(label = phase)
        }

        if (msg.error != null) ReplyFailure(controller, conv, msg, isLast)
        if (msg.content.isNotBlank() || msg.usage != null || msg.media.isNotEmpty() || generating) {
            val meta = buildList {
                if (msg.model.isNotBlank()) add(msg.model)
                if (msg.mediaMode.isBlank()) {
                    if (controller.workspaceMode && liveSpeed != null) add("${formatTokensPerSecond(liveSpeed)} tok/s")
                    if (generating) {
                        if (msg.content.isNotEmpty()) {
                            if (controller.stopping) add("正在停止")
                            else if (controller.generationStatus == "连接中断，正在续传") add(controller.generationStatus)
                        }
                        if (liveDurationMs > 0L) add(formatDurationMs(liveDurationMs))
                    } else if (msg.generationDurationMs > 0L) {
                        add(formatDurationMs(msg.generationDurationMs))
                        if (controller.workspaceMode) msg.firstDeltaMs?.takeIf { it > 0L }?.let { add("首段 " + formatDurationMs(it)) }
                    }
                }
                if (controller.workspaceMode) msg.usage?.let { if (it.totalTokens > 0) add("${it.totalTokens} tokens") }
            }.joinToString("  ·  ")
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (meta.isNotBlank()) {
                    Text(
                        meta,
                        fontSize = if (controller.workspaceMode) 11.sp else 10.5.sp,
                        fontFamily = appMonoFont(),
                        color = if (controller.workspaceMode) colors.onSurfaceVariant else colors.onSurfaceVariant.copy(alpha = 0.68f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
                if (controller.workspaceMode && !generating && msg.error == null && msg.toolCalls.isEmpty()) {
                    BranchAction { controller.forkConversation(msg.id) }
                }
                if (msg.content.isNotBlank()) CopyChip(msg.content)
                if (isLast && !generating && controller.generatingConversationId == null && msg.error == null &&
                    conv.currentRun()?.stage?.resumable != true) {
                    Row(
                        Modifier.clip(RoundedCornerShape(5.dp)).clickable { controller.retryLast() }
                            .padding(horizontal = 4.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(AppIcons.Refresh, null, Modifier.size(13.dp), tint = colors.onSurfaceVariant.copy(alpha = 0.8f))
                        Spacer(Modifier.width(4.dp))
                        Text("重新生成", fontSize = 11.sp, color = colors.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

internal fun replyProblem(error: String, partial: Boolean): String {
    val text = error.lowercase()
    val timeout = "首段" in text || "超时" in text || "timeout" in text || "timed out" in text
    val quota = "insufficient user quota" in text || "余额不足" in text || "quota_exceeded" in text
    val offline = "reset" in text || "连接中断" in text || "续传" in text || "断开" in text || "断流" in text
    return when {
        error == "已停止生成" -> if (partial) "已停止，已保留收到的内容" else "已停止"
        partial && (timeout || offline) -> "回复中断，已保留收到的内容"
        quota && timeout -> "候选模型响应超时，部分上游额度不足"
        quota -> "上游额度不足，请检查渠道或切换模型"
        offline -> "连接中断，未收到完整回复"
        timeout -> if ("首段" in text) "等待模型首段超时" else "等待模型响应超时"
        else -> error.lineSequence().firstOrNull()?.take(100)?.ifBlank { "请求未完成" } ?: "请求未完成"
    }
}

@Composable
private fun ReplyFailure(controller: AppController, conv: Conversation, msg: ChatMessage, isLast: Boolean) {
    val error = msg.error ?: return
    val colors = MaterialTheme.colorScheme
    val stopped = error == "已停止生成"
    val partial = msg.content.isNotEmpty() || msg.reasoning.isNotEmpty()
    val title = remember(error, partial) { replyProblem(error, partial) }
    var showDetails by remember(msg.id) { mutableStateOf(false) }
    val run = conv.currentRun()
    val muted = stopped || !isLast
    val tint = if (muted) colors.onSurfaceVariant else colors.error
    Column(Modifier.fillMaxWidth().background(if (muted) Color.Transparent else colors.errorContainer.copy(alpha = .24f),
        RoundedCornerShape(8.dp)).padding(horizontal = if (muted) 0.dp else 12.dp, vertical = 5.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, color = tint, fontSize = 12.5.sp, lineHeight = 19.sp, modifier = Modifier.weight(1f))
            if (!stopped && (title != error || msg.attempts > 0 || msg.requestId.isNotBlank())) {
                Text(if (showDetails) "收起" else "详情", color = colors.onSurfaceVariant, fontSize = 12.sp,
                    modifier = Modifier.clickable { showDetails = !showDetails }.padding(vertical = 8.dp))
            }
            if (isLast && controller.generatingConversationId == null && run == null) {
                TextButton(onClick = { controller.retryLast() }) {
                    Text(if (partial) "重新生成" else "重试", color = colors.primary, fontSize = 12.sp)
                }
            }
        }
        if (showDetails) {
            val details = buildList {
                if (msg.attempts > 0) add("尝试 ${msg.attempts} 次")
                if (msg.firstDeltaMs != null) add("首段 " + formatDurationMs(msg.firstDeltaMs))
                if (msg.requestId.isNotBlank()) add("请求 " + msg.requestId)
            }.joinToString("  ·  ")
            androidx.compose.foundation.text.selection.SelectionContainer {
                Text(listOf(details, error).filter { it.isNotBlank() }.joinToString("\n"), color = colors.onSurfaceVariant,
                    fontFamily = appMonoFont(), fontSize = 11.5.sp, lineHeight = 18.sp, modifier = Modifier.padding(bottom = 6.dp))
            }
        }
    }
}

private fun aspectRatioValue(label: String): Float {
    val parts = label.split(":")
    val w = parts.getOrNull(0)?.trim()?.toFloatOrNull()
    val h = parts.getOrNull(1)?.trim()?.toFloatOrNull()
    return if (w != null && h != null && w > 0f && h > 0f) (w / h).coerceIn(0.4f, 2.5f) else 1f
}

@Composable
private fun GeneratedMediaCard(
    controller: AppController,
    convId: String,
    msgId: String,
    index: Int,
    media: ChatMedia,
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(16.dp)
    val ratio = remember(media.aspectRatio) { aspectRatioValue(media.aspectRatio) }
    var preview by remember(msgId, index) { mutableStateOf(false) }
    if (media.kind == "video") {
        val seconds = media.durationSec.takeIf { it > 0 } ?: 0
        Column(
            Modifier.widthIn(max = 420.dp).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                Modifier.fillMaxWidth().aspectRatio(ratio).clip(shape)
                    .background(colors.surfaceContainerHigh)
                    .border(1.dp, colors.outlineVariant.copy(alpha = 0.8f), shape)
                    .clickable { controller.openGeneratedMedia(convId, msgId, index) },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.size(56.dp).clip(CircleShape).background(colors.primary.copy(alpha = 0.92f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(AppIcons.Play, "播放视频", Modifier.size(26.dp), tint = Color.White)
                }
                Row(
                    Modifier.align(Alignment.BottomStart).padding(10.dp)
                        .clip(RoundedCornerShape(6.dp)).background(Color.Black.copy(alpha = 0.5f))
                        .padding(horizontal = 7.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(AppIcons.Video, null, Modifier.size(11.dp), tint = Color.White)
                    Text(
                        if (seconds > 0) "视频 · ${seconds}s" else "视频",
                        fontSize = 10.5.sp, color = Color.White,
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    listOfNotNull(
                        media.model.takeIf { it.isNotBlank() },
                        media.aspectRatio.takeIf { it.isNotBlank() },
                    ).joinToString(" · "),
                    fontSize = 10.5.sp, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                MediaActionChip("播放", AppIcons.Play) { controller.openGeneratedMedia(convId, msgId, index) }
                MediaActionChip("保存", AppIcons.Download) { controller.saveGeneratedMedia(convId, msgId, index) }
            }
        }
        return
    }
    val bitmap = rememberThumbBitmap(media.base64, maxDimPx = 1280)
    Column(
        Modifier.widthIn(max = 420.dp).fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(ratio).clip(shape)
                .background(colors.surfaceContainerLow)
                .border(1.dp, colors.outlineVariant.copy(alpha = 0.8f), shape)
                .clickable {
                    if (bitmap != null) preview = true else controller.openGeneratedMedia(convId, msgId, index)
                },
            contentAlignment = Alignment.Center,
        ) {
            if (bitmap != null) {
                Image(
                    bitmap = bitmap,
                    contentDescription = "生成的图片",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(AppIcons.Image, null, Modifier.size(28.dp), tint = colors.onSurfaceVariant)
                    Text("点击打开图片", fontSize = 12.sp, color = colors.onSurfaceVariant)
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                listOfNotNull(
                    media.model.takeIf { it.isNotBlank() },
                    media.aspectRatio.takeIf { it.isNotBlank() },
                ).joinToString(" · "),
                fontSize = 10.5.sp, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            MediaActionChip("查看", AppIcons.Expand) {
                if (bitmap != null) preview = true else controller.openGeneratedMedia(convId, msgId, index)
            }
            MediaActionChip("保存", AppIcons.Download) { controller.saveGeneratedMedia(convId, msgId, index) }
        }
    }
    if (preview && bitmap != null) {
        MediaPreviewDialog(
            bitmap = bitmap,
            onDismiss = { preview = false },
            onSave = { controller.saveGeneratedMedia(convId, msgId, index) },
        )
    }
}

@Composable
private fun MediaActionChip(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    tint: Color? = null,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val color = tint ?: colors.onSurfaceVariant
    Row(
        Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick)
            .padding(horizontal = 7.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(icon, null, Modifier.size(13.dp), tint = color)
        Text(label, fontSize = 11.5.sp, color = color)
    }
}

@Composable
private fun MediaPreviewDialog(
    bitmap: androidx.compose.ui.graphics.ImageBitmap,
    onDismiss: () -> Unit,
    onSave: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(
            Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.92f)).padding(18.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                Modifier.widthIn(max = 920.dp).fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Image(
                    bitmap = bitmap,
                    contentDescription = "图片预览",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.weight(1f, fill = false).fillMaxWidth().heightIn(max = 740.dp).clip(RoundedCornerShape(8.dp)),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    StudioButton("保存到本地", onClick = onSave, primary = true)
                    StudioButton("关闭", onClick = onDismiss)
                }
            }
        }
    }
}

@Composable
private fun MediaProgressCard(msg: ChatMessage) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(14.dp)
    val isVideo = msg.mediaMode == "video"
    val progress = when {
        msg.mediaStatus == "queued" -> 0.06f
        msg.mediaProgress > 0 -> (msg.mediaProgress.coerceIn(0, 100) / 100f)
        else -> 0.2f
    }
    val statusText = when {
        msg.mediaStatus == "queued" -> if (isVideo) "视频任务排队中…" else "准备生成图片…"
        !isVideo && msg.mediaProgress >= 90 -> "正在保存图片…"
        isVideo -> if (msg.mediaProgress > 0) "正在生成视频 ${msg.mediaProgress.coerceIn(0, 100)}%" else "正在生成视频…"
        else -> "正在生成图片…"
    }
    Column(
        Modifier.widthIn(max = 420.dp).fillMaxWidth().clip(shape)
            .background(colors.surfaceContainerLow)
            .border(1.dp, colors.outlineVariant.copy(alpha = 0.8f), shape)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(mediaModeIcon(msg.mediaMode), null, Modifier.size(15.dp), tint = colors.primary)
            Spacer(Modifier.width(8.dp))
            Text(statusText, fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
        }
        Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(colors.outlineVariant)) {
            Box(Modifier.fillMaxWidth(progress).height(4.dp).background(colors.primary))
        }
        if (isVideo) {
            Text("通常需要 1–3 分钟，期间可以继续输入下一条内容排队", fontSize = 10.5.sp, color = colors.onSurfaceVariant)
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
        Modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp))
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
            val receipt = msg.toolReceipt
            val status = receipt?.status?.label ?: if (msg.toolOk) "历史记录，未核实" else "历史失败"
            StudioBadge(
                status + (receipt?.exitCode?.let { " · $it" } ?: ""),
                color = when (receipt?.status) {
                    ToolStatus.SUCCESS -> AppColors.Emerald
                    ToolStatus.FAILED, ToolStatus.TIMED_OUT -> AppColors.Rose
                    ToolStatus.UNKNOWN -> AppColors.Amber
                    else -> colors.onSurfaceVariant
                },
            )
            if (durationText.isNotBlank()) {
                Spacer(Modifier.width(7.dp))
                Text(durationText, fontSize = 10.5.sp, color = colors.onSurfaceVariant.copy(alpha = 0.8f), fontFamily = appMonoFont())
            }
            Spacer(Modifier.weight(1f))
            Icon(AppIcons.Expand, null, Modifier.size(14.dp).rotate(expandRotation), tint = colors.onSurfaceVariant)
        }
        if (msg.toolArgs.isNotBlank() && msg.toolArgs != "{}") {
            val command = if (msg.toolName in setOf("run_command", "terminal_run")) runCatching {
                val obj = kotlinx.serialization.json.Json.parseToJsonElement(msg.toolArgs) as kotlinx.serialization.json.JsonObject
                (obj["command"] as? kotlinx.serialization.json.JsonPrimitive)?.content
            }.getOrNull() else null
            if (expanded || command != null) {
                Text(if (expanded) msg.toolArgs else command.orEmpty(), fontFamily = appMonoFont(),
                    fontSize = 11.5.sp, lineHeight = 18.sp, color = colors.onSurface,
                    maxLines = if (expanded) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 6.dp))
            }
        }
        if (msg.media.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                msg.media.forEachIndexed { index, media ->
                    GeneratedMediaCard(controller, conv.id, msg.id, index, media)
                }
            }
            if (msg.content.isNotBlank()) {
                Text(
                    if (expanded) "收起生成详情" else "查看生成详情",
                    fontSize = 10.5.sp, color = colors.primary,
                    modifier = Modifier.padding(top = 4.dp).clip(RoundedCornerShape(4.dp))
                        .clickable { expanded = !expanded }.padding(horizontal = 4.dp, vertical = 2.dp),
                )
            }
        }
        if (expanded && msg.toolReceipt != null) {
            val details = buildList {
                if (msg.toolReceipt.truncated) add("已截断，保留开头和结尾")
                when (msg.toolReceipt.approval) {
                    "ALLOW_ONCE" -> add("本次允许")
                    "ALLOW_CONVERSATION" -> add("对话授权")
                    "ALLOW_ALWAYS" -> add("始终允许")
                    "AUTO" -> add("自动执行")
                }
            }
            if (details.isNotEmpty()) Text(details.joinToString(" · "), color = colors.onSurfaceVariant,
                fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
        }
        if (msg.content.isNotBlank() && (msg.media.isEmpty() || expanded)) {
            Spacer(Modifier.height(6.dp))
            Text(
                if (expanded || msg.media.isNotEmpty()) msg.content else msg.content.take(260),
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
                    if (showDiffs) "收起差异" else "查看差异",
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
    draft: ConversationDraft,
    onOpenModels: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val picker = rememberAttachmentPicker { picked ->
        draft.attachments = (draft.attachments + picked).take(MAX_PENDING_ATTACHMENTS)
    }
    val mode = controller.composerMode
    val canGuide = generating && controller.guidanceAvailable && mode == "chat"
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        ComposerField(
            controller = controller,
            value = draft.value,
            onTextChange = { draft.value = it },
            attachments = draft.attachments,
            onAttachmentsChange = { draft.attachments = it },
            generating = generating,
            onSubmit = { draft.submit(controller, mode) },
            desktop = true,
            onOpenModels = onOpenModels,
            onPickAttachment = { picker.launch() },
            onSubmitGuidance = if (canGuide) ({ draft.submit(controller, mode, guide = true) }) else null,
            modifier = Modifier.widthIn(max = desktopThreadWidth).fillMaxWidth(),
        )
    }
}

@Composable
private fun MobileComposer(controller: AppController, generating: Boolean) {
    val draft = controller.draftFor(controller.activeConversation().id)
    val picker = rememberAttachmentPicker(onSpoken = draft::insertText) { picked ->
        if (draft.attachments.size + picked.size > MAX_PENDING_ATTACHMENTS) {
            controller.notice = "每条消息最多添加 $MAX_PENDING_ATTACHMENTS 个附件"
        }
        draft.attachments = (draft.attachments + picked).take(MAX_PENDING_ATTACHMENTS)
    }
    ComposerField(
        controller = controller,
        value = draft.value,
        onTextChange = { draft.value = it },
        generating = generating,
        onSubmit = { draft.submit(controller, controller.composerMode) },
        desktop = false,
        attachments = draft.attachments,
        onAttachmentsChange = { draft.attachments = it },
        mobileActions = { MobileInputActions(controller, picker) },
        modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 10.dp),
    )
}

@Composable
private fun MobileInputActions(controller: AppController, picker: AttachmentPickerHandle) {
    val colors = MaterialTheme.colorScheme
    var attachmentsOpen by remember { mutableStateOf(false) }
    val settings = controller.config.settings
    Box {
        IconButton(onClick = { attachmentsOpen = true }, modifier = Modifier.size(42.dp)) {
            Icon(AppIcons.Add, "相册、拍照或文档", Modifier.size(22.dp))
        }
        DropdownMenu(expanded = attachmentsOpen, onDismissRequest = { attachmentsOpen = false }) {
            DropdownMenuItem(text = { Text("从相册选择") }, leadingIcon = { Icon(AppIcons.Image, null) },
                onClick = { attachmentsOpen = false; picker.gallery() })
            DropdownMenuItem(text = { Text("拍照提问") }, leadingIcon = { Icon(AppIcons.Camera, null) },
                onClick = { attachmentsOpen = false; picker.camera() })
            MediaSettingsControl(controller, compact = true)
            DropdownMenuItem(text = { Text("文档、音频或 MP4") }, leadingIcon = { Icon(AppIcons.File, null) },
                onClick = { attachmentsOpen = false; picker.launch() })
        }
    }
    IconButton(onClick = picker.camera, modifier = Modifier.size(42.dp)) {
        Icon(AppIcons.Camera, "拍照提问", Modifier.size(21.dp))
    }
    GenerationParamControl(controller, compact = true)
    IconButton(onClick = { controller.updateSettings(settings.copy(webSearchEnabled = !settings.webSearchEnabled)) },
        modifier = Modifier.size(42.dp).background(if (settings.webSearchEnabled) colors.primaryContainer else Color.Transparent, CircleShape)) {
        Icon(AppIcons.Globe, if (settings.webSearchEnabled) "关闭联网搜索" else "开启联网搜索", Modifier.size(21.dp),
            tint = if (settings.webSearchEnabled) colors.primary else colors.onSurface)
    }
    IconButton(onClick = picker.dictate, modifier = Modifier.size(42.dp)) {
        Icon(AppIcons.Microphone, "语音转文字", Modifier.size(21.dp))
    }
}

@Composable
private fun ComposerField(
    controller: AppController,
    value: TextFieldValue,
    onTextChange: (TextFieldValue) -> Unit,
    generating: Boolean,
    onSubmit: () -> Unit,
    desktop: Boolean,
    modifier: Modifier = Modifier,
    attachments: List<PastedAttachment> = emptyList(),
    onAttachmentsChange: (List<PastedAttachment>) -> Unit = {},
    onOpenModels: () -> Unit = {},
    onPickAttachment: (() -> Unit)? = null,
    mobileActions: (@Composable () -> Unit)? = null,
    onSubmitGuidance: (() -> Unit)? = null,
) {
    val text = value.text
    val colors = MaterialTheme.colorScheme
    var focused by remember { mutableStateOf(false) }
    val mode = controller.composerMode
    val isChatMode = mode == "chat"
    val shape = RoundedCornerShape(18.dp)
    val composerFocus = LocalComposerFocus.current
    val hasContent = text.isNotBlank() || (isChatMode && attachments.isNotEmpty())
    val borderColor by animateColorAsState(
        when {
            focused && desktop -> colors.primary.copy(alpha = 0.65f)
            focused -> colors.primary.copy(alpha = 0.5f)
            desktop -> colors.outline
            else -> colors.outlineVariant
        },
        tween(160), label = "composer_border",
    )
    val containerColor by animateColorAsState(
        when {
            desktop -> if (colors.surface.luminance() < 0.5f) colors.surfaceContainer else colors.surface
            focused -> colors.surface
            else -> colors.surfaceContainerLow
        },
        tween(180), label = "composer_bg",
    )
    Column(
        modifier
            .clip(shape).background(containerColor).border(1.dp, borderColor, shape)
            .padding(
                start = if (desktop) 12.dp else 18.dp,
                end = if (desktop) 10.dp else 12.dp,
                top = if (desktop) 15.dp else 13.dp,
                bottom = 10.dp,
            ),
    ) {
        if (attachments.isNotEmpty() && isChatMode) {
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
            value = value,
            onValueChange = onTextChange,
            modifier = Modifier.fillMaxWidth().padding(horizontal = if (desktop) 6.dp else 0.dp)
                .heightIn(min = if (desktop) 52.dp else 30.dp, max = if (desktop) 170.dp else 120.dp)
                .then(if (desktop && composerFocus != null) Modifier.focusRequester(composerFocus) else Modifier)
                .onFocusChanged { focused = it.isFocused }
                .let { m ->
                    if (desktop) m.onPreviewKeyEvent { e ->
                        if (e.type == KeyEventType.KeyDown && isChatMode && (e.isCtrlPressed || e.isMetaPressed) && e.key == Key.V) {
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
            textStyle = TextStyle(fontSize = if (desktop) 15.sp else 16.sp, lineHeight = 23.sp, color = colors.onSurface, fontFamily = appSansFont()),
            cursorBrush = SolidColor(colors.primary),
            decorationBox = { inner ->
                Box {
                    if (text.isEmpty()) {
                        Text(
                            when {
                                !desktop && controller.generatingConversationId != null -> "回复中，下一条消息会排队发送"
                                !desktop && attachments.isNotEmpty() -> "想了解附件里的什么内容？"
                                !desktop -> "发消息、拍照，或说「生成图片 / 生成视频」…"
                                generating && onSubmitGuidance != null -> "Enter 排队，Ctrl+Enter 立即引导…"
                                generating -> "按 Enter 排队，回复结束后自动发送…"
                                attachments.isEmpty() && controller.config.settings.agentEnabled -> "描述任务，或直接提问…"
                                attachments.isEmpty() -> "给 YunRun 发消息…"
                                else -> "补充说明，或直接发送附件…"
                            },
                            fontSize = if (desktop) 15.sp else 16.sp,
                            color = if (desktop) colors.onSurfaceVariant else colors.onSurfaceVariant.copy(alpha = 0.85f),
                        )
                    }
                    inner()
                }
            },
        )
        Spacer(Modifier.height(8.dp))
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val stacked = desktop && maxWidth < (if (generating && hasContent) 630.dp else 540.dp)
            val small = maxWidth < 620.dp
            val tight = maxWidth < 300.dp
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val desktopActions: @Composable () -> Unit = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (onPickAttachment != null) {
                            StudioIconButton(AppIcons.Add, "添加文件或图片", onClick = onPickAttachment, size = 28.dp)
                            Spacer(Modifier.width(4.dp))
                        }
                        PermissionControl(controller)
                        AgentControl(controller, small, tight)
                    }
                }
                if (stacked) desktopActions()
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (mobileActions != null) {
                        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                            mobileActions()
                        }
                    } else {
                        if (!stacked) desktopActions()
                        Row(Modifier.weight(1f), horizontalArrangement = if (stacked) Arrangement.Start else Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically) {
                            DesktopModelControls(controller, onOpenModels)
                        }
                    }
                    Spacer(Modifier.width(4.dp))
                    if (generating) {
                        if (hasContent && onSubmitGuidance != null && isChatMode) {
                            Row(
                                Modifier.height(32.dp).clip(RoundedCornerShape(7.dp))
                                    .background(colors.surfaceContainerHigh)
                                    .clickable(onClick = onSubmitGuidance)
                                    .padding(horizontal = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("引导", fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
                            }
                            Spacer(Modifier.width(6.dp))
                        }
                        if (hasContent) {
                            SendArrowButton(enabled = true, onClick = onSubmit, contentDescription = "排队发送", mobile = !desktop)
                            Spacer(Modifier.width(6.dp))
                        }
                        Box(
                            Modifier.size(if (desktop) 32.dp else 42.dp).clip(CircleShape)
                                .background(colors.onSurface)
                                .clickable(enabled = !controller.stopping, onClick = { controller.stopGeneration() }),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(AppIcons.Stop, "停止生成", modifier = Modifier.size(14.dp), tint = colors.surface)
                        }
                    } else {
                        SendArrowButton(enabled = hasContent, onClick = onSubmit, mobile = !desktop,
                            contentDescription = if (controller.generatingConversationId == null) "发送" else "排队发送")
                    }
                }
            }
        }
    }
}

@Composable
private fun SendArrowButton(enabled: Boolean, onClick: () -> Unit, contentDescription: String, mobile: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    // 桌面端主操作使用墨色/纸白反色，避免亮蓝按钮成为整页最吵的元素。
    val bg by animateColorAsState(
        when {
            enabled -> if (hovered) colors.onSurface.copy(alpha = 0.84f) else colors.onSurface
            !mobile -> colors.onSurface.copy(alpha = 0.24f)
            else -> colors.surfaceContainerHigh
        },
        tween(140), label = "send_bg",
    )
    Box(
        Modifier.size(if (mobile) 42.dp else 32.dp)
            .clip(CircleShape)
            .background(bg)
            .hoverable(interaction)
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            AppIcons.ArrowUp,
            contentDescription = contentDescription,
            modifier = Modifier.size(16.dp),
            tint = if (enabled || !mobile) colors.surface else colors.onSurfaceVariant.copy(alpha = 0.55f),
        )
    }
}

@Composable
private fun PendingAttachmentChip(item: PastedAttachment, onRemove: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(10.dp)
    if (item.kind == "image") {
        Box(Modifier.size(58.dp).clip(shape).background(colors.surfaceContainerHigh).border(1.dp, colors.outlineVariant, shape)) {
            val bitmap = rememberThumbBitmap(item.imageBase64, maxDimPx = 256)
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
private fun ModelPickerDialog(controller: AppController, mediaKind: String = "", onDismiss: () -> Unit) {
    if (mediaKind.isNotBlank()) {
        MediaModelPickerDialog(controller, mediaKind, onDismiss)
        return
    }
    val colors = MaterialTheme.colorScheme
    var keyword by remember { mutableStateOf("") }
    val options = controller.availableModelOptions()
    val filtered = options.filter {
        keyword.isBlank() || it.name.contains(keyword, true) || it.provider.contains(keyword, true) || it.group.contains(keyword, true)
    }
    val grouped = filtered.groupBy { it.group }
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (controller.workspaceMode) runCatching { focusRequester.requestFocus() } }

    StudioDialog(
        title = "选择模型",
        subtitle = when {
            !controller.workspaceMode -> "图片提问需要支持看图的模型"
            !controller.config.settings.agentEnabled -> "普通对话使用所选模型"
            controller.agentForConversation(controller.activeConversation()).model.isNotBlank() ->
                "当前智能体已绑定模型，这里只修改默认模型"
            else -> "项目任务需要支持工具调用的模型"
        },
        onDismiss = onDismiss,
        width = 500.dp,
        icon = AppIcons.Model,
        footer = {
            StudioButton(
                if (controller.gatewayRefreshing) "刷新中…" else "刷新",
                onClick = { controller.refreshGateway() },
                compact = true,
                leadingIcon = AppIcons.Refresh,
            )
            Spacer(Modifier.weight(1f))
            StudioButton("模型设置", onClick = {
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
        if (keyword.isBlank() && controller.workspaceMode && filtered.isNotEmpty()) {
            ModelRuntimeSettings(controller)
            StudioDivider()
        }
        if (keyword.isBlank() && controller.serviceDefaultModel.isNotBlank()) {
            ServiceDefaultRow(controller, onDismiss)
        }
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
                        val selected = controller.config.defaultModel.isNotBlank() && controller.selectedModel == m.key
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
                                val details = buildList {
                                    if (controller.workspaceMode) m.tools?.let { add(if (it) "支持工具" else "无工具调用") }
                                    m.vision?.let { add(if (it) "支持看图" else "不支持看图") }
                                    if (m.key == "auto") add("由服务端调度") else {
                                        val brief = ModelMetaFormat.modelBrief(m.contextLength, m.maxOutputTokens, m.reasoning)
                                        if (brief.isNotBlank()) add(brief)
                                        add(m.provider)
                                    }
                                }
                                Text(
                                    details.joinToString(" · "), fontSize = 11.5.sp,
                                    color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis,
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

/** 模型选择器内的思考强度与上下文窗口设置（对齐 Codex 的模型参数弹层）。 */
@Composable
private fun ModelRuntimeSettings(controller: AppController, contextOnly: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val key = controller.activeChatModel
    val info = controller.modelInfo(key)
    val gen = controller.config.settings.generationFor(key)
    val maxContext = info?.contextLength?.takeIf { it > 0 }
    val effortOptions = if (key == "auto") listOf("auto", "low", "medium", "high", "off")
    else ModelMetaFormat.thinkingOptions(info?.reasoning).map { it.first }
    val contextOptions = buildList {
        add(0 to "跟随模型")
        maxContext?.let { limit ->
            listOf(128_000, 256_000, 512_000, 1_000_000).filter { it < limit }.forEach { add(it to "${it / 1000}K") }
            add(limit to "${limit / 1000}K")
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!contextOnly && effortOptions.isNotEmpty()) {
            val tiers = ModelMetaFormat.thinkingOptions(info?.reasoning).filter { it.first in effortOptions }
            if (tiers.isNotEmpty()) ModelScale("思考强度", tiers, gen.reasoningEffort) { tier ->
                controller.updateCurrentModelGeneration { it.copy(reasoningEffort = tier) }
            }
        }
        if (maxContext != null) {
            ModelScale(if (contextOnly) "下一次请求的窗口" else "上下文窗口", contextOptions.map { it.first.toString() to it.second }, gen.contextWindowTokens.toString()) { value ->
                controller.updateCurrentModelGeneration { it.copy(contextWindowTokens = value.toInt()) }
            }
        }
    }
}

@Composable
private fun ModelScale(title: String, choices: List<Pair<String, String>>, selected: String, commit: (String) -> Unit) {
    val current = choices.indexOfFirst { it.first == selected }.coerceAtLeast(0)
    var position by remember(choices, current) { mutableStateOf(current.toFloat()) }
    val index = (position + 0.5f).toInt().coerceIn(choices.indices)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
        Spacer(Modifier.weight(1f))
        Text(choices[index].second, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
    }
    if (choices.size > 1) {
        androidx.compose.material3.Slider(
            value = position, onValueChange = { position = it },
            valueRange = 0f..choices.lastIndex.toFloat(), steps = choices.size - 2,
            onValueChangeFinished = { commit(choices[(position + 0.5f).toInt()].first) },
            modifier = Modifier.fillMaxWidth().height(32.dp),
        )
    }
}

@Composable
private fun MediaModelPickerDialog(controller: AppController, kind: String, onDismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    var keyword by remember { mutableStateOf("") }
    val options = controller.availableMediaModels(kind)
    val filtered = options.filter {
        keyword.isBlank() || it.id.contains(keyword, true) || it.provider.contains(keyword, true)
    }
    val defaultId = if (kind == "image") controller.defaultImageModel else controller.defaultVideoModel
    val kindLabel = if (kind == "image") "图片" else "视频"

    StudioDialog(
        title = if (kind == "image") "选择生图模型" else "选择生视频模型",
        subtitle = "网关已配置的${kindLabel}生成模型",
        onDismiss = onDismiss,
        width = 460.dp,
        icon = mediaModeIcon(kind),
        footer = {
            StudioButton(
                if (controller.gatewayRefreshing) "刷新中…" else "刷新生成模型",
                onClick = { controller.refreshMediaModels() },
                compact = true,
                leadingIcon = AppIcons.Refresh,
            )
            Spacer(Modifier.weight(1f))
            StudioButton("完成", onClick = onDismiss, primary = true, compact = true)
        },
    ) {
        StudioTextField(
            value = keyword,
            onValueChange = { keyword = it },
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
                        "网关未返回${kindLabel}生成模型：请确认服务端已配置 Agnes 通道"
                    options.isEmpty() && controller.gatewayState == GatewayConnectionState.CHECKING -> "正在连接网关，请稍候…"
                    options.isEmpty() -> "暂无可用${kindLabel}生成模型：请先连接网关"
                    else -> "没有匹配的模型"
                },
                ok = if (options.isEmpty()) false else null,
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                filtered.forEach { m ->
                    val selected = controller.effectiveMediaModel(kind)?.id == m.id
                    val itemInteraction = remember(m.id) { MutableInteractionSource() }
                    val itemHovered by itemInteraction.collectIsHoveredAsState()
                    val itemBg by animateColorAsState(
                        when {
                            selected -> colors.primaryContainer.copy(alpha = 0.62f)
                            itemHovered -> studioElevatedHover()
                            else -> Color.Transparent
                        },
                        tween(130), label = "mediaModelRowBg",
                    )
                    val brief = buildList {
                        if (m.provider.isNotBlank()) add(m.provider)
                        if (m.sizes.isNotEmpty()) add(m.sizes.joinToString(" / "))
                        if (kind == "video" && m.minSeconds > 0 && m.maxSeconds > 0) add("${m.minSeconds}–${m.maxSeconds}s")
                        if (m.aspectRatios.isNotEmpty()) add("${m.aspectRatios.size} 种比例")
                    }.joinToString(" · ")
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp))
                            .background(itemBg)
                            .hoverable(itemInteraction)
                            .clickable(interactionSource = itemInteraction, indication = null) {
                                controller.chooseMediaModel(m.id)
                                onDismiss()
                            }.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(mediaModeIcon(kind), null, Modifier.size(17.dp), tint = if (selected) colors.primary else colors.onSurfaceVariant)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    m.id, fontSize = 13.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                                if (m.id == defaultId) StudioBadge("默认", color = colors.primary)
                            }
                            if (brief.isNotBlank()) {
                                Text(
                                    brief, fontSize = 10.5.sp, color = colors.onSurfaceVariant,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        if (selected) Icon(AppIcons.Check, null, Modifier.size(16.dp), tint = colors.primary)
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
                if (current) StudioBadge("当前", color = colors.primary)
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
private fun ToolApprovalDialog(approval: PendingToolApproval, onStop: () -> Unit, onDecision: (ApprovalDecision) -> Unit) {
    val focus = remember { FocusRequester() }
    StudioDialog(
        modifier = Modifier.onPreviewKeyEvent { event ->
            if (event.type == KeyEventType.KeyDown && event.isCtrlPressed && event.key == Key.Period) {
                onStop()
                true
            } else false
        }.focusRequester(focus).focusable(),
        title = when {
            approval.diffPreview != null -> "允许这次文件改动吗？"
            approval.toolName in setOf("run_command", "terminal_run") -> "允许运行这条命令吗？"
            else -> "允许在本机执行这项操作吗？"
        },
        subtitle = approval.goal.take(150),
        onDismiss = { onDecision(ApprovalDecision.REJECT) },
        width = 652.dp,
        icon = AppIcons.Shield,
        headerTint = AppColors.Amber,
        footer = {
            StudioButton("拒绝本次", onClick = { onDecision(ApprovalDecision.REJECT) }, compact = true)
            StudioButton("停止任务", onClick = onStop, danger = true, compact = true)
            Spacer(Modifier.weight(1f))
            var showScope by remember { mutableStateOf(false) }
            if (!approval.id.startsWith("codex_")) Box {
                StudioButton("更多授权", onClick = { showScope = true }, compact = true)
                DropdownMenu(expanded = showScope, onDismissRequest = { showScope = false }) {
                    DropdownMenuItem(text = { Text("本对话内允许此工具", fontSize = 13.sp) },
                        onClick = { showScope = false; onDecision(ApprovalDecision.ALLOW_CONVERSATION) })
                    DropdownMenuItem(text = { Text("所有对话始终允许此工具", fontSize = 13.sp) },
                        onClick = { showScope = false; onDecision(ApprovalDecision.ALLOW_ALWAYS) })
                }
            }
            StudioButton("仅允许这一次", onClick = { onDecision(ApprovalDecision.ALLOW_ONCE) }, primary = true, compact = true)
        },
    ) {
        LaunchedEffect(approval.id) {
            androidx.compose.runtime.withFrameNanos { }
            focus.requestFocus()
        }
        ToolApprovalContent(approval)
    }
}

@Composable
internal fun ToolApprovalContent(approval: PendingToolApproval) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(approval.workspace, color = colors.onSurface, fontFamily = appMonoFont(), fontSize = 12.sp, lineHeight = 18.sp)
        Text(approval.model, color = colors.onSurfaceVariant, fontSize = 12.sp)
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
                    Text(preview.path, fontSize = 12.sp, lineHeight = 18.sp, color = colors.onSurface, fontFamily = appMonoFont(),
                        modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(8.dp))
                    ChangeStats(preview)
                }
                DiffBlock(preview, Modifier.fillMaxWidth(), maxHeight = 240.dp)
            }
        } else {
            val argsScroll = rememberScrollState()
            Column(
                Modifier.fillMaxWidth().heightIn(max = 170.dp).clip(RoundedCornerShape(10.dp))
                    .background(colors.surfaceContainerLow).verticalScroll(argsScroll).touchDragScroll(argsScroll)
                    .padding(12.dp),
            ) {
                val parameters = remember(approval.id) {
                    runCatching { Json.parseToJsonElement(approval.args).jsonObject }.getOrNull()
                }
                val command = if (approval.toolName in setOf("run_command", "terminal_run")) {
                    runCatching { parameters?.get("command")?.jsonPrimitive?.content }.getOrNull()
                } else null
                if (!command.isNullOrBlank()) {
                    Text(command, fontSize = 13.sp, lineHeight = 20.sp, fontFamily = appMonoFont(), color = colors.onSurface)
                }
                if (command.isNullOrBlank() || (parameters?.size ?: 0) > 1) Text(
                    approval.args, fontSize = 11.5.sp, fontFamily = appMonoFont(), lineHeight = 17.sp,
                    color = colors.onSurfaceVariant,
                )
            }
        }
        Text(
            "更多授权会让此工具在指定范围内免确认执行。可在智能体菜单中撤销授权。",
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

/** 主题模式弹出菜单（深色 / 浅色 / 跟随系统）。 */
@Composable
fun ThemeModeMenu(expanded: Boolean, onDismiss: () -> Unit, controller: AppController) {
    val colors = MaterialTheme.colorScheme
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(12.dp),
        containerColor = studioDialogSurface(),
        border = androidx.compose.foundation.BorderStroke(1.dp, colors.outline),
    ) {
        Text("外观主题", fontSize = 11.sp, color = colors.onSurfaceVariant, modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp))
        listOf(
            Triple("light", "浅色", AppIcons.Sun),
            Triple("dark", "深色", AppIcons.Moon),
            Triple("system", "跟随系统", AppIcons.Auto),
        ).forEach { (mode, label, icon) ->
            val selected = controller.config.settings.themeMode.equals(mode, ignoreCase = true)
            DropdownMenuItem(
                text = { Text(label, fontSize = 12.5.sp, color = if (selected) colors.primary else colors.onSurface) },
                leadingIcon = { Icon(icon, null, Modifier.size(15.dp), tint = if (selected) colors.primary else colors.onSurfaceVariant) },
                trailingIcon = { if (selected) Icon(AppIcons.Check, null, Modifier.size(14.dp), tint = colors.primary) },
                onClick = {
                    controller.updateSettings(controller.config.settings.copy(themeMode = mode))
                    onDismiss()
                },
            )
        }
    }
}
