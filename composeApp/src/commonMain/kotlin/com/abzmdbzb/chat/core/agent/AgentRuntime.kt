package com.abzmdbzb.chat.core.agent

import com.abzmdbzb.chat.core.engine.GatewayEngine
import com.abzmdbzb.chat.core.model.AgentAccessMode
import com.abzmdbzb.chat.core.model.GatewayConfig
import com.abzmdbzb.chat.core.protocol.ChatDelta
import com.abzmdbzb.chat.core.protocol.ToolSpec
import com.abzmdbzb.chat.core.skill.SkillCatalog
import com.abzmdbzb.chat.core.skill.SkillInfo
import com.abzmdbzb.chat.core.store.nowMillis
import com.abzmdbzb.chat.core.tools.AgentWorkspace
import com.abzmdbzb.chat.core.tools.ToolDef
import com.abzmdbzb.chat.core.tools.ToolRegistry
import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.Role
import com.abzmdbzb.chat.model.ToolCallItem
import com.abzmdbzb.chat.model.UsageInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

data class AgentRunResult(
    val success: Boolean,
    val content: String = "",
    val reasoning: String = "",
    val error: String? = null,
    val steps: Int = 0,
    val toolRuns: Int = 0,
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

    /** 工具执行完成：返回已持久化的工具消息，供下一轮发给模型 */
    suspend fun onToolResult(call: ToolCallItem, argsJson: String, result: String, ok: Boolean, durationMs: Long): ChatMessage

    /** 有副作用的工具执行前询问用户是否允许 */
    suspend fun requestApproval(tool: ToolDef, args: JsonObject): Boolean
}

/**
 * 桌面端 Agent 主循环：模型 ↔ 工具多步往返。
 * 1. 把可用工具声明发给模型（流式）；
 * 2. 若模型返回 tool_calls，则逐个校验参数、请求确认（有副作用的工具）、执行并把结果作为 tool 消息回传；
 * 3. 继续下一轮，直到模型给出最终回答或达到最大轮数。
 */
class AgentRuntime(
    private val engine: GatewayEngine,
    private val registry: ToolRegistry,
    private val maxSteps: Int = MAX_STEPS,
) {
    suspend fun run(
        config: GatewayConfig,
        model: String,
        history: List<ChatMessage>,
        tools: List<ToolDef>,
        session: AgentSession,
        skills: List<SkillInfo> = emptyList(),
        accessMode: AgentAccessMode = AgentAccessMode.ASK,
    ): AgentRunResult {
        val llmHistory = history.toMutableList()
        val specs = tools.map { ToolSpec(it.name, it.description, it.parameters) }
        val systemPrompt = buildSystemPrompt(config, tools, skills, accessMode)
        var toolRuns = 0
        var lastContent = ""
        var lastReasoning = ""

        for (step in 1..maxSteps) {
            val assistantId = session.onAssistantStart(model)
            val accContent = StringBuilder()
            val accReasoning = StringBuilder()
            var stepUsage: UsageInfo? = null
            val result = engine.chat(
                config = config,
                model = model,
                messages = llmHistory,
                systemPrompt = systemPrompt,
                tools = specs,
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
                return AgentRunResult(false, result.content, result.reasoning, result.error ?: "请求失败", step, toolRuns)
            }

            lastContent = result.content
            lastReasoning = result.reasoning
            val calls = result.toolCalls
            val assistantMsg = ChatMessage(
                id = assistantId,
                role = Role.ASSISTANT,
                content = result.content,
                reasoning = result.reasoning,
                model = model,
                usage = usage,
                toolCalls = calls,
            )
            session.onAssistantDone(
                assistantId, result.content, result.reasoning, calls,
                result.finishReason, usage, null,
            )
            llmHistory.add(assistantMsg)
            if (calls.isEmpty()) {
                return AgentRunResult(true, result.content, result.reasoning, null, step, toolRuns)
            }

            for (call in calls) {
                val started = nowMillis()
                val parsedArgs = runCatching {
                    Json.parseToJsonElement(call.arguments.ifBlank { "{}" }).jsonObject
                }
                val argsObj = parsedArgs.getOrNull() ?: JsonObject(emptyMap())
                val tool = registry.get(call.name)
                var resultImages: List<String> = emptyList()
                val (resultText, ok) = when {
                    parsedArgs.isFailure -> "工具参数不是有效的 JSON 对象：${call.arguments.take(200)}" to false
                    tool == null -> "未知工具：${call.name}（可用工具：${registry.list().joinToString("、") { it.name }}）" to false
                    accessMode == AgentAccessMode.READ_ONLY && !tool.readOnly ->
                        "当前为只读模式，工具 ${call.name} 不可用。请只使用只读工具完成任务，或提示用户切换 Agent 权限模式。" to false
                    accessMode != AgentAccessMode.AUTO && tool.requiresApproval && !session.requestApproval(tool, argsObj) ->
                        "用户拒绝执行工具 ${call.name}，请换一种方式或先向用户说明。" to false
                    else -> {
                        // 工具可能包含阻塞的文件/进程/网络操作（桌面工具、MCP 调用），放到后台线程避免阻塞界面
                        val executedOutput = withContext(Dispatchers.Default) { registry.executeOutput(call.name, argsObj) }
                        val output = executedOutput.getOrNull()
                        if (output != null) {
                            resultImages = output.imagesBase64
                            output.text.take(MAX_TOOL_RESULT) to true
                        } else {
                            val cause = executedOutput.exceptionOrNull()
                            "工具执行失败：${cause?.message ?: cause?.let { it::class.simpleName } ?: "未知错误"}" to false
                        }
                    }
                }
                toolRuns++
                val elapsed = nowMillis() - started
                val emitted = session.onToolResult(call, argsObj.toString(), resultText, ok, elapsed)
                llmHistory.add(
                    emitted.copy(
                        role = Role.TOOL,
                        toolCallId = call.id,
                        toolName = call.name,
                        toolArgs = argsObj.toString(),
                        content = resultText,
                        imagesBase64 = resultImages,
                    )
                )
            }
        }

        val err = "已达到最大工具调用轮数（$maxSteps 轮），已停止。"
        return AgentRunResult(false, lastContent, lastReasoning, err, maxSteps, toolRuns)
    }

    companion object {
        const val MAX_STEPS = 12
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
                        rule +
                        "每次工具返回后根据结果决定下一步，最多 $maxSteps 轮；完成后用简洁的中文给出最终结果。"
                )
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