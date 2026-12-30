package com.abzmdbzb.chat.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.zIndex
import com.abzmdbzb.chat.AppController
import com.abzmdbzb.chat.model.PlanStepStatus
import com.abzmdbzb.chat.model.Role
import com.abzmdbzb.chat.model.ToolStatus
import com.abzmdbzb.chat.model.buildConversationSummary
import com.abzmdbzb.chat.model.currentRun
import com.abzmdbzb.chat.model.formatDurationMs
import com.abzmdbzb.chat.ui.theme.AppColors
import com.abzmdbzb.chat.ui.theme.appMonoFont
import kotlin.math.roundToInt

internal val DesktopSidePanel.label: String
    get() = when (this) {
        DesktopSidePanel.CONTEXT -> "上下文"
        DesktopSidePanel.GIT -> "Git 改动"
        DesktopSidePanel.TRACKING -> "任务跟踪"
        DesktopSidePanel.CHANGES -> "变更审查"
        DesktopSidePanel.FILES -> "文件"
        DesktopSidePanel.TERMINAL -> "终端"
        DesktopSidePanel.BROWSER -> "浏览器"
        DesktopSidePanel.OVERVIEW -> "摘要"
    }

internal val DesktopSidePanel.icon: ImageVector
    get() = when (this) {
        DesktopSidePanel.CONTEXT -> AppIcons.PieChart
        DesktopSidePanel.GIT -> AppIcons.GitBranch
        DesktopSidePanel.TRACKING -> AppIcons.Activity
        DesktopSidePanel.CHANGES -> AppIcons.Compare
        DesktopSidePanel.FILES -> AppIcons.Folder
        DesktopSidePanel.TERMINAL -> AppIcons.Terminal
        DesktopSidePanel.BROWSER -> AppIcons.Globe
        DesktopSidePanel.OVERVIEW -> AppIcons.File
    }

private val tooltipLeftPosition = object : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset = IntOffset(
        x = (anchorBounds.left - popupContentSize.width - 8).coerceAtLeast(4),
        y = anchorBounds.top + (anchorBounds.height - popupContentSize.height) / 2,
    )
}

/** 右侧常驻窄图标栏：按用户自定义顺序与显隐渲染面板图标，底部提供「侧栏面板」设置入口。 */
@Composable
internal fun SidePanelIconRail(view: WorkspaceView, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    var settingsOpen by remember { mutableStateOf(false) }
    Column(
        modifier.width(48.dp).fillMaxHeight().background(colors.surfaceContainerLowest),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(colors.outlineVariant.copy(alpha = 0.6f)))
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            view.visiblePanels.forEach { panel ->
                RailIconButton(
                    icon = if (panel == DesktopSidePanel.GIT) LocalDesktopGit.current?.icon ?: panel.icon else panel.icon,
                    label = panel.label,
                    active = view.pane == panel,
                    onClick = { view.toggle(panel) },
                )
            }
        }
        Box(Modifier.fillMaxWidth().padding(horizontal = 8.dp).height(1.dp).background(colors.outlineVariant.copy(alpha = 0.6f)))
        Box(Modifier.padding(vertical = 7.dp), contentAlignment = Alignment.Center) {
            StudioIconButton(AppIcons.Tune, "侧栏面板", onClick = { settingsOpen = true }, size = 32.dp)
        }
    }
    if (settingsOpen) SidePanelSettingsDialog(view, onDismiss = { settingsOpen = false })
}

@Composable
private fun RailIconButton(icon: ImageVector, label: String, active: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Box {
        Box(
            Modifier.size(36.dp).clip(RoundedCornerShape(9.dp))
                .background(when {
                    active -> colors.surfaceContainerHigh
                    hovered -> colors.surfaceContainer
                    else -> Color.Transparent
                })
                .hoverable(interaction)
                .clickable(interactionSource = interaction, indication = null, onClickLabel = label, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, label, Modifier.size(18.dp), tint = if (active) colors.primary else colors.onSurfaceVariant)
        }
        if (hovered) {
            Popup(popupPositionProvider = tooltipLeftPosition, properties = PopupProperties(focusable = false)) {
                Text(
                    label, fontSize = 12.sp, color = colors.inverseOnSurface,
                    modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(colors.inverseSurface)
                        .padding(horizontal = 9.dp, vertical = 5.dp),
                )
            }
        }
    }
}

