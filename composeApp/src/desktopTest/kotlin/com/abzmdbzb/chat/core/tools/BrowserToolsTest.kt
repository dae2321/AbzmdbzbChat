package com.abzmdbzb.chat.core.tools

import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertTrue

/** 用真实无头 Edge / Chrome 验证内置浏览器工具链路（无浏览器环境自动跳过）。 */
class BrowserToolsTest {
    private lateinit var root: File
    private lateinit var server: HttpServer
    private var port = 0

    @BeforeTest
    fun setup() {
        root = Files.createTempDirectory("abz_browser").toFile()
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            val path = ex.requestURI.path
            val html = if (path == "/second") {
                "<!doctype html><html><head><meta charset=\"utf-8\"><title>Second Page</title></head>" +
                    "<body><h1>第二页</h1><p>已经跳转成功</p></body></html>"
            } else {
                "<!doctype html><html><head><meta charset=\"utf-8\"><title>Browser Test</title></head><body>" +
                    "<h1>测试页面</h1>" +
                    "<input id=\"name\" placeholder=\"输入名字\">" +
                    "<button id=\"go\" onclick=\"document.getElementById('out').textContent='你好 ' + document.getElementById('name').value\">提交</button>" +
                    "<div id=\"out\">等待输入</div>" +
                    "<a href=\"/second\">前往第二页</a>" +
                    "</body></html>"
            }
            val bytes = html.toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "text/html; charset=utf-8")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
            ex.close()
        }
        server.start()
        port = server.address.port
    }

    @AfterTest
    fun teardown() {
        BrowserTools.shutdown()
        runCatching { server.stop(0) }
        root.deleteRecursively()
    }

    @Test
    fun openTypeClickNavigateAndScreenshotWithRealBrowser() {
        if (findBrowserExecutable() == null) return
        val tools = DesktopTools.build { root.absolutePath }.associateBy { it.name }
        fun call(name: String, args: String = "{}"): String =
            tools.getValue(name).handler(Json.parseToJsonElement(args).jsonObject)

        val opened = call("browser_open", """{"url":"http://127.0.0.1:$port/"}""")
        assertTrue(opened.contains("页面标题：Browser Test"), opened)
        assertTrue(opened.contains("测试页面"), opened)
        assertTrue(opened.contains("[0] input \"输入名字\""), opened)
        assertTrue(opened.contains("[1] button \"提交\""), opened)
        assertTrue(opened.contains("[2] a \"前往第二页\" -> /second"), opened)

        val typed = call("browser_type", """{"index":0,"text":"Codex"}""")
        assertTrue(typed.contains("已在元素 [0] 输入文本：Codex"), typed)

        val clicked = call("browser_click", """{"index":1}""")
        assertTrue(clicked.contains("你好 Codex"), clicked)

        val navigated = call("browser_click", """{"index":2}""")
        assertTrue(navigated.contains("页面标题：Second Page"), navigated)
        assertTrue(navigated.contains("已经跳转成功"), navigated)

        val evalResult = call("browser_eval", """{"expression":"document.title"}""")
        assertTrue(evalResult.contains("Second Page"), evalResult)

        val shot = call("browser_screenshot")
        val path = shot.substringAfter("：", "").lineSequence().first().trim()
        val file = File(path)
        assertTrue(file.isFile && file.length() > 1000, "截图未生成：$shot")
        val images = tools.getValue("browser_screenshot").images?.invoke(buildJsonObject {}) ?: emptyList()
        assertTrue(images.isNotEmpty() && images[0].length > 1000, "浏览器截图应附带 base64 图片")
        file.delete()

        val closed = call("browser_close")
        assertTrue(closed.contains("已关闭"), closed)
        val again = runCatching { call("browser_snapshot") }
        // browser_snapshot 应抛出未打开提示
        assertTrue(again.isFailure)
        assertTrue(again.exceptionOrNull()!!.message!!.contains("浏览器尚未打开"))
    }

    @Test
    fun buildBrowserArgsSupportsHeadlessAndVisibleModes() {
        val profile = File(root, "profile")
        val headless = BrowserSession.buildBrowserArgs("C:/msedge.exe", 9222, profile, visible = false)
        assertTrue(headless.contains("--headless=new"))
        assertTrue(headless.contains("--hide-scrollbars"))
        assertTrue(headless.contains("--remote-debugging-port=9222"))

        val visible = BrowserSession.buildBrowserArgs("C:/msedge.exe", 9223, profile, visible = true)
        assertTrue(visible.none { it == "--headless=new" })
        assertTrue(visible.none { it == "--hide-scrollbars" })
        assertTrue(visible.contains("--new-window"))
        assertTrue(visible.contains("--remote-debugging-port=9223"))
        assertTrue(visible.last() == "about:blank")
    }

    @Test
    fun missingUrlOrClosedSessionGivesFriendlyError() {
        val tools = BrowserTools.defs().associateBy { it.name }
        val err = runCatching { tools.getValue("browser_snapshot").handler(buildJsonObject {}) }
        assertTrue(err.isFailure)
        assertTrue(err.exceptionOrNull()!!.message!!.contains("浏览器尚未打开"), err.exceptionOrNull()!!.message)
        val err2 = runCatching { tools.getValue("browser_open").handler(buildJsonObject { put("url", "") }) }
        assertTrue(err2.isFailure)
        assertTrue(err2.exceptionOrNull()!!.message!!.contains("缺少 url"), err2.exceptionOrNull()!!.message)
    }
}