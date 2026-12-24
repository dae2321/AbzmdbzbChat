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
)

@Serializable
data class ConversationStoreData(
    val conversations: List<Conversation> = emptyList(),
    val activeId: String = "",
)