package com.abzmdbzb.chat.ui

actual val supportsFileDialogs: Boolean = false

actual fun pickDirectoryDialog(title: String, initialPath: String): PickDirectoryResult = PickDirectoryResult.Unsupported