package com.abzmdbzb.chat.model

import com.abzmdbzb.chat.core.store.nowMillis
import com.abzmdbzb.chat.core.store.readTextFile
import kotlin.math.round
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** 将毫秒耗时格式化为简洁可读文本，例如 620ms / 6.2s / 1m 02s。 */
fun formatDurationMs(ms: Long): String {
    if (ms <= 0L) return ""
    if (ms < 1000L) return "${ms}ms"
    if (ms < 60_000L) {
        val rounded = round(ms / 100.0) / 10.0
        return if (rounded == rounded.toLong().toDouble()) "${rounded.toLong()}s" else "${rounded}s"
    }
    val totalSec = ms / 1000L
    return "${totalSec / 60}m ${(totalSec % 60).toString().padStart(2, '0')}s"
}

/** 将 tok/s 速度格式化为一位小数，整数省略小数位，百位以上取整。 */
fun formatTokensPerSecond(value: Double): String {
    if (!value.isFinite() || value <= 0.0) return ""
    if (value >= 100.0) return round(value).toLong().toString()
    val rounded = round(value * 10.0) / 10.0
    return if (rounded == rounded.toLong().toDouble()) rounded.toLong().toString() else rounded.toString()
}

/** 单条助手消息的真实生成速度：只使用上游返回的 completionTokens 与实际耗时，不估算。 */
fun generationSpeedTokensPerSecond(msg: ChatMessage): Double? {
    val tokens = msg.usage?.completionTokens?.takeIf { it > 0 } ?: return null
    val ms = msg.generationDurationMs.takeIf { it > 0 } ?: return null
    return tokens * 1000.0 / ms
}

/** 当前对话内所有已记录耗时与用量的助手消息的加权平均生成速度。 */
data class ConversationSpeed(
    val samples: Int = 0,
    val completionTokens: Int = 0,
    val durationMs: Long = 0L,
    val averageTokensPerSecond: Double? = null,
) {
    val available: Boolean get() = samples > 0 && averageTokensPerSecond != null
}

fun conversationGenerationSpeed(conv: Conversation): ConversationSpeed {
    var samples = 0
    var tokens = 0
    var duration = 0L
    for (msg in conv.messages) {
        if (msg.role != Role.ASSISTANT) continue
        val completion = msg.usage?.completionTokens?.takeIf { it > 0 } ?: continue
        val ms = msg.generationDurationMs.takeIf { it > 0 } ?: continue
        samples++
        tokens += completion
        duration += ms
    }
    val average = if (samples > 0 && duration > 0L) tokens * 1000.0 / duration else null
    return ConversationSpeed(samples, tokens, duration, average)
}

/** 当前轮次（最近一条用户指令起）的耗时统计，单位毫秒。 */
data class TurnStats(
    val elapsedMs: Long = 0L,
    val modelMs: Long = 0L,
    val toolMs: Long = 0L,
)

/**
 * 统计当前轮次耗时：
 * 已用时间 = 用户发出指令到本轮最后一条消息结束（进行中取当前时间）；
 * 模型耗时 = 本轮助手消息 generationDurationMs 之和（进行中取实时耗时）；
 * 工具耗时 = 本轮工具消息 toolDurationMs 之和。
 */
fun conversationTurnStats(conv: Conversation, running: Boolean, nowMs: Long = 0L): TurnStats {
    val start = conv.messages.indexOfLast { it.role == Role.USER && !it.guidance }
    if (start < 0) return TurnStats()
    val turn = conv.messages.drop(start)
    val user = turn.first()
    var endAt = user.createdAt
    var modelMs = 0L
    var toolMs = 0L
    for (m in turn) {
        if (m.role == Role.ASSISTANT) {
            val live = if (running && m.generationStartedAtMs > 0L) (nowMs - m.generationStartedAtMs).coerceAtLeast(0L) else 0L
            val model = if (live > 0L) live else m.generationDurationMs
            modelMs += model
            endAt = maxOf(endAt, m.createdAt + model)
        } else if (m.role == Role.TOOL) {
            toolMs += m.toolDurationMs
            // 工具消息在工具执行完成后创建，createdAt 即结束时刻
            endAt = maxOf(endAt, m.createdAt)
        } else {
            endAt = maxOf(endAt, m.createdAt)
        }
    }
    if (running) endAt = maxOf(endAt, nowMs)
    return TurnStats(
        elapsedMs = (endAt - user.createdAt).coerceAtLeast(0L),
        modelMs = modelMs,
        toolMs = toolMs,
    )
}

