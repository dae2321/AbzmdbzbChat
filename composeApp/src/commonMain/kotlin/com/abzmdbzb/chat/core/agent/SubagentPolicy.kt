package com.abzmdbzb.chat.core.agent

import com.abzmdbzb.chat.core.model.AgentAccessMode
import com.abzmdbzb.chat.core.model.AgentConfig
import com.abzmdbzb.chat.core.store.nowMillis
import com.abzmdbzb.chat.core.tools.ToolDef
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

enum class SubagentRunStatus { RUNNING, COMPLETED, FAILED, CANCELLED }

data class SubagentRunInfo(
    val id: String,
    val parentConversationId: String,
    val parentToolCallId: String = "",
    val typeId: String,
    val typeName: String,
    val task: String,
    val workspaceDir: String = "",
    val model: String,
    val accessMode: AgentAccessMode,
    val background: Boolean,
    /** 继承父会话锁定的模式 ID；空表示父会话是普通对话 */
    val modeId: String = "",
    val status: SubagentRunStatus = SubagentRunStatus.RUNNING,
    val progress: String = "正在启动",
    val toolCount: Int = 0,
    val result: String = "",
    val error: String? = null,
    val startedAt: Long = nowMillis(),
    val finishedAt: Long = 0L,
)

data class SubagentRunInput(
    val task: String,
    val typeInput: String = "general",
    val parentConversationId: String,
    val parentToolCallId: String = "",
    val workspaceDir: String,
    val parentModel: String,
    val parentAccessMode: AgentAccessMode,
    val parentJob: kotlinx.coroutines.Job? = null,
    /** 父会话锁定的模式 ID；子智能体必须继承，不能自行切换 */
    val parentModeId: String = "",
)

/** 子智能体类型、权限上限与防嵌套规则（纯函数，便于单测）。 */
object SubagentPolicy {
    val BUILTIN_TYPES: List<AgentConfig> = listOf(
        AgentConfig(
            id = "general",
            name = "general",
            description = "通用子智能体：继承父会话权限上限，可读写文件与执行命令，独立完成子任务",
            systemPrompt = "你是通用子智能体。独立完成委派给你的子任务，必要时读取文件、修改代码或执行命令，最终输出简明结论、关键文件路径与验证结果。",
        ),
        AgentConfig(
            id = "explore",
            name = "explore",
            description = "只读探索子智能体：搜索、阅读与梳理代码库，不修改文件",
            systemPrompt = "你是只读探索子智能体。只使用只读工具搜索、阅读和分析代码库，绝不修改文件或执行有副作用的命令。输出相关文件路径、行号与清晰结论。",
        ),
    )

    fun resolveType(typeInput: String, customAgents: List<AgentConfig>): AgentConfig? {
        val key = typeInput.trim().ifBlank { "general" }
        BUILTIN_TYPES.firstOrNull { it.id.equals(key, ignoreCase = true) || it.name.equals(key, ignoreCase = true) }
            ?.let { return it }
        return customAgents.firstOrNull { it.id == key || it.name.equals(key, ignoreCase = true) }
    }

    fun typeOptionsDescription(customAgents: List<AgentConfig>): String = buildString {
        append("general、explore")
        customAgents.forEach { custom ->
            if (custom.id !in setOf("general", "explore")) append("、").append(custom.id)
        }
    }

    fun accessRank(mode: AgentAccessMode): Int = when (mode) {
        AgentAccessMode.READ_ONLY -> 0
        AgentAccessMode.ASK -> 1
        AgentAccessMode.REVIEW -> 2
        AgentAccessMode.AUTO -> 3
    }

    fun minMode(a: AgentAccessMode, b: AgentAccessMode): AgentAccessMode =
        if (accessRank(a) <= accessRank(b)) a else b

    /** 子智能体权限上限：explore 强制只读，其余不超过父会话模式；同时受当前全局权限下调约束。 */
    fun effectiveAccessMode(typeId: String, parentMode: AgentAccessMode, currentGlobalMode: AgentAccessMode): AgentAccessMode {
        val base = if (typeId == "explore") AgentAccessMode.READ_ONLY else parentMode
        return minMode(base, currentGlobalMode)
    }

    /** 子工具列表：移除 subagent 防嵌套，只读模式下只保留只读工具。 */
    fun filterTools(typeId: String, accessMode: AgentAccessMode, allTools: List<ToolDef>): List<ToolDef> {
        val effective = effectiveAccessMode(typeId, accessMode, accessMode)
        return allTools.filter { it.name != "subagent" && (effective != AgentAccessMode.READ_ONLY || it.readOnly) }
    }

    fun buildSystemPrompt(agent: AgentConfig, workspaceDir: String): String = buildString {
        append(agent.systemPrompt.trim())
        if (isNotBlank()) append("\n\n")
        append("你是由父智能体派生的子智能体，不能调用 subagent 工具嵌套创建子智能体。")
        append("子任务上下文：").append(workspaceDir).append("。专注完成指定子任务，不要扩大范围；结果会直接回传给父智能体。")
    }
}

fun interface SubagentToolExecutor {
    fun execute(args: JsonObject): com.abzmdbzb.chat.core.tools.ToolOutput
}

fun subagentToolDef(executor: SubagentToolExecutor): ToolDef = ToolDef(
    name = "subagent",
    description = "派生一个独立上下文的子智能体处理子任务。内置类型：general（通用，继承当前权限上限）与 explore（只读代码探索），也支持自定义智能体 ID 或名称。run_in_background=true 时后台并行执行并立即返回任务 ID，完成后结果自动回传当前会话；默认前台等待并返回子智能体结论。子智能体权限不会超过当前会话，且不能嵌套创建子智能体。",
    parameters = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("task") {
                put("type", "string")
                put("description", "子任务的完整目标、已知上下文与期望产出（子智能体看不到父会话完整历史，描述需自包含）")
            }
            putJsonObject("agent_type") {
                put("type", "string")
                put("description", "子智能体类型：general、explore 或自定义智能体 ID/名称，默认 general")
            }
            putJsonObject("run_in_background") {
                put("type", "boolean")
                put("description", "是否后台并行运行，默认 false（前台等待结果）")
            }
        }
        putJsonArray("required") {
            add(JsonPrimitive("task"))
        }
    },
    requiresApproval = false,
    readOnly = true,
    richHandler = { args -> executor.execute(args) },
)
