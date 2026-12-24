package com.abzmdbzb.chat.core.tools

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * 电脑操控工具（Windows 桌面端）：截屏（同时把截图作为视觉输入返回给模型）、鼠标点击 / 移动 / 拖拽 / 滚轮、
 * 键盘输入与快捷键、窗口枚举 / 切换、启动应用与剪贴板读写。
 * 坐标默认基于最近一次 computer_screenshot 返回的图片像素坐标，工具内部会换算回屏幕实际坐标。
 */
object ComputerTools {
    private val shared = ComputerController()

    fun defs(controller: ComputerController = shared): List<ToolDef> = listOf(
        screenshotDef(controller),
        windowsDef(controller),
        scrollDef(controller),
        clipboardGetDef(controller),
        clickDef(controller),
        moveDef(controller),
        dragDef(controller),
        typeDef(controller),
        keyDef(controller),
        focusWindowDef(controller),
        openAppDef(controller),
        clipboardSetDef(controller),
    )

    private fun arg(args: JsonObject, key: String): String = (args[key] as? JsonPrimitive)?.content?.trim().orEmpty()

    private fun argInt(args: JsonObject, key: String): Int? = (args[key] as? JsonPrimitive)?.content?.trim()?.toIntOrNull()

    private fun argLong(args: JsonObject, key: String): Long? = (args[key] as? JsonPrimitive)?.content?.trim()?.toLongOrNull()

    private fun req(vararg keys: String) = buildJsonArray { keys.forEach { add(it) } }

