package com.abzmdbzb.chat.core.tools

import com.abzmdbzb.chat.core.store.platformDataDir
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.File
import java.net.ServerSocket
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class BrowserException(message: String) : RuntimeException(message)

/** 查找本机可用的 Chromium 内核浏览器（Edge / Chrome / Chromium）。 */
internal fun findBrowserExecutable(): String? {
    val env = System.getenv()
    val os = System.getProperty("os.name").orEmpty().lowercase()
    val candidates = ArrayList<String>()
    if (os.contains("win")) {
        val pf = env["ProgramFiles"] ?: "C:\\Program Files"
        val pf86 = env["ProgramFiles(x86)"] ?: "C:\\Program Files (x86)"
        val local = env["LOCALAPPDATA"].orEmpty()
        candidates += listOf(
            "$pf86\\Microsoft\\Edge\\Application\\msedge.exe",
            "$pf\\Microsoft\\Edge\\Application\\msedge.exe",
            "$pf\\Google\\Chrome\\Application\\chrome.exe",
            "$pf86\\Google\\Chrome\\Application\\chrome.exe",
            "$local\\Google\\Chrome\\Application\\chrome.exe",
            "$local\\Microsoft\\Edge\\Application\\msedge.exe",
        )
    } else if (os.contains("mac")) {
        candidates += listOf(
            "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome",
            "/Applications/Microsoft Edge.app/Contents/MacOS/Microsoft Edge",
            "/Applications/Chromium.app/Contents/MacOS/Chromium",
        )
    } else {
        val names = listOf("google-chrome", "google-chrome-stable", "chromium", "chromium-browser", "microsoft-edge")
        for (name in names) {
            System.getenv("PATH").orEmpty().split(File.pathSeparator).forEach { dir ->
                if (dir.isNotBlank()) {
                    val f = File(dir, name)
                    if (f.isFile) candidates.add(f.absolutePath)
                }
            }
        }
    }
    return candidates.firstOrNull { it.isNotBlank() && File(it).isFile }
}

internal data class BrowserKeySpec(val key: String, val code: String, val vk: Int, val text: String? = null)

/** 浏览器按键映射：支持 Enter / Esc / Tab / 方向键 / PageUp / PageDown / Home / End / Backspace / Delete / Space。 */
internal fun browserKeySpec(raw: String): BrowserKeySpec? = when (raw.trim().lowercase()) {
    "enter", "return" -> BrowserKeySpec("Enter", "Enter", 13, "\r")
    "tab" -> BrowserKeySpec("Tab", "Tab", 9)
    "esc", "escape" -> BrowserKeySpec("Escape", "Escape", 27)
    "space" -> BrowserKeySpec(" ", "Space", 32, " ")
    "backspace", "back" -> BrowserKeySpec("Backspace", "Backspace", 8)
    "delete", "del" -> BrowserKeySpec("Delete", "Delete", 46)
    "arrowup", "up" -> BrowserKeySpec("ArrowUp", "ArrowUp", 38)
    "arrowdown", "down" -> BrowserKeySpec("ArrowDown", "ArrowDown", 40)
    "arrowleft", "left" -> BrowserKeySpec("ArrowLeft", "ArrowLeft", 37)
    "arrowright", "right" -> BrowserKeySpec("ArrowRight", "ArrowRight", 39)
    "home" -> BrowserKeySpec("Home", "Home", 36)
    "end" -> BrowserKeySpec("End", "End", 35)
    "pageup", "pgup" -> BrowserKeySpec("PageUp", "PageUp", 33)
    "pagedown", "pgdn" -> BrowserKeySpec("PageDown", "PageDown", 34)
    else -> null
}

/**
 * 内置浏览器会话：启动一个独立的 Chromium 内核进程（Edge / Chrome），
 * 通过 Chrome DevTools Protocol（HTTP + WebSocket）完成导航、页面快照、点击、输入、滚动、按键、脚本执行与截图。
 * visible=true 时显示浏览器窗口，false 时为无头模式；使用独立用户数据目录 `<数据目录>/browser-profile`，
 * 由 Agent 的工具调用按需启动，应用退出时关闭。
 */
