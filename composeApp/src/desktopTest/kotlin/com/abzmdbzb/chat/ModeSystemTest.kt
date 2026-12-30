package com.abzmdbzb.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.abzmdbzb.chat.core.agent.AgentPrompt
import com.abzmdbzb.chat.core.agent.SubagentHost
import com.abzmdbzb.chat.core.agent.SubagentRunInfo
import com.abzmdbzb.chat.core.agent.SubagentRunInput
import com.abzmdbzb.chat.core.agent.SubagentRunner
import com.abzmdbzb.chat.core.agent.AgentRunResult
import com.abzmdbzb.chat.core.model.AgentAccessMode
import com.abzmdbzb.chat.core.model.AppSettings
import com.abzmdbzb.chat.core.model.McpServerConfig
import com.abzmdbzb.chat.core.model.McpTransportType
import com.abzmdbzb.chat.core.model.ModeConfig
import com.abzmdbzb.chat.core.model.ModeToolGroups
import com.abzmdbzb.chat.core.model.ensureModes
import com.abzmdbzb.chat.core.skill.SkillCatalog
import com.abzmdbzb.chat.core.store.ConfigStore
import com.abzmdbzb.chat.core.store.ConversationStore
import com.abzmdbzb.chat.core.store.platformDataDir
import com.abzmdbzb.chat.core.tools.SkillTools
import com.abzmdbzb.chat.core.tools.ToolDef
import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.Conversation
import com.abzmdbzb.chat.model.ConversationStoreData
import com.abzmdbzb.chat.model.Role
import com.abzmdbzb.chat.ui.ChatScreen
import com.abzmdbzb.chat.ui.SettingsTabContent
import com.abzmdbzb.chat.ui.theme.AppTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * 会话模式系统（Mode）验收测试：
 * 内置模式补种、会话锁定、提示词/Skill/工具/MCP 隔离、子智能体继承与模式管理界面渲染。
 */
class ModeSystemTest {

    private fun builtinIds(settings: AppSettings): List<String> =
        settings.modes.filter { it.builtIn }.map { it.id }

    @Test
    fun ensureModesSeedsBuiltinsIdempotentlyAndKeepsUserConfig() {
        val custom = ModeConfig(
            id = "mode_wordpress",
            name = "WordPress 开发模式",
            description = "Elementor 与 WooCommerce 开发",
            systemPrompt = "CUSTOM_PROMPT",
            toolGroups = listOf("core", "files", "terminal"),
            skillDirs = listOf("D:\\wp-skills"),
        )
        val modifiedReverse = ModeConfig(
            id = "reverse",
            name = "我的逆向",
            description = "自定义描述",
            builtIn = false,
            systemPrompt = "MY_REVERSE_PROMPT",
            toolGroups = listOf("core"),
            skillDirs = listOf("D:\\rev-skills"),
            mcpServers = listOf(McpServerConfig(id = "m1", name = "ghidra", command = "python")),
        )
        val settings = AppSettings(modes = listOf(modifiedReverse, custom))
        val seeded = ensureModes(settings)

        assertEquals(setOf("reverse", "web", "miniapp"), builtinIds(seeded).toSet())
        assertEquals(3, seeded.modes.count { it.builtIn })
        val reverse = seeded.modes.first { it.id == "reverse" }
        assertTrue(reverse.builtIn)
        assertEquals("MY_REVERSE_PROMPT", reverse.systemPrompt)
        assertEquals("我的逆向", reverse.name)
        assertEquals(ModeToolGroups.builtInGroups("reverse"), reverse.toolGroups)
        assertEquals(listOf("D:\\rev-skills"), reverse.skillDirs)
        assertEquals(listOf("m1"), reverse.mcpServers.map { it.id })
        val keptCustom = seeded.modes.first { it.id == custom.id }
        assertEquals(custom, keptCustom)
        assertEquals(seeded, ensureModes(seeded), "再次调用 ensureModes 必须幂等")
    }

    @Test
    fun conversationModeIdDefaultsEmptyOnLegacyJsonAndBranchInheritsMode() {
        val legacy = Json { ignoreUnknownKeys = true }.decodeFromString<Conversation>(
            """{"id":"conv_legacy","title":"旧会话","messages":[]}""",
        )
        assertEquals("", legacy.modeId)

        val user = ChatMessage(role = Role.USER, content = "开始逆向")
        val assistant = ChatMessage(role = Role.ASSISTANT, content = "收到")
        val conv = Conversation(id = "conv_mode", title = "逆向会话", modeId = "reverse", messages = listOf(user, assistant))
        val branch = kotlin.runCatching { conv.branchAt(user.id) }.getOrNull()
        // branchAt 是 AppController.kt 内的 internal 辅助函数，可直接在测试模块调用
        assertNotNull(branch, "分支应创建成功")
        assertEquals("reverse", branch.modeId)
    }

