package com.abzmdbzb.chat.ui

actual val supportsFileDialogs: Boolean = false

actual fun saveTextFileDialog(suggestedName: String, content: String): SaveFileResult = SaveFileResult.Unsupported

actual fun openTextFileDialog(title: String): OpenFileResult = OpenFileResult.Unsupported

actual fun pickDirectoryDialog(title: String): PickDirectoryResult = PickDirectoryResult.Unsupported