class BrowserSession private constructor(
    private val process: Process,
    private val profileDir: File,
    private val port: Int,
    private val client: OkHttpClient,
    val visible: Boolean = false,
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val nextId = AtomicInteger(1)
    private val pending = ConcurrentHashMap<Int, CompletableFuture<JsonObject>>()
    private val connectLatch = CountDownLatch(1)
    private val connectError = AtomicReference<String?>(null)
    private val lastShotBase64 = AtomicReference<String?>(null)
    private var ws: WebSocket? = null
    @Volatile private var closed = false

    val isAlive: Boolean get() = !closed && process.isAlive

    fun lastScreenshotBase64(): String? = lastShotBase64.get()

    private fun connect(wsUrl: String) {
        val socket = client.newWebSocket(
            Request.Builder().url(wsUrl).build(),
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    connectLatch.countDown()
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    connectError.set(t.message ?: "WebSocket 连接失败")
                    connectLatch.countDown()
                    failPending("浏览器连接异常：${t.message ?: "连接已断开"}")
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    failPending("浏览器连接已关闭")
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    handleMessage(webSocket, text)
                }
            },
        )
        if (!connectLatch.await(10, TimeUnit.SECONDS)) {
            socket.cancel()
            throw BrowserException("连接浏览器调试通道超时")
        }
        connectError.get()?.let { throw BrowserException("连接浏览器调试通道失败：$it") }
        ws = socket
    }

    private fun handleMessage(webSocket: WebSocket, text: String) {
        val obj = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
        val id = (obj["id"] as? JsonPrimitive)?.content?.toIntOrNull()
        if (id != null) {
            pending.remove(id)?.complete(obj)
            return
        }
        val method = (obj["method"] as? JsonPrimitive)?.content
        if (method == "Page.javascriptDialogOpening") {
            // 自动关闭 alert / confirm / prompt，避免页面脚本阻塞
            val msgId = nextId.getAndIncrement()
            runCatching {
                webSocket.send(
                    buildJsonObject {
                        put("id", msgId)
                        put("method", "Page.handleJavaScriptDialog")
                        putJsonObject("params") { put("accept", false) }
                    }.toString()
                )
            }
        }
    }

    private fun failPending(message: String) {
        pending.values.forEach { it.completeExceptionally(BrowserException(message)) }
        pending.clear()
    }

    /** 发送一条 CDP 命令并等待响应结果。 */
    fun send(method: String, params: JsonObject? = null, timeoutMs: Long = 30_000): JsonObject {
        if (closed) throw BrowserException("浏览器会话已关闭")
        val socket = ws ?: throw BrowserException("浏览器尚未连接")
        val id = nextId.getAndIncrement()
        val msg = buildJsonObject {
            put("id", id)
            put("method", method)
            if (params != null) put("params", params)
        }
        val future = CompletableFuture<JsonObject>()
        pending[id] = future
        if (!socket.send(msg.toString())) {
            pending.remove(id)
            throw BrowserException("浏览器连接已断开")
        }
        val resp = try {
            future.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            pending.remove(id)
            throw BrowserException("浏览器操作超时（$method）")
        } catch (e: Exception) {
            pending.remove(id)
            val cause = (e.cause as? BrowserException) ?: (e as? BrowserException)
            throw cause ?: BrowserException("浏览器连接异常：${e.message ?: "未知错误"}")
        }
        val err = resp["error"] as? JsonObject
        if (err != null) {
            val message = (err["message"] as? JsonPrimitive)?.content ?: err.toString()
            throw BrowserException("浏览器错误：$message")
        }
        return resp["result"] as? JsonObject ?: JsonObject(emptyMap())
    }

    /** 在页面中执行 JS 表达式，返回字符串/数字等原始值；Promise 会自动等待。 */
    fun evaluate(expression: String, timeoutMs: Long = 30_000): String {
        val res = send(
            "Runtime.evaluate",
            buildJsonObject {
                put("expression", expression)
                put("returnByValue", true)
                put("awaitPromise", true)
                put("userGesture", true)
            },
            timeoutMs,
        )
        val ex = res["exceptionDetails"] as? JsonObject
        if (ex != null) {
            val desc = ((ex["exception"] as? JsonObject)?.get("description") as? JsonPrimitive)?.content
                ?: (ex["text"] as? JsonPrimitive)?.content
                ?: "未知脚本错误"
            throw BrowserException("页面脚本执行失败：$desc")
        }
        val value = (res["result"] as? JsonObject)?.get("value")
        return when (value) {
            null, is JsonNull -> ""
            is JsonPrimitive -> if (value.isString) value.content else value.toString()
            else -> value.toString()
        }
    }

    fun navigate(rawUrl: String) {
        val url = normalizeUrl(rawUrl)
        val res = send("Page.navigate", buildJsonObject { put("url", url) }, 30_000)
        val err = (res["errorText"] as? JsonPrimitive)?.content
        if (!err.isNullOrBlank()) throw BrowserException("无法打开页面：$err")
        waitReady()
    }

    fun waitReady(timeoutMs: Long = 20_000) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val state = runCatching { evaluate("document.readyState") }.getOrDefault("loading")
            if (state == "complete") {
                Thread.sleep(250)
                return
            }
            Thread.sleep(200)
        }
    }

    fun currentUrl(): String = evaluate("location.href")

    fun currentTitle(): String = evaluate("document.title")

    /** 调整页面视口（内置浏览器侧栏按面板像素尺寸同步）。 */
    fun setViewport(width: Int, height: Int) {
        send(
            "Emulation.setDeviceMetricsOverride",
            buildJsonObject {
                put("width", width.coerceAtLeast(200))
                put("height", height.coerceAtLeast(200))
                put("deviceScaleFactor", 1)
                put("mobile", false)
            },
        )
    }

    fun reload() {
        send("Page.reload", buildJsonObject { put("ignoreCache", false) })
        Thread.sleep(300)
        runCatching { waitReady() }
    }

    fun goBack() {
        evaluate("history.back(); 'OK'")
        Thread.sleep(350)
        runCatching { waitReady(6_000) }
    }

    fun goForward() {
        evaluate("history.forward(); 'OK'")
        Thread.sleep(350)
        runCatching { waitReady(6_000) }
    }

    fun clickAt(x: Int, y: Int) {
        val base = buildJsonObject {
            put("x", x)
            put("y", y)
            put("button", "left")
            put("clickCount", 1)
        }
        send("Input.dispatchMouseEvent", buildJsonObject {
            put("type", "mouseMoved")
            put("x", x)
            put("y", y)
        })
        buildJsonObject { base.forEach { (k, v) -> put(k, v) }; put("type", "mousePressed") }.let {
            send("Input.dispatchMouseEvent", it)
        }
        buildJsonObject { base.forEach { (k, v) -> put(k, v) }; put("type", "mouseReleased") }.let {
            send("Input.dispatchMouseEvent", it)
        }
        Thread.sleep(260)
        runCatching { waitReady(5_000) }
        Thread.sleep(150)
    }

    fun scrollAt(x: Int, y: Int, deltaY: Double) {
        send(
            "Input.dispatchMouseEvent",
            buildJsonObject {
                put("type", "mouseWheel")
                put("x", x)
                put("y", y)
                put("deltaX", 0)
                put("deltaY", deltaY)
            },
        )
        Thread.sleep(220)
    }

    fun captureScreenshotPng(): ByteArray {
        val res = send("Page.captureScreenshot", buildJsonObject { put("format", "png"); put("fromSurface", true) }, 30_000)
        val b64 = (res["data"] as? JsonPrimitive)?.content ?: throw BrowserException("截图失败：浏览器未返回图片数据")
        return Base64.getDecoder().decode(b64)
    }

    fun snapshot(maxChars: Int = 9000): String {
        val raw = evaluate(SNAPSHOT_JS)
        return formatSnapshot(raw, maxChars)
    }

    fun click(index: Int): String {
        val js = """
            (() => {
              const el = document.querySelector('[data-abz-idx="$index"]');
              if (!el) return 'MISSING';
              el.scrollIntoView({ block: 'center' });
              try { el.focus(); } catch (e) {}
              try { el.click(); } catch (e) { return 'ERR:' + e; }
              return 'OK';
            })()
        """.trimIndent()
        val r = evaluate(js)
        when {
            r == "MISSING" -> throw BrowserException("找不到编号为 $index 的元素，请先调用 browser_snapshot 获取最新编号")
            r.startsWith("ERR:") -> throw BrowserException("点击失败：${r.removePrefix("ERR:")}")
        }
        Thread.sleep(800)
        runCatching { waitReady(8_000) }
        return "已点击元素 [$index]。\n" + snapshot(5000)
    }

    fun type(index: Int, text: String, enter: Boolean = false, clear: Boolean = true): String {
        val textJson = JsonPrimitive(text).toString()
        val clearJs = if (clear) "true" else "false"
        val js = """
            (() => {
              const el = document.querySelector('[data-abz-idx="$index"]');
              if (!el) return 'MISSING';
              el.scrollIntoView({ block: 'center' });
              try { el.focus(); } catch (e) {}
              const tag = el.tagName.toLowerCase();
              const value = $textJson;
              const clear = $clearJs;
              if (tag === 'input' || tag === 'textarea') {
                const proto = tag === 'textarea' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
                const desc = Object.getOwnPropertyDescriptor(proto, 'value');
                const current = el.value || '';
                const next = clear ? value : (current + value);
                if (desc && desc.set) desc.set.call(el, next); else el.value = next;
                el.dispatchEvent(new Event('input', { bubbles: true }));
                el.dispatchEvent(new Event('change', { bubbles: true }));
                return 'OK';
              }
              if (tag === 'select') {
                el.value = value;
                el.dispatchEvent(new Event('change', { bubbles: true }));
                return 'OK';
              }
              if (el.isContentEditable) {
                const current = el.innerText || '';
                el.innerText = clear ? value : (current + value);
                el.dispatchEvent(new InputEvent('input', { bubbles: true }));
                return 'OK';
              }
              return 'NOT_EDITABLE';
            })()
        """.trimIndent()
        val r = evaluate(js)
        when {
            r == "MISSING" -> throw BrowserException("找不到编号为 $index 的元素，请先调用 browser_snapshot 获取最新编号")
            r == "NOT_EDITABLE" -> throw BrowserException("编号为 $index 的元素不是输入框，无法输入文本")
        }
        if (enter) {
            pressEnter()
            Thread.sleep(800)
            runCatching { waitReady(8_000) }
        }
        return if (enter) {
            "已在元素 [$index] 输入文本并按下回车。\n" + snapshot(5000)
        } else {
            "已在元素 [$index] 输入文本：${text.take(80)}"
        }
    }

    private fun sendKeyEvent(spec: BrowserKeySpec) {
        val base = buildJsonObject {
            put("key", spec.key)
            put("code", spec.code)
            put("windowsVirtualKeyCode", spec.vk)
            put("nativeVirtualKeyCode", spec.vk)
        }
        send("Input.dispatchKeyEvent", buildJsonObject { put("type", "rawKeyDown"); base.forEach { (k, v) -> put(k, v) } })
        if (spec.text != null) {
            send(
                "Input.dispatchKeyEvent",
                buildJsonObject {
                    put("type", "char")
                    put("text", spec.text)
                    put("unmodifiedText", spec.text)
                    base.forEach { (k, v) -> put(k, v) }
                },
            )
        }
        send("Input.dispatchKeyEvent", buildJsonObject { put("type", "keyUp"); base.forEach { (k, v) -> put(k, v) } })
    }

    private fun pressEnter() = sendKeyEvent(BrowserKeySpec("Enter", "Enter", 13, "\r"))

    fun pressKey(raw: String) {
        val spec = browserKeySpec(raw) ?: throw BrowserException("不支持的按键：$raw（可用：enter、tab、esc、space、backspace、delete、arrowup/down/left/right、home、end、pageup、pagedown）")
        sendKeyEvent(spec)
        Thread.sleep(300)
    }

    fun evaluateScript(expression: String, maxChars: Int = 8000): String {
        if (expression.isBlank()) throw BrowserException("缺少要执行的脚本 expression")
        val value = evaluate(expression)
        val shown = if (value.length <= maxChars) value else value.take(maxChars) + "\n…（返回值过长，已截断）"
        return if (shown.isBlank()) "脚本已执行，返回值为空。" else "脚本返回值：\n$shown"
    }

    fun scroll(direction: String, pages: Double): String {
        val factor = when (direction.lowercase()) {
            "up" -> -pages
            "top" -> -100000.0
            "bottom" -> 100000.0
            else -> pages
        }
        evaluate("(() => { window.scrollBy(0, ${factor * 700.0}); return 'OK'; })()")
        Thread.sleep(350)
        return "已滚动（$direction）。\n" + snapshot(5000)
    }

    fun screenshot(): String {
        val res = send("Page.captureScreenshot", buildJsonObject { put("format", "png") }, 30_000)
        val b64 = (res["data"] as? JsonPrimitive)?.content ?: throw BrowserException("截图失败：浏览器未返回图片数据")
        val dir = File(platformDataDir(), "browser-screenshots").apply { mkdirs() }
        val file = File(dir, "browser-${System.currentTimeMillis()}.png")
        val bytes = Base64.getDecoder().decode(b64)
        file.writeBytes(bytes)
        lastShotBase64.set(b64)
        return "页面截图已保存：${file.absolutePath}\n截图已附带在工具结果中供你查看页面效果。"
    }

    fun close() {
        if (closed) return
        closed = true
        failPending("浏览器已关闭")
        runCatching { ws?.close(1000, "bye") }
        ws = null
        runCatching {
            process.toHandle().descendants().forEach { runCatching { it.destroy() } }
        }
        runCatching { process.destroy() }
        runCatching {
            if (!process.waitFor(2000, TimeUnit.MILLISECONDS)) {
                process.toHandle().descendants().forEach { runCatching { it.destroyForcibly() } }
                process.destroyForcibly()
            }
        }
        runCatching { client.dispatcher.executorService.shutdown() }
        runCatching { client.connectionPool.evictAll() }
    }

    private fun formatSnapshot(raw: String, maxChars: Int): String {
        val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
            ?: throw BrowserException("页面快照解析失败")
        fun prim(o: JsonObject, key: String): String = (o[key] as? JsonPrimitive)?.content.orEmpty()
        val title = prim(obj, "title")
        val url = prim(obj, "url")
        val body = prim(obj, "text")
        val items = obj["items"] as? JsonArray ?: JsonArray(emptyList())
        val out = buildString {
            append("页面标题：").append(title.ifBlank { "（无）" }).append('\n')
            append("页面地址：").append(url).append('\n')
            if (items.isNotEmpty()) {
                append("可交互元素（用编号调用 browser_click / browser_type）：\n")
                for (el in items) {
                    val o = el as? JsonObject ?: continue
                    append('[').append(prim(o, "i")).append("] ").append(prim(o, "tag")).append(" \"")
                    append(prim(o, "text")).append('"')
                    if (prim(o, "href").isNotBlank()) append(" -> ").append(prim(o, "href"))
                    append('\n')
                }
            } else {
                append("可交互元素：无\n")
            }
            if (body.isNotBlank()) append("页面正文：\n").append(body).append('\n')
        }
        return if (out.length <= maxChars) out.trimEnd() else out.take(maxChars) + "\n…（页面内容过长，已截断）"
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }

        private val SNAPSHOT_JS = """
            (() => {
              document.querySelectorAll('[data-abz-idx]').forEach(e => e.removeAttribute('data-abz-idx'));
              const visible = el => {
                const r = el.getBoundingClientRect();
                const s = window.getComputedStyle(el);
                return r.width > 0 && r.height > 0 && s.visibility !== 'hidden' && s.display !== 'none';
              };
              const clean = (s, n) => (s || '').replace(/\s+/g, ' ').trim().slice(0, n);
              const items = [];
              const sel = 'a[href], button, input, textarea, select, [role="button"], [role="link"], [role="textbox"], [contenteditable="true"]';
              let idx = 0;
              for (const el of document.querySelectorAll(sel)) {
                if (idx >= 80) break;
                if (!visible(el)) continue;
                const tag = el.tagName.toLowerCase();
                const type = (el.getAttribute('type') || '').toLowerCase();
                let text = '';
                if (tag === 'input' || tag === 'textarea') {
                  text = el.getAttribute('placeholder') || el.getAttribute('aria-label') || el.value || '';
                } else {
                  text = el.innerText || el.getAttribute('aria-label') || el.getAttribute('title') || el.value || '';
                }
                text = clean(text, 60);
                if (!text && tag === 'a') text = clean(el.getAttribute('href'), 60);
                if (!text && (tag === 'input' || tag === 'textarea')) text = type || 'input';
                el.setAttribute('data-abz-idx', String(idx));
                let href = '';
                if (tag === 'a') href = clean(el.getAttribute('href'), 120);
                items.push({ i: idx, tag: tag + ((tag === 'input' && type) ? '[' + type + ']' : ''), text: text, href: href });
                idx++;
              }
              const bodyText = clean(document.body ? document.body.innerText : '', 7000);
              return JSON.stringify({ title: document.title || '', url: location.href, text: bodyText, items: items });
            })()
        """.trimIndent()

        private fun normalizeUrl(raw: String): String {
            val s = raw.trim()
            if (s.isEmpty()) throw BrowserException("缺少 url 参数")
            if (s.startsWith("http://", true) || s.startsWith("https://", true) || s.startsWith("file://", true) ||
                s.startsWith("about:", true) || s.startsWith("data:", true)
            ) return s
            val host = s.substringBefore('/').substringBefore(':').lowercase()
            return (if (host == "localhost" || host == "127.0.0.1" || host == "[::1]") "http://" else "https://") + s
        }

        private fun httpCall(client: OkHttpClient, url: String, put: Boolean = false): Pair<Int, String> {
            val builder = Request.Builder().url(url)
            if (put) builder.put(ByteArray(0).toRequestBody(null)) else builder.get()
            client.newCall(builder.build()).execute().use { resp ->
                return resp.code to (resp.body?.string().orEmpty())
            }
        }

        private fun waitForDevtools(client: OkHttpClient, port: Int, process: Process) {
            val deadline = System.currentTimeMillis() + 20_000
            while (System.currentTimeMillis() < deadline) {
                if (!process.isAlive) {
                    throw BrowserException("浏览器进程已退出（exit=${runCatching { process.exitValue() }.getOrNull()}）")
                }
                val ok = runCatching { httpCall(client, "http://127.0.0.1:$port/json/version").first == 200 }.getOrDefault(false)
                if (ok) return
                Thread.sleep(200)
            }
            throw BrowserException("等待浏览器调试端口超时（端口 $port）")
        }

        private fun findPageTarget(client: OkHttpClient, port: Int): JsonObject {
            val (_, listBody) = httpCall(client, "http://127.0.0.1:$port/json/list")
            val arr = runCatching { json.parseToJsonElement(listBody).jsonArray }.getOrNull()
            val pages = arr?.mapNotNull { it as? JsonObject }.orEmpty()
                .filter { (it["type"] as? JsonPrimitive)?.content == "page" && (it["webSocketDebuggerUrl"] as? JsonPrimitive)?.content?.startsWith("ws") == true }
            pages.firstOrNull { (it["url"] as? JsonPrimitive)?.content == "about:blank" }?.let { return it }
            pages.firstOrNull()?.let { return it }
            // 没有 page 目标时新建；新版本 Chromium 要求 PUT，旧版本为 GET
            val (code, body) = runCatching { httpCall(client, "http://127.0.0.1:$port/json/new?url=about:blank", put = true) }
                .getOrElse { httpCall(client, "http://127.0.0.1:$port/json/new?url=about:blank", put = false) }
            val obj = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
            if (obj != null && (obj["webSocketDebuggerUrl"] as? JsonPrimitive)?.content?.startsWith("ws") == true) return obj
            throw BrowserException("无法获取浏览器页面调试地址（HTTP $code）：${body.take(200)}")
        }

        internal fun buildBrowserArgs(exe: String, port: Int, profileDir: File, visible: Boolean): List<String> {
            val args = mutableListOf<String>()
            args += exe
            if (!visible) args += "--headless=new"
            args += listOf(
                "--remote-debugging-port=$port",
                "--user-data-dir=${profileDir.absolutePath}",
                "--no-first-run",
                "--no-default-browser-check",
                "--disable-extensions",
                "--disable-popup-blocking",
                "--window-size=1280,900",
            )
            if (visible) {
                args += "--new-window"
            } else {
                args += "--hide-scrollbars"
            }
            args += "about:blank"
            return args
        }

        fun launch(visible: Boolean = false, profileSubdir: String = "browser-profile"): BrowserSession {
            val exe = findBrowserExecutable()
                ?: throw BrowserException("未找到可用的 Chromium 浏览器（Edge / Chrome），无法启动内置浏览器")
            val port = ServerSocket(0).use { it.localPort }
            val profileDir = File(platformDataDir(), profileSubdir).apply { mkdirs() }
            val args = buildBrowserArgs(exe, port, profileDir, visible)
            val pb = ProcessBuilder(args)
            pb.redirectErrorStream(true)
            pb.redirectOutput(ProcessBuilder.Redirect.DISCARD)
            val process = try {
                pb.start()
            } catch (t: Throwable) {
                throw BrowserException("启动浏览器失败：${t.message ?: "未知错误"}")
            }
            val client = OkHttpClient.Builder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .build()
            try {
                waitForDevtools(client, port, process)
                val target = findPageTarget(client, port)
                val wsUrl = (target["webSocketDebuggerUrl"] as? JsonPrimitive)?.content
                    ?: throw BrowserException("浏览器未返回调试 WebSocket 地址")
                val session = BrowserSession(process, profileDir, port, client, visible)
                session.connect(wsUrl)
                session.send("Page.enable")
                session.send("Runtime.enable")
                return session
            } catch (t: Throwable) {
                runCatching { process.toHandle().descendants().forEach { it.destroyForcibly() } }
                runCatching { process.destroyForcibly() }
                runCatching { client.dispatcher.executorService.shutdown() }
                runCatching { client.connectionPool.evictAll() }
                throw if (t is BrowserException) t else BrowserException("启动内置浏览器失败：${t.message ?: "未知错误"}")
            }
        }
    }
}