package com.abzmdbzb.chat.core.tools

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * 内置浏览器工具（Windows 桌面端）：Agent 可按需启动 Edge/Chrome（默认无头，visible=true 时显示窗口），
 * 通过 `browser_open` → `browser_snapshot` → `browser_click` / `browser_type` / `browser_key` / `browser_eval` 与网页交互。
 * 会话只在第一次调用工具时启动，应用退出时自动关闭浏览器进程。
 */
object BrowserTools {
    private const val MAX_OUTPUT = 10_000
    private val lock = Any()
    internal val revision = kotlinx.coroutines.flow.MutableStateFlow(0L)

    internal fun <T> panel(block: (BrowserSession) -> T): T =
        withSession(requireExisting = false, fromPanel = true, block = block)
    private var session: BrowserSession? = null
    private var sessionVisible = false

    init {
        runCatching {
            Runtime.getRuntime().addShutdownHook(Thread({ shutdown() }, "abz-browser-shutdown"))
        }
    }

    fun defs(): List<ToolDef> = listOf(
        openDef(), snapshotDef(), clickDef(), typeDef(), keyDef(), waitDef(), evalDef(), scrollDef(), inspectDef(), screenshotDef(), closeDef(),
    )

    fun shutdown() {
        synchronized(lock) {
            runCatching { session?.close() }
            session = null
            sessionVisible = false
        }
    }

    private fun <T> withSession(requireExisting: Boolean, visible: Boolean? = null, fromPanel: Boolean = false, block: (BrowserSession) -> T): T = synchronized(lock) {
        val current = session
        if (current != null && !current.isAlive) {
            runCatching { current.close() }
            session = null
        }
        // 显式要求切换显示 / 无头模式时，关闭旧会话并按新模式重新启动
        if (session != null && visible != null && sessionVisible != visible) {
            runCatching { session?.close() }
            session = null
        }
        val active = session ?: if (requireExisting) {
            throw BrowserException("浏览器尚未打开，请先调用 browser_open 打开网页")
        } else {
            val show = visible == true
            BrowserSession.launch(show).also {
                session = it
                sessionVisible = show
            }
        }
        try {
            block(active).also { if (!fromPanel) revision.value++ }
        } catch (t: Throwable) {
            if (!active.isAlive) {
                runCatching { active.close() }
                if (session === active) {
                    session = null
                    sessionVisible = false
                }
            }
            throw t
        }
    }

    private fun currentScreenshotBase64(): List<String> = synchronized(lock) {
        session?.lastScreenshotBase64()?.let { listOf(it) } ?: emptyList()
    }

    private fun truncate(text: String, max: Int = MAX_OUTPUT): String =
        if (text.length <= max) text else text.take(max) + "\n…（内容过长，已截断）"

    private fun arg(args: JsonObject, key: String): String =
        (args[key] as? JsonPrimitive)?.content?.trim().orEmpty()

    private fun argInt(args: JsonObject, key: String): Int? =
        (args[key] as? JsonPrimitive)?.content?.trim()?.toIntOrNull()

    private fun argBool(args: JsonObject, key: String, default: Boolean): Boolean =
        (args[key] as? JsonPrimitive)?.booleanOrNull ?: default