/** 上下文面板「轮次统计」扩展指标：全部由当前轮消息的真实耗时、usage 与延迟元数据计算。 */
data class TurnDetailStats(
    val elapsedMs: Long = 0L,
    val modelMs: Long = 0L,
    val toolMs: Long = 0L,
    /** 整个请求生成吞吐（本轮 completionTokens 总和 / 本轮已用时间），无输出 token 时为 null。 */
    val throughputTps: Double? = null,
    /** 本轮助手消息 firstDeltaMs（首个分片延迟）均值，无记录时为 null。 */
    val avgFirstDeltaMs: Long? = null,
    /** 本轮助手消息步数。 */
    val steps: Int = 0,
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    val cacheReadTokens: Int = 0,
    val hasUsage: Boolean = false,
) {
    /** 本轮缓存命中率：cachedTokens / promptTokens；未上报用量时返回 null。 */
    val cacheHitPercentText: String
        get() = if (hasUsage && promptTokens > 0) {
            "%.1f%%".format(cacheReadTokens * 100.0 / promptTokens).replace(".0%", "%").replace(",0%", "%")
        } else "—"
}

fun conversationTurnDetail(conv: Conversation, running: Boolean, nowMs: Long = 0L): TurnDetailStats {
    val base = conversationTurnStats(conv, running, nowMs)
    val start = conv.messages.indexOfLast { it.role == Role.USER && !it.guidance }
    if (start < 0) return TurnDetailStats(elapsedMs = base.elapsedMs, modelMs = base.modelMs, toolMs = base.toolMs)
    val turn = conv.messages.drop(start)
    val assistant = turn.filter { it.role == Role.ASSISTANT }
    val usages = assistant.mapNotNull { it.usage }
    val prompt = usages.sumOf { it.promptTokens }
    val completion = usages.sumOf { it.completionTokens }
    val cacheRead = usages.sumOf { it.cachedTokens }
    val deltas = assistant.mapNotNull { it.firstDeltaMs?.takeIf { v -> v >= 0L } }
    val throughput = if (completion > 0 && base.elapsedMs >= 200L) completion * 1000.0 / base.elapsedMs else null
    return TurnDetailStats(
        elapsedMs = base.elapsedMs,
        modelMs = base.modelMs,
        toolMs = base.toolMs,
        throughputTps = throughput,
        avgFirstDeltaMs = if (deltas.isEmpty()) null else deltas.sum() / deltas.size,
        steps = assistant.size,
        promptTokens = prompt,
        completionTokens = completion,
        cacheReadTokens = cacheRead,
        hasUsage = usages.isNotEmpty(),
    )
}

fun Conversation.currentRun(): TaskRun? {
    val goal = messages.lastOrNull { it.role == Role.USER && !it.guidance } ?: return null
    return runs.lastOrNull { it.goalId == goal.id && it.id == goal.runId }
}

fun Conversation.taskMessages(): List<ChatMessage> {
    val start = messages.indexOfLast { it.role == Role.USER && !it.guidance }
    return messages.drop(start.coerceAtLeast(0))
}

fun ChatMessage.isVerificationCommand(): Boolean = role == Role.TOOL && isVerificationCommand(toolName, toolArgs)

