package com.abzmdbzb.chat.ui

sealed interface SaveFileResult {
    data object Unsupported : SaveFileResult
    data object Cancelled : SaveFileResult
    data class Saved(val path: String) : SaveFileResult
    data class Failed(val message: String) : SaveFileResult
}

sealed interface OpenFileResult {
    data object Unsupported : OpenFileResult
    data object Cancelled : OpenFileResult
    data class Loaded(val path: String, val text: String) : OpenFileResult
    data class Failed(val message: String) : OpenFileResult
}

sealed interface PickDirectoryResult {
    data object Unsupported : PickDirectoryResult
    data object Cancelled : PickDirectoryResult
    data class Picked(val path: String) : PickDirectoryResult
    data class Failed(val message: String) : PickDirectoryResult
}

/** 当前平台是否支持系统文件选择对话框（桌面端支持；Android 端通过剪贴板复制/粘贴 JSON）。 */
expect val supportsFileDialogs: Boolean

/** 弹出系统「另存为」对话框，将文本以 UTF-8 保存到用户选择的文件。 */
expect fun saveTextFileDialog(suggestedName: String, content: String): SaveFileResult

/** 弹出系统「打开文件」对话框，读取 UTF-8 文本。 */
expect fun openTextFileDialog(title: String): OpenFileResult

/** 弹出系统「选择文件夹」对话框，返回选中的目录绝对路径。 */
expect fun pickDirectoryDialog(title: String): PickDirectoryResult