package com.abzmdbzb.chat.core.tools

import com.abzmdbzb.chat.model.FileChange
import kotlinx.serialization.json.JsonObject

actual fun previewFileChange(toolName: String, args: JsonObject, workspaceDir: String): FileChange? = null

actual fun restoreFileChange(change: FileChange, workspaceDir: String): Result<Unit> =
    Result.failure(UnsupportedOperationException("当前平台暂不支持撤销文件改动"))