internal fun isVerificationCommand(toolName: String, toolArgs: String): Boolean {
    if (toolName !in setOf("run_command", "terminal_run")) return false
    val cmd = runCatching { Json.parseToJsonElement(toolArgs).jsonObject["command"]?.jsonPrimitive?.content }.getOrNull()
        ?.trim() ?: return false
    if (cmd.any { it in ";&|>\n\r" }) return false
    if (Regex("""(?:^|\s)(?:--(?:help|version|dry-run|collect-only|listtests|list-tests|if-present)|-h|-DskipTests|-Dmaven\.test\.skip)(?:\s|=|$)""",
            RegexOption.IGNORE_CASE).containsMatchIn(cmd)) return false
    return Regex(
        """^(?:(?:\.[/\\])?gradlew?(?:\.bat)?\s+(?:\S+\s+)*(?:[:\w-]*Test|[:\w-]*check|[:\w-]*build|[:\w-]*assemble\w*)|(?:npm|pnpm|yarn)\s+(?:run\s+)?(?:test|build|lint)|(?:python(?:3)?\s+-m\s+)?(?:pytest|unittest)|(?:go|cargo|dotnet|mvn)\s+(?:test|verify|build)|mvnw\s+(?:test|verify))(?:\s+.*)?$""",
        RegexOption.IGNORE_CASE,
    ).matches(cmd)
}

fun Conversation.finishStage(): TaskStage {
    val tools = taskMessages().filter { it.role == Role.TOOL && it.toolName != "update_plan" }
    val lastChange = tools.indexOfLast {
        it.fileChanges.isNotEmpty() || (it.toolReceipt?.readOnly == false && !it.isVerificationCommand() &&
            it.toolReceipt.status !in setOf(ToolStatus.REJECTED, ToolStatus.SKIPPED))
    }
    val invalidatedAt = currentRun()?.lastRollbackAt ?: 0L
    val checks = tools.drop(lastChange + 1).filter {
        it.isVerificationCommand() && it.createdAt > invalidatedAt
    }.associateBy { it.toolName to it.toolArgs }.values.map { it.toolReceipt }
    return when {
        tools.any { it.toolReceipt?.status == ToolStatus.UNKNOWN && it.createdAt > (currentRun()?.events
            ?.lastOrNull { e -> e.approval == "REVIEWED" }?.at ?: 0L) } -> TaskStage.REVIEW
        checks.any { it?.status in setOf(ToolStatus.TIMED_OUT, ToolStatus.FAILED) } -> TaskStage.CHECK_FAILED
        checks.isEmpty() && tools.getOrNull(lastChange)?.let {
            it.toolName in setOf("run_command", "terminal_run") && !it.toolOk
        } == true -> TaskStage.COMMAND_FAILED
        plan.any { it.status != PlanStepStatus.COMPLETED } -> TaskStage.UNVERIFIED
        checks.isNotEmpty() && checks.all { it?.status == ToolStatus.SUCCESS && it.exitCode == 0 } -> TaskStage.CHECK_PASSED
        lastChange >= 0 || tools.lastOrNull()?.toolOk == false -> TaskStage.UNVERIFIED
        else -> TaskStage.ANSWERED
    }
}

