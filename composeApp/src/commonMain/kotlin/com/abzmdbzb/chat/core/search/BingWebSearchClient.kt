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
 * 免费联网搜索（不需要 API Key）：
 * 1. 优先请求 Bing 网页版 HTML 并解析 `b_algo` 结果块（结果与浏览器一致，中文查询质量稳定）；
 * 2. HTML 解析不到结果时回退到 Bing 公开 RSS 端点。
 */
class BingWebSearchClient(private val transport: HttpTransport) {

    suspend fun search(query: String, maxResults: Int = 5): List<WebSearchResult> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val encoded = encodeQueryComponent(q.take(200))
        val count = maxResults.coerceIn(1, 10)
        val htmlEndpoints = listOf(
            "https://cn.bing.com/search?q=$encoded&count=$count&setlang=zh-Hans",
            "https://www.bing.com/search?q=$encoded&count=$count&setlang=zh-Hans",
        )
        val rssEndpoints = listOf(
            "https://www.bing.com/search?format=rss&setlang=zh-Hans&count=$count&q=$encoded",
            "https://cn.bing.com/search?format=rss&setlang=zh-Hans&count=$count&q=$encoded",
        )
        var lastError: Throwable? = null
        for (url in htmlEndpoints) {
            try {
                val res = transport.execute(
                    HttpRequest(
                        url = url,
                        method = "GET",
                        headers = htmlHeaders,
                        readTimeoutMs = 12_000,
                    )
                )
                if (!res.isSuccessful) {
                    lastError = HttpStatusException(res.code, res.body, res.headers)
                    continue
                }
                val parsed = parseBingHtml(res.body, maxResults)
                if (parsed.isNotEmpty()) return parsed
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                lastError = t
            }
        }
        for (url in rssEndpoints) {
            try {
                val res = transport.execute(
                    HttpRequest(
                        url = url,
                        method = "GET",
                        headers = rssHeaders,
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

    private val htmlHeaders = mapOf(
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
        "User-Agent" to USER_AGENT,
        "Accept-Language" to "zh-CN,zh;q=0.9,en;q=0.7",
    )

    private val rssHeaders = mapOf(
        "Accept" to "application/rss+xml, application/xml, text/xml;q=0.9, */*;q=0.8",
        "User-Agent" to USER_AGENT,
        "Accept-Language" to "zh-CN,zh;q=0.9,en;q=0.7",
    )

    companion object {
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

        /** 解析 Bing 网页版 HTML 的 `b_algo` 结果块。抽成独立函数便于单测。 */
        fun parseBingHtml(html: String, maxResults: Int = 5): List<WebSearchResult> {
            if (html.isBlank()) return emptyList()
            val starts = Regex("<li[^>]*class=\"[^\"]*\\bb_algo\\b[^\"]*\"[^>]*>").findAll(html).map { it.range.first }.toList()
            if (starts.isEmpty()) return emptyList()
            val out = ArrayList<WebSearchResult>()
            for (i in starts.indices) {
                val end = if (i + 1 < starts.size) starts[i + 1] else minOf(html.length, starts[i] + 40_000)
                val block = html.substring(starts[i], end)
                val titleMatch = Regex("<h2[^>]*>\\s*<a[^>]*href=\"([^\"]+)\"[^>]*>(.*?)</a>", RegexOption.DOT_MATCHES_ALL)
                    .find(block) ?: continue
                val url = decodeHtmlEntities(titleMatch.groupValues[1]).trim()
                val title = cleanTitle(titleMatch.groupValues[2]).take(160)
                if (title.isEmpty() || !(url.startsWith("http://", true) || url.startsWith("https://", true))) continue
                val caption = Regex("<div[^>]*class=\"[^\"]*b_caption[^\"]*\"[^>]*>.*?<p[^>]*>(.*?)</p>", RegexOption.DOT_MATCHES_ALL)
                    .find(block)?.groupValues?.get(1)
                    ?: Regex("<p[^>]*>(.*?)</p>", RegexOption.DOT_MATCHES_ALL).find(block)?.groupValues?.get(1)
                    ?: ""
                val snippet = cleanText(caption)
                    .replace(Regex("\\s*(阅读更多|Read more)\\s*$", RegexOption.IGNORE_CASE), "")
                    .trim()
                    .take(300)
                out += WebSearchResult(title = title, url = url, snippet = snippet)
            }
            return out.distinctBy { it.url }.take(maxResults.coerceAtLeast(1))
        }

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
            val decoded = decodeHtmlEntities(raw)
            val withoutTags = decoded.replace(Regex("<[^>]+>"), " ")
            return withoutTags
                .replace('\u00A0', ' ')
                .replace('\u2002', ' ')
                .replace('\u2003', ' ')
                .replace('\u2009', ' ')
                .replace(Regex("\\s+"), " ")
                .trim()
        }

        /** 标题中的行内标签（如 <strong>）直接去掉，避免「V4 .1」这种多余空格。 */
        private fun cleanTitle(raw: String): String {
            val decoded = decodeHtmlEntities(raw)
            val withoutTags = decoded.replace(Regex("<[^>]+>"), "")
            return withoutTags
                .replace('\u00A0', ' ')
                .replace(Regex("\\s+"), " ")
                .trim()
        }

        private fun decodeHtmlEntities(value: String): String {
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
                    body == "nbsp" || body == "ensp" || body == "emsp" || body == "thinsp" -> " "
                    body == "hellip" -> "…"
                    body == "mdash" -> "—"
                    body == "ndash" -> "–"
                    body == "middot" -> "·"
                    body == "ldquo" -> "“"
                    body == "rdquo" -> "”"
                    body == "lsquo" -> "‘"
                    body == "rsquo" -> "’"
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
