package com.abzmdbzb.chat.core.tools

import com.abzmdbzb.chat.core.store.platformDataDir
import java.awt.GraphicsEnvironment
import java.awt.HeadlessException
import java.awt.MouseInfo
import java.awt.Point
import java.awt.Rectangle
import java.awt.Robot
import java.awt.RenderingHints
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.image.BufferedImage
import java.io.File
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.imageio.ImageIO
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class ComputerException(message: String) : RuntimeException(message)

data class WindowInfo(
    val hwnd: Long,
    val pid: Int,
    val title: String,
    val active: Boolean = false,
    val minimized: Boolean = false,
)

/** 鼠标 / 键盘 / 剪贴板 / 屏幕捕获后端，便于测试时替换为假实现，避免自动化测试操作用户真实桌面。 */
interface ComputerRobotBackend {
    fun screenCount(): Int
    fun screenBounds(index: Int): Rectangle
    fun capture(bounds: Rectangle): BufferedImage
    fun pointerLocation(): Point
    fun moveMouse(x: Int, y: Int)
    fun mouseClick(x: Int, y: Int, button: String, clicks: Int)
    fun mouseDrag(x1: Int, y1: Int, x2: Int, y2: Int, button: String)
    fun mouseWheel(x: Int?, y: Int?, direction: String, amount: Int)
    fun typeText(text: String)
    fun pressKey(combo: String)
    fun clipboardGet(): String
    fun clipboardSet(text: String)
}

/** 窗口枚举 / 聚焦 / 启动应用后端。 */
interface WindowBackend {
    fun listWindows(): List<WindowInfo>
    fun focusWindow(hwnd: Long?, title: String?): WindowInfo?
    fun launch(target: String)
}

internal data class KeyCombo(val modifiers: List<Int>, val key: Int)

internal fun modifierKeyCode(token: String): Int? = when (token.trim().lowercase()) {
    "ctrl", "control" -> KeyEvent.VK_CONTROL
    "shift" -> KeyEvent.VK_SHIFT
    "alt" -> KeyEvent.VK_ALT
    "win", "windows", "meta", "cmd", "command" -> KeyEvent.VK_WINDOWS
    else -> null
}

internal fun keyCodeForToken(token: String): Int {
    val t = token.trim()
    val lower = t.lowercase()
    val named = when (lower) {
        "enter", "return" -> KeyEvent.VK_ENTER
        "esc", "escape" -> KeyEvent.VK_ESCAPE
        "tab" -> KeyEvent.VK_TAB
        "space" -> KeyEvent.VK_SPACE
        "backspace", "back" -> KeyEvent.VK_BACK_SPACE
        "delete", "del" -> KeyEvent.VK_DELETE
        "insert", "ins" -> KeyEvent.VK_INSERT
        "up", "arrowup" -> KeyEvent.VK_UP
        "down", "arrowdown" -> KeyEvent.VK_DOWN
        "left", "arrowleft" -> KeyEvent.VK_LEFT
        "right", "arrowright" -> KeyEvent.VK_RIGHT
        "home" -> KeyEvent.VK_HOME
        "end" -> KeyEvent.VK_END
        "pageup", "pgup" -> KeyEvent.VK_PAGE_UP
        "pagedown", "pgdn" -> KeyEvent.VK_PAGE_DOWN
        "capslock" -> KeyEvent.VK_CAPS_LOCK
        "printscreen", "prtsc" -> KeyEvent.VK_PRINTSCREEN
        "pause" -> KeyEvent.VK_PAUSE
        "minus" -> KeyEvent.VK_MINUS
        "plus" -> KeyEvent.VK_EQUALS
        else -> null
    }
    if (named != null) return named
    if (Regex("f([1-9]|1[0-2])").matches(lower)) {
        val n = lower.removePrefix("f").toInt()
        return KeyEvent.VK_F1 + (n - 1)
    }
    if (t.length == 1) {
        val c = t[0]
        return when {
            c in 'a'..'z' -> KeyEvent.VK_A + (c - 'a')
            c in 'A'..'Z' -> KeyEvent.VK_A + (c - 'A')
            c in '0'..'9' -> KeyEvent.VK_0 + (c - '0')
            else -> when (c) {
                '.', '。' -> KeyEvent.VK_PERIOD
                ',' -> KeyEvent.VK_COMMA
                '/' -> KeyEvent.VK_SLASH
                '\\' -> KeyEvent.VK_BACK_SLASH
                ';' -> KeyEvent.VK_SEMICOLON
                '\'' -> KeyEvent.VK_QUOTE
                '[' -> KeyEvent.VK_OPEN_BRACKET
                ']' -> KeyEvent.VK_CLOSE_BRACKET
                '-' -> KeyEvent.VK_MINUS
                '=' -> KeyEvent.VK_EQUALS
                '`' -> KeyEvent.VK_BACK_QUOTE
                else -> throw IllegalArgumentException("不支持的按键：$token")
            }
        }
    }
    throw IllegalArgumentException("不支持的按键：$token（示例：enter、esc、tab、f5、ctrl+c、alt+tab、win+r、ctrl+shift+s）")
}

