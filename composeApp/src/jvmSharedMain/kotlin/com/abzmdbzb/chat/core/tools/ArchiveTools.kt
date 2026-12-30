package com.abzmdbzb.chat.core.tools

import com.abzmdbzb.chat.core.store.defaultWorkspaceDir
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.Locale
import java.util.zip.GZIPInputStream
import java.util.zip.ZipException
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

/** 内置压缩包工具：列表查看与安全解压（支持 zip/tar/tar.gz/tgz/gz，7z/rar 走本机 7z）。 */
object ArchiveTools {
    private const val MAX_ENTRIES = 5000
    private const val MAX_TOTAL_BYTES = 300L * 1024 * 1024
    private val ZIP_EXTS = setOf("zip", "jar", "war", "ear", "apk", "aar", "docx", "xlsx", "pptx", "epub", "odt", "ods", "odp")

    private data class Entry(val name: String, val isDir: Boolean, val size: Long)

    fun build(workspaceDir: () -> String): List<ToolDef> = listOf(
        listTool(workspaceDir),
        extractTool(workspaceDir),
    )

    private fun baseDir(workspaceDir: () -> String): File =
        File(workspaceDir().ifBlank { defaultWorkspaceDir() }).absoluteFile

    private fun arg(args: JsonObject, key: String): String? =
        (args[key] as? JsonPrimitive)?.takeIf { it.isString || it.content.isNotBlank() }?.content

    private fun argBool(args: JsonObject, key: String, default: Boolean): Boolean {
        val raw = (args[key] as? JsonPrimitive)?.content?.trim()?.lowercase() ?: return default
        return when (raw) {
            "true", "1", "yes", "on" -> true
            "false", "0", "no", "off" -> false
            else -> default
        }
    }

