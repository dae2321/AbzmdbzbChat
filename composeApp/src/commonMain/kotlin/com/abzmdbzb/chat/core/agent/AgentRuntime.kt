package com.abzmdbzb.chat.core.agent

import com.abzmdbzb.chat.core.agent.AgentLoopGuard.Action
import com.abzmdbzb.chat.core.chat.ContextOverflowRecovery
import com.abzmdbzb.chat.core.chat.ContextWindow
import com.abzmdbzb.chat.core.engine.ChatBackend
import com.abzmdbzb.chat.core.engine.ChatRequestContext
import com.abzmdbzb.chat.core.engine.ChatResult
import com.abzmdbzb.chat.core.model.newId
import com.abzmdbzb.chat.core.model.AgentAccessMode
import com.abzmdbzb.chat.core.model.GatewayConfig
import com.abzmdbzb.chat.core.protocol.ChatDelta
import com.abzmdbzb.chat.core.protocol.ToolSpec
import com.abzmdbzb.chat.core.skill.SkillInfo
import com.abzmdbzb.chat.core.store.TrajectoryDraft
import com.abzmdbzb.chat.core.store.TrajectoryKind
import com.abzmdbzb.chat.core.store.nowMillis
import com.abzmdbzb.chat.core.tools.ToolDef
import com.abzmdbzb.chat.core.tools.ToolOutput
import com.abzmdbzb.chat.core.tools.ToolRegistry
import com.abzmdbzb.chat.core.tools.AGENT_TOOL_OUTPUT_MAX_CHARS
import com.abzmdbzb.chat.core.tools.AGENT_TOOL_OUTPUT_MAX_LINES
import com.abzmdbzb.chat.core.tools.truncateToolOutputWithStore
import com.abzmdbzb.chat.core.tools.runToolInterruptibly
import com.abzmdbzb.chat.core.tools.validateToolArguments
import com.abzmdbzb.chat.model.ToolReceipt
import com.abzmdbzb.chat.model.isVerificationCommand
import com.abzmdbzb.chat.model.ToolStatus
import com.abzmdbzb.chat.model.ApprovalDecision
import com.abzmdbzb.chat.model.ChatMedia
import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.ContextUsageSnapshot
import com.abzmdbzb.chat.model.FileChange
import com.abzmdbzb.chat.model.PlanStep
import com.abzmdbzb.chat.model.PlanStepStatus
import com.abzmdbzb.chat.model.Role
import com.abzmdbzb.chat.model.ToolCallItem
import com.abzmdbzb.chat.model.UsageInfo
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

internal class StreamingReply(
    /** >0 时开启展示平滑：成批到达的分片在不超过该窗口内匀速展示，避免整段一次性砸到屏幕。 */
    private val paceMs: Long = 0L,
    private val publish: suspend (String, String, UsageInfo?) -> Unit,
) {
    private val content = StringBuilder()
    private val reasoning = StringBuilder()
    private var lastFlush = 0L
    private var pending = false
    private var shownContent = 0
    private var shownReasoning = 0
    var usage: UsageInfo? = null
        private set

    val hasPendingReveal: Boolean get() = shownContent < content.length || shownReasoning < reasoning.length

    suspend fun accept(delta: ChatDelta, now: Long = nowMillis()) {
        val firstText = content.isEmpty() && delta.content.isNotEmpty()
        val firstReasoning = reasoning.isEmpty() && delta.reasoning.isNotEmpty()
        if (delta.content.isNotEmpty()) content.append(delta.content)
        if (delta.reasoning.isNotEmpty()) reasoning.append(delta.reasoning)
        usage = delta.usage ?: usage
        pending = pending || delta.content.isNotEmpty() || delta.reasoning.isNotEmpty() || delta.usage != null
        if (paceMs <= 0L) {
            if (firstText || firstReasoning || now - lastFlush >= 32L || now < lastFlush || delta.finishReason != null) {
                flush(now)
            }
            return
        }
        // 平滑模式：首段正文立即亮相；其余按 24ms 步进匀速揭示，突发积压最多 160ms 追平
        if (firstText || firstReasoning) {
            shownContent = minOf(content.length, if (delta.content.isNotEmpty()) minOf(content.length, 12) else shownContent)
            shownReasoning = if (delta.reasoning.isNotEmpty()) minOf(reasoning.length, 12) else shownReasoning
            if (delta.content.isEmpty()) shownContent = 0
            lastFlush = now
            emitRevealed()
            return
        }
        if (delta.finishReason != null) {
            flush()
            return
        }
        if (now - lastFlush >= 24L || now < lastFlush) {
            revealSlice(now)
        }
    }

    /** 由外部定时器驱动的推进步：把缓存里尚未展示的部分切出下一小片。 */
    suspend fun advancePacing(now: Long = nowMillis()) {
        if (paceMs <= 0L || !hasPendingReveal) return
        if (now - lastFlush >= 24L || now < lastFlush) revealSlice(now)
    }

    private suspend fun revealSlice(now: Long) {
        val cRem = content.length - shownContent
        val rRem = reasoning.length - shownReasoning
        if (cRem <= 0 && rRem <= 0) return
        val steps = (paceMs.coerceAtLeast(48L) / 24L).toInt().coerceIn(2, 8)
        val cStep = maxOf(2, (cRem + steps - 1) / steps)
        val rStep = maxOf(2, (rRem + steps - 1) / steps)
        shownContent = minOf(content.length, shownContent + cStep)
        shownReasoning = minOf(reasoning.length, shownReasoning + rStep)
        lastFlush = now
        pending = true
        emitRevealed()
    }

    private suspend fun emitRevealed() {
        if (!pending) return
        pending = false
        publish(content.substring(0, shownContent), reasoning.substring(0, shownReasoning), usage)
    }

    suspend fun flush(now: Long = nowMillis()) {
        if (!pending && shownContent == content.length && shownReasoning == reasoning.length) {
            lastFlush = now
            return
        }
        shownContent = content.length
        shownReasoning = reasoning.length
        pending = true
        lastFlush = now
        emitRevealed()
    }
}