fun Conversation.interruptRun(reason: TaskStage, error: String): Conversation {
    val task = currentRun() ?: return this
    val now = nowMillis()
    var stage = reason
    var events = task.events
    val msgs = messages.toMutableList()
    val index = msgs.indexOfLast { it.runId == task.id && it.role == Role.ASSISTANT }
    if (index >= 0) {
        val assistant = msgs[index]
        if (assistant.toolCalls.isEmpty() && assistant.error == null && assistant.id == task.events.lastOrNull()?.stepId) {
            msgs[index] = assistant.copy(error = error, generationStartedAtMs = 0L)
        }
        for (call in assistant.toolCalls) {
            if (msgs.any { it.stepId == assistant.id && it.toolCallId == call.id && it.role == Role.TOOL }) continue
            val started = task.activeCallId == call.id
            val verified = task.preview?.takeIf { file ->
                started && file.before != file.after && file.after != null &&
                    runCatching { readTextFile(file.filePath) == file.after }.getOrDefault(false)
            }
            val receipt = when {
                verified != null -> ToolReceipt(ToolStatus.SUCCESS)
                started -> ToolReceipt(ToolStatus.UNKNOWN)
                reason == TaskStage.CANCELLED -> ToolReceipt(ToolStatus.CANCELLED)
                else -> ToolReceipt(ToolStatus.SKIPPED)
            }
            if (receipt.status == ToolStatus.UNKNOWN) stage = TaskStage.REVIEW
            val message = ChatMessage(
                role = Role.TOOL, runId = task.id, stepId = assistant.id,
                toolCallId = call.id, toolName = call.name, toolArgs = call.arguments,
                toolOk = receipt.ok, toolReceipt = receipt.copy(approval = task.events.lastOrNull { it.callId == call.id }?.approval.orEmpty()),
                fileChanges = listOfNotNull(verified),
                content = when {
                    verified != null -> "中断后已回读文件，内容与预期相同。"
                    started -> "已启动，未收到完整回执。请核对实际结果，勿重复执行。"
                    else -> "任务已中断，操作尚未启动。"
                },
            )
            msgs.add(message)
            events += TaskEvent(now, stage, assistant.id, call.id, status = receipt.status, messageId = message.id)
        }
    }
    val updated = task.copy(
        stage = stage, error = error, activeCallId = "", preview = null,
        events = events + TaskEvent(now, stage),
    )
    return copy(messages = msgs, runs = runs.map { if (it.id == task.id) updated else it }, updatedAt = now)
}

/** 当前会话的任务摘要（本地根据真实消息/计划/状态整理，不调用模型，不编造内容）。 */
data class ConversationSummary(
    val goal: String,
    val statusLabel: String,
    val running: Boolean,
    val userTurns: Int,
    val assistantReplies: Int,
    val toolCalls: Int,
    val toolErrors: Int,
    val planDone: Int,
    val planTotal: Int,
    val latestResult: String,
    val lastError: String?,
)

fun buildConversationSummary(conv: Conversation, running: Boolean): ConversationSummary {
    val messages = conv.taskMessages()
    val run = conv.currentRun()
    val lastUser = messages.firstOrNull { it.role == Role.USER && !it.guidance }
    val goal = lastUser?.let { msg ->
        msg.content.trim().ifBlank {
            val names = msg.attachments.map { it.name }.filter { it.isNotBlank() }
            if (names.isNotEmpty()) "查看附件：${names.joinToString("、")}" else "尚无用户指令"
        }
    } ?: "尚无用户指令"
    val userTurns = messages.count { it.role == Role.USER && !it.guidance }
    val assistantReplies = messages.count { it.role == Role.ASSISTANT && it.content.isNotBlank() }
    val toolMessages = messages.filter { it.role == Role.TOOL }
    val toolErrors = toolMessages.count { !it.toolOk }
    val planDone = conv.plan.count { it.status == PlanStepStatus.COMPLETED }
    val planTotal = conv.plan.size
    val lastAssistant = messages.lastOrNull { it.role == Role.ASSISTANT }
    val lastError = run?.error ?: lastAssistant?.error?.takeIf { it.isNotBlank() }
        ?: toolMessages.lastOrNull { !it.toolOk && run?.stage != TaskStage.CHECK_PASSED }
            ?.content?.lineSequence()?.firstOrNull()?.takeIf { it.isNotBlank() }
    val lastContent = messages.lastOrNull { it.role == Role.ASSISTANT && it.content.isNotBlank() }?.content.orEmpty()
    val latestResult = stripMarkdownForSummary(lastContent).let { text ->
        if (text.length > SUMMARY_RESULT_LIMIT) text.take(SUMMARY_RESULT_LIMIT).trimEnd() + "…" else text
    }
    val statusLabel = when {
        run != null -> run.stage.label
        running -> "进行中"
        lastError != null -> "出现错误"
        assistantReplies == 0 && userTurns > 0 -> "等待回复"
        assistantReplies > 0 && lastUser?.runId.isNullOrBlank() -> "历史记录，未核实"
        assistantReplies > 0 -> "已回复"
        else -> "空白会话"
    }
    return ConversationSummary(
        goal = goal,
        statusLabel = statusLabel,
        running = running,
        userTurns = userTurns,
        assistantReplies = assistantReplies,
        toolCalls = toolMessages.size,
        toolErrors = toolErrors,
        planDone = planDone,
        planTotal = planTotal,
        latestResult = latestResult,
        lastError = lastError,
    )
}

