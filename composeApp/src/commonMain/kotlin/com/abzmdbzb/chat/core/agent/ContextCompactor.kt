package com.abzmdbzb.chat.core.agent

import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.Role

/** 对话历史压缩：超过字符预算时裁剪早期工具输出并省略最早轮次，保留最近一轮完整上下文。 */
object ContextCompactor {
    data class Result(
        val messages: List<ChatMessage>,
        val compacted: Boolean,
        val removedMessages: Int,
        val beforeChars: Int,
        val afterChars: Int,
    )

    private const val SUMMARY_RESERVE = 160

    fun estimateChars(messages: List<ChatMessage>): Int = messages.sumOf { estimateOne(it) }

    private fun estimateOne(m: ChatMessage): Int {
        // 最终回答的思考过程只用于界面展示，不随请求回传；带工具调用的助手消息才携带 reasoning_content。
        val sentReasoningChars = if (m.role == Role.ASSISTANT && m.toolCalls.isNotEmpty()) m.reasoning.length else 0
        return m.content.length + m.attachmentContext.length + m.attachments.size * 80 +
            sentReasoningChars + m.toolArgs.length + m.toolName.length + 80 +
            m.toolCalls.sumOf { it.name.length + it.arguments.length + 40 }
    }

    fun compact(messages: List<ChatMessage>, budgetChars: Int): Result {
        val before = estimateChars(messages)
        if (before <= budgetChars || messages.isEmpty()) {
            return Result(messages, false, 0, before, before)
        }
        val budget = budgetChars.coerceAtLeast(1200)
        val lastUserIdx = messages.indexOfLast { it.role == Role.USER }.coerceAtLeast(0)
        val older = messages.subList(0, lastUserIdx)
        val current = messages.subList(lastUserIdx, messages.size)

        var clipped = false
        val groups: MutableList<MutableList<ChatMessage>> = mutableListOf()
        for (m in older) {
            if (m.role == Role.USER || groups.isEmpty()) groups.add(mutableListOf())
            val c = clipOld(m)
            if (c !== m) clipped = true
            groups.last().add(c)
        }

        var currentClipped = current
        var dropped = 0
        while (groups.isNotEmpty() && estimateChars(groups.flatten() + currentClipped) + SUMMARY_RESERVE > budget) {
            val dropGroup = groups.removeAt(0)
            dropped += dropGroup.size
        }
        // 只剩当前轮仍超预算时，分两级压缩当前轮里的工具结果、思考内容与长文本
        if (estimateChars(currentClipped) > budget - SUMMARY_RESERVE) {
            currentClipped = currentClipped.map { m ->
                val c = clipCurrent(m, toolMax = 3000, assistantMax = 4000, userMax = 8000, attachmentMax = 12000, reasoningMax = 1500)
                if (c !== m) clipped = true
                c
            }
        }
        if (estimateChars(currentClipped) + SUMMARY_RESERVE > budget) {
            currentClipped = currentClipped.map { m ->
                val c = clipCurrent(m, toolMax = 1200, assistantMax = 2000, userMax = 4000, attachmentMax = 4000, reasoningMax = 600)
                if (c !== m) clipped = true
                c
            }
        }
        val summaryText = buildString {
            append("早期对话上下文已自动压缩")
            if (dropped > 0) append("：省略了 $dropped 条更早消息")
            if (clipped) append("；部分思考内容、工具输出或长文本已截断")
            append("。如需引用被省略的细节，请先重新读取文件或重新执行查询，不要凭空补全。")
        }
        val result = ArrayList<ChatMessage>(currentClipped.size + groups.sumOf { it.size } + 1)
        if (dropped > 0 || clipped) {
            result.add(ChatMessage(role = Role.SYSTEM, content = summaryText))
        }
        groups.forEach { result.addAll(it) }
        result.addAll(currentClipped)
        val after = estimateChars(result)
        return Result(
            messages = result,
            compacted = true,
            removedMessages = dropped,
            beforeChars = before,
            afterChars = after,
        )
    }

    private fun clip(text: String, max: Int): String =
        if (text.length <= max) text else text.take(max) + "\n…（已压缩，原长 ${text.length} 字符）"

    private fun clipOld(m: ChatMessage): ChatMessage {
        val maxContent = when (m.role) {
            Role.TOOL -> 600
            Role.ASSISTANT -> 1200
            Role.USER -> 1000
            else -> 800
        }
        return m.copy(
            content = clip(m.content, maxContent),
            attachmentContext = clip(m.attachmentContext, 2000),
            attachments = m.attachments.map { if (it.imageBase64.isNotEmpty()) it.copy(imageBase64 = "") else it },
            reasoning = clip(m.reasoning, 500),
            toolArgs = clip(m.toolArgs, 300),
            toolCalls = m.toolCalls.map { it.copy(arguments = clip(it.arguments, 300)) },
            imagesBase64 = emptyList(),
        ).let { copy ->
            val unchanged = copy.content == m.content && copy.reasoning == m.reasoning &&
                copy.toolArgs == m.toolArgs && copy.toolCalls == m.toolCalls && m.imagesBase64.isEmpty() &&
                copy.attachmentContext == m.attachmentContext && copy.attachments == m.attachments
            if (unchanged) m else copy
        }
    }

    private fun clipCurrent(
        m: ChatMessage,
        toolMax: Int,
        assistantMax: Int,
        userMax: Int,
        attachmentMax: Int,
        reasoningMax: Int,
    ): ChatMessage = when {
        m.role == Role.TOOL && m.content.length > toolMax -> m.copy(content = clip(m.content, toolMax))
        m.role == Role.ASSISTANT && m.reasoning.length > reasoningMax -> m.copy(reasoning = clip(m.reasoning, reasoningMax))
        m.role == Role.ASSISTANT && m.content.length > assistantMax -> m.copy(content = clip(m.content, assistantMax))
        m.role == Role.USER && (m.content.length > userMax || m.attachmentContext.length > attachmentMax) ->
            m.copy(content = clip(m.content, userMax), attachmentContext = clip(m.attachmentContext, attachmentMax))
        else -> m
    }
}