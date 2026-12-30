package com.abzmdbzb.chat.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.abzmdbzb.chat.AppController
import com.abzmdbzb.chat.core.store.formatLocalDateTime
import com.abzmdbzb.chat.core.store.formatLocalMonthDayTime
import com.abzmdbzb.chat.core.store.isDesktopPlatform
import com.abzmdbzb.chat.model.ContextUsageSnapshot
import com.abzmdbzb.chat.model.RoleShareKind
import com.abzmdbzb.chat.model.SessionInsightsStats
import com.abzmdbzb.chat.model.SessionTokenTotals
import com.abzmdbzb.chat.model.buildSessionInsights
import com.abzmdbzb.chat.model.formatIntGrouped
import com.abzmdbzb.chat.model.rawMessageLabel
import com.abzmdbzb.chat.ui.theme.AppColors
import com.abzmdbzb.chat.ui.theme.appMonoFont
import kotlin.math.roundToInt

/** 「会话洞察」弹窗与独立弹出窗口的共享状态。 */
object SessionInsightsState {
    var open by mutableStateOf(false)
        private set
    var conversationId by mutableStateOf("")
        private set
    var detached by mutableStateOf(false)
        private set
    var maximized by mutableStateOf(false)
        private set

    fun open(conversationId: String) {
        this.conversationId = conversationId
        this.open = true
        this.detached = false
        this.maximized = false
    }

    fun detach() {
        if (open) {
            detached = true
            maximized = false
        }
    }

    fun attach() {
        detached = false
    }

    fun toggleMaximized() {
        maximized = !maximized
    }

    fun close() {
        open = false
        detached = false
        maximized = false
    }
}

/** 会话菜单 / 命令面板 / 上下文面板共用入口；插件停用时引导到插件设置，不展示空界面。 */
internal fun openSessionInsights(
    controller: AppController,
    conversationId: String = controller.activeConversation().id,
) {
    if (controller.sessionInsightsService() == null) {
        controller.notice = "会话洞察插件已停用，请在插件设置中启用"
        controller.settingsOpen = true
        controller.settingsTab = "plugins"
        return
    }
    SessionInsightsState.open(conversationId)
}

