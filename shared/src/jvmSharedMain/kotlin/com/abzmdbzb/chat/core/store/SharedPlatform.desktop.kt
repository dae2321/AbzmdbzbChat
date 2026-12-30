package com.abzmdbzb.chat.core.store

import androidx.compose.ui.text.font.FontFamily
import java.io.File
import java.io.FileOutputStream

@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
actual fun systemNamedFont(name: String, fallback: FontFamily): FontFamily = FontFamily(name)

actual val isDesktopPlatform: Boolean = true

actual fun platformDataDir(): String {
    val override = System.getProperty("abzmdbzb.dataDir")?.takeIf { it.isNotBlank() }
        ?: System.getenv("ABZMDBZB_DATA_DIR")?.takeIf { it.isNotBlank() }
    if (override != null) {
        val custom = File(override)
        custom.mkdirs()
        return custom.absolutePath
    }
    val dir = File(System.getProperty("user.home"), ".abzmdbzb-chat")
    dir.mkdirs()
    return dir.absolutePath
}

actual fun nowMillis(): Long = System.currentTimeMillis()

actual fun readTextFile(path: String): String? {
    val f = File(path)
    return if (f.exists()) f.readText(Charsets.UTF_8) else null
}

actual fun writeTextFile(path: String, content: String) {
    val f = File(path)
    f.parentFile?.mkdirs()
    f.writeText(content, Charsets.UTF_8)
}


actual fun appendTextFile(path: String, content: String) {
    val f = File(path)
    f.parentFile?.mkdirs()
    FileOutputStream(f, true).use { stream ->
        stream.write(content.toByteArray(Charsets.UTF_8))
        stream.flush()
        stream.fd.sync()
    }
}
actual fun writeAtomicTextFile(path: String, content: String) {
    val target = File(path).absoluteFile
    val dir = requireNotNull(target.parentFile)
    dir.mkdirs()
    val temp = File.createTempFile(target.name, ".tmp", dir)
    try {
        temp.outputStream().use { stream ->
            stream.write(content.toByteArray(Charsets.UTF_8))
            stream.fd.sync()
        }
        java.nio.file.Files.move(
            temp.toPath(), target.toPath(),
            java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
        )
    } finally {
        temp.delete()
    }
}

actual fun writeAtomicBytesFile(path: String, bytes: ByteArray) {
    val target = File(path).absoluteFile
    target.parentFile?.mkdirs()
    val temp = File.createTempFile(target.name, ".tmp", target.parentFile)
    try {
        temp.outputStream().use { out ->
            out.write(bytes)
            out.fd.sync()
        }
        java.nio.file.Files.move(
            temp.toPath(), target.toPath(),
            java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
        )
    } finally {
        temp.delete()
    }
}

actual fun readBinaryFile(path: String): ByteArray? {
    val f = File(path)
    return if (f.isFile) runCatching { f.readBytes() }.getOrNull() else null
}
