package com.abzmdbzb.chat.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.abzmdbzb.chat.core.text.DocumentTextExtractor
import com.abzmdbzb.chat.core.text.decodePlainText
import java.awt.Image
import java.awt.RenderingHints
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.Base64
import javax.imageio.ImageIO
import javax.swing.JFileChooser
import org.jetbrains.skia.Image as SkiaImage

private const val MAX_ATTACHMENTS = 6
private const val MAX_TEXT_BYTES = 512 * 1024
private const val MAX_TEXT_CHARS = 60_000
private const val MAX_IMAGE_BYTES = 4_500_000
private const val MAX_IMAGE_DIMENSION = 2048

private val IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "gif", "bmp", "webp")
private val AUDIO_EXTENSIONS = setOf("mp3", "wav", "m4a", "aac", "ogg", "flac", "opus")
private const val MAX_AUDIO_BYTES = 12 * 1024 * 1024
private val TEXT_EXTENSIONS = setOf(
    "txt", "md", "markdown", "json", "jsonc", "yaml", "yml", "xml", "html", "htm", "css", "scss", "less",
    "js", "jsx", "mjs", "cjs", "ts", "tsx", "vue", "svelte", "kt", "kts", "java", "gradle", "groovy",
    "py", "go", "rs", "c", "h", "cc", "cpp", "hpp", "cs", "rb", "php", "swift", "dart", "lua", "r",
    "sh", "bash", "zsh", "fish", "ps1", "bat", "cmd", "sql", "csv", "tsv", "ini", "toml", "cfg", "conf",
    "env", "properties", "log", "gitignore", "dockerignore", "editorconfig", "tex", "proto", "graphql",
)
private val TEXT_FILE_NAMES = setOf("dockerfile", "makefile", "cmakelists.txt", "readme", "license", "agents.md", "claude.md")

actual fun readClipboardAttachments(): List<PastedAttachment> {
    val clipboard = runCatching { Toolkit.getDefaultToolkit().systemClipboard }.getOrNull() ?: return emptyList()
    val files = runCatching {
        (clipboard.getData(DataFlavor.javaFileListFlavor) as? List<*>)?.filterIsInstance<File>()?.filter { it.exists() }
    }.getOrNull().orEmpty()
    if (files.isNotEmpty()) {
        return files.take(MAX_ATTACHMENTS).mapNotNull { readFileAttachment(it) }
    }
    val image = runCatching { clipboard.getData(DataFlavor.imageFlavor) as? Image }.getOrNull()
    if (image != null) {
        val pasted = imageToAttachment(image, "剪贴板图片.png", "") ?: return emptyList()
        return listOf(pasted)
    }
    return emptyList()
}

actual fun decodeImageBase64(base64: String): ImageBitmap? = runCatching {
    val bytes = Base64.getDecoder().decode(base64)
    SkiaImage.makeFromEncoded(bytes).toComposeImageBitmap()
}.getOrNull()

private val DOCUMENT_EXTENSIONS = setOf("pdf", "docx", "pptx", "xlsx")
private const val MAX_DOCUMENT_BYTES = 24 * 1024 * 1024

private fun readFileAttachment(file: File): PastedAttachment? {
    val size = file.length()
    val ext = file.extension.lowercase()
    if (ext in IMAGE_EXTENSIONS) {
        val image = runCatching { ImageIO.read(file) }.getOrNull()
        if (image != null) return imageToAttachment(image, file.name, file.absolutePath, size)
    }
    if (ext == "mp4" && size in 1L..4_500_000L) {
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
        return PastedAttachment(file.name, "video/mp4", size, file.absolutePath, "video",
            videoBase64 = Base64.getEncoder().encodeToString(bytes))
    }
    if (ext in AUDIO_EXTENSIONS && size <= MAX_AUDIO_BYTES) {
        val bytes = runCatching { file.readBytes() }.getOrNull()
        if (bytes != null && bytes.isNotEmpty()) {
            val mime = when (ext) {
                "mp3" -> "audio/mpeg"
                "wav" -> "audio/wav"
                "m4a" -> "audio/mp4"
                "aac" -> "audio/aac"
                "ogg" -> "audio/ogg"
                "flac" -> "audio/flac"
                "opus" -> "audio/opus"
                else -> "audio/mpeg"
            }
            return PastedAttachment(
                name = file.name,
                mime = mime,
                size = size,
                path = file.absolutePath,
                kind = "audio",
                audioBase64 = Base64.getEncoder().encodeToString(bytes),
            )
        }
    }
    if (ext in DOCUMENT_EXTENSIONS && size <= MAX_DOCUMENT_BYTES) {
        val all = runCatching { file.readBytes() }.getOrNull()
        val doc = all?.let { DocumentTextExtractor.extract(file.name, it, MAX_TEXT_CHARS) }
        if (doc != null && doc.text.isNotBlank()) {
            return PastedAttachment(
                name = file.name,
                mime = "text/plain",
                size = size,
                path = file.absolutePath,
                kind = "text",
                textContent = doc.text,
            )
        }
    }
    val bytes = runCatching { file.inputStream().use { it.readNBytes(MAX_TEXT_BYTES + 1) } }.getOrNull()
    if (bytes != null && isTextFile(file, bytes)) {
        val text = decodePlainText(bytes.copyOf(minOf(bytes.size, MAX_TEXT_BYTES))).take(MAX_TEXT_CHARS)
        return PastedAttachment(
            name = file.name,
            mime = "text/plain",
            size = size,
            path = file.absolutePath,
            kind = "text",
            textContent = text,
        )
    }
    return PastedAttachment(
        name = file.name,
        mime = "application/octet-stream",
        size = size,
        path = file.absolutePath,
        kind = "file",
    )
}