    @Test
    fun modeLocksAfterSelectionAndRejectsSwitchingOrSelectingOnNonEmptyConversation() = runBlocking {
        withController(workspaceMode = true) { controller, _ ->
            controller.newConversation()
            val draft = controller.activeConversation()
            assertTrue(draft.messages.isEmpty())
            assertEquals("", draft.modeId)

            assertTrue(controller.selectConversationMode("reverse"))
            assertEquals("reverse", controller.activeConversation().modeId)
            assertFalse(controller.selectConversationMode("web"), "锁定后不能切换到其它模式")
            assertEquals("reverse", controller.activeConversation().modeId)
            assertTrue(controller.notice.orEmpty().contains("锁定"), "应提示已锁定：${controller.notice}")
            assertFalse(controller.selectConversationMode(""), "锁定后不能清空/退出模式")
            assertEquals("reverse", controller.activeConversation().modeId)
            assertTrue(controller.notice.orEmpty().contains("锁定"), "清空也应提示已锁定：${controller.notice}")

            // 模式会话拒绝切换智能体
            val before = controller.activeAgent().id
            controller.selectAgentForActiveConversation("coder")
            assertEquals(before, controller.activeAgent().id)
            assertTrue(controller.notice.orEmpty().contains("不能切换智能体"))
        }
    }

    @Test
    fun lockRulesWithSeededConversationsAndDeleteProtection() = runBlocking {
        withController(
            workspaceMode = true,
            configure = { cfg ->
                val custom = ModeConfig(
                    id = "mode_custom", name = "自定义模式", description = "测试",
                    toolGroups = listOf("core", "files"), systemPrompt = "CUSTOM",
                )
                cfg.copy(settings = cfg.settings.copy(modes = listOf(custom)))
            },
            seedConversations = listOf(
                Conversation(id = "conv_non_empty", title = "已有会话",
                    messages = listOf(ChatMessage(role = Role.USER, content = "你好"))),
                Conversation(id = "conv_custom", title = "自定义会话", modeId = "mode_custom"),
                Conversation(id = "conv_ghost", title = "残留模式会话", modeId = "mode_ghost"),
            ),
            activeId = "conv_non_empty",
        ) { controller, _ ->
            val ids = controller.modes().map { it.id }
            assertTrue(ids.containsAll(listOf("reverse", "web", "miniapp", "mode_custom")), "loadConfig 应补种内置模式并保留自定义模式：$ids")

            // 非空会话不能选择模式
            assertFalse(controller.selectConversationMode("reverse"))
            assertTrue(controller.notice.orEmpty().contains("已有内容的会话"))

            // 被引用的自定义模式不能删除；内置模式不能删除
            assertFalse(controller.deleteModeConfig("mode_custom"))
            assertTrue(controller.notice.orEmpty().contains("正在被会话使用"))
            assertTrue(controller.modeById("mode_custom") != null)
            assertFalse(controller.deleteModeConfig("reverse"))
            assertTrue(controller.notice.orEmpty().contains("内置模式不能删除"))

            // 未被引用的自定义模式可以删除
            val temp = ModeConfig(id = "mode_temp", name = "临时模式", toolGroups = listOf("core"))
            assertTrue(controller.upsertModeConfig(temp))
            assertTrue(controller.deleteModeConfig("mode_temp"))
            assertTrue(controller.modeById("mode_temp") == null)

            // 内置模式不可被改成其它工具组；提示词/MCP/Skill 可改
            val modeMcp = McpServerConfig(id = "mm1", name = "mode-mcp", command = "python")
            assertTrue(controller.upsertModeConfig(
                controller.modeById("reverse")!!.copy(
                    toolGroups = listOf("core"),
                    systemPrompt = "NEW_REVERSE_PROMPT",
                    mcpServers = listOf(modeMcp),
                    skillDirs = listOf("D:\\rev"),
                ),
            ))
            val updatedReverse = controller.modeById("reverse")!!
            assertEquals(ModeToolGroups.builtInGroups("reverse"), updatedReverse.toolGroups)
            assertEquals("NEW_REVERSE_PROMPT", updatedReverse.systemPrompt)
            assertEquals(listOf("mm1"), updatedReverse.mcpServers.map { it.id })
            assertEquals(listOf("D:\\rev"), updatedReverse.skillDirs)

            // 模式被删除/不存在时发送直接拒绝，不回落普通对话
            controller.selectConversation("conv_ghost")
            assertEquals("mode_ghost", controller.activeConversation().modeId)
            assertEquals(SendResult.REJECTED, controller.sendMessage("你好"))
            assertTrue(controller.notice.orEmpty().contains("模式不存在或已删除"), "notice=${controller.notice}")
        }
    }