internal fun parseKeyCombo(raw: String): KeyCombo {
    val tokens = raw.split('+').map { it.trim() }.filter { it.isNotEmpty() }
    if (tokens.isEmpty()) throw IllegalArgumentException("缺少按键，例如 enter 或 ctrl+c")
    if (tokens.size == 1) return KeyCombo(emptyList(), keyCodeForToken(tokens[0]))
    val modifiers = tokens.dropLast(1).map { token ->
        modifierKeyCode(token) ?: throw IllegalArgumentException("快捷键格式错误：$token 不是修饰键（可用 ctrl / shift / alt / win），示例：ctrl+c、alt+tab、win+r")
    }
    return KeyCombo(modifiers, keyCodeForToken(tokens.last()))
}

/** 基于 java.awt.Robot 的真实桌面前端；支持屏幕捕获、鼠标移动/点击/拖拽/滚轮、键盘、文本输入与剪贴板。 */
class AwtRobotBackend : ComputerRobotBackend {
    private val robotRef = AtomicReference<Robot?>(null)

    private fun robot(): Robot {
        robotRef.get()?.let { return it }
        synchronized(this) {
            robotRef.get()?.let { return it }
            val created = try {
                Robot()
            } catch (t: HeadlessException) {
                throw ComputerException("当前环境无法操控桌面：没有可用的图形界面")
            } catch (t: Throwable) {
                throw ComputerException("无法初始化桌面操控（${t.message ?: t::class.simpleName ?: "未知错误"}）")
            }
            robotRef.set(created)
            return created
        }
    }

    private fun buttonMask(button: String): Int = when (button.trim().lowercase()) {
        "left", "左键", "" -> InputEvent.BUTTON1_DOWN_MASK
        "right", "右键" -> InputEvent.BUTTON3_DOWN_MASK
        "middle", "中键" -> InputEvent.BUTTON2_DOWN_MASK
        else -> throw IllegalArgumentException("不支持的鼠标按键：$button（可用 left / right / middle）")
    }

