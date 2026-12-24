package com.abzmdbzb.chat.core.tools

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * 内置浏览器工具（Windows 桌面端）：Agent 可按需启动无头 Edge/Chrome，
 * 通过 `browser_open` → `browser_snapshot` → `browser_click` / `browser_type` 与网页交互。
 * 会话只在第一次调用工具时启动，应用退出时自动关闭浏览器进程。
 */
object BrowserTools {
    private const val MAX_OUTPUT = 10_000
    private val lock = Any()
    private var session: BrowserSession? = null

    init {
        runCatching {
            Runtime.getRuntime().addShutdownHook(Thread({ shutdown() }, "abz-browser-shutdown"))
        }
    }

    fun defs(): List<ToolDef> = listOf(openDef(), snapshotDef(), clickDef(), typeDef(), scrollDef(), screenshotDef(), closeDef())

    fun shutdown() {
        synchronized(lock) {
            runCatching { session?.close() }
            session = null
        }
    }

    private fun <T> withSession(requireExisting: Boolean, block: (BrowserSession) -> T): T = synchronized(lock) {
        val current = session
        if (current != null && !current.isAlive) {
            runCatching { current.close() }
            session = null
        }
        val active = session ?: if (requireExisting) {
            throw BrowserException("浏览器尚未打开，请先调用 browser_open 打开网页")
        } else {
            BrowserSession.launch().also { session = it }
        }
        try {
            block(active)
        } catch (t: Throwable) {
            if (!active.isAlive) {
                runCatching { active.close() }
                if (session === active) session = null
            }
            throw t
        }
    }

    private fun truncate(text: String): String =
        if (text.length <= MAX_OUTPUT) text else text.take(MAX_OUTPUT) + "\n…（内容过长，已截断）"

    private fun arg(args: JsonObject, key: String): String =
        (args[key] as? JsonPrimitive)?.content?.trim().orEmpty()

    private fun argInt(args: JsonObject, key: String): Int? =
        (args[key] as? JsonPrimitive)?.content?.trim()?.toIntOrNull()

    private fun argBool(args: JsonObject, key: String, default: Boolean): Boolean =
        (args[key] as? JsonPrimitive)?.booleanOrNull ?: default

    private fun openDef() = ToolDef(
        name = "browser_open",
        description = "用内置浏览器（无头 Edge/Chrome）打开网页并返回页面快照：标题、地址、可交互元素编号与正文。需要登录、点击、填表或查看动态页面时使用；打开后可继续调用 browser_snapshot / browser_click / browser_type 等工具。",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("url") {
                    put("type", "string")
                    put("description", "要打开的网址；没有协议时自动补 https://（localhost 补 http://）")
                }
            }
            put("required", kotlinx.serialization.json.buildJsonArray { add(JsonPrimitive("url")) })
        },
        requiresApproval = false,
        readOnly = true,
        handler = { args ->
            val url = arg(args, "url")
            if (url.isEmpty()) throw IllegalArgumentException("缺少 url 参数")
            withSession(requireExisting = false) { s ->
                s.navigate(url)
                truncate(s.snapshot())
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
        description = "点击当前页面中浏览器快照里编号为 index 的可交互元素（链接、按钮、输入框等），点击后自动返回最新页面快照。",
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

    private fun screenshotDef() = ToolDef(
        name = "browser_screenshot",
        description = "截取当前浏览器页面为 PNG 图片并保存到应用数据目录，返回图片绝对路径，供用户查看页面效果。",
        parameters = buildJsonObject { put("type", "object"); putJsonObject("properties") {} },
        requiresApproval = false,
        readOnly = true,
        handler = { withSession(requireExisting = true) { s -> s.screenshot() } },
    )

    private fun closeDef() = ToolDef(
        name = "browser_close",
        description = "关闭内置浏览器会话并结束无头浏览器进程。任务不需要继续操作网页时调用以释放资源。",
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
                    "内置浏览器已关闭"
                }
            }
        },
    )
}