    @Test
    fun modePromptIsolatesGlobalPromptAgentPromptAndWorkspaceInstructions() {
        val home = Files.createTempDirectory("mode-prompt-home").toFile()
        val priorData = System.getProperty("abzmdbzb.dataDir")
        val oldHome = System.getProperty("user.home")
        try {
            System.setProperty("user.home", home.absolutePath)
            System.setProperty("abzmdbzb.dataDir", File(home, ".abzmdbzb-chat").absolutePath)
            val ws = File(home, "ws").apply { mkdirs() }
            File(ws, "AGENTS.md").writeText("AGENTS_MARKER_SHOULD_NOT_APPEAR", Charsets.UTF_8)
            val base = localTestConfig()
            val config = base.copy(settings = base.settings.copy(
                systemPrompt = "GLOBAL_SECRET_PROMPT",
                workspaceDir = ws.absolutePath,
                agents = base.settings.agents.map { it.copy(systemPrompt = "AGENT_SECRET_PROMPT") },
            ))
            val tools = listOf(ToolDef("current_time", "time", buildJsonObject {}))
            val modeOutput = AgentPrompt.build(
                config = config, tools = tools, accessMode = AgentAccessMode.ASK,
                referenceContext = "REFERENCE_CONTEXT", modePrompt = "MODE_PROMPT_ONLY",
            )
            assertContains(modeOutput, "MODE_PROMPT_ONLY")
            assertFalse(modeOutput.contains("GLOBAL_SECRET_PROMPT"), "模式提示词不应包含全局提示词")
            assertFalse(modeOutput.contains("AGENT_SECRET_PROMPT"), "模式提示词不应包含全局智能体提示词")
            assertFalse(modeOutput.contains("AGENTS_MARKER_SHOULD_NOT_APPEAR"), "模式提示词不应加载工作区 AGENTS.md")
            assertFalse(modeOutput.contains("项目指令（来自 AGENTS.md / CLAUDE.md"), "模式提示词不应包含项目指令段落")
            assertTrue(modeOutput.contains("当前会话已锁定模式"))

            val normalOutput = AgentPrompt.build(
                config = config, tools = tools, accessMode = AgentAccessMode.ASK,
                referenceContext = "", modePrompt = null,
            )
            assertContains(normalOutput, "GLOBAL_SECRET_PROMPT")
        } finally {
            if (priorData == null) System.clearProperty("abzmdbzb.dataDir") else System.setProperty("abzmdbzb.dataDir", priorData)
            System.setProperty("user.home", oldHome)
            home.deleteRecursively()
        }
    }

    @Test
    fun modeToolWhitelistExcludesUnlistedGlobalToolsAndKeepsOnlyModeMcp() = runBlocking {
        withController(workspaceMode = true) { controller, home ->
            val registry = requireNotNull(controller.pluginManager.toolRegistry)
            // 模拟公共外部插件注册的全局工具，模式 scope 不应泄漏它
            val globalTool = ToolDef("public_plugin_tool", "公共插件工具", buildJsonObject {})
            registry.register(globalTool)

            val reverse = controller.modeById("reverse")!!
            val reverseNames = controller.modeToolPreview("reverse")
            assertTrue(reverseNames.contains("write_file"))
            assertTrue(reverseNames.contains("run_command"))
            assertTrue(reverseNames.contains("load_skill"))
            assertFalse(reverseNames.contains("generate_image"), "逆向模式未包含 media 组，不应出现生成图片工具")
            assertFalse(reverseNames.contains("generate_video"))
            assertFalse(reverseNames.contains("computer_screenshot"), "逆向模式未包含 computer 组")
            assertFalse(reverseNames.contains("public_plugin_tool"))
            assertTrue(controller.modeToolPreview("web").contains("generate_image"))

            val ws = File(home, "ws").apply { mkdirs() }
            val reverseScope = controller.buildModeToolScope(reverse, ws.absolutePath, AgentAccessMode.ASK)
            val reverseScopeNames = reverseScope.tools.map { it.name }
            assertFalse("generate_image" in reverseScopeNames)
            assertFalse("generate_video" in reverseScopeNames)
            assertFalse("public_plugin_tool" in reverseScopeNames, "全局注册表的工具不能泄漏到模式 scope")
            assertTrue("public_plugin_tool" in registry.list().map { it.name }, "全局工具应仍在公共注册表中")
            assertTrue("load_skill" in reverseScopeNames)
            assertTrue("subagent" in reverseScopeNames)

            // 只读权限仍然生效
            val readOnlyScope = controller.buildModeToolScope(reverse, ws.absolutePath, AgentAccessMode.READ_ONLY)
            assertTrue(readOnlyScope.tools.all { it.readOnly }, "只读模式下模式 scope 只能包含只读工具")
            assertFalse(readOnlyScope.tools.any { it.name == "write_file" })
            assertTrue(readOnlyScope.tools.any { it.name == "read_file" })
        }
    }

