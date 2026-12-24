package com.abzmdbzb.chat.core.store

import androidx.compose.ui.text.font.FontFamily
import java.io.File
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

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

actual fun defaultWorkspaceDir(): String {
    val dir = File(System.getProperty("user.home"))
    return dir.absolutePath
}

actual fun nowMillis(): Long = System.currentTimeMillis()

actual fun currentDateTimeText(): String {
    val now = java.time.LocalDateTime.now()
    val weekday = listOf("星期一", "星期二", "星期三", "星期四", "星期五", "星期六", "星期日")[now.dayOfWeek.value - 1]
    val minute = now.minute.toString().padStart(2, '0')
    return "${now.year}年${now.monthValue}月${now.dayOfMonth}日 $weekday ${now.hour}:$minute（${java.util.TimeZone.getDefault().id}）"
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

actual fun platformName(): String {
    val os = System.getProperty("os.name").orEmpty().lowercase()
    return when {
        os.contains("win") -> "windows"
        os.contains("mac") -> "macos"
        else -> "linux"
    }
}

actual fun openExternalUrl(url: String): Boolean = try {
    if (java.awt.Desktop.isDesktopSupported()) {
        java.awt.Desktop.getDesktop().browse(java.net.URI(url))
        true
    } else false
} catch (_: Throwable) {
    false
}

actual fun runShellCommand(command: String, timeoutMs: Long): String = try {
    val isWindows = platformName() == "windows"
    val pb = if (isWindows) ProcessBuilder("cmd.exe", "/c", command) else ProcessBuilder("/bin/sh", "-c", command)
    val process = pb.redirectErrorStream(true).start()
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

actual fun openDownloadedUpdate(path: String): Result<Unit> = runCatching {
    val f = File(path)
    if (!f.exists()) error("更新文件不存在")
    val os = platformName()
    when (os) {
        "windows" -> ProcessBuilder("explorer.exe", "/select,${f.absolutePath}").start()
        "macos" -> ProcessBuilder("open", "-R", f.absolutePath).start()
        else -> {
            val parent = f.parentFile ?: error("无法定位更新目录")
            ProcessBuilder("xdg-open", parent.absolutePath).start()
        }
    }
}