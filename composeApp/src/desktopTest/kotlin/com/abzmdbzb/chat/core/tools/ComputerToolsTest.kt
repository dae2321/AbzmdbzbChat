package com.abzmdbzb.chat.core.tools

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private class FakeRobotBackend : ComputerRobotBackend {
    val bounds = Rectangle(100, 50, 2560, 1440)
    var captureSize = Pair(2560, 1440)
    var clipboard = ""
    val clickCalls = mutableListOf<Triple<Point, String, Int>>()
    val moves = mutableListOf<Point>()
    val drags = mutableListOf<List<Any>>()
    val wheels = mutableListOf<Triple<Point?, String, Int>>()
    val typed = mutableListOf<String>()
    val keys = mutableListOf<String>()
    var pointer = Point(0, 0)

    override fun screenCount(): Int = 1
    override fun screenBounds(index: Int): Rectangle = bounds
    override fun capture(bounds: Rectangle): BufferedImage {
        val (w, h) = captureSize
        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics()
        g.color = java.awt.Color(30, 90, 160)
        g.fillRect(0, 0, w, h)
        g.color = java.awt.Color(240, 240, 240)
        g.fillRect(20, 20, w / 3, h / 4)
        g.dispose()
        return img
    }
    override fun pointerLocation(): Point = pointer
    override fun moveMouse(x: Int, y: Int) { moves.add(Point(x, y)); pointer = Point(x, y) }
    override fun mouseClick(x: Int, y: Int, button: String, clicks: Int) { clickCalls.add(Triple(Point(x, y), button, clicks)) }
    override fun mouseDrag(x1: Int, y1: Int, x2: Int, y2: Int, button: String) {
        drags.add(listOf(Point(x1, y1), Point(x2, y2), button))
    }
    override fun mouseWheel(x: Int?, y: Int?, direction: String, amount: Int) {
        wheels.add(Triple(if (x != null && y != null) Point(x, y) else null, direction, amount))
    }
    override fun typeText(text: String) { typed.add(text) }
    override fun pressKey(combo: String) { keys.add(combo) }
    override fun clipboardGet(): String = clipboard
    override fun clipboardSet(text: String) { clipboard = text }
}

private class FakeWindowBackend : WindowBackend {
    var windows = listOf(
        WindowInfo(101, 1001, "记事本 - 未命名", active = true),
        WindowInfo(202, 1002, "Chrome - 百度一下", active = false, minimized = true),
        WindowInfo(303, 1003, "Edge 浏览器", active = false),
    )
    val focused = mutableListOf<Pair<Long?, String?>>()
    val launched = mutableListOf<String>()
    var focusResult: WindowInfo? = null

    override fun listWindows(): List<WindowInfo> = windows

    override fun focusWindow(hwnd: Long?, title: String?): WindowInfo? {
        focused.add(hwnd to title)
        focusResult?.let { return it }
        val target = windows.firstOrNull { w ->
            (hwnd != null && w.hwnd == hwnd) || (!title.isNullOrBlank() && w.title.contains(title, ignoreCase = true))
        } ?: return null
        return target.copy(active = true)
    }

    override fun launch(target: String) { launched.add(target) }
}

class ComputerToolsTest {
    private lateinit var root: File
    private lateinit var robot: FakeRobotBackend
    private lateinit var windows: FakeWindowBackend
    private lateinit var controller: ComputerController
    private lateinit var tools: Map<String, ToolDef>

    @BeforeTest
    fun setup() {
        root = Files.createTempDirectory("abz_computer").toFile()
        robot = FakeRobotBackend()
        windows = FakeWindowBackend()
        controller = ComputerController(robot, windows) { File(root, "shots") }
        tools = ComputerTools.defs(controller).associateBy { it.name }
    }

    @AfterTest
    fun teardown() {
        root.deleteRecursively()
    }

    private fun call(name: String, args: String = "{}"): String =
        tools.getValue(name).handler(Json.parseToJsonElement(args).jsonObject)

