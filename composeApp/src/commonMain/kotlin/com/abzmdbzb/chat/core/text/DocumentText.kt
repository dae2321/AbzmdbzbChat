package com.abzmdbzb.chat.core.text

/** PDF 文本提取结果；pageCount 为总页数，扫描版 PDF 的 text 可能为空。 */
data class ExtractedPdf(val pageCount: Int = 0, val text: String = "")

/** 识别到的文档提取结果。kind: text / html / docx / pptx / xlsx / pdf / pdf-scan */
data class ExtractedDocument(
    val kind: String,
    val text: String,
    val meta: String = "",
    val truncated: Boolean = false,
)

/** 读取 zip 内的文本/XML 条目，供 docx/pptx/xlsx 解析与附件读取共用。 */
expect fun unzipEntries(
    bytes: ByteArray,
    maxEntries: Int = 3000,
    maxTotalBytes: Long = 80_000_000L,
): Map<String, ByteArray>

/** 解码纯文本字节：支持 UTF-8 / UTF-16 BOM，非法 UTF-8 时按 GB18030 回退。 */
expect fun decodePlainText(bytes: ByteArray): String

/** 用平台 PDF 库提取指定页范围的文本（1 起始，endPage 超出总页数时自动截断）。 */
expect fun extractPdfText(bytes: ByteArray, startPage: Int = 1, endPage: Int = Int.MAX_VALUE): ExtractedPdf

/** 跨平台文档文本提取器：桌面端与移动端附件、Agent 文档工具共用。 */
object DocumentTextExtractor {
    private val TEXT_EXTS = setOf(
        "txt", "md", "markdown", "json", "jsonc", "yaml", "yml", "xml", "css", "scss", "less",
        "js", "jsx", "mjs", "cjs", "ts", "tsx", "vue", "svelte", "kt", "kts", "java", "gradle", "groovy",
        "py", "go", "rs", "c", "h", "cc", "cpp", "hpp", "cs", "rb", "php", "swift", "dart", "lua", "r",
        "sh", "bash", "zsh", "fish", "ps1", "bat", "cmd", "sql", "csv", "tsv", "ini", "toml", "cfg", "conf",
        "env", "properties", "log", "gitignore", "dockerignore", "editorconfig", "tex", "proto", "graphql",
        "srt", "vtt", "ass", "lrc",
    )
    private val TEXT_FILE_NAMES = setOf("dockerfile", "makefile", "cmakelists.txt", "readme", "license", "agents.md", "claude.md")
    private val HTML_EXTS = setOf("html", "htm", "xhtml")

    fun isTextLike(name: String, bytes: ByteArray): Boolean {
        val lower = name.lowercase()
        val ext = lower.substringAfterLast('.', "")
        if (ext in TEXT_EXTS || ext in HTML_EXTS || lower in TEXT_FILE_NAMES) return true
        if (bytes.isEmpty()) return false
        val head = bytes.take(minOf(bytes.size, 4096))
        if (head.any { it == 0.toByte() }) return false
        if (head.any { val v = it.toInt() and 0xFF; v < 0x20 && v != 9 && v != 10 && v != 12 && v != 13 }) return false
        val decoded = runCatching { decodePlainText(bytes.copyOf(minOf(bytes.size, 4096))) }.getOrNull() ?: return false
        return decoded.none { it == '\uFFFD' }
    }