    private fun sleep(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    override fun screenCount(): Int = try {
        GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices.size
    } catch (t: HeadlessException) {
        throw ComputerException("当前环境无法访问屏幕：没有可用的图形界面")
    } catch (t: Throwable) {
        throw ComputerException("读取屏幕信息失败：${t.message ?: "未知错误"}")
    }

    override fun screenBounds(index: Int): Rectangle {
        val dev = try {
            GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices.getOrNull(index)
        } catch (t: Throwable) {
            null
        } ?: throw ComputerException("找不到编号为 $index 的屏幕")
        return dev.defaultConfiguration.bounds
    }

    override fun capture(bounds: Rectangle): BufferedImage = robot().createScreenCapture(bounds)

    override fun pointerLocation(): Point = MouseInfo.getPointerInfo()?.location ?: Point(0, 0)

    override fun moveMouse(x: Int, y: Int) {
        val r = robot()
        r.mouseMove(x, y)
        sleep(40)
    }

    override fun mouseClick(x: Int, y: Int, button: String, clicks: Int) {
        val r = robot()
        val mask = buttonMask(button)
        r.mouseMove(x, y)
        sleep(40)
        repeat(clicks) {
            r.mousePress(mask)
            sleep(40)
            r.mouseRelease(mask)
            sleep(70)
        }
    }

    override fun mouseDrag(x1: Int, y1: Int, x2: Int, y2: Int, button: String) {
        val r = robot()
        val mask = buttonMask(button)
        r.mouseMove(x1, y1)
        sleep(60)
        r.mousePress(mask)
        sleep(80)
        val steps = 14
        for (i in 1..steps) {
            val nx = x1 + ((x2 - x1) * i / steps.toDouble()).roundToInt()
            val ny = y1 + ((y2 - y1) * i / steps.toDouble()).roundToInt()
            r.mouseMove(nx, ny)
            sleep(18)
        }
        sleep(60)
        r.mouseRelease(mask)
    }

    override fun mouseWheel(x: Int?, y: Int?, direction: String, amount: Int) {
        val r = robot()
        if (x != null && y != null) {
            r.mouseMove(x, y)
            sleep(50)
        }
        val d = direction.trim().lowercase()
        val notches = when (d) {
            "up", "上" -> -amount
            "down", "下", "" -> amount
            else -> throw IllegalArgumentException("不支持的滚动方向：$direction（可用 up / down）")
        }
        r.mouseWheel(notches)
        sleep(180)
    }

    override fun typeText(text: String) {
        if (text.isEmpty()) return
        val r = robot()
        val clipboard = try {
            Toolkit.getDefaultToolkit().systemClipboard
        } catch (t: Throwable) {
            throw ComputerException("输入文本失败：无法访问剪贴板（${t.message ?: "未知错误"}）")
        }
        val oldText = runCatching {
            clipboard.getData(DataFlavor.stringFlavor) as? String
        }.getOrNull()
        try {
            clipboard.setContents(StringSelection(text), null)
        } catch (t: Throwable) {
            throw ComputerException("输入文本失败：无法写入剪贴板（${t.message ?: "未知错误"}）")
        }
        sleep(120)
        // 用剪贴板粘贴，支持中文、Emoji 与任意长文本
        r.keyPress(KeyEvent.VK_CONTROL)
        sleep(30)
        r.keyPress(KeyEvent.VK_V)
        sleep(30)
        r.keyRelease(KeyEvent.VK_V)
        sleep(30)
        r.keyRelease(KeyEvent.VK_CONTROL)
        sleep(180)
        if (oldText != null) {
            runCatching { clipboard.setContents(StringSelection(oldText), null) }
        }
    }

    override fun pressKey(combo: String) {
        val parsed = parseKeyCombo(combo)
        val r = robot()
        parsed.modifiers.forEach { r.keyPress(it); sleep(25) }
        r.keyPress(parsed.key)
        sleep(40)
        r.keyRelease(parsed.key)
        sleep(25)
        parsed.modifiers.reversed().forEach { r.keyRelease(it); sleep(20) }
    }

    override fun clipboardGet(): String = try {
        val clipboard = Toolkit.getDefaultToolkit().systemClipboard
        clipboard.getData(DataFlavor.stringFlavor) as? String ?: ""
    } catch (t: Throwable) {
        ""
    }

    override fun clipboardSet(text: String) {
        try {
            val clipboard = Toolkit.getDefaultToolkit().systemClipboard
            clipboard.setContents(StringSelection(text), null)
        } catch (t: Throwable) {
            throw ComputerException("写入剪贴板失败：${t.message ?: "未知错误"}")
        }
    }
}

/** 通过 Windows PowerShell + user32.dll 枚举 / 聚焦顶层窗口、启动应用与文档。 */
class PowerShellWindowBackend : WindowBackend {
    private val isWindows: Boolean = System.getProperty("os.name").orEmpty().lowercase().contains("win")

