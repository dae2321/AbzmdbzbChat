package com.abzmdbzb.chat.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.abzmdbzb.chat.AppController
import com.abzmdbzb.chat.core.skill.SkillCatalog
import com.abzmdbzb.chat.core.store.nowMillis
import com.abzmdbzb.chat.model.ContextUsageSnapshot
import com.abzmdbzb.chat.model.Role
import com.abzmdbzb.chat.model.TurnStats
import com.abzmdbzb.chat.model.conversationTurnStats
import com.abzmdbzb.chat.model.formatDurationMs
import com.abzmdbzb.chat.ui.theme.appMonoFont
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** 桌面端「会话统计」悬浮窗的显隐与置顶状态：主界面入口负责打开，悬浮窗标题栏负责置顶与关闭。 */
object StatsFloatState {
    var visible by mutableStateOf(false)
    var pinned by mutableStateOf(true)
}

/** 悬浮窗内容：读取当前会话的上下文用量、上下文来源与轮次耗时，并交给纯展示组件渲染。 */
@Composable
internal fun StatsFloatWindowContent(controller: AppController) {
    val conv = controller.activeConversation()
    val running = controller.generatingConversationId == conv.id
    var nowMs by remember(conv.id) { mutableStateOf(nowMillis()) }
    val lastMessage = conv.messages.lastOrNull()
    LaunchedEffect(conv.id, running, conv.messages.size, lastMessage?.id, lastMessage?.createdAt) {
        nowMs = nowMillis()
        while (running) {
            delay(250)
            nowMs = nowMillis()
        }
    }
    val images = remember(conv.messages) {
        val lastUser = conv.messages.lastOrNull { it.role == Role.USER && !it.guidance }
        lastUser?.attachments.orEmpty()
            .filter { it.kind == "image" || it.imageBase64.isNotBlank() }
            .map { it.name.ifBlank { "图片" } }
    }
    val workspaceDir = controller.workspaceFor(conv).path.trim().ifBlank { controller.effectiveWorkspaceDir() }
    val skillsDir = controller.config.settings.skillsDir
    val skills by produceState(initialValue = emptyList<String>(), workspaceDir, skillsDir) {
        value = withContext(Dispatchers.Default) {
            runCatching { SkillCatalog.discover(workspaceDir, skillsDir).map { it.name } }.getOrDefault(emptyList())
        }
    }
    val mcpNames = remember(controller.mcpStatuses, controller.config.mcpServers) {
        controller.mcpStatuses.values.filter { it.connected }.map { status ->
            controller.config.mcpServers.firstOrNull { it.id == status.serverId }?.name?.takeIf { it.isNotBlank() }
                ?: status.serverId
        }
    }
    StatsFloatContent(
        usage = controller.contextUsage,
        images = images,
        skills = skills,
        mcpNames = mcpNames,
        turn = conversationTurnStats(conv, running, nowMs),
    )
}

