package com.abzmdbzb.chat.core.chat

import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.Role
import com.abzmdbzb.chat.model.ToolReceipt
import com.abzmdbzb.chat.model.ToolStatus
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** 上下文窗口裁剪：按最近消息条数截取，并保证从完整的用户轮次开始。 */
object ContextWindow {
    fun trim(messages: List<ChatMessage>, limit: Int): List<ChatMessage> {
        if (limit <= 0 || messages.size <= limit) return messages
        val start = messages.indexOfLast { it.role == Role.USER && !it.guidance }
        val first = (messages.size - limit..messages.lastIndex).firstOrNull {
            messages[it].role == Role.USER && !messages[it].guidance
        } ?: start
        return messages.drop(first.coerceAtLeast(0))
    }

    fun forModel(messages: List<ChatMessage>): List<ChatMessage> = buildList {
        var index = 0
        while (index < messages.size) {
            val m = messages[index++]
            if (m.role == Role.TOOL) continue
            if (m.role != Role.ASSISTANT || m.toolCalls.isEmpty()) {
                add(m)
                continue
            }
            val following = mutableListOf<ChatMessage>()
            while (index < messages.size && (messages[index].role == Role.TOOL || messages[index].guidance)) {
                following += messages[index++]
            }
            val calls = m.toolCalls
            val valid = calls.distinctBy { it.id }.size == calls.size && calls.all { call ->
                call.id.isNotBlank() && call.name.isNotBlank() &&
                    runCatching { Json.parseToJsonElement(call.arguments) is JsonObject }.getOrDefault(false)
            }
            if (valid) {
                add(m)
                for (call in calls) {
                    val result = following.lastOrNull {
                        it.role == Role.TOOL && it.toolCallId == call.id && (it.toolName.isBlank() || it.toolName == call.name)
                    }
                    val reverted = result?.fileChanges.orEmpty().filter { it.undone }.map { it.path }
                    val content = if (reverted.isEmpty()) result?.content.orEmpty()
                        else "已撤销 ${reverted.joinToString("、")}，原验证记录已失效。请核对当前文件，不要自动重做。"
                    add(result?.copy(toolArgs = "", content = content) ?: ChatMessage(
                        role = Role.TOOL, toolCallId = call.id, toolName = call.name, toolOk = false,
                        toolReceipt = ToolReceipt(ToolStatus.UNKNOWN), content = "上次调用没有完整回执，结果未知。请先核对，勿自动重做。",
                    ))
                }
            } else {
                val evidence = following.filter { it.role == Role.TOOL }.joinToString("\n") { "${it.toolName} ${it.content.take(400)}" }
                add(m.copy(toolCalls = emptyList(), content = "${m.content}\n旧工具记录参数不完整，请先核对状态。\n$evidence"))
            }
            addAll(following.filter { it.guidance })
        }
    }

    fun estimateTokens(messages: List<ChatMessage>): Int = MessageTokens.estimateTokens(messages)

    fun estimateTextTokens(chars: Int): Int = MessageTokens.estimateTextTokens(chars)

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
        return (inputTokens.toLong() * CHARS_PER_TOKEN).coerceIn(0L, 12_000_000L).toInt()
    }

    const val CHARS_PER_TOKEN = MessageTokens.CHARS_PER_TOKEN
    private const val SAFETY_TOKENS = 1_024

    /**
     * 按上下文 token 上限裁剪历史：maxTokens <= 0 表示不限制（直接使用模型最大上下文）；
     * 超出时从最早的完整用户轮次开始丢弃，至少保留最近一轮用户消息。
     */
    fun trimToTokenBudget(messages: List<ChatMessage>, maxTokens: Int): List<ChatMessage> {
        if (maxTokens <= 0 || messages.isEmpty()) return messages
        if (estimateTokens(messages) <= maxTokens) return messages
        val userStarts = messages.indices.filter { messages[it].role == Role.USER && !messages[it].guidance }
        if (userStarts.isEmpty()) return messages

        var startIndex = userStarts.last()
        var used = estimateTokens(messages.subList(startIndex, messages.size))
        for (i in userStarts.lastIndex - 1 downTo 0) {
            val candidateStart = userStarts[i]
            val candidateTokens = estimateTokens(messages.subList(candidateStart, startIndex))
            if (used + candidateTokens > maxTokens) break
            used += candidateTokens
            startIndex = candidateStart
        }
        return messages.subList(startIndex, messages.size)
    }
}