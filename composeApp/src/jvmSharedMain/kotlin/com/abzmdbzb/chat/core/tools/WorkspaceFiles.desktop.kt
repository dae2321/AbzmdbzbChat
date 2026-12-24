package com.abzmdbzb.chat.core.tools

import com.abzmdbzb.chat.core.store.defaultWorkspaceDir
import com.abzmdbzb.chat.model.FileChange
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File

actual fun previewFileChange(toolName: String, args: JsonObject, workspaceDir: String): FileChange? {
    if (toolName != "write_file" && toolName != "replace_in_file") return null
    val base = File(workspaceDir.ifBlank { defaultWorkspaceDir() }).absoluteFile
    val rawPath = (args["path"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim().orEmpty()
    if (rawPath.isEmpty()) return null
    val file = DesktopTools.resolve(rawPath, base)
    val before = runCatching {
        if (file.isFile && file.length() <= 1_500_000L) file.readText(Charsets.UTF_8) else null
    }.getOrNull()
    val after = when (toolName) {
        "write_file" -> (args["content"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        "replace_in_file" -> {
            val oldText = (args["old_text"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
            val newText = (args["new_text"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
            val current = before ?: return null
            if (oldText.isEmpty() || !current.contains(oldText)) return null
            current.replace(oldText, newText)
        }
        else -> return null
    }
    val display = try {
        val rel = base.toPath().relativize(file.toPath()).toString()
        if (rel.startsWith("..")) file.absolutePath else rel.ifBlank { "." }
    } catch (_: Exception) {
        file.absolutePath
    }
    return FileDiff.create(display, file.absolutePath, before, after)
}

actual fun restoreFileChange(change: FileChange, workspaceDir: String): Result<Unit> = runCatching {
    val file = File(change.filePath.ifBlank { File(workspaceDir.ifBlank { defaultWorkspaceDir() }, change.path).absolutePath })
    val exists = file.exists()
    if (exists && file.isDirectory) throw IllegalStateException("目标是目录，无法撤销：${file.absolutePath}")
    val current = if (exists) file.readText(Charsets.UTF_8) else null
    val expectedAfter = change.after
    if (current != expectedAfter) {
        throw IllegalStateException("文件在改动后又被修改，未自动撤销：${change.path}")
    }
    val before = change.before
    if (before == null) {
        if (exists && !file.delete()) throw IllegalStateException("无法删除文件：${file.absolutePath}")
    } else {
        file.parentFile?.mkdirs()
        file.writeText(before, Charsets.UTF_8)
    }
}