    @Test
    fun registersComputerToolsWithPolicies() {
        assertEquals(
            setOf(
                "computer_screenshot", "computer_windows", "computer_scroll", "computer_clipboard_get",
                "computer_click", "computer_move", "computer_drag", "computer_type", "computer_key",
                "computer_focus_window", "computer_open_app", "computer_clipboard_set",
            ),
            tools.keys,
        )
        listOf("computer_screenshot", "computer_windows", "computer_scroll", "computer_clipboard_get").forEach { name ->
            assertTrue(tools.getValue(name).readOnly, "$name 应为只读")
            assertFalse(tools.getValue(name).requiresApproval, "$name 不应需要确认")
        }
        listOf(
            "computer_click", "computer_move", "computer_drag", "computer_type", "computer_key",
            "computer_focus_window", "computer_open_app", "computer_clipboard_set",
        ).forEach { name ->
            assertFalse(tools.getValue(name).readOnly, "$name 不应为只读")
            assertTrue(tools.getValue(name).requiresApproval, "$name 应需要确认")
        }
    }

    @Test
    fun screenshotSavesScaledPngReturnsImageAndMapsCoordinates() {
        val output = call("computer_screenshot")
        assertTrue(output.contains("原始分辨率：2560x1440"), output)
        assertTrue(output.contains("图片尺寸：1280x720"), output)
        val path = output.lineSequence().first().substringAfter("：").trim()
        val file = File(path)
        assertTrue(file.isFile && file.length() > 100, "截图文件未生成：$output")
        val image = javax.imageio.ImageIO.read(file)
        assertEquals(1280, image.width)
        assertEquals(720, image.height)
        val images = tools.getValue("computer_screenshot").images?.invoke(Json.parseToJsonElement("{}").jsonObject) ?: emptyList()
        assertEquals(1, images.size)
        assertTrue(images[0].length > 1000, "应返回 base64 截图")

        // 图片坐标 (640, 360) 位于缩放图中心，应换算到原始屏幕中心 (1380, 770)
        val clicked = call("computer_click", """{"x":640,"y":360,"clicks":2}""")
        assertTrue(clicked.contains("屏幕坐标 (1380, 770)"), clicked)
        assertEquals(1, robot.clickCalls.size)
        assertEquals(Point(1380, 770), robot.clickCalls[0].first)
        assertEquals("left", robot.clickCalls[0].second)
        assertEquals(2, robot.clickCalls[0].third)

        val badScreen = runCatching { call("computer_screenshot", """{"screen":3}""") }
        assertTrue(badScreen.exceptionOrNull()!!.message!!.contains("屏幕编号超出范围"))
    }

    @Test
    fun mouseKeyboardClipboardActionsAreForwarded() {
        call("computer_move", """{"x":15,"y":25}""")
        assertEquals(listOf(Point(15, 25)), robot.moves)

        call("computer_click", """{"x":30,"y":40,"button":"right"}""")
        assertEquals(Triple(Point(30, 40), "right", 1), robot.clickCalls.last())

        call("computer_drag", """{"x1":1,"y1":2,"x2":110,"y2":220,"button":"left"}""")
        assertEquals(listOf<Any>(Point(1, 2), Point(110, 220), "left"), robot.drags.last())

        call("computer_scroll", """{"direction":"up","amount":4}""")
        assertEquals(Triple(null, "up", 4), robot.wheels.last())
        call("computer_scroll", """{"direction":"down","amount":2,"x":50,"y":60}""")
        assertEquals(Triple(Point(50, 60), "down", 2), robot.wheels.last())

        call("computer_type", """{"text":"你好 Codex 🚀"}""")
        assertEquals("你好 Codex 🚀", robot.typed.last())

        call("computer_key", """{"key":"ctrl+shift+s"}""")
        assertEquals("ctrl+shift+s", robot.keys.last())

        call("computer_clipboard_set", """{"text":"剪贴板内容"}""")
        assertEquals("剪贴板内容", robot.clipboard)
        assertTrue(call("computer_clipboard_get").contains("剪贴板内容"))

        val badClicks = runCatching { call("computer_click", """{"x":1,"y":2,"clicks":9}""") }
        assertTrue(badClicks.exceptionOrNull()!!.message!!.contains("clicks"))
        val badButton = runCatching { call("computer_click", """{"x":1,"y":2,"button":"side"}""") }
        assertTrue(badButton.exceptionOrNull()!!.message!!.contains("不支持的鼠标按键"))
        val badScroll = runCatching { call("computer_scroll", """{"x":5}""") }
        assertTrue(badScroll.exceptionOrNull()!!.message!!.contains("x 和 y"))
        val badType = runCatching { call("computer_type", """{"text":""}""") }
        assertTrue(badType.exceptionOrNull()!!.message!!.contains("text"))
    }

