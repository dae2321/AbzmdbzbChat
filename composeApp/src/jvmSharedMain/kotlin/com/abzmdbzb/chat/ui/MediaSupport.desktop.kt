package com.abzmdbzb.chat.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import org.jetbrains.skia.Image
import java.awt.Desktop
import java.io.File

actual fun decodeImageBytes(bytes: ByteArray): ImageBitmap? = runCatching {
    Image.makeFromEncoded(bytes).toComposeImageBitmap()
}.getOrNull()

actual fun mediaCacheDir(): String {
    val dir = File(System.getProperty("java.io.tmpdir") ?: ".", "abzmdbzb-media")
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
    val home = File(System.getProperty("user.home") ?: ".")
    val downloads = File(home, "Downloads").takeIf { it.isDirectory } ?: home
    val dir = File(downloads, "YunRuan").apply { mkdirs() }
    val safeName = fileName.replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "media.bin" }
    var target = File(dir, safeName)
    var index = 1
    while (target.exists()) {
        val dot = safeName.lastIndexOf('.')
        val nextName = if (dot > 0) {
            "${safeName.substring(0, dot)}-$index${safeName.substring(dot)}"
        } else {
            "$safeName-$index"
        }
        target = File(dir, nextName)
        index++
    }
    target.writeBytes(bytes)
    target.absolutePath
}.getOrNull()

actual fun openLocalMedia(path: String, mime: String): Boolean = runCatching {
    if (!Desktop.isDesktopSupported()) return false
    val desktop = Desktop.getDesktop()
    val file = File(path)
    if (!file.exists()) return false
    if (!desktop.isSupported(Desktop.Action.OPEN)) return false
    desktop.open(file)
    true
}.getOrDefault(false)
actual fun decodeImageThumb(bytes: ByteArray, maxDimPx: Int): ImageBitmap? = runCatching {
    if (bytes.isEmpty()) return@runCatching null
    val sk = Image.makeFromEncoded(bytes)
    val ratio = minOf(1.0, maxDimPx.toDouble() / maxOf(sk.width, sk.height))
    val w = (sk.width * ratio).toInt().coerceAtLeast(1)
    val h = (sk.height * ratio).toInt().coerceAtLeast(1)
    if (w == sk.width && h == sk.height) return@runCatching sk.toComposeImageBitmap()
    val surf = org.jetbrains.skia.Surface.makeRasterN32Premul(w, h)
    val paint = org.jetbrains.skia.Paint().apply { isAntiAlias = true; isDither = true }
    surf.canvas.drawImageRect(
        sk,
        org.jetbrains.skia.Rect(0f, 0f, sk.width.toFloat(), sk.height.toFloat()),
        org.jetbrains.skia.Rect(0f, 0f, w.toFloat(), h.toFloat()),
        paint,
        true,
    )
    paint.close()
    surf.makeImageSnapshot().toComposeImageBitmap()
}.getOrNull()
