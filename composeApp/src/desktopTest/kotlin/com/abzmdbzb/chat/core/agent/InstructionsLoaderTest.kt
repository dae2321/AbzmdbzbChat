package com.abzmdbzb.chat.core.agent

import com.abzmdbzb.chat.core.model.GatewayConfig
import com.abzmdbzb.chat.core.tools.AgentWorkspace
import com.abzmdbzb.chat.core.tools.ToolDef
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

class InstructionsLoaderTest {
    private lateinit var root: File

    @BeforeTest
    fun setup() {
        root = Files.createTempDirectory("abz_instructions").toFile()
    }

    @AfterTest
    fun teardown() {
        AgentWorkspace.root = ""
        root.deleteRecursively()
    }

    @Test
    fun loadsGitRootAndNestedInstructionsInOrder() {
        val repo = File(root, "repo").apply { mkdirs() }
        File(repo, ".git").mkdirs()
        File(repo, "AGENTS.md").writeText("仓库级规则：提交前跑测试\n")
        val sub = File(repo, "app/src").apply { mkdirs() }
        File(sub, "AGENTS.md").writeText("子目录规则：使用中文回复\n")
        // 仓库外的上级目录不应被读取
        File(root, "AGENTS.md").writeText("不应读取：仓库外指令\n")

        val loaded = InstructionsLoader.load(sub.absolutePath, includeGlobal = false)
        assertEquals(2, loaded.files.size, loaded.files.toString())
        assertEquals(File(repo, "AGENTS.md").absolutePath.replace('\\', '/'), loaded.files[0].path)
        assertEquals(File(sub, "AGENTS.md").absolutePath.replace('\\', '/'), loaded.files[1].path)
        assertTrue(loaded.text.indexOf("仓库级规则") < loaded.text.indexOf("子目录规则"))
        assertFalse(loaded.text.contains("不应读取"))
    }

    @Test
    fun overrideAndClaudeFallbackPrecedence() {
        val dir = File(root, "project").apply { mkdirs() }
        File(dir, ".git").mkdirs()
        File(dir, "AGENTS.md").writeText("普通 AGENTS\n")
        File(dir, "CLAUDE.md").writeText("CLAUDE 文件\n")
        var loaded = InstructionsLoader.load(dir.absolutePath, includeGlobal = false)
        assertEquals(1, loaded.files.size)
        assertEquals("普通 AGENTS", loaded.files[0].content)

        File(dir, "AGENTS.override.md").writeText("覆盖版指令\n")
        loaded = InstructionsLoader.load(dir.absolutePath, includeGlobal = false)
        assertEquals(1, loaded.files.size)
        assertEquals("覆盖版指令", loaded.files[0].content)

        File(dir, "AGENTS.override.md").delete()
        File(dir, "AGENTS.md").delete()
        loaded = InstructionsLoader.load(dir.absolutePath, includeGlobal = false)
        assertEquals(1, loaded.files.size)
        assertEquals("CLAUDE 文件", loaded.files[0].content)
    }

    @Test
    fun withoutGitOnlyReadsWorkspaceLevel() {
        val parent = File(root, "plain").apply { mkdirs() }
        File(parent, "AGENTS.md").writeText("父目录\n")
        val ws = File(parent, "ws").apply { mkdirs() }
        File(ws, "AGENTS.md").writeText("工作目录\n")
        val loaded = InstructionsLoader.load(ws.absolutePath, includeGlobal = false)
        assertEquals(1, loaded.files.size)
        assertEquals("工作目录", loaded.files[0].content)
    }

    @Test
    fun clipsOversizedInstructionFileAndTotal() {
        val dir = File(root, "big").apply { mkdirs() }
        File(dir, ".git").mkdirs()
        File(dir, "AGENTS.md").writeText("A".repeat(InstructionsLoader.MAX_FILE_CHARS + 500))
        val sub = File(dir, "sub").apply { mkdirs() }
        File(sub, "AGENTS.md").writeText("B".repeat(InstructionsLoader.MAX_FILE_CHARS))
        val loaded = InstructionsLoader.load(sub.absolutePath, includeGlobal = false)
        assertTrue(loaded.truncated)
        assertTrue(loaded.text.length <= InstructionsLoader.MAX_TOTAL_CHARS + 300)
        assertTrue(loaded.files.first().content.contains("已截断"))
    }

    @Test
    fun emptyWhenNoInstructionFiles() {
        val ws = File(root, "empty").apply { mkdirs() }
        val loaded = InstructionsLoader.load(ws.absolutePath, includeGlobal = false)
        assertTrue(loaded.isEmpty)
        assertTrue(loaded.files.isEmpty())
    }

    @Test
    fun pathHelpersHandleWindowsAndUnixPaths() {
        assertEquals("C:/Users/me", InstructionsLoader.parentDir("C:/Users/me/repo"))
        assertEquals("C:/Users/me", InstructionsLoader.parentDir("C:\\Users\\me\\repo\\"))
        assertEquals("C:/Users/me/AGENTS.md", InstructionsLoader.joinPath("C:\\Users\\me\\", "AGENTS.md"))
        assertEquals("/", InstructionsLoader.parentDir("/home"))
        assertEquals(null, InstructionsLoader.parentDir("/"))
        assertEquals(null, InstructionsLoader.parentDir("C:/"))
    }

    @Test
    fun buildSystemPromptInjectsProjectInstructions() {
        val dir = File(root, "agentws").apply { mkdirs() }
        File(dir, ".git").mkdirs()
        File(dir, "AGENTS.md").writeText("项目规则：回答开头必须先说「收到」")
        AgentWorkspace.root = dir.absolutePath
        val tool = ToolDef(name = "read_file", description = "读文件", parameters = buildJsonObject { put("type", "object") }, handler = { "ok" })
        val prompt = AgentRuntime.buildSystemPrompt(GatewayConfig(), listOf(tool))
        assertTrue(prompt.contains("项目指令（来自 AGENTS.md / CLAUDE.md，必须遵守）"), prompt)
        assertTrue(prompt.contains("项目规则：回答开头必须先说「收到」"), prompt)
        assertTrue(prompt.contains("当前权限模式：询问"), prompt)
    }
}