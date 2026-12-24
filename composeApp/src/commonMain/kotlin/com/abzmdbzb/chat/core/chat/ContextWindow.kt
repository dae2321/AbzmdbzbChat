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
        // 最终回答的思考过程不会回传给模型；只有带工具调用的助手消息会在 OpenAI 兼容协议里携带 reasoning_content。
        val sentReasoningChars = if (m.role == Role.ASSISTANT && m.toolCalls.isNotEmpty()) m.reasoning.length else 0
        val chars = m.content.length +
            m.attachmentContext.length +
            sentReasoningChars +
            m.toolArgs.length +
            m.toolName.length +
            m.toolCalls.sumOf { it.name.length + it.arguments.length + 40 } +
            m.attachments.sumOf { it.name.length + 40 }
        val imageCount = m.imagesBase64.size + m.attachments.count { it.kind == "image" }
        val textTokens = (chars + 2) / 3
        return (textTokens + imageCount * 800 + 8).coerceAtLeast(1)
    }

    /** 按字符数估算 token，供系统提示词和工具定义占用预算时使用。 */
    fun estimateTextTokens(chars: Int): Int = if (chars <= 0) 0 else (chars + 2) / CHARS_PER_TOKEN

    /**
     * 首次裁剪历史时的输入 token 预算：从模型上下文里预留最大输出和基础开销。
     * 仅用于进入 Agent 前的粗裁剪；进入 Agent 后还会按真实提示词与工具定义再次精算。
     */
    fun initialInputTokenBudget(maxContextTokens: Int, maxOutputTokens: Int?): Int {
        if (maxContextTokens <= 0) return 0
        val outputReserve = maxOutputTokens?.takeIf { it > 0 }?.coerceAtMost(maxContextTokens / 2) ?: 0
        return (maxContextTokens - outputReserve - 2_048).coerceAtLeast(2_048)
    }

    /**
     * Agent 消息历史可用的字符预算：模型上下文 - 输出预留 - 系统提示词 - 工具定义 - 安全余量。
     * 之前只按「上下文 × 3」算消息预算，没扣系统提示词和几十个工具定义，长提示词下会撑爆窗口或被上游截断。
     * 返回 null 表示模型上下文未知，由调用方回退到默认预算。
     */
    fun agentMessageBudgetChars(
        contextTokens: Int,
        maxOutputTokens: Int?,
        systemPromptChars: Int,
        toolSpecChars: Int,
    ): Int? {
        if (contextTokens <= 0) return null
        val outputReserve = maxOutputTokens?.takeIf { it > 0 }?.coerceAtMost(contextTokens / 2) ?: 0
        val promptTokens = estimateTextTokens(systemPromptChars) + estimateTextTokens(toolSpecChars) + SAFETY_TOKENS
        val inputTokens = contextTokens - outputReserve - promptTokens
        if (inputTokens <= 0) return MIN_AGENT_MESSAGE_CHARS
        return (inputTokens.toLong() * CHARS_PER_TOKEN).coerceIn(MIN_AGENT_MESSAGE_CHARS.toLong(), 12_000_000L).toInt()
    }

    const val CHARS_PER_TOKEN = 3
    private const val SAFETY_TOKENS = 1_024
    private const val MIN_AGENT_MESSAGE_CHARS = 4_000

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