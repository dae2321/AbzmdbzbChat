package com.abzmdbzb.chat.core.engine

import com.abzmdbzb.chat.core.model.GatewayConfig
import com.abzmdbzb.chat.core.protocol.ChatDelta
import com.abzmdbzb.chat.core.protocol.ToolSpec
import com.abzmdbzb.chat.model.ChatMessage

/**
 * 对话后端抽象：服务端由内置 [GatewayEngine] 实现，客户端由远程网关 API 实现。
 * Agent 运行时只依赖该接口，因此客户端不再需要内置网关调度与密钥池。
 */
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