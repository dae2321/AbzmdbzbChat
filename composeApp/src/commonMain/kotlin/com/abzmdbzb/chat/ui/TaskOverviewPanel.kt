package com.abzmdbzb.chat.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.TextButton
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.abzmdbzb.chat.AppController
import com.abzmdbzb.chat.core.store.nowMillis
import com.abzmdbzb.chat.ui.theme.appMonoFont
import com.abzmdbzb.chat.model.ArtifactKind
import com.abzmdbzb.chat.model.Conversation
import com.abzmdbzb.chat.model.ConversationArtifact
import com.abzmdbzb.chat.ui.theme.AppColors
import com.abzmdbzb.chat.model.Role
import com.abzmdbzb.chat.model.TaskStage
import com.abzmdbzb.chat.model.ToolStatus
import com.abzmdbzb.chat.model.currentRun
import com.abzmdbzb.chat.model.isVerificationCommand
import com.abzmdbzb.chat.model.taskMessages
import com.abzmdbzb.chat.model.buildConversationSummary
import com.abzmdbzb.chat.model.buildSummaryPlainText
import com.abzmdbzb.chat.model.collectConversationArtifacts
import com.abzmdbzb.chat.model.collectUsedSkills
import com.abzmdbzb.chat.model.conversationGenerationSpeed
import com.abzmdbzb.chat.model.formatDurationMs
import com.abzmdbzb.chat.model.formatTokensPerSecond
import com.abzmdbzb.chat.model.generationSpeedTokensPerSecond
import kotlinx.coroutines.delay

/**
 * 桌面端右侧「任务概览」面板：摘要、生成速度、对话产物、后台任务、使用技能。
 * 所有内容都来自当前会话真实状态、工具结果与消息元数据，不编造摘要或数据。
 */
