package com.abzmdbzb.chat.core.store

import androidx.compose.ui.text.font.FontFamily
import com.abzmdbzb.chat.AndroidPlatform
import java.io.File
import java.io.FileOutputStream
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

actual fun systemNamedFont(name: String, fallback: FontFamily): FontFamily = fallback

actual val isDesktopPlatform: Boolean = false

actual fun platformDataDir(): String =
    System.getProperty("abzmdbzb.dataDir")?.takeIf { it.isNotBlank() }?.let { File(it).absolutePath }
        ?: AndroidPlatform.filesDir()

actual fun defaultWorkspaceDir(): String {
    val dir = File(platformDataDir(), "workspace")
    dir.mkdirs()
    return dir.absolutePath
}

actual fun legacyDefaultWorkspaceDir(): String = ""

actual fun nowMillis(): Long = System.currentTimeMillis()

actual fun currentDateTimeText(): String {
    val now = java.time.LocalDateTime.now()
    val weekday = listOf("星期一", "星期二", "星期三", "星期四", "星期五", "星期六", "星期日")[now.dayOfWeek.value - 1]
    val minute = now.minute.toString().padStart(2, '0')
    return "${now.year}年${now.monthValue}月${now.dayOfMonth}日 $weekday ${now.hour}:$minute（${java.util.TimeZone.getDefault().id}）"
}

actual fun formatLocalDateTime(ms: Long): String {
    val dt = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault())
    val hm = "${dt.hour.toString().padStart(2, '0')}:${dt.minute.toString().padStart(2, '0')}"
    return "${dt.year}年${dt.monthValue}月${dt.dayOfMonth}日 $hm"
}

actual fun formatLocalMonthDayTime(ms: Long): String {
    val dt = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault())
    val md = "${dt.monthValue.toString().padStart(2, '0')}/${dt.dayOfMonth.toString().padStart(2, '0')}"
    val hm = "${dt.hour.toString().padStart(2, '0')}:${dt.minute.toString().padStart(2, '0')}"
    return "$md $hm"
}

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
actual fun withSnapshotLock(path: String, write: () -> Unit) {
    val lockFile = File(path)
    lockFile.parentFile?.mkdirs()
    java.io.RandomAccessFile(lockFile, "rw").use { file ->
        checkNotNull(file.channel.tryLock()) { "另一窗口正在保存会话，请稍后重试。" }
        write()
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

actual fun fileExists(path: String): Boolean = File(path).exists()

actual fun deleteFile(path: String): Boolean = File(path).delete()

actual fun listDirectory(path: String): List<PlatformDirEntry> {
    val files = File(path).listFiles() ?: return emptyList()
    return files.map { PlatformDirEntry(it.name, it.isDirectory, it.absolutePath) }
}

actual fun isDirectory(path: String): Boolean = File(path).isDirectory

actual fun deleteDirectoryRecursively(path: String): Boolean {
    val f = File(path)
    return try {
        if (!f.exists()) true else f.deleteRecursively()
    } catch (_: Throwable) {
        false
    }
}

actual fun platformName(): String = "android"

actual fun openExternalUrl(url: String): Boolean = try {
    val ctx = AndroidPlatform.context()
    val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)).apply {
        addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    ctx.startActivity(intent)
    true
} catch (_: Throwable) {
    false
}

actual fun runShellCommand(command: String, timeoutMs: Long): String = try {
    val process = ProcessBuilder("/system/bin/sh", "-c", command)
        .redirectErrorStream(true)
        .start()
    val done = process.waitFor(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
    if (!done) {
        process.destroyForcibly()
        "Error: 命令执行超时"
    } else {
        process.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }.take(200_000)
    }
} catch (t: Throwable) {
    "Error: ${t.message ?: t::class.simpleName}"
}

actual fun httpRequestSync(method: String, url: String, headersJson: String, body: String?, timeoutMs: Long): String {
    return try {
        val client = okhttp3.OkHttpClient.Builder()
            .connectTimeout(minOf(timeoutMs, 15_000L), java.util.concurrent.TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
            .writeTimeout(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
            .build()
        val builder = okhttp3.Request.Builder().url(url)
        runCatching {
            val obj = kotlinx.serialization.json.Json.parseToJsonElement(headersJson) as? kotlinx.serialization.json.JsonObject
            obj?.forEach { (k, v) ->
                val s = (v as? kotlinx.serialization.json.JsonPrimitive)?.content
                if (s != null) builder.header(k, s)
            }
        }
        val m = method.uppercase()
        if (m == "GET") builder.get()
        else {
            val rb = (body ?: "").toRequestBody("application/json; charset=utf-8".toMediaType())
            builder.method(m, rb)
        }
        client.newCall(builder.build()).execute().use { resp ->
            val respBody = resp.body?.string().orEmpty()
            buildJsonObject {
                put("ok", JsonPrimitive(resp.isSuccessful))
                put("status", JsonPrimitive(resp.code))
                put("body", JsonPrimitive(respBody.take(500_000)))
            }.toString()
        }
    } catch (t: Throwable) {
        buildJsonObject {
            put("ok", JsonPrimitive(false))
            put("status", JsonPrimitive(0))
            put("error", JsonPrimitive(t.message ?: t::class.simpleName ?: "请求失败"))
        }.toString()
    }
}

actual fun sha256Hex(bytes: ByteArray): String {
    val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
    return digest.joinToString("") { "%02x".format(it) }
}

actual fun isInstalledDesktopApp(): Boolean = false

actual fun installDownloadedUpdate(path: String): Result<Unit> = openDownloadedUpdate(path)

actual fun exitAppNow() {
    kotlin.system.exitProcess(0)
}

actual fun openDownloadedUpdate(path: String): Result<Unit> = runCatching {
    val ctx = AndroidPlatform.context()
    val file = File(path)
    if (!file.exists()) error("更新文件不存在")
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O &&
        !ctx.packageManager.canRequestPackageInstalls()
    ) {
        val settings = android.content.Intent(
            android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            android.net.Uri.parse("package:${ctx.packageName}"),
        ).apply { addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK) }
        ctx.startActivity(settings)
        error("请先允许本应用「安装未知应用」，返回后再点一次打开安装包")
    }
    val uri = androidx.core.content.FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
    val intent = android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
        setDataAndType(uri, "application/vnd.android.package-archive")
        addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    ctx.startActivity(intent)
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
