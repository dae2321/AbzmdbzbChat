package com.abzmdbzb.chat.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.abzmdbzb.chat.AppController
import com.abzmdbzb.chat.model.ContextUsageSnapshot
import com.abzmdbzb.chat.ui.theme.appSansFont
import kotlinx.coroutines.delay


private val SystemColor = Color(0xFF6B8FAD)
private val ToolsColor = Color(0xFF7E9C82)
private val MessagesColor = Color(0xFFB59B6D)
private val ConnectorsColor = Color(0xFF8C86A3)
private val SkillsColor = Color(0xFF9E7B78)

/**
 * 上下文用量悬浮窗：贴着窗口右边缘展开。
 *
 * 用户反馈浮窗原先浮在中间偏右、与右侧面板割裂；这里改为靠右对齐，
 * 视觉上与右侧图标栏展开的面板连成一体。
 */
/**
 * 贴右悬浮窗的定位计算：水平贴窗口右边缘，垂直居中于锚点。
 *
 * 抽成独立函数便于单测验证边界（窗口太窄、浮窗太高时不会溢出）。
 */
internal fun contextFloatingPosition(
    anchorBounds: IntRect,
    windowSize: IntSize,
    popupContentSize: IntSize,
): IntOffset {
    val x = (windowSize.width - popupContentSize.width - 6).coerceAtLeast(6)
    val y = (anchorBounds.center.y - popupContentSize.height / 2)
        .coerceIn(6, (windowSize.height - popupContentSize.height - 6).coerceAtLeast(6))
    return IntOffset(x, y)
}

@Composable
internal fun ContextUsageFloatingCard(
    controller: AppController,
    onDismiss: () -> Unit,
) {
    val position = remember {
        object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect, windowSize: IntSize,
                layoutDirection: LayoutDirection, popupContentSize: IntSize,
            ): IntOffset = contextFloatingPosition(anchorBounds, windowSize, popupContentSize)
        }
    }
    Popup(
        popupPositionProvider = position,
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = true),
    ) {
        ContextFloatingCard(controller = controller, onDismiss = onDismiss)
    }
}

/** 输入框工具条中的上下文用量入口：小圆环显示最近一次请求占比，悬浮显示用量摘要，点击展开右侧上下文面板。 */
@Composable
internal fun ContextUsageChip(usage: ContextUsageSnapshot?, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val interaction = remember { MutableInteractionSource() }
    val hoveredRaw by interaction.collectIsHoveredAsState()
    // 悬停意图延迟 + 离开宽限期：避免鼠标划过时提示反复出现/消失造成闪烁。
    var hovered by remember { mutableStateOf(false) }
    LaunchedEffect(hoveredRaw) {
        if (hoveredRaw) {
            delay(220)
            hovered = true
        } else {
            delay(180)
            hovered = false
        }
    }
    val track = colors.onSurfaceVariant.copy(alpha = 0.28f)
    val progress = if ((usage?.ratio ?: 0f) >= 0.85f) colors.error else colors.primary
    Box {
        Row(
            Modifier.clip(CircleShape)
                .hoverable(interaction)
                .clickable(interactionSource = interaction, indication = null, onClickLabel = "上下文用量", onClick = onClick)
                .padding(2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Canvas(Modifier.size(16.dp)) {
                val stroke = Stroke(1.8.dp.toPx())
                drawCircle(track, style = stroke)
                val ratio = usage?.ratio ?: 0f
                if (ratio > 0f) drawArc(progress, -90f, 360f * ratio, false, style = stroke)
            }
        }
        if (hovered) {
            // 锚点定位：提示始终在圆环正上方居中，并夹在窗口内，不会跑到屏幕边缘。
            val tipPosition = remember {
                object : PopupPositionProvider {
                    override fun calculatePosition(
                        anchorBounds: IntRect, windowSize: IntSize,
                        layoutDirection: LayoutDirection, popupContentSize: IntSize,
                    ): IntOffset {
                        val x = (anchorBounds.center.x - popupContentSize.width / 2)
                            .coerceIn(8, (windowSize.width - popupContentSize.width - 8).coerceAtLeast(8))
                        val y = (anchorBounds.top - popupContentSize.height - 8).coerceAtLeast(8)
                        return IntOffset(x, y)
                    }
                }
            }
            Popup(
                popupPositionProvider = tipPosition,
                properties = PopupProperties(focusable = false),
            ) {
                val tipBg = colors.inverseSurface
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        contextUsageTooltip(usage),
                        fontSize = 11.5.sp,
                        fontFamily = appSansFont(),
                        color = colors.inverseOnSurface,
                        maxLines = 2,
                        modifier = Modifier.widthIn(max = 260.dp)
                            .clip(RoundedCornerShape(8.dp)).background(tipBg)
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                    Canvas(Modifier.size(10.dp, 5.dp)) {
                        drawPath(Path().apply {
                            moveTo(0f, 0f)
                            lineTo(size.width, 0f)
                            lineTo(size.width / 2f, size.height)
                            close()
                        }, tipBg)
                    }
                }
            }
        }
    }
}

