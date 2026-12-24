package com.abzmdbzb.chat.ui

import android.content.ContentValues
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.FileProvider
import com.abzmdbzb.chat.AndroidPlatform
import java.io.File

actual fun decodeImageBytes(bytes: ByteArray): ImageBitmap? = runCatching {
    if (bytes.isEmpty()) null else BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
}.getOrNull()

actual fun mediaCacheDir(): String {
    val dir = File(AndroidPlatform.context().cacheDir, "media")
    runCatching { dir.mkdirs() }
    return dir.absolutePath
}

actual fun writeMediaCache(fileName: String, bytes: ByteArray): String? = runCatching {
    val dir = File(mediaCacheDir()).apply { mkdirs() }
    val safeName = fileName.replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "media.bin" }
    val file = File(dir, safeName)
    file.writeBytes(bytes)
    file.absolutePath
}.getOrNull()

actual fun saveMediaToDownloads(fileName: String, mime: String, bytes: ByteArray): String? = runCatching {
    val ctx = AndroidPlatform.context()
    val safeName = fileName.replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "media.bin" }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val isImage = mime.startsWith("image/")
        val collection = if (isImage) {
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        }
        val relative = if (isImage) {
            Environment.DIRECTORY_PICTURES + "/Abzmdbzb"
        } else {
            Environment.DIRECTORY_MOVIES + "/Abzmdbzb"
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relative)
        }
        val uri = ctx.contentResolver.insert(collection, values) ?: return@runCatching null
        ctx.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
        uri.toString()
    } else {
        val base = if (mime.startsWith("image/")) {
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES)
        } else {
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES)
        }
        val dir = File(base, "Abzmdbzb").apply { mkdirs() }
        val file = File(dir, safeName)
        file.writeBytes(bytes)
        file.absolutePath
    }
}.getOrNull()

actual fun openLocalMedia(path: String, mime: String): Boolean = runCatching {
    val ctx = AndroidPlatform.context()
    val uri: Uri = if (path.startsWith("content://")) {
        Uri.parse(path)
    } else {
        val file = File(path)
        if (!file.exists()) return@runCatching false
        FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
    }
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, mime)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    ctx.startActivity(Intent.createChooser(intent, "打开").apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
    true
}.getOrDefault(false)