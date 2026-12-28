package com.abzmdbzb.chat.core.search

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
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

    suspend fun search(query: String, maxResults: Int = 5, supplement: Boolean = false): List<WebSearchResult> {
        if (!supplement || query.isBlank()) return bing(query, maxResults)
        val count = maxResults.coerceIn(1, 10)
        return coroutineScope {
            suspend fun attempt(block: suspend () -> List<WebSearchResult>) = try {
                Result.success(block())
            } catch (cancel: kotlinx.coroutines.CancellationException) {
                throw cancel
            } catch (error: Exception) {
                Result.failure(error)
            }
            val other = async {
                attempt {
                    kotlinx.coroutines.withTimeoutOrNull(3500L) {
                        val q = encodeQueryComponent(query.trim().take(200))
                        val response = transport.execute(HttpRequest(
                            url = "https://html.duckduckgo.com/html/?q=$q", method = "GET",
                            headers = htmlHeaders, readTimeoutMs = 3000))
                        if (!response.isSuccessful) throw HttpStatusException(response.code, response.body, response.headers)
                        parseDuckDuckGo(response.body)
                    }.orEmpty()
                }
            }
            val primary = attempt { bing(query, count) }
            val secondary = other.await()
            val a = primary.getOrDefault(emptyList())
            val b = secondary.getOrDefault(emptyList())
            if (a.isEmpty() && b.isEmpty()) (primary.exceptionOrNull() ?: secondary.exceptionOrNull())?.let { throw it }
            val combined = buildList {
                for (index in 0 until maxOf(a.size, b.size)) {
                    a.getOrNull(index)?.let { add(it) }
                    b.getOrNull(index)?.let { add(it) }
                }
            }
            combined.distinctBy { resultKey(it.url) }.take(count)
        }
    }

    private suspend fun bing(query: String, maxResults: Int): List<WebSearchResult> {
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
        val results = linkedMapOf<String, WebSearchResult>()
        val terms = q.lowercase().split(Regex("[\\s，。！？、]+")).filter { it.length >= 2 }
        val started = kotlin.time.TimeSource.Monotonic.markNow()
        for (url in listOf(htmlEndpoints[0], rssEndpoints[0], htmlEndpoints[1], rssEndpoints[1])) {
            val remaining = 7000L - started.elapsedNow().inWholeMilliseconds
            if (remaining <= 0L) break
            val html = url in htmlEndpoints
            try {
                val res = kotlinx.coroutines.withTimeoutOrNull(minOf(remaining, 3200L)) { transport.execute(HttpRequest(
                    url = url, method = "GET",
                    headers = if (html) htmlHeaders else rssHeaders,
                    readTimeoutMs = 3_000,
                )) } ?: continue
                if (!res.isSuccessful) {
                    lastError = HttpStatusException(res.code, res.body, res.headers)
                    continue
                }
                val parsed = if (html) parseBingHtml(res.body, 12) else parseBingRss(res.body, 12)
                for (hit in parsed) {
                    val key = resultKey(hit.url)
                    if (key.isBlank() || key.substringBefore('?').endsWith("bing.com/ck/a")) continue
                    if (key !in results || results[key]!!.snippet.isBlank()) results[key] = hit
                }
                if (results.size >= count) break
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                lastError = t
            }
        }
        if (results.isNotEmpty()) return results.values.sortedByDescending { hit ->
            terms.count { hit.title.contains(it, true) } * 3 +
                terms.count { hit.snippet.contains(it, true) } + (if (hit.snippet.isBlank()) 0 else 1)
        }.take(count)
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

        private fun resultKey(url: String): String {
            val clean = url.substringBefore('#')
            val params = clean.substringAfter('?', "").split('&').filter {
                it.isNotBlank() && !it.startsWith("utm_", true) && it.substringBefore('=').lowercase() !in setOf("gclid", "fbclid", "msclkid")
            }
            return clean.substringBefore('?').trimEnd('/') + params.joinToString("&", prefix = if (params.isEmpty()) "" else "?")
        }

        private fun redirectTarget(value: String): String {
            val url = decodeHtmlEntities(value).trim()
            if (!Regex("""^(?:https?:)?//(?:[a-z]+\.)?duckduckgo\.com/l/\?""", RegexOption.IGNORE_CASE).containsMatchIn(url)
                && !url.startsWith("/l/?")) return url
            val raw = url.substringAfter('?').split('&').firstOrNull { it.startsWith("uddg=") }?.drop(5) ?: return ""
            val bytes = ByteArray(raw.length)
            var n = 0
            var i = 0
            while (i < raw.length) {
                val c = raw[i++]
                if (c == '%') {
                    if (i + 2 > raw.length) return ""
                    bytes[n++] = (raw.substring(i, i + 2).toIntOrNull(16) ?: return "").toByte()
                    i += 2
                } else if (c.code < 128) bytes[n++] = c.code.toByte() else return ""
            }
            return bytes.decodeToString(0, n)
        }

        internal fun parseDuckDuckGo(html: String): List<WebSearchResult> {
            val markup = html.take(1_000_000)
            val anchors = Regex("""(?is)<a\b([^>]*\bclass=["'][^"']*\bresult__a\b[^"']*["'][^>]*)>(.*?)</a>""")
                .findAll(markup).take(24).toList()
            val href = Regex("""(?i)\bhref=["']([^"']+)["']""")
            val snippet = Regex("""(?is)<(?:a|div)\b[^>]*result__snippet[^>]*>(.*?)</(?:a|div)>""")
            return anchors.mapIndexedNotNull { i, match ->
                val link = redirectTarget(href.find(match.groupValues[1])?.groupValues?.get(1) ?: return@mapIndexedNotNull null)
                if (!Regex("""(?i)^https?://[^/?#\s]+(?:[/?#]\S*)?$""").matches(link) || link.any { it.isISOControl() }) return@mapIndexedNotNull null
                val title = cleanTitle(match.groupValues[2]).take(160)
                if (title.isBlank()) return@mapIndexedNotNull null
                val end = minOf(anchors.getOrNull(i + 1)?.range?.first ?: markup.length, match.range.last + 12000)
                val summary = snippet.find(markup.substring(match.range.last + 1, end))?.groupValues?.get(1).orEmpty()
                WebSearchResult(title = title, url = link, snippet = cleanText(summary).take(300))
            }.distinctBy { resultKey(it.url) }
        }

        /** 解析 Bing 网页版 HTML 的 `b_algo` 结果块。抽成独立函数便于单测。 */
        @OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)
        private fun destination(raw: String): String {
            val url = raw.trim()
            if (!Regex("""^https?://(?:[a-z0-9-]+\.)*bing\.com/ck/a\?""", RegexOption.IGNORE_CASE).containsMatchIn(url)) return url
            val token = url.substringAfter('?').split('&').firstOrNull { it.startsWith("u=a1") }?.drop(4) ?: return ""
            if (token.length !in 4..8192) return ""
            val target = runCatching {
                kotlin.io.encoding.Base64.UrlSafe.decode(token.padEnd((token.length + 3) / 4 * 4, '=')).decodeToString(throwOnInvalidSequence = true)
            }.getOrNull() ?: return ""
            return target.takeIf { it.none { c -> c.isWhitespace() || c.isISOControl() } } ?: ""
        }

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
                val url = destination(decodeHtmlEntities(titleMatch.groupValues[1]))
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
                val link = destination(cleanText(tagValue(item, "link")))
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
