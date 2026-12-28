package com.abzmdbzb.chat.ui

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.speech.RecognizerIntent
import android.provider.OpenableColumns
import android.util.Base64
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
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
    cm.setPrimaryClip(ClipData.newPlainText("YunRuan", text))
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
actual fun rememberAttachmentPicker(
    onSpoken: (String) -> Unit,
    onPicked: (List<PastedAttachment>) -> Unit,
): AttachmentPickerHandle {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentOnPicked by rememberUpdatedState(onPicked)
    val currentOnSpoken by rememberUpdatedState(onSpoken)
    var pictureName by rememberSaveable { mutableStateOf("") }
    fun inform(message: String) = Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    fun pictureUri(file: File) = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
    fun attach(uris: List<Uri>, temporary: File? = null) {
        if (uris.isEmpty()) return
        scope.launch {
            val items = try {
                withContext(Dispatchers.IO) {
                    uris.take(MAX_PENDING_ATTACHMENTS).mapNotNull { uri ->
                        runCatching { readContentAttachment(context, uri) }.getOrNull()
                    }
                }
            } finally {
                temporary?.delete()
            }
            if (items.isNotEmpty()) currentOnPicked(items)
            if (items.size < uris.size) inform("部分附件过大、无法读取或超过数量上限")
        }
    }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { attach(it) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val name = pictureName
        pictureName = ""
        if ((name.startsWith("yunruan-shot-") || name.startsWith("yunrun-shot-")) && name.endsWith(".jpg") && File(name).name == name) {
            val file = File(context.cacheDir, name)
            if (ok && file.length() > 0L) attach(listOf(pictureUri(file)), file) else file.delete()
        }
    }
    val speech = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val words = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull { it.isNotBlank() }?.trim()
            if (words != null) currentOnSpoken(words) else inform("没有识别到语音，请再试一次")
        }
    }
    fun pick(mime: String) {
        runCatching { files.launch(arrayOf(mime)) }.onFailure { inform("无法打开文件选择器") }
    }
    return remember(files, camera, speech, context) {
        AttachmentPickerHandle(
            gallery = { pick("image/*") },
            camera = {
                runCatching {
                    val file = File.createTempFile("yunruan-shot-", ".jpg", context.cacheDir)
                    pictureName = file.name
                    try {
                        camera.launch(pictureUri(file))
                    } catch (e: Exception) {
                        file.delete()
                        pictureName = ""
                        throw e
                    }
                }.onFailure { inform("无法打开相机，请从相册选择图片") }
            },
            dictate = {
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                runCatching { speech.launch(intent) }.onFailure { inform("系统语音识别不可用，请使用键盘输入") }
            },
            launch = { pick("*/*") },
        )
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
    val video = ext == "mp4" || mime == "video/mp4"
    val audio = ext in setOf("mp3", "wav") || mime in setOf("audio/mpeg", "audio/wav")
    val maxRead = when {
        video || audio -> 4_500_000
        looksImage -> 32 * 1024 * 1024
        looksDoc -> 24 * 1024 * 1024
        else -> 2 * 1024 * 1024
    }
    if (declaredSize > maxRead) return null
    val bytes = resolver.openInputStream(uri)?.use { readStreamCapped(it, maxRead + 1) } ?: return null
    if (bytes.isEmpty() || bytes.size > maxRead) return null
    val size = if (declaredSize > 0) declaredSize else bytes.size.toLong()

    if (looksImage) {
        return imageAttachment(safeName, bytes, size)
    }

    if (video || audio) {
        val encoded = Base64.encodeToString(bytes, Base64.NO_WRAP)
        return if (video) PastedAttachment(safeName, "video/mp4", size, kind = "video", videoBase64 = encoded)
        else PastedAttachment(safeName, if (ext == "wav" || mime == "audio/wav") "audio/wav" else "audio/mpeg",
            size, kind = "audio", audioBase64 = encoded)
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

    return null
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

private fun imageAttachment(name: String, bytes: ByteArray, size: Long): PastedAttachment? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    val longest = max(bounds.outWidth, bounds.outHeight)
    while (longest / (sample * 2) >= MAX_IMAGE_DIMENSION) sample *= 2
    val raw = runCatching {
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }.getOrNull() ?: return null
    val orientation = runCatching {
        bytes.inputStream().use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
    val transform = Matrix()
    when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90 -> transform.setRotate(90f)
        ExifInterface.ORIENTATION_ROTATE_180 -> transform.setRotate(180f)
        ExifInterface.ORIENTATION_ROTATE_270 -> transform.setRotate(270f)
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> transform.setScale(-1f, 1f)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> transform.setScale(1f, -1f)
        ExifInterface.ORIENTATION_TRANSPOSE -> { transform.setRotate(90f); transform.postScale(-1f, 1f) }
        ExifInterface.ORIENTATION_TRANSVERSE -> { transform.setRotate(-90f); transform.postScale(-1f, 1f) }
    }
    val decoded = if (transform.isIdentity) raw else Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, transform, true)
    if (decoded !== raw) raw.recycle()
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