/** 主窗口内的会话详情弹窗（非 detached 时显示）。 */
@Composable
internal fun SessionInsightsOverlay(controller: AppController) {
    if (!SessionInsightsState.open || SessionInsightsState.detached) return
    val maximized = SessionInsightsState.maximized
    Dialog(
        onDismissRequest = { SessionInsightsState.close() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        var shown by remember { mutableStateOf(false) }
        androidx.compose.runtime.LaunchedEffect(Unit) { shown = true }
        val alpha by animateFloatAsState(if (shown) 1f else 0f, tween(160), label = "insightsAlpha")
        val scale by animateFloatAsState(
            if (shown) 1f else 0.975f,
            spring(dampingRatio = 0.88f, stiffness = 560f),
            label = "insightsScale",
        )
        BoxWithConstraints(
            Modifier.fillMaxSize().padding(if (maximized) 0.dp else 24.dp),
            contentAlignment = Alignment.Center,
        ) {
            val w = if (maximized) maxWidth else minOf(700.dp, maxWidth)
            val h = if (maximized) maxHeight else minOf(880.dp, maxHeight)
            val colors = MaterialTheme.colorScheme
            val shape = RoundedCornerShape(if (maximized) 0.dp else 14.dp)
            Box(
                Modifier.width(w).height(h)
                    .graphicsLayer {
                        this.alpha = alpha
                        scaleX = scale
                        scaleY = scale
                    }
                    .then(
                        if (maximized) Modifier
                        else Modifier.shadow(
                            24.dp, shape,
                            ambientColor = Color(0x40000000),
                            spotColor = if (studioIsDark()) Color(0x9E000000) else Color(0x32000000),
                        )
                    )
                    .clip(shape),
            ) {
                SessionInsightsContent(
                    controller = controller,
                    conversationId = SessionInsightsState.conversationId,
                    maximized = maximized,
                    onPopOut = { SessionInsightsState.detach() },
                    onToggleMaximize = { SessionInsightsState.toggleMaximized() },
                    onClose = { SessionInsightsState.close() },
                    modifier = Modifier.fillMaxSize(),
                )
                if (!maximized) {
                    Box(Modifier.matchParentSize().border(1.dp, colors.outlineVariant.copy(alpha = 0.75f), shape))
                }
            }
        }
    }
}

/** 图2「会话详情」统计主体：同时供主窗口弹窗与桌面独立窗口复用。 */
@Composable
internal fun SessionInsightsContent(
    controller: AppController,
    conversationId: String,
    modifier: Modifier = Modifier,
    inDetachedWindow: Boolean = false,
    maximized: Boolean = false,
    onPopOut: () -> Unit = {},
    onAttach: () -> Unit = {},
    onToggleMaximize: () -> Unit = {},
    onClose: () -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    val conv = controller.allConversations().firstOrNull { it.id == conversationId } ?: controller.activeConversation()
    val stats = remember(conv.messages) { buildSessionInsights(conv) }
    val rawLimit = controller.contextWindowLimitFor(conv)
    val snapshot = (controller.contextUsageFor(conv.id) ?: ContextUsageSnapshot(limitTokens = rawLimit, model = conv.model))
        .let { s -> if (s.limitTokens <= 0 && rawLimit > 0) s.copy(limitTokens = rawLimit) else s }
    val modelKey = conv.model.ifBlank { controller.activeChatModel }

    Column(modifier.fillMaxSize().background(colors.surface)) {
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 14.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(conv.title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(5.dp))
                Text(
                    "${controller.modelLabel(modelKey)} · ${formatLocalDateTime(conv.createdAt)}",
                    fontSize = 12.sp, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            if (isDesktopPlatform && !inDetachedWindow) {
                StudioIconButton(AppIcons.PopOut, "弹出独立窗口", onPopOut, size = 30.dp)
            }
            if (inDetachedWindow) {
                StudioButton("放回主窗口", onClick = onAttach, compact = true)
                Spacer(Modifier.width(4.dp))
            }
            if (!inDetachedWindow) {
                StudioIconButton(
                    if (maximized) AppIcons.Restore else AppIcons.Maximize,
                    if (maximized) "还原窗口" else "最大化",
                    onToggleMaximize,
                    size = 30.dp,
                )
            }
            StudioIconButton(AppIcons.Close, "关闭", onClose, size = 30.dp)
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(colors.outlineVariant.copy(alpha = 0.7f)))

        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "context") {
                InsightsPanel {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("上下文", Modifier.weight(1f), fontSize = 12.5.sp, color = colors.onSurfaceVariant)
                        Text(
                            if (snapshot.limitTokens > 0) "${formatIntGrouped(snapshot.totalTokens)} / ${formatIntGrouped(snapshot.limitTokens)}"
                            else formatIntGrouped(snapshot.totalTokens),
                            fontSize = 12.sp, fontFamily = appMonoFont(), color = colors.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    val ratio = snapshot.ratio
                    Box(
                        Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp))
                            .background(colors.surfaceContainerHighest),
                    ) {
                        if (ratio > 0f) Box(Modifier.fillMaxWidth(ratio).fillMaxHeight().background(AppColors.Terracotta))
                    }
                    Spacer(Modifier.height(8.dp))
                    Text("已使用 ${snapshot.percentText}", fontSize = 12.sp, color = colors.onSurfaceVariant)
                }
            }

            item(key = "counts") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        QuadStat("消息", stats.messageCount.toString(), Modifier.weight(1f))
                        QuadStat("用户", stats.userCount.toString(), Modifier.weight(1f))
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        QuadStat("助手", stats.assistantCount.toString(), Modifier.weight(1f))
                        QuadStat("成本", stats.costText ?: "—", Modifier.weight(1f))
                    }
                }
            }

            item(key = "session-totals") {
                TokenMetricsCard(
                    "会话总计", stats.sessionTotals,
                    footnote = when {
                        stats.sessionTotals.usageSamples == 0 ->
                            "Token 来自模型接口返回的 usage。历史消息未保存该字段无法追溯；新发送的回复已开启流式用量上报，会自动累计。"
                        stats.sessionTotals.usageSamples < stats.assistantCount ->
                            "已统计 ${stats.sessionTotals.usageSamples}/${stats.assistantCount} 条助手回复的上报用量。推理与缓存写入在上游未返回对应字段时显示 —；成本未配置单价显示 —。"
                        else ->
                            "已统计全部有上报的回复。推理与缓存写入在上游未返回对应字段时显示 —；成本未配置模型单价显示 —。"
                    },
                )
            }

            item(key = "last-assistant") {
                TokenMetricsCard(
                    "最近一条助手消息", stats.lastAssistantTotals,
                    footnote = if (stats.lastAssistantTotals?.usageSamples == 0) "该条回复未记录到上游 usage，发送新回复后可查看。" else null,
                )
            }

            item(key = "role-share") {
                RoleShareSection(stats)
            }

            item(key = "raw-header") {
                Text("原始消息", fontSize = 12.sp, color = colors.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
            }

            items(conv.messages.asReversed(), key = { it.id }) { msg ->
                val usage = msg.usage
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp)).background(colors.surfaceContainer)
                        .padding(horizontal = 13.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        rawMessageLabel(msg), Modifier.weight(1f), fontSize = 12.sp, color = colors.onSurface,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.width(12.dp))
                    Text(
                        buildString {
                            if (usage != null) {
                                append(formatIntGrouped(usage.promptTokens)).append(" / ").append(formatIntGrouped(usage.completionTokens))
                                append("  ")
                            }
                            append(formatLocalMonthDayTime(msg.createdAt))
                        },
                        fontSize = 11.5.sp, fontFamily = appMonoFont(), color = colors.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun InsightsPanel(content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(MaterialTheme.colorScheme.surfaceContainer)
            .then(Modifier)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(0.dp),
        content = content,
    )
}