private fun isTextFile(file: File, bytes: ByteArray): Boolean {
    if (bytes.isEmpty()) return false
    val ext = file.extension.lowercase()
    val lowerName = file.name.lowercase()
    if (ext in TEXT_EXTENSIONS || lowerName in TEXT_FILE_NAMES) return true
    if (bytes.any { it == 0.toByte() }) return false
    val head = bytes.take(minOf(bytes.size, 4096))
    if (head.any { val v = it.toInt() and 0xFF; v < 0x20 && v != 9 && v != 10 && v != 12 && v != 13 }) return false
    val sample = ByteBuffer.wrap(bytes, 0, minOf(bytes.size, 4096))
    return runCatching {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(sample)
        true
    }.getOrDefault(false)
}

private fun imageToAttachment(
    image: Image,
    name: String,
    path: String,
    originalSize: Long = 0L,
): PastedAttachment? {
    val width = image.getWidth(null)
    val height = image.getHeight(null)
    if (width <= 0 || height <= 0) return null
    val source = if (image is BufferedImage) image else runCatching {
        BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB).also { canvas ->
            val g = canvas.createGraphics()
            g.drawImage(image, 0, 0, null)
            g.dispose()
        }
    }.getOrNull() ?: return null

    var maxDim = MAX_IMAGE_DIMENSION
    var png = ByteArray(0)
    repeat(5) {
        val scaled = scaleImage(source, maxDim)
        png = encodePng(scaled)
        if (png.size <= MAX_IMAGE_BYTES) {
            val base64 = Base64.getEncoder().encodeToString(png)
            return PastedAttachment(
                name = name,
                mime = "image/png",
                size = if (originalSize > 0) originalSize else png.size.toLong(),
                path = path,
                kind = "image",
                imageBase64 = base64,
            )
        }
        maxDim = (maxDim * 3 / 4).coerceAtLeast(512)
    }
    return null
}

private fun scaleImage(source: BufferedImage, maxDim: Int): BufferedImage {
    val width = source.width
    val height = source.height
    val longest = maxOf(width, height)
    if (longest <= maxDim) return source
    val ratio = maxDim.toDouble() / longest
    val targetW = (width * ratio).toInt().coerceAtLeast(1)
    val targetH = (height * ratio).toInt().coerceAtLeast(1)
    val target = BufferedImage(targetW, targetH, BufferedImage.TYPE_INT_ARGB)
    val g = target.createGraphics()
    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
    g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
    g.drawImage(source, 0, 0, targetW, targetH, null)
    g.dispose()
    return target
}

private fun encodePng(image: BufferedImage): ByteArray {
    val out = ByteArrayOutputStream()
    ImageIO.write(image, "png", out)
    return out.toByteArray()
}
@Composable
actual fun rememberAttachmentPicker(
    onSpoken: (String) -> Unit,
    onPicked: (List<PastedAttachment>) -> Unit,
): AttachmentPickerHandle {
    val currentOnPicked by rememberUpdatedState(onPicked)
    return remember {
        AttachmentPickerHandle {
            runCatching {
                val chooser = JFileChooser()
                chooser.dialogTitle = "选择要附加的文件或图片"
                chooser.isMultiSelectionEnabled = true
                chooser.fileSelectionMode = JFileChooser.FILES_ONLY
                if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
                    val items = chooser.selectedFiles.take(MAX_PENDING_ATTACHMENTS).mapNotNull { readFileAttachment(it) }
                    if (items.isNotEmpty()) currentOnPicked(items)
                }
            }
        }
    }
}
