package com.abzmdbzb.chat.core.chat

import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.Role

/** 上下文窗口裁剪：按最近消息条数截取，并保证从完整的用户轮次开始。 */
object ContextWindow {
    fun trim(messages: List<ChatMessage>, limit: Int): List<ChatMessage> {
        if (limit <= 0 || messages.size <= limit) return messages
        val tail = messages.takeLast(limit)
        val firstUser = tail.indexOfFirst { it.role == Role.USER }
        return if (firstUser >= 0) tail.drop(firstUser) else tail
    }

    /** 粗略 token 估算：中英文混合按约 3 字符 / token 保守估算，附件按图片张数加上固定开销。 */
    fun estimateTokens(messages: List<ChatMessage>): Int = messages.sumOf { estimateOne(it) }

    private fun estimateOne(m: ChatMessage): Int {
        val chars = m.content.length +
            m.attachmentContext.length +
            m.reasoning.length +
            m.toolArgs.length +
            m.toolName.length +
            m.toolCalls.sumOf { it.name.length + it.arguments.length + 40 } +
            m.attachments.sumOf { it.name.length + 40 }
        val imageCount = m.imagesBase64.size + m.attachments.count { it.kind == "image" }
        val textTokens = (chars + 2) / 3
        return (textTokens + imageCount * 800 + 8).coerceAtLeast(1)
    }

    /**
     * 按上下文 token 上限裁剪历史：maxTokens <= 0 表示不限制（直接使用模型最大上下文）；
     * 超出时从最早的完整用户轮次开始丢弃，至少保留最近一轮用户消息。
     */
    fun trimToTokenBudget(messages: List<ChatMessage>, maxTokens: Int): List<ChatMessage> {
        if (maxTokens <= 0 || messages.isEmpty()) return messages
        if (estimateTokens(messages) <= maxTokens) return messages
        val userStarts = messages.indices.filter { messages[it].role == Role.USER }
        if (userStarts.isEmpty()) return listOf(messages.last())

        var startIndex = userStarts.last()
        var used = messages.subList(startIndex, messages.size).sumOf { estimateOne(it) }
        for (i in userStarts.lastIndex - 1 downTo 0) {
            val candidateStart = userStarts[i]
            val candidateTokens = messages.subList(candidateStart, startIndex).sumOf { estimateOne(it) }
            if (used + candidateTokens > maxTokens) break
            used += candidateTokens
            startIndex = candidateStart
        }
        return messages.subList(startIndex, messages.size)
    }
}