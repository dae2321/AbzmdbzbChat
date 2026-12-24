package com.abzmdbzb.chat.core.tools

/**
 * 工具输出截断：保留开头和结尾，中间省略。
 *
 * 长构建日志 / 测试输出的错误通常在末尾，长文件内容开头包含结构信息；
 * 只保留开头会丢掉真正的失败原因，让模型误判或反复重试。
 */
fun truncateToolOutput(text: String, maxChars: Int = 16_000): String {
    if (maxChars <= 0 || text.length <= maxChars) return text
    val omitted = text.length - maxChars
    val marker = "\n\n…（中间省略 $omitted 字符，原长 ${text.length} 字符；如需完整内容，请用更精确的参数分段读取或缩小输出范围）…\n\n"
    val available = maxChars - marker.length
    if (available < 240) return text.take(maxChars)
    val head = (available * 2) / 3
    val tail = available - head
    return text.take(head) + marker + text.takeLast(tail)
}