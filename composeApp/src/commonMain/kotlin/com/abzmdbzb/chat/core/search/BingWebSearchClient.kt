package com.abzmdbzb.chat.core.search

import com.abzmdbzb.chat.core.net.HttpRequest
import com.abzmdbzb.chat.core.net.HttpStatusException
import com.abzmdbzb.chat.core.net.HttpTransport

/** 一条联网搜索结果。 */
data class WebSearchResult(
    val title: String,
    val url: String,
    val snippet: String,
)

/**
 * 免费 Bing 联网搜索：使用 Bing 公开的 RSS 结果端点，不需要 API Key。
 * 先请求 www.bing.com，失败或无结果时回退 cn.bing.com。
 */
class BingWebSearchClient(private val transport: HttpTransport) {

    suspend fun search(query: String, maxResults: Int = 5): List<WebSearchResult> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val encoded = encodeQueryComponent(q.take(200))
        val endpoints = listOf(
            "https://www.bing.com/search?format=rss&setlang=zh-Hans&count=${maxResults.coerceIn(1, 10)}&q=$encoded",
            "https://cn.bing.com/search?format=rss&setlang=zh-Hans&count=${maxResults.coerceIn(1, 10)}&q=$encoded",
        )
        var lastError: Throwable? = null
        for (url in endpoints) {
            try {
                val res = transport.execute(
                    HttpRequest(
                        url = url,
                        method = "GET",
                        headers = mapOf(
                            "Accept" to "application/rss+xml, application/xml, text/xml;q=0.9, */*;q=0.8",
                            "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36",
                            "Accept-Language" to "zh-CN,zh;q=0.9,en;q=0.7",
                        ),
                        readTimeoutMs = 12_000,
                    )
                )
                if (!res.isSuccessful) {
                    lastError = HttpStatusException(res.code, res.body, res.headers)
                    continue
                }
                val parsed = parseBingRss(res.body, maxResults)
                if (parsed.isNotEmpty()) return parsed
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                lastError = t
            }
        }
        lastError?.let { throw it }
        return emptyList()
    }

    companion object {
        /** 解析 Bing RSS 返回的 `<item>` 列表。抽成独立函数便于单测。 */
        fun parseBingRss(xml: String, maxResults: Int = 5): List<WebSearchResult> {
            if (xml.isBlank()) return emptyList()
            val itemRegex = Regex("<item>(.*?)</item>", RegexOption.DOT_MATCHES_ALL)
            val items = itemRegex.findAll(xml).map { it.groupValues[1] }.toList()
            return items.mapNotNull { item ->
                val title = cleanText(tagValue(item, "title"))
                val link = cleanText(tagValue(item, "link"))
                val snippet = cleanText(tagValue(item, "description"))
                if (title.isEmpty() || link.isEmpty()) return@mapNotNull null
                WebSearchResult(
                    title = title.take(160),
                    url = link,
                    snippet = snippet.take(300),
                )
            }.filter { it.url.startsWith("http://", true) || it.url.startsWith("https://", true) }
                .distinctBy { it.url }
                .take(maxResults.coerceAtLeast(1))
        }

        private fun tagValue(item: String, tag: String): String {
            val m = Regex("<$tag>(.*?)</$tag>", RegexOption.DOT_MATCHES_ALL).find(item) ?: return ""
            val raw = m.groupValues[1].trim()
            return raw.removeSurrounding("<![CDATA[", "]]>").trim()
        }

        private fun cleanText(raw: String): String {
            val decoded = decodeXmlEntities(raw)
            val withoutTags = decoded.replace(Regex("<[^>]+>"), " ")
            return withoutTags
                .replace('\u00A0', ' ')
                .replace(Regex("\\s+"), " ")
                .trim()
        }

        private fun decodeXmlEntities(value: String): String {
            if (!value.contains('&')) return value
            return Regex("&(#x[0-9a-fA-F]+|#[0-9]+|[a-zA-Z]+);").replace(value) { m ->
                val body = m.groupValues[1]
                when {
                    body.startsWith("#x", ignoreCase = true) -> codePointToString(body.substring(2).toIntOrNull(16))
                    body.startsWith("#") -> codePointToString(body.substring(1).toIntOrNull(10))
                    body == "amp" -> "&"
                    body == "lt" -> "<"
                    body == "gt" -> ">"
                    body == "quot" -> "\""
                    body == "apos" -> "'"
                    body == "nbsp" -> " "
                    else -> m.value
                }
            }
        }

        private fun codePointToString(code: Int?): String {
            if (code == null || code <= 0 || code > 0x10FFFF) return ""
            if (code <= 0xFFFF) return code.toChar().toString()
            val v = code - 0x10000
            val high = 0xD800 + (v shr 10)
            val low = 0xDC00 + (v and 0x3FF)
            return "${high.toChar()}${low.toChar()}"
        }

        /** UTF-8 百分号编码，用于把搜索词拼进 URL（commonMain 无 java.net.URLEncoder）。 */
        fun encodeQueryComponent(value: String): String {
            val bytes = value.encodeToByteArray()
            val hex = "0123456789ABCDEF"
            val sb = StringBuilder(bytes.size * 3)
            for (b in bytes) {
                val v = b.toInt() and 0xFF
                val ch = v.toChar()
                if (ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == '-' || ch == '_' || ch == '.' || ch == '~') {
                    sb.append(ch)
                } else if (ch == ' ') {
                    sb.append('+')
                } else {
                    sb.append('%').append(hex[v shr 4]).append(hex[v and 15])
                }
            }
            return sb.toString()
        }
    }
}