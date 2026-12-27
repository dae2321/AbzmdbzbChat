package com.abzmdbzb.chat.ui

actual val supportsFileDialogs: Boolean = false

actual fun pickDirectoryDialog(title: String): PickDirectoryResult = PickDirectoryResult.Unsupported