    private fun humanSize(bytes: Long): String = when {
        bytes < 0 -> "未知"
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0)
        else -> String.format(Locale.ROOT, "%.2f MB", bytes / 1024.0 / 1024.0)
    }

    private fun listTool(workspaceDir: () -> String) = ToolDef(
        name = "archive_list",
        description = "列出压缩包内的文件与目录（不解压）：支持 zip/jar/apk/tar/tar.gz/tgz/gz，以及 7z/rar（需本机安装 7z 命令）。返回条目数量、解压后总大小和文件列表。",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("path") {
                    put("type", "string")
                    put("description", "压缩包路径（相对工作目录或绝对路径）")
                }
            }
            put("required", buildJsonArray { add(JsonPrimitive("path")) })
        },
        handler = { args ->
            val base = baseDir(workspaceDir)
            val file = DesktopTools.resolve(arg(args, "path") ?: throw IllegalArgumentException("缺少参数 path"), base)
            validateArchiveFile(file)
            val entries = listEntries(file)
            val total = entries.sumOf { if (it.isDir) 0L else it.size.coerceAtLeast(0L) }
            val sb = StringBuilder()
            sb.append("压缩包：${file.name}（${humanSize(file.length())}）\n")
            sb.append("共 ${entries.size} 个条目，解压后大小约 ${humanSize(total)}\n\n")
            entries.take(300).forEach { e ->
                if (e.isDir) sb.append("[DIR]  ${e.name}/\n")
                else sb.append("[FILE] ${e.name}  (${humanSize(e.size)})\n")
            }
            if (entries.size > 300) sb.append("… 其余 ${entries.size - 300} 项未显示\n")
            sb.toString().trimEnd()
        },
    )

    private fun extractTool(workspaceDir: () -> String) = ToolDef(
        name = "archive_extract",
        description = "解压压缩包到目标目录：支持 zip/tar/tar.gz/tgz/gz，以及 7z/rar（需本机安装 7z 命令）。默认解压到压缩包同名的同级文件夹；自动拦截路径穿越（../），限制最多 5000 个条目与 300MB 解压总量。执行前需要用户确认。",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("path") {
                    put("type", "string")
                    put("description", "压缩包路径（相对工作目录或绝对路径）")
                }
                putJsonObject("dest") {
                    put("type", "string")
                    put("description", "可选，解压目标目录；默认是压缩包同目录下与压缩包同名的文件夹")
                }
                putJsonObject("overwrite") {
                    put("type", "boolean")
                    put("description", "目标目录已存在且非空时是否覆盖写入，默认 false")
                }
                putJsonObject("password") {
                    put("type", "string")
                    put("description", "可选，压缩包密码（加密 zip/7z/rar，需要本机 7z 命令支持）")
                }
            }
            put("required", buildJsonArray { add(JsonPrimitive("path")) })
        },
        requiresApproval = true,
        handler = { args ->
            val base = baseDir(workspaceDir)
            val file = DesktopTools.resolve(arg(args, "path") ?: throw IllegalArgumentException("缺少参数 path"), base)
            validateArchiveFile(file)
            val destRaw = arg(args, "dest")?.trim().orEmpty()
            val dest = if (destRaw.isEmpty()) defaultDest(file) else DesktopTools.resolve(destRaw, base)
            if (dest.exists() && dest.isFile) throw IllegalArgumentException("目标路径是文件，无法作为目录：${dest.absolutePath}")
            if (dest.exists() && !dest.isDirectory) throw IllegalArgumentException("目标路径不是目录：${dest.absolutePath}")
            val overwrite = argBool(args, "overwrite", false)
            if (dest.exists() && !overwrite) {
                val nonEmpty = dest.listFiles()?.isNotEmpty() == true
                if (nonEmpty) throw IllegalArgumentException("目标目录已存在且非空：${dest.absolutePath}；请设置 overwrite=true 或指定其他 dest")
            }
            dest.mkdirs()
            val password = arg(args, "password")?.takeIf { it.isNotEmpty() }
            val kind = archiveKind(file)
            val result = when (kind) {
                "zip" -> {
                    if (password != null) {
                        val seven = sevenZip() ?: throw IllegalStateException("加密 zip 解压需要本机安装 7z 命令")
                        extractWith7z(file, dest, password, seven)
                    } else {
                        extractZip(file, dest)
                    }
                }
                "tar", "tgz" -> extractTarFamily(file, dest, gzipped = kind == "tgz")
                "gz" -> extractGzipSingle(file, dest)
                "7z" -> {
                    val seven = sevenZip() ?: throw IllegalStateException("解压 ${file.extension} 需要本机安装 7z 命令并加入 PATH")
                    extractWith7z(file, dest, password, seven)
                }
                else -> throw IllegalArgumentException("不支持的压缩包格式：.${file.extension}")
            }
            buildString {
                append("已解压 ${result.first} 个文件（共 ${humanSize(result.second)}）\n")
                append("压缩包：${file.name}\n")
                append("目标目录：${dest.absolutePath}")
                val names = result.third
                if (names.isNotEmpty()) {
                    append("\n\n")
                    names.take(30).forEach { append("  ").append(it).append('\n') }
                    if (names.size > 30) append("… 其余 ${names.size - 30} 个文件未列出\n")
                }
            }.trimEnd()
        },
    )

    private fun validateArchiveFile(file: File) {
        if (!file.exists()) throw IllegalArgumentException("压缩包不存在：${file.absolutePath}")
        if (!file.isFile) throw IllegalArgumentException("不是文件：${file.absolutePath}")
    }

    private fun archiveKind(file: File): String {
        val lower = file.name.lowercase()
        return when {
            lower.endsWith(".tar.gz") || lower.endsWith(".tgz") -> "tgz"
            lower.endsWith(".tar") -> "tar"
            lower.endsWith(".gz") -> "gz"
            lower.endsWith(".7z") || lower.endsWith(".rar") || lower.endsWith(".001") -> "7z"
            file.extension.lowercase() in ZIP_EXTS -> "zip"
            else -> {
                // 按魔数猜测：PK -> zip，1F 8B -> gzip
                val head = runCatching { file.inputStream().use { it.readNBytes(4) } }.getOrDefault(ByteArray(0))
                when {
                    head.size >= 2 && head[0] == 0x50.toByte() && head[1] == 0x4B.toByte() -> "zip"
                    head.size >= 2 && head[0] == 0x1F.toByte() && head[1] == 0x8B.toByte() -> "tgz"
                    else -> "unsupported"
                }
            }
        }
    }

    private fun defaultDest(file: File): File {
        val lower = file.name.lowercase()
        val base = when {
            lower.endsWith(".tar.gz") -> file.name.dropLast(7)
            lower.endsWith(".tgz") -> file.name.dropLast(4)
            lower.endsWith(".gz") -> file.name.dropLast(3)
            lower.endsWith(".zip") || lower.endsWith(".jar") || lower.endsWith(".apk") ||
                lower.endsWith(".7z") || lower.endsWith(".rar") || lower.endsWith(".tar") -> file.name.substringBeforeLast('.')
            else -> file.name.substringBeforeLast('.', file.name) + "_extracted"
        }.ifBlank { file.name + "_extracted" }
        return File(file.parentFile ?: File("."), base).absoluteFile
    }

    private fun listEntries(file: File): List<Entry> = when (archiveKind(file)) {
        "zip" -> listZip(file)
        "tar" -> file.inputStream().use { listTar(it) }
        "tgz" -> GZIPInputStream(file.inputStream()).use { listTar(it) }
        "gz" -> listOf(Entry(file.name.removeSuffix(".gz").ifBlank { "data" }, false, -1L))
        "7z" -> {
            val seven = sevenZip() ?: throw IllegalStateException("查看 ${file.extension} 压缩包需要本机安装 7z 命令并加入 PATH")
            listWith7z(file, seven)
        }
        else -> throw IllegalArgumentException("不支持的压缩包格式：${file.name}")
    }

    private fun listZip(file: File): List<Entry> {
        try {
            ZipFile(file).use { zip ->
                val out = ArrayList<Entry>()
                val en = zip.entries()
                while (en.hasMoreElements() && out.size < MAX_ENTRIES + 1) {
                    val e = en.nextElement()
                    out.add(Entry(e.name.replace('\\', '/').trimStart('/'), e.isDirectory, if (e.size >= 0) e.size else -1L))
                }
                return out
            }
        } catch (e: ZipException) {
            val seven = sevenZip() ?: throw IllegalArgumentException("无法读取该 zip（可能已损坏或加密）：${e.message}")
            return listWith7z(file, seven)
        }
    }

    private fun listTar(stream: InputStream): List<Entry> {
        val out = ArrayList<Entry>()
        forEachTarEntry(stream) { header, _, _ ->
            if (out.size < MAX_ENTRIES + 1) {
                out.add(Entry(header.name, header.isDir || header.type == '5', if (header.type == '5') 0L else header.size))
            }
        }
        return out
    }

    private data class TarHeader(val name: String, val size: Long, val type: Char, val isDir: Boolean)

    private fun forEachTarEntry(stream: InputStream, onEntry: (TarHeader, InputStream, Long) -> Unit) {
        var pendingLongName: String? = null
        val headerBuf = ByteArray(512)
        while (true) {
            val n = readFully(stream, headerBuf)
            if (n <= 0) break
            if (n < 512) break
            if (headerBuf.all { it == 0.toByte() }) break
            val rawName = cString(headerBuf, 0, 100)
            val prefix = cString(headerBuf, 345, 155)
            val nameField = if (prefix.isNotEmpty()) "$prefix/$rawName" else rawName
            val size = parseTarSize(headerBuf)
            val type = headerBuf[156].toInt().and(0xFF).toChar()
            if (type == 'L') {
                val data = readLimited(stream, size.coerceAtMost(64 * 1024))
                pendingLongName = String(data, Charsets.UTF_8).trimEnd('\u0000', '\n')
                skipFully(stream, size - data.size.toLong().coerceAtMost(size) + paddingFor(size, data.size))
                continue
            }
            if (type == 'x' || type == 'g') {
                skipFully(stream, size + paddingFor(size, 0))
                continue
            }
            val name = pendingLongName ?: nameField
            pendingLongName = null
            val isDir = type == '5' || name.endsWith("/")
            val header = TarHeader(name.trimStart('/').replace('\\', '/'), size, type, isDir)
            val limited = LimitedInputStream(stream, size)
            try {
                onEntry(header, limited, size)
            } finally {
                limited.drain()
                val padding = (512 - (size % 512)) % 512
                skipFully(stream, padding)
            }
        }
    }

    private fun readFully(input: InputStream, buf: ByteArray): Int {
        var off = 0
        while (off < buf.size) {
            val n = input.read(buf, off, buf.size - off)
            if (n < 0) break
            off += n
        }
        return off
    }

    private fun cString(buf: ByteArray, offset: Int, length: Int): String {
        var end = offset
        val limit = minOf(buf.size, offset + length)
        while (end < limit && buf[end] != 0.toByte()) end++
        return String(buf, offset, end - offset, Charsets.UTF_8).trim()
    }

    private fun parseTarSize(buf: ByteArray): Long {
        if ((buf[124].toInt() and 0x80) != 0) {
            var v = 0L
            for (i in 125 until 136) v = (v shl 8) or (buf[i].toLong() and 0xFF)
            return v
        }
        val s = String(buf, 124, 12, Charsets.US_ASCII).trim { it == ' ' || it == '\u0000' }
        return s.toLongOrNull(8) ?: 0L
    }

    private fun paddingFor(size: Long, read: Int): Long {
        // 单独用于 longname 等小条目：总长度对齐 512，减去已读数据与 size 的差异
        val consumed = if (read > 0) read.toLong() else size
        val used = size.coerceAtLeast(consumed)
        return (512 - (used % 512)) % 512
    }

    private fun skipFully(input: InputStream, count: Long) {
        var remaining = count
        if (remaining <= 0) return
        val buf = ByteArray(8192)
        while (remaining > 0) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
            if (n < 0) break
            remaining -= n
        }
    }

    private fun readLimited(input: InputStream, count: Long): ByteArray {
        val max = count.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val out = ByteArray(max)
        var off = 0
        while (off < max) {
            val n = input.read(out, off, max - off)
            if (n < 0) break
            off += n
        }
        return if (off == max) out else out.copyOf(off)
    }

    private class LimitedInputStream(private val source: InputStream, private var remaining: Long) : InputStream() {
        override fun read(): Int {
            if (remaining <= 0) return -1
            val b = source.read()
            if (b >= 0) remaining--
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (remaining <= 0) return -1
            val toRead = minOf(len.toLong(), remaining).toInt()
            val n = source.read(b, off, toRead)
            if (n > 0) remaining -= n
            return n
        }

        fun drain() {
            if (remaining <= 0) return
            val buf = ByteArray(8192)
            while (remaining > 0) {
                val n = source.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                if (n < 0) break
                remaining -= n
            }
        }
    }

    private fun extractZip(file: File, dest: File): Triple<Int, Long, List<String>> {
        var count = 0
        var total = 0L
        val names = ArrayList<String>()
        val destRoot = dest.canonicalFile
        val destPrefix = destRoot.path + File.separator
        ZipInputStream(BufferedInputStream(file.inputStream())).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val rawName = entry.name.replace('\\', '/')
                val safe = sanitizeEntryName(rawName) ?: throw IllegalArgumentException("压缩包包含不安全的路径，已拒绝解压：$rawName")
                if (entry.isDirectory || rawName.endsWith("/")) {
                    val dir = File(destRoot, safe).canonicalFile
                    if (dir.path != destRoot.path && !dir.path.startsWith(destPrefix)) throw IllegalArgumentException("压缩包包含路径穿越条目：$rawName")
                    dir.mkdirs()
                    continue
                }
                count++
                if (count > MAX_ENTRIES) throw IllegalStateException("压缩包条目数超过限制（$MAX_ENTRIES），已中止（已解压 ${count - 1} 个文件）")
                val outFile = File(destRoot, safe).canonicalFile
                if (!outFile.path.startsWith(destPrefix)) throw IllegalArgumentException("压缩包包含路径穿越条目：$rawName")
                outFile.parentFile?.mkdirs()
                FileOutputStream(outFile).use { out ->
                    val buf = ByteArray(32 * 1024)
                    while (true) {
                        val n = zip.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_TOTAL_BYTES) throw IllegalStateException("解压后总大小超过限制（${humanSize(MAX_TOTAL_BYTES)}），已中止")
                        out.write(buf, 0, n)
                    }
                }
                if (names.size < 200) names.add(safe)
            }
        }
        return Triple(count, total, names)
    }

    private fun extractTarFamily(file: File, dest: File, gzipped: Boolean): Triple<Int, Long, List<String>> {
        var count = 0
        var total = 0L
        val names = ArrayList<String>()
        val destRoot = dest.canonicalFile
        val destPrefix = destRoot.path + File.separator
        val rawStream = file.inputStream()
        val stream: InputStream = if (gzipped) GZIPInputStream(rawStream) else rawStream
        stream.use { input ->
            forEachTarEntry(input) { header, data, size ->
                val rawName = header.name
                val safe = sanitizeEntryName(rawName) ?: throw IllegalArgumentException("压缩包包含不安全的路径，已拒绝解压：$rawName")
                if (header.isDir) {
                    val dir = File(destRoot, safe).canonicalFile
                    if (dir.path != destRoot.path && !dir.path.startsWith(destPrefix)) throw IllegalArgumentException("压缩包包含路径穿越条目：$rawName")
                    dir.mkdirs()
                    return@forEachTarEntry
                }
                if (header.type != '0' && header.type != '\u0000' && header.type != '7') return@forEachTarEntry
                count++
                if (count > MAX_ENTRIES) throw IllegalStateException("压缩包条目数超过限制（$MAX_ENTRIES），已中止")
                val outFile = File(destRoot, safe).canonicalFile
                if (!outFile.path.startsWith(destPrefix)) throw IllegalArgumentException("压缩包包含路径穿越条目：$rawName")
                outFile.parentFile?.mkdirs()
                FileOutputStream(outFile).use { out ->
                    val buf = ByteArray(32 * 1024)
                    while (true) {
                        val n = data.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_TOTAL_BYTES) throw IllegalStateException("解压后总大小超过限制（${humanSize(MAX_TOTAL_BYTES)}），已中止")
                        out.write(buf, 0, n)
                    }
                }
                if (names.size < 200) names.add(safe)
            }
        }
        return Triple(count, total, names)
    }

    private fun extractGzipSingle(file: File, dest: File): Triple<Int, Long, List<String>> {
        val name = file.name.removeSuffix(".gz").ifBlank { "data" }
        val safe = sanitizeEntryName(name) ?: throw IllegalArgumentException("无法确定解压文件名")
        val outFile = File(dest, safe)
        var total = 0L
        GZIPInputStream(BufferedInputStream(file.inputStream())).use { input ->
            FileOutputStream(outFile).use { out ->
                val buf = ByteArray(32 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > MAX_TOTAL_BYTES) throw IllegalStateException("解压后大小超过限制（${humanSize(MAX_TOTAL_BYTES)}），已中止")
                    out.write(buf, 0, n)
                }
            }
        }
        return Triple(1, total, listOf(safe))
    }

    private fun sanitizeEntryName(raw: String): String? {
        val normalized = raw.replace('\\', '/').trimStart('/')
        if (normalized.isEmpty() || normalized.startsWith("/") || Regex("^[A-Za-z]:").containsMatchIn(normalized)) return null
        val parts = normalized.split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.isEmpty() || parts.any { it == ".." }) return null
        return parts.joinToString("/")
    }

    private fun sevenZip(): File? =
        MediaBinaries.find("7z") ?: MediaBinaries.find("7zz") ?: MediaBinaries.find("7za")

    private fun listWith7z(file: File, seven: File): List<Entry> {
        val res = MediaBinaries.run(listOf(seven.absolutePath, "l", "-slt", "-ba", file.absolutePath), timeoutSec = 30, maxStdout = 4_000_000)
        if (res.exitCode != 0) throw IllegalStateException("7z 无法读取压缩包：${res.stderr.take(300).ifBlank { "退出码 ${res.exitCode}" }}")
        val text = res.stdout.toString(Charsets.UTF_8)
        val out = ArrayList<Entry>()
        val archivePath = file.absolutePath
        val blocks = text.split(Regex("(?:\\r?\\n){2,}"))
        for (block in blocks) {
            val map = LinkedHashMap<String, String>()
            for (line in block.lines()) {
                val idx = line.indexOf(" = ")
                if (idx <= 0) continue
                map[line.substring(0, idx).trim()] = line.substring(idx + 3)
            }
            val path = map["Path"]?.trim().orEmpty()
            if (path.isEmpty()) continue
            val type = map["Type"]?.trim().orEmpty()
            if (type.equals("Archive", ignoreCase = true)) continue
            if (File(path).absolutePath == archivePath) continue
            val isDir = map["Folder"]?.trim() == "+" || map["Attributes"]?.trim()?.startsWith("D") == true
            val size = map["Size"]?.trim()?.toLongOrNull() ?: -1L
            out.add(Entry(path.replace('\\', '/').trimStart('/'), isDir, size))
            if (out.size > MAX_ENTRIES) break
        }
        return out
    }

    private fun extractWith7z(file: File, dest: File, password: String?, seven: File): Triple<Int, Long, List<String>> {
        val entries = listWith7z(file, seven)
        if (entries.size > MAX_ENTRIES) throw IllegalStateException("压缩包条目数超过限制（$MAX_ENTRIES），已拒绝解压")
        for (e in entries) {
            if (sanitizeEntryName(e.name) == null) throw IllegalArgumentException("压缩包包含不安全的路径，已拒绝解压：${e.name}")
        }
        val total = entries.sumOf { if (it.isDir) 0L else it.size.coerceAtLeast(0L) }
        if (total > MAX_TOTAL_BYTES) throw IllegalStateException("解压后总大小约 ${humanSize(total)}，超过限制 ${humanSize(MAX_TOTAL_BYTES)}，已拒绝解压")
        val cmd = ArrayList<String>()
        cmd.add(seven.absolutePath)
        cmd.add("x")
        cmd.add("-y")
        cmd.add("-bd")
        if (!password.isNullOrEmpty()) cmd.add("-p$password")
        cmd.add("-o${dest.absolutePath}")
        cmd.add(file.absolutePath)
        val res = MediaBinaries.run(cmd, timeoutSec = 180, maxStdout = 1_000_000)
        if (res.exitCode != 0) throw IllegalStateException("7z 解压失败：${res.stderr.take(300).ifBlank { res.stdout.toString(Charsets.UTF_8).take(300) }}")
        val files = entries.filter { !it.isDir }.map { it.name }
        return Triple(files.size, total, files.take(200))
    }
}