/** 图4「侧栏面板」设置弹窗：拖拽手柄排序、开关控制显隐、「全部显示」。 */
@Composable
internal fun SidePanelSettingsDialog(view: WorkspaceView, onDismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val rowHeight = 48.dp
    val rowHeightPx = with(density) { rowHeight.toPx() }
    var dragKey by remember { mutableStateOf<String?>(null) }
    var dragOffsetY by remember { mutableStateOf(0f) }

    StudioDialog(
        title = "侧栏面板",
        subtitle = "选择侧栏显示哪些面板。隐藏的面板会保留数据，仍可通过命令面板打开。",
        onDismiss = onDismiss,
        width = 440.dp,
        icon = AppIcons.Tune,
        contentScrollable = false,
        footer = {
            StudioButton("全部显示", onClick = { view.showAllPanels() })
            Spacer(Modifier.weight(1f))
            StudioButton("完成", onClick = onDismiss, primary = true)
        },
    ) {
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                .background(colors.surfaceContainerLow)
                .padding(horizontal = 10.dp, vertical = 4.dp),
        ) {
            view.panelOrder.forEach { panel ->
                val isDragging = dragKey == panel.name
                Row(
                    Modifier.fillMaxWidth().height(rowHeight)
                        .zIndex(if (isDragging) 1f else 0f)
                        .graphicsLayer { translationY = if (isDragging) dragOffsetY else 0f }
                        .background(if (isDragging) colors.surfaceContainerHigh else Color.Transparent)
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        AppIcons.DragHandle, "拖拽排序",
                        Modifier.size(20.dp)
                            .pointerInput(panel.name) {
                                detectDragGestures(
                                    onDragStart = { dragKey = panel.name; dragOffsetY = 0f },
                                    onDragEnd = { dragKey = null; dragOffsetY = 0f },
                                    onDragCancel = { dragKey = null; dragOffsetY = 0f },
                                ) { change, amount ->
                                    change.consume()
                                    if (dragKey != panel.name) return@detectDragGestures
                                    dragOffsetY += amount.y
                                    val steps = (dragOffsetY / rowHeightPx).roundToInt()
                                    if (steps != 0) {
                                        val current = view.panelOrder.indexOf(panel)
                                        val target = (current + steps).coerceIn(0, view.panelOrder.size - 1)
                                        val moved = target - current
                                        if (moved != 0) {
                                            view.movePanel(panel, moved)
                                            dragOffsetY -= moved * rowHeightPx
                                        }
                                    }
                                }
                            },
                        tint = colors.onSurfaceVariant.copy(alpha = 0.75f),
                    )
                    Spacer(Modifier.width(8.dp))
                    StudioSwitch(
                        checked = panel in view.visiblePanels,
                        onCheckedChange = { view.setPanelVisible(panel, it) },
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(panel.label, Modifier.weight(1f), fontSize = 13.sp, color = colors.onSurface, maxLines = 1)
                }
            }
        }
    }
}