data class AgentRunResult(
    val success: Boolean,
    val content: String = "",
    val reasoning: String = "",
    val error: String? = null,
    val steps: Int = 0,
    val toolRuns: Int = 0,
    val compacted: Boolean = false,
    val needsReview: Boolean = false,
    val goalRounds: Int = 0,
)

/** Agent 运行时与界面/存储之间的回调：控制器负责把每一步助手消息与工具结果写入会话并刷新 UI。 */
interface AgentSession {
    suspend fun onAssistantStart(model: String): String
    suspend fun onStepResponse(messageId: String, result: ChatResult) {}
    suspend fun onAssistantDelta(messageId: String, content: String, reasoning: String, usage: UsageInfo?)
    suspend fun onAssistantDone(
        messageId: String,
        content: String,
        reasoning: String,
        toolCalls: List<ToolCallItem>,
        finishReason: String?,
        usage: UsageInfo?,
        error: String?,
    )

    /** 工具开始执行（或进入审批等待）：界面用于显示实时进度 */
    suspend fun onToolStart(call: ToolCallItem, argsJson: String) {}

    /** 工具执行完成：返回已持久化的工具消息，供下一轮发给模型 */
    suspend fun onToolResult(
        call: ToolCallItem,
        argsJson: String,
        result: String,
        ok: Boolean,
        durationMs: Long,
        fileChanges: List<FileChange> = emptyList(),
        receipt: ToolReceipt,
        media: List<ChatMedia> = emptyList(),
    ): ChatMessage

    suspend fun beforeToolExecution(call: ToolCallItem, tool: ToolDef, approval: String): String? = null

    /** 有副作用的工具执行前询问用户是否允许 */
    suspend fun requestApproval(tool: ToolDef, args: JsonObject): Boolean

    /** 审批并返回处理粒度（仅本次 / 本对话 / 始终允许 / 拒绝）；默认退化为布尔审批 */
    suspend fun requestApprovalDecision(tool: ToolDef, args: JsonObject): ApprovalDecision =
        if (requestApproval(tool, args)) ApprovalDecision.ALLOW_ONCE else ApprovalDecision.REJECT

    /** 模型通过 update_plan 工具更新执行计划 */
    suspend fun onPlanUpdate(steps: List<PlanStep>) {}

    /** 对话历史被自动压缩时通知界面 */
    suspend fun onContextCompacted(removedMessages: Int, beforeChars: Int, afterChars: Int) {}

    /** 即将调用模型生成早期上下文交接摘要时通知界面（可选展示进度）。 */
    suspend fun onContextSummaryStarted() {}

    /** 取出用户在当前任务运行中注入的引导消息（下一步模型调用前合并进上下文）。 */
    suspend fun takeGuidanceMessages(): List<ChatMessage> = emptyList()
}

/**
 * 桌面端 Agent 主循环：模型 ↔ 工具多步往返。
 * 1. 把可用工具声明发给模型（流式），请求前按预算压缩历史上下文；
 * 2. 若模型返回 tool_calls：update_plan 直接更新任务计划；同一轮多个只读工具并行执行；
 *    有副作用的工具逐个校验参数、请求确认、执行并把结果与文件改动记录回传；
 * 3. 继续下一轮，直到模型给出最终回答或达到最大轮数。
 */
