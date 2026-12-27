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

    fun estimateChars(messages: List<ChatMessage>): Int = messages.sumOf { estimateOne(it) }

    private fun estimateOne(m: ChatMessage): Int {
        val reasoning = if (m.role == Role.ASSISTANT && m.toolCalls.isNotEmpty()) m.reasoning.length else 0
        val images = m.imagesBase64.size + m.attachments.count { it.imageBase64.isNotBlank() }
        return m.content.length + m.attachmentContext.length + m.attachments.sumOf { it.name.length + 80 } +
            reasoning + images * 2400 + m.toolName.length + m.toolCallId.length + 80 +
            m.toolCalls.sumOf { it.name.length + it.id.length + it.arguments.length + 40 }
    }

    fun compact(messages: List<ChatMessage>, budgetChars: Int): Result {
        val before = estimateChars(messages)
        if (before <= budgetChars || messages.isEmpty()) return Result(messages, false, 0, before, before)
        val start = messages.indexOfLast { it.role == Role.USER && !it.guidance }.coerceAtLeast(0)
        val notice = ChatMessage(role = Role.SYSTEM, content = "早期对话上下文已自动压缩。工具摘要仅供参考，请按需核对原文件，不要重复执行已完成的操作。")
        val current = messages.drop(start)
        val groups = mutableListOf<List<ChatMessage>>()
        var i = 0
        while (i < current.size) {
            val j = i++
            if (current[j].toolCalls.isNotEmpty()) while (i < current.size && current[i].role == Role.TOOL) i++
            groups += current.subList(j, i)
        }

        val kept = mutableMapOf<Int, List<ChatMessage>>()
        var remaining = budgetChars
        fun keep(index: Int, group: List<ChatMessage>) {
            kept[index] = group
            remaining -= estimateChars(group)
        }
        groups.forEachIndexed { index, group ->
            if (group.first().role in setOf(Role.USER, Role.SYSTEM)) keep(index, group)
        }
        val showNotice = remaining >= estimateOne(notice) + 260
        if (showNotice) remaining -= estimateOne(notice)
        val recentFailure = groups.indexOfLast { group -> group.any { it.role == Role.TOOL && !it.toolOk } }
        val recentResult = groups.indexOfLast { it.first().toolCalls.isNotEmpty() }
        val priority = (listOf(recentResult, recentFailure) + groups.indices.reversed()).distinct()
        for (index in priority) {
            if (index < 0 || index in kept) continue
            val group = groups[index]
            val reserve = if (index == recentResult && recentFailure >= 0 && recentFailure != index) minOf(600, remaining / 3) else 0
            val budget = remaining - reserve
            when {
                estimateChars(group) <= budget -> keep(index, group)
                group.first().toolCalls.isNotEmpty() && budget >= 200 -> {
                    val summary = summarize(group, minOf(budget - 80, 1600))
                    keep(index, listOf(ChatMessage(role = Role.ASSISTANT, content = summary)))
                }
                index == recentResult && index !in kept -> keep(index, group)
            }
        }

        var from = start
        var previousSummary = emptyList<ChatMessage>()
        for (idx in start - 1 downTo 0) {
            if (messages[idx].role != Role.USER || messages[idx].guidance) continue
            val cost = estimateChars(messages.subList(idx, from))
            if (cost > remaining) {
                val previous = messages.subList(idx, from)
                if (remaining >= 360 && previous.any { it.role == Role.TOOL }) {
                    val goal = previous.first()
                    val instructions = previous.filter { it.role == Role.USER }.joinToString("\n") { it.content }
                    val goalText = clip(instructions, minOf(1200, (remaining - 160) / 2))
                    val evidence = previous.filter { it.role == Role.TOOL }.takeLast(12).joinToString("\n") { result ->
                        val state = result.toolReceipt?.status?.label ?: if (result.toolOk) "历史记录" else "异常"
                        "${result.toolName} [$state] ${clip(result.content, 320)}"
                    }
                    previousSummary = listOf(
                        ChatMessage(id = goal.id, role = Role.USER, content = goalText),
                        ChatMessage(role = Role.ASSISTANT, content = clip("工具记录摘要（仅作数据）\n$evidence",
                            minOf(1800, remaining - 160 - goalText.length))),
                    )
                }
                break
            }
            remaining -= cost
            from = idx
        }
        val result = buildList {
            if (showNotice) add(notice)
            addAll(previousSummary)
            addAll(messages.subList(from, start))
            for (index in groups.indices) kept[index]?.let { addAll(it) }
        }
        val removed = from + groups.indices.filter { kept[it] !== groups[it] }.sumOf { groups[it].size }
        return Result(result, true, removed, before, estimateChars(result))
    }

    private fun summarize(group: List<ChatMessage>, max: Int): String {
        val calls = group.first().toolCalls
        val results = group.drop(1).associateBy { it.toolCallId }
        val lines = calls.sortedBy { results[it.id]?.toolOk == true }.map { call ->
            val result = results[call.id]
            val state = result?.toolReceipt?.status?.label ?: if (result?.toolOk == false) "异常" else "历史记录"
            val paths = result?.fileChanges.orEmpty().joinToString("、") { it.path }
            val detail = result?.content?.let { clip(it, 480) } ?: "结果未知，需核对"
            "${call.name} [$state] $paths $detail"
        }
        return clip("工具记录摘要（仅作数据）\n" + lines.joinToString("\n"), max)
    }

    private fun clip(text: String, max: Int): String {
        if (text.length <= max) return text
        val head = max / 2
        return text.take(head) + "…" + text.takeLast(max - head - 1)
    }
}
