package com.abzmdbzb.chat.core.protocol

import com.abzmdbzb.chat.core.model.ProtocolType
import com.abzmdbzb.chat.model.ToolCallItem
import com.abzmdbzb.chat.model.UsageInfo

internal class ChatStream(private val protocol: ProtocolType) {
    val state = StreamParseState()
    val content = StringBuilder()
    val reasoning = StringBuilder()
    private class Parts {
        var id = ""
        val name = StringBuilder()
        val arguments = StringBuilder()
    }
    private val calls = sortedMapOf<Int, Parts>()
    private var size = 0
    var finish: String? = null
        private set
    var usage: UsageInfo? = null
        private set
    val delivered: Boolean get() = content.isNotEmpty() || reasoning.isNotEmpty()

    suspend fun append(delta: ChatDelta, emit: suspend (ChatDelta) -> Unit) {
        if (finish != null && (delta.content.isNotEmpty() || delta.reasoning.isNotEmpty() ||
                delta.toolCalls.isNotEmpty() || delta.finishReason != null)) {
            throw ProtocolException("模型结束后又返回内容或工具调用")
        }
        size += delta.content.length + delta.reasoning.length + delta.toolCalls.sumOf { it.arguments.length + it.name.length + it.id.length }
        if (size > 8_000_000) throw ProtocolException("单次模型响应超出限制")
        content.append(delta.content)
        reasoning.append(delta.reasoning)
        delta.usage?.let { usage = it }
        delta.finishReason?.let { finish = it }
        for (part in delta.toolCalls) {
            if (part.index < 0 || part.index > 1024) throw ProtocolException("工具调用索引无效")
            val call = calls.getOrPut(part.index) { Parts() }
            if (part.id.isNotBlank()) {
                if (call.id.isNotEmpty() && part.id != call.id) throw ProtocolException("同一分片索引包含多个工具调用")
                call.id = part.id
            }
            call.name.append(part.name)
            call.arguments.append(part.arguments)
        }
        if (delta.content.isNotEmpty() || delta.reasoning.isNotEmpty()) {
            emit(ChatDelta(content = delta.content, reasoning = delta.reasoning))
        }
    }

    suspend fun complete(emit: suspend (ChatDelta) -> Unit): List<ToolCallItem> {
        val ended = when (protocol) {
            ProtocolType.OPENAI -> state.sawDone || finish != null
            ProtocolType.ANTHROPIC, ProtocolType.OLLAMA -> state.finished
            ProtocolType.GEMINI -> finish != null
        }
        if (!ended) throw ProtocolException("上游连接中断，未收到完整结束标记")
        if (!delivered && calls.isEmpty()) throw ProtocolException("上游返回空响应")
        if (finish == "length") throw ProtocolException("模型输出达到长度上限，回复未完成")
        if (finish != null && finish !in setOf("stop", "tool_calls")) {
            throw ProtocolException("模型未正常结束（$finish）")
        }
        val expectsToolEnd = protocol == ProtocolType.OPENAI || protocol == ProtocolType.ANTHROPIC
        if ((finish == "tool_calls" && calls.isEmpty()) || (expectsToolEnd && calls.isNotEmpty() && finish != "tool_calls")) {
            throw ProtocolException("工具调用缺少完整的结束信号")
        }
        val tools = calls.map { (_, parts) ->
            if (parts.id.isBlank() || parts.name.isBlank() || (parts.arguments.isBlank() && protocol == ProtocolType.OPENAI)) {
                throw ProtocolException("工具名称或参数不完整")
            }
            ToolCallItem(parts.id, parts.name.toString().trim(), parts.arguments.toString().ifBlank { "{}" })
        }
        if (tools.distinctBy { it.id }.size != tools.size) throw ProtocolException("工具调用 ID 重复")
        if (tools.isNotEmpty()) finish = "tool_calls"
        emit(ChatDelta(finishReason = finish, usage = usage, toolCalls = tools.mapIndexed { i, t ->
            ToolCallDelta(i, t.id, t.name, t.arguments)
        }))
        return tools
    }
}
