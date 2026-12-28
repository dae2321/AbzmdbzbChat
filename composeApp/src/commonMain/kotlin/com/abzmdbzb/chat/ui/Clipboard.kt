package com.abzmdbzb.chat.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.ImageBitmap
import com.abzmdbzb.chat.model.ChatAttachment

/** 读取剪贴板里的图片或文件（纯文本剪贴板返回空列表，交给输入框默认粘贴处理）。 */
expect fun readClipboardAttachments(): List<PastedAttachment>

/** 把 base64 PNG 解码为 Compose 图片，用于附件缩略图。 */
expect fun decodeImageBase64(base64: String): ImageBitmap?

/** 从剪贴板或文件读取到的附件；textContent 仅用于生成发送给模型的上下文，不直接展示。 */
data class PastedAttachment(
    val name: String,
    val mime: String,
    val size: Long,
    val path: String = "",
    /** image / text / audio / file */
    val kind: String,
    val imageBase64: String = "",
    val audioBase64: String = "",
    val textContent: String = "",
    val videoBase64: String = "",
)

fun PastedAttachment.toChatAttachment(): ChatAttachment =
    ChatAttachment(name = name, mime = mime, size = size, path = path, kind = kind, imageBase64 = imageBase64, audioBase64 = audioBase64, videoBase64 = videoBase64)

fun formatAttachmentSize(bytes: Long): String = when {
    bytes <= 0 -> ""
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${(bytes / 1024.0).let { if (it >= 100) it.toInt().toString() else (kotlin.math.round(it * 10) / 10).toString() }} KB"
    else -> "${(bytes / (1024.0 * 1024.0)).let { kotlin.math.round(it * 10) / 10 }} MB"
}

/** 单个文本附件直接内联到上下文的最大字符数；超出部分由嵌入模型按当前问题检索相关片段。 */
const val ATTACHMENT_INLINE_LIMIT_CHARS = 24_000

/** 把附件整理为发给模型的文本上下文；图片内容由协议层按各协议的视觉格式单独编码。 */
fun buildAttachmentContext(items: List<PastedAttachment>): String = items.joinToString("\n\n") { item ->
    val pathPart = if (item.path.isNotBlank()) "，路径：${item.path}" else ""
    val sizePart = formatAttachmentSize(item.size).let { if (it.isNotBlank()) "，大小：$it" else "" }
    when (item.kind) {
        "image" -> "【用户附加的图片：${item.name}$pathPart】"
        "video" -> "【用户附加的视频：${item.name}$pathPart$sizePart】"
        "audio" -> "【用户附加的音频：${item.name}$pathPart$sizePart】"
        "text" -> buildString {
            append("【用户附加的文件：${item.name}$pathPart$sizePart】\n")
            append("```text\n")
            val long = item.textContent.length > ATTACHMENT_INLINE_LIMIT_CHARS
            append(if (long) item.textContent.take(ATTACHMENT_INLINE_LIMIT_CHARS) else item.textContent)
            if (!item.textContent.endsWith("\n")) append("\n")
            append("```")
            if (long) append("\n（文件较长，其余内容会按当前问题检索相关片段后补充）")
        }
        else -> "【用户附加的文件：${item.name}$pathPart$sizePart，二进制内容未内联；如需分析请使用本地工具读取该路径。】"
    }
}
/** 系统文件/图片选择器：桌面端用 JFileChooser，Android 用系统文档选择器（可多选图片与文件）。 */
class AttachmentPickerHandle(
    val gallery: () -> Unit = {},
    val camera: () -> Unit = {},
    val dictate: () -> Unit = {},
    val launch: () -> Unit,
)

@Composable
expect fun rememberAttachmentPicker(
    onSpoken: (String) -> Unit = {},
    onPicked: (List<PastedAttachment>) -> Unit,
): AttachmentPickerHandle

/** 单次附加的最大数量（输入框内会按此截断）。 */
const val MAX_PENDING_ATTACHMENTS = 8
