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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.abzmdbzb.chat.model.ContextUsageSnapshot
import com.abzmdbzb.chat.ui.theme.appSansFont


private val SystemColor = Color(0xFF6B8FAD)
private val ToolsColor = Color(0xFF7E9C82)
private val MessagesColor = Color(0xFFB59B6D)
private val ConnectorsColor = Color(0xFF8C86A3)
private val SkillsColor = Color(0xFF9E7B78)

/** 输入框中的上下文用量入口：单独圆环显示最近一次请求占比，悬浮显示用量摘要。 */
@Composable
internal fun ContextUsageChip(usage: ContextUsageSnapshot?, expanded: Boolean = false, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val track = colors.onSurfaceVariant.copy(alpha = 0.32f)
    val progress = if ((usage?.ratio ?: 0f) >= 0.85f) colors.error else colors.onSurface.copy(alpha = 0.88f)
    Box {
        Row(
            Modifier.clip(CircleShape)
                .background(colors.onSurfaceVariant.copy(alpha = 0.14f))
                .hoverable(interaction)
                .clickable(interactionSource = interaction, indication = null, onClickLabel = "上下文用量", onClick = onClick)
                .padding(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Canvas(Modifier.size(20.dp)) {
                val stroke = Stroke(2.2.dp.toPx())
                drawCircle(track, style = stroke)
                val ratio = usage?.ratio ?: 0f
                if (ratio > 0f) drawArc(progress, -90f, 360f * ratio, false, style = stroke)
            }
        }
        if (hovered && !expanded) {
            Popup(
                alignment = Alignment.TopCenter,
                offset = with(density) { IntOffset(0, (-10).dp.toPx().toInt()) },
                properties = PopupProperties(focusable = false),
            ) {
                val tipBg = colors.inverseSurface
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        contextUsageTooltip(usage),
                        fontSize = 12.sp,
                        fontFamily = appSansFont(),
                        color = colors.inverseOnSurface,
                        maxLines = 1,
                        modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(tipBg)
                            .padding(horizontal = 11.dp, vertical = 6.dp),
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
    if (usage == null || usage.limitTokens <= 0) {
        "上下文用量 · 暂无数据"
    } else {
        "${usage.percentText} · ${usage.totalTokens.tokensText()} / ${usage.limitTokens.tokensText()} 上下文已使用"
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