    @Test
    fun windowListFocusAndOpenAppWork() {
        val all = call("computer_windows")
        assertTrue(all.contains("共 3 个"), all)
        assertTrue(all.contains("hwnd=101") && all.contains("[当前活动]"), all)
        assertTrue(all.contains("hwnd=202") && all.contains("[最小化]"), all)
        assertTrue(all.lines().first { it.contains("hwnd=101") }.startsWith("* "), all)

        val filtered = call("computer_windows", """{"filter":"chrome"}""")
        assertTrue(filtered.contains("共 1 个"), filtered)
        assertTrue(filtered.contains("Chrome - 百度一下"), filtered)
        assertFalse(filtered.contains("记事本"), filtered)

        val focusByTitle = call("computer_focus_window", """{"title":"百度"}""")
        assertTrue(focusByTitle.contains("Chrome - 百度一下"), focusByTitle)
        assertEquals(null to "百度", windows.focused.last())

        val focusByHwnd = call("computer_focus_window", """{"hwnd":303}""")
        assertTrue(focusByHwnd.contains("Edge 浏览器"), focusByHwnd)
        assertEquals(303L to null, windows.focused.last())

        val missing = runCatching { call("computer_focus_window", """{"title":"不存在的窗口"}""") }
        assertTrue(missing.exceptionOrNull()!!.message!!.contains("未找到匹配的窗口"))

        val noArg = runCatching { call("computer_focus_window") }
        assertTrue(noArg.exceptionOrNull()!!.message!!.contains("hwnd 或 title"))

        val opened = call("computer_open_app", """{"target":"notepad"}""")
        assertTrue(opened.contains("notepad"), opened)
        assertEquals(listOf("notepad"), windows.launched)
    }

    @Test
    fun keyCombosParseModifiersAndNamedKeys() {
        val combo = parseKeyCombo("ctrl+shift+s")
        assertEquals(listOf(KeyEvent.VK_CONTROL, KeyEvent.VK_SHIFT), combo.modifiers)
        assertEquals(KeyEvent.VK_S, combo.key)
        assertEquals(KeyEvent.VK_ENTER, parseKeyCombo("enter").key)
        assertEquals(listOf(KeyEvent.VK_WINDOWS), parseKeyCombo("win+r").modifiers)
        assertEquals(KeyEvent.VK_R, parseKeyCombo("win+r").key)
        assertEquals(KeyEvent.VK_F5, parseKeyCombo("f5").key)
        val bad = runCatching { parseKeyCombo("ctrl+不存在的键") }
        assertTrue(bad.isFailure)
        val badModifier = runCatching { parseKeyCombo("abc+s") }
        assertTrue(badModifier.exceptionOrNull()!!.message!!.contains("不是修饰键"))
        val empty = runCatching { parseKeyCombo("  ") }
        assertTrue(empty.isFailure)
    }