fun buildSummaryPlainText(summary: ConversationSummary, speedLine: String): String = buildString {
    appendLine("摘要")
    appendLine("状态：${summary.statusLabel}")
    appendLine("当前任务：${summary.goal}")
    val progress = buildList {
        add("${summary.assistantReplies} 轮回复")
        add("${summary.toolCalls} 次工具调用")
        if (summary.planTotal > 0) add("计划 ${summary.planDone}/${summary.planTotal}")
    }.joinToString(" · ")
    appendLine("进展：$progress")
    if (summary.latestResult.isNotBlank()) appendLine("最新结果：${summary.latestResult}")
    if (!summary.lastError.isNullOrBlank()) appendLine("最近错误：${summary.lastError}")
    if (speedLine.isNotBlank()) appendLine("生成速度：$speedLine")
}

private const val SUMMARY_RESULT_LIMIT = 300

internal fun stripMarkdownForSummary(raw: String): String {
    if (raw.isBlank()) return ""
    var text = raw
    text = text.replace(Regex("```[\\s\\S]*?```"), " ")
    text = text.replace(Regex("`([^`]*)`"), "$1")
    text = text.replace(Regex("!\\[[^\\]]*\\]\\([^)]*\\)"), " ")
    text = text.replace(Regex("\\[([^\\]]+)\\]\\([^)]*\\)"), "$1")
    text = text.replace(Regex("(?m)^\\s{0,3}#{1,6}\\s*"), "")
    text = text.replace(Regex("(?m)^\\s*(?:[-*+]|\\d+\\.)\\s+"), "")
    text = text.replace(Regex("[*_>#]+"), "")
    text = text.replace(Regex("\\s+"), " ")
    return text.trim()
}

enum class ArtifactKind { FILE, IMAGE, VIDEO, SCREENSHOT }

/** 对话产物条目：文件改动、生成的图片/视频、浏览器截图。 */
data class ConversationArtifact(
    val key: String,
    val kind: ArtifactKind,
    val title: String,
    val subtitle: String = "",
    val path: String = "",
    /** 文件状态：新建 / 修改 / 删除 / 已撤销；媒体为比例或时长；截图为“截图” */
    val status: String = "",
    val added: Int = 0,
    val removed: Int = 0,
    val timestampMs: Long = 0L,
    val changes: List<FileChange> = emptyList(),
)

