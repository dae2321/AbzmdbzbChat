package com.abzmdbzb.chat.model

import kotlinx.serialization.Serializable

@Serializable
enum class ToolStatus(val label: String) {
    SUCCESS("成功"), RETURNED("已返回"), FAILED("失败"), TIMED_OUT("超时"),
    CANCELLED("已取消"), REJECTED("未授权"), SKIPPED("未执行"), UNKNOWN("结果待核对"),
}

@Serializable
data class ToolReceipt(
    val status: ToolStatus,
    val exitCode: Int? = null,
    val truncated: Boolean = false,
    val readOnly: Boolean = false,
    val approval: String = "",
) {
    val ok: Boolean get() = status == ToolStatus.SUCCESS || status == ToolStatus.RETURNED
}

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