    @Test
    fun realMouseKeyboardWorkOnOwnTestWindow() {
        // 会短暂移动真实鼠标 / 操作剪贴板：仅在显式设置 ABZ_REAL_INPUT_TEST=1 时运行，普通测试跳过
        if (System.getenv("ABZ_REAL_INPUT_TEST") != "1") return
        if (!System.getProperty("os.name").orEmpty().lowercase().contains("win")) return
        val tmp = Files.createTempDirectory("abz_real_input").toFile()
        val frame = javax.swing.JFrame("AbzRobotTest")
        val clicks = java.util.concurrent.atomic.AtomicInteger(0)
        val button = javax.swing.JButton("点我")
        val field = javax.swing.JTextField(18)
        val oldPointer = robotPointer()
        val clipboard = java.awt.Toolkit.getDefaultToolkit().systemClipboard
        val oldContents = runCatching { clipboard.getContents(null) }.getOrNull()
        try {
            javax.swing.SwingUtilities.invokeAndWait {
                frame.defaultCloseOperation = javax.swing.JFrame.DISPOSE_ON_CLOSE
                frame.isAlwaysOnTop = true
                frame.layout = java.awt.FlowLayout()
                button.addActionListener { clicks.incrementAndGet() }
                frame.add(button)
                frame.add(field)
                frame.setSize(380, 110)
                frame.setLocationRelativeTo(null)
                frame.isVisible = true
                frame.toFront()
                button.requestFocusInWindow()
            }
            // 等窗口真正显示并获得焦点
            val deadline = System.currentTimeMillis() + 3000
            while (System.currentTimeMillis() < deadline && !frame.isActive) Thread.sleep(50)
            Thread.sleep(250)

            val c = ComputerController(screenshotDir = { tmp })
            var bx = 0
            var by = 0
            var fx = 0
            var fy = 0
            javax.swing.SwingUtilities.invokeAndWait {
                val p1 = button.locationOnScreen
                bx = p1.x + button.width / 2
                by = p1.y + button.height / 2
                val p2 = field.locationOnScreen
                fx = p2.x + field.width / 2
                fy = p2.y + field.height / 2
            }
            c.click(bx, by, "left", 1)
            Thread.sleep(200)
            assertEquals(1, clicks.get(), "真实鼠标点击应触发按钮事件")

            c.click(fx, fy, "left", 1)
            Thread.sleep(150)
            c.typeText("Abz 测试 123")
            Thread.sleep(250)
            assertEquals("Abz 测试 123", field.text, "真实键盘输入应写入文本框")

            c.pressKey("ctrl+a")
            c.pressKey("backspace")
            Thread.sleep(200)
            assertEquals("", field.text, "真实快捷键 Ctrl+A + Backspace 应清空文本框")
            assertTrue(runCatching { c.screenshot(0) }.isSuccess, "真实截屏应成功")
        } finally {
            runCatching { javax.swing.SwingUtilities.invokeAndWait { frame.dispose() } }
            runCatching { java.awt.Robot().mouseMove(oldPointer.x, oldPointer.y) }
            if (oldContents != null) runCatching { clipboard.setContents(oldContents, null) }
            tmp.deleteRecursively()
        }
    }

    private fun robotPointer(): Point = java.awt.MouseInfo.getPointerInfo()?.location ?: Point(0, 0)

    @Test
    fun realScreenshotAndWindowListWorkOnWindows() {
        if (!System.getProperty("os.name").orEmpty().lowercase().contains("win")) return
        val tmp = Files.createTempDirectory("abz_real_computer").toFile()
        try {
            val real = ComputerController(screenshotDir = { tmp })
            val shot = runCatching { real.screenshot(0) }
            assertTrue(shot.isSuccess, "真实截屏失败：${shot.exceptionOrNull()?.message}")
            assertTrue(shot.getOrThrow().contains("屏幕截图已保存"), shot.getOrThrow())
            val files = tmp.listFiles()?.filter { it.extension == "png" } ?: emptyList()
            assertTrue(files.isNotEmpty() && files[0].length() > 200, "真实截图文件未生成")
            assertTrue((real.lastScreenshotBase64()?.length ?: 0) > 200, "真实截图未生成 base64")
            val wins = runCatching { real.listWindows() }
            assertTrue(wins.isSuccess, "枚举窗口失败：${wins.exceptionOrNull()?.message}")
            assertTrue(wins.getOrThrow().contains("hwnd="), "应能枚举到至少一个可见窗口：${wins.getOrThrow().take(200)}")
            // 不存在的窗口应返回 null（同时验证真实 PowerShell 聚焦脚本可正常编译执行，不会改变前台窗口）
            val notFound = PowerShellWindowBackend().focusWindow(null, "绝对不存在的窗口_abz_987654321")
            assertTrue(notFound == null, "不存在的窗口不应被匹配：$notFound")
        } finally {
            tmp.deleteRecursively()
        }
    }
}