    /** 支持扩展名或按内容判定；不支持的二进制类型返回 null。 */
    fun extract(name: String, bytes: ByteArray, maxChars: Int = 40_000): ExtractedDocument? {
        val lower = name.lowercase()
        val ext = lower.substringAfterLast('.', "")
        val limit = maxChars.coerceIn(200, 200_000)
        fun clip(text: String, kind: String, meta: String = ""): ExtractedDocument {
            val truncated = text.length > limit
            return ExtractedDocument(kind, if (truncated) text.take(limit) else text, meta, truncated)
        }
        try {
            when (ext) {
                "pdf" -> {
                    val pdf = extractPdfText(bytes)
                    val clean = pdf.text.trim()
                    if (pdf.pageCount == 0) return null
                    return clip(clean, if (clean.isEmpty()) "pdf-scan" else "pdf", "共 ${pdf.pageCount} 页")
                }
                "docx" -> {
                    val zip = unzipEntries(bytes)
                    val xml = zip["word/document.xml"]?.decodeToString() ?: return null
                    val text = xmlDocumentXmlToText(xml)
                    val paragraphs = text.lines().count { it.isNotBlank() }
                    return clip(text, "docx", "约 $paragraphs 段")
                }
                "pptx" -> {
                    val zip = unzipEntries(bytes)
                    val slides = zip.entries.filter { it.key.matches(Regex("^ppt/slides/slide\\d+\\.xml$")) }
                        .sortedBy { it.key.substringAfter("slide").substringBefore(".").toIntOrNull() ?: 0 }
                    if (slides.isEmpty()) return null
                    val text = buildString {
                        slides.forEachIndexed { i, e ->
                            if (i > 0) append("\n\n")
                            append("--- 第 ${i + 1} 页 ---\n")
                            append(xmlDocumentXmlToText(e.value.decodeToString()))
                        }
                    }
                    return clip(text.trim(), "pptx", "共 ${slides.size} 页")
                }
                "xlsx" -> {
                    val zip = unzipEntries(bytes)
                    val shared = parseSharedStrings(zip["xl/sharedStrings.xml"]?.decodeToString().orEmpty())
                    val sheets = zip.entries.filter { it.key.matches(Regex("^xl/worksheets/sheet\\d+\\.xml$")) }
                        .sortedBy { it.key.substringAfter("sheet").substringBefore(".").toIntOrNull() ?: 0 }
                    if (sheets.isEmpty()) return null
                    val builder = StringBuilder()
                    sheets.forEachIndexed { i, e ->
                        if (i > 0) builder.append("\n\n")
                        builder.append("--- 工作表 ${i + 1} ---\n")
                        builder.append(parseSheetXml(e.value.decodeToString(), shared, limit * 2))
                        if (builder.length > limit * 3) return clip(builder.toString().trim(), "xlsx", "共 ${sheets.size} 个工作表")
                    }
                    return clip(builder.toString().trim(), "xlsx", "共 ${sheets.size} 个工作表")
                }
                "html", "htm", "xhtml" -> return clip(stripHtmlTags(decodePlainText(bytes)), "html")
            }
            if (ext in TEXT_EXTS || lower in TEXT_FILE_NAMES || isTextLike(name, bytes)) {
                return clip(decodePlainText(bytes), "text")
            }
        } catch (_: Throwable) {
            return null
        }
        return null
    }

    fun extractAttribute(attrs: String, key: String): String? {
        val m = Regex("""(?:^|\s)$key\s*=\s*["']([^"']*)["']""").find(attrs) ?: return null
        return m.groupValues[1]
    }

    private fun xmlDocumentXmlToText(xml: String): String {
        if (xml.isEmpty()) return ""
        var s = xml
            .replace(Regex("(?s)<w:instrText[^>]*>.*?</w:instrText>"), "")
            .replace(Regex("(?s)<w:delText[^>]*>.*?</w:delText>"), "")
            .replace(Regex("<(?:w:tab|a:tab)\\s*/>"), "\t")
            .replace(Regex("<(?:w:br|a:br)\\s*/>"), "\n")
            .replace(Regex("</w:tc>"), "\t")
            .replace(Regex("</w:tr>"), "\n")
            .replace(Regex("</(?:w:p|a:p|text:p|dc:title)>"), "\n")
            .replace(Regex("<[^>]+>"), "")
        s = decodeXmlEntities(s)
        val lines = s.lines().map { it.replace(Regex("[ \\t]+\\t"), "\t").trimEnd() }
        val out = ArrayList<String>(lines.size)
        var blank = 0
        for (line in lines) {
            if (line.isBlank()) {
                blank++
                if (blank <= 1 && out.isNotEmpty()) out.add("")
            } else {
                blank = 0
                out.add(line)
            }
        }
        return out.joinToString("\n").trim()
    }