    @Test
    fun scopedLoadSkillOnlyReadsModeDirectoriesAndNormalBehaviorUnchanged() {
        val home = Files.createTempDirectory("mode-skill-home").toFile()
        val priorData = System.getProperty("abzmdbzb.dataDir")
        val oldHome = System.getProperty("user.home")
        try {
            System.setProperty("user.home", home.absolutePath)
            System.setProperty("abzmdbzb.dataDir", File(home, ".abzmdbzb-chat").absolutePath)
            val ws = File(home, "ws").apply { mkdirs() }
            fun writeSkill(root: File, name: String, marker: String) {
                val dir = File(root, name).apply { mkdirs() }
                File(dir, "SKILL.md").writeText("---\nname: $name\ndescription: test $name\n---\nBODY_$marker", Charsets.UTF_8)
            }
            val globalRoot = File(platformDataDir(), "skills")
            writeSkill(globalRoot, "global-skill", "GLOBAL")
            writeSkill(File(ws, ".agents/skills"), "workspace-skill", "WORKSPACE")
            val modeRoot = File(platformDataDir(), "modes/reverse/skills")
            writeSkill(modeRoot, "reverse-skill", "MODE_REVERSE")
            writeSkill(File(home, "extra-mode-skills"), "extra-skill", "MODE_EXTRA")

            val roots = SkillCatalog.modeRoots("reverse", listOf(File(home, "extra-mode-skills").absolutePath))
            val discovered = SkillCatalog.discoverRoots(roots).map { it.name }
            assertEquals(listOf("extra-skill", "reverse-skill"), discovered.sorted(), "模式 Skill 只能发现模式目录与额外目录")
            assertFalse("global-skill" in discovered)
            assertFalse("workspace-skill" in discovered)

            val scoped = SkillTools.loadSkillDef(workspaceDir = { ws.absolutePath }, scopedRoots = { roots })
            assertTrue(scoped.handler(buildJsonObject { put("name", "reverse-skill") }).contains("BODY_MODE_REVERSE"))
            val globalErr = runCatching { scoped.handler(buildJsonObject { put("name", "global-skill") }) }.exceptionOrNull()
            assertNotNull(globalErr, "模式 load_skill 不能读取全局 Skill")
            val wsErr = runCatching { scoped.handler(buildJsonObject { put("name", "workspace-skill") }) }.exceptionOrNull()
            assertNotNull(wsErr, "模式 load_skill 不能读取工作区 Skill")

            // 普通对话保持全局/工作区扫描
            val normal = SkillTools.loadSkillDef(workspaceDir = { ws.absolutePath })
            assertTrue(normal.handler(buildJsonObject { put("name", "workspace-skill") }).contains("BODY_WORKSPACE"))
            assertTrue(normal.handler(buildJsonObject { put("name", "global-skill") }).contains("BODY_GLOBAL"))
        } finally {
            if (priorData == null) System.clearProperty("abzmdbzb.dataDir") else System.setProperty("abzmdbzb.dataDir", priorData)
            System.setProperty("user.home", oldHome)
            home.deleteRecursively()
        }
    }