/** 会话统计悬浮窗主体：上下文与缓存命中、上下文来源、轮次统计三张卡片。 */
@Composable
internal fun StatsFloatContent(
    usage: ContextUsageSnapshot?,
    images: List<String>,
    skills: List<String>,
    mcpNames: List<String>,
    turn: TurnStats,
) {
    val colors = MaterialTheme.colorScheme
    var sourcesOpen by remember { mutableStateOf(true) }
    var imagesOpen by remember { mutableStateOf(false) }
    var skillsOpen by remember { mutableStateOf(false) }
    var turnOpen by remember { mutableStateOf(true) }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        FloatCard {
            val ratio = usage?.ratio ?: 0f
            val barColor = if (ratio >= 0.85f) colors.error else colors.onSurface
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("上下文", fontSize = 13.sp, color = colors.onSurface)
                Spacer(Modifier.width(12.dp))
                Box(
                    Modifier.weight(1f).height(4.dp).clip(RoundedCornerShape(2.dp))
                        .background(colors.surfaceContainerHighest),
                ) {
                    if (ratio > 0f) Box(Modifier.fillMaxHeight().fillMaxWidth(ratio).background(barColor))
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    usage?.percentText ?: "—",
                    fontSize = 12.sp,
                    fontFamily = appMonoFont(),
                    color = if (ratio >= 0.85f) colors.error else colors.onSurface,
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "缓存 ${usage?.cacheHitText ?: "—"}",
                fontSize = 11.5.sp,
                color = colors.onSurfaceVariant,
            )
        }
        FloatCard {
            SectionHeader("上下文来源", expanded = sourcesOpen) { sourcesOpen = !sourcesOpen }
            if (sourcesOpen) {
                Spacer(Modifier.height(6.dp))
                SourceRow(
                    icon = AppIcons.Image,
                    title = "图片 · ${images.size}",
                    expandable = images.isNotEmpty(),
                    expanded = imagesOpen,
                    onToggle = { imagesOpen = !imagesOpen },
                ) {
                    Column(
                        Modifier.heightIn(max = 104.dp).verticalScroll(rememberScrollState())
                            .padding(start = 22.dp, top = 2.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        images.forEach { name ->
                            Text(name, fontSize = 11.5.sp, color = colors.onSurfaceVariant, maxLines = 1,
                                overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                Spacer(Modifier.height(2.dp))
                SourceRow(
                    icon = AppIcons.Puzzle,
                    title = "${skills.size} 个技能 · ${mcpNames.size} 个 MCP",
                    expandable = skills.isNotEmpty() || mcpNames.isNotEmpty(),
                    expanded = skillsOpen,
                    onToggle = { skillsOpen = !skillsOpen },
                ) {
                    Column(
                        Modifier.heightIn(max = 128.dp).verticalScroll(rememberScrollState())
                            .padding(start = 22.dp, top = 2.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        skills.forEach { Text("技能 · $it", fontSize = 11.5.sp, color = colors.onSurfaceVariant, maxLines = 1,
                            overflow = TextOverflow.Ellipsis) }
                        mcpNames.forEach { Text("MCP · $it", fontSize = 11.5.sp, color = colors.onSurfaceVariant, maxLines = 1,
                            overflow = TextOverflow.Ellipsis) }
                    }
                }
            }
        }
        FloatCard {
            SectionHeader("轮次统计", expanded = turnOpen, trailing = statDuration(turn.elapsedMs)) {
                turnOpen = !turnOpen
            }
            if (turnOpen) {
                Spacer(Modifier.height(4.dp))
                StatRow("已用时间", statDuration(turn.elapsedMs), emphasize = true)
                StatRow("模型耗时", statDuration(turn.modelMs))
                StatRow("工具耗时", statDuration(turn.toolMs))
            }
        }
    }
}

@Composable
private fun FloatCard(content: @Composable ColumnScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
            .background(colors.surfaceContainerLow)
            .border(1.dp, colors.outlineVariant, RoundedCornerShape(10.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        content = content,
    )
}

@Composable
private fun SectionHeader(title: String, expanded: Boolean, trailing: String = "", onToggle: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp))
            .clickable(onClickLabel = if (expanded) "收起" else "展开", onClick = onToggle)
            .padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, Modifier.weight(1f), fontSize = 13.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
        if (trailing.isNotBlank()) {
            Text(trailing, Modifier.padding(end = 8.dp), fontSize = 12.sp, fontFamily = appMonoFont(),
                color = colors.onSurfaceVariant)
        }
        Icon(
            AppIcons.Expand,
            if (expanded) "收起" else "展开",
            Modifier.size(14.dp).rotate(if (expanded) 180f else 0f),
            tint = colors.onSurfaceVariant,
        )
    }
}

@Composable
private fun SourceRow(
    icon: ImageVector,
    title: String,
    expandable: Boolean,
    expanded: Boolean,
    onToggle: () -> Unit,
    body: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth()
                .then(if (expandable) Modifier.clip(RoundedCornerShape(6.dp)).clickable(onClick = onToggle) else Modifier)
                .padding(vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (expandable) {
                Icon(
                    AppIcons.ChevronRight,
                    if (expanded) "收起" else "展开",
                    Modifier.size(13.dp).rotate(if (expanded) 90f else 0f),
                    tint = colors.onSurfaceVariant,
                )
                Spacer(Modifier.width(5.dp))
            }
            Icon(icon, null, Modifier.size(15.dp), tint = colors.onSurfaceVariant)
            Spacer(Modifier.width(8.dp))
            Text(title, Modifier.weight(1f), fontSize = 13.sp, color = colors.onSurface, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        }
        if (expandable && expanded) body()
    }
}

@Composable
private fun StatRow(label: String, value: String, emphasize: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            label,
            Modifier.weight(1f),
            fontSize = 12.5.sp,
            color = if (emphasize) colors.onSurface else colors.onSurfaceVariant,
        )
        Text(
            value,
            fontSize = 12.5.sp,
            fontFamily = appMonoFont(),
            fontWeight = if (emphasize) FontWeight.Medium else FontWeight.Normal,
            color = colors.onSurface,
        )
    }
}

private fun statDuration(ms: Long): String = if (ms <= 0L) "0.0s" else formatDurationMs(ms)
