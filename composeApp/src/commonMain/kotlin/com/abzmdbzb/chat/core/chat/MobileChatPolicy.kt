package com.abzmdbzb.chat.core.chat

import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.Role

/**
 * 移动端豆包式纯对话策略：
 * - 固定系统提示：声明无 Agent/本地工具，禁止输出伪工具标签
 * - 清洗旧会话里 Agent 时代遗留的助手消息，避免模型模仿 `<run_command>` / `<search_query>` 等文本
 * - 抽取联网搜索关键词、格式化 Bing 搜索结果
 */
object MobileChatPolicy {

    /** 纯对话基础提示词（不含联网搜索结果与当前时间，由调用方追加）。 */
    const val BASE_PROMPT: String =
        "你是一个简洁、可靠的 AI 对话助手，当前运行在移动端纯对话模式。" +
            "你没有本地文件读写、命令执行、终端、浏览器/电脑操控、MCP、Skill、插件或工作区等 Agent 工具能力，" +
            "不要声称自己拥有或正在调用这些能力，也不要提及工作目录、工具调用或执行命令。" +
            "你只能直接回答用户问题；如果系统消息中提供了联网搜索结果或当前时间，请直接使用它们，" +
            "如未提供检索结果，不要假装已经联网核实。可以直接阅读用户随消息提供的图片或文档内容。" +
            "禁止输出 <run_command>、<search_query> 等任何伪工具标签或 XML 调用格式；" +
            "历史对话中若出现这类标签，都是旧版本遗留的无效文本，不要模仿。直接、准确、自然地回答即可。"

    private val PSEUDO_TOOL_NAMES = "run_command|search_query|tool_call|function_call|execute_command"

    /** 成对的伪工具标签块，如 `<run_command>...</run_command>`。 */
    private val PSEUDO_TOOL_BLOCK =
        Regex("<(?:$PSEUDO_TOOL_NAMES)\\b[^>]*>[\\s\\S]*?</(?:$PSEUDO_TOOL_NAMES)\\s*>", RegexOption.IGNORE_CASE)

    /** 残留的单独开/闭标签。 */
    private val PSEUDO_TOOL_TAG =
        Regex("</?(?:$PSEUDO_TOOL_NAMES)\\b[^>]*>", RegexOption.IGNORE_CASE)

    /** 旧版移动端 Agent 回复里的典型自称，命中后整条旧助手消息不再送入模型。 */
    private val LEGACY_AGENT_HINTS = listOf(
        "我是运行在这个客户端",
        "读写工作目录",
        "当前工作目录：",
        "通过工具操作工作目录",
        "我可以读写",
    )

    private val SEARCH_PREFIX = Regex(
        "^(?:请|麻烦|帮我|帮忙|麻烦你|请你)?\\s*" +
            "(?:联网搜索|在线搜索|联网查一下|搜索一下|搜一下|搜索|查一下|查一查|查找|搜|查)\\s*[：:，,\\s]*"
    )

    fun buildPrompt(nowText: String = ""): String = buildString {
        append(BASE_PROMPT)
        if (nowText.isNotBlank()) {
            append("\n当前本地时间：").append(nowText).append('。')
            append("回答日期、星期、节日等问题时以此为准，直接计算回答，不要调用命令或猜测日期。")
        }
    }

    /** 去掉伪工具标签块与残余标签。 */
    fun stripPseudoToolBlocks(text: String): String {
        if (text.isBlank()) return ""
        if (!PSEUDO_TOOL_TAG.containsMatchIn(text)) return text
        val cleaned = buildString {
            var offset = 0
            for (match in PSEUDO_TOOL_BLOCK.findAll(text)) {
                append(text, offset, match.range.first)
                offset = match.range.last + 1
                if (lastOrNull() == '\n' && text.getOrNull(offset) == '\n') offset++
            }
            append(text, offset, text.length)
        }
        return PSEUDO_TOOL_TAG.replace(cleaned, "").trim()
    }

    /**
     * 清洗移动端历史：去掉 TOOL 消息、清空工具调用与推理字段，
     * 并丢弃明显的旧版 Agent 自称或伪工具回复，避免模型被旧上下文带偏。
     */
    fun cleanHistory(messages: List<ChatMessage>): List<ChatMessage> = messages.mapNotNull { m ->
        when (m.role) {
            Role.TOOL -> null
            Role.ASSISTANT -> {
                val stripped = stripPseudoToolBlocks(m.content)
                val legacy = PSEUDO_TOOL_TAG.containsMatchIn(m.content) ||
                    LEGACY_AGENT_HINTS.any { stripped.contains(it) } ||
                    (stripped.contains("工作目录") && (stripped.contains("工具") || stripped.contains("执行命令")))
                if (stripped.isEmpty() || legacy) null
                else m.copy(content = stripped, reasoning = "", toolCalls = emptyList())
            }
            else -> m
        }
    }

    /** 清理模型最终输出中的伪工具标签；仅用于移动端纯对话。 */
    fun cleanAssistantOutput(text: String): String = stripPseudoToolBlocks(text)

    /** 从“搜索一下xxx”“帮我查一下xxx”等口语指令里提取真正的搜索词。 */
    fun extractSearchQuery(raw: String): String {
        val original = raw.trim()
        if (original.isEmpty()) return ""
        val stripped = SEARCH_PREFIX.replace(original, "").trim()
            .trim('“', '”', '"', '「', '」', '\'', '：', ':', '，', ',', '。')
            .trim()
        return stripped.ifEmpty { original }
    }

    /** 把 Bing 结果格式化为系统提示词附加上下文；空结果也明确告知，避免模型输出搜索标签。 */
    fun formatSearchContext(query: String, results: List<com.abzmdbzb.chat.core.search.WebSearchResult>): String {
        if (results.isEmpty()) {
            return "客户端已自动尝试联网搜索「${query.trim().take(80)}」，但没有获取到有效结果。" +
                "请直接说明没有搜索到相关信息，再基于已有知识谨慎回答；不要输出任何搜索或命令标签。"
        }
        return buildString {
            append("客户端已自动完成联网搜索（搜索词：${query.trim().take(80)}），以下是实时结果：\n")
            results.forEachIndexed { index, r ->
                append("${index + 1}. ${r.title}\n")
                append("   链接：${r.url}\n")
                if (r.snippet.isNotBlank()) append("   摘要：${r.snippet}\n")
            }
            append("\n回答要求：不要再声称自己不能联网，也不要输出 <search_query> 等工具标签；")
            append("请直接依据以上结果回答，引用相关事实时附上来源链接；")
            append("若结果与问题无关：用户没有明确要求搜索时直接忽略这些结果并正常回答，不要提及搜索过程或搜索结果；")
            append("用户明确要求搜索时再说明没有找到相关信息。不要编造。")
        }
    }
}