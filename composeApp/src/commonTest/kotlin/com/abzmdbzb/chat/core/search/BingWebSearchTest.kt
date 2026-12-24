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

    @Test
    fun searchCallsBingRssAndReturnsResults() = runBlocking {
        val transport = object : HttpTransport {
            var requestedUrl: String = ""
            override fun stream(request: HttpRequest): Flow<String> = flowOf()
            override suspend fun execute(request: HttpRequest): HttpResult {
                requestedUrl = request.url
                return HttpResult(200, sampleRss)
            }
        }
        val client = BingWebSearchClient(transport)
        val results = client.search("DeepSeek 最新模型", maxResults = 2)
        assertTrue(transport.requestedUrl.startsWith("https://www.bing.com/search?format=rss"))
        assertTrue(transport.requestedUrl.contains("q=DeepSeek+%E6%9C%80%E6%96%B0%E6%A8%A1%E5%9E%8B"))
        assertEquals(2, results.size)
    }
}