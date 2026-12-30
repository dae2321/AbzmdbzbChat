package com.abzmdbzb.chat.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.abzmdbzb.chat.AppController
import com.abzmdbzb.chat.core.store.SidebarPanelPrefs
import com.abzmdbzb.chat.core.store.SidebarPanelStore
import com.abzmdbzb.chat.core.store.moveSidebarKey
import com.abzmdbzb.chat.core.store.normalizeSidebarOrder
import com.abzmdbzb.chat.model.Conversation
import com.abzmdbzb.chat.ui.theme.appMonoFont

internal enum class DesktopSidePanel { CONTEXT, GIT, TRACKING, CHANGES, FILES, TERMINAL, BROWSER, OVERVIEW }
internal enum class ProjectFileMode { TREE, NAMES, CONTENT }

internal interface DesktopExplorer {
    @Composable
    fun Panel(directory: String, initial: ProjectFileMode, focusId: Int, onClose: () -> Unit)
}

internal val LocalExplorer = staticCompositionLocalOf<DesktopExplorer?> { null }
internal val LocalQuote = staticCompositionLocalOf<((String) -> Unit)?> { null }
internal val LocalComposerFocus = staticCompositionLocalOf<FocusRequester?> { null }

@Stable
internal class WorkspaceView(
    val console: WorkspaceConsole,
    private val panelStore: SidebarPanelStore = SidebarPanelStore(),
) {
    private val defaultPanelKeys = DesktopSidePanel.entries.map { it.name }
    var panelPrefs by mutableStateOf(panelStore.load())
        private set

    var filesMode by mutableStateOf(ProjectFileMode.TREE)
    var focusId by mutableStateOf(0)
    var sidebar by mutableStateOf(true)
    var drawer by mutableStateOf(false)
    var panelSize by mutableStateOf(0.dp)
    var terminalSize by mutableStateOf(214.dp)
    var terminal by mutableStateOf(false)
    var terminalStarted by mutableStateOf(false)
    var shortcuts by mutableStateOf(false)
    var palette by mutableStateOf(false)
    var lastPanel by mutableStateOf(DesktopSidePanel.CONTEXT)
        private set

    private var paneState by mutableStateOf<DesktopSidePanel?>(null)
    var pane: DesktopSidePanel?
        get() = paneState
        set(value) {
            paneState = value
            if (value != null) lastPanel = value
            if (value == DesktopSidePanel.TERMINAL) {
                // 侧栏终端与底部终端共用同一 WorkspaceConsole，避免同时 attach 造成重复会话输出
                terminal = false
                terminalStarted = true
            }
        }

    val panelOrder: List<DesktopSidePanel>
        get() = normalizeSidebarOrder(panelPrefs.order, defaultPanelKeys).map(DesktopSidePanel::valueOf)

    val visiblePanels: List<DesktopSidePanel>
        get() = panelOrder.filterNot { it.name in panelPrefs.hidden }

    fun toggle(panel: DesktopSidePanel) {
        pane = if (pane == panel) null else panel
    }

    fun openPanel(panel: DesktopSidePanel) {
        pane = panel
    }

    fun files(mode: ProjectFileMode) {
        filesMode = mode
        focusId++
        pane = DesktopSidePanel.FILES
    }

    fun toggleTerminal() {
        terminal = !terminal
        if (terminal) {
            terminalStarted = true
            if (paneState == DesktopSidePanel.TERMINAL) paneState = null
        }
    }

    fun setPanelVisible(panel: DesktopSidePanel, visible: Boolean) {
        val hidden = if (visible) panelPrefs.hidden - panel.name else (panelPrefs.hidden + panel.name).distinct()
        updatePanelPrefs(panelPrefs.copy(hidden = hidden))
    }

    fun movePanel(panel: DesktopSidePanel, offset: Int) {
        val next = moveSidebarKey(panelOrder.map { it.name }, panel.name, offset)
        updatePanelPrefs(panelPrefs.copy(order = next))
    }

    fun showAllPanels() {
        updatePanelPrefs(panelPrefs.copy(hidden = emptyList()))
    }

    private fun updatePanelPrefs(next: SidebarPanelPrefs) {
        panelPrefs = next
        panelStore.save(next)
    }
}

@Composable
internal fun rememberWorkspaceView(): WorkspaceView {
    val scope = rememberCoroutineScope()
    val view = remember { WorkspaceView(WorkspaceConsole(scope)) }
    DisposableEffect(view) { onDispose { view.console.close() } }
    return view
}

