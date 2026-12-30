package com.abzmdbzb.chat.model

/**
 * 一次模型请求提交时的上下文构成快照。
 * 分类占比来自本地实际组装的字符数（与 ContextCompactor 一致按 3 字符 ≈ 1 token 估算）；
 * 若上游返回了真实 promptTokens，则按分类占比缩放展示，并标明包含上游实际用量。
 */
data class ContextUsageSnapshot(
    val systemPromptTokens: Int = 0,
    val toolsTokens: Int = 0,
    val messagesTokens: Int = 0,
    val connectorsTokens: Int = 0,
    val skillsTokens: Int = 0,
    val limitTokens: Int = 0,
    val reportedPromptTokens: Int = 0,
    /** 最近一次请求命中上游缓存的输入 token 数（上游未返回该字段时为 0）。 */
    val cachedPromptTokens: Int = 0,
    val model: String = "",
) {
    val estimatedTotalTokens: Int
        get() = systemPromptTokens + toolsTokens + messagesTokens + connectorsTokens + skillsTokens

    val totalTokens: Int
        get() = if (reportedPromptTokens > 0) reportedPromptTokens else estimatedTotalTokens

    val ratio: Float
        get() = if (limitTokens > 0) (totalTokens.toFloat() / limitTokens.toFloat()).coerceIn(0f, 1f) else 0f

    val percentText: String
        get() = if (limitTokens <= 0) "—" else "%.1f%%".format(ratio * 100f).replace(".0%", "%").replace(",0%", "%")

    /** 缓存命中率：命中缓存的输入 token / 上游上报的输入 token；上游未返回缓存明细时为 null。 */
    val cacheHitRatio: Float?
        get() {
            val prompt = reportedPromptTokens.takeIf { it > 0 } ?: return null
            if (cachedPromptTokens <= 0) return null
            return (cachedPromptTokens.toFloat() / prompt.toFloat()).coerceIn(0f, 1f)
        }

    val cacheHitText: String
        get() = cacheHitRatio?.let { "%.1f%%".format(it * 100f) } ?: "—"

    fun withReported(promptTokens: Int): ContextUsageSnapshot {
        if (promptTokens <= 0) return this
        val estimate = estimatedTotalTokens
        if (estimate <= 0) return copy(reportedPromptTokens = promptTokens)
        val scale = promptTokens.toFloat() / estimate.toFloat()
        fun scale(v: Int) = (v * scale).toInt().coerceAtLeast(0)
        return copy(
            systemPromptTokens = scale(systemPromptTokens),
            toolsTokens = scale(toolsTokens),
            messagesTokens = scale(messagesTokens),
            connectorsTokens = scale(connectorsTokens),
            skillsTokens = scale(skillsTokens),
            reportedPromptTokens = promptTokens,
        )
    }

    fun categoryPercent(value: Int): Float =
        if (limitTokens > 0) (value.toFloat() / limitTokens.toFloat()).coerceIn(0f, 1f) * 100f else 0f

    companion object {
        /** 计量口径统一由 TokenBudget 提供，此处仅保留常量名以兼容既有调用。 */
        const val CHARS_PER_TOKEN = com.abzmdbzb.chat.core.chat.TokenBudget.CHARS_PER_TOKEN

        fun fromChars(
            systemPromptChars: Int = 0,
            toolsChars: Int = 0,
            messagesChars: Int = 0,
            connectorsChars: Int = 0,
            skillsChars: Int = 0,
            limitTokens: Int = 0,
            model: String = "",
        ): ContextUsageSnapshot = ContextUsageSnapshot(
            systemPromptTokens = com.abzmdbzb.chat.core.chat.TokenBudget.textTokens(systemPromptChars),
            toolsTokens = com.abzmdbzb.chat.core.chat.TokenBudget.textTokens(toolsChars),
            messagesTokens = com.abzmdbzb.chat.core.chat.TokenBudget.textTokens(messagesChars),
            connectorsTokens = com.abzmdbzb.chat.core.chat.TokenBudget.textTokens(connectorsChars),
            skillsTokens = com.abzmdbzb.chat.core.chat.TokenBudget.textTokens(skillsChars),
            limitTokens = limitTokens,
            model = model,
        )
    }
}
