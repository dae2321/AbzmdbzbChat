package com.abzmdbzb.chat.core.index

import java.io.File
import java.nio.file.Files

internal actual fun platformScanCodebaseFiles(
    root: String,
    maxFiles: Int,
    maxFileBytes: Long,
): List<CodeSourceFile> {
    val rootPath = runCatching { File(root).canonicalFile.toPath() }.getOrElse { return emptyList() }
    val rootFile = rootPath.toFile()
    if (!rootFile.isDirectory) return emptyList()

    val excludedDirs = setOf(
        "build", "dist", "out", "target", "node_modules", "coverage", "pods",
        "__pycache__", "venv", "deriveddata", ".gradle", ".next", ".nuxt", ".cache",
    )
    val excludedNames = setOf(
        "package-lock.json", "pnpm-lock.yaml", "yarn.lock", "poetry.lock", "uv.lock",
        "cargo.lock", "composer.lock", "gemfile.lock", "pubspec.lock", "package.resolved",
    )
    val excludedExts = setOf(
        "png", "jpg", "jpeg", "gif", "webp", "bmp", "ico", "svg", "tif", "tiff",
        "mp4", "webm", "mov", "avi", "mp3", "wav", "flac", "ogg", "m4a",
        "otf", "ttf", "woff", "woff2", "eot", "pdf", "zip", "7z", "tar", "gz", "bz2", "xz", "rar",
        "jar", "war", "aar", "apk", "ipa", "class", "dex", "so", "dll", "dylib", "exe", "bin",
        "db", "sqlite", "sqlite3", "keystore", "jks", "pem", "p12", "pfx", "key", "cer", "crt", "p12",
        "lock", "map",
    )
    val allowedExts = setOf(
        "kt", "kts", "java", "c", "h", "cpp", "cc", "cxx", "hpp", "cs", "go", "rs", "py", "pyi",
        "rb", "js", "jsx", "ts", "tsx", "mjs", "cjs", "vue", "svelte", "swift", "scala", "php",
        "pl", "lua", "r", "dart", "groovy", "sh", "bash", "zsh", "ps1", "bat", "cmd",
        "sql", "html", "htm", "css", "scss", "less", "xml", "json", "json5", "yaml", "yml",
        "toml", "ini", "gradle", "properties", "md", "mdx", "txt", "csv", "proto", "cmake",
    )
    val allowedNames = setOf("dockerfile", "makefile", "cmakelists.txt", "jenkinsfile", "rakefile", "gemfile")

    fun eligible(file: File): Boolean {
        val name = file.name
        if (name.startsWith(".") || name.lowercase() in excludedNames) return false
        val lower = name.lowercase()
        if (lower.endsWith(".min.js") || lower.endsWith(".min.css")) return false
        if (lower in allowedNames) return true
        val ext = lower.substringAfterLast('.', "")
        return ext !in excludedExts && ext in allowedExts
    }

    val out = ArrayList<CodeSourceFile>()
    val stack = ArrayList<Pair<File, Int>>()
    stack += rootFile to 0
    var visitedDirs = 0
    while (stack.isNotEmpty() && out.size < maxFiles && visitedDirs < 20_000) {
        val (dir, depth) = stack.removeAt(stack.lastIndex)
        if (depth > 18) continue
        visitedDirs++
        val children = dir.listFiles()?.sortedBy { it.name } ?: continue
        for (f in children) {
            if (out.size >= maxFiles) break
            runCatching {
                if (Files.isSymbolicLink(f.toPath())) return@runCatching
                if (f.isDirectory) {
                    val dname = f.name.lowercase()
                    if (!f.name.startsWith(".") && dname !in excludedDirs && depth < 18) {
                        stack += f to (depth + 1)
                    }
                } else if (eligible(f)) {
                    val size = f.length()
                    if (size <= 0L || size > maxFileBytes) return@runCatching
                    val bytes = f.readBytes()
                    val probeLen = minOf(bytes.size, 8192)
                    for (i in 0 until probeLen) if (bytes[i].toInt() == 0) return@runCatching
                    val text = String(bytes, Charsets.UTF_8)
                    if ('\u0000' in text.take(8192)) return@runCatching
                    val rel = rootPath.relativize(f.canonicalFile.toPath()).toString().replace('\\', '/')
                    if (!rel.startsWith("..")) out += CodeSourceFile(rel, text)
                }
            }
        }
    }
    return out.sortedBy { it.relativePath }
}
