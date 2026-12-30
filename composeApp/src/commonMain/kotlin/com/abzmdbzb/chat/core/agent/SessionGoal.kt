package com.abzmdbzb.chat.core.agent

import com.abzmdbzb.chat.model.ChatMessage

/** 会话目标（参考 OpenChamber Session Goals）：设定后每轮检查真实工具证据，未达成则继续驱动。 */
data class SessionGoal(
    val description: String,
    val maxRounds: Int = 5,
) {
    val isActive: Boolean get() = description.isNotBlank() && maxRounds > 0
}

/** 目标判定结论：DONE / BLOCKED 结束本轮，CONTINUE 注入框架引导继续下一轮。 */
enum class GoalVerdict { DONE, BLOCKED, CONTINUE }

/** 目标评估器：由 AppController 注入基于轻量模型的真实证据判定，测试可用确定性实现替换。 */
fun interface GoalEvaluator {
    suspend fun evaluate(goal: SessionGoal, history: List<ChatMessage>): GoalVerdict
}
