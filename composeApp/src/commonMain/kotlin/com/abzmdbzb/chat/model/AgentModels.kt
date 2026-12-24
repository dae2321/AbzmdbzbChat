package com.abzmdbzb.chat.model

import kotlinx.serialization.Serializable

/** 审批结果：拒绝 / 仅本次 / 本对话内允许该工具 / 始终允许该工具。 */
enum class ApprovalDecision {
    REJECT,
    ALLOW_ONCE,
    ALLOW_CONVERSATION,
    ALLOW_ALWAYS,
}

@Serializable
enum class PlanStepStatus(val label: String) {
    PENDING("待办"),
    IN_PROGRESS("进行中"),
    COMPLETED("已完成"),
}

/** Agent 执行计划中的一步，由 update_plan 工具维护并随会话持久化。 */
@Serializable
data class PlanStep(
    val title: String = "",
    val status: PlanStepStatus = PlanStepStatus.PENDING,
)

/** 一次文件写入/替换的改动记录：保留前后全文用于 diff 展示与一键撤销。 */
@Serializable
data class FileChange(
    val path: String = "",
    val filePath: String = "",
    /** 改动前内容；null 表示新建文件 */
    val before: String? = null,
    /** 改动后内容；null 表示删除文件 */
    val after: String? = null,
    val diff: String = "",
    val added: Int = 0,
    val removed: Int = 0,
    val undone: Boolean = false,
)