    private fun screenshotDef(c: ComputerController) = ToolDef(
        name = "computer_screenshot",
        description = "截取电脑屏幕并保存为 PNG，同时把截图作为视觉输入返回给你查看。操控电脑前先调用它确认当前界面；之后鼠标动作的 x、y 坐标按这张图片的像素坐标给出（工具自动换算为屏幕坐标）。多显示器可用 screen 指定屏幕编号（默认 0）。",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("screen") {
                    put("type", "integer")
                    put("description", "屏幕编号，从 0 开始，默认 0（主屏）")
                }
            }
        },
        requiresApproval = false,
        readOnly = true,
        images = { listOfNotNull(c.lastScreenshotBase64()) },
        handler = { args ->
            val screen = argInt(args, "screen") ?: 0
            c.screenshot(screen)
        },
    )

    private fun windowsDef(c: ComputerController) = ToolDef(
        name = "computer_windows",
        description = "列出当前可见的顶层窗口（标题、窗口句柄 hwnd、进程号 pid、是否当前活动 / 最小化），用于找到要切换或操作的应用窗口。",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("filter") {
                    put("type", "string")
                    put("description", "可选，只显示标题包含该关键词的窗口（不区分大小写）")
                }
            }
        },
        requiresApproval = false,
        readOnly = true,
        handler = { args -> c.listWindows(arg(args, "filter")) },
    )

    private fun scrollDef(c: ComputerController) = ToolDef(
        name = "computer_scroll",
        description = "在电脑屏幕上滚动鼠标滚轮。可用 x、y（图片像素坐标，需同时提供）把鼠标移到指定位置再滚动；不提供则滚动当前鼠标位置。",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("direction") {
                    put("type", "string")
                    put("description", "滚动方向：down（默认）/ up")
                }
                putJsonObject("amount") {
                    put("type", "integer")
                    put("description", "滚动格数，默认 3，范围 1-20")
                }
                putJsonObject("x") {
                    put("type", "integer")
                    put("description", "可选，滚动位置 x（最近一次截图图片像素坐标）")
                }
                putJsonObject("y") {
                    put("type", "integer")
                    put("description", "可选，滚动位置 y（最近一次截图图片像素坐标）")
                }
            }
        },
        requiresApproval = false,
        readOnly = true,
        handler = { args ->
            val x = argInt(args, "x")
            val y = argInt(args, "y")
            if ((x == null) != (y == null)) throw IllegalArgumentException("x 和 y 需要同时提供，或都不提供")
            c.scroll(arg(args, "direction").ifEmpty { "down" }, argInt(args, "amount") ?: 3, x, y)
        },
    )

    private fun clipboardGetDef(c: ComputerController) = ToolDef(
        name = "computer_clipboard_get",
        description = "读取系统剪贴板中的文本内容。",
        parameters = buildJsonObject { put("type", "object"); putJsonObject("properties") {} },
        requiresApproval = false,
        readOnly = true,
        handler = { c.getClipboard() },
    )

    private fun clickDef(c: ComputerController) = ToolDef(
        name = "computer_click",
        description = "在电脑屏幕上用鼠标点击指定位置。x、y 使用最近一次 computer_screenshot 图片的像素坐标（工具自动换算为屏幕坐标）；button 支持 left（默认）/ right / middle，clicks 支持 1（默认）/ 2（双击）/ 3。操作前建议先截图定位，操作后重新截图确认。",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("x") { put("type", "integer"); put("description", "点击位置 x（截图图片像素坐标）") }
                putJsonObject("y") { put("type", "integer"); put("description", "点击位置 y（截图图片像素坐标）") }
                putJsonObject("button") { put("type", "string"); put("description", "鼠标按键：left / right / middle，默认 left") }
                putJsonObject("clicks") { put("type", "integer"); put("description", "点击次数：1 单击、2 双击，默认 1") }
            }
            put("required", req("x", "y"))
        },
        requiresApproval = true,
        readOnly = false,
        handler = { args ->
            val x = argInt(args, "x") ?: throw IllegalArgumentException("缺少整数参数 x")
            val y = argInt(args, "y") ?: throw IllegalArgumentException("缺少整数参数 y")
            c.click(x, y, arg(args, "button").ifEmpty { "left" }, argInt(args, "clicks") ?: 1)
        },
    )

    private fun moveDef(c: ComputerController) = ToolDef(
        name = "computer_move",
        description = "把鼠标移动（悬停）到指定位置，用于触发悬停菜单或提示。x、y 使用最近一次 computer_screenshot 图片的像素坐标。",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("x") { put("type", "integer"); put("description", "目标位置 x（截图图片像素坐标）") }
                putJsonObject("y") { put("type", "integer"); put("description", "目标位置 y（截图图片像素坐标）") }
            }
            put("required", req("x", "y"))
        },
        requiresApproval = true,
        readOnly = false,
        handler = { args ->
            val x = argInt(args, "x") ?: throw IllegalArgumentException("缺少整数参数 x")
            val y = argInt(args, "y") ?: throw IllegalArgumentException("缺少整数参数 y")
            c.move(x, y)
        },
    )

    private fun dragDef(c: ComputerController) = ToolDef(
        name = "computer_drag",
        description = "按住鼠标从一个位置拖拽到另一个位置（如拖动窗口、选中文字、拖动滑块）。坐标使用最近一次 computer_screenshot 图片的像素坐标。",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("x1") { put("type", "integer"); put("description", "起点 x（截图图片像素坐标）") }
                putJsonObject("y1") { put("type", "integer"); put("description", "起点 y（截图图片像素坐标）") }
                putJsonObject("x2") { put("type", "integer"); put("description", "终点 x（截图图片像素坐标）") }
                putJsonObject("y2") { put("type", "integer"); put("description", "终点 y（截图图片像素坐标）") }
                putJsonObject("button") { put("type", "string"); put("description", "鼠标按键：left（默认）/ right / middle") }
            }
            put("required", req("x1", "y1", "x2", "y2"))
        },
        requiresApproval = true,
        readOnly = false,
        handler = { args ->
            val x1 = argInt(args, "x1") ?: throw IllegalArgumentException("缺少整数参数 x1")
            val y1 = argInt(args, "y1") ?: throw IllegalArgumentException("缺少整数参数 y1")
            val x2 = argInt(args, "x2") ?: throw IllegalArgumentException("缺少整数参数 x2")
            val y2 = argInt(args, "y2") ?: throw IllegalArgumentException("缺少整数参数 y2")
            c.drag(x1, y1, x2, y2, arg(args, "button").ifEmpty { "left" })
        },
    )

    private fun typeDef(c: ComputerController) = ToolDef(
        name = "computer_type",
        description = "向当前焦点位置输入文本（支持中文、英文、Emoji 与多行文本，通过剪贴板粘贴实现）。输入前先用 computer_click 或 computer_key 把焦点放到目标输入框。",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("text") { put("type", "string"); put("description", "要输入的文本") }
            }
            put("required", req("text"))
        },
        requiresApproval = true,
        readOnly = false,
        handler = { args ->
            val text = (args["text"] as? JsonPrimitive)?.content ?: throw IllegalArgumentException("缺少 text 参数")
            c.typeText(text)
        },
    )

    private fun keyDef(c: ComputerController) = ToolDef(
        name = "computer_key",
        description = "按下键盘按键或快捷键，例如 enter、esc、tab、backspace、f5、ctrl+c、ctrl+v、alt+tab、win+r、ctrl+shift+s。修饰键：ctrl / shift / alt / win。",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("key") { put("type", "string"); put("description", "按键或组合键，例如 enter、ctrl+c、alt+tab、win+r") }
            }
            put("required", req("key"))
        },
        requiresApproval = true,
        readOnly = false,
        handler = { args ->
            val key = arg(args, "key")
            if (key.isEmpty()) throw IllegalArgumentException("缺少 key 参数")
            c.pressKey(key)
        },
    )

    private fun focusWindowDef(c: ComputerController) = ToolDef(
        name = "computer_focus_window",
        description = "把指定窗口切换到前台（会先恢复最小化窗口）。用 hwnd（来自 computer_windows）或 title（窗口标题关键词）指定；操作前建议先 computer_windows 找到目标窗口。",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("hwnd") { put("type", "integer"); put("description", "窗口句柄 hwnd（computer_windows 返回的 hwnd）") }
                putJsonObject("title") { put("type", "string"); put("description", "窗口标题关键词（不区分大小写，匹配第一个可见窗口）") }
            }
        },
        requiresApproval = true,
        readOnly = false,
        handler = { args ->
            val hwnd = argLong(args, "hwnd")
            val title = arg(args, "title").ifEmpty { null }
            c.focusWindow(hwnd, title)
        },
    )

    private fun openAppDef(c: ComputerController) = ToolDef(
        name = "computer_open_app",
        description = "在电脑上启动应用、打开文件 / 文件夹或网址，例如 notepad、calc、msedge、C:\\path\\app.exe、D:\\docs 或 https://example.com。",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("target") { put("type", "string"); put("description", "应用名、可执行文件路径、文件夹路径、文档路径或网址") }
            }
            put("required", req("target"))
        },
        requiresApproval = true,
        readOnly = false,
        handler = { args ->
            val target = arg(args, "target")
            if (target.isEmpty()) throw IllegalArgumentException("缺少 target 参数")
            c.openApp(target)
        },
    )

    private fun clipboardSetDef(c: ComputerController) = ToolDef(
        name = "computer_clipboard_set",
        description = "把文本写入系统剪贴板（之后可以用 ctrl+v 粘贴到应用里）。",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("text") { put("type", "string"); put("description", "要写入剪贴板的文本") }
            }
            put("required", req("text"))
        },
        requiresApproval = true,
        readOnly = false,
        handler = { args ->
            val text = (args["text"] as? JsonPrimitive)?.content ?: throw IllegalArgumentException("缺少 text 参数")
            c.setClipboard(text)
        },
    )
}