@Composable
fun TaskOverviewPanel(
    controller: AppController,
    modifier: Modifier = Modifier,
    initialReview: Boolean = false,
    onClose: () -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    val conv = controller.activeConversation()
    val run = conv.currentRun()
    var review by remember(conv.id, run?.id, initialReview) { mutableStateOf(initialReview) }
    val scrollState = androidx.compose.runtime.key(conv.id, run?.id, review) { rememberScrollState() }
    val messages = conv.taskMessages()
    val current = conv.copy(messages = messages)
    val guidance = messages.filter { it.guidance }
    val evidence = messages.filter {
        it.role == Role.TOOL && (it.toolName in setOf("run_command", "terminal_run") || it.toolReceipt?.status == ToolStatus.UNKNOWN)
    }
    var showDetails by remember(conv.id) { mutableStateOf(false) }
    var openReceipt by remember(conv.id) { mutableStateOf("") }

    var liveNow by remember { mutableStateOf(nowMillis()) }
    val hasRunningTask = controller.generatingConversationId != null
    LaunchedEffect(hasRunningTask, controller.generatingConversationId) {
        liveNow = nowMillis()
        while (hasRunningTask) {
            delay(500)
            liveNow = nowMillis()
        }
    }

    val runningHere = controller.generatingConversationId == conv.id
    val generatingMsg = conv.messages.firstOrNull { it.id == controller.generatingMessageId && runningHere }
    val liveDurationMs = when {
        generatingMsg == null -> 0L
        generatingMsg.generationStartedAtMs > 0L -> (liveNow - generatingMsg.generationStartedAtMs).coerceAtLeast(0L)
        else -> generatingMsg.generationDurationMs
    }
    val liveSpeed = generatingMsg?.let { msg ->
        val tokens = msg.usage?.completionTokens?.takeIf { it > 0 } ?: return@let null
        liveDurationMs.takeIf { it >= 300L }?.let { tokens * 1000.0 / it }
    }
    val summary = buildConversationSummary(conv, running = runningHere)
    val artifacts = taskArtifacts(current)
    val files = artifacts.filter { it.kind == ArtifactKind.FILE }
    val skills = collectUsedSkills(current)
    val convSpeed = conversationGenerationSpeed(conv)
    val latestTimed = messages.lastOrNull { it.role == com.abzmdbzb.chat.model.Role.ASSISTANT && it.generationDurationMs > 0L && it.content.isNotBlank() }
    val latestSpeedLine = when {
        runningHere && liveDurationMs > 0L -> buildList {
            if (liveSpeed != null) add("${formatTokensPerSecond(liveSpeed)} tok/s")
            add("生成中 ${formatDurationMs(liveDurationMs)}")
        }.joinToString(" · ")
        latestTimed != null -> buildList {
            generationSpeedTokensPerSecond(latestTimed)?.let { add("${formatTokensPerSecond(it)} tok/s") }
            add(formatDurationMs(latestTimed.generationDurationMs))
            latestTimed.usage?.completionTokens?.takeIf { it > 0 }?.let { add("$it tokens") }
        }.joinToString(" · ")
        else -> ""
    }
    val averageSpeedLine = if (convSpeed.available) {
        "本会话平均 ${formatTokensPerSecond(convSpeed.averageTokensPerSecond ?: 0.0)} tok/s · ${convSpeed.samples} 次记录"
    } else ""
    val summaryCopyText = buildSummaryPlainText(
        summary,
        listOf(latestSpeedLine, averageSpeedLine).filter { it.isNotBlank() }.joinToString("；"),
    )

    Column(modifier.fillMaxSize().background(colors.surfaceContainerLow)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(colors.outlineVariant.copy(alpha = 0.8f)))
        Row(
            Modifier.fillMaxWidth().height(36.dp).padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("摘要", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold,
                color = if (review) colors.onSurfaceVariant else colors.primary,
                modifier = Modifier.clickable { review = false }.padding(vertical = 6.dp))
            if (files.isNotEmpty()) {
                Spacer(Modifier.width(20.dp))
                Text("改动 " + files.size, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold,
                    color = if (review) colors.primary else colors.onSurfaceVariant,
                    modifier = Modifier.clickable { review = true }.padding(vertical = 6.dp))
            }
            Spacer(Modifier.weight(1f))
            Text(
                "关闭", fontSize = 11.sp, color = colors.onSurfaceVariant,
                modifier = Modifier.clickable(onClick = onClose).padding(horizontal = 6.dp, vertical = 4.dp),
            )
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(colors.outlineVariant.copy(alpha = 0.8f)))
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(scrollState).touchDragScroll(scrollState)
                .padding(horizontal = 18.dp, vertical = 14.dp),
        ) content@{
            if (review && files.isNotEmpty()) {
                FileReview(controller, conv, files)
                return@content
            }
            OverviewSection(title = "当前任务", trailing = summary.statusLabel) {
                Text(
                    summary.goal,
                    fontSize = 12.5.sp, lineHeight = 19.sp, color = colors.onSurface,
                    maxLines = 4, overflow = TextOverflow.Ellipsis,
                )
                guidance.forEach { msg ->
                    Spacer(Modifier.height(6.dp))
                    OverviewLabel(if (msg.stepId.isNotEmpty()) "已提交的引导" else "待应用的引导")
                    Text(msg.content.ifBlank { msg.attachments.joinToString { it.name } }, fontSize = 12.sp,
                        lineHeight = 18.sp, color = colors.onSurface, maxLines = 4, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.height(10.dp))
                OverviewLabel("进展")
                val progressLine = buildList {
                    if (run != null) add("第 ${run.steps} 步") else add("${summary.assistantReplies} 轮回复")
                    add("${summary.toolCalls} 次工具调用")
                    if (summary.toolErrors > 0) add("${summary.toolErrors} 次失败")
                    if (summary.planTotal > 0) add("计划 ${summary.planDone}/${summary.planTotal}")
                }.joinToString(" · ")
                Text(progressLine, fontSize = 12.sp, lineHeight = 18.sp, color = colors.onSurfaceVariant)
                summary.lastError?.let { error ->
                    Spacer(Modifier.height(6.dp))
                    Text(
                        error, fontSize = 11.5.sp, lineHeight = 17.sp, color = colors.error,
                        maxLines = 3, overflow = TextOverflow.Ellipsis,
                    )
                }
                val step = conv.plan.firstOrNull { it.status == com.abzmdbzb.chat.model.PlanStepStatus.IN_PROGRESS }
                if (step != null) Text(step.title, fontSize = 12.sp, lineHeight = 18.sp, color = colors.onSurface)
                if (run?.stage == TaskStage.REVIEW) {
                    Text("操作已启动但没有收到完整结果。请先核对文件或命令的实际状态。", color = colors.error,
                        fontSize = 12.sp, lineHeight = 18.sp, modifier = Modifier.padding(vertical = 6.dp))
                    val reviewedAt = run.events.lastOrNull { it.approval == "REVIEWED" }?.at ?: 0L
                    evidence.filter { it.toolReceipt?.status == ToolStatus.UNKNOWN && it.createdAt >= reviewedAt }.forEach {
                        Text(it.toolName + "  " + it.toolArgs, fontSize = 11.5.sp, lineHeight = 18.sp,
                            color = colors.onSurface, fontFamily = appMonoFont())
                    }
                    if (!hasRunningTask) OverviewAction("已核对实际结果，继续任务") { controller.continueTask(reviewed = true) }
                } else if (run?.stage?.resumable == true && !hasRunningTask) {
                    OverviewAction("从这里继续任务") { controller.continueTask() }
                }
                if (files.isNotEmpty()) OverviewAction("审阅文件改动") { review = true }
                Spacer(Modifier.height(10.dp))
                OverviewLabel("最新结果")
                Text(
                    when {
                        summary.latestResult.isNotBlank() -> summary.latestResult
                        runningHere -> "正在生成，当前还没有最终结果。"
                        else -> "还没有助手回复。"
                    },
                    fontSize = 12.sp, lineHeight = 18.sp,
                    color = if (summary.latestResult.isNotBlank()) colors.onSurfaceVariant else colors.onSurfaceVariant.copy(alpha = 0.7f),
                    maxLines = 6, overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OverviewAction(if (showDetails) "收起运行详情" else "运行详情") { showDetails = !showDetails }
                    Spacer(Modifier.weight(1f))
                    if (messages.isNotEmpty()) CopyChip(text = summaryCopyText, compact = true)
                }
                if (showDetails) {
                    val info = buildList {
                        run?.workspaceDir?.let { add(it) }
                        run?.actualModel?.takeIf { it.isNotBlank() }?.let { add("实际模型 $it") }
                        latestTimed?.firstDeltaMs?.let { add("首个分片 ${it}ms") }
                        if (latestSpeedLine.isNotBlank()) add(latestSpeedLine)
                        if (averageSpeedLine.isNotBlank()) add(averageSpeedLine)
                        latestTimed?.requestId?.takeIf { it.isNotBlank() }?.let { add("请求 $it") }
                    }
                    info.forEach { Text(it, fontSize = 11.sp, lineHeight = 17.sp, color = colors.onSurfaceVariant) }
                }
            }

            val sources = remember(messages) {
                messages.flatMap { msg ->
                    when {
                        msg.role == Role.USER -> msg.searchLinks
                        msg.role != Role.TOOL || !msg.toolOk -> emptyList()
                        msg.toolName == "web_fetch" -> listOfNotNull(msg.content.lineSequence().firstOrNull()
                            ?.takeIf { it.startsWith("URL: ") }?.removePrefix("URL: "))
                        msg.toolName == "web_search" -> msg.content.lineSequence().filter { it.startsWith("   链接：") }
                            .map { it.substringAfter("链接：").trim() }.toList()
                        else -> emptyList()
                    }
                }.filter { (it.startsWith("https://") || it.startsWith("http://")) && it.none(Char::isWhitespace) }
                    .distinct()
            }
            if (sources.isNotEmpty()) {
                OverviewDivider()
                OverviewSection(title = "网页来源", trailing = "${sources.size} 项") {
                    var expanded by remember(conv.id) { mutableStateOf(false) }
                    val opener = androidx.compose.ui.platform.LocalUriHandler.current
                    sources.take(if (expanded) sources.size else 4).forEach { link ->
                        OverviewAction(link.substringAfter("://").take(68)) {
                            runCatching { opener.openUri(link) }.onFailure { copyText(link) }
                        }
                    }
                    if (sources.size > 4) OverviewAction(if (expanded) "收起" else "查看全部") { expanded = !expanded }
                }
            }

            if (evidence.isNotEmpty()) {
                OverviewDivider()
                OverviewSection(title = "执行记录", trailing = "${evidence.size} 项") {
                    evidence.asReversed().forEach { message ->
                        val receipt = message.toolReceipt
                        val expanded = openReceipt == message.id
                        val label = buildList {
                            add(if (message.isVerificationCommand()) "验证命令" else message.toolName)
                            add(receipt?.status?.label ?: "历史记录")
                            receipt?.exitCode?.let { add("退出码 $it") }
                            if (receipt?.truncated == true) add("输出已截断")
                            if (message.isVerificationCommand() && message.createdAt <= (run?.lastRollbackAt ?: 0L)) add("撤销前")
                        }.joinToString(" · ")
                        OverviewAction(label, if (message.toolOk) colors.primary else colors.error) {
                            openReceipt = if (expanded) "" else message.id
                        }
                        if (expanded) {
                            Text(message.toolArgs, fontSize = 11.sp, lineHeight = 17.sp, fontFamily = appMonoFont(), color = colors.onSurface)
                            Text(message.content, fontSize = 11.sp, lineHeight = 17.sp, fontFamily = appMonoFont(), color = colors.onSurfaceVariant)
                        }
                    }
                }
            }

            OverviewDivider()
            OverviewSection(
                title = "文件和媒体",
                trailing = if (artifacts.isEmpty()) "0 项" else "${artifacts.size} 项",
            ) {
                if (artifacts.isEmpty()) {
                    OverviewEmptyText("本次任务尚未生成文件或媒体。")
                } else {
                    artifacts.forEach { item ->
                        val icon = when (item.kind) {
                            ArtifactKind.FILE -> AppIcons.File
                            ArtifactKind.IMAGE -> AppIcons.Image
                            ArtifactKind.VIDEO -> AppIcons.Video
                            ArtifactKind.SCREENSHOT -> AppIcons.Image
                        }
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 5.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Icon(
                                icon, null, Modifier.padding(top = 1.dp).size(14.dp),
                                tint = colors.onSurfaceVariant.copy(alpha = 0.8f),
                            )
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    item.title, fontSize = 12.sp, lineHeight = 17.sp,
                                    color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                                if (item.subtitle.isNotBlank() && item.subtitle != item.title) {
                                    Text(
                                        item.subtitle, fontSize = 10.5.sp, lineHeight = 15.sp,
                                        fontFamily = appMonoFont(), color = colors.onSurfaceVariant.copy(alpha = 0.75f),
                                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                val detail = when (item.kind) {
                                    ArtifactKind.FILE -> buildList {
                                        add(item.status)
                                        if (item.added > 0) add("+${item.added}")
                                        if (item.removed > 0) add("-${item.removed}")
                                    }.joinToString(" ")
                                    else -> item.status
                                }
                                if (detail.isNotBlank()) {
                                    Text(
                                        detail, fontSize = 10.5.sp, lineHeight = 15.sp,
                                        fontFamily = appMonoFont(), color = colors.onSurfaceVariant,
                                    )
                                }
                                if (item.changes.isNotEmpty()) OverviewAction("审阅改动") { review = true }
                            }
                            if (item.path.isNotBlank()) {
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    "打开", fontSize = 11.sp, color = colors.primary,
                                    modifier = Modifier
                                        .clickable { controller.openArtifact(item.path) }
                                        .padding(horizontal = 2.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }
                }
            }

            OverviewDivider()

            // 3. 后台任务
            val runningConvId = controller.generatingConversationId
            val runningConv = controller.store.conversations.firstOrNull { it.id == runningConvId }
            val runningMsg = runningConv?.messages?.firstOrNull { it.id == controller.generatingMessageId }
            val queued = controller.queuedMessages
            val runningCount = if (runningConv != null) 1 else 0
            OverviewSection(
                title = "后台任务",
                trailing = when {
                    runningCount > 0 && queued.isNotEmpty() -> "1 个运行中 · ${queued.size} 条排队"
                    runningCount > 0 -> "1 个运行中"
                    queued.isNotEmpty() -> "${queued.size} 条排队"
                    else -> "0"
                },
            ) {
                if (runningConv != null && runningConvId != null) {
                    val isHere = runningConvId == conv.id
                    val elapsed = controller.generationStartedAtMs.takeIf { it > 0L }
                        ?.let { (liveNow - it).coerceAtLeast(0L) } ?: 0L
                    val pendingApproval = controller.pendingApproval
                    val kindLabel = when {
                        runningMsg?.mediaMode == "image" -> "图片生成"
                        runningMsg?.mediaMode == "video" -> "视频生成"
                        controller.guidanceAvailable -> "Agent 任务"
                        else -> "对话生成"
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            runningConv.title.ifBlank { "未命名对话" },
                            fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = colors.onSurface,
                            modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            if (pendingApproval != null) "等待确认" else if (isHere) "运行中" else "后台运行",
                            fontSize = 10.5.sp, color = if (pendingApproval != null) colors.error else colors.primary,
                        )
                    }
                    Spacer(Modifier.height(3.dp))
                    val runningMeta = buildList {
                        add(kindLabel)
                        if (elapsed > 0L) add("已用时 ${formatDurationMs(elapsed)}")
                        runningMsg?.mediaMode?.takeIf { it.isNotBlank() }?.let { add("进度 ${runningMsg.mediaProgress}%") }
                    }.joinToString(" · ")
                    Text(runningMeta, fontSize = 11.sp, lineHeight = 16.sp, color = colors.onSurfaceVariant, fontFamily = appMonoFont())
                    if (pendingApproval != null) {
                        Spacer(Modifier.height(3.dp))
                        Text(
                            "等待确认工具：${pendingApproval.toolName}",
                            fontSize = 11.sp, lineHeight = 16.sp, color = colors.onSurfaceVariant,
                        )
                    }
                    val toolNames = controller.activeTools.map { it.toolName }.distinct()
                    if (toolNames.isNotEmpty()) {
                        Spacer(Modifier.height(3.dp))
                        Text(
                            "正在执行：" + toolNames.take(3).joinToString("、") + if (toolNames.size > 3) " 等 ${toolNames.size} 个" else "",
                            fontSize = 11.sp, lineHeight = 16.sp, color = colors.onSurfaceVariant,
                            maxLines = 2, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    val ownQueued = queued.count { it.conversationId == runningConvId }
                    if (ownQueued > 0) {
                        Spacer(Modifier.height(3.dp))
                        Text("该对话还有 $ownQueued 条消息排队", fontSize = 11.sp, color = colors.onSurfaceVariant)
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (!isHere) {
                            OverviewAction("打开该对话") { controller.selectConversation(runningConvId) }
                            Spacer(Modifier.width(12.dp))
                        }
                        OverviewAction("停止任务", color = colors.error) { controller.stopGeneration() }
                    }
                }
                if (queued.isNotEmpty()) {
                    if (runningConv != null) Spacer(Modifier.height(10.dp))
                    queued.forEach { item ->
                        val targetTitle = controller.store.conversations.firstOrNull { it.id == item.conversationId }?.title
                            ?.ifBlank { "未命名对话" } ?: "对话"
                        val preview = item.text.replace(Regex("\\s+"), " ").trim().ifBlank { "（无文本）" }
                        val modePrefix = when (item.mediaMode) {
                            "image" -> "[图片] "
                            "video" -> "[视频] "
                            else -> ""
                        }
                        Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.Top) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    modePrefix + preview, fontSize = 11.5.sp, lineHeight = 17.sp,
                                    color = colors.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    targetTitle, fontSize = 10.5.sp, color = colors.onSurfaceVariant,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            OverviewAction("查看") { controller.selectConversation(item.conversationId) }
                            OverviewAction("移除") { controller.removeQueuedMessage(item.id) }
                        }
                    }
                }
                if (runningConv == null && queued.isEmpty()) {
                    OverviewEmptyText("暂无后台任务。")
                }
            }

            OverviewDivider()

            // 4. 使用技能
            OverviewSection(
                title = "使用技能",
                trailing = if (skills.isEmpty()) "未使用" else "${skills.size} 个",
            ) {
                if (skills.isEmpty()) {
                    OverviewEmptyText("本次未使用技能。")
                } else {
                    skills.forEach { skill ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.Top) {
                            Icon(
                                AppIcons.Spark, null, Modifier.padding(top = 1.dp).size(14.dp),
                                tint = colors.onSurfaceVariant.copy(alpha = 0.8f),
                            )
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(skill.name, fontSize = 12.sp, lineHeight = 17.sp, color = colors.onSurface)
                                val desc = skill.description.ifBlank { skill.directory }
                                if (desc.isNotBlank()) {
                                    Text(
                                        desc, fontSize = 11.sp, lineHeight = 16.sp, color = colors.onSurfaceVariant,
                                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            if (skill.calls > 1) {
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    "调用 ${skill.calls} 次", fontSize = 10.5.sp, fontFamily = appMonoFont(),
                                    color = colors.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(20.dp))
        }
    }
}

@Composable
private fun taskArtifacts(current: Conversation): List<ConversationArtifact> {
    val inputs = current.messages.filter { it.fileChanges.isNotEmpty() || it.media.isNotEmpty() || it.toolName == "browser_screenshot" }
    return remember(inputs) { collectConversationArtifacts(current.copy(messages = inputs)) }
}

@Composable
internal fun TaskProgressStrip(controller: AppController, onInspect: (Boolean) -> Unit) {
    val conv = controller.activeConversation()
    val run = conv.currentRun() ?: return
    val colors = MaterialTheme.colorScheme
    val stage = run.stage
    val files = taskArtifacts(conv.copy(messages = conv.taskMessages())).filter { it.kind == ArtifactKind.FILE }
    val changed = files.count { item -> item.changes.any { it.before != it.after } }
    val label = when (stage) {
        TaskStage.CHECK_PASSED -> AppColors.Emerald
        TaskStage.CHECK_FAILED, TaskStage.COMMAND_FAILED, TaskStage.FAILED, TaskStage.REVIEW -> colors.error
        else -> colors.onSurface
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp), horizontalArrangement = Arrangement.Center) {
        Row(Modifier.widthIn(max = 780.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            val active = controller.generatingConversationId == conv.id
            val status = when {
                active && controller.stopping -> "正在停止"
                active && stage in setOf(TaskStage.PREPARING, TaskStage.MODEL) -> controller.generationStatus.ifBlank { stage.label }
                else -> stage.label
            }
            Text(status, color = label, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            val detail = buildList {
                if (run.steps > 0) add("第 " + run.steps + " 步")
                if (changed > 0) add("$changed 个文件")
                if (stage == TaskStage.EXECUTING) controller.activeTools.firstOrNull()?.let { add(it.toolName) }
            }.joinToString(" · ")
            Text(detail, fontSize = 12.sp, color = colors.onSurfaceVariant, maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(horizontal = 10.dp))
            if (files.isNotEmpty()) {
                TextButton(onClick = { onInspect(true) }) { Text("审阅改动", fontSize = 12.sp) }
            }
            TextButton(onClick = { onInspect(false) }) {
                Text(if (stage == TaskStage.REVIEW) "核对操作" else "查看任务", fontSize = 12.sp)
            }
            if (stage.resumable && stage != TaskStage.REVIEW && controller.generatingConversationId == null) {
                TextButton(onClick = { controller.continueTask() }) { Text("继续任务", fontSize = 12.sp) }
            }
        }
    }
}

@Composable
private fun FileReview(controller: AppController, conv: Conversation, files: List<ConversationArtifact>) {
    val colors = MaterialTheme.colorScheme
    val task = conv.currentRun()
    val messages = conv.taskMessages()
    val changed = files.count { item -> item.changes.any { it.before != it.after } }
    val added = files.sumOf { it.added }
    val removed = files.sumOf { it.removed }
    OverviewSection(title = "文件改动", trailing = "$changed 个文件  +$added  −$removed") {
        Text(task?.workspaceDir.orEmpty(), color = colors.onSurfaceVariant, fontFamily = appMonoFont(),
            fontSize = 11.sp, lineHeight = 17.sp)
        Text("根据当前任务的写入记录汇总。外部编辑和命令产生的其他改动未计入。", color = colors.onSurfaceVariant,
            fontSize = 11.5.sp, lineHeight = 17.sp, modifier = Modifier.padding(top = 6.dp))
    }
    files.forEachIndexed { index, item ->
        androidx.compose.runtime.key(item.key) {
            OverviewDivider()
            var expanded by remember { mutableStateOf(index == 0) }
            val last = messages.lastOrNull { msg -> msg.fileChanges.any { it.filePath == item.path && !it.undone } }
            var pendingUndo by remember(last?.id) { mutableStateOf(false) }
            Row(Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(if (expanded) AppIcons.Expand else AppIcons.ChevronRight, "展开或折叠差异", Modifier.size(15.dp))
                Text(item.subtitle, fontSize = 12.sp, fontFamily = appMonoFont(), lineHeight = 19.sp,
                    color = colors.onSurface, modifier = Modifier.weight(1f).padding(horizontal = 6.dp))
                Text(item.status, fontSize = 11.5.sp, color = colors.onSurfaceVariant)
            }
            if (expanded && item.changes.isNotEmpty()) {
                if (item.changes.size > 1) OverviewEmptyText("写入记录之间存在其他编辑，以下分段显示。")
                item.changes.forEach { change ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) { ChangeStats(change) }
                    if (change.before != change.after) DiffBlock(change, Modifier.fillMaxWidth(), maxHeight = 360.dp)
                }
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (item.changes.last().after != null) OverviewAction("打开文件") { controller.openArtifact(item.path) }
                    Spacer(Modifier.weight(1f))
                    if (controller.generatingConversationId == null && last != null && task != null) {
                        OverviewAction("撤销最后一次写入", colors.error) { pendingUndo = true }
                    }
                }
            }
            if (pendingUndo && last != null) {
                val change = last.fileChanges.last { it.filePath == item.path && !it.undone }
                StudioConfirmDialog(
                    title = "撤销最后一次写入？",
                    message = item.subtitle + if (change.before == null) " 是本次新建的文件，撤销将删除它。" else " 将恢复到这一次写入之前的内容。",
                    confirmLabel = "撤销写入", onDismiss = { pendingUndo = false },
                    onConfirm = { controller.rollbackMessageChanges(conv.id, last.id, item.path) },
                )
            }
        }
    }
}

@Composable
private fun OverviewSection(
    title: String,
    trailing: String = "",
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 8.dp)) {
            Text(title, fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
            if (trailing.isNotBlank()) {
                Spacer(Modifier.weight(1f))
                Text(
                    trailing, fontSize = 10.5.sp, fontFamily = appMonoFont(),
                    color = colors.onSurfaceVariant.copy(alpha = 0.8f),
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        content()
    }
}

@Composable
private fun OverviewLabel(text: String, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Text(
        text, modifier = modifier.padding(bottom = 3.dp),
        fontSize = 10.5.sp, lineHeight = 14.sp, color = colors.onSurfaceVariant.copy(alpha = 0.8f),
    )
}

@Composable
private fun OverviewDivider() {
    val colors = MaterialTheme.colorScheme
    Spacer(Modifier.height(14.dp))
    Box(Modifier.fillMaxWidth().height(1.dp).background(colors.outlineVariant.copy(alpha = 0.55f)))
    Spacer(Modifier.height(14.dp))
}

@Composable
private fun OverviewEmptyText(text: String) {
    val colors = MaterialTheme.colorScheme
    Text(text, fontSize = 11.5.sp, lineHeight = 18.sp, color = colors.onSurfaceVariant.copy(alpha = 0.8f))
}

@Composable
private fun OverviewAction(
    text: String,
    color: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.primary,
    onClick: () -> Unit,
) {
    Text(
        text, fontSize = 11.sp, color = color,
        modifier = Modifier.clickable(onClick = onClick).padding(vertical = 2.dp),
    )
}