    private fun openDef() = ToolDef(
        name = "browser_open",
        description = "用内置浏览器（Edge/Chrome）打开网页，自动等待加载完成且 DOM 短暂静默后返回页面快照：标题、地址、可交互元素编号与正文。默认无头运行；传 visible=true 会弹出可见浏览器窗口，方便用户看到操作过程。需要登录、点击、填表或查看动态页面时使用；打开后可继续调用 browser_wait / browser_snapshot / browser_click / browser_type / browser_key 等工具。",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("url") {
                    put("type", "string")
                    put("description", "要打开的网址；没有协议时自动补 https://（localhost 补 http://）")
                }
                putJsonObject("visible") {
                    put("type", "boolean")
                    put("description", "是否显示可见浏览器窗口，默认 false（无头）。仅在需要切换模式时传入；不传则保持当前模式。")
                }
            }
            put("required", kotlinx.serialization.json.buildJsonArray { add(JsonPrimitive("url")) })
        },
        requiresApproval = false,
        readOnly = true,
        handler = { args ->
            val url = arg(args, "url")
            if (url.isEmpty()) throw IllegalArgumentException("缺少 url 参数")
            val visible = (args["visible"] as? JsonPrimitive)?.booleanOrNull
            withSession(requireExisting = false, visible = visible) { s ->
                val settle = s.navigate(url)
                val mode = if (s.visible) "可见窗口模式" else "无头模式"
                val stateText = if (settle.settled) "页面已加载稳定（耗时 ${settle.waitedMs} ms）"
                    else "页面在 ${settle.waitedMs} ms 内仍有动态更新，若目标内容未显示请用 browser_wait 等待"
                "浏览器已打开（$mode，$stateText）。\n" + truncate(s.snapshot())
            }
        },
    )

    private fun snapshotDef() = ToolDef(
        name = "browser_snapshot",
        description = "获取当前内置浏览器页面的最新快照（标题、地址、可交互元素编号、正文）。每次点击或页面跳转后应重新获取，编号以最新快照为准。",
        parameters = buildJsonObject { put("type", "object"); putJsonObject("properties") {} },
        requiresApproval = false,
        readOnly = true,
        handler = { withSession(requireExisting = true) { s -> truncate(s.snapshot()) } },
    )

    private fun clickDef() = ToolDef(
        name = "browser_click",
        description = "点击当前页面中浏览器快照里编号为 index 的可交互元素（链接、按钮、输入框等）。点击后会自动等待页面跳转与 DOM 静默（最多 8 秒）再返回最新页面快照；若返回提示页面仍在更新，可再调用 browser_wait。",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("index") {
                    put("type", "integer")
                    put("description", "browser_snapshot 中可交互元素前的编号，例如 0")
                }
            }
            put("required", kotlinx.serialization.json.buildJsonArray { add(JsonPrimitive("index")) })
        },
        requiresApproval = true,
        readOnly = false,
        handler = { args ->
            val index = argInt(args, "index") ?: throw IllegalArgumentException("缺少整数参数 index")
            withSession(requireExisting = true) { s -> truncate(s.click(index)) }
        },
    )

    private fun typeDef() = ToolDef(
        name = "browser_type",
        description = "在浏览器快照里编号为 index 的输入框 / 文本域 / 下拉框中输入文本。默认覆盖原有内容并触发 input/change 事件；enter=true 时会再按回车提交。",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("index") {
                    put("type", "integer")
                    put("description", "输入框在 browser_snapshot 中的编号")
                }
                putJsonObject("text") {
                    put("type", "string")
                    put("description", "要输入的文本")
                }
                putJsonObject("enter") {
                    put("type", "boolean")
                    put("description", "输入后是否按回车，默认 false")
                }
                putJsonObject("clear") {
                    put("type", "boolean")
                    put("description", "是否先清空原内容，默认 true；false 表示追加")
                }
            }
            put("required", kotlinx.serialization.json.buildJsonArray { add(JsonPrimitive("index")); add(JsonPrimitive("text")) })
        },
        requiresApproval = true,
        readOnly = false,
        handler = { args ->
            val index = argInt(args, "index") ?: throw IllegalArgumentException("缺少整数参数 index")
            val text = arg(args, "text")
            val enter = argBool(args, "enter", false)
            val clear = argBool(args, "clear", true)
            withSession(requireExisting = true) { s -> truncate(s.type(index, text, enter, clear)) }
        },
    )

    private fun keyDef() = ToolDef(
        name = "browser_key",
        description = "在浏览器当前页面按下按键（发送到当前焦点元素），用于回车提交、Tab 切换焦点、Esc 关闭弹层、方向键翻页或滚动等。",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("key") {
                    put("type", "string")
                    put("description", "按键名：enter / tab / esc / space / backspace / delete / arrowup / arrowdown / arrowleft / arrowright / home / end / pageup / pagedown")
                }
            }
            put("required", kotlinx.serialization.json.buildJsonArray { add(JsonPrimitive("key")) })
        },
        requiresApproval = true,
        readOnly = false,
        handler = { args ->
            val key = arg(args, "key")
            if (key.isEmpty()) throw IllegalArgumentException("缺少 key 参数")
            withSession(requireExisting = true) { s ->
                val note = s.pressKey(key)
                "已按下按键：$key（$note）\n" + truncate(s.snapshot(5000))
            }
        },
    )

    private fun waitDef() = ToolDef(
        name = "browser_wait",
        description = "等待当前页面中的条件满足后再返回：可等某段文本出现（或 gone=true 等它消失）、某快照编号元素出现且可见（或消失），也可等某个 CSS 选择器元素出现/消失。用于点击提交、表单回车、SPA 异步加载后内容还没渲染出来的场景；每 250ms 检查一次，超时上限 15000ms，满足后会自动返回最新页面快照。",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("text") {
                    put("type", "string")
                    put("description", "要等待出现的页面可见文本（忽略多余空白和大小写）；与 index / selector 三选一")
                }
                putJsonObject("index") {
                    put("type", "integer")
                    put("description", "要等待的快照元素编号（如 3 表示 [3] 元素）；页面尚未渲染该编号时请改用 text 或 selector")
                }
                putJsonObject("selector") {
                    put("type", "string")
                    put("description", "要等待的 CSS 选择器，例如 .result-list 或 #submit-btn；元素需可见（宽高大于 0 且非隐藏）")
                }
                putJsonObject("gone") {
                    put("type", "boolean")
                    put("description", "默认 false 表示等待出现；true 表示等待文本/元素消失（或加载提示转圈消失）")
                }
                putJsonObject("timeoutMs") {
                    put("type", "integer")
                    put("description", "最长等待毫秒数，默认 15000，范围 500–15000")
                }
            }
        },
        requiresApproval = false,
        readOnly = true,
        handler = { args ->
            val text = (args["text"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
            val index = argInt(args, "index")
            val selector = (args["selector"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
            val gone = argBool(args, "gone", false)
            val timeoutMs = argInt(args, "timeoutMs")?.toLong() ?: 15_000L
            withSession(requireExisting = true) { s ->
                truncate(s.waitForCondition(text = text, index = index, selector = selector, gone = gone, timeoutMs = timeoutMs))
            }
        },
    )

    private fun evalDef() = ToolDef(
        name = "browser_eval",
        description = "在当前浏览器页面中执行 JavaScript 表达式并返回结果（支持 Promise），用于提取页面数据、读取 DOM 属性或执行复杂交互。",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("expression") {
                    put("type", "string")
                    put("description", "要执行的 JavaScript 表达式，例如 document.title 或 JSON.stringify([...])")
                }
            }
            put("required", kotlinx.serialization.json.buildJsonArray { add(JsonPrimitive("expression")) })
        },
        requiresApproval = true,
        readOnly = false,
        handler = { args ->
            val expression = arg(args, "expression")
            if (expression.isEmpty()) throw IllegalArgumentException("缺少 expression 参数")
            withSession(requireExisting = true) { s -> truncate(s.evaluateScript(expression), MAX_OUTPUT) }
        },
    )

    private fun scrollDef() = ToolDef(
        name = "browser_scroll",
        description = "滚动当前浏览器页面并返回最新页面快照，用于加载懒加载内容或查看下方内容。",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("direction") {
                    put("type", "string")
                    put("description", "滚动方向：down（默认）/ up / top / bottom")
                }
                putJsonObject("pages") {
                    put("type", "number")
                    put("description", "滚动页数，默认 1")
                }
            }
        },
        requiresApproval = false,
        readOnly = true,
        handler = { args ->
            val direction = arg(args, "direction").ifEmpty { "down" }
            val pages = (args["pages"] as? JsonPrimitive)?.content?.toDoubleOrNull()?.coerceIn(0.25, 20.0) ?: 1.0
            withSession(requireExisting = true) { s -> truncate(s.scroll(direction, pages)) }
        },
    )

    private fun inspectDef() = ToolDef(
        name = "browser_inspect",
        description = "按 CSS 选择器或坐标点检查页面元素（对齐 OpenChamber Preview）：返回元素标签、文本、位置与尺寸、computed styles、HTML 片段、页面 JS 错误，并附带当前页面截图；用于 UI 布局与样式调试。",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("selector") {
                    put("type", "string")
                    put("description", "CSS 选择器；与 x/y 二选一，均留空时检查 body")
                }
                putJsonObject("x") {
                    put("type", "number")
                    put("description", "元素中心横坐标（与 y 同时使用，按 document.elementFromPoint 定位）")
                }
                putJsonObject("y") {
                    put("type", "number")
                    put("description", "元素中心纵坐标（与 x 同时使用）")
                }
                putJsonObject("includeScreenshot") {
                    put("type", "boolean")
                    put("description", "是否同时截取页面截图，默认 true")
                }
            }
        },
        requiresApproval = false,
        readOnly = true,
        images = { currentScreenshotBase64() },
        handler = { args ->
            val selector = arg(args, "selector")
            val x = argInt(args, "x")
            val y = argInt(args, "y")
            val withShot = argBool(args, "includeScreenshot", true)
            withSession(requireExisting = true) { s -> truncate(s.inspectElement(selector, x, y, withShot), MAX_OUTPUT) }
        },
    )

    private fun screenshotDef() = ToolDef(
        name = "browser_screenshot",
        description = "截取当前浏览器页面为 PNG 图片并保存到应用数据目录，返回图片绝对路径；截图同时会作为视觉输入附在工具结果中供模型查看页面效果。",
        parameters = buildJsonObject { put("type", "object"); putJsonObject("properties") {} },
        requiresApproval = false,
        readOnly = true,
        images = { currentScreenshotBase64() },
        handler = { withSession(requireExisting = true) { s -> s.screenshot() } },
    )

    private fun closeDef() = ToolDef(
        name = "browser_close",
        description = "关闭内置浏览器会话并结束浏览器进程。任务不需要继续操作网页时调用以释放资源。",
        parameters = buildJsonObject { put("type", "object"); putJsonObject("properties") {} },
        requiresApproval = false,
        readOnly = true,
        handler = {
            synchronized(lock) {
                if (session == null) {
                    "浏览器未在运行"
                } else {
                    runCatching { session?.close() }
                    session = null
                    sessionVisible = false
                    "内置浏览器已关闭"
                }
            }
        },
    )
}