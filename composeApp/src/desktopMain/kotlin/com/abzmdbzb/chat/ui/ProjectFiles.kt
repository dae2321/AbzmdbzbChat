package com.abzmdbzb.chat.ui

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes

internal data class ProjectEntry(val path: String, val directory: Boolean, val line: Int = 0, val snippet: String = "")
internal data class ProjectMatches(val entries: List<ProjectEntry>, val limited: Boolean = false)

internal data class ProjectText(val path: String, val lines: List<String>) {
    fun reference(start: Int, end: Int): String {
        require(start in 1..lines.size && end in start..lines.size) { "请选择文件内连续的行" }
        require(end - start < 300) { "一次最多引用 300 行" }
        val value = lines.subList(start - 1, end).joinToString("\n")
        require(value.length <= 16_000) { "引用超过 16,000 个字符，请缩小范围" }
        val fence = "`".repeat(maxOf(3, (Regex("`+").findAll(value).maxOfOrNull { it.value.length } ?: 0) + 1))
        return "$path:L$start" + (if (start == end) "" else "-L$end") + "\n$fence\n$value\n$fence"
    }
}

internal class ProjectFiles(directory: String) {
    private val root = Path.of(directory).also { require(directory.isNotBlank() && it.isAbsolute) { "请先打开本地项目" } }
        .toRealPath().also { require(Files.isDirectory(it)) { "项目目录不存在" } }
    private val hidden = setOf(".git", ".svn", ".hg", ".gradle", ".kotlin", ".idea", ".ssh", ".aws", ".gnupg",
        ".env", ".npmrc", ".netrc", ".pypirc", "local.properties", "gradle-cache", "node_modules", "__pycache__",
        "id_rsa", "id_ed25519", "build", "dist", ".next", "target")
    private val privateExtensions = setOf("pem", "key", "p12", "pfx", "jks", "keystore", "kdbx")

    private fun visible(name: String): Boolean {
        val key = name.lowercase()
        return key !in hidden && !key.startsWith(".env.") && key.substringAfterLast('.', "") !in privateExtensions &&
            name.none { it == ':' || it.isISOControl() } && name.trimEnd(' ', '.') == name
    }

    private fun checked(relative: String): Path {
        if (relative.isEmpty()) return root
        val path = Path.of(relative)
        require(!path.isAbsolute && path.root == null) { "只允许引用当前项目的相对路径" }
        var next = root
        for (part in path) {
            require(visible(part.toString())) { "该路径不参与项目预览" }
            next = next.resolve(part)
            val attrs = Files.readAttributes(next, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            require(!attrs.isSymbolicLink && !attrs.isOther && (attrs.isDirectory || attrs.isRegularFile)) { "不预览链接和特殊文件" }
        }
        return next.toRealPath().also { require(it.startsWith(root)) { "文件超出当前项目" } }
    }

    fun children(relative: String): ProjectMatches {
        val parent = checked(relative)
        val items = ArrayList<ProjectEntry>()
        var limited = false
        Files.newDirectoryStream(parent).use { stream ->
            for (file in stream) {
                if (!visible(file.fileName.toString())) continue
                if (items.size >= 1500) { limited = true; break }
                val a = try { Files.readAttributes(file, BasicFileAttributes::class.java, NOFOLLOW_LINKS) }
                    catch (_: java.io.IOException) { continue }
                if (a.isOther || a.isSymbolicLink || !(a.isDirectory || a.isRegularFile)) continue
                items += ProjectEntry(root.relativize(file).joinToString("/"), a.isDirectory)
            }
        }
        return ProjectMatches(items.sortedWith(compareBy({ !it.directory }, { it.path.lowercase() })), limited)
    }

    fun read(relative: String): ProjectText {
        val path = checked(relative)
        val limit = 1024 * 1024
        require(Files.isRegularFile(path, NOFOLLOW_LINKS)) { "请选择文本文件" }
        require(Files.size(path) <= limit) { "文件超过 1 MB，无法预览" }
        val bytes = Files.newInputStream(path, NOFOLLOW_LINKS).use { it.readNBytes(limit + 1) }
        require(bytes.size <= limit && bytes.none { it == 0.toByte() }) { "不支持预览二进制或过大的文件" }
        val value = try { bytes.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF") }
            catch (_: java.nio.charset.CharacterCodingException) { throw IllegalArgumentException("仅支持 UTF-8 文本") }
        val lines = value.lineSequence().take(20_001).toList()
        require(lines.size <= 20_000 && lines.all { it.length <= 32_000 }) { "文件行数或单行长度超出预览范围" }
        return ProjectText(relative, if (lines.size > 1 && lines.last().isEmpty()) lines.dropLast(1) else lines)
    }

    fun search(input: String, contents: Boolean, check: () -> Unit = {}): ProjectMatches {
        val query = input.trim()
        if (query.isEmpty()) return children("")
        val todo = ArrayDeque<String>()
        todo.add("")
        val found = ArrayList<ProjectEntry>()
        var visited = 0
        var remaining = 32L * 1024 * 1024
        var partial = false
        while (todo.isNotEmpty()) {
            check()
            val next = todo.removeFirst()
            val folder = try { children(next) } catch (e: Exception) {
                if (next.isEmpty()) throw e
                partial = true
                continue
            }
            partial = partial || folder.limited
            for (entry in folder.entries) {
                check()
                if (++visited > 12_000) return ProjectMatches(found, true)
                if (entry.directory) todo.addLast(entry.path)
                if (!contents) {
                    if (entry.path.contains(query, ignoreCase = true)) found += entry
                } else if (!entry.directory) {
                    val text = try {
                        val length = Files.size(checked(entry.path))
                        if (length > 1024 * 1024) continue
                        remaining -= length
                        if (remaining < 0) return ProjectMatches(found, true)
                        read(entry.path)
                    } catch (_: java.io.IOException) { continue }
                    catch (_: IllegalArgumentException) { continue }
                    for ((index, line) in text.lines.withIndex()) {
                        val at = line.indexOf(query, ignoreCase = true)
                        if (at < 0) continue
                        val start = (at - 48).coerceAtLeast(0)
                        found += entry.copy(line = index + 1, snippet = line.drop(start).take(155).trim())
                        if (found.size >= 200) return ProjectMatches(found, true)
                    }
                }
                if (found.size >= 200) return ProjectMatches(found, true)
            }
        }
        return ProjectMatches(found, partial)
    }
}
