package com.abzmdbzb.chat.core.agent

import com.abzmdbzb.chat.core.agent.AgentLoopGuard.Action
import com.abzmdbzb.chat.core.chat.ContextWindow
import com.abzmdbzb.chat.core.engine.ChatBackend
import com.abzmdbzb.chat.core.model.AgentAccessMode
import com.abzmdbzb.chat.core.model.GatewayConfig
import com.abzmdbzb.chat.core.protocol.ChatDelta
import com.abzmdbzb.chat.core.protocol.ToolSpec
import com.abzmdbzb.chat.core.skill.SkillInfo
import com.abzmdbzb.chat.core.store.nowMillis
import com.abzmdbzb.chat.core.tools.ToolDef
import com.abzmdbzb.chat.core.tools.ToolOutput
import com.abzmdbzb.chat.core.tools.ToolRegistry
import com.abzmdbzb.chat.core.tools.truncateToolOutput
import com.abzmdbzb.chat.model.ApprovalDecision
import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.FileChange
import com.abzmdbzb.chat.model.PlanStep
import com.abzmdbzb.chat.model.PlanStepStatus
import com.abzmdbzb.chat.model.Role
import com.abzmdbzb.chat.model.ToolCallItem
import com.abzmdbzb.chat.model.UsageInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

data class AgentRunResult(
    val success: Boolean,
    val content: String = "",
    val reasoning: String = "",
    val error: String? = null,
    val steps: Int = 0,
    val toolRuns: Int = 0,
    val compacted: Boolean = false,
)

