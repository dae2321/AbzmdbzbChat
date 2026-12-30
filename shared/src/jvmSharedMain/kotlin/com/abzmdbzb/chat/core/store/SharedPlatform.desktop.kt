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
    val installDir = desktopAppInstallDir()
    val dir = if (installDir != null) {
        File(installDir, "data")
    } else {
        // 开发环境（未经 jpackage 启动器运行）放到当前工作目录下的 data，不写入 C 盘用户目录
        File(System.getProperty("user.dir") ?: ".", "data")
    }
    migrateLegacyDataIfNeeded(dir, File(System.getProperty("user.home"), ".abzmdbzb-chat"))
    dir.mkdirs()
    return dir.absolutePath
}

/** 当前程序安装目录：优先 jpackage 启动器，其次进程可执行文件所在应用根目录（仅匹配应用分发目录）。 */
private fun desktopAppInstallDir(): File? {
    System.getProperty("jpackage.app-path")?.takeIf { it.isNotBlank() }?.let {
        return appRootFromLauncher(File(it))
    }
    val command = runCatching { ProcessHandle.current().info().command().orElse("") }.getOrDefault("").trim()
    if (command.isEmpty()) return null
    val executable = File(command).absoluteFile
    val name = executable.name.lowercase()
    if (name == "java" || name == "java.exe" || name == "javaw" || name == "javaw.exe") return null
    val root = appRootFromLauncher(executable)
    return root.takeIf { File(it, "app").isDirectory || File(it, "runtime").isDirectory }
}

private fun appRootFromLauncher(launcher: File): File {
    val parent = launcher.absoluteFile.parentFile ?: return launcher.absoluteFile
    if (parent.name.equals("bin", ignoreCase = true) && parent.parentFile?.let { File(it, "app").isDirectory } == true) {
        return parent.parentFile ?: parent
    }
    return parent
}

private val legacyDataMigrationLock = Any()
private var legacyDataMigratedTo: String? = null
private val legacyTopLevelSkip = setOf(
    "updates", "pirten-cli", "browser-profile", "browser-panel-profile", "tmp", "media-cache", "client-ui.lock",
)

/** 首次迁移旧版 ~/.abzmdbzb-chat 中的配置与会话到安装目录 data；浏览器缓存等大目录按需重建，旧目录保留不删。 */
private fun migrateLegacyDataIfNeeded(target: File, legacy: File) {
    val targetPath = target.absolutePath
    if (targetPath == legacy.absolutePath || legacyDataMigratedTo == targetPath) return
    synchronized(legacyDataMigrationLock) {
        if (legacyDataMigratedTo == targetPath) return
        val hasExisting = target.isDirectory && target.listFiles()?.isNotEmpty() == true
        if (!hasExisting && legacy.isDirectory) {
            runCatching {
                target.mkdirs()
                legacy.listFiles()?.forEach { entry ->
                    if (entry.name in legacyTopLevelSkip) return@forEach
                    if (entry.isDirectory) {
                        copyLegacyDirectory(entry, File(target, entry.name))
                    } else if (entry.isFile) {
                        val dest = File(target, entry.name)
                        if (!dest.exists()) entry.copyTo(dest, overwrite = false)
                    }
                }
            }.onSuccess { legacyDataMigratedTo = targetPath }
        } else {
            legacyDataMigratedTo = targetPath
        }
    }
}

private fun copyLegacyDirectory(source: File, target: File) {
    target.mkdirs()
    source.listFiles()?.forEach { entry ->
        when {
            entry.isDirectory -> copyLegacyDirectory(entry, File(target, entry.name))
            entry.isFile -> {
                val dest = File(target, entry.name)
                if (!dest.exists()) entry.copyTo(dest, overwrite = false)
            }
        }
    }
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
