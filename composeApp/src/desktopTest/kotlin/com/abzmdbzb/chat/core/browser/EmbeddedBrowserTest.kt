package com.abzmdbzb.chat.core.browser

import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EmbeddedBrowserTest {
    @Test
    fun navigateClickScrollAndResize() {
        val html = """
            <!doctype html>
            <html><head><meta charset="utf-8"><title>Panel Test</title></head>
            <body style="margin:0;background:#ffffff">
              <button id="b" style="position:absolute;left:20px;top:20px;width:200px;height:60px"
                      onclick="document.title='Clicked'">Click</button>
              <input type="password" value="PRIVATE_TEST_VALUE" style="margin-top:100px">
              <div style="height:2000px"></div>
            </body></html>
        """.trimIndent()
        val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        val serverThread = thread(isDaemon = true, name = "embedded-browser-test-server") {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                runCatching {
                    socket.use { s ->
                        val reader = s.getInputStream().bufferedReader(Charsets.UTF_8)
                        var line = reader.readLine()
                        while (!line.isNullOrEmpty()) line = reader.readLine()
                        val body = html.toByteArray(Charsets.UTF_8)
                        val out = s.getOutputStream()
                        out.write(
                            ("HTTP/1.1 200 OK\r\n" +
                                "Content-Type: text/html; charset=utf-8\r\n" +
                                "Content-Length: ${body.size}\r\n" +
                                "Connection: close\r\n\r\n").toByteArray(Charsets.US_ASCII)
                        )
                        out.write(body)
                        out.flush()
                    }
                }
            }
        }

        val browser = createEmbeddedBrowser()
        try {
            if (!browser.supported) return
            val started = browser.start(800, 600)
            assertNull(started.error)
            assertNotNull(started.imageBytes)

            val page = browser.navigate("http://127.0.0.1:$port/")
            assertNull(page.error)
            assertTrue(page.url.startsWith("http://127.0.0.1:$port"), "url=${page.url}")
            assertEquals("Panel Test", page.title)
            val text = browser.pageText()
            assertTrue("Click" in text && "PRIVATE_TEST_VALUE" !in text)
            assertNotNull(page.imageBytes)

            val clicked = browser.click(80, 50)
            assertNull(clicked.error)
            assertEquals("Clicked", clicked.title)

            val scrolled = browser.scroll(400, 300, 300.0)
            assertNull(scrolled.error)

            val resized = browser.resize(640, 480)
            assertNull(resized.error)
            assertNotNull(resized.imageBytes)
        } finally {
            browser.close()
            server.close()
            serverThread.interrupt()
            Thread.sleep(2_500)
        }
    }

    @Test
    fun closeStopsBrowserProcess() {
        val browser = JvmEmbeddedBrowser()
        if (!browser.supported) return
        try {
            assertNull(browser.start(640, 480).error)
            browser.close()
            val deadline = System.currentTimeMillis() + 4_000
            var remaining = listOf<Long>()
            while (System.currentTimeMillis() < deadline) {
                remaining = ProcessHandle.allProcesses()
                    .filter { it.isAlive && it.info().commandLine().orElse("").contains("browser-panel-profile") }
                    .map { it.pid() }
                    .toList()
                if (remaining.isEmpty()) break
                Thread.sleep(150)
            }
            assertTrue(remaining.isEmpty(), "关闭内置浏览器后仍有残留进程：$remaining")
        } finally {
            browser.close()
        }
    }
}