/** Agent 运行时与界面/存储之间的回调：控制器负责把每一步助手消息与工具结果写入会话并刷新 UI。 */
interface AgentSession {
    suspend fun onAssistantStart(model: String): String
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
    ): ChatMessage

    /** 有副作用的工具执行前询问用户是否允许 */
    suspend fun requestApproval(tool: ToolDef, args: JsonObject): Boolean

    /** 审批并返回处理粒度（仅本次 / 本对话 / 始终允许 / 拒绝）；默认退化为布尔审批 */
    suspend fun requestApprovalDecision(tool: ToolDef, args: JsonObject): ApprovalDecision =
        if (requestApproval(tool, args)) ApprovalDecision.ALLOW_ONCE else ApprovalDecision.REJECT

    /** 模型通过 update_plan 工具更新执行计划 */
    suspend fun onPlanUpdate(steps: List<PlanStep>) {}

    /** 对话历史被自动压缩时通知界面 */
    suspend fun onContextCompacted(removedMessages: Int, beforeChars: Int, afterChars: Int) {}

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
) {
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
    ): AgentRunResult {
        val llmHistory = history.toMutableList()
        val specs = tools.map { ToolSpec(it.name, it.description, it.parameters) }
        val systemPrompt = buildSystemPrompt(config, tools, skills, accessMode, maxSteps, referenceContext)
        val toolSchemaChars = specs.sumOf { it.name.length + it.description.length + it.parameters.toString().length + 32 }
        val effectiveBudgetChars = if (contextBudgetChars > 0) {
            contextBudgetChars
        } else {
            ContextWindow.agentMessageBudgetChars(contextTokens, maxOutputTokens, systemPrompt.length, toolSchemaChars)
                ?: CONTEXT_BUDGET_CHARS
        }
        val loopGuard = AgentLoopGuard()
        var toolRuns = 0
        var lastContent = ""
        var lastReasoning = ""
        var anyCompacted = false
        var emptyFinalRetries = 0

        for (step in 1..maxSteps) {
            // 运行中引导：在下一步模型调用前把用户的补充/纠正指令追加到上下文，立即生效
            val guidance = session.takeGuidanceMessages()
            if (guidance.isNotEmpty()) llmHistory.addAll(guidance)
            // 发送前压缩历史，避免长任务撑爆上下文窗口（预算已扣除输出预留、系统提示词与工具定义占用）
            val compacted = ContextCompactor.compact(llmHistory, effectiveBudgetChars)
            if (compacted.compacted) {
                llmHistory.clear()
                llmHistory.addAll(compacted.messages)
                anyCompacted = true
                session.onContextCompacted(compacted.removedMessages, compacted.beforeChars, compacted.afterChars)
            }

            val assistantId = session.onAssistantStart(displayModel)
            val accContent = StringBuilder()
            val accReasoning = StringBuilder()
            var stepUsage: UsageInfo? = null
            val result = engine.chat(
                config = config,
                model = model,
                messages = llmHistory,
                systemPrompt = systemPrompt,
                tools = specs,
                maxOutputTokens = maxOutputTokens,
                onDelta = { d: ChatDelta ->
                    if (d.content.isNotEmpty()) accContent.append(d.content)
                    if (d.reasoning.isNotEmpty()) accReasoning.append(d.reasoning)
                    if (d.usage != null) stepUsage = d.usage
                    session.onAssistantDelta(assistantId, accContent.toString(), accReasoning.toString(), stepUsage)
                },
            )
            val usage = result.usage ?: stepUsage
            if (!result.success) {
                session.onAssistantDone(
                    assistantId, result.content, result.reasoning, emptyList(),
                    result.finishReason, usage, result.error ?: "请求失败",
                )
                return AgentRunResult(false, result.content, result.reasoning, result.error ?: "请求失败", step, toolRuns, anyCompacted)
            }

            lastContent = result.content
            lastReasoning = result.reasoning
            val calls = result.toolCalls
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
                if (lateGuidance.isNotEmpty() && step < maxSteps) {
                    llmHistory.addAll(lateGuidance)
                    emptyFinalRetries = 0
                    continue
                }
                // 个别思考模型偶尔只输出思考过程就结束回合；给一次明确提醒让它补上最终答复，避免界面出现空白回答。
                if (result.content.isBlank() && emptyFinalRetries < 1 && step < maxSteps) {
                    emptyFinalRetries++
                    llmHistory.add(ChatMessage(role = Role.USER, content = "请直接输出给用户的最终答复，不要只输出思考过程。"))
                    continue
                }
                return AgentRunResult(true, result.content, result.reasoning, null, step, toolRuns, anyCompacted)
            }

            val prepared = calls.map { prepareCall(it) }
            val guardDecisions = prepared.map { p ->
                val signature = if (p.argsError == null) {
                    AgentLoopGuard.signature(p.call.name, p.argsObj)
                } else {
                    "${p.call.name}|raw:${p.call.arguments.trim()}"
                }
                loopGuard.check(signature)
            }
            val stopDecision = guardDecisions.firstOrNull { it.action == Action.STOP }
            if (stopDecision != null) {
                val stopText = stopDecision.message.ifBlank { "检测到重复调用，已停止本轮。" }
                prepared.forEachIndexed { index, p ->
                    session.onToolStart(p.call, p.argsObj.toString())
                    val msg = guardDecisions[index].message.takeIf { guardDecisions[index].action == Action.STOP } ?: stopText
                    emitToolResult(session, llmHistory, p, ToolRunOutcome(msg, false), 0)
                }
                return AgentRunResult(false, lastContent, lastReasoning, stopText, step, toolRuns, anyCompacted)
            }

            // 同一轮多个只读工具（非 update_plan）并行执行；有重复跳过项时退回顺序处理，便于逐条给出提示
            val canRunParallel = prepared.size > 1 && guardDecisions.all { it.action == Action.ALLOW } && prepared.all {
                it.argsError == null && it.tool != null && it.tool.readOnly && it.call.name != "update_plan"
            }
            if (canRunParallel) {
                prepared.forEach { session.onToolStart(it.call, it.argsObj.toString()) }
                val started = nowMillis()
                val outputs = withContext(Dispatchers.Default) {
                    coroutineScope {
                        prepared.map { p ->
                            async { registry.executeOutput(p.call.name, p.argsObj) }
                        }.awaitAll()
                    }
                }
                val elapsedEach = ((nowMillis() - started) / prepared.size).coerceAtLeast(1)
                outputs.forEachIndexed { index, exec ->
                    val p = prepared[index]
                    val outcome = exec.fold(
                        onSuccess = { out -> ToolRunOutcome(truncateToolOutput(out.text, MAX_TOOL_RESULT), true, out.imagesBase64, out.fileChanges) },
                        onFailure = { e -> ToolRunOutcome("工具执行失败：${e.message ?: e::class.simpleName ?: "未知错误"}", false) },
                    )
                    toolRuns++
                    emitToolResult(session, llmHistory, p, outcome, elapsedEach)
                }
                continue
            }

            for ((index, p) in prepared.withIndex()) {
                val decision = guardDecisions[index]
                val argsJson = p.argsObj.toString()
                session.onToolStart(p.call, argsJson)
                val started = nowMillis()
                val outcome: ToolRunOutcome = if (decision.action == Action.SKIP) {
                    ToolRunOutcome(decision.message, false)
                } else when {
                    p.argsError != null -> ToolRunOutcome(p.argsError, false)
                    p.call.name == "update_plan" -> applyPlanTool(p.argsObj, session)
                    p.tool == null -> ToolRunOutcome(
                        "未知工具：${p.call.name}（可用工具：${registry.list().joinToString("、") { it.name }}）",
                        false,
                    )
                    accessMode == AgentAccessMode.READ_ONLY && !p.tool.readOnly -> ToolRunOutcome(
                        "当前为只读模式，工具 ${p.call.name} 不可用。请只使用只读工具完成任务，或提示用户切换 Agent 权限模式。",
                        false,
                    )
                    accessMode != AgentAccessMode.AUTO && p.tool.requiresApproval -> {
                        val approval = session.requestApprovalDecision(p.tool, p.argsObj)
                        if (approval == ApprovalDecision.REJECT) {
                            ToolRunOutcome("用户拒绝执行工具 ${p.call.name}，请换一种方式或先向用户说明。", false)
                        } else {
                            executeRegistered(p)
                        }
                    }
                    else -> executeRegistered(p)
                }
                if (decision.action == Action.ALLOW) {
                    toolRuns++
                    // 成功的写/改/终端/浏览器等变更操作改变了环境，允许之后重新执行相同命令（例如改完代码再跑测试）
                    if (outcome.ok && p.tool != null && !p.tool.readOnly && p.call.name != "update_plan") {
                        loopGuard.onProgress()
                    }
                }
                val elapsed = nowMillis() - started
                emitToolResult(session, llmHistory, p, outcome, elapsed)
            }
        }

        val err = "已达到最大工具调用轮数（$maxSteps 轮），已停止。"
        return AgentRunResult(false, lastContent, lastReasoning, err, maxSteps, toolRuns, anyCompacted)
    }

    private fun prepareCall(call: ToolCallItem): PreparedCall {
        val tool = registry.get(call.name)
        val cleaned = removeTrailingCommas(stripWrappingFence(call.arguments)).ifBlank { "{}" }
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
            argsError = error,
            tool = tool,
        )
    }

    private suspend fun executeRegistered(p: PreparedCall): ToolRunOutcome {
        val executedOutput = withContext(Dispatchers.Default) { registry.executeOutput(p.call.name, p.argsObj) }
        return executedOutput.fold(
            onSuccess = { out: ToolOutput ->
                ToolRunOutcome(truncateToolOutput(out.text, MAX_TOOL_RESULT), true, out.imagesBase64, out.fileChanges)
            },
            onFailure = { cause ->
                ToolRunOutcome("工具执行失败：${cause.message ?: cause::class.simpleName ?: "未知错误"}", false)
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
        val emitted = session.onToolResult(p.call, argsJson, outcome.text, outcome.ok, elapsedMs, outcome.fileChanges)
        llmHistory.add(
            emitted.copy(
                role = Role.TOOL,
                toolCallId = p.call.id,
                toolName = p.call.name,
                toolArgs = argsJson,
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
        private const val MAX_TOOL_RESULT = 16_000

        fun buildSystemPrompt(
            config: GatewayConfig,
            tools: List<ToolDef>,
            skills: List<SkillInfo> = emptyList(),
            accessMode: AgentAccessMode = AgentAccessMode.ASK,
            maxSteps: Int = MAX_STEPS,
            referenceContext: String = "",
        ): String = AgentPrompt.build(config, tools, skills, accessMode, maxSteps, referenceContext)
    }
}
