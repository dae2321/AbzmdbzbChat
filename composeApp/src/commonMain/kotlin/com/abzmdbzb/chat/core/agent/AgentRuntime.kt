package com.abzmdbzb.chat.core.agent

import com.abzmdbzb.chat.core.engine.ChatBackend
import com.abzmdbzb.chat.core.model.AgentAccessMode
import com.abzmdbzb.chat.core.model.GatewayConfig
import com.abzmdbzb.chat.core.protocol.ChatDelta
import com.abzmdbzb.chat.core.protocol.ToolSpec
import com.abzmdbzb.chat.core.skill.SkillCatalog
import com.abzmdbzb.chat.core.skill.SkillInfo
import com.abzmdbzb.chat.core.store.nowMillis
import com.abzmdbzb.chat.core.tools.AgentWorkspace
import com.abzmdbzb.chat.core.tools.ToolDef
import com.abzmdbzb.chat.core.tools.ToolOutput
import com.abzmdbzb.chat.core.tools.ToolRegistry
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
    private val contextBudgetChars: Int = CONTEXT_BUDGET_CHARS,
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
    ): AgentRunResult {
        val llmHistory = history.toMutableList()
        val specs = tools.map { ToolSpec(it.name, it.description, it.parameters) }
        val systemPrompt = buildSystemPrompt(config, tools, skills, accessMode, maxSteps)
        var toolRuns = 0
        var lastContent = ""
        var lastReasoning = ""
        var anyCompacted = false

        for (step in 1..maxSteps) {
            // 发送前压缩历史，避免长任务撑爆上下文窗口
            val compacted = ContextCompactor.compact(llmHistory, contextBudgetChars)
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
                return AgentRunResult(true, result.content, result.reasoning, null, step, toolRuns, anyCompacted)
            }

            val prepared = calls.map { prepareCall(it) }

            // 同一轮多个只读工具（非 update_plan）并行执行
            val canRunParallel = prepared.size > 1 && prepared.all {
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
                        onSuccess = { out -> ToolRunOutcome(out.text.take(MAX_TOOL_RESULT), true, out.imagesBase64, out.fileChanges) },
                        onFailure = { e -> ToolRunOutcome("工具执行失败：${e.message ?: e::class.simpleName ?: "未知错误"}", false) },
                    )
                    toolRuns++
                    emitToolResult(session, llmHistory, p, outcome, elapsedEach)
                }
                continue
            }

            for (p in prepared) {
                val argsJson = p.argsObj.toString()
                session.onToolStart(p.call, argsJson)
                val started = nowMillis()
                val outcome: ToolRunOutcome = when {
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
                        val decision = session.requestApprovalDecision(p.tool, p.argsObj)
                        if (decision == ApprovalDecision.REJECT) {
                            ToolRunOutcome("用户拒绝执行工具 ${p.call.name}，请换一种方式或先向用户说明。", false)
                        } else {
                            executeRegistered(p)
                        }
                    }
                    else -> executeRegistered(p)
                }
                toolRuns++
                val elapsed = nowMillis() - started
                emitToolResult(session, llmHistory, p, outcome, elapsed)
            }
        }

        val err = "已达到最大工具调用轮数（$maxSteps 轮），已停止。"
        return AgentRunResult(false, lastContent, lastReasoning, err, maxSteps, toolRuns, anyCompacted)
    }

    private fun prepareCall(call: ToolCallItem): PreparedCall {
        val parsed = runCatching {
            Json.parseToJsonElement(call.arguments.ifBlank { "{}" }).jsonObject
        }
        val argsObj = parsed.getOrNull() ?: JsonObject(emptyMap())
        return PreparedCall(
            call = call,
            argsObj = argsObj,
            argsError = if (parsed.isFailure) "工具参数不是有效的 JSON 对象：${call.arguments.take(200)}" else null,
            tool = registry.get(call.name),
        )
    }

    private suspend fun executeRegistered(p: PreparedCall): ToolRunOutcome {
        val executedOutput = withContext(Dispatchers.Default) { registry.executeOutput(p.call.name, p.argsObj) }
        return executedOutput.fold(
            onSuccess = { out: ToolOutput ->
                ToolRunOutcome(out.text.take(MAX_TOOL_RESULT), true, out.imagesBase64, out.fileChanges)
            },
            onFailure = { cause ->
                ToolRunOutcome("工具执行失败：${cause.message ?: cause::class.simpleName ?: "未知错误"}", false)
            },
        )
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
        const val MAX_STEPS = 20
        const val CONTEXT_BUDGET_CHARS = 120_000
        private const val MAX_TOOL_RESULT = 16_000

        fun buildSystemPrompt(
            config: GatewayConfig,
            tools: List<ToolDef>,
            skills: List<SkillInfo> = emptyList(),
            accessMode: AgentAccessMode = AgentAccessMode.ASK,
            maxSteps: Int = MAX_STEPS,
        ): String {
            val base = config.settings.systemPrompt.trim()
            val workspace = AgentWorkspace.root.ifBlank { config.settings.workspaceDir.trim() }
            val instructions = InstructionsLoader.load(workspace, includeGlobal = true)
            if (tools.isEmpty() && skills.isEmpty() && instructions.isEmpty) return base
            val toolNames = tools.map { it.name }.toSet()
            val agent = buildString {
                append("你是具备工具调用能力的 AI Agent，可以自主使用工具多步完成任务。\n")
                if (workspace.isNotBlank()) append("当前工作目录：$workspace（文件工具的相对路径基于此目录）。\n")
                if (tools.isNotEmpty()) {
                    append("可用工具：")
                    append(tools.joinToString("、") { it.name })
                    append("。\n")
                }
                append("当前权限模式：${accessMode.label}——${accessMode.description}。\n")
                val rule = when (accessMode) {
                    AgentAccessMode.READ_ONLY ->
                        "需要读取文件、浏览网页、截屏或计算时直接调用只读工具，不要尝试写文件、执行命令、操控鼠标键盘或提交表单；"
                    AgentAccessMode.AUTO ->
                        "工具会直接执行，不再弹窗确认，请只做用户明确要求且有把握的操作，避免破坏性命令；"
                    AgentAccessMode.ASK ->
                        "写文件、改文件、执行命令、操控电脑（鼠标 / 键盘 / 窗口 / 打开应用）或操作网页（点击 / 输入）前会弹窗请求用户确认，被拒绝时不要重复尝试；"
                }
                append(
                    "使用规则：需要读取文件、执行命令、查网页、操控电脑或浏览器、计算时直接调用工具，不要凭空猜测文件内容或命令输出；" +
                        "操控桌面或浏览器前先用截图 / 快照确认当前界面，操作后再次截图 / 快照确认结果；" +
                        "修改文件前先读取相关段落，修改时优先用精确替换而不是整文件覆盖；" +
                        rule +
                        "每次工具返回后根据结果决定下一步，最多 $maxSteps 轮；" +
                        "最终回答要简洁说明做了什么、改了哪些文件、运行了哪些验证以及结果，不要只给笼统结论。"
                )
                if ("update_plan" in toolNames) {
                    append(
                        "\n计划规则：预计需要 3 步以上、改多个文件或运行命令的复杂任务，先调用 update_plan 列出 3-6 个可验证的步骤；" +
                            "推进时把当前步骤标为 in_progress，完成后标为 completed，同一时间只保留一个 in_progress；简单问答不要调用。"
                    )
                }
                if ("terminal_run" in toolNames) {
                    append(
                        "\n终端规则：需要连续执行多条命令、跑构建/测试或依赖 cd 与已启动服务等会话状态时优先用 terminal_run（保留终端状态）；" +
                            "一次性简单命令可用 run_command。修改代码后应尽量运行相关构建或测试验证，失败时根据输出定位并重试。"
                    )
                }
                val skillIndex = SkillCatalog.indexPrompt(skills)
                if (skillIndex.isNotBlank()) {
                    append("\n\n").append(skillIndex)
                }
                if (!instructions.isEmpty) {
                    append("\n\n项目指令（来自 AGENTS.md / CLAUDE.md，必须遵守）：\n")
                    append(instructions.text)
                }
            }
            return if (base.isEmpty()) agent else "$base\n\n$agent"
        }
    }
}