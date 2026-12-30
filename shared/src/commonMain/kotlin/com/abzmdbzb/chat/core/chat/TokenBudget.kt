package com.abzmdbzb.chat.core.chat

/**
 * 上下文预算的统一计量口径。
 *
 * 借鉴 DeepSeek Harness `packages/llm/token-meter/src/estimate.ts`：
 * 计量必须是**单一可信源**，否则「界面显示的用量」「压缩用的预算」「网关校验的上下文」
 * 三处会各算各的，导致明明没超却被裁剪、或明明超了却放行。
 *
 * 本项目统一约定：
 * - 文本密度固定为 [CHARS_PER_TOKEN] 字符 ≈ 1 token（保守）；
 * - 每条消息有固定的角色/结构开销 [ROLE_OVERHEAD]；
 * - 图片按固定额度计入（真实费用由上游决定，这里只做预算占位）。
 */
object TokenBudget {

    /** 文本密度：多少字符约等于 1 token。 */
    const val CHARS_PER_TOKEN: Int = 3

    /** 每条消息的角色与结构开销（token）。 */
    const val ROLE_OVERHEAD: Int = 4

    /** 单张图片的预算占位（token）。 */
    const val IMAGE_TOKENS: Int = 800

    /** 工具定义的每项固定开销（token）。 */
    const val TOOL_OVERHEAD: Int = 32

    /** 按字符数估算 token。 */
    fun textTokens(chars: Int): Int {
        if (chars <= 0) return 0
        return (chars + CHARS_PER_TOKEN - 1) / CHARS_PER_TOKEN
    }

    /** 按 token 数反推可容纳的字符数。 */
    fun charsForTokens(tokens: Int): Int {
        if (tokens <= 0) return 0
        return tokens.toLong().coerceAtMost(Int.MAX_VALUE.toLong()).toInt() * CHARS_PER_TOKEN
    }

    /** 工具定义占用的 token（按定义序列化后的字符数估算）。 */
    fun toolTokens(definitions: List<String>): Int {
        if (definitions.isEmpty()) return 0
        val chars = definitions.sumOf { it.length + TOOL_OVERHEAD }
        return textTokens(chars)
    }
}
