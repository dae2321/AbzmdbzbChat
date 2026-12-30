package com.abzmdbzb.chat.core.tools

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopToolsTest {
    private lateinit var root: File
    private lateinit var tools: Map<String, ToolDef>

    @BeforeTest
    fun setup() {
        root = Files.createTempDirectory("abz_desktop_tools").toFile()
        tools = DesktopTools.build { root.absolutePath }.associateBy { it.name }
    }

    @AfterTest
    fun teardown() {
        root.deleteRecursively()
    }

    private fun run(name: String, args: JsonObject = buildJsonObject {}): String {
        val tool = tools.getValue(name)
        return tool.richHandler?.invoke(args)?.text ?: tool.handler(args)
    }

    @Test
    fun registersDesktopToolsWithApprovalFlags() {
        assertEquals(
            setOf(
                "list_dir", "read_file", "write_file", "replace_in_file", "run_command", "terminal_run", "web_search", "web_fetch", "load_skill",
                "browser_open", "browser_snapshot", "browser_click", "browser_type", "browser_key", "browser_wait", "browser_eval",
                "browser_scroll", "browser_inspect", "browser_screenshot", "browser_close",
                "computer_screenshot", "computer_windows", "computer_scroll", "computer_clipboard_get",
                "computer_click", "computer_move", "computer_drag", "computer_type", "computer_key",
                "computer_focus_window", "computer_open_app", "computer_clipboard_set",
                "image_analyze", "video_analyze", "document_read", "archive_list", "archive_extract",
            ),
            tools.keys,
        )
        assertTrue(tools.getValue("write_file").requiresApproval)
        assertTrue(tools.getValue("replace_in_file").requiresApproval)
        assertTrue(tools.getValue("run_command").requiresApproval)
        assertTrue(tools.getValue("terminal_run").requiresApproval)
        assertFalse(tools.getValue("terminal_run").readOnly)
        assertFalse(tools.getValue("read_file").requiresApproval)
        assertFalse(tools.getValue("list_dir").requiresApproval)
        assertFalse(tools.getValue("web_fetch").requiresApproval)
        assertFalse(tools.getValue("load_skill").requiresApproval)
        assertTrue(tools.getValue("browser_key").requiresApproval)
        assertTrue(tools.getValue("browser_eval").requiresApproval)
        assertFalse(tools.getValue("browser_key").readOnly)
        assertFalse(tools.getValue("browser_eval").readOnly)
        assertFalse(tools.getValue("browser_wait").requiresApproval)
        assertTrue(tools.getValue("browser_wait").readOnly)
        assertFalse(tools.getValue("browser_inspect").requiresApproval)
        assertTrue(tools.getValue("browser_inspect").readOnly)
        // 电脑操控：截图 / 窗口列表 / 滚轮 / 读剪贴板为只读免审，鼠标键盘输入 / 切窗 / 打开应用 / 写剪贴板需确认且非只读
        assertFalse(tools.getValue("computer_screenshot").requiresApproval)
        assertTrue(tools.getValue("computer_screenshot").readOnly)
        assertFalse(tools.getValue("computer_windows").requiresApproval)
        assertTrue(tools.getValue("computer_windows").readOnly)
        assertFalse(tools.getValue("computer_scroll").requiresApproval)
        assertTrue(tools.getValue("computer_scroll").readOnly)
        assertFalse(tools.getValue("computer_clipboard_get").requiresApproval)
        assertTrue(tools.getValue("computer_clipboard_get").readOnly)
        listOf(
            "computer_click", "computer_move", "computer_drag", "computer_type", "computer_key",
            "computer_focus_window", "computer_open_app", "computer_clipboard_set",
        ).forEach { name ->
            assertTrue(tools.getValue(name).requiresApproval, "$name 应需要确认")
            assertFalse(tools.getValue(name).readOnly, "$name 不应标记为只读")
        }
        // 只读标记：写文件 / 改文件 / 执行命令 / 浏览器交互不是只读，其余默认只读
        assertFalse(tools.getValue("write_file").readOnly)
        assertFalse(tools.getValue("replace_in_file").readOnly)
        assertFalse(tools.getValue("run_command").readOnly)
        assertTrue(tools.getValue("read_file").readOnly)
        assertTrue(tools.getValue("web_fetch").readOnly)
        assertTrue(tools.getValue("browser_open").readOnly)
        assertTrue(tools.getValue("browser_snapshot").readOnly)
        assertFalse(tools.getValue("browser_click").readOnly)
        assertFalse(tools.getValue("browser_type").readOnly)
        assertTrue(tools.getValue("browser_click").requiresApproval)
        assertTrue(tools.getValue("browser_type").requiresApproval)
        assertFalse(tools.getValue("browser_close").requiresApproval)
    }

    @Test
    fun loadSkillReadsSkillFileAndResources() {
        val skillDir = File(root, "skills/code-review").apply { mkdirs() }
        File(skillDir, "SKILL.md").writeText(
            "---\nname: code-review\ndescription: 审查代码改动\n---\n\n# 代码审查\n按步骤检查风险。\n"
        )
        File(skillDir, "checklist.md").writeText("- 边界条件\n")
        val loaded = run("load_skill", buildJsonObject { put("name", "code-review") })
        assertTrue(loaded.contains("技能：code-review"), loaded)
        assertTrue(loaded.contains("描述：审查代码改动"), loaded)
        assertTrue(loaded.contains("按步骤检查风险"), loaded)
        assertTrue(loaded.contains("checklist.md"), loaded)
        val missing = runCatching { run("load_skill", buildJsonObject { put("name", "nope") }) }
        assertTrue(missing.isFailure)
        assertTrue(missing.exceptionOrNull()!!.message!!.contains("未找到技能"))
    }

    @Test
    fun writeReadReplaceAndListWorkInsideWorkspace() {
        val written = run(
            "write_file",
            buildJsonObject {
                put("path", "notes/hello.txt")
                put("content", "第一行\nold value here\n第三行\n")
            },
        )
        assertTrue(written.contains("notes"), written)
        assertTrue(File(root, "notes/hello.txt").exists())

        val read = run("read_file", buildJsonObject { put("path", "notes/hello.txt") })
        assertTrue(read.contains("1\t第一行"), read)
        assertTrue(read.contains("2\told value here"), read)
        assertTrue(read.contains("共 4 行"), read)

        val ranged = run("read_file", buildJsonObject { put("path", "notes/hello.txt"); put("start_line", 2); put("max_lines", 1) })
        assertTrue(ranged.contains("2\told value here"), ranged)
        assertFalse(ranged.contains("第三行"), ranged)

        val replaced = run(
            "replace_in_file",
            buildJsonObject {
                put("path", "notes/hello.txt")
                put("old_text", "old value here")
                put("new_text", "new value here")
            },
        )
        assertTrue(replaced.contains("1 处"), replaced)
        assertEquals("第一行\nnew value here\n第三行\n", File(root, "notes/hello.txt").readText())

        val listing = run("list_dir")
        assertTrue(listing.contains("[DIR]  notes/"), listing)

        val nested = run("list_dir", buildJsonObject { put("path", "notes") })
        assertTrue(nested.contains("[FILE] hello.txt"), nested)
    }

    @Test
    fun readFileReportsReadableErrors() {
        val missing = runCatching { run("read_file", buildJsonObject { put("path", "nope.txt") }) }.exceptionOrNull()
        assertTrue(missing?.message?.contains("文件不存在") == true)

        run("write_file", buildJsonObject { put("path", "a/b.txt"); put("content", "abc") })
        val isDir = runCatching { run("read_file", buildJsonObject { put("path", "a") }) }.exceptionOrNull()
        assertTrue(isDir?.message?.contains("目录") == true)

        val notFound = runCatching {
            run("replace_in_file", buildJsonObject { put("path", "a/b.txt"); put("old_text", "zzz"); put("new_text", "y") })
        }.exceptionOrNull()
        assertTrue(notFound?.message?.contains("未找到") == true)
    }

    @Test
    fun runCommandReturnsExitCodeAndOutput() {
        val out = run("run_command", buildJsonObject { put("command", "echo hello-agent") })
        assertTrue(out.contains("退出码: 0"), out)
        assertTrue(out.contains("hello-agent"), out)
    }

    @Test
    fun runCommandTimeoutIsReported() {
        val out = run(
            "run_command",
            buildJsonObject {
                put("command", if (System.getProperty("os.name").lowercase().contains("win")) "ping -n 8 127.0.0.1 >nul" else "sleep 8")
                put("timeout_sec", 1)
            },
        )
        assertTrue(out.contains("超时"), out)
    }

    @Test
    fun webFetchRejectsNonHttpAndStripsHtml() {
        val bad = runCatching { run("web_fetch", buildJsonObject { put("url", "file:///c:/windows/win.ini") }) }.exceptionOrNull()
        assertTrue(bad?.message?.contains("只支持 http") == true)

        val inet = runCatching { run("web_fetch", buildJsonObject { put("url", "http://127.0.0.1:1/nope") }) }
        assertTrue(inet.isFailure || inet.getOrNull()?.contains("HTTP") == true)

        val html = """
            <html><head><style>.x{color:red}</style><script>alert('bad')</script></head>
            <body><h1>标题</h1><p>Hello &amp; World</p><ul><li>一</li><li>二</li></ul></body></html>
        """.trimIndent()
        assertEquals("正文", DesktopTools.stripHtml("<nav>导航</nav><main><aside>推荐</aside><p>正文</p></main><footer>版权</footer>"))
        val text = DesktopTools.stripHtml(html)
        assertTrue(text.contains("标题"), text)
        assertTrue(text.contains("Hello & World"), text)
        assertTrue(text.contains("一\n二") || text.contains("一") && text.contains("二"), text)
        assertFalse(text.contains("alert"), text)
        assertFalse(text.contains("color:red"), text)
        assertFalse(text.contains("<"), text)
    }

    @Test
    fun resolvesTildeAndRelativePaths() {
        val base = File(root, "sub").apply { mkdirs() }
        assertEquals(File(base, "x.txt").canonicalPath, DesktopTools.resolve("x.txt", base).canonicalPath)
        assertEquals(File(base, "deep/y.txt").canonicalPath, DesktopTools.resolve("deep/../deep/y.txt", base).canonicalPath)
        val home = DesktopTools.resolve("~/abc.txt", base)
        assertEquals(File(System.getProperty("user.home"), "abc.txt").canonicalPath, home.canonicalPath)
    }
}