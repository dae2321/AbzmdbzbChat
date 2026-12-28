package com.abzmdbzb.chat.core.tools

import com.abzmdbzb.chat.core.net.createHttpTransport
import com.abzmdbzb.chat.core.search.BingWebSearchClient
import com.abzmdbzb.chat.core.store.defaultWorkspaceDir
import com.abzmdbzb.chat.core.terminal.PersistentTerminalSession
import com.abzmdbzb.chat.core.terminal.terminateTree
import kotlinx.coroutines.runBlocking
import com.abzmdbzb.chat.model.ToolReceipt
import com.abzmdbzb.chat.model.ToolStatus
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.nio.charset.Charset
import java.util.concurrent.TimeUnit

/** 桌面端 Agent 工具：工作目录文件读写、修改、终端命令、网页抓取、内置浏览器与电脑操控。 */
actual fun platformToolDefs(supplementSearch: () -> Boolean, workspaceDir: () -> String): List<ToolDef> = DesktopTools.build(supplementSearch, workspaceDir)

internal actual suspend fun runToolInterruptibly(action: () -> Result<ToolOutput>): Result<ToolOutput> =
    kotlinx.coroutines.runInterruptible(kotlinx.coroutines.Dispatchers.IO, action)

object DesktopTools {
    private const val MAX_TOOL_OUTPUT = 20_000

    fun build(supplementSearch: () -> Boolean = { false }, workspaceDir: () -> String): List<ToolDef> {
        val terminalSession = PersistentTerminalSession()
        return listOf(
            listDir(workspaceDir),
            readFile(workspaceDir),
            writeFile(workspaceDir),
            replaceInFile(workspaceDir),
            runCommand(workspaceDir),
            terminalRun(workspaceDir, terminalSession),
            webSearch(supplementSearch),
            webFetch(),
            SkillTools.loadSkillDef(workspaceDir),
        ) + MediaTools.build(workspaceDir) + ArchiveTools.build(workspaceDir) + BrowserTools.defs() + ComputerTools.defs()
    }

    private fun baseDir(workspaceDir: () -> String): File =
        File(workspaceDir().ifBlank { defaultWorkspaceDir() }).absoluteFile

    fun resolve(raw: String, base: File): File {
        var s = raw.trim()
        if (s.isEmpty()) s = "."
        if (s == "~" || s.startsWith("~/") || s.startsWith("~\\")) {
            s = System.getProperty("user.home") + s.substring(1)
        }
        val f = File(s)
        val target = if (f.isAbsolute) f else File(base, s)
        return target.toPath().normalize().toFile()
    }

    private fun display(file: File, base: File): String = try {
        val rel = base.toPath().relativize(file.toPath()).toString()
        if (rel.startsWith("..")) file.absolutePath else rel.ifBlank { "." }
    } catch (_: Exception) {
        file.absolutePath
    }

    private fun arg(args: JsonObject, key: String): String? =
        (args[key] as? JsonPrimitive)?.takeIf { it.isString || it.content.isNotBlank() }?.content

    private fun argInt(args: JsonObject, key: String): Int? =
        (args[key] as? JsonPrimitive)?.content?.trim()?.toIntOrNull()

    private fun truncate(text: String, max: Int = MAX_TOOL_OUTPUT): String = truncateToolOutput(text, max)

    private fun humanSize(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "${bytes / 1024} KB"
        else -> String.format("%.1f MB", bytes / 1024.0 / 1024.0)
    }