fun collectConversationArtifacts(conv: Conversation): List<ConversationArtifact> {
    val edits = LinkedHashMap<String, MutableList<FileChange>>()
    val timestamps = mutableMapOf<String, Long>()
    val media = ArrayList<ConversationArtifact>()
    val shots = ArrayList<ConversationArtifact>()
    for (msg in conv.messages) {
        if (msg.role == Role.TOOL) {
            for (change in msg.fileChanges) {
                val key = change.filePath.ifBlank { change.path }
                if (key.isBlank()) continue
                edits.getOrPut(key) { mutableListOf() }.add(change)
                timestamps[key] = msg.createdAt
            }
            if (msg.toolName == "browser_screenshot" && msg.toolOk) {
                val saved = msg.content.lineSequence()
                    .firstOrNull { it.trim().startsWith("页面截图已保存：") }
                    ?.substringAfter("页面截图已保存：")
                    ?.trim()
                    .orEmpty()
                if (saved.isNotBlank()) {
                    shots += ConversationArtifact(
                        key = "shot:${msg.id}",
                        kind = ArtifactKind.SCREENSHOT,
                        title = saved.substringAfterLast('\\').substringAfterLast('/').ifBlank { "页面截图" },
                        subtitle = saved,
                        path = saved,
                        status = "截图",
                        timestampMs = msg.createdAt,
                    )
                }
            }
            continue
        }
        if (msg.role != Role.ASSISTANT || msg.media.isEmpty()) continue
        msg.media.forEachIndexed { index, item ->
            val isVideo = item.kind.equals("video", ignoreCase = true)
            val meta = if (isVideo) {
                listOf(
                    item.durationSec.takeIf { it > 0 }?.let { "${it}s" }.orEmpty(),
                    item.aspectRatio,
                ).filter { it.isNotBlank() }.joinToString(" · ")
            } else {
                listOf(item.aspectRatio, item.provider).filter { it.isNotBlank() }.joinToString(" · ")
            }
            val prompt = item.prompt.replace(Regex("\\s+"), " ").trim()
            val subtitle = listOf(item.model, prompt.take(60)).filter { it.isNotBlank() }.joinToString(" · ")
            media += ConversationArtifact(
                key = "${msg.id}:media:$index",
                kind = if (isVideo) ArtifactKind.VIDEO else ArtifactKind.IMAGE,
                title = if (isVideo) "生成的视频" else "生成的图片",
                subtitle = subtitle,
                status = meta,
                timestampMs = msg.createdAt,
            )
        }
    }
    val files = edits.map { (path, all) ->
        val active = all.filterNot { it.undone }
        val display = all.last().path.ifBlank { path }
        val changes = if (active.size < 2 || active.zipWithNext().any { (a, b) -> a.after != b.before }) active
            else listOf(com.abzmdbzb.chat.core.tools.FileDiff.create(display, path, active.first().before, active.last().after))
        val status = when {
            changes.isEmpty() -> "已撤销"
            changes.size > 1 -> "分段改动"
            changes.single().before == changes.single().after -> "无净变化"
            changes.single().after == null -> "删除"
            changes.single().before == null -> "新建"
            else -> "修改"
        }
        ConversationArtifact(
            key = path, kind = ArtifactKind.FILE,
            title = display.substringAfterLast('\\').substringAfterLast('/').ifBlank { display },
            subtitle = display, path = path, status = status,
            added = changes.sumOf { it.added }, removed = changes.sumOf { it.removed },
            timestampMs = timestamps.getValue(path), changes = changes,
        )
    }
    return files + media + shots
}

/** 本会话通过 load_skill 实际成功加载过的技能。 */
data class UsedSkill(
    val name: String,
    val description: String = "",
    val directory: String = "",
    val calls: Int = 1,
)

fun collectUsedSkills(conv: Conversation): List<UsedSkill> {
    val map = LinkedHashMap<String, UsedSkill>()
    for (msg in conv.messages) {
        if (msg.role != Role.TOOL || msg.toolName != "load_skill" || !msg.toolOk) continue
        val argName = runCatching {
            Json.parseToJsonElement(msg.toolArgs).jsonObject["name"]?.jsonPrimitive?.contentOrNull
        }.getOrNull()?.trim().orEmpty()
        val resultLines = msg.content.lineSequence().toList()
        val name = argName.ifBlank {
            resultLines.firstOrNull { it.startsWith("技能：") }?.removePrefix("技能：")?.trim().orEmpty()
        }
        if (name.isBlank()) continue
        val description = resultLines.firstOrNull { it.startsWith("描述：") }?.removePrefix("描述：")?.trim().orEmpty()
        val directory = resultLines.firstOrNull { it.startsWith("技能目录：") }?.removePrefix("技能目录：")?.trim().orEmpty()
        val prev = map[name]
        map[name] = UsedSkill(
            name = name,
            description = description.ifBlank { prev?.description.orEmpty() },
            directory = directory.ifBlank { prev?.directory.orEmpty() },
            calls = (prev?.calls ?: 0) + 1,
        )
    }
    return map.values.toList()
}