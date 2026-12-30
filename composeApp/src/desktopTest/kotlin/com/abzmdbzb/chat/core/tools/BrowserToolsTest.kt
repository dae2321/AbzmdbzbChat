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

        val inspected = call("browser_inspect", """{"selector":"h1","includeScreenshot":false}""")
        assertTrue(inspected.contains("\"tag\":\"h1\""), inspected)
        assertTrue(inspected.contains("第二页"), inspected)
        assertTrue(inspected.contains("\"rect\""), inspected)
        assertTrue(inspected.contains("\"styles\""), inspected)
        assertTrue(inspected.contains("\"consoleErrors\""), inspected)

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
    fun browserWaitsForAsyncDomQuietAndSupportsExplicitWait() {
        if (findBrowserExecutable() == null) return
        server.createContext("/slow") { ex ->
            val html = "<!doctype html><html><head><meta charset=\"utf-8\"><title>Slow Page</title></head><body>" +
                "<button id=\"loadBtn\" onclick=\"var n=0;document.getElementById('status').textContent='加载中';" +
                "var iv=setInterval(function(){n++;document.getElementById('status').textContent='加载中 '+n;},200);" +
                "setTimeout(function(){clearInterval(iv);document.getElementById('status').textContent='加载完成';" +
                "document.getElementById('result').textContent='异步结果已就绪';},1200);\">加载数据</button>" +
                "<div id=\"status\">空闲</div><div id=\"result\"></div><div id=\"spinner\">转圈中</div>" +
                "</body></html>"
            val bytes = html.toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "text/html; charset=utf-8")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
            ex.close()
        }
        val tools = DesktopTools.build { root.absolutePath }.associateBy { it.name }
        fun call(name: String, args: String = "{}"): String =
            tools.getValue(name).handler(Json.parseToJsonElement(args).jsonObject)

        try {
            val opened = call("browser_open", """{"url":"http://127.0.0.1:$port/slow"}""")
            assertTrue(opened.contains("页面已加载稳定"), opened)

            // 点击后 1.2s 才出现的异步文本应被点击后的页面静默等待覆盖到
            val clicked = call("browser_click", """{"index":0}""")
            assertTrue(clicked.contains("异步结果已就绪"), clicked)

            // 显式 browser_wait：等文本出现、等元素消失、超时给出明确错误
            call("browser_eval", """{"expression":"setTimeout(function(){document.getElementById('result').textContent='二次异步完成';},1000);setTimeout(function(){var s=document.getElementById('spinner');s.textContent='加载提示消失';s.style.display='none';},3200); 'ok'"}""")
            val waited = call("browser_wait", """{"text":"二次异步完成","timeoutMs":8000}""")
            assertTrue(waited.contains("等待条件满足") && waited.contains("二次异步完成"), waited)

            val goneStart = System.currentTimeMillis()
            val gone = call("browser_wait", """{"selector":"#spinner","gone":true,"timeoutMs":8000}""")
            assertTrue(System.currentTimeMillis() - goneStart >= 500, gone)
            assertTrue(gone.contains("已消失"), gone)

            val timeout = runCatching { call("browser_wait", """{"text":"绝不可能出现的文本XYZ","timeoutMs":700}""") }
            assertTrue(timeout.isFailure)
            val msg = timeout.exceptionOrNull()!!.message.orEmpty()
            assertTrue(msg.contains("等待超时") && msg.contains("未出现"), msg)

            val missingArg = runCatching { call("browser_wait", "{}") }
            assertTrue(missingArg.isFailure)
        } finally {
            call("browser_close")
        }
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