    private fun parseSharedStrings(xml: String): List<String> {
        if (xml.isBlank()) return emptyList()
        return Regex("(?s)<si[^>]*>(.*?)</si>").findAll(xml).map { m ->
            Regex("(?s)<t[^>]*>(.*?)</t>").findAll(m.groupValues[1])
                .joinToString("") { decodeXmlEntities(it.groupValues[1]) }
        }.toList()
    }

    private fun parseSheetXml(xml: String, shared: List<String>, maxChars: Int): String {
        val out = StringBuilder()
        val rows = Regex("(?s)<row[^>]*>(.*?)</row>").findAll(xml)
        for (row in rows) {
            val cells = Regex("(?s)<c([^>]*)>(.*?)</c>").findAll(row.groupValues[1])
            val values = ArrayList<String>()
            for (cell in cells) {
                val attrs = cell.groupValues[1]
                val body = cell.groupValues[2]
                val type = extractAttribute(attrs, "t")
                val raw = when {
                    type == "inlineStr" -> Regex("(?s)<t[^>]*>(.*?)</t>").find(body)?.groupValues?.get(1).orEmpty()
                    type == "s" -> Regex("(?s)<v[^>]*>(.*?)</v>", RegexOption.IGNORE_CASE).find(body)?.groupValues?.get(1)
                        ?.trim()?.toIntOrNull()?.let { shared.getOrNull(it) }.orEmpty()
                    else -> Regex("(?s)<v[^>]*>(.*?)</v>", RegexOption.IGNORE_CASE).find(body)?.groupValues?.get(1).orEmpty()
                }
                values.add(decodeXmlEntities(raw).replace('\n', ' ').replace('\t', ' '))
            }
            val line = values.joinToString("\t").trimEnd()
            if (line.isNotBlank()) out.append(line).append('\n')
            if (out.length >= maxChars) break
        }
        return out.toString().trimEnd()
    }

    fun stripHtmlTags(html: String): String {
        var s = html.replace(Regex("(?is)<script[^>]*>.*?</script>"), " ")
            .replace(Regex("(?is)<style[^>]*>.*?</style>"), " ")
            .replace(Regex("(?is)<noscript[^>]*>.*?</noscript>"), " ")
            .replace(Regex("(?i)<br\\s*/?>"), "\n")
            .replace(Regex("(?i)</(p|div|li|h[1-6]|tr|section|article|header|footer|blockquote|pre)\\s*>"), "\n")
            .replace(Regex("(?i)</t[dh]\\s*>"), "\t")
            .replace(Regex("(?s)<[^>]+>"), " ")
        s = decodeXmlEntities(s)
        return s.lines().map { it.replace(Regex("[ \\t]+"), " ").trim() }
            .filter { it.isNotEmpty() }.joinToString("\n")
    }

    fun decodeXmlEntities(s: String): String {
        if (!s.contains('&')) return s
        var out = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
            .replace("&apos;", "'").replace("&nbsp;", " ")
        out = Regex("&#x([0-9a-fA-F]+);").replace(out) { m ->
            val cp = m.groupValues[1].toIntOrNull(16) ?: return@replace m.value
            codePointString(cp) ?: m.value
        }
        out = Regex("&#(\\d+);").replace(out) { m ->
            val cp = m.groupValues[1].toIntOrNull() ?: return@replace m.value
            codePointString(cp) ?: m.value
        }
        return out.replace("&amp;", "&")
    }
    private fun codePointString(cp: Int): String? {
        if (cp !in 0..0x10FFFF || cp in 0xD800..0xDFFF) return null
        if (cp <= 0xFFFF) return cp.toChar().toString()
        val v = cp - 0x10000
        return charArrayOf((0xD800 + (v shr 10)).toChar(), (0xDC00 + (v and 0x3FF)).toChar()).concatToString()
    }
}