@Composable
private fun QuadStat(label: String, value: String, modifier: Modifier = Modifier) {
    Column(
        modifier.clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text(label, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(5.dp))
        Text(value, fontSize = 17.sp, fontFamily = appMonoFont(), color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
private fun TokenMetricsCard(title: String, totals: SessionTokenTotals?, footnote: String? = null) {
    val hasUsage = totals != null && totals.usageSamples > 0
    val items = listOf<Pair<String, String>>(
        "输入" to if (hasUsage) formatIntGrouped(totals.input) else "—",
        "输出" to if (hasUsage) formatIntGrouped(totals.output) else "—",
        "推理" to (totals?.reasoning?.let(::formatIntGrouped) ?: "—"),
        "缓存读取" to if (hasUsage) formatIntGrouped(totals.cacheRead) else "—",
        "缓存写入" to (totals?.cacheWrite?.let(::formatIntGrouped) ?: "—"),
        "缓存命中" to if (hasUsage) totals.cacheHitText else "—",
    )
    InsightsPanel {
        Text(title, fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(10.dp))
        items.chunked(3).forEachIndexed { rowIndex, row ->
            if (rowIndex > 0) Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth()) {
                row.forEach { (label, value) ->
                    Column(Modifier.weight(1f)) {
                        Text(label, fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(3.dp))
                        Text(value, fontSize = 15.sp, fontFamily = appMonoFont(), color = MaterialTheme.colorScheme.onSurface)
                    }
                }
            }
        }
        if (footnote != null) {
            Spacer(Modifier.height(10.dp))
            Text(footnote, fontSize = 10.5.sp, lineHeight = 15.sp, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f))
        }
    }
}

@Composable
private fun RoleShareSection(stats: SessionInsightsStats) {
    val colors = MaterialTheme.colorScheme
    val segments = listOf(
        Triple(RoleShareKind.USER, "用户", AppColors.Emerald),
        Triple(RoleShareKind.ASSISTANT, "助手", AppColors.Terracotta),
        Triple(RoleShareKind.TOOL, "工具调用", AppColors.Amber),
        Triple(RoleShareKind.SYSTEM, "系统", colors.outline),
    )
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp))) {
            val nonZero = segments.filter { stats.roleFraction(it.first) > 0f }
            if (nonZero.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxHeight().background(colors.surfaceContainerHighest))
            } else {
                nonZero.forEach { (kind, _, color) ->
                    Box(Modifier.weight(stats.roleFraction(kind)).fillMaxHeight().background(color))
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            segments.forEach { (kind, label, color) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(6.dp).clip(CircleShape).background(color))
                    Spacer(Modifier.width(5.dp))
                    Text("$label ${(stats.roleFraction(kind) * 100f).roundToInt()}%", fontSize = 11.sp, color = colors.onSurfaceVariant)
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "占比按各类消息内容长度估算；推理与缓存写入仅在模型接口上报时统计，成本未配置单价。",
            fontSize = 10.5.sp, color = colors.onSurfaceVariant.copy(alpha = 0.8f), lineHeight = 15.sp,
        )
    }
}
