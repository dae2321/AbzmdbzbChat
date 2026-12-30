package com.abzmdbzb.chat.core.chat

import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.Role

/**
 * 上下文溢出恢复：上游因「输入超过模型上下文」拒绝请求时的自动降级重试。
 *
 * 借鉴 DeepSeek Harness `packages/compaction/compaction-basic/src/region.ts`：
 * 上游报上下文超限后不直接失败，而是按「先缩工具结果 -> 再省略最旧消息」逐级降级重发，
 * 直到请求能装进窗口或没有可降级空间。
 */
object ContextOverflowRecovery {

    /** 一次降级的结果：可用于重试的消息 + 说明。 */
    data class Degradation(
        val messages: List<ChatMessage>,
        val note: String,
    )

    /** 裁剪后单个工具结果保留的字符上限。 */
    const val PRUNED_TOOL_CHARS: Int = 4_000

    private const val PRUNE_MARKER =
        "\n…（工具结果过长，已按上下文预算裁剪中间部分；完整内容请用 read_file 或重新执行读取）…\n"

    /** 判断错误是否属于上下文超限。 */
    fun isContextOverflow(error: String?): Boolean {
        val text = error?.lowercase() ?: return false
        if (text.isBlank()) return false
        val markers = listOf(
            "context_length_exceeded",
            "context length exceeded",
            "maximum context length",
            "context window",
            "input too long",
            "prompt is too long",
            "request too large for",
            "reduce the length of the messages",
            "too many tokens",
            "上下文超",
            "超过模型上下文",
            "超出上下文",
            "输入过长",
            "上下文过长",
            "超过上下文限制",
        )
        return markers.any { text.contains(it) }
    }

    /**
     * 第一级降级：裁剪历史工具结果的中段，保留头尾。
     *
     * 只裁剪已经完成、不再需要完整内容的工具结果；当前轮刚返回的结果不动，
     * 以免模型拿不到刚跑出来的输出。
     */
    fun pruneToolResults(messages: List<ChatMessage>): Degradation? {
        var changed = false
        val out = messages.map { msg ->
            if (msg.role != Role.TOOL || msg.content.length <= PRUNED_TOOL_CHARS) {
                msg
            } else {
                changed = true
                msg.copy(content = clipMiddle(msg.content, PRUNED_TOOL_CHARS))
            }
        }
        if (!changed) return null
        val count = messages.count { it.role == Role.TOOL && it.content.length > PRUNED_TOOL_CHARS }
        return Degradation(out, "已裁剪 $count 条过长工具结果")
    }

    /**
     * 第二级降级：省略最旧的消息，且不拆散 assistant 的 tool_calls 与其 TOOL 结果。
     *
     * 与 Harness `oldestToOmit` 一致：切割点必须落在工具调用配对平衡的位置，
     * 否则上游会因为「工具回执缺失」直接 400。
     */
    fun omitOldest(messages: List<ChatMessage>): Degradation? {
        val groups = groupToolPairs(messages)
        if (groups.size < 2) return null
        val dropped = groups.first()
        val rest = messages.drop(dropped.size)
        if (rest.isEmpty()) return null
        return Degradation(rest, "已省略最早的 ${dropped.size} 条历史消息")
    }

    /**
     * 把消息切成「工具调用与其结果不可分割」的组。
     *
     * 每组要么是普通消息，要么是 assistant(带 toolCalls) 加上紧随其后的全部 TOOL 结果。
     */
    fun groupToolPairs(messages: List<ChatMessage>): List<List<ChatMessage>> {
        val groups = mutableListOf<List<ChatMessage>>()
        var i = 0
        while (i < messages.size) {
            val j = i++
            if (messages[j].toolCalls.isNotEmpty()) {
                while (i < messages.size && messages[i].role == Role.TOOL) i++
            }
            groups += messages.subList(j, i)
        }
        return groups
    }

    /** 保留头尾、裁掉中间，裁剪结果不超过 [max]。 */
    fun clipMiddle(text: String, max: Int): String {
        if (text.length <= max) return text
        val available = max - PRUNE_MARKER.length
        if (available < 240) return text.take(max.coerceAtLeast(0))
        val head = (available * 2) / 3
        val tail = available - head
        return text.take(head) + PRUNE_MARKER + text.takeLast(tail)
    }

    /**
     * 按总字符预算裁剪历史工具结果（对应 Harness `ToolResultPruner`）。
     *
     * 与写入时的硬截断不同，这里是发送前按「本次请求还剩多少预算」二次裁剪：
     * 从最旧的工具结果开始削，削到总长度落进预算为止。
     */
    fun pruneToolResultsToBudget(
        messages: List<ChatMessage>,
        budgetChars: Int,
        perResultChars: Int = PRUNED_TOOL_CHARS,
    ): Degradation? {
        if (budgetChars <= 0) return null
        val toolIndexes = messages.indices.filter {
            messages[it].role == Role.TOOL && messages[it].content.length > perResultChars
        }
        if (toolIndexes.isEmpty()) return null
        val out = messages.toMutableList()
        var total = messages.sumOf { it.content.length }
        var pruned = 0
        for (index in toolIndexes) {
            if (total <= budgetChars) break
            val msg = out[index]
            val target = perResultChars.coerceAtMost((total - budgetChars).coerceAtLeast(1))
            if (target >= msg.content.length) continue
            val clipped = clipMiddle(msg.content, target)
            total -= msg.content.length - clipped.length
            out[index] = msg.copy(content = clipped)
            pruned++
        }
        if (pruned == 0) return null
        return Degradation(out, "已按预算裁剪 $pruned 条工具结果")
    }
}
