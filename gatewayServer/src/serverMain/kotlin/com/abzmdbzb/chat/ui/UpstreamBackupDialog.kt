@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.abzmdbzb.chat.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.abzmdbzb.chat.core.model.UpstreamBackupCodec
import com.abzmdbzb.chat.core.model.UpstreamImportMode
import com.abzmdbzb.chat.core.store.nowMillis
import java.io.File
import javax.swing.JFileChooser
import javax.swing.filechooser.FileNameExtensionFilter

@Composable
fun UpstreamBackupDialog(controller: UpstreamConfigHost, onDismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val json = remember { controller.exportUpstreamBackup() }
    val providers = controller.config.providers
    val keyCount = providers.sumOf { p -> p.keys.count { it.apiKey.isNotBlank() } }
    var message by remember { mutableStateOf<String?>(null) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = colors.surface,
            tonalElevation = 6.dp,
            modifier = Modifier.fillMaxWidth().fillMaxHeight(0.88f),
        ) {
            Column(Modifier.padding(18.dp)) {
                Text("备份上游配置", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = colors.onSurface)
                Spacer(Modifier.height(4.dp))
                Text(
                    "共 ${providers.size} 个上游渠道 · $keyCount 个密钥。备份包含明文 API Key，请妥善保管。",
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    color = colors.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                Box(
                    Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(14.dp))
                        .background(colors.surfaceContainerHigh.copy(alpha = 0.7f))
                        .border(1.dp, colors.outline.copy(alpha = 0.7f), RoundedCornerShape(14.dp))
                        .verticalScroll(rememberScrollState())
                        .padding(12.dp),
                ) {
                    SelectionContainer {
                        Text(
                            json,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.5.sp,
                            lineHeight = 14.sp,
                            color = colors.onSurface,
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!java.awt.GraphicsEnvironment.isHeadless()) {
                        Button(
                            onClick = {
                                when (val r = saveTextFileDialog("abzmdbzb-upstream-backup-${nowMillis()}.json", json)) {
                                    is SaveFileResult.Saved -> message = "已保存到 ${r.path}"
                                    is SaveFileResult.Failed -> message = "保存失败：${r.message}"
                                    SaveFileResult.Cancelled, SaveFileResult.Unsupported -> Unit
                                }
                            },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(50),
                        ) { Text("保存为文件") }
                    }
                    Button(
                        onClick = {
                            copyText(json)
                            message = "已复制 JSON 到剪贴板（含明文 API Key，请妥善保管）"
                        },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(50),
                    ) { Text("复制 JSON") }
                }
                if (message != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(message!!, fontSize = 11.sp, lineHeight = 15.sp, color = colors.primary)
                }
                TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) { Text("关闭") }
            }
        }
    }
}

