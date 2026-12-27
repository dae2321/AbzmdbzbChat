package com.abzmdbzb.chat.ui

import javax.swing.JFileChooser

actual val supportsFileDialogs: Boolean = true

actual fun pickDirectoryDialog(title: String): PickDirectoryResult {
    return try {
        val chooser = JFileChooser()
        chooser.dialogTitle = title
        chooser.fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
        chooser.isAcceptAllFileFilterUsed = false
        if (chooser.showOpenDialog(null) != JFileChooser.APPROVE_OPTION) return PickDirectoryResult.Cancelled
        val picked = chooser.selectedFile ?: return PickDirectoryResult.Cancelled
        if (!picked.isDirectory) return PickDirectoryResult.Failed("请选择一个文件夹")
        PickDirectoryResult.Picked(picked.absolutePath)
    } catch (e: Exception) {
        PickDirectoryResult.Failed(e.message ?: e::class.simpleName ?: "选择文件夹失败")
    }
}