    @Test
    fun subagentHostPropagatesParentModeId() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            var seenModeId = ""
            val host = SubagentHost(
                parentScope = scope,
                currentGlobalAccessMode = { AgentAccessMode.ASK },
                runner = object : SubagentRunner {
                    override suspend fun run(
                        run: SubagentRunInfo,
                        agent: com.abzmdbzb.chat.core.model.AgentConfig,
                        accessMode: AgentAccessMode,
                        report: (String, Int) -> Unit,
                    ): AgentRunResult {
                        seenModeId = run.modeId
                        return AgentRunResult(success = true, content = "子任务完成", steps = 1)
                    }
                },
            )
            val handle = host.launch(
                SubagentRunInput(
                    task = "模式子任务", typeInput = "general", parentConversationId = "conv_mode",
                    workspaceDir = ".", parentModel = "m", parentAccessMode = AgentAccessMode.ASK,
                    parentModeId = "reverse",
                ),
                emptyList(), background = false,
            )
            assertTrue(handle.success, handle.error)
            val result = handle.awaitResult()
            assertNotNull(result)
            assertEquals("reverse", result.modeId, "子智能体运行记录必须继承父会话模式 ID")
            assertEquals("reverse", seenModeId, "子智能体执行器必须继承父会话模式 ID")
            host.shutdown()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun modeMcpSignatureTracksConfigChangesAndModeScopesStayIsolated() = runBlocking {
        val home = Files.createTempDirectory("mode-mcp-home").toFile()
        val priorData = System.getProperty("abzmdbzb.dataDir")
        val oldHome = System.getProperty("user.home")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        var controller: AppController? = null
        try {
            System.setProperty("user.home", home.absolutePath)
            System.setProperty("abzmdbzb.dataDir", File(home, ".abzmdbzb-chat").absolutePath)
            ConfigStore().save(localTestConfig())
            val activeController = AppController(scope, workspaceMode = true)
            controller = activeController
            val ws = File(home, "ws").apply { mkdirs() }

            val server = McpServerConfig(
                id = "mode-fake",
                name = "fake",
                transport = McpTransportType.STDIO,
                command = javaExe(),
                args = listOf("-cp", testClasspath(), "com.abzmdbzb.chat.core.mcp.FakeMcpServerKt"),
            )
            val signature = modeMcpConfigSignature(listOf(server))
            assertNotEquals(signature, modeMcpConfigSignature(listOf(server.copy(enabled = false))))
            assertNotEquals(signature, modeMcpConfigSignature(listOf(server.copy(args = server.args + "--flag"))))

            val modeA = ModeConfig(
                id = "mode_a", name = "模式 A", systemPrompt = "A",
                toolGroups = listOf("core", "files", "terminal", "skills"),
                mcpServers = listOf(server),
            )
            val modeB = ModeConfig(
                id = "mode_b", name = "模式 B", systemPrompt = "B",
                toolGroups = listOf("core", "files", "terminal", "skills"),
                mcpServers = emptyList(),
            )
            assertTrue(activeController.upsertModeConfig(modeA))
            assertTrue(activeController.upsertModeConfig(modeB))

            val scopeA = activeController.buildModeToolScope(activeController.modeById("mode_a")!!, ws.absolutePath, AgentAccessMode.ASK)
            val namesA = scopeA.tools.map { it.name }
            assertTrue(namesA.contains("mcp__fake__echo"), "模式 A 应包含自己的 MCP 工具：$namesA")
            assertTrue(namesA.contains("mcp__fake__write_note"))
            assertTrue(scopeA.mcpErrors.isEmpty(), "模式 A MCP 不应有连接错误：${scopeA.mcpErrors}")
            assertEquals(null, activeController.pluginManager.toolRegistry?.get("mcp__fake__echo"), "模式 MCP 不应注册到全局工具注册表")

            val scopeB = activeController.buildModeToolScope(activeController.modeById("mode_b")!!, ws.absolutePath, AgentAccessMode.ASK)
            assertFalse(scopeB.tools.any { it.name.startsWith("mcp__") }, "模式 A 的 MCP 工具不能出现在模式 B")

            // 取消启用后配置签名变化，重新同步应断开并移除 MCP 工具
            assertTrue(activeController.upsertModeConfig(activeController.modeById("mode_a")!!.copy(mcpServers = listOf(server.copy(enabled = false)))))
            val disabledScope = activeController.buildModeToolScope(activeController.modeById("mode_a")!!, ws.absolutePath, AgentAccessMode.ASK)
            assertFalse(disabledScope.tools.any { it.name.startsWith("mcp__") }, "取消启用后不应再暴露模式 MCP 工具")

            // 重新启用后恢复
            assertTrue(activeController.upsertModeConfig(activeController.modeById("mode_a")!!.copy(mcpServers = listOf(server))))
            val reenabledScope = activeController.buildModeToolScope(activeController.modeById("mode_a")!!, ws.absolutePath, AgentAccessMode.ASK)
            assertTrue(reenabledScope.tools.any { it.name == "mcp__fake__echo" })

            // 删除未被引用的模式时释放其 MCP runtime
            assertTrue(activeController.deleteModeConfig("mode_a"))
            activeController.shutdown()
            controller = null
        } finally {
            controllerShutdownQuietly(controller)
            scope.cancel()
            if (priorData == null) System.clearProperty("abzmdbzb.dataDir") else System.setProperty("abzmdbzb.dataDir", priorData)
            System.setProperty("user.home", oldHome)
            home.deleteRecursively()
        }
    }

