package com.abzmdbzb.chat.ui

sealed interface PickDirectoryResult {
    data object Unsupported : PickDirectoryResult
    data object Cancelled : PickDirectoryResult
    data class Picked(val path: String) : PickDirectoryResult
    data class Failed(val message: String) : PickDirectoryResult
}

/** 当前平台是否支持系统文件选择对话框（桌面端支持；Android 端通过剪贴板复制/粘贴 JSON）。 */
expect val supportsFileDialogs: Boolean

/** 弹出系统「选择文件夹」对话框，initialPath 为起始目录（为空时使用系统默认位置）。 */
expect fun pickDirectoryDialog(title: String, initialPath: String = ""): PickDirectoryResult