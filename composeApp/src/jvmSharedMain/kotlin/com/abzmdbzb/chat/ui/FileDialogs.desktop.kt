package com.abzmdbzb.chat.ui

import java.io.File
import javax.swing.JFileChooser
import javax.swing.filechooser.FileNameExtensionFilter

actual val supportsFileDialogs: Boolean = true

actual fun saveTextFileDialog(suggestedName: String, content: String): SaveFileResult {
    return try {
        val chooser = JFileChooser()
        chooser.dialogTitle = "保存上游配置备份"
        chooser.fileFilter = FileNameExtensionFilter("JSON 文件 (*.json)", "json")
        chooser.selectedFile = File(suggestedName)
        if (chooser.showSaveDialog(null) != JFileChooser.APPROVE_OPTION) return SaveFileResult.Cancelled
        val picked = chooser.selectedFile ?: return SaveFileResult.Cancelled
        val target = if (picked.name.contains('.')) picked else File(picked.parentFile, picked.name + ".json")
        target.writeText(content, Charsets.UTF_8)
        SaveFileResult.Saved(target.absolutePath)
    } catch (e: Exception) {
        SaveFileResult.Failed(e.message ?: e::class.simpleName ?: "保存失败")
    }
}

actual fun openTextFileDialog(title: String): OpenFileResult {
    return try {
        val chooser = JFileChooser()
        chooser.dialogTitle = title
        chooser.fileFilter = FileNameExtensionFilter("JSON 文件 (*.json)", "json")
        if (chooser.showOpenDialog(null) != JFileChooser.APPROVE_OPTION) return OpenFileResult.Cancelled
        val picked = chooser.selectedFile ?: return OpenFileResult.Cancelled
        OpenFileResult.Loaded(picked.absolutePath, picked.readText(Charsets.UTF_8))
    } catch (e: Exception) {
        OpenFileResult.Failed(e.message ?: e::class.simpleName ?: "读取失败")
    }
}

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