/** 「任务跟踪」侧栏：当前任务阶段、执行计划步骤与按时间排列的真实工具/引导执行记录。 */
@Composable
internal fun SessionTrackingPanel(controller: AppController, onClose: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val conv = controller.activeConversation()
    val running = controller.generatingConversationId == conv.id
    val run = conv.currentRun()
    val summary = remember(conv, running) { buildConversationSummary(conv, running) }
    var openMessageId by remember(conv.id) { mutableStateOf("") }
    val timeline = remember(conv.messages) {
        conv.messages.filter { (it.role == Role.TOOL) || (it.role == Role.USER && it.guidance) }
            .sortedByDescending { it.createdAt }.take(60)
    }

    Column(Modifier.fillMaxSize().background(colors.surface)) {
        Row(
            Modifier.fillMaxWidth().height(46.dp).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(AppIcons.Activity, null, Modifier.size(17.dp), tint = colors.primary)
            Spacer(Modifier.width(8.dp))
            Text("任务跟踪", Modifier.weight(1f), fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
            StudioIconButton(AppIcons.Close, "关闭面板", onClose, size = 28.dp)
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(colors.outlineVariant.copy(alpha = 0.6f)))
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                    .background(colors.surfaceContainerLow)
                    .padding(horizontal = 12.dp, vertical = 11.dp),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("当前任务", fontSize = 12.sp, color = colors.onSurfaceVariant)
                    Spacer(Modifier.weight(1f))
                    StudioBadge(summary.statusLabel, color = if (running) colors.primary else AppColors.Emerald)
                }
                Spacer(Modifier.height(8.dp))
                Text(summary.goal, fontSize = 13.sp, lineHeight = 19.sp, color = colors.onSurface, maxLines = 4, overflow = TextOverflow.Ellipsis)
                if (run != null) {
                    Spacer(Modifier.height(8.dp))
                    Text("阶段：${run.stage.label}", fontSize = 11.5.sp, color = colors.onSurfaceVariant)
                }
                if (summary.lastError.isNullOrBlank().not()) {
                    Spacer(Modifier.height(6.dp))
                    Text("最近错误：${summary.lastError}", fontSize = 11.5.sp, lineHeight = 16.sp, color = AppColors.Rose, maxLines = 4,
                        overflow = TextOverflow.Ellipsis)
                }
            }

            if (conv.plan.isNotEmpty()) {
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                        .background(colors.surfaceContainerLow)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    Text("计划步骤 ${summary.planDone}/${summary.planTotal}", fontSize = 12.5.sp, fontWeight = FontWeight.Medium,
                        color = colors.onSurface)
                    Spacer(Modifier.height(8.dp))
                    conv.plan.forEach { step ->
                        val done = step.status == PlanStepStatus.COMPLETED
                        val active = step.status == PlanStepStatus.IN_PROGRESS
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier.size(14.dp).clip(RoundedCornerShape(7.dp))
                                    .background(if (done) AppColors.Emerald else Color.Transparent),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (!done) Box(Modifier.size(8.dp).clip(RoundedCornerShape(4.dp))
                                    .background(if (active) colors.primary else colors.outlineVariant))
                            }
                            Spacer(Modifier.width(9.dp))
                            Text(
                                step.title, Modifier.weight(1f), fontSize = 12.5.sp, lineHeight = 17.sp,
                                fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
                                color = if (done) colors.onSurfaceVariant else colors.onSurface,
                                maxLines = 2, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                    .background(colors.surfaceContainerLow)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                Text("执行记录 (${timeline.size})", fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
                if (timeline.isEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Text("当前会话还没有工具执行或引导记录", fontSize = 12.sp, color = colors.onSurfaceVariant)
                } else {
                    Spacer(Modifier.height(6.dp))
                    timeline.forEach { msg ->
                        val isGuidance = msg.guidance
                        val status = msg.toolReceipt?.status
                        val dotColor = when {
                            isGuidance -> AppColors.Sky
                            status == ToolStatus.FAILED || status == ToolStatus.TIMED_OUT || !msg.toolOk -> AppColors.Rose
                            status == ToolStatus.UNKNOWN -> AppColors.Amber
                            else -> AppColors.Emerald
                        }
                        val firstLine = msg.content.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty()
                        Column(Modifier.fillMaxWidth()) {
                            Row(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp))
                                    .clickable { openMessageId = if (openMessageId == msg.id) "" else msg.id }
                                    .padding(vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(Modifier.size(7.dp).clip(RoundedCornerShape(4.dp)).background(dotColor))
                                Spacer(Modifier.width(9.dp))
                                Text(
                                    if (isGuidance) "引导注入" else msg.toolName.ifBlank { "工具调用" },
                                    Modifier.weight(1f), fontSize = 12.5.sp, fontWeight = FontWeight.Medium,
                                    color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                                if (msg.toolDurationMs > 0L) {
                                    Text(formatDurationMs(msg.toolDurationMs), fontSize = 10.5.sp,
                                        fontFamily = appMonoFont(), color = colors.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 6.dp))
                                }
                                Icon(AppIcons.ChevronRight, null,
                                    Modifier.size(12.dp).rotate(if (openMessageId == msg.id) 90f else 0f),
                                    tint = colors.onSurfaceVariant)
                            }
                            Text(
                                firstLine, fontSize = 11.sp, color = colors.onSurfaceVariant,
                                maxLines = if (openMessageId == msg.id) 8 else 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(start = 16.dp, bottom = 5.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}
