package com.abzmdbzb.chat.core.tools

import com.abzmdbzb.chat.model.FileChange
import kotlinx.serialization.json.JsonObject

/**
 * 平台相关文件能力：
 * - 审批弹窗中预览 write_file / replace_in_file 将产生的 diff；
 * - 撤销工具改动时把文件恢复为改动前内容。
 * 安卓端暂不支持，返回 null / 失败。
 */
expect fun previewFileChange(toolName: String, args: JsonObject, workspaceDir: String): FileChange?

expect fun restoreFileChange(change: FileChange, workspaceDir: String): Result<Unit>