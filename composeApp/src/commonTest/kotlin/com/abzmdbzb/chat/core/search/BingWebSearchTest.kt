package com.abzmdbzb.chat.core.search

import com.abzmdbzb.chat.core.net.HttpRequest
import com.abzmdbzb.chat.core.net.HttpResult
import com.abzmdbzb.chat.core.net.HttpTransport
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BingWebSearchTest {

    private val sampleRss = """
        <?xml version="1.0" encoding="utf-8" ?>
        <rss version="2.0"><channel>
          <title>必应：DeepSeek 最新模型</title>
          <item>
            <title>DeepSeek &amp; V4 发布</title>
            <link>https://example.com/deepseek</link>
            <description>&lt;b&gt;DeepSeek&lt;/b&gt; 发布新一代模型 &amp; 工具调用能力。</description>
          </item>
          <item>
            <title><![CDATA[第二条结果]]></title>
            <link>https://example.com/second</link>
            <description>第二条摘要 &#x4E2D;&#25991;</description>
          </item>
          <item>
            <title>重复链接</title>
            <link>https://example.com/deepseek</link>
            <description>应该被去重</description>
          </item>
        </channel></rss>
    """.trimIndent()

    @Test
    fun parseBingRssDecodesEntitiesAndStripsHtml() {
        val results = BingWebSearchClient.parseBingRss(sampleRss, maxResults = 5)
        assertEquals(2, results.size)
        assertEquals("DeepSeek & V4 发布", results[0].title)
        assertEquals("https://example.com/deepseek", results[0].url)
        assertEquals("DeepSeek 发布新一代模型 & 工具调用能力。", results[0].snippet)
        assertEquals("第二条结果", results[1].title)
        assertTrue(results[1].snippet.contains("中文"))
    }

    @Test
    fun encodeQueryComponentEncodesUtf8AndSpaces() {
        assertEquals(
            "DeepSeek+%E6%9C%80%E6%96%B0%E6%A8%A1%E5%9E%8B",
            BingWebSearchClient.encodeQueryComponent("DeepSeek 最新模型"),
        )
    }

    private val sampleHtml = """
        <html><body><ol id="b_results">
          <li class="b_algo" data-id iid=SERP.5341><h2><a target="_blank" href="https://api-docs.deepseek.com/zh-cn/news/news260910/"><strong>DeepSeek V4</strong>.1 Flash：更强、更快、更普惠</a></h2><div class="b_caption"><p class="b_lineclamp2">2026年12月14日&ensp;&#0183;&ensp;今天，我们正式发布 DeepSeek V4.1 Flash 模型。 &amp; 原生多模态 …<a class="b_algoReadMore" href="https://api-docs.deepseek.com/zh-cn/news/news260910/">阅读更多</a></p></div></li>
          <li class="b_algo" data-id iid=SERP.5146><h2><a target="_blank" href="https://www.deepseek.com/">DeepSeek | Into the Unknown</a></h2><div class="b_caption"><p>DeepSeek is an AI research company focused on building world-leading general artificial intelligence.</p></div></li>
          <li class="b_algo"><h2><a href="javascript:void(0)">忽略的非 http 链接</a></h2></li>
        </ol></body></html>
    """.trimIndent()

    @Test
    fun parseBingHtmlExtractsTitleUrlAndSnippet() {
        val results = BingWebSearchClient.parseBingHtml(sampleHtml, maxResults = 5)
        assertEquals(2, results.size)
        assertEquals("DeepSeek V4.1 Flash：更强、更快、更普惠", results[0].title)
        assertEquals("https://api-docs.deepseek.com/zh-cn/news/news260910/", results[0].url)
        assertTrue(results[0].snippet.contains("正式发布 DeepSeek V4.1 Flash 模型"))
        assertTrue(results[0].snippet.contains("& 原生多模态"))
        assertTrue(!results[0].snippet.endsWith("阅读更多"))
        assertEquals("DeepSeek | Into the Unknown", results[1].title)
    }

    @Test
    fun searchPrefersBingHtmlAndFallsBackToRss() = runBlocking {
        val htmlTransport = object : HttpTransport {
            var requestedUrl: String = ""
            override fun stream(request: HttpRequest): Flow<String> = flowOf()
            override suspend fun execute(request: HttpRequest): HttpResult {
                requestedUrl = request.url
                return HttpResult(200, sampleHtml)
            }
        }
        val htmlResults = BingWebSearchClient(htmlTransport).search("DeepSeek 最新模型", maxResults = 2)
        assertTrue(htmlTransport.requestedUrl.startsWith("https://cn.bing.com/search?q="))
        assertTrue(htmlTransport.requestedUrl.contains("q=DeepSeek+%E6%9C%80%E6%96%B0%E6%A8%A1%E5%9E%8B"))
        assertEquals(2, htmlResults.size)

        val rssTransport = object : HttpTransport {
            var requestedUrl: String = ""
            override fun stream(request: HttpRequest): Flow<String> = flowOf()
            override suspend fun execute(request: HttpRequest): HttpResult {
                requestedUrl = request.url
                return if (request.url.contains("format=rss")) HttpResult(200, sampleRss) else HttpResult(200, "<html>no results</html>")
            }
        }
        val rssResults = BingWebSearchClient(rssTransport).search("DeepSeek 最新模型", maxResults = 2)
        assertTrue(rssTransport.requestedUrl.startsWith("https://www.bing.com/search?format=rss"))
        assertEquals(2, rssResults.size)
    }

    @Test
    fun partialHtmlCombinesWithRssAndDeduplicatesAnchors() = runBlocking {
        val transport = object : HttpTransport {
            override fun stream(request: HttpRequest): Flow<String> = flowOf()
            override suspend fun execute(request: HttpRequest) =
                if ("format=rss" in request.url) HttpResult(200, sampleRss)
                else HttpResult(200, sampleHtml.replace("https://www.deepseek.com/", "https://api-docs.deepseek.com/zh-cn/news/news260910/#more"))
        }
        val hits = BingWebSearchClient(transport).search("第二条结果", 3)
        assertEquals(3, hits.size)
        assertEquals("第二条结果", hits.first().title)
    }

    @Test
    fun bingRedirectsExposeTheDestinationAndRejectInvalidTokens() {
        val html = sampleHtml.replace("https://www.deepseek.com/", "https://www.bing.com/ck/a?!&amp;u=a1aHR0cHM6Ly9leGFtcGxlLm9yZy9kb2NzP3E9dGVzdA&amp;ntb=1")
        assertEquals("https://example.org/docs?q=test", BingWebSearchClient.parseBingHtml(html).last().url)
        assertEquals(1, BingWebSearchClient.parseBingHtml(html.replace("u=a1", "u=broken")).size)
    }

    @Test
    fun supplementalSearchIsOptInDeduplicatedAndSurvivesBingFailures() = runBlocking {
        val fixture = """
            <a class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.org%2F%25E6%2596%2587">参考 <b>资料</b></a>
            <a class="result__snippet">测试 &amp; 示例</a>
            <a class="result__a" href="https://example.org/%E6%96%87?utm_source=test">重复</a>
            <a class="result__a" href="/l/?uddg=javascript%3Aalert">不支持</a>
        """
        val transport = object : HttpTransport {
            var extra = 0
            var fail = false
            override fun stream(request: HttpRequest): Flow<String> = flowOf()
            override suspend fun execute(request: HttpRequest): HttpResult {
                if (request.url.startsWith("https://html.duckduckgo.com/html/?q=")) {
                    extra++
                    return HttpResult(200, fixture)
                }
                return if (fail) HttpResult(503, "unavailable") else HttpResult(200, sampleHtml)
            }
        }
        val client = BingWebSearchClient(transport)
        client.search("示例", 2)
        assertEquals(0, transport.extra)
        val merged = client.search("示例", 2, supplement = true)
        assertEquals(1, transport.extra)
        assertEquals("https://example.org/%E6%96%87", merged[1].url)
        assertEquals("测试 & 示例", merged[1].snippet)
        transport.fail = true
        assertEquals(merged[1], client.search("示例", 5, supplement = true).single())
    }
}
