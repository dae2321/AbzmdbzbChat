package com.abzmdbzb.chat.core.chat

import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.Role

/**
 * 消息 token 估算：口径统一由 [TokenBudget] 提供，避免各处各算一套。
 */
internal object MessageTokens {
    const val CHARS_PER_TOKEN = TokenBudget.CHARS_PER_TOKEN

    /** 粗略 token 估算：中英文混合按固定字符密度保守估算，附件按图片张数加上固定开销。 */
    fun estimateTokens(messages: List<ChatMessage>): Int = messages.sumOf { estimateOne(it) }

    private fun estimateOne(m: ChatMessage): Int {
        // 最终回答的思考过程不会回传给模型；只有带工具调用的助手消息会在 OpenAI 兼容协议里携带 reasoning_content。
        val sentReasoningChars = if (m.role == Role.ASSISTANT && m.toolCalls.isNotEmpty()) m.reasoning.length else 0
        val chars = m.content.length +
            m.attachmentContext.length +
            sentReasoningChars +
            m.toolName.length +
            m.toolCalls.sumOf { it.name.length + it.arguments.length + TokenBudget.TOOL_OVERHEAD } +
            m.attachments.sumOf { it.name.length + TokenBudget.TOOL_OVERHEAD }
        val imageCount = m.imagesBase64.size + m.attachments.count { it.kind == "image" }
        val textTokens = TokenBudget.textTokens(chars)
        return (textTokens + imageCount * TokenBudget.IMAGE_TOKENS + TokenBudget.ROLE_OVERHEAD).coerceAtLeast(1)
    }

    /** 按字符数估算 token，供系统提示词和工具定义占用预算时使用。 */
    fun estimateTextTokens(chars: Int): Int = TokenBudget.textTokens(chars)
}
