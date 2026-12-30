package com.abzmdbzb.chat.core.chat

/**
 * 一次模型请求的上下文预算方案。
 *
 * 借鉴 DeepSeek Harness `packages/llm/token-meter`：预算不应由各处零散计算，
 * 而应有一个明确来源，算出「各部分占多少」和「消息还能占多少」，
 * 让压缩器、界面用量条和网关校验看到同一组数字。
 *
 * 扣减顺序（保守）：
 * 1. 模型上下文窗口；
 * 2. 预留输出（最大输出的一半，避免输出挤掉输入）；
 * 3. 系统提示词；
 * 4. 工具定义；
 * 5. 连接器 / 技能等附加上下文；
 * 6. 安全余量。
 */
data class ContextBudget(
    /** 模型上下文窗口（token）。 */
    val contextTokens: Int,
    /** 预留输出（token）。 */
    val outputReserveTokens: Int,
    /** 系统提示词占用（token）。 */
    val systemPromptTokens: Int,
    /** 工具定义占用（token）。 */
    val toolsTokens: Int,
    /** 连接器 / 技能占用（token）。 */
    val extraTokens: Int,
    /** 安全余量（token）。 */
    val safetyTokens: Int,
) {
    /** 消息历史可用的 token 预算。 */
    val messageTokens: Int
        get() = (contextTokens - outputReserveTokens - systemPromptTokens - toolsTokens -
            extraTokens - safetyTokens).coerceAtLeast(0)

    /** 消息历史可用的字符预算。 */
    val messageChars: Int
        get() = TokenBudget.charsForTokens(messageTokens)

    /** 已占用（系统提示 + 工具 + 附加）的 token。 */
    val fixedTokens: Int
        get() = systemPromptTokens + toolsTokens + extraTokens + safetyTokens

    /** 输入侧合计（不含消息历史）。 */
    val reservedTokens: Int
        get() = fixedTokens + outputReserveTokens

    /** 预算是否已无法容纳任何消息。 */
    val exhausted: Boolean
        get() = messageTokens <= 0

    companion object {
        /** 安全余量（token）：留给协议封装与估算误差。 */
        const val DEFAULT_SAFETY_TOKENS: Int = 1_024

        /** 输出预留占上下文窗口的最大比例。 */
        const val MAX_OUTPUT_SHARE: Int = 2

        /**
         * 按模型上下文与各部分字符数算出预算方案。
         *
         * @param contextTokens 模型上下文窗口（token）；<= 0 表示未知，返回 null。
         * @param maxOutputTokens 模型最大输出（token）；<= 0 时不预留。
         * @param systemPromptChars 系统提示词字符数。
         * @param toolSchemaChars 工具定义字符数。
         * @param extraChars 连接器 / 技能等附加上下文字符数。
         */
        fun plan(
            contextTokens: Int,
            maxOutputTokens: Int?,
            systemPromptChars: Int = 0,
            toolSchemaChars: Int = 0,
            extraChars: Int = 0,
            safetyTokens: Int = DEFAULT_SAFETY_TOKENS,
        ): ContextBudget? {
            if (contextTokens <= 0) return null
            val outputReserve = maxOutputTokens?.takeIf { it > 0 }
                ?.coerceAtMost(contextTokens / MAX_OUTPUT_SHARE) ?: 0
            return ContextBudget(
                contextTokens = contextTokens,
                outputReserveTokens = outputReserve,
                systemPromptTokens = TokenBudget.textTokens(systemPromptChars),
                toolsTokens = TokenBudget.textTokens(toolSchemaChars),
                extraTokens = TokenBudget.textTokens(extraChars),
                safetyTokens = safetyTokens,
            )
        }
    }
}