    private fun runPowerShell(script: String, timeoutSec: Long = 20): String {
        if (!isWindows) throw ComputerException("窗口与应用操控目前仅支持 Windows")
        val encoded = Base64.getEncoder().encodeToString(script.toByteArray(Charsets.UTF_16LE))
        val pb = ProcessBuilder(
            "powershell.exe", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-EncodedCommand", encoded,
        )
        pb.redirectErrorStream(true)
        val proc = try {
            pb.start()
        } catch (t: Throwable) {
            throw ComputerException("无法启动 PowerShell：${t.message ?: "未知错误"}")
        }
        val out = StringBuilder()
        val reader = Thread {
            try {
                proc.inputStream.bufferedReader(Charsets.UTF_8).use { br ->
                    val buf = CharArray(2048)
                    while (true) {
                        val n = br.read(buf)
                        if (n < 0) break
                        if (out.length < 100_000) out.append(buf, 0, n)
                    }
                }
            } catch (_: Throwable) {
            }
        }.apply { isDaemon = true; start() }
        val finished = try {
            proc.waitFor(timeoutSec, TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        if (!finished) {
            runCatching { proc.destroyForcibly() }
            throw ComputerException("窗口操作超时（${timeoutSec}s）")
        }
        runCatching { reader.join(1500) }
        val text = out.toString().trim()
        if (proc.exitValue() != 0) {
            val detail = text.lines().firstOrNull { it.startsWith("ERR") || it.contains("Exception") } ?: text.takeLast(300)
            throw ComputerException("窗口操作失败：${detail.ifBlank { "PowerShell 退出码 ${proc.exitValue()}" }}")
        }
        return text
    }

    private fun win32Preface(): String {
        val cs = """
            using System;
            using System.Collections.Generic;
            using System.Runtime.InteropServices;
            using System.Text;
            public class AbzNativeWindows {
              public delegate bool EnumWindowsProc(IntPtr hWnd, IntPtr lParam);
              [DllImport("user32.dll")] public static extern bool EnumWindows(EnumWindowsProc lpEnumFunc, IntPtr lParam);
              [DllImport("user32.dll")] public static extern bool IsWindowVisible(IntPtr hWnd);
              [DllImport("user32.dll", CharSet=CharSet.Unicode)] public static extern int GetWindowText(IntPtr hWnd, StringBuilder lpString, int nMaxCount);
              [DllImport("user32.dll", CharSet=CharSet.Unicode)] public static extern int GetWindowTextLength(IntPtr hWnd);
              [DllImport("user32.dll")] public static extern uint GetWindowThreadProcessId(IntPtr hWnd, out uint lpdwProcessId);
              [DllImport("user32.dll")] public static extern IntPtr GetForegroundWindow();
              [DllImport("user32.dll")] public static extern bool IsIconic(IntPtr hWnd);
              [DllImport("user32.dll")] public static extern bool ShowWindow(IntPtr hWnd, int nCmdShow);
              [DllImport("user32.dll")] public static extern bool SetForegroundWindow(IntPtr hWnd);
              [DllImport("user32.dll")] public static extern bool BringWindowToTop(IntPtr hWnd);
              [DllImport("user32.dll")] public static extern void keybd_event(byte bVk, byte bScan, uint dwFlags, UIntPtr dwExtraInfo);
              public static string CleanTitle(IntPtr h) {
                int len = GetWindowTextLength(h);
                if (len <= 0) return "";
                StringBuilder sb = new StringBuilder(len + 2);
                GetWindowText(h, sb, sb.Capacity);
                return sb.ToString().Replace("\t", " ").Replace("\r", " ").Replace("\n", " ").Trim();
              }
              public static string[] ListWindows() {
                List<string> res = new List<string>();
                IntPtr fg = GetForegroundWindow();
                EnumWindows((h, l) => {
                  if (!IsWindowVisible(h)) return true;
                  string title = CleanTitle(h);
                  if (title.Length == 0) return true;
                  uint pid = 0;
                  GetWindowThreadProcessId(h, out pid);
                  int active = (h == fg) ? 1 : 0;
                  int min = IsIconic(h) ? 1 : 0;
                  res.Add(h.ToInt64() + "\t" + pid + "\t" + active + "\t" + min + "\t" + title);
                  return true;
                }, IntPtr.Zero);
                return res.ToArray();
              }
              public static long FindByTitle(string query) {
                long found = 0;
                string q = (query ?? "").ToLowerInvariant();
                EnumWindows((h, l) => {
                  if (!IsWindowVisible(h)) return true;
                  string title = CleanTitle(h);
                  if (title.Length == 0) return true;
                  if (title.ToLowerInvariant().Contains(q)) { found = h.ToInt64(); return false; }
                  return true;
                }, IntPtr.Zero);
                return found;
              }
              public static string TitleOf(long hwnd) {
                return CleanTitle(new IntPtr(hwnd));
              }
              public static bool Focus(long hwnd) {
                IntPtr h = new IntPtr(hwnd);
                if (h == IntPtr.Zero) return false;
                if (IsIconic(h)) ShowWindow(h, 9);
                keybd_event(0x12, 0, 0, UIntPtr.Zero);
                keybd_event(0x12, 0, 2, UIntPtr.Zero);
                BringWindowToTop(h);
                SetForegroundWindow(h);
                return true;
              }
            }
        """.trimIndent()
        return "${'$'}ProgressPreference = 'SilentlyContinue'\n[Console]::OutputEncoding = [System.Text.Encoding]::UTF8\nAdd-Type @\"\n$cs\n\"@\n"
    }

    override fun listWindows(): List<WindowInfo> {
        val script = win32Preface() + "[AbzNativeWindows]::ListWindows() | ForEach-Object { Write-Output \$_ }\n"
        val out = runPowerShell(script)
        val result = ArrayList<WindowInfo>()
        for (line in out.lines()) {
            if (!line.contains('\t')) continue
            val parts = line.split('\t', limit = 5)
            if (parts.size < 5) continue
            val hwnd = parts[0].trim().toLongOrNull() ?: continue
            val pid = parts[1].trim().toIntOrNull() ?: 0
            val title = parts[4].trim()
            if (title.isEmpty()) continue
            result.add(WindowInfo(hwnd, pid, title, parts[2].trim() == "1", parts[3].trim() == "1"))
        }
        return result
    }

    override fun focusWindow(hwnd: Long?, title: String?): WindowInfo? {
        val h = hwnd ?: 0L
        val q = (title ?: "").replace("'", "''")
        val script = win32Preface() + """
            ${'$'}h = 0
            if (${'$'}h -gt 0) { ${'$'}h = [long]${'$'}h } else { ${'$'}h = [AbzNativeWindows]::FindByTitle('$q') }
            if (${'$'}h -le 0) { Write-Output 'MISS'; exit 0 }
            ${'$'}ok = [AbzNativeWindows]::Focus(${'$'}h)
            Start-Sleep -Milliseconds 180
            ${'$'}t = [AbzNativeWindows]::TitleOf(${'$'}h)
            Write-Output ('OK' + [char]9 + ${'$'}ok + [char]9 + ${'$'}h + [char]9 + ${'$'}t)
        """.trimIndent()
        val out = runPowerShell(script)
        val line = out.lines().firstOrNull { it.startsWith("OK\t") } ?: return null
        val parts = line.split('\t', limit = 4)
        val focused = parts.getOrNull(1) == "True"
        if (!focused) return null
        val id = parts.getOrNull(2)?.toLongOrNull() ?: h
        val t = parts.getOrNull(3) ?: ""
        return WindowInfo(id, 0, t, active = true)
    }

    override fun launch(target: String) {
        val t = target.trim()
        if (t.isEmpty()) throw IllegalArgumentException("缺少 target 参数")
        val escaped = t.replace("'", "''")
        val script = """
            ${'$'}ProgressPreference = 'SilentlyContinue'
            [Console]::OutputEncoding = [System.Text.Encoding]::UTF8
            try {
              Start-Process -FilePath '$escaped' -ErrorAction Stop
              Write-Output 'OK'
            } catch {
              Write-Output ('ERR' + [char]9 + ${'$'}_.Exception.Message)
              exit 1
            }
        """.trimIndent()
        runPowerShell(script, timeoutSec = 15)
    }
}

private const val MAX_SHOT_DIMENSION = 1280

private data class ShotInfo(
    val bounds: Rectangle,
    val imageWidth: Int,
    val imageHeight: Int,
)

/** 桌面操控控制器：截图（缩放保存并返回 base64 给模型）、鼠标键盘动作、窗口管理与剪贴板。 */
class ComputerController(
    private val robot: ComputerRobotBackend = AwtRobotBackend(),
    private val windows: WindowBackend = PowerShellWindowBackend(),
    private val screenshotDir: () -> File = { File(platformDataDir(), "computer-screenshots") },
) {
    private val lastShot = AtomicReference<ShotInfo?>(null)
    private val lastShotBase64 = AtomicReference<String?>(null)

    fun lastScreenshotBase64(): String? = lastShotBase64.get()

    internal fun scaleImage(raw: BufferedImage, maxDimension: Int = MAX_SHOT_DIMENSION): BufferedImage {
        val maxSide = max(raw.width, raw.height)
        if (maxSide <= maxDimension) return raw
        val scale = maxDimension.toDouble() / maxSide
        val w = max(1, (raw.width * scale).roundToInt())
        val h = max(1, (raw.height * scale).roundToInt())
        val scaled = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        val g = scaled.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
            g.drawImage(raw, 0, 0, w, h, null)
        } finally {
            g.dispose()
        }
        return scaled
    }

    fun screenshot(screen: Int): String {
        val count = robot.screenCount()
        if (count <= 0) throw ComputerException("未检测到可用屏幕")
        if (screen !in 0 until count) throw IllegalArgumentException("屏幕编号超出范围：$screen（共 $count 块屏幕，编号从 0 开始）")
        val bounds = robot.screenBounds(screen)
        val raw = robot.capture(bounds)
        val scaled = scaleImage(raw)
        val dir = screenshotDir()
        if (!dir.exists() && !dir.mkdirs()) throw ComputerException("无法创建截图目录：${dir.absolutePath}")
        val file = File(dir, "screen-${System.currentTimeMillis()}.png")
        val wrote = try {
            ImageIO.write(scaled, "png", file)
        } catch (t: Throwable) {
            throw ComputerException("保存截图失败：${t.message ?: "未知错误"}")
        }
        if (!wrote || !file.isFile) throw ComputerException("保存截图失败：没有可用的 PNG 编码器")
        val b64 = Base64.getEncoder().encodeToString(file.readBytes())
        lastShot.set(ShotInfo(bounds, scaled.width, scaled.height))
        lastShotBase64.set(b64)
        return buildString {
            append("屏幕截图已保存：").append(file.absolutePath).append('\n')
            append("屏幕编号：").append(screen).append("，原始分辨率：").append(bounds.width).append('x').append(bounds.height)
            append("，图片尺寸：").append(scaled.width).append('x').append(scaled.height).append('\n')
            append("截图已附带在工具结果中供你查看。之后 click / move / drag / scroll 的 x、y 坐标请按图片像素坐标（0..")
                .append(scaled.width - 1).append("，0..").append(scaled.height - 1)
                .append("）给出，工具会自动换算为屏幕实际坐标。")
        }
    }

    private fun mapPoint(x: Int, y: Int): Point {
        val info = lastShot.get() ?: return Point(max(0, x), max(0, y))
        if (info.imageWidth <= 0 || info.imageHeight <= 0) return Point(x, y)
        val b = info.bounds
        val rx = b.x + (x.toDouble() * b.width / info.imageWidth).roundToInt()
        val ry = b.y + (y.toDouble() * b.height / info.imageHeight).roundToInt()
        return Point(rx.coerceIn(b.x, b.x + max(0, b.width - 1)), ry.coerceIn(b.y, b.y + max(0, b.height - 1)))
    }

    private fun describePoint(x: Int, y: Int, mapped: Point): String =
        if (mapped.x != x || mapped.y != y) "图片坐标 ($x, $y) → 屏幕坐标 (${mapped.x}, ${mapped.y})" else "屏幕坐标 (${mapped.x}, ${mapped.y})"

    fun click(x: Int, y: Int, button: String, clicks: Int): String {
        if (clicks !in 1..3) throw IllegalArgumentException("clicks 必须在 1 到 3 之间")
        val b = button.trim().lowercase().ifEmpty { "left" }
        if (b !in setOf("left", "right", "middle")) throw IllegalArgumentException("不支持的鼠标按键：$button（可用 left / right / middle）")
        val p = mapPoint(x, y)
        robot.mouseClick(p.x, p.y, b, clicks)
        val bName = when (b) {
            "right" -> "右键"
            "middle" -> "中键"
            else -> "左键"
        }
        return "已${if (clicks > 1) "连点 ${clicks} 次" else "点击"}${bName}：${describePoint(x, y, p)}。如需查看效果请调用 computer_screenshot。"
    }

    fun move(x: Int, y: Int): String {
        val p = mapPoint(x, y)
        robot.moveMouse(p.x, p.y)
        return "鼠标已移动到：${describePoint(x, y, p)}。"
    }

    fun drag(x1: Int, y1: Int, x2: Int, y2: Int, button: String): String {
        val b = button.trim().lowercase().ifEmpty { "left" }
        if (b !in setOf("left", "right", "middle")) throw IllegalArgumentException("不支持的鼠标按键：$button（可用 left / right / middle）")
        val p1 = mapPoint(x1, y1)
        val p2 = mapPoint(x2, y2)
        robot.mouseDrag(p1.x, p1.y, p2.x, p2.y, b)
        return "已拖拽：${describePoint(x1, y1, p1)} → ${describePoint(x2, y2, p2)}。如需查看效果请调用 computer_screenshot。"
    }

    fun scroll(direction: String, amount: Int, x: Int?, y: Int?): String {
        val d = direction.trim().lowercase().ifEmpty { "down" }
        if (d !in setOf("up", "down")) throw IllegalArgumentException("不支持的滚动方向：$direction（可用 up / down）")
        if (amount !in 1..20) throw IllegalArgumentException("amount 必须在 1 到 20 之间")
        val p = if (x != null && y != null) mapPoint(x, y) else null
        robot.mouseWheel(p?.x, p?.y, d, amount)
        val where = if (p != null) "在 ${describePoint(x!!, y!!, p)} 处" else "在当前鼠标位置"
        return "已${if (d == "up") "向上" else "向下"}滚动 $amount 格（$where）。如需查看效果请调用 computer_screenshot。"
    }

    fun typeText(text: String): String {
        if (text.isEmpty()) throw IllegalArgumentException("缺少 text 参数")
        robot.typeText(text)
        val preview = if (text.length <= 60) text else text.take(60) + "…"
        return "已输入文本（${text.length} 字符）：$preview。如需查看效果请调用 computer_screenshot。"
    }

    fun pressKey(combo: String): String {
        if (combo.isBlank()) throw IllegalArgumentException("缺少 key 参数")
        robot.pressKey(combo)
        return "已按下按键：${combo.trim()}。如需查看效果请调用 computer_screenshot。"
    }

    fun getClipboard(): String {
        val text = robot.clipboardGet()
        if (text.isEmpty()) return "剪贴板为空，或内容不是文本。"
        val shown = if (text.length <= 20_000) text else text.take(20_000) + "\n…（内容过长，已截断）"
        return "剪贴板文本（${text.length} 字符）：\n$shown"
    }

    fun setClipboard(text: String): String {
        robot.clipboardSet(text)
        return "已写入剪贴板（${text.length} 字符）。"
    }

    fun listWindows(filter: String = ""): String {
        val all = windows.listWindows().filter { filter.isBlank() || it.title.contains(filter, ignoreCase = true) }
        if (all.isEmpty()) return if (filter.isBlank()) "当前没有可见的顶层窗口。" else "没有标题包含“$filter”的可见窗口。"
        val sorted = all.sortedWith(compareByDescending<WindowInfo> { it.active }.thenByDescending { !it.minimized }.thenBy { it.title.lowercase() })
        val shown = sorted.take(60)
        return buildString {
            append("可见窗口（共 ${all.size} 个${if (filter.isNotBlank()) "，筛选：$filter" else ""}）：\n")
            shown.forEach { w ->
                append(if (w.active) "* " else "  ")
                append("hwnd=").append(w.hwnd)
                append(" pid=").append(w.pid)
                if (w.active) append(" [当前活动]")
                if (w.minimized) append(" [最小化]")
                append(" 标题：").append(w.title).append('\n')
            }
            if (all.size > shown.size) append("… 其余 ${all.size - shown.size} 个窗口未显示\n")
        }.trimEnd()
    }

    fun focusWindow(hwnd: Long?, title: String?): String {
        if (hwnd == null && title.isNullOrBlank()) throw IllegalArgumentException("需要提供 hwnd 或 title（窗口标题关键词）")
        val focused = windows.focusWindow(hwnd, title)
            ?: throw ComputerException("未找到匹配的窗口${title?.let { "（标题包含：$it）" } ?: "（hwnd=$hwnd）"}，或无法将其切到前台。可先调用 computer_windows 查看当前窗口列表。")
        return "已切换到窗口：${focused.title.ifBlank { "（无标题）" }}（hwnd=${focused.hwnd}）。如需查看效果请调用 computer_screenshot。"
    }

    fun openApp(target: String): String {
        val t = target.trim()
        if (t.isEmpty()) throw IllegalArgumentException("缺少 target 参数")
        windows.launch(t)
        return "已启动：$t。如需查看效果请调用 computer_screenshot 或 computer_windows。"
    }
}