package com.abzmdbzb.chat.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import com.abzmdbzb.chat.AndroidPlatform
import com.abzmdbzb.chat.core.text.DocumentTextExtractor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.UUID
import kotlin.math.max

actual fun copyText(text: String) {
    val cm = AndroidPlatform.context().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText("abzmdbzb", text))
}

actual fun readClipboardAttachments(): List<PastedAttachment> {
    val context = AndroidPlatform.context()
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val clip = runCatching { cm.primaryClip }.getOrNull() ?: return emptyList()
    val out = ArrayList<PastedAttachment>()
    for (i in 0 until clip.itemCount) {
        if (out.size >= MAX_PENDING_ATTACHMENTS) break
        val item = clip.getItemAt(i)
        val uri = item.uri ?: item.text?.toString()?.trim()?.takeIf { it.startsWith("content://") }?.let { Uri.parse(it) }
        if (uri != null) {
            runCatching { readContentAttachment(context, uri) }.getOrNull()?.let { out.add(it) }
        }
    }
    return out
}

actual fun decodeImageBase64(base64: String): ImageBitmap? = runCatching {
    val bytes = Base64.decode(base64, Base64.DEFAULT)
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
}.getOrNull()

@Composable
actual fun rememberAttachmentPicker(onPicked: (List<PastedAttachment>) -> Unit): AttachmentPickerHandle {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentOnPicked by rememberUpdatedState(onPicked)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            val items = withContext(Dispatchers.IO) {
                uris.take(MAX_PENDING_ATTACHMENTS).mapNotNull { uri ->
                    runCatching { readContentAttachment(context, uri) }.getOrNull()
                }
            }
            if (items.isNotEmpty()) currentOnPicked(items)
            else Toast.makeText(context, "所选文件无法读取或暂不支持该格式", Toast.LENGTH_SHORT).show()
        }
    }
    return remember(launcher) {
        AttachmentPickerHandle {
            runCatching { launcher.launch(arrayOf("*/*")) }.onFailure {
                Toast.makeText(context, "无法打开文件选择器", Toast.LENGTH_SHORT).show()
            }
        }
    }
}

private const val MAX_IMAGE_BYTES = 4_500_000
private const val MAX_IMAGE_DIMENSION = 2048
private val IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "gif", "bmp", "webp", "heic", "heif")
private val DOCUMENT_EXTENSIONS = setOf("pdf", "docx", "pptx", "xlsx")

private fun readContentAttachment(context: Context, uri: Uri): PastedAttachment? {
    val resolver = context.contentResolver
    var displayName = "附件"
    var declaredSize = 0L
    runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (ni >= 0 && !c.isNull(ni)) displayName = c.getString(ni).orEmpty().ifBlank { displayName }
                val si = c.getColumnIndex(OpenableColumns.SIZE)
                if (si >= 0 && !c.isNull(si)) declaredSize = c.getLong(si)
            }
        }
    }
    val safeName = displayName.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").takeLast(120).ifBlank { "附件" }
    val mime = (resolver.getType(uri) ?: "").lowercase()
    val ext = safeName.substringAfterLast('.', "").lowercase()
    val looksImage = ext in IMAGE_EXTENSIONS || mime.startsWith("image/")
    val looksDoc = ext in DOCUMENT_EXTENSIONS || mime == "application/pdf" ||
        mime.contains("officedocument") || mime.contains("wordprocessingml") || mime.contains("spreadsheetml") || mime.contains("presentationml")
    val maxRead = when {
        looksImage -> 32 * 1024 * 1024
        looksDoc -> 24 * 1024 * 1024
        else -> 2 * 1024 * 1024
    }
    val bytes = resolver.openInputStream(uri)?.use { readStreamCapped(it, maxRead) } ?: return null
    if (bytes.isEmpty()) return null
    val size = if (declaredSize > 0) declaredSize else bytes.size.toLong()

    if (looksImage) {
        val img = imageAttachment(safeName, mime.ifBlank { "image/png" }, bytes, size)
        if (img != null) return img
    }

    val isDocLike = looksDoc || DocumentTextExtractor.isTextLike(safeName, bytes)
    if (isDocLike) {
        val doc = DocumentTextExtractor.extract(safeName, bytes, 60_000)
        if (doc != null && doc.text.isNotBlank()) {
            val saved = saveAttachmentFile(safeName, bytes)
            return PastedAttachment(
                name = safeName,
                mime = "text/plain",
                size = size,
                path = saved.absolutePath,
                kind = "text",
                textContent = doc.text,
            )
        }
    }

    val saved = saveAttachmentFile(safeName, bytes)
    return PastedAttachment(
        name = safeName,
        mime = mime.ifBlank { "application/octet-stream" },
        size = size,
        path = saved.absolutePath,
        kind = "file",
    )
}

private fun readStreamCapped(input: InputStream, maxBytes: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(32 * 1024)
    var total = 0
    input.use { stream ->
        while (total < maxBytes) {
            val n = stream.read(buf)
            if (n < 0) break
            val allow = minOf(n, maxBytes - total)
            out.write(buf, 0, allow)
            total += allow
        }
    }
    return out.toByteArray()
}

private fun saveAttachmentFile(name: String, bytes: ByteArray): File {
    val dir = File(AndroidPlatform.filesDir(), "attachments").apply { mkdirs() }
    val file = File(dir, "${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}_$name")
    runCatching { file.writeBytes(bytes) }
    return file
}

private fun imageAttachment(name: String, mime: String, bytes: ByteArray, size: Long): PastedAttachment? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    val longest = max(bounds.outWidth, bounds.outHeight)
    while (longest / (sample * 2) >= MAX_IMAGE_DIMENSION) sample *= 2
    val decoded = runCatching {
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }.getOrNull() ?: return null
    var maxDim = MAX_IMAGE_DIMENSION
    var png = ByteArray(0)
    repeat(5) {
        val scaled = scaleBitmap(decoded, maxDim)
        png = encodePng(scaled)
        if (scaled !== decoded) scaled.recycle()
        if (png.size <= MAX_IMAGE_BYTES) {
            decoded.recycle()
            val saved = saveAttachmentFile(name, bytes)
            return PastedAttachment(
                name = name,
                mime = "image/png",
                size = size,
                path = saved.absolutePath,
                kind = "image",
                imageBase64 = Base64.encodeToString(png, Base64.NO_WRAP),
            )
        }
        maxDim = (maxDim * 3 / 4).coerceAtLeast(512)
    }
    decoded.recycle()
    return null
}

private fun scaleBitmap(source: Bitmap, maxDim: Int): Bitmap {
    val longest = max(source.width, source.height)
    if (longest <= maxDim) return source
    val ratio = maxDim.toDouble() / longest
    val w = (source.width * ratio).toInt().coerceAtLeast(1)
    val h = (source.height * ratio).toInt().coerceAtLeast(1)
    return Bitmap.createScaledBitmap(source, w, h, true)
}

private fun encodePng(bitmap: Bitmap): ByteArray {
    val out = ByteArrayOutputStream()
    bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
    return out.toByteArray()
}
