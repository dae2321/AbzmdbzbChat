package com.abzmdbzb.chat.core.chat

import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.Role

internal object MessageTokens {
    const val CHARS_PER_TOKEN = 3

    /** 粗略 token 估算：中英文混合按约 3 字符 / token 保守估算，附件按图片张数加上固定开销。 */
    fun estimateTokens(messages: List<ChatMessage>): Int = messages.sumOf { estimateOne(it) }

    private fun estimateOne(m: ChatMessage): Int {
        // 最终回答的思考过程不会回传给模型；只有带工具调用的助手消息会在 OpenAI 兼容协议里携带 reasoning_content。
        val sentReasoningChars = if (m.role == Role.ASSISTANT && m.toolCalls.isNotEmpty()) m.reasoning.length else 0
        val chars = m.content.length +
            m.attachmentContext.length +
            sentReasoningChars +
            m.toolName.length +
            m.toolCalls.sumOf { it.name.length + it.arguments.length + 40 } +
            m.attachments.sumOf { it.name.length + 40 }
        val imageCount = m.imagesBase64.size + m.attachments.count { it.kind == "image" }
        val textTokens = (chars + 2) / 3
        return (textTokens + imageCount * 800 + 8).coerceAtLeast(1)
    }

    /** 按字符数估算 token，供系统提示词和工具定义占用预算时使用。 */
    fun estimateTextTokens(chars: Int): Int = if (chars <= 0) 0 else (chars + 2) / CHARS_PER_TOKEN
}