    @Test
    fun renderModePickerLockedBadgeAndModesSettings() = runBlocking {
        withController(workspaceMode = true) { controller, _ ->
            controller.newConversation()
            val unlocked = renderPng("mode-picker-empty.png", 1360, 820) {
                AppTheme(darkTheme = true, desktopClient = true) { ChatScreen(controller) }
            }

            assertTrue(controller.selectConversationMode("reverse"))
            val locked = renderPng("mode-locked-reverse.png", 1360, 820) {
                AppTheme(darkTheme = true, desktopClient = true) { ChatScreen(controller) }
            }
            assertTrue(unlocked.isNotEmpty())
            assertTrue(locked.isNotEmpty())
            assertNotEquals(unlocked.contentHashCode(), locked.contentHashCode(), "选择模式后界面应切换为锁定徽标状态")

            val settings = renderPng("modes-settings.png", 980, 1200) {
                AppTheme(darkTheme = true, desktopClient = true) {
                    Surface(Modifier.fillMaxSize()) {
                        Box(Modifier.width(920.dp)) { SettingsTabContent(controller, "modes") }
                    }
                }
            }
            assertTrue(settings.isNotEmpty(), "设置页模式管理应可渲染")
        }
    }

    private fun renderPng(name: String, width: Int, height: Int, content: @Composable () -> Unit): ByteArray {
        val scene = ImageComposeScene(width, height) { content() }
        try {
            repeat(8) { scene.render(it * 80_000_000L).close() }
            val img = scene.render(800_000_000L)
            val bytes = requireNotNull(img.encodeToData()?.bytes)
            img.close()
            val outDir = File("build/reports/ui-review").apply { mkdirs() }
            outDir.resolve(name).writeBytes(bytes)
            return bytes
        } finally {
            scene.close()
        }
    }

    private suspend fun withController(
        workspaceMode: Boolean,
        configure: (com.abzmdbzb.chat.core.model.GatewayConfig) -> com.abzmdbzb.chat.core.model.GatewayConfig = { it },
        seedConversations: List<Conversation> = emptyList(),
        activeId: String = "",
        block: suspend (AppController, File) -> Unit,
    ) {
        val home = Files.createTempDirectory("mode-test-home").toFile()
        val priorData = System.getProperty("abzmdbzb.dataDir")
        val oldHome = System.getProperty("user.home")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        var controller: AppController? = null
        try {
            System.setProperty("user.home", home.absolutePath)
            System.setProperty("abzmdbzb.dataDir", File(home, ".abzmdbzb-chat").absolutePath)
            ConfigStore().save(configure(localTestConfig()))
            if (seedConversations.isNotEmpty()) {
                ConversationStore().save(ConversationStoreData(conversations = seedConversations, activeId = activeId))
            }
            controller = AppController(scope, workspaceMode)
            block(controller, home)
            controller.shutdown()
        } finally {
            controllerShutdownQuietly(controller)
            scope.cancel()
            if (priorData == null) System.clearProperty("abzmdbzb.dataDir") else System.setProperty("abzmdbzb.dataDir", priorData)
            System.setProperty("user.home", oldHome)
            home.deleteRecursively()
        }
    }

    private fun controllerShutdownQuietly(controller: AppController?) {
        runCatching { controller?.shutdown() }
    }

    private fun isWindows(): Boolean = System.getProperty("os.name").orEmpty().lowercase().contains("win")

    private fun javaExe(): String =
        File(System.getProperty("java.home"), "bin/" + if (isWindows()) "java.exe" else "java").absolutePath

    private fun testClasspath(): String {
        val entries = listOf(
            object {}.javaClass.protectionDomain.codeSource.location,
            Unit::class.java.protectionDomain.codeSource.location,
        ).map { File(it.toURI()).absolutePath }.distinct()
        return entries.joinToString(File.pathSeparator)
    }
}
