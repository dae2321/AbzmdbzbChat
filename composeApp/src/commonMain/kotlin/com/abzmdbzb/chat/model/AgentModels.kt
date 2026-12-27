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
enum class TaskStage(val label: String) {
    PREPARING("准备中"), MODEL("等待模型"), APPROVAL("等待确认"), EXECUTING("执行中"),
    ANSWERED("已回复"), COMMAND_FAILED("命令失败"), UNVERIFIED("待验证"), CHECK_FAILED("验证失败"), CHECK_PASSED("验证命令通过"),
    INTERRUPTED("已中断"), CANCELLED("已停止"), FAILED("未完成"), REVIEW("需核对"),
    ;

    val active: Boolean get() = this in setOf(PREPARING, MODEL, APPROVAL, EXECUTING)
    val resumable: Boolean get() = this in setOf(INTERRUPTED, CANCELLED, FAILED, REVIEW, UNVERIFIED, CHECK_FAILED, COMMAND_FAILED)
}

@Serializable
data class TaskEvent(
    val at: Long,
    val stage: TaskStage,
    val stepId: String = "",
    val callId: String = "",
    val approval: String = "",
    val status: ToolStatus? = null,
    val messageId: String = "",
)

@Serializable
data class TaskRun(
    val id: String,
    val goalId: String,
    val workspaceId: String,
    val workspaceDir: String,
    val accessMode: String,
    val model: String,
    val agentId: String,
    val stage: TaskStage = TaskStage.PREPARING,
    val steps: Int = 0,
    val activeCallId: String = "",
    val preview: FileChange? = null,
    val events: List<TaskEvent> = emptyList(),
    val error: String? = null,
    val actualModel: String = "",
    val lastRollbackAt: Long = 0L,
    val plan: List<PlanStep> = emptyList(),
)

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
