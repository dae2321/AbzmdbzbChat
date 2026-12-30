package com.abzmdbzb.chat.core.agent

import com.abzmdbzb.chat.core.engine.ChatBackend
import com.abzmdbzb.chat.core.model.GatewayConfig
import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.Role
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/** 长上下文压缩时的交接摘要生成器：返回 null 表示不可用或失败，调用方回退本地规则压缩。 */
fun interface HistorySummarizer {
    suspend fun summarize(
        config: GatewayConfig,
        model: String,
        historyToSummarize: List<ChatMessage>,
        previousSummary: String,
    ): String?
}

/**
 * 参考 OpenCode compaction 模板实现的 LLM 上下文交接总结器。
 * 把早期多轮对话压缩成结构化 Markdown（目标/约束/决策/进度/下一步/关键文件/重要上下文），
 * 让后续模型不因原文被裁剪而丢失最初目标、范围约束与已做决策。
 */
class LlmHistorySummarizer(
    private val engine: ChatBackend,
    private val timeoutMs: Long = 60_000L,
    /** 可选轻量模型解析：让长上下文交接摘要由轻量模型完成，降低延迟与成本。 */
    private val resolveModel: ((String) -> Pair<ChatBackend, String>?)? = null,
) : HistorySummarizer {

    override suspend fun summarize(
        config: GatewayConfig,
        model: String,
        historyToSummarize: List<ChatMessage>,
        previousSummary: String,
    ): String? {
        if (historyToSummarize.isEmpty() && previousSummary.isBlank()) return null
        return withTimeoutOrNull(timeoutMs) {
            try {
                val input = renderInput(historyToSummarize, previousSummary)
                val cleanSettings = config.settings.copy(
                    systemPrompt = "",
                    maxTokens = 0,
                    modelParams = emptyMap(),
                )
                val target = resolveModel?.invoke(model)
                val result = (target?.first ?: engine).chat(
                    config = config.copy(settings = cleanSettings),
                    model = target?.second ?: model,
                    messages = listOf(ChatMessage(role = Role.USER, content = input)),
                    systemPrompt = SYSTEM_PROMPT,
                    temperature = 0.2f,
                    tools = emptyList(),
                    maxTokens = MAX_SUMMARY_OUTPUT_TOKENS,
                )
                val text = result.content.trim()
                val looksValid = result.success &&
                    result.toolCalls.isEmpty() &&
                    text.length in MIN_VALID_SUMMARY_CHARS..MAX_VALID_SUMMARY_CHARS &&
                    (text.contains("目标") || text.contains("Objective", ignoreCase = true))
                if (looksValid) text else null
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                null
            }
        }
    }

    private fun renderInput(messages: List<ChatMessage>, previousSummary: String): String {
        val body = StringBuilder()
        for (msg in messages) {
            when (msg.role) {
                Role.USER -> {
                    val tag = if (msg.guidance) "用户中途补充/引导" else "用户"
                    body.append("\n[").append(tag).append("]\n")
                        .append(clipHeadTail(msg.content + msg.attachmentContext, 6_000)).append("\n")
                }
                Role.ASSISTANT -> {
                    if (msg.content.isNotBlank()) {
                        body.append("\n[助手回复]\n").append(clipHeadTail(msg.content, 3_000)).append("\n")
                    }
                    for (call in msg.toolCalls) {
                        body.append("[调用工具] ").append(call.name)
                            .append(" 参数: ").append(clipHeadTail(call.arguments, 600)).append("\n")
                    }
                    if (msg.toolCalls.isEmpty() && msg.content.isBlank()) {
                        body.append("\n[助手]（空回复/仅工具过程）\n")
                    }
                }
                Role.TOOL -> {
                    body.append("[工具结果 ").append(msg.toolName)
                        .append(if (msg.toolOk) " 成功" else " 失败/异常").append("]\n")
                        .append(clipHeadTail(msg.content, 3_600)).append("\n")
                }
                Role.SYSTEM -> {
                    if (msg.content.startsWith(ContextCompactor.HANDOFF_NOTICE_PREFIX)) {
                        body.append("\n[前序交接摘要]\n").append(clipHeadTail(msg.content, 12_000)).append("\n")
                    } else {
                        body.append("\n[系统记录]\n").append(clipHeadTail(msg.content, 2_000)).append("\n")
                    }
                }
            }
        }
        val previousBlock = if (previousSummary.isNotBlank()) {
            "\n=== 上一份交接摘要（请合并其中尚未完成的目标、约束、决策与进度；已完成且无后续价值的细节可精简）===\n$previousSummary\n"
        } else ""
        val combined = previousBlock + "\n=== 待压缩的早期对话记录 ===\n" + body.toString()
        if (combined.length <= MAX_SUMMARY_INPUT_CHARS) return combined
        val head = MAX_SUMMARY_INPUT_CHARS / 3
        val tail = MAX_SUMMARY_INPUT_CHARS - head
        return combined.take(head) + "\n\n…（中间部分对话记录因总结输入上限省略）…\n\n" + combined.takeLast(tail)
    }

    private fun clipHeadTail(text: String, maxChars: Int): String {
        if (text.length <= maxChars) return text
        val head = (maxChars * 2) / 3
        val tail = maxChars - head
        return text.take(head) + "\n…（单条过长，省略中间部分）…\n" + text.takeLast(tail)
    }

    companion object {
        private const val MAX_SUMMARY_INPUT_CHARS = 300_000
        private const val MAX_SUMMARY_OUTPUT_TOKENS = 8_192
        private const val MIN_VALID_SUMMARY_CHARS = 60
        private const val MAX_VALID_SUMMARY_CHARS = 32_000

        internal val SYSTEM_PROMPT = """
你是上下文交接压缩器。你的任务是把给定的早期编程/工作对话记录压缩成一份交接文档，供同一个模型在丢掉原文后继续无缝完成任务。

规则：
- 只写记录里真实出现的事实、用户明确要求、工具验证结果与文件路径，绝不编造未发生的进度或验证结论。
- 完整保留用户明确提出的范围约束、禁止事项、格式偏好和纠正；这些约束优先级最高。
- 决策写清楚“决定了什么 + 为什么”，未验证的假设必须标注“未验证”。
- 关键文件最多列 15 个，按重要程度排序；不要罗列每一个读过的文件。
- 直接输出下面的 Markdown 模板（不适用的子项写“无”），不要输出模板标签本身，不要写寒暄或解释：

## 目标（Objective）
- [用户最终想完成什么，1-3 句]

## 约束与要求（Requirements）
- [用户明确要求的约束、范围边界、禁止事项与偏好，逐条列出；无则写“无”]

## 已做决策（Decisions）
- [已经确定的方案/选择及原因，或用户确认的假设]

## 工作进展（Work State）
### 已完成
- [已核实完成的事项及对应验证结果]
### 进行中
- [正在做但尚未完成的事项与当前进展]
### 阻塞与未验证
- [卡在哪里、缺什么信息、哪些结论尚未验证；无则写“无”]

## 下一步（Next Move）
1. [按顺序列出接下来应立即执行的具体动作]

## 关键文件（Relevant Files）
- `路径`: [这个文件的作用或已做的改动]

## 重要上下文（Important Context）
- [后续模型自己难以重新查到、但必须知道的事实：关键参数、报错原因、ID、配置值等]
""".trim()
    }
}