private fun contextUsageTooltip(usage: ContextUsageSnapshot?): String =
    when {
        usage == null -> "上下文用量 · 发送消息后统计"
        usage.limitTokens <= 0 -> if (usage.totalTokens > 0) {
            "约 ${usage.totalTokens.tokensText()} tokens · 模型上下文窗口未知"
        } else "上下文用量 · 暂无用量数据"
        else -> {
            val suffix = if (usage.reportedPromptTokens <= 0) "（估算）" else ""
            "${usage.percentText} · ${usage.totalTokens.tokensText()} / ${usage.limitTokens.tokensText()} 上下文已使用$suffix"
        }
    }

/** 上下文用量弹窗：与 WorkBuddy 一致的构成占比与分类明细。 */
@Composable
internal fun ContextUsageDetails(usage: ContextUsageSnapshot?, onDismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    data class UsageItem(val label: String, val tokens: Int, val color: Color)
    val items = listOf(
        UsageItem("系统提示词", usage?.systemPromptTokens ?: 0, SystemColor),
        UsageItem("工具及子智能体", usage?.toolsTokens ?: 0, ToolsColor),
        UsageItem("对话消息", usage?.messagesTokens ?: 0, MessagesColor),
        UsageItem("连接器及 MCP", usage?.connectorsTokens ?: 0, ConnectorsColor),
        UsageItem("技能", usage?.skillsTokens ?: 0, SkillsColor),
    )
    val shape = RoundedCornerShape(12.dp)
    Column(
        Modifier.width(340.dp)
            .shadow(14.dp, shape, ambientColor = Color(0x40000000), spotColor = Color(0x66000000))
            .clip(shape)
            .background(studioDialogSurface())
            .border(1.dp, colors.outline.copy(alpha = 0.85f), shape)
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("上下文用量", Modifier.weight(1f), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
            StudioIconButton(AppIcons.Close, "关闭", onClick = onDismiss, size = 26.dp)
        }
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                usage?.percentText ?: "—",
                fontSize = 30.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = appSansFont(),
                color = colors.onSurface,
            )
            Spacer(Modifier.width(9.dp))
            Text(
                if (usage != null && usage.limitTokens > 0) {
                    "已使用 ${usage.totalTokens.tokensText()} / ${usage.limitTokens.tokensText()}"
                } else "等待模型上下文窗口信息",
                fontSize = 14.sp,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 4.dp),
            )
        }
        Row(
            Modifier.fillMaxWidth().height(9.dp).clip(RoundedCornerShape(5.dp))
                .background(colors.surfaceContainerHigh),
        ) {
            items.forEach { item ->
                val weight = if (usage != null && usage.limitTokens > 0) {
                    item.tokens.toFloat() / usage.limitTokens.toFloat()
                } else 0f
                if (weight > 0f) {
                    Box(Modifier.weight(weight).fillMaxHeight().background(item.color))
                }
            }
            if (usage != null && usage.ratio < 1f) {
                Box(Modifier.weight(1f - usage.ratio).fillMaxWidth())
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items.forEach { item ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(9.dp).clip(CircleShape).background(item.color))
                    Spacer(Modifier.width(10.dp))
                    Text(item.label, fontSize = 13.5.sp, color = colors.onSurface, modifier = Modifier.weight(1f))
                    Text(
                        if (usage == null) "—" else if (usage.limitTokens <= 0) item.tokens.tokensText() else "%.1f%%".format(usage.categoryPercent(item.tokens)),
                        fontSize = 12.5.sp,
                        color = colors.onSurfaceVariant,
                        fontFamily = appSansFont(),
                    )
                }
            }
        }
    }
}

private fun Int.tokensText(): String = when {
    this >= 1_000_000 -> "%.2fM".format(this / 1_000_000f)
    this >= 1_000 -> "%.1fK".format(this / 1_000f)
    else -> toString()
}
