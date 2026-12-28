package com.abzmdbzb.chat.core.agent

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement

/**
 * Agent 循环护栏：识别「没有产生任何有效进展」的重复调用。
 *
 * 设计参考 Codex / OpenHands 的 no-progress 检测：
 * - 模型连续用完全相同参数调用同一工具时，第一次重复不执行，直接把已有结果提示给模型；
 * - 同一调用在没有任何成功变更操作的情况下累计出现到阈值，直接中止本轮，避免空转和费用浪费；
 * - 任何成功的写文件 / 改文件 / 终端命令 / 浏览器交互等操作会清空计数，
 *   因此「改代码后再跑一次同样的测试命令」是允许的。
 */
class AgentLoopGuard(private val maxCallsWithoutProgress: Int = 3) {
    enum class Action { ALLOW, SKIP, STOP }

    data class Decision(val action: Action, val message: String = "")

    private var lastSignature: String = ""
    private val callCounts = mutableMapOf<String, Int>()
    private val failed = mutableMapOf<String, String>()

    fun onFailure(signature: String, evidence: String) {
        failed[signature] = evidence.take(320)
    }

    fun check(signature: String): Decision {
        val count = (callCounts[signature] ?: 0) + 1
        callCounts[signature] = count
        val sameAsLast = signature == lastSignature
        lastSignature = signature

        if (count >= maxCallsWithoutProgress) {
            return Decision(
                Action.STOP,
                "检测到重复调用同一工具且参数没有变化，已停止本轮以避免空转。请查看已有工具结果后再决定下一步。",
            )
        }
        failed[signature]?.let {
            return Decision(Action.SKIP, "重复调用已跳过，上次结果为 $it。请先检查失败原因或修改前置条件。")
        }
        if (sameAsLast) {
            return Decision(
                Action.SKIP,
                "重复调用已跳过：该工具使用相同参数已经执行过，结果见前面的工具消息。请直接使用已有结果继续，不要重复调用。",
            )
        }
        return Decision(Action.ALLOW)
    }

    /** 成功的变更类操作会改变环境，之前调用过的工具可能产生新结果，允许重新调用。 */
    fun onProgress(keepLast: Boolean = false) {
        if (!keepLast) lastSignature = ""
        callCounts.clear()
        failed.clear()
    }

    companion object {
        /** 归一化调用签名：对象键按字典序排序，避免模型调换参数顺序绕过检测。 */
        fun signature(name: String, args: JsonObject): String {
            fun canonical(value: JsonElement): JsonElement = when (value) {
                is JsonObject -> JsonObject(value.entries.sortedBy { it.key }.associate { it.key to canonical(it.value) })
                is JsonArray -> JsonArray(value.map(::canonical))
                else -> value
            }
            return "$name|${canonical(args)}"
        }
    }
}