    private fun listDir(workspaceDir: () -> String) = ToolDef(
        name = "list_dir",
        description = "列出工作目录（或指定目录）下的文件和子目录。相对路径基于当前工作目录，也可用绝对路径。",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("path") {
                    put("type", "string")
                    put("description", "目录路径，留空或 \".\" 表示当前工作目录")
                }
            }
        },
        handler = { args ->
            val base = baseDir(workspaceDir)
            val dir = resolve(arg(args, "path") ?: ".", base)
            if (!dir.exists()) throw IllegalArgumentException("目录不存在：${dir.absolutePath}")
            if (!dir.isDirectory) throw IllegalArgumentException("不是目录：${dir.absolutePath}")
            val entries = (dir.listFiles() ?: throw IllegalArgumentException("无法读取目录：${dir.absolutePath}"))
                .sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))
            if (entries.isEmpty()) {
                "目录 ${display(dir, base)} 为空"
            } else {
                val shown = entries.take(400)
                buildString {
                    append("目录 ${dir.absolutePath}（共 ${entries.size} 项）\n")
                    shown.forEach { f ->
                        if (f.isDirectory) append("[DIR]  ${f.name}/\n")
                        else append("[FILE] ${f.name}  (${humanSize(f.length())})\n")
                    }
                    if (entries.size > shown.size) append("… 其余 ${entries.size - shown.size} 项未显示\n")
                }.trimEnd()
            }
        },
    )

    private fun readFile(workspaceDir: () -> String) = ToolDef(
        name = "read_file",
        description = "读取文本文件内容，返回带行号的文本。可用 start_line / max_lines 分段读取大文件。",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("path") {
                    put("type", "string")
                    put("description", "文件路径（相对工作目录或绝对路径）")
                }
                putJsonObject("start_line") {
                    put("type", "integer")
                    put("description", "起始行号，从 1 开始，默认 1")
                }
                putJsonObject("max_lines") {
                    put("type", "integer")
                    put("description", "最多读取的行数，默认 400，最大 2000")
                }
            }
            putJsonArray("required") { add(JsonPrimitive("path")) }
        },
        handler = { args ->
            val base = baseDir(workspaceDir)
            val rawPath = arg(args, "path") ?: throw IllegalArgumentException("缺少参数 path")
            val file = resolve(rawPath, base)
            if (!file.exists()) throw IllegalArgumentException("文件不存在：${file.absolutePath}")
            if (file.isDirectory) throw IllegalArgumentException("这是目录，请用 list_dir：${file.absolutePath}")
            if (file.length() > 2_000_000L) throw IllegalArgumentException("文件过大（${humanSize(file.length())}），请用 run_command 处理")
            val bytes = file.readBytes()
            if (bytes.take(4096).any { it == 0.toByte() }) throw IllegalArgumentException("看起来是二进制文件，无法按文本读取")
            val allLines = String(bytes, Charsets.UTF_8).lines()
            val start = (argInt(args, "start_line") ?: 1).coerceAtLeast(1)
            val maxLines = (argInt(args, "max_lines") ?: 400).coerceIn(1, 2000)
            if (start > allLines.size) throw IllegalArgumentException("起始行 $start 超出文件总行数 ${allLines.size}")
            val endExclusive = minOf(allLines.size, start - 1 + maxLines)
            val out = buildString {
                append("文件 ${display(file, base)}（共 ${allLines.size} 行，显示第 $start-${endExclusive} 行）\n")
                for (i in start - 1 until endExclusive) {
                    append(i + 1).append('\t').append(allLines[i]).append('\n')
                }
                if (endExclusive < allLines.size) append("… 还有 ${allLines.size - endExclusive} 行未显示")
            }.trimEnd()
            truncate(out)
        },
    )

    private fun writeFile(workspaceDir: () -> String) = ToolDef(
        name = "write_file",
        description = "创建或覆盖写入文本文件（UTF-8），会自动创建父目录。执行前需要用户确认。",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("path") {
                    put("type", "string")
                    put("description", "文件路径（相对工作目录或绝对路径）")
                }
                putJsonObject("content") {
                    put("type", "string")
                    put("description", "要写入的完整文本内容")
                }
            }
            putJsonArray("required") {
                add(JsonPrimitive("path"))
                add(JsonPrimitive("content"))
            }
        },
        requiresApproval = true,
        richHandler = { args ->
            val base = baseDir(workspaceDir)
            val rawPath = arg(args, "path") ?: throw IllegalArgumentException("缺少参数 path")
            val content = arg(args, "content") ?: throw IllegalArgumentException("缺少参数 content")
            val file = resolve(rawPath, base)
            if (file.isDirectory) throw IllegalArgumentException("目标是目录，无法写入：${file.absolutePath}")
            val before = if (file.isFile) file.readText(Charsets.UTF_8) else null
            file.parentFile?.mkdirs()
            file.writeText(content, Charsets.UTF_8)
            check(file.readText(Charsets.UTF_8) == content) { "写入后内容不一致，请核对文件：${file.absolutePath}" }
            ToolOutput(
                receipt = ToolReceipt(ToolStatus.SUCCESS),
                text = "已写入 ${display(file, base)}（${content.length} 字符，${file.length()} 字节）",
                fileChanges = listOf(FileDiff.create(display(file, base), file.absolutePath, before, content)),
            )
        },
    )

    private fun replaceInFile(workspaceDir: () -> String) = ToolDef(
        name = "replace_in_file",
        description = "在文本文件中把指定文本替换为新文本（替换所有匹配项）。old_text 必须与文件内容完全一致（含空白）。执行前需要用户确认。",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("path") {
                    put("type", "string")
                    put("description", "文件路径")
                }
                putJsonObject("old_text") {
                    put("type", "string")
                    put("description", "要被替换的原文（精确匹配）")
                }
                putJsonObject("new_text") {
                    put("type", "string")
                    put("description", "替换后的新文本")
                }
            }
            putJsonArray("required") {
                add(JsonPrimitive("path"))
                add(JsonPrimitive("old_text"))
                add(JsonPrimitive("new_text"))
            }
        },
        requiresApproval = true,
        richHandler = { args ->
            val base = baseDir(workspaceDir)
            val rawPath = arg(args, "path") ?: throw IllegalArgumentException("缺少参数 path")
            val oldText = arg(args, "old_text") ?: throw IllegalArgumentException("缺少参数 old_text")
            val newText = arg(args, "new_text") ?: throw IllegalArgumentException("缺少参数 new_text")
            if (oldText.isEmpty()) throw IllegalArgumentException("old_text 不能为空")
            val file = resolve(rawPath, base)
            if (!file.exists()) throw IllegalArgumentException("文件不存在：${file.absolutePath}")
            if (file.isDirectory) throw IllegalArgumentException("这是目录，无法替换：${file.absolutePath}")
            val text = file.readText(Charsets.UTF_8)
            var count = 0
            var index = text.indexOf(oldText)
            while (index >= 0) {
                count++
                index = text.indexOf(oldText, index + oldText.length)
            }
            if (count == 0) throw IllegalArgumentException("文件中未找到要替换的文本（需要精确匹配，含空格与换行）")
            val replaced = text.replace(oldText, newText)
            file.writeText(replaced, Charsets.UTF_8)
            check(file.readText(Charsets.UTF_8) == replaced) { "写入后内容不一致，请核对文件：${file.absolutePath}" }
            ToolOutput(
                receipt = ToolReceipt(ToolStatus.SUCCESS),
                text = "已在 ${display(file, base)} 中替换 $count 处",
                fileChanges = listOf(FileDiff.create(display(file, base), file.absolutePath, text, replaced)),
            )
        },
    )

    private fun runCommand(workspaceDir: () -> String) = ToolDef(
        name = "run_command",
        description = "在终端执行命令并返回输出（Windows 下为 cmd.exe 命令，默认超时 60 秒）。执行前需要用户确认。",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("command") {
                    put("type", "string")
                    put("description", "要执行的完整命令，例如 dir 或 python --version")
                }
                putJsonObject("working_dir") {
                    put("type", "string")
                    put("description", "可选，命令执行的目录，默认当前工作目录")
                }
                putJsonObject("timeout_sec") {
                    put("type", "integer")
                    put("minimum", 1)
                    put("maximum", 300)
                    put("description", "超时秒数，默认 60，最大 300")
                }
            }
            putJsonArray("required") { add(JsonPrimitive("command")) }
        },
        requiresApproval = true,
        richHandler = { args ->
            val base = baseDir(workspaceDir)
            val command = arg(args, "command")?.trim().orEmpty()
            if (command.isEmpty()) throw IllegalArgumentException("缺少参数 command")
            val cwd = resolve(arg(args, "working_dir") ?: ".", base)
            if (!cwd.isDirectory) throw IllegalArgumentException("工作目录不存在：${cwd.absolutePath}")
            val timeoutSec = (argInt(args, "timeout_sec") ?: 60).coerceIn(1, 300)
            val isWindows = System.getProperty("os.name").lowercase().contains("win")
            val pb = if (isWindows) {
                ProcessBuilder("cmd.exe", "/D", "/c", "chcp 65001>nul & $command")
            } else {
                ProcessBuilder("sh", "-c", command)
            }
            pb.directory(cwd)
            pb.redirectErrorStream(true)
            val proc = try {
                pb.start()
            } catch (e: Exception) {
                throw IllegalStateException("无法启动命令：${e.message}")
            }
            val out = StringBuilder()
            var truncated = false
            val reader = Thread {
                try {
                    proc.inputStream.bufferedReader(Charsets.UTF_8).use { br ->
                        val buf = CharArray(4096)
                        while (true) {
                            val n = br.read(buf)
                            if (n < 0) break
                            synchronized(out) {
                                out.append(buf, 0, n)
                                if (out.length > MAX_TOOL_OUTPUT) {
                                    out.delete(12_000, out.length - 7000)
                                    truncated = true
                                }
                            }
                        }
                    }
                } catch (_: java.io.IOException) {
                    synchronized(out) { truncated = true }
                }
            }.apply { isDaemon = true; start() }
            try {
                proc.outputStream.close()
                val finished = proc.waitFor(timeoutSec.toLong(), TimeUnit.SECONDS)
                if (!finished) proc.terminateTree()
                reader.join(1500)
                val exit = if (finished) proc.exitValue() else null
                val status = when (exit) {
                    null -> ToolStatus.TIMED_OUT
                    0 -> ToolStatus.SUCCESS
                    else -> ToolStatus.FAILED
                }
                synchronized(out) {
                    if (reader.isAlive) truncated = true
                    if (truncated) out.insert(minOf(out.length, 12_000), "\n…（输出已截断）\n")
                    ToolOutput(
                        text = buildString {
                            if (finished) append("退出码: $exit") else append("命令超过 ${timeoutSec}s 超时，已请求终止")
                            append("\n工作目录: ").append(cwd.absolutePath)
                            append("\n").append(out.toString().trim().ifEmpty { "(无输出)" })
                        },
                        receipt = ToolReceipt(status, exit, truncated),
                    )
                }
            } finally {
                if (proc.isAlive) proc.terminateTree()
                if (reader.isAlive) runCatching { proc.inputStream.close() }
            }
        },
    )

    private fun terminalRun(workspaceDir: () -> String, session: PersistentTerminalSession) = ToolDef(
        name = "terminal_run",
        description = "在客户端内置的持久终端中执行命令（与顶栏「终端」面板同类的本机 shell），会保留 cd、环境变量、已启动进程等会话状态，适合连续构建、测试与脚本操作。执行前需要用户确认。",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("command") {
                    put("type", "string")
                    put("description", "要执行的完整命令，例如 npm test 或 git status")
                }
                putJsonObject("working_dir") {
                    put("type", "string")
                    put("description", "可选，终端会话的工作目录；切换目录会重建终端，默认当前工作区")
                }
                putJsonObject("timeout_sec") {
                    put("type", "integer")
                    put("minimum", 1)
                    put("maximum", 300)
                    put("description", "超时秒数，默认 60，最大 300")
                }
            }
            putJsonArray("required") { add(JsonPrimitive("command")) }
        },
        requiresApproval = true,
        richHandler = { args ->
            val base = baseDir(workspaceDir)
            val command = arg(args, "command")?.trim().orEmpty()
            if (command.isEmpty()) throw IllegalArgumentException("缺少参数 command")
            val cwd = resolve(arg(args, "working_dir") ?: ".", base)
            if (!cwd.isDirectory) throw IllegalArgumentException("工作目录不存在：${cwd.absolutePath}")
            val timeoutSec = (argInt(args, "timeout_sec") ?: 60).coerceIn(1, 300)
            session.runOutput(command, cwd.absolutePath, timeoutSec)
        },
    )

    private fun webSearch(supplementSearch: () -> Boolean) = ToolDef(
        name = "web_search",
        description = "联网搜索实时信息：返回标题、链接和摘要。遇到最新新闻、版本、价格、赛事、天气、文档更新等不确定或时效性信息时先调用本工具；可换关键词多次搜索，需要细节时再用 web_fetch 打开具体网页。",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("query") {
                    put("type", "string")
                    put("description", "搜索关键词，尽量简短具体（例如「DeepSeek V4 发布」「Kotlin 最新版本」）")
                }
                putJsonObject("max_results") {
                    put("type", "integer")
                    put("description", "返回结果数量，默认 5，范围 1-10")
                }
            }
            putJsonArray("required") { add(JsonPrimitive("query")) }
        },
        handler = { args ->
            val q = arg(args, "query")?.trim().orEmpty()
            if (q.isEmpty()) throw IllegalArgumentException("缺少参数 query")
            val max = (argInt(args, "max_results") ?: 5).coerceIn(1, 10)
            val results = runBlocking { BingWebSearchClient(createHttpTransport()).search(q, max, supplementSearch()) }
            if (results.isEmpty()) {
                "没有搜索到与「$q」相关的结果。请尝试更换更短、更具体的关键词，或直接用 web_fetch 打开已知网址。"
            } else {
                buildString {
                    append("搜索「$q」的结果（共 ${results.size} 条）：\n")
                    results.forEachIndexed { i, r ->
                        append("${i + 1}. ${r.title}\n")
                        append("   链接：${r.url}\n")
                        if (r.snippet.isNotBlank()) append("   摘要：${r.snippet}\n")
                    }
                }
            }
        },
    )

    private fun webFetch() = ToolDef(
        name = "web_fetch",
        description = "抓取一个网页或 HTTP 接口的内容，返回纯文本（HTML 会去除标签和脚本）。适合查阅网页资料或调用 GET 接口。",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("url") {
                    put("type", "string")
                    put("description", "完整的 http:// 或 https:// 地址")
                }
                putJsonObject("max_chars") {
                    put("type", "integer")
                    put("description", "返回的最大字符数，默认 6000，最大 20000")
                }
            }
            putJsonArray("required") { add(JsonPrimitive("url")) }
        },
        handler = { args ->
            val rawUrl = arg(args, "url")?.trim().orEmpty()
            if (rawUrl.isEmpty()) throw IllegalArgumentException("缺少参数 url")
            val uri = try {
                URI(rawUrl)
            } catch (e: Exception) {
                throw IllegalArgumentException("URL 格式无效：$rawUrl")
            }
            val scheme = uri.scheme?.lowercase()
            if (scheme != "http" && scheme != "https") throw IllegalArgumentException("只支持 http:// 或 https:// 地址")
            val maxChars = (argInt(args, "max_chars") ?: 6000).coerceIn(500, 20_000)
            val conn = uri.toURL().openConnection() as HttpURLConnection
            try {
                conn.requestMethod = "GET"
                conn.connectTimeout = 15_000
                conn.readTimeout = 20_000
                conn.instanceFollowRedirects = true
                conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) YunRuan/1.0")
                conn.setRequestProperty("Accept", "text/html,application/json,text/plain,*/*")
                val code = conn.responseCode
                if (code !in 200..299) {
                    val errText = runCatching { conn.errorStream?.use { String(it.readNBytes(2000), Charsets.UTF_8) } }.getOrNull().orEmpty()
                    throw IllegalStateException("HTTP $code ${errText.take(300)}".trim())
                }
                val contentType = conn.contentType ?: ""
                val charset = Regex("charset=([^;\\s]+)", RegexOption.IGNORE_CASE).find(contentType)?.groupValues?.get(1)
                    ?.let { runCatching { Charset.forName(it.trim('"', '\'')) }.getOrNull() } ?: Charsets.UTF_8
                val bytes = conn.inputStream.use { it.readNBytes(300_000) }
                val raw = String(bytes, charset)
                val body = if (contentType.contains("html", ignoreCase = true)) stripHtml(raw) else raw
                val clipped = if (body.length <= maxChars) body else body.take(maxChars) + "\n…（内容过长已截断）"
                "URL: $rawUrl\nHTTP $code  Content-Type: $contentType\n\n$clipped"
            } finally {
                conn.disconnect()
            }
        },
    )

    fun stripHtml(html: String): String {
        val cleaned = html.replace(Regex("""(?is)<(nav|aside|footer|svg|template)\b[^>]*>.*?</\1\s*>"""), " ")
        val main = Regex("""(?is)<main\b[^>]*>(.*?)</main\s*>""").find(cleaned)?.groupValues?.get(1)
        var s = (main?.takeIf { it.isNotBlank() } ?: cleaned).replace(Regex("(?is)<script[^>]*>.*?</script>"), " ")
            .replace(Regex("(?is)<style[^>]*>.*?</style>"), " ")
            .replace(Regex("(?is)<noscript[^>]*>.*?</noscript>"), " ")
            .replace(Regex("(?i)<br\\s*/?>"), "\n")
            .replace(Regex("(?i)</(p|div|li|h[1-6]|tr|section|article|header|footer|blockquote|pre)\\s*>"), "\n")
            .replace(Regex("(?s)<[^>]+>"), " ")
        s = s.replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&#x27;", "'")
        return s.lines()
            .map { it.replace(Regex("[ \\t\\x0B\\f\\r]+"), " ").trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
            .replace(Regex("\\n{3,}"), "\n\n")
    }
}