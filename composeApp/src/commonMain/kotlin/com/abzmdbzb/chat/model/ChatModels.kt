package com.abzmdbzb.chat.model

import com.abzmdbzb.chat.core.model.newId
import com.abzmdbzb.chat.core.store.nowMillis
import kotlinx.serialization.Serializable

@Serializable
enum class Role {
    SYSTEM, USER, ASSISTANT
}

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
)

@Serializable
data class Conversation(
    val id: String = newId("conv"),
    val title: String = "新对话",
    val messages: List<ChatMessage> = emptyList(),
    val createdAt: Long = nowMillis(),
    val updatedAt: Long = nowMillis(),
    val model: String = "",
)

@Serializable
data class ConversationStoreData(
    val conversations: List<Conversation> = emptyList(),
    val activeId: String = "",
)