package com.abzmdbzb.chat.core.store

import java.io.File
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

actual fun defaultWorkspaceDir(): String {
    val dir = File(platformDataDir(), "workspace")
    dir.mkdirs()
    return dir.absolutePath
}

actual fun legacyDefaultWorkspaceDir(): String = System.getProperty("user.home").orEmpty()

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

actual fun withSnapshotLock(path: String, write: () -> Unit) {
    val lockFile = File(path)
    lockFile.parentFile?.mkdirs()
    java.io.RandomAccessFile(lockFile, "rw").use { file ->
        checkNotNull(file.channel.tryLock()) { "另一窗口正在保存会话，请稍后重试。" }
        write()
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

/** 当前运行程序所在目录（jpackage 启动器优先，其次当前进程可执行文件所在目录；若从 runtime/bin 启动则回溯到应用根目录）。 */
private fun desktopAppDir(): File? {
    val appPath = System.getProperty("jpackage.app-path")?.takeIf { it.isNotBlank() }
    if (appPath != null) return File(appPath).absoluteFile.parentFile
    val command = runCatching { ProcessHandle.current().info().command().orElse("") }.getOrDefault("")
    if (command.isBlank()) return null
    val binDir = File(command).absoluteFile.parentFile ?: return null
    val parent = binDir.parentFile
    if (binDir.name.equals("bin", ignoreCase = true) && parent?.name.equals("runtime", ignoreCase = true)) {
        return parent?.parentFile ?: binDir
    }
    return binDir
}

private fun windowsRegistryInstallDir(): String? = runCatching {
    val proc = ProcessBuilder("reg", "query", "HKCU\\Software\\YunRuan", "/v", "InstallDir")
        .redirectErrorStream(true)
        .start()
    val out = proc.inputStream.bufferedReader().readText()
    if (proc.waitFor() != 0) return null
    out.lineSequence()
        .map { it.trim() }
        .firstOrNull { it.startsWith("InstallDir", ignoreCase = true) }
        ?.split(Regex("\\s{2,}|\\t"))
        ?.lastOrNull()
        ?.trim()
        ?.takeIf { it.isNotBlank() }
}.getOrNull()

actual fun isInstalledDesktopApp(): Boolean {
    if (platformName() != "windows") return false
    val dir = desktopAppDir() ?: return false
    // NSIS 安装包会把 uninstall.exe 写入安装目录；免安装 ZIP 解压目录没有该文件
    if (File(dir, "uninstall.exe").isFile) return true
    // 兜底：比对 NSIS 写入的注册表 InstallDir 与当前运行目录
    val regDir = windowsRegistryInstallDir() ?: return false
    return runCatching {
        File(regDir).canonicalPath.equals(dir.canonicalPath, ignoreCase = true)
    }.getOrDefault(false)
}

actual fun installDownloadedUpdate(path: String): Result<Unit> = runCatching {
    val f = File(path)
    if (!f.isFile) error("更新文件不存在")
    when (platformName()) {
        "windows" -> {
            val appDir = desktopAppDir() ?: error("无法定位当前程序目录")
            val exeName = appDir.listFiles()?.firstOrNull { it.isFile && it.name.endsWith(".exe", ignoreCase = true) && it.name != "uninstall.exe" }?.name
                ?: "YunRuan.exe"
            val lower = f.name.lowercase()
            val mode = when {
                lower.endsWith(".zip") -> "zip"
                lower.endsWith(".msi") -> "msi"
                lower.endsWith(".exe") -> "exe"
                else -> error("不支持的更新包类型：${f.name}")
            }
            val tmpDir = File(platformDataDir(), "updates/apply-${System.currentTimeMillis()}").apply { mkdirs() }
            val script = File(tmpDir, "apply-update.cmd")
            script.writeText(
                windowsUpdateScript(
                    pid = ProcessHandle.current().pid().toString(),
                    target = f.absolutePath,
                    appDir = appDir.absolutePath,
                    workDir = tmpDir.absolutePath,
                    exeName = exeName,
                    mode = mode,
                ),
                Charsets.UTF_8,
            )
            val pb = ProcessBuilder("cmd.exe", "/c", script.absolutePath)
            pb.directory(tmpDir)
            pb.redirectOutput(ProcessBuilder.Redirect.DISCARD)
            pb.redirectError(ProcessBuilder.Redirect.DISCARD)
            pb.start()
        }
        "macos" -> ProcessBuilder("open", f.absolutePath).start()
        else -> ProcessBuilder("xdg-open", f.absolutePath).start()
    }
}

/** 更新辅助脚本：等当前进程退出后静默安装/解压覆盖，再重新启动客户端。路径直接写入脚本避免命令行引号问题。 */
private fun windowsUpdateScript(pid: String, target: String, appDir: String, workDir: String, exeName: String, mode: String): String = listOf(
    "@echo off",
    "chcp 65001 >nul",
    "setlocal",
    "set \"APPPID=$pid\"",
    "set \"TARGET=$target\"",
    "set \"APPDIR=$appDir\"",
    "set \"WORKDIR=$workDir\"",
    "set \"EXE=$exeName\"",
    "set \"MODE=$mode\"",
    ":wait",
    "tasklist /FI \"PID eq %APPPID%\" 2>nul | find /I \"%APPPID%\" >nul",
    "if not errorlevel 1 (",
    "  ping -n 2 127.0.0.1 >nul",
    "  goto wait",
    ")",
    "if \"%MODE%\"==\"zip\" goto run_zip",
    "if \"%MODE%\"==\"msi\" goto run_msi",
    "start \"\" /wait \"%TARGET%\" /S",
    "goto launch",
    ":run_msi",
    "msiexec.exe /i \"%TARGET%\" /qn",
    "goto launch",
    ":run_zip",
    "powershell -NoProfile -ExecutionPolicy Bypass -Command \"Expand-Archive -LiteralPath '%TARGET%' -DestinationPath '%WORKDIR%' -Force\"",
    "if exist \"%WORKDIR%\\YunRuan\" xcopy /E /I /Y /Q \"%WORKDIR%\\YunRuan\\*\" \"%APPDIR%\\\" >nul",
    ":launch",
    "start \"\" \"%APPDIR%\\%EXE%\"",
    "exit /b 0",
).joinToString("\r\n") + "\r\n"

actual fun exitAppNow() {
    kotlin.system.exitProcess(0)
}
