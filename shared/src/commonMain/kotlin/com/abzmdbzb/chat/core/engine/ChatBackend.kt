package com.abzmdbzb.chat.core.engine

import com.abzmdbzb.chat.core.model.GatewayConfig
import com.abzmdbzb.chat.core.protocol.ChatDelta
import com.abzmdbzb.chat.core.protocol.ToolSpec
import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.ToolCallItem
import com.abzmdbzb.chat.model.UsageInfo

data class ChatResult(
    val success: Boolean,
    val content: String = "",
    val reasoning: String = "",
    val finishReason: String? = null,
    val usage: UsageInfo? = null,
    val error: String? = null,
    val model: String = "",
    val providerName: String = "",
    val keyLabel: String = "",
    val attempts: Int = 0,
    val resumes: Int = 0,
    val elapsedMs: Long = 0,
    /** 模型请求调用的工具（流式分片已按 index 累积拼装完成） */
    val toolCalls: List<ToolCallItem> = emptyList(),
    val requestId: String = "",
    val attemptId: String = "",
    val stopSequence: String? = null,
)

class ChatRequestContext(
    val requestId: String,
    val runId: String = "",
    val stepId: String = "",
    val preferredModel: String = "",
) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<ChatRequestContext>
}

interface ChatBackend {
    suspend fun chat(
        config: GatewayConfig,
        model: String,
        messages: List<ChatMessage>,
        systemPrompt: String = "",
        temperature: Float? = null,
        tools: List<ToolSpec> = emptyList(),
        maxTokens: Int? = null,
        /** 当前模型元数据声明的最大输出；未显式指定 maxTokens 时优先用它作为默认值 */
        maxOutputTokens: Int? = null,
        onDelta: suspend (ChatDelta) -> Unit = {},
    ): ChatResult
}