@Composable
fun UpstreamImportDialog(controller: UpstreamConfigHost, onDismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    var text by remember { mutableStateOf("") }
    var mode by remember { mutableStateOf(UpstreamImportMode.MERGE) }
    var confirmReplace by remember { mutableStateOf(false) }
    var actionError by remember { mutableStateOf<String?>(null) }

    val parsed = remember(text) { if (text.isBlank()) null else UpstreamBackupCodec.decode(text) }
    val preview = remember(parsed) {
        parsed?.getOrNull()?.let { b ->
            val keyCount = b.providers.sumOf { p -> p.keys.count { it.apiKey.isNotBlank() } }
            val modelCount = b.providers.sumOf { p -> p.models.distinct().size }
            "识别到 ${b.providers.size} 个上游 · $keyCount 个密钥 · $modelCount 个模型${if (b.defaultModel.isNotBlank()) " · 默认模型 ${b.defaultModel}" else ""}"
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = colors.surface,
            tonalElevation = 6.dp,
            modifier = Modifier.fillMaxWidth().fillMaxHeight(0.9f),
        ) {
            Column(Modifier.padding(18.dp)) {
                Text("导入上游配置", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = colors.onSurface)
                Spacer(Modifier.height(4.dp))
                Text(
                    "粘贴备份 JSON，或从文件读取。支持本应用导出的备份、gateway_config.json，以及只含渠道数组的 JSON；只导入上游渠道与默认模型，不改动主题和会话。",
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    color = colors.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))

                Text("导入方式", fontSize = 12.sp, color = colors.onSurfaceVariant)
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    UpstreamImportMode.entries.forEach { m ->
                        EditorChip(m.label, selected = mode == m) {
                            if (mode != m) {
                                mode = m
                                confirmReplace = false
                            }
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    when (mode) {
                        UpstreamImportMode.MERGE -> "保留现有上游；同 ID 或同协议 + Base URL 的渠道合并密钥池与模型列表，其余追加。"
                        UpstreamImportMode.REPLACE -> "用备份中的上游完全替换当前所有上游渠道；当前 ${controller.config.providers.size} 个上游将被移除。"
                    },
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    color = if (mode == UpstreamImportMode.REPLACE) colors.error else colors.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))

                OutlinedTextField(
                    value = text,
                    onValueChange = {
                        text = it
                        confirmReplace = false
                        actionError = null
                    },
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    placeholder = { Text("在此粘贴上游备份 JSON…", fontSize = 12.sp) },
                    textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp),
                    shape = RoundedCornerShape(14.dp),
                )
                Spacer(Modifier.height(6.dp))

                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (!java.awt.GraphicsEnvironment.isHeadless()) {
                        TextButton(onClick = {
                            when (val r = openTextFileDialog("选择上游配置备份")) {
                                is OpenFileResult.Loaded -> {
                                    text = r.text
                                    confirmReplace = false
                                    actionError = null
                                }
                                is OpenFileResult.Failed -> actionError = "读取文件失败：${r.message}"
                                OpenFileResult.Cancelled, OpenFileResult.Unsupported -> Unit
                            }
                        }) { Text("从文件读取", fontSize = 12.sp) }
                        Spacer(Modifier.width(4.dp))
                    }
                    val statusText: String
                    val statusColor = when {
                        text.isBlank() -> {
                            statusText = "尚未输入内容"
                            colors.onSurfaceVariant
                        }
                        parsed?.isFailure == true -> {
                            statusText = "解析失败：${parsed.exceptionOrNull()?.message ?: "未知错误"}"
                            colors.error
                        }
                        else -> {
                            statusText = preview ?: ""
                            colors.primary
                        }
                    }
                    Text(statusText, fontSize = 11.sp, lineHeight = 14.sp, color = statusColor, modifier = Modifier.weight(1f))
                }
                Spacer(Modifier.height(8.dp))

                if (actionError != null) {
                    Spacer(Modifier.height(4.dp))
                    Text(actionError!!, fontSize = 11.sp, lineHeight = 15.sp, color = colors.error)
                }
                if (mode == UpstreamImportMode.REPLACE && confirmReplace) {
                    Text(
                        "再次点击确认后将覆盖当前 ${controller.config.providers.size} 个上游，且无法撤销。",
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        color = colors.error,
                    )
                    Spacer(Modifier.height(6.dp))
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onDismiss) { Text("取消") }
                    Spacer(Modifier.width(6.dp))
                    val canImport = parsed?.isSuccess == true
                    Button(
                        onClick = {
                            if (mode == UpstreamImportMode.REPLACE && !confirmReplace) {
                                confirmReplace = true
                                return@Button
                            }
                            controller.importUpstreamBackup(text, mode)
                                .onSuccess { onDismiss() }
                                .onFailure { actionError = "导入失败：${it.message ?: "未知错误"}" }
                        },
                        enabled = canImport,
                        shape = RoundedCornerShape(50),
                    ) {
                        Text(
                            when {
                                mode == UpstreamImportMode.REPLACE && confirmReplace -> "确认覆盖导入"
                                else -> mode.label
                            }
                        )
                    }
                }
            }
        }
    }
}

private sealed interface SaveFileResult {
    data object Unsupported : SaveFileResult
    data object Cancelled : SaveFileResult
    data class Saved(val path: String) : SaveFileResult
    data class Failed(val message: String) : SaveFileResult
}

private sealed interface OpenFileResult {
    data object Unsupported : OpenFileResult
    data object Cancelled : OpenFileResult
    data class Loaded(val path: String, val text: String) : OpenFileResult
    data class Failed(val message: String) : OpenFileResult
}

private fun saveTextFileDialog(suggestedName: String, content: String): SaveFileResult {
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

private fun openTextFileDialog(title: String): OpenFileResult {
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
