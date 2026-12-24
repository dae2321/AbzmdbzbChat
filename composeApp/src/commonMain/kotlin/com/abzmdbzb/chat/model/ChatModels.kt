package com.abzmdbzb.chat.model

import com.abzmdbzb.chat.core.model.newId
import com.abzmdbzb.chat.core.store.nowMillis
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

@Serializable
enum class Role {
    SYSTEM, USER, ASSISTANT, TOOL
}

/** 一次工具调用的完整信息（由模型返回，id 用于关联工具结果）。 */
@Serializable
data class ToolCallItem(
    val id: String = "",
    val name: String = "",
    val arguments: String = "{}",
)

@Serializable
data class UsageInfo(
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    val totalTokens: Int = 0,
)

/** 用户随消息附加的图片或文件（图片以 PNG base64 保存在对话中，供视觉模型与历史回看）。 */
@Serializable
data class ChatAttachment(
    val name: String,
    val mime: String = "",
    val size: Long = 0L,
    val path: String = "",
    /** image / text / file */
    val kind: String = "file",
    val imageBase64: String = "",
)

@Serializable
data class ChatMessage(
    val id: String = newId("msg"),
    val role: Role,
    val content: String = "",
    val reasoning: String = "",
    val model: String = "",
    val createdAt: Long = nowMillis(),
    val error: String? = null,
    val usage: UsageInfo? = null,
    /** 助手消息：本轮模型发起的工具调用列表 */
    val toolCalls: List<ToolCallItem> = emptyList(),
    /** 工具消息：关联的调用 id、工具名、参数 JSON 与执行是否成功 */
    val toolCallId: String = "",
    val toolName: String = "",
    val toolArgs: String = "",
    val toolOk: Boolean = true,
    /** 工具返回的内联图片（base64 PNG），仅在本次 Agent 运行的内存消息中保留，不写入对话历史 */
    @Transient
    val imagesBase64: List<String> = emptyList(),
    /** 工具执行产生的文件改动（diff 展示与撤销用） */
    val fileChanges: List<FileChange> = emptyList(),
    /** 工具执行耗时（毫秒） */
    val toolDurationMs: Long = 0L,
    /** 用户消息：粘贴/附加的图片与文件（用于界面展示和视觉模型输入） */
    val attachments: List<ChatAttachment> = emptyList(),
    /** 用户消息：附件合并生成的文本上下文（仅发送给模型，不在气泡里直接显示） */
    val attachmentContext: String = "",
    /** 用户消息：是否是在任务运行过程中注入的「引导」指令 */
    val guidance: Boolean = false,
)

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
    /** 当前执行计划（由 update_plan 工具更新） */
    val plan: List<PlanStep> = emptyList(),
    /** 本对话内已允许免确认执行的工具名 */
    val approvedTools: List<String> = emptyList(),
)

@Serializable
data class ConversationStoreData(
    val conversations: List<Conversation> = emptyList(),
    val activeId: String = "",
)
