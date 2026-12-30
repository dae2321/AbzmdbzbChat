package com.abzmdbzb.chat.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.abzmdbzb.chat.AppController
import com.abzmdbzb.chat.core.store.TrajectoryEvent
import com.abzmdbzb.chat.core.store.TrajectoryKind
import com.abzmdbzb.chat.core.store.formatLocalMonthDayTime
import com.abzmdbzb.chat.ui.theme.AppColors
import com.abzmdbzb.chat.ui.theme.appMonoFont

/** 轨迹检索与回放窗口状态。 */
object TrajectoryState {
    var open by mutableStateOf(false)
    var conversationId by mutableStateOf("")
        private set

    fun openFor(conversationId: String) {
        this.conversationId = conversationId
        open = true
    }

    fun close() {
        open = false
    }
}

fun openTrajectory(controller: AppController, conversationId: String) {
    TrajectoryState.openFor(conversationId)
}

/** 会话轨迹检索与回放：读取仅追加 JSONL 事件流，支持按类别与全文（含推理和工具输出）检索。 */
@Composable
internal fun TrajectoryDialog(
    controller: AppController,
    conversationId: String,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val events = remember(conversationId) { controller.trajectoryStore.replay(conversationId) }
    val sources = remember(conversationId, events.size) { controller.trajectoryStore.sources(conversationId) }
    var keyword by remember(conversationId) { mutableStateOf("") }
    var kindFilter by remember(conversationId) { mutableStateOf<TrajectoryKind?>(null) }
    val results = remember(conversationId, keyword, kindFilter, events.size) {
        controller.trajectoryStore.search(
            conversationId,
            keyword = keyword,
            kinds = kindFilter?.let { setOf(it) } ?: emptySet(),
        )
    }
    val filters = listOf<TrajectoryKind?>(null) + listOf(
        TrajectoryKind.USER, TrajectoryKind.ASSISTANT, TrajectoryKind.REASONING,
        TrajectoryKind.TOOL_CALL, TrajectoryKind.TOOL_RESULT, TrajectoryKind.GUIDANCE,
        TrajectoryKind.CONTEXT_INJECTION, TrajectoryKind.COMPACTION,
        TrajectoryKind.SUBAGENT, TrajectoryKind.USAGE, TrajectoryKind.SYSTEM_PROMPT,
    )

    StudioDialog(
        title = "轨迹检索与回放",
        subtitle = "仅追加事件流 · 系统提示词、推理、工具调用与结果、上下文注入与子代理调度",
        onDismiss = onDismiss,
        width = 720.dp,
        icon = AppIcons.Activity,
        footer = {
            Text(
                "共 ${events.size} 条事件 · ${sources.size} 个来源",
                fontSize = 11.5.sp,
                fontFamily = appMonoFont(),
                color = colors.onSurfaceVariant,
            )
            Spacer(Modifier.weight(1f))
            StudioButton("关闭", onClick = onDismiss, compact = true)
        },
    ) {
        StudioTextField(
            value = keyword,
            onValueChange = { keyword = it },
            placeholder = "搜索正文、思考、工具输出或来源…",
            leadingIcon = { Icon(AppIcons.Search, null, Modifier.size(16.dp)) },
            trailingIcon = if (keyword.isNotEmpty()) {
                { StudioIconButton(AppIcons.Close, "清空", onClick = { keyword = "" }, size = 26.dp) }
            } else null,
        )
        Spacer(Modifier.height(10.dp))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            filters.forEach { kind ->
                val selected = kindFilter == kind
                val label = kind?.let(::kindLabel) ?: "全部"
                Text(
                    label,
                    fontSize = 11.sp,
                    color = if (selected) colors.onPrimary else colors.onSurfaceVariant,
                    fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                    modifier = Modifier.clip(RoundedCornerShape(7.dp))
                        .background(if (selected) colors.primary else colors.surfaceContainerHigh)
                        .clickable { kindFilter = kind }
                        .padding(horizontal = 9.dp, vertical = 5.dp),
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        if (events.isEmpty()) {
            StudioNotice("该会话尚无轨迹事件；从现在起发送的消息会按仅追加方式记录。")
        } else if (results.isEmpty()) {
            StudioNotice("没有匹配的轨迹事件，试试更换关键词或类别。")
        } else {
            LazyColumn(
                Modifier.fillMaxWidth().heightIn(max = 520.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(results, key = { it.seq }) { event ->
                    TrajectoryRow(event)
                }
            }
        }
    }
}

@Composable
private fun TrajectoryRow(event: TrajectoryEvent) {
    val colors = MaterialTheme.colorScheme
    val kindColor = kindColor(event.kind)
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp))
            .background(colors.surfaceContainer)
            .padding(horizontal = 12.dp, vertical = 9.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "#${event.seq}",
                fontSize = 10.5.sp,
                fontFamily = appMonoFont(),
                color = colors.onSurfaceVariant,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                kindLabel(event.kind),
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Medium,
                color = kindColor,
                modifier = Modifier.clip(RoundedCornerShape(5.dp))
                    .background(kindColor.copy(alpha = 0.12f))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
            if (event.source.isNotBlank()) {
                Spacer(Modifier.width(8.dp))
                Text(
                    event.source,
                    fontSize = 10.5.sp,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            } else {
                Spacer(Modifier.weight(1f))
            }
            val tokens = event.inputTokens + event.outputTokens + event.cachedTokens
            if (tokens > 0) {
                Text(
                    "${event.inputTokens} / ${event.outputTokens}",
                    fontSize = 10.5.sp,
                    fontFamily = appMonoFont(),
                    color = colors.onSurfaceVariant,
                )
                Spacer(Modifier.width(8.dp))
            }
            Text(
                formatLocalMonthDayTime(event.ts),
                fontSize = 10.5.sp,
                fontFamily = appMonoFont(),
                color = colors.onSurfaceVariant,
            )
        }
        if (event.text.isNotBlank()) {
            Spacer(Modifier.height(5.dp))
            Text(
                event.text.replace('\n', ' ').take(400),
                fontSize = 11.5.sp,
                lineHeight = 17.sp,
                color = colors.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun kindLabel(kind: TrajectoryKind): String = when (kind) {
    TrajectoryKind.SYSTEM_PROMPT -> "系统提示词"
    TrajectoryKind.USER -> "用户"
    TrajectoryKind.GUIDANCE -> "引导"
    TrajectoryKind.ASSISTANT -> "助手"
    TrajectoryKind.REASONING -> "推理"
    TrajectoryKind.TOOL_CALL -> "工具调用"
    TrajectoryKind.TOOL_RESULT -> "工具结果"
    TrajectoryKind.CONTEXT_INJECTION -> "上下文注入"
    TrajectoryKind.COMPACTION -> "上下文压缩"
    TrajectoryKind.SUBAGENT -> "子代理"
    TrajectoryKind.USAGE -> "用量"
}

@Composable
private fun kindColor(kind: TrajectoryKind): Color = when (kind) {
    TrajectoryKind.SYSTEM_PROMPT, TrajectoryKind.CONTEXT_INJECTION, TrajectoryKind.COMPACTION -> AppColors.Sky
    TrajectoryKind.USER -> AppColors.Emerald
    TrajectoryKind.GUIDANCE -> AppColors.Terracotta
    TrajectoryKind.ASSISTANT -> MaterialTheme.colorScheme.primary
    TrajectoryKind.REASONING -> AppColors.Terracotta
    TrajectoryKind.TOOL_CALL, TrajectoryKind.TOOL_RESULT -> AppColors.Amber
    TrajectoryKind.SUBAGENT -> AppColors.Sky
    TrajectoryKind.USAGE -> MaterialTheme.colorScheme.onSurfaceVariant
}

/** 挂载在当前桌面布局内的轨迹窗口，由菜单或命令面板打开。 */
@Composable
internal fun TrajectoryOverlay(controller: AppController) {
    if (TrajectoryState.open) {
        TrajectoryDialog(
            controller = controller,
            conversationId = TrajectoryState.conversationId.ifBlank { controller.activeConversation().id },
            onDismiss = { TrajectoryState.close() },
        )
    }
}