class AgentRuntime(
    private val engine: ChatBackend,
    private val registry: ToolRegistry,
    private val maxSteps: Int = MAX_STEPS,
    /** 手动指定字符预算（测试或特殊场景）；<=0 时按 contextTokens 和提示词/工具占用自动计算。 */
    private val contextBudgetChars: Int = 0,
    /** 模型有效上下文 token 上限；<=0 表示未知，回退到默认字符预算。 */
    private val contextTokens: Int = 0,
    /** 可选的 LLM 交接摘要器；为 null（如部分本地测试）时直接使用 ContextCompactor 本地规则压缩。 */
    private val historySummarizer: HistorySummarizer? = null,
    /** 可选轨迹记录器：仅追加记录模型看到的一切与框架注入，默认不落盘。 */
    private val trajectory: (TrajectoryDraft) -> Unit = {},
) {
    private fun record(
        kind: TrajectoryKind,
        source: String = "",
        text: String = "",
        runId: String = "",
        stepId: String = "",
        inputTokens: Int = 0,
        outputTokens: Int = 0,
        cachedTokens: Int = 0,
    ) {
        runCatching {
            trajectory(TrajectoryDraft(kind, source, text, runId, stepId, inputTokens = inputTokens,
                outputTokens = outputTokens, cachedTokens = cachedTokens))
        }
    }

    private data class PreparedCall(
        val call: ToolCallItem,
        val argsObj: JsonObject,
        val argsError: String? = null,
        val tool: ToolDef? = null,
    )

    private data class ToolRunOutcome(
        val text: String,
        val ok: Boolean,
        val images: List<String> = emptyList(),
        val fileChanges: List<FileChange> = emptyList(),
        val receipt: ToolReceipt = ToolReceipt(if (ok) ToolStatus.SUCCESS else ToolStatus.SKIPPED),
        val media: List<ChatMedia> = emptyList(),
    )

    suspend fun run(
        config: GatewayConfig,
        model: String,
        history: List<ChatMessage>,
        tools: List<ToolDef>,
        session: AgentSession,
        skills: List<SkillInfo> = emptyList(),
        accessMode: AgentAccessMode = AgentAccessMode.ASK,
        displayModel: String = model,
        maxOutputTokens: Int? = null,
        referenceContext: String = "",
        onContextUsage: (ContextUsageSnapshot) -> Unit = {},
        /** 会话目标（OpenChamber Session Goals）；未设置时不启用续跑。 */
        goal: SessionGoal? = null,
        goalEvaluator: GoalEvaluator? = null,
        onGoalRound: (Int) -> Unit = {},
        /** 非空表示模式会话：模式提示词替代全局提示词并跳过项目指令文件。 */
        modePrompt: String? = null,
    ): AgentRunResult {
        val llmHistory = history.toMutableList()
        val advertised = tools.associateBy { it.name }
        val specs = tools.map { ToolSpec(it.name, it.description, it.parameters) }
        val systemPrompt = buildSystemPrompt(config, tools, skills, accessMode, maxSteps, referenceContext, modePrompt)
        record(TrajectoryKind.SYSTEM_PROMPT, "harness", systemPrompt)
        if (referenceContext.isNotBlank()) record(TrajectoryKind.CONTEXT_INJECTION, "harness", referenceContext)
        history.lastOrNull { it.role == Role.USER && !it.guidance }?.let {
            record(TrajectoryKind.USER, "user", it.content)
        }
        val toolSchemaChars = specs.sumOf { it.name.length + it.description.length + it.parameters.toString().length + 32 }
        val promptBreakdown = AgentPrompt.breakdown(config, tools, skills, accessMode, maxSteps, referenceContext, modePrompt)
        val effectiveBudgetChars = if (contextBudgetChars > 0) {
            contextBudgetChars
        } else {
            ContextWindow.agentMessageBudgetChars(contextTokens, maxOutputTokens, systemPrompt.length, toolSchemaChars)
                ?: CONTEXT_BUDGET_CHARS
        }
        val loopGuard = AgentLoopGuard()
        val previous = history.drop(history.indexOfLast { it.role == Role.USER && !it.guidance }.coerceAtLeast(0))
        val goalId = previous.firstOrNull { it.role == Role.USER && !it.guidance }?.runId.orEmpty()
        var preferredModel = previous.lastOrNull { it.role == Role.ASSISTANT && it.error == null && it.model.isNotBlank() }?.model.orEmpty()
        val completed = mutableSetOf<String>()
        val passedChecks = mutableSetOf<String>()
        val declarations = previous.filter { it.toolCalls.isNotEmpty() }.associateBy { it.id }
        for (result in previous.filter { it.role == Role.TOOL }) {
            val receipt = result.toolReceipt ?: continue
            val call = declarations[result.stepId]?.toolCalls?.firstOrNull { it.id == result.toolCallId } ?: continue
            val args = runCatching { Json.parseToJsonElement(call.arguments).jsonObject }.getOrNull() ?: continue
            val signature = AgentLoopGuard.signature(call.name, args)
            if (receipt.status in setOf(ToolStatus.CANCELLED, ToolStatus.SKIPPED)) continue
            if (!receipt.readOnly && receipt.ok && result.fileChanges.isNotEmpty()) {
                loopGuard.onProgress()
                passedChecks.clear()
            }
            if (receipt.ok && result.isVerificationCommand()) {
                passedChecks += signature
            } else if (receipt.ok && !receipt.readOnly && call.name != "update_plan" || receipt.status == ToolStatus.UNKNOWN) {
                completed += signature
            } else if (!receipt.ok) {
                loopGuard.check(signature)
                loopGuard.onFailure(signature, result.content)
            }
        }
        var toolRuns = 0
        var lastContent = ""
        var lastReasoning = ""
        var anyCompacted = false
        var emptyFinalRetries = 0
        var goalRounds = 0
        var overflowRetries = 0

        for (step in 1..maxSteps) {
            // 运行中引导：在下一步模型调用前把用户的补充/纠正指令追加到上下文，立即生效
            val guidance = session.takeGuidanceMessages()
            if (guidance.isNotEmpty()) {
                guidance.forEach { record(TrajectoryKind.GUIDANCE, "harness", it.content, goalId) }
                llmHistory.addAll(guidance)
            }
            // 发送前压缩历史，避免长任务撑爆上下文窗口（预算已扣除输出预留、系统提示词与工具定义占用）
            val compacted = compactHistory(llmHistory, effectiveBudgetChars, config, model, session)
            if (compacted.afterChars > effectiveBudgetChars) {
                return AgentRunResult(false, lastContent, lastReasoning, "目标、引导或附件超过可用上下文，请缩小范围后重试。", step - 1, toolRuns, anyCompacted)
            }
            if (compacted.compacted) {
                llmHistory.clear()
                llmHistory.addAll(compacted.messages)
                anyCompacted = true
                session.onContextCompacted(compacted.removedMessages, compacted.beforeChars, compacted.afterChars)
                record(
                    TrajectoryKind.COMPACTION, "harness",
                    "移除 ${compacted.removedMessages} 条消息，${compacted.beforeChars} → ${compacted.afterChars} 字符",
                    goalId,
                )
            }

            onContextUsage(
                ContextUsageSnapshot.fromChars(
                    systemPromptChars = promptBreakdown.systemChars,
                    toolsChars = promptBreakdown.toolsChars + toolSchemaChars,
                    messagesChars = compacted.afterChars +
                        promptBreakdown.referenceChars,
                    connectorsChars = promptBreakdown.connectorsChars,
                    skillsChars = promptBreakdown.skillsChars,
                    limitTokens = contextTokens,
                    model = displayModel,
                )
            )
            val assistantId = session.onAssistantStart(displayModel)
            val updates = StreamingReply(
                publish = { content, reasoning, usage -> session.onAssistantDelta(assistantId, content, reasoning, usage) },
                paceMs = PACING_WINDOW_MS,
            )
            val request = ChatRequestContext(newId("req"), goalId, assistantId, preferredModel)
            val pacerScope = kotlinx.coroutines.CoroutineScope(kotlin.coroutines.coroutineContext)
            val ticker = pacerScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                while (isActive) {
                    delay(24L)
                    if (updates.hasPendingReveal) updates.advancePacing(nowMillis())
                }
            }
            val result = try {
                withContext(request) {
                    engine.chat(
                        config = config,
                        model = model,
                        messages = llmHistory,
                        systemPrompt = systemPrompt,
                        tools = specs,
                        maxOutputTokens = maxOutputTokens,
                        onDelta = { updates.accept(it) },
                    )
                }
            } finally {
                ticker.cancel()
                updates.flush()
            }
            if (result.success && result.model.isNotBlank()) preferredModel = result.model
            session.onStepResponse(assistantId, result.copy(requestId = result.requestId.ifBlank { request.requestId }))
            val usage = result.usage ?: updates.usage
            record(TrajectoryKind.ASSISTANT, result.model.ifBlank { displayModel }, result.content, goalId, assistantId)
            if (result.reasoning.isNotBlank()) {
                record(TrajectoryKind.REASONING, result.model.ifBlank { displayModel }, result.reasoning, goalId, assistantId)
            }
            if (usage != null) {
                record(
                    TrajectoryKind.USAGE, result.model.ifBlank { displayModel },
                    "输入 ${usage.promptTokens} / 输出 ${usage.completionTokens} / 缓存读取 ${usage.cachedTokens}",
                    goalId, assistantId,
                    inputTokens = usage.promptTokens, outputTokens = usage.completionTokens, cachedTokens = usage.cachedTokens,
                )
            }
            if (!result.success) {
                // 上下文超限：按 Harness 的做法逐级降级后重发，而不是直接失败。
                val overflow = ContextOverflowRecovery.isContextOverflow(result.error)
                if (overflow && overflowRetries < MAX_OVERFLOW_RETRIES) {
                    val degraded = degradeForOverflow(llmHistory)
                    if (degraded != null) {
                        overflowRetries++
                        llmHistory.clear()
                        llmHistory.addAll(degraded.messages)
                        anyCompacted = true
                        session.onContextCompacted(
                            llmHistory.size - degraded.messages.size,
                            ContextCompactor.estimateChars(degraded.messages),
                            ContextCompactor.estimateChars(degraded.messages),
                        )
                        record(TrajectoryKind.COMPACTION, "harness", "上下文超限，${degraded.note}", goalId)
                        continue
                    }
                }
                session.onAssistantDone(
                    assistantId, result.content, result.reasoning, emptyList(),
                    result.finishReason, usage, result.error ?: "请求失败",
                )
                return AgentRunResult(false, result.content, result.reasoning, result.error ?: "请求失败", step, toolRuns, anyCompacted)
            }

            lastContent = result.content
            lastReasoning = result.reasoning
            val prepared = result.toolCalls.map { prepareCall(it, advertised[it.name]) }
            prepared.forEach { p ->
                record(TrajectoryKind.TOOL_CALL, p.call.name, p.argsObj.toString(), goalId, assistantId)
                if (p.call.name == "subagent") {
                    record(TrajectoryKind.SUBAGENT, "subagent", p.argsObj.toString(), goalId, assistantId)
                }
            }
            val calls = prepared.map { it.call.copy(arguments = it.argsObj.toString()) }
            if (calls.any { it.id.isBlank() || it.name.isBlank() } || calls.distinctBy { it.id }.size != calls.size) {
                val error = "工具调用 ID 或名称无效，已停止执行。"
                session.onAssistantDone(assistantId, result.content, result.reasoning, emptyList(), result.finishReason, usage, error)
                return AgentRunResult(false, result.content, result.reasoning, error, step, toolRuns, anyCompacted)
            }
            val assistantMsg = ChatMessage(
                id = assistantId,
                role = Role.ASSISTANT,
                content = result.content,
                reasoning = result.reasoning,
                model = displayModel,
                usage = usage,
                toolCalls = calls,
            )
            session.onAssistantDone(
                assistantId, result.content, result.reasoning, calls,
                result.finishReason, usage, null,
            )
            llmHistory.add(assistantMsg)
            if (calls.isEmpty()) {
                // 模型刚准备给出最终答复时收到了运行中引导：继续下一轮，让模型结合引导补充或修正
                val lateGuidance = session.takeGuidanceMessages()
                if (lateGuidance.isNotEmpty()) {
                    lateGuidance.forEach { record(TrajectoryKind.GUIDANCE, "harness", it.content, goalId) }
                    llmHistory.addAll(lateGuidance)
                    emptyFinalRetries = 0
                    continue
                }
                // 个别思考模型偶尔只输出思考过程就结束回合；给一次明确提醒让它补上最终答复，避免界面出现空白回答。
                if (result.content.isBlank() && emptyFinalRetries < 1 && step < maxSteps) {
                    emptyFinalRetries++
                    llmHistory.add(ChatMessage(role = Role.USER, content = "请直接输出给用户的最终答复，不要只输出思考过程。", guidance = true))
                    continue
                }
                if (result.content.isBlank()) {
                    return AgentRunResult(false, result.content, result.reasoning, "模型没有返回有效答复", step, toolRuns, anyCompacted)
                }
                val activeGoal = goal?.takeIf { it.isActive }
                if (activeGoal != null && goalEvaluator != null) {
                    val verdict = runCatching { goalEvaluator.evaluate(activeGoal, llmHistory) }
                        .getOrDefault(GoalVerdict.DONE)
                    if (verdict == GoalVerdict.CONTINUE && goalRounds < activeGoal.maxRounds) {
                        goalRounds++
                        onGoalRound(goalRounds)
                        val note = "会话目标尚未完成（第 $goalRounds/${activeGoal.maxRounds} 轮）：${activeGoal.description}。" +
                            "请基于已核实的工具结果继续推进，不要重复已完成的步骤。"
                        record(TrajectoryKind.GUIDANCE, "harness", note, goalId)
                        llmHistory.add(ChatMessage(role = Role.USER, content = note, guidance = true))
                        continue
                    }
                }
                return AgentRunResult(true, result.content, result.reasoning, null, step, toolRuns, anyCompacted, goalRounds = goalRounds)
            }

            val signatures = prepared.map { p ->
                if (p.argsError == null) {
                    AgentLoopGuard.signature(p.call.name, p.argsObj)
                } else {
                    "${p.call.name}|raw:${p.call.arguments.trim()}"
                }
            }
            // 同一轮多个只读工具（非 update_plan）并行执行；有重复跳过项时退回顺序处理，便于逐条给出提示
            val readBatch = prepared.size > 1 && signatures.distinct().size == prepared.size && prepared.all {
                it.argsError == null && it.tool != null && it.tool.readOnly && !it.tool.requiresApproval && it.call.name != "update_plan"
            }
            val guardDecisions = if (readBatch) signatures.map(loopGuard::check) else emptyList()
            val canRunParallel = readBatch && guardDecisions.all { it.action == Action.ALLOW }
            if (canRunParallel) {
                for (batch in prepared.chunked(4)) {
                    val results = coroutineScope {
                        batch.map { p ->
                            session.onToolStart(p.call, p.argsObj.toString())
                            val blocked = session.beforeToolExecution(p.call.copy(arguments = p.argsObj.toString()), requireNotNull(p.tool), "")
                            async {
                                val started = nowMillis()
                                val outcome = if (blocked == null) executeRegistered(p) else ToolRunOutcome(blocked, false)
                                outcome to (nowMillis() - started).coerceAtLeast(1)
                            }
                        }.awaitAll()
                    }
                    results.forEachIndexed { index, (outcome, elapsed) ->
                        val p = batch[index]
                        if (outcome.receipt.status != ToolStatus.SKIPPED) toolRuns++
                        if (!outcome.ok) loopGuard.onFailure(AgentLoopGuard.signature(p.call.name, p.argsObj), outcome.text)
                        emitToolResult(session, llmHistory, p, outcome, elapsed)
                    }
                }
                continue
            }

            for ((index, p) in prepared.withIndex()) {
                currentCoroutineContext().ensureActive()
                val decision = guardDecisions.getOrNull(index) ?: loopGuard.check(signatures[index])
                if (decision.action == Action.STOP) {
                    val stopText = decision.message.ifBlank { "检测到重复调用，已停止本轮。" }
                    for (remaining in prepared.drop(index)) {
                        session.onToolStart(remaining.call, remaining.argsObj.toString())
                        emitToolResult(session, llmHistory, remaining, ToolRunOutcome(stopText, false), 0)
                    }
                    return AgentRunResult(false, lastContent, lastReasoning, stopText, step, toolRuns, anyCompacted)
                }
                session.onToolStart(p.call, p.argsObj.toString())
                val started = nowMillis()
                var approval = ""
                val tool = p.tool
                val outcome = when {
                    decision.action == Action.SKIP -> ToolRunOutcome(decision.message, false)
                    signatures[index] in completed || signatures[index] in passedChecks -> ToolRunOutcome("检查点已记录相同操作，未重复执行。请核对已有回执。", false)
                    tool == null -> ToolRunOutcome("未知工具：${p.call.name}（可用工具：${advertised.keys.joinToString("、")}）", false)
                    p.argsError != null -> ToolRunOutcome(p.argsError, false)
                    accessMode == AgentAccessMode.READ_ONLY && !tool.readOnly ->
                        ToolRunOutcome("当前为只读模式，工具 ${p.call.name} 不可用。", false, receipt = ToolReceipt(ToolStatus.REJECTED))
                    p.call.name == "update_plan" -> applyPlanTool(p.argsObj, session)
                    else -> {
                        // 引导不取消已声明的工具或待审批操作：本轮工具全部执行完后，在下一轮循环开头统一注入。
                        if (accessMode != AgentAccessMode.AUTO && tool.requiresApproval) {
                            approval = session.requestApprovalDecision(tool, p.argsObj).name
                        } else if (!tool.readOnly) {
                            approval = if (accessMode == AgentAccessMode.AUTO) "AUTO" else "PREAPPROVED"
                        }
                        currentCoroutineContext().ensureActive()
                        when {
                            approval == ApprovalDecision.REJECT.name -> ToolRunOutcome(
                                "用户拒绝执行工具 ${p.call.name}，请向用户说明。", false, receipt = ToolReceipt(ToolStatus.REJECTED),
                            )
                            registry.get(tool.name) !== tool -> ToolRunOutcome("工具已变更，本次未执行。", false)
                            else -> {
                                val blocked = session.beforeToolExecution(p.call.copy(arguments = p.argsObj.toString()), tool, approval)
                                if (blocked != null) ToolRunOutcome(blocked, false)
                                else {
                                    currentCoroutineContext().ensureActive()
                                    toolRuns++
                                    executeRegistered(p)
                                }
                            }
                        }
                    }
                }
                if (decision.action == Action.ALLOW) {
                    if (!outcome.ok) {
                        loopGuard.onFailure(signatures[index], outcome.text)
                    } else if (outcome.ok && tool != null && !tool.readOnly && p.call.name != "update_plan") {
                        if (p.call.name in setOf("run_command", "terminal_run")) {
                            if (isVerificationCommand(p.call.name, p.argsObj.toString())) passedChecks += signatures[index]
                            else completed += signatures[index]
                        } else {
                            loopGuard.onProgress(keepLast = index < prepared.lastIndex)
                            if (outcome.fileChanges.isNotEmpty()) passedChecks.clear()
                        }
                    }
                }
                val recorded = outcome.copy(receipt = outcome.receipt.copy(approval = approval))
                emitToolResult(session, llmHistory, p, recorded, (nowMillis() - started).coerceAtLeast(0))
                if (recorded.receipt.status == ToolStatus.UNKNOWN && tool?.readOnly != true) {
                    val reason = "工具 ${p.call.name} 执行结果未知，后续操作已暂停。请核对实际状态后继续。"
                    for (remaining in prepared.drop(index + 1)) {
                        emitToolResult(session, llmHistory, remaining,
                            ToolRunOutcome("前一操作结果未知，本次未执行。", false), 0)
                    }
                    return AgentRunResult(false, lastContent, lastReasoning, reason, step, toolRuns, anyCompacted, needsReview = true)
                }
            }
        }

        val err = "已达到最大工具调用轮数（$maxSteps 轮），已停止。"
        return AgentRunResult(false, lastContent, lastReasoning, err, maxSteps, toolRuns, anyCompacted)
    }

    /**
     * 上下文超限时的降级：先裁剪过长工具结果，再省略最旧消息。
     *
     * 顺序与 Harness `region.ts` 一致：工具结果裁剪是无损于「已完成步骤」的，
     * 比直接丢历史更划算；两者都无空间时才放弃。
     */
    private fun degradeForOverflow(messages: List<ChatMessage>): ContextOverflowRecovery.Degradation? =
        ContextOverflowRecovery.pruneToolResults(messages)
            ?: ContextOverflowRecovery.omitOldest(messages)

    private suspend fun compactHistory(
        messages: List<ChatMessage>,
        budgetChars: Int,
        config: GatewayConfig,
        model: String,
        session: AgentSession,
    ): ContextCompactor.Result {
        // 发送前先按本次预算裁剪工具结果（Harness ToolResultPruner 思路）：
        // 写入时的硬截断只保证单条上限，这里保证整段历史落进预算。
        val pruned = ContextOverflowRecovery.pruneToolResultsToBudget(messages, budgetChars)
        val base = pruned?.messages ?: messages
        val local = ContextCompactor.compact(base, budgetChars)
        val summarizer = historySummarizer ?: return local
        if (!local.compacted) return local
        val plan = ContextCompactor.planHandoff(messages, budgetChars) ?: return local
        session.onContextSummaryStarted()
        val llmSummary = try {
            kotlinx.coroutines.withTimeoutOrNull(75_000L) {
                summarizer.summarize(config, model, plan.toSummarize, plan.previousSummary)
            }
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
        if (llmSummary.isNullOrBlank()) return local
        val merged = ContextCompactor.compactWithHandoff(messages, budgetChars, plan, llmSummary)
        return if (merged.afterChars <= budgetChars) merged else local
    }

    private fun prepareCall(call: ToolCallItem, advertised: ToolDef?): PreparedCall {
        val tool = advertised?.takeIf { registry.get(call.name) === it }
        val cleaned = removeTrailingCommas(stripWrappingFence(call.arguments))
        val parsed = runCatching { Json.parseToJsonElement(cleaned).jsonObject }
        val argsObj = parsed.getOrNull() ?: JsonObject(emptyMap())
        val error = parsed.exceptionOrNull()?.let {
            val expected = (tool?.parameters?.get("properties") as? JsonObject)?.keys?.joinToString("、")
            buildString {
                append("工具 ${call.name} 的参数不是合法的 JSON 对象：${call.arguments.take(160)}。")
                if (!expected.isNullOrBlank()) append("期望参数：$expected。")
                append("请修正参数后重新调用。")
            }
        }
        return PreparedCall(
            call = call,
            argsObj = argsObj,
            argsError = error ?: tool?.let { validateToolArguments(argsObj, it.parameters) },
            tool = tool,
        )
    }

    private suspend fun executeRegistered(p: PreparedCall): ToolRunOutcome {
        val tool = requireNotNull(p.tool)
        if (registry.get(p.call.name) !== tool) return ToolRunOutcome("工具已变更，本次未执行。", false)
        val executedOutput = runToolInterruptibly { registry.executeOutput(tool, p.argsObj) }
        return executedOutput.fold(
            onSuccess = { out: ToolOutput ->
                val text = truncateToolOutputWithStore(out.text, MAX_TOOL_RESULT, MAX_TOOL_RESULT_LINES)
                val receipt = out.receipt.copy(truncated = out.receipt.truncated || text != out.text)
                ToolRunOutcome(text, receipt.ok, out.imagesBase64, out.fileChanges, receipt, out.media)
            },
            onFailure = { cause ->
                ToolRunOutcome("工具执行失败：${cause.message ?: cause::class.simpleName ?: "未知错误"}", false, receipt = ToolReceipt(ToolStatus.FAILED))
            },
        )
    }

    private fun stripWrappingFence(raw: String): String {
        val t = raw.trim()
        if (!t.startsWith("```")) return t
        val firstLineEnd = t.indexOf('\n')
        val bodyStart = if (firstLineEnd >= 0) firstLineEnd + 1 else 3
        val bodyEnd = if (t.endsWith("```") && t.length - 3 > bodyStart) t.length - 3 else t.length
        return t.substring(bodyStart, bodyEnd).trim()
    }

    /** 修复模型常见的 JSON 尾逗号（只处理字符串外的逗号，不破坏字符串内容）。 */
    private fun removeTrailingCommas(raw: String): String {
        val sb = StringBuilder(raw.length)
        var inString = false
        var escaped = false
        for (i in raw.indices) {
            val c = raw[i]
            if (inString) {
                sb.append(c)
                if (escaped) escaped = false else if (c == '\\') escaped = true else if (c == '"') inString = false
                continue
            }
            if (c == '"') {
                inString = true
                sb.append(c)
                continue
            }
            if (c == ',') {
                var j = i + 1
                while (j < raw.length && raw[j].isWhitespace()) j++
                if (j < raw.length && (raw[j] == '}' || raw[j] == ']')) continue
            }
            sb.append(c)
        }
        return sb.toString()
    }

    private suspend fun emitToolResult(
        session: AgentSession,
        llmHistory: MutableList<ChatMessage>,
        p: PreparedCall,
        outcome: ToolRunOutcome,
        elapsedMs: Long,
    ) {
        val argsJson = p.argsObj.toString()
        record(
            TrajectoryKind.TOOL_RESULT, p.call.name,
            "${if (outcome.ok) "成功" else "失败"}：${outcome.text}", "", p.call.id,
        )
        val receipt = outcome.receipt.copy(readOnly = p.tool?.readOnly == true)
        val emitted = session.onToolResult(p.call, argsJson, outcome.text, receipt.ok, elapsedMs, outcome.fileChanges, receipt, outcome.media)
        llmHistory.add(
            emitted.copy(
                role = Role.TOOL,
                toolCallId = p.call.id,
                toolName = p.call.name,
                toolArgs = "",
                toolReceipt = receipt,
                content = outcome.text,
                imagesBase64 = outcome.images,
            )
        )
    }

    private suspend fun applyPlanTool(args: JsonObject, session: AgentSession): ToolRunOutcome {
        val rawSteps = args["steps"] as? JsonArray
            ?: return ToolRunOutcome("update_plan 缺少数组参数 steps", false)
        val steps = rawSteps.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val title = (obj["title"] as? JsonPrimitive)?.content?.trim().orEmpty()
            if (title.isEmpty()) return@mapNotNull null
            val statusRaw = (obj["status"] as? JsonPrimitive)?.content?.lowercase().orEmpty()
            val status = when (statusRaw) {
                "in_progress", "in-progress", "doing" -> PlanStepStatus.IN_PROGRESS
                "completed", "done" -> PlanStepStatus.COMPLETED
                else -> PlanStepStatus.PENDING
            }
            PlanStep(title = title.take(200), status = status)
        }.take(30)
        if (steps.isEmpty()) return ToolRunOutcome("计划为空或格式无效，未更新", false)
        session.onPlanUpdate(steps)
        val summary = steps.joinToString("；") { "${it.status.label}:${it.title}" }
        return ToolRunOutcome("计划已更新（共 ${steps.size} 步）：$summary", true)
    }

    companion object {
        const val MAX_STEPS = 40
        const val CONTEXT_BUDGET_CHARS = 120_000
        /** 展示平滑窗口（毫秒）：突发分片在该窗口内分多帧匀速揭示。 */
        const val PACING_WINDOW_MS = 120L
        private const val MAX_TOOL_RESULT = AGENT_TOOL_OUTPUT_MAX_CHARS
        private const val MAX_TOOL_RESULT_LINES = AGENT_TOOL_OUTPUT_MAX_LINES
        /** 上下文超限时的最大降级重试次数，避免无限重发。 */
        private const val MAX_OVERFLOW_RETRIES = 2

        fun buildSystemPrompt(
            config: GatewayConfig,
            tools: List<ToolDef>,
            skills: List<SkillInfo> = emptyList(),
            accessMode: AgentAccessMode = AgentAccessMode.ASK,
            maxSteps: Int = MAX_STEPS,
            referenceContext: String = "",
            modePrompt: String? = null,
        ): String = AgentPrompt.build(config, tools, skills, accessMode, maxSteps, referenceContext, modePrompt)
    }
}
