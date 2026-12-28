package com.abzmdbzb.chat.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.abzmdbzb.chat.AppController
import com.abzmdbzb.chat.model.ContextUsageSnapshot
import com.abzmdbzb.chat.ui.theme.appSansFont
import com.abzmdbzb.chat.ui.StudioDialog

private val SystemColor = Color(0xFF5B6CF6)
private val ToolsColor = Color(0xFF2BB673)
private val MessagesColor = Color(0xFFF59E2B)
private val ConnectorsColor = Color(0xFFA46BF0)
private val SkillsColor = Color(0xFFEC5B9A)

/** 输入框中的上下文用量入口：显示最近一次请求占上下文窗口的比例。 */
@Composable
internal fun ContextUsageChip(usage: ContextUsageSnapshot?, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val label = usage?.takeIf { it.limitTokens > 0 }?.percentText
    Row(
        Modifier.clip(RoundedCornerShape(7.dp))
            .background(colors.surfaceContainerHigh)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(7.dp).clip(CircleShape).background(
            if (label == null) colors.outline
            else if (usage.ratio >= 0.85f) Color(0xFFE05555)
            else ToolsColor
        ))
        Spacer(Modifier.width(5.dp))
        Text(
            if (label == null) "上下文用量" else "上下文 $label",
            fontSize = 11.5.sp,
            fontFamily = appSansFont(),
            color = colors.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Codex 风格上下文用量弹窗：按实际请求构成展示分类占比与进度条。 */
@Composable
internal fun ContextUsageDialog(usage: ContextUsageSnapshot?, onDismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    data class UsageItem(val label: String, val tokens: Int, val color: Color)
    val items = listOf(
        UsageItem("系统提示词", usage?.systemPromptTokens ?: 0, SystemColor),
        UsageItem("工具及子智能体", usage?.toolsTokens ?: 0, ToolsColor),
        UsageItem("对话消息", usage?.messagesTokens ?: 0, MessagesColor),
        UsageItem("连接器及 MCP", usage?.connectorsTokens ?: 0, ConnectorsColor),
        UsageItem("技能", usage?.skillsTokens ?: 0, SkillsColor),
    )
    val source = when {
        usage == null -> "尚无请求，发送消息后显示实际构成"
        usage.reportedPromptTokens > 0 -> "上游实际用量 ${usage.reportedPromptTokens.tokensText()} · 分类按请求构成估算"
        else -> "本地估算（3 字符 ≈ 1 token），上游返回用量后自动校准"
    }
    StudioDialog(
        title = "上下文用量",
        subtitle = usage?.model?.takeIf { it.isNotBlank() },
        onDismiss = onDismiss,
        width = 420.dp,
        footer = {
            Text(source, fontSize = 11.sp, color = colors.onSurfaceVariant, modifier = Modifier.weight(1f))
            StudioButton("关闭", onDismiss, compact = true)
        },
    ) {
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
                val weight = if (usage != null && usage.totalTokens > 0) {
                    item.tokens.toFloat() / usage.totalTokens.toFloat()
                } else 0f
                if (weight > 0f) {
                    Box(Modifier.weight(weight).fillMaxWidth().background(item.color))
                }
            }
            if (usage != null && usage.ratio < 1f) {
                Box(Modifier.weight(1f - usage.ratio).fillMaxWidth())
            }
        }
        Spacer(Modifier.height(4.dp))
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items.forEach { item ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(9.dp).clip(CircleShape).background(item.color))
                    Spacer(Modifier.width(10.dp))
                    Text(item.label, fontSize = 13.5.sp, color = colors.onSurface, modifier = Modifier.weight(1f))
                    Text(
                        "%.1f%%".format(usage?.categoryPercent(item.tokens) ?: 0f),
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