internal val LocalWorkspaceView = staticCompositionLocalOf<WorkspaceView?> { null }

@Composable
internal fun WorkspaceDivider(vertical: Boolean, onDrag: (Dp) -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val hover by interaction.collectIsHoveredAsState()
    val drag by rememberUpdatedState(onDrag)
    val colors = MaterialTheme.colorScheme
    Box(
        (if (vertical) Modifier.fillMaxHeight().width(6.dp) else Modifier.fillMaxWidth().height(6.dp))
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .pointerInput(vertical) {
                detectDragGestures { change, amount ->
                    change.consume()
                    drag((if (vertical) amount.x else amount.y).toDp())
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        val edge = if (hover) 2.dp else 1.dp
        Box((if (vertical) Modifier.fillMaxHeight().width(edge) else Modifier.fillMaxWidth().height(edge))
            .background(if (hover) colors.primary else colors.outlineVariant))
    }
}

@Composable
internal fun WorkspaceAction(
    icon: ImageVector, text: String, active: Boolean = false, labels: Boolean = true, onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val tint = if (active) colors.primary else if (hovered) colors.onSurface else colors.onSurfaceVariant
    Row(
        Modifier.height(31.dp).clip(RoundedCornerShape(7.dp))
            .background(when {
                active -> colors.surfaceContainerHigh
                hovered -> colors.surfaceContainer
                else -> Color.Transparent
            })
            .hoverable(interaction).clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = if (labels) 9.dp else 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, if (labels) null else text, Modifier.size(16.dp), tint = tint)
        if (labels) Text(text, modifier = Modifier.padding(start = 6.dp), fontSize = 12.5.sp,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal, color = tint, maxLines = 1,
            overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun NavItem(icon: ImageVector, title: String, key: String, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val colors = MaterialTheme.colorScheme
    val bg by androidx.compose.animation.animateColorAsState(
        if (hovered) colors.surfaceContainerHigh else Color.Transparent,
        androidx.compose.animation.core.tween(140), label = "navItemBg",
    )
    Row(
        Modifier.fillMaxWidth().height(35.dp).clip(RoundedCornerShape(8.dp))
            .background(bg)
            .hoverable(interaction).clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(17.dp), tint = if (hovered) colors.onSurface else colors.onSurfaceVariant)
        Text(title, Modifier.weight(1f).padding(start = 11.dp), fontSize = 13.sp,
            color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (key.isNotBlank()) Text(key, color = colors.onSurfaceVariant, fontFamily = appMonoFont(), fontSize = 11.sp, maxLines = 1)
    }
}

@Composable
internal fun DesktopHeader(
    controller: AppController, conv: Conversation, view: WorkspaceView, openSidebar: () -> Unit, onRename: () -> Unit,
    openFolder: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var projectMenu by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val showPath = maxWidth >= 560.dp
        Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = if (maxWidth < 480.dp) 6.dp else 14.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
            StudioIconButton(AppIcons.Menu, "项目与对话  Ctrl+B", onClick = openSidebar, size = 31.dp)
            if (showPath) {
                Box {
                    Row(Modifier.clip(RoundedCornerShape(6.dp)).clickable { projectMenu = true }
                        .padding(horizontal = 5.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(controller.workspaceFor(conv).name, modifier = Modifier.widthIn(max = 162.dp), maxLines = 1,
                            overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium, fontSize = 13.sp,
                            color = colors.onSurfaceVariant)
                        Icon(AppIcons.Expand, "切换项目", Modifier.padding(start = 4.dp).size(13.dp), tint = colors.onSurfaceVariant)
                    }
                    DropdownMenu(projectMenu, { projectMenu = false }, containerColor = colors.surface) {
                        controller.workspaces().forEach { ws ->
                            DropdownMenuItem(text = { Text(ws.name, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                leadingIcon = { Icon(if (ws.id == controller.activeWorkspaceId()) AppIcons.Check else AppIcons.Folder,
                                    null, Modifier.size(16.dp)) }, onClick = { projectMenu = false; controller.selectWorkspace(ws.id) })
                        }
                        StudioDivider()
                        DropdownMenuItem(text = { Text("打开项目文件夹") }, leadingIcon = { Icon(AppIcons.Add, null, Modifier.size(16.dp)) },
                            onClick = { projectMenu = false; openFolder() })
                    }
                }
                Text("/", color = colors.outline, fontSize = 13.sp)
            }
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Text(conv.title, color = colors.onSurface, modifier = Modifier.weight(1f, fill = false)
                    .clip(RoundedCornerShape(4.dp)).clickable(onClick = onRename).padding(horizontal = 6.dp, vertical = 5.dp),
                    fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                controller.modeForConversation(conv)?.let { mode ->
                    Row(
                        Modifier.padding(start = 4.dp).clip(RoundedCornerShape(5.dp))
                            .background(colors.primary.copy(alpha = 0.08f))
                            .clickable {
                                controller.settingsModeId = mode.id
                                controller.settingsTab = "modes"
                                controller.settingsOpen = true
                            }
                            .padding(horizontal = 6.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(AppIcons.Lock, null, Modifier.size(11.dp), tint = colors.primary)
                        Text(mode.name, fontSize = 10.5.sp, color = colors.primary, maxLines = 1)
                    }
                }
                Box {
                    StudioIconButton(AppIcons.More, "对话选项", onClick = { menu = true }, size = 28.dp)
                    DropdownMenu(menu, { menu = false }, containerColor = colors.surface) {
                        DropdownMenuItem(text = { Text("重命名对话") }, onClick = { menu = false; onRename() })
                        if (controller.generatingConversationId == null && conv.messages.isNotEmpty() && conv.runs.isEmpty()) {
                            DropdownMenuItem(text = { Text("重新生成上一轮") }, onClick = { menu = false; controller.retryLast() })
                        }
                        DropdownMenuItem(text = { Text(if (conv.archived) "取消归档" else "归档对话") },
                            onClick = { menu = false; controller.archiveConversation(conv.id, !conv.archived) })
                        StudioDivider()
                        DropdownMenuItem(text = { Text("上下文统计") }, leadingIcon = { Icon(AppIcons.PieChart, null, Modifier.size(16.dp)) },
                            onClick = { menu = false; view.openPanel(DesktopSidePanel.CONTEXT) })
                        DropdownMenuItem(text = { Text("会话洞察与 Token 详情") }, leadingIcon = { Icon(AppIcons.Activity, null, Modifier.size(16.dp)) },
                            onClick = { menu = false; openSessionInsights(controller, conv.id) })
                        DropdownMenuItem(text = { Text("轨迹检索与回放") }, leadingIcon = { Icon(AppIcons.Search, null, Modifier.size(16.dp)) },
                            onClick = { menu = false; openTrajectory(controller, conv.id) })
                        DropdownMenuItem(text = { Text("键盘快捷键") }, onClick = { menu = false; view.shortcuts = true })
                    }
                }
            }
        }
    }
}

@Composable
internal fun WorkspaceShortcuts(onClose: () -> Unit) {
    StudioDialog("键盘快捷键", onDismiss = onClose, icon = AppIcons.Command, width = 466.dp,
        footer = { StudioButton("完成", onClose, primary = true) }) {
        Column {
            listOf("新对话" to "Ctrl + N", "切换项目侧栏" to "Ctrl + B", "搜索历史对话" to "Ctrl + F",
                "打开命令面板" to "Ctrl + K / Ctrl + Shift + P", "查找项目文件" to "Ctrl + P",
                "搜索项目内容" to "Ctrl + Shift + F", "审阅 Git 改动" to "Ctrl + Shift + G",
                "显示或隐藏终端" to "Ctrl + `", "打开设置" to "Ctrl + ,", "查看快捷键" to "Ctrl + /",
                "回到对话输入框" to "Ctrl + L", "发送，生成中排队" to "Enter", "生成中追加指令" to "Ctrl + Enter",
                "停止当前回复" to "Ctrl + .", "恢复或核对中断任务" to "Ctrl + Shift + R",
                "收起面板" to "Esc").forEach { (title, shortcut) ->
                Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(title, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    Kbd(shortcut)
                }
            }
        }
    }
}

@Composable
internal fun BranchAction(onClick: () -> Unit) {
    val icon = LocalDesktopGit.current?.icon ?: AppIcons.Forward
    Row(Modifier.clip(RoundedCornerShape(5.dp)).clickable(onClick = onClick).padding(horizontal = 5.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Icon(icon, null, Modifier.size(13.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("分叉", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
