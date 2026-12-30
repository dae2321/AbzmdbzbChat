package com.abzmdbzb.chat.model

import com.abzmdbzb.chat.core.model.newId
import com.abzmdbzb.chat.core.store.nowMillis
import kotlinx.serialization.Serializable

@Serializable
data class Conversation(
    val id: String = newId("conv"),
    val title: String = "新对话",
    val messages: List<ChatMessage> = emptyList(),
    val createdAt: Long = nowMillis(),
    val updatedAt: Long = nowMillis(),
    val model: String = "",
    /** 所属工作区（分组）ID；旧数据为空时归入默认工作区 */
    val workspaceId: String = "",
    /** 是否已归档：归档会话不在普通列表中显示，可在「已归档」中恢复 */
    val archived: Boolean = false,
    /** 绑定的智能体 ID；为空时使用当前默认智能体 */
    val agentId: String = "",
    /** 会话锁定的模式 ID；为空表示普通对话，非空后不可修改或退出 */
    val modeId: String = "",
    /** 当前执行计划（由 update_plan 工具更新） */
    val plan: List<PlanStep> = emptyList(),
    /** 本对话内已允许免确认执行的工具名 */
    val approvedTools: List<String> = emptyList(),
    val runs: List<TaskRun> = emptyList(),
    val pirten: PirtenSession? = null,
    /** 会话目标（OpenChamber Session Goals）：设定后每轮按真实工具证据判定达成/阻塞/上限。 */
    val goal: String = "",
    val goalRounds: Int = 0,
    val goalMaxRounds: Int = 0,
)

@Serializable
data class PirtenSession(
    val directory: String,
    val threadId: String = "",
    val calls: Int = 0,
    val inputTokens: Int = 0,
    val handoff: String = "",
    /** 渠道：openai 分组（本机 Codex CLI）或 gemini 分组（Gemini 原生接口）。 */
    val channel: String = "openai",
    /** 该渠道所选模型 ID。 */
    val model: String = "gpt-6.3-astra",
    /** Codex 思考档位：auto / low / medium / high。 */
    val effort: String = "auto",
)

@Serializable
data class ConversationStoreData(
    val conversations: List<Conversation> = emptyList(),
    val activeId: String = "",
    val version: Int = 1,
)
