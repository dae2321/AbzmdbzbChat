package com.abzmdbzb.chat.core.store

import java.io.File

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

actual fun defaultWorkspaceDir(): String {
    val dir = File(System.getProperty("user.home"))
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

actual fun fileExists(path: String): Boolean = File(path).exists()

actual fun deleteFile(path: String): Boolean = File(path).delete()

actual fun listDirectory(path: String): List<PlatformDirEntry> {
    val files = File(path).listFiles() ?: return emptyList()
    return files.map { PlatformDirEntry(it.name, it.isDirectory, it.absolutePath) }
}

actual fun isDirectory(path: String): Boolean = File(path).isDirectory