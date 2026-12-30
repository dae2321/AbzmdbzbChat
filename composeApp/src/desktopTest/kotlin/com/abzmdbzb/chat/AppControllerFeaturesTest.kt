package com.abzmdbzb.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.abzmdbzb.chat.core.model.AgentConfig
import com.abzmdbzb.chat.core.model.withGenerationFor
import com.abzmdbzb.chat.core.terminal.createLocalTerminal
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AppControllerFeaturesTest {
    @Test
    fun conversationRenameArchiveAndAgentsLifecycle() = kotlinx.coroutines.runBlocking {
        val oldHome = System.getProperty("user.home")
        val tempHome = Files.createTempDirectory("abz-features-home").toFile()
        val priorData = System.setProperty("abzmdbzb.dataDir", java.io.File(tempHome, ".abzmdbzb-chat").absolutePath)
        System.setProperty("user.home", tempHome.absolutePath)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            com.abzmdbzb.chat.core.store.ConfigStore().save(localTestConfig())
            val seeded = com.abzmdbzb.chat.model.Conversation(
                id = "conv_seed_features", title = "新对话", workspaceId = "default", agentId = "general",
            )
            com.abzmdbzb.chat.core.store.ConversationStore().save(
                com.abzmdbzb.chat.model.ConversationStoreData(conversations = listOf(seeded), activeId = seeded.id),
            )
            val controller = AppController(scope)

            // 默认智能体与新建会话绑定
            assertEquals(listOf("general", "coder", "researcher"), controller.agents().map { it.id })
            assertEquals("general", controller.activeAgent().id)
            controller.newConversation()
            val conv = controller.activeConversation()
            assertEquals("general", conv.agentId)
            assertTrue(controller.store.conversations.none { it.id == conv.id }, "未发送的新对话不加入会话列表")

            // 重命名对话（草稿只更新内存，不写入会话列表）
            controller.renameConversation(conv.id, "排查登录问题")
            assertEquals("排查登录问题", controller.activeConversation().title)
            assertTrue(controller.store.conversations.none { it.id == conv.id })

            // 切换智能体并绑定到当前会话
            controller.selectAgentForActiveConversation("coder")
            assertEquals("coder", controller.activeAgent().id)
            assertEquals("coder", controller.activeConversation().agentId)

            // 归档当前会话后自动切到未归档会话，归档列表可见；取消归档恢复
            controller.selectConversation(seeded.id)
            controller.renameConversation(seeded.id, "已发送的会话")
            controller.archiveConversation(seeded.id, archived = true)
            assertTrue(controller.archivedConversations().any { it.id == seeded.id })
            assertFalse(controller.activeConversation().id == seeded.id)
            assertTrue(controller.conversationsInWorkspace(controller.activeWorkspaceId()).none { it.archived })
            assertTrue(controller.store.conversations.all { it.id == seeded.id }, "归档后回到草稿，不新增空白会话")
            controller.selectConversation(seeded.id)
            controller.archiveConversation(seeded.id, archived = false)
            assertTrue(controller.archivedConversations().none { it.id == seeded.id })
            assertTrue(controller.conversationsInWorkspace(controller.activeWorkspaceId()).any { it.id == seeded.id })

            // 新建、编辑、删除自定义智能体
            val custom = AgentConfig(id = "agent_custom", name = "测试智能体", description = "描述", systemPrompt = "提示词", model = "mock-model")
            assertTrue(controller.upsertAgent(custom))
            assertEquals("测试智能体", controller.agents().first { it.id == custom.id }.name)
            assertTrue(!controller.upsertAgent(custom.copy(name = "   ")))
            assertTrue(controller.deleteAgent(custom.id))
            assertTrue(controller.agents().none { it.id == custom.id })

            // 至少保留一个智能体
            val ids = controller.agents().map { it.id }
            ids.drop(1).forEach { assertTrue(controller.deleteAgent(it)) }
            assertEquals(1, controller.agents().size)
            assertFalse(controller.deleteAgent(controller.agents().single().id))
        } finally {
            scope.cancel()
            if (priorData == null) System.clearProperty("abzmdbzb.dataDir") else System.setProperty("abzmdbzb.dataDir", priorData)
            System.setProperty("user.home", oldHome)
            tempHome.deleteRecursively()
        }
    }

    @Test
    fun localTerminalRunsCommandAndReturnsOutput() {
        val terminal = createLocalTerminal()
        assertTrue(terminal.supported)
        val output = StringBuilder()
        val done = CountDownLatch(1)
        val dir = Files.createTempDirectory("abz-term").toFile()
        try {
            terminal.start(
                workingDir = dir.absolutePath,
                onOutput = { chunk -> synchronized(output) { output.append(chunk) } },
                onExit = { done.countDown() },
            )
            Thread.sleep(300)
            terminal.write("echo abz-terminal-ok")
            val deadline = System.currentTimeMillis() + 5000
            while (System.currentTimeMillis() < deadline) {
                val text = synchronized(output) { output.toString() }
                if (text.contains("abz-terminal-ok")) break
                Thread.sleep(100)
            }
            terminal.stop()
            assertTrue(done.await(5, TimeUnit.SECONDS))
            val text = synchronized(output) { output.toString() }
            assertTrue(text.contains("abz-terminal-ok"), "终端输出未包含命令结果：$text")
        } finally {
            terminal.stop()
            dir.deleteRecursively()
        }
    }

    @Test
    fun terminalRejectsMissingWorkspaceInsteadOfWritingInAnotherFolder() {
        val terminal = createLocalTerminal()
        val dir = Files.createTempDirectory("terminal-parent").toFile()
        val output = StringBuffer()
        val exit = CountDownLatch(1)
        try {
            terminal.start(File(dir, "missing").absolutePath, { output.append(it) }, { exit.countDown() })
            assertTrue(exit.await(2, TimeUnit.SECONDS))
            assertTrue(output.contains("工作目录"))
        } finally {
            terminal.stop()
            dir.delete()
        }
    }

    @Test
    fun pirtenDualChannelsSeparateModelsKeysAndPersistence() = kotlinx.coroutines.runBlocking {
        val tempHome = Files.createTempDirectory("abz-pirten-test").toFile()
        val dataDir = File(tempHome, ".abzmdbzb-chat")
        val priorData = System.getProperty("abzmdbzb.dataDir")
        System.setProperty("abzmdbzb.dataDir", dataDir.absolutePath)
        val scope = CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Unconfined)
        try {
            com.abzmdbzb.chat.core.store.ConfigStore().save(localTestConfig())
            val controller = AppController(scope, workspaceMode = true)
            val openaiKey = "sk-openai-group-key-0123456789abcdef012345"
            controller.openPirten(openaiKey, create = true, channel = "openai", model = "gpt-6.2-sol", effort = "high")
            assertTrue(controller.pirtenCodexActive, "GPT 渠道应走 Codex CLI")
            assertEquals("gpt-6.2-sol", controller.activeChatModel)
            assertEquals("high", controller.activeConversation().pirten?.effort)
            controller.choosePirtenModel("gpt-6.3-astra")
            assertEquals("gpt-6.3-astra", controller.activeChatModel)

            val geminiKey = "sk-gemini-group-key-fedcba9876543210fedcba"
            controller.openPirten(geminiKey, create = true, channel = "gemini", model = "gemini-4-neon-high")
            assertTrue(controller.pirtenActive)
            assertFalse(controller.pirtenCodexActive, "Gemini 渠道不应进入 Codex CLI 流程")
            assertEquals("direct:pirten_gemini:gemini-4-neon-high", controller.activeChatModel)
            assertTrue(controller.activeConversation().model.startsWith("direct:pirten_gemini:"))

            dataDir.listFiles().orEmpty().forEach { f ->
                if (f.isFile) {
                    val text = f.readText()
                    assertFalse(text.contains(openaiKey), "OpenAI 密钥不应写入磁盘：${f.name}")
                    assertFalse(text.contains(geminiKey), "Gemini 密钥不应写入磁盘：${f.name}")
                }
            }
        } finally {
            scope.cancel()
            if (priorData != null) System.setProperty("abzmdbzb.dataDir", priorData) else System.clearProperty("abzmdbzb.dataDir")
            tempHome.deleteRecursively()
        }
    }

    @Test
    fun pirtenGeminiBackendUsesV1betaThinkingLevelAndClientUA() = kotlinx.coroutines.runBlocking {
        var captured: com.abzmdbzb.chat.core.net.HttpRequest? = null
        val fakeTransport = object : com.abzmdbzb.chat.core.net.HttpTransport {
            override fun stream(request: com.abzmdbzb.chat.core.net.HttpRequest) = kotlinx.coroutines.flow.flow {
                captured = request
                emit("data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"结果\"},{\"thought\":true,\"text\":\"思考\"}]},\"finishReason\":\"STOP\"}],\"usageMetadata\":{\"promptTokenCount\":10,\"candidatesTokenCount\":4,\"totalTokenCount\":14}}")
            }
            override suspend fun execute(request: com.abzmdbzb.chat.core.net.HttpRequest) =
                com.abzmdbzb.chat.core.net.HttpResult(404, "{}")
        }
        val modelKey = "direct:pirten_gemini:gemini-4-neon-high"
        val settings = com.abzmdbzb.chat.core.model.AppSettings().withGenerationFor(
            modelKey, com.abzmdbzb.chat.core.model.ModelGenerationSettings(reasoningEffort = "medium"),
        )
        val backend = com.abzmdbzb.chat.core.remote.PirtenGeminiBackend(fakeTransport) { "sk-fake-gemini-key" }
        val result = backend.chat(
            config = com.abzmdbzb.chat.core.model.GatewayConfig(settings = settings),
            model = modelKey,
            messages = listOf(com.abzmdbzb.chat.model.ChatMessage(role = com.abzmdbzb.chat.model.Role.USER, content = "测试问题")),
            systemPrompt = "",
            temperature = null, tools = emptyList(), maxTokens = null, maxOutputTokens = null,
        )
        val req = checkNotNull(captured)
        assertTrue(req.url.startsWith("https://api.pirten.com/v1beta/models/gemini-4-neon-high:streamGenerateContent"), "URL 错误：${req.url}")
        assertTrue(req.headers["User-Agent"]?.startsWith("GeminiCLI/") == true, "缺少官方客户端 UA")
        val bodyText = req.body.orEmpty()
        assertTrue(bodyText.contains("\"thinkingLevel\":\"medium\""), "思考档位未用 thinkingLevel：$bodyText")
        assertFalse(bodyText.contains("thinkingBudget"), "Gemini 4 不应混用 thinkingBudget：$bodyText")
        assertTrue(result.success, "调用应成功：${result.error}")
        assertTrue(result.content.contains("结果") && result.reasoning.contains("思考"), "应分离正文与思考：${result.content} / ${result.reasoning}")
    }

    @Test
    fun thinkingPanelClickCommitsAndRendersReviewScreenshots() {
        val levels = listOf("auto" to "自动", "low" to "低", "medium" to "中", "high" to "高")
        var committed: String? = null
        var contextCommitted: Int? = null
        var selected = 0
        val scene = androidx.compose.ui.ImageComposeScene(260, 250) {
            com.abzmdbzb.chat.ui.theme.AppTheme(darkTheme = true, desktopClient = true) {
                androidx.compose.foundation.layout.Box(
                    Modifier.width(240.dp).background(androidx.compose.ui.graphics.Color(0xFF2C2E30))
                ) {
                    com.abzmdbzb.chat.ui.ThinkingPanel(
                        model = "z-ai/glm-5.3-flash", levels = levels, selected = selected, dark = true,
                        muted = androidx.compose.ui.graphics.Color(0xFF9B9D9F), onModels = {}, onSettings = {},
                        onSelect = { tier -> committed = tier; selected = levels.indexOfFirst { it.first == tier } },
                        contextMax = 1_048_576, contextWindowTokens = 0,
                        onContextSelect = { tokens -> contextCommitted = tokens },
                    )
                }
            }
        }
        try {
            scene.render(0L).close()
            // 点击最右侧「高」档位标签中心
            scene.sendPointerEvent(
                androidx.compose.ui.input.pointer.PointerEventType.Press,
                androidx.compose.ui.geometry.Offset(205f, 108f), timeMillis = 16L,
                buttons = androidx.compose.ui.input.pointer.PointerButtons(isPrimaryPressed = true),
            )
            scene.render(20_000_000L).close()
            scene.sendPointerEvent(
                androidx.compose.ui.input.pointer.PointerEventType.Release,
                androidx.compose.ui.geometry.Offset(205f, 108f), timeMillis = 40L,
                buttons = androidx.compose.ui.input.pointer.PointerButtons(),
            )
            scene.render(60_000_000L).close()
            assertEquals("high", committed, "点击档位标签应立即提交对应档位")
            // 点击上下文滑块的 128K 档位
            scene.sendPointerEvent(
                androidx.compose.ui.input.pointer.PointerEventType.Press,
                androidx.compose.ui.geometry.Offset(134f, 163f), timeMillis = 80L,
                buttons = androidx.compose.ui.input.pointer.PointerButtons(isPrimaryPressed = true),
            )
            scene.render(90_000_000L).close()
            scene.sendPointerEvent(
                androidx.compose.ui.input.pointer.PointerEventType.Release,
                androidx.compose.ui.geometry.Offset(134f, 163f), timeMillis = 110L,
                buttons = androidx.compose.ui.input.pointer.PointerButtons(),
            )
            scene.render(140_000_000L).close()
            assertEquals(131_072, contextCommitted, "点击上下文滑块应提交对应窗口上限")

            // 渲染思考面板截图供肉眼复核（推进时间至弹簧动画收敛）
            scene.render(1_000_000_000L).close()
            val thinkingPng = scene.render(1_200_000_000L)
            val outDir = File("build/reports/ui-review").apply { mkdirs() }
            outDir.resolve("thinking-panel.png").writeBytes(checkNotNull(thinkingPng.encodeToData()?.bytes))
            thinkingPng.close()
        } finally {
            scene.close()
        }
    }

    @Test
    fun renderPirtenAndWorkspaceDialogsForVisualReview() = kotlinx.coroutines.runBlocking {
        val tempHome = Files.createTempDirectory("abz-ui-review").toFile()
        val dataDir = File(tempHome, ".abzmdbzb-chat")
        val priorData = System.getProperty("abzmdbzb.dataDir")
        System.setProperty("abzmdbzb.dataDir", dataDir.absolutePath)
        val scope = CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Unconfined)
        val outDir = File("build/reports/ui-review").apply { mkdirs() }
        fun saveDialog(name: String, width: Int, height: Int, content: @androidx.compose.runtime.Composable () -> Unit) {
            val scene = androidx.compose.ui.ImageComposeScene(width, height) {
                com.abzmdbzb.chat.ui.theme.AppTheme(darkTheme = true, desktopClient = true) {
                    androidx.compose.foundation.layout.Box(
                        Modifier.width(width.dp),
                        contentAlignment = androidx.compose.ui.Alignment.Center,
                    ) { content() }
                }
            }
            try {
                scene.render(0L).close()
                scene.render(500_000_000L).close()
                val img = scene.render(800_000_000L)
                outDir.resolve(name).writeBytes(checkNotNull(img.encodeToData()?.bytes))
                img.close()
            } finally {
                scene.close()
            }
        }
        try {
            com.abzmdbzb.chat.core.store.ConfigStore().save(localTestConfig())
            val controller = AppController(scope, workspaceMode = true)
            controller.openPirten("sk-test-openai-group-0123456789abcdef0123", true, "openai", "gpt-6.3-astra", "auto")
            controller.pirtenDialogOpen = true
            saveDialog("pirten-openai.png", 640, 820) {
                com.abzmdbzb.chat.ui.PirtenDialog(controller)
            }

            val geminiController = AppController(scope, workspaceMode = true)
            geminiController.openPirten("sk-test-gemini-group-0123456789abcdef0123", true, "gemini", "gemini-4-neon-high")
            geminiController.pirtenDialogOpen = true
            saveDialog("pirten-gemini.png", 640, 800) {
                com.abzmdbzb.chat.ui.PirtenDialog(geminiController)
            }

            controller.pirtenDialogOpen = false
            controller.workspaceSettingsDialogOpen = true
            saveDialog("workspace-settings.png", 680, 860) {
                com.abzmdbzb.chat.ui.WorkspaceDialogs(controller)
            }
        } finally {
            scope.cancel()
            if (priorData != null) System.setProperty("abzmdbzb.dataDir", priorData) else System.clearProperty("abzmdbzb.dataDir")
            tempHome.deleteRecursively()
        }
    }

    @Test
    fun messageNavigationRailExpandsOnHoverAndJumpsOnClick() {
        val prompts = listOf(
            "AbzmdbzbChat 你先看一下了解这个项目",
            "测试所有功能，确保服务端提供稳定的服务。",
            "为什么会有这个可以去掉吗",
            "模型列表太丑，进入前也要能选模型",
            "很多地方都不合理，比如索引收纳到侧边栏",
            "新增一个对话消息导航侧边栏",
            "进入 Pirten 前希望可以选择不同分组模型",
            "窗口希望可以改成圆角并加一点磨砂效果",
            "思考强度滑杆点击没有反应，帮我修好",
            "代码库索引能不能让用户自己选择是否构建",
            "侧栏工作区菜单加上目录和索引入口",
            "最后帮我打一个新的 Windows 安装包",
        )
        val rows = prompts.map { listOf(com.abzmdbzb.chat.model.ChatMessage(role = com.abzmdbzb.chat.model.Role.USER, content = it)) }
        val listState = androidx.compose.foundation.lazy.LazyListState()
        val scene = androidx.compose.ui.ImageComposeScene(980, 640) {
            com.abzmdbzb.chat.ui.theme.AppTheme(darkTheme = true, desktopClient = true) {
                androidx.compose.foundation.layout.Box(
                    Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color(0xFF1F1F1F)),
                ) {
                    androidx.compose.foundation.lazy.LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                        items(rows.size) { i ->
                            Text(
                                rows[i].first().content,
                                Modifier.fillMaxWidth().height(180.dp).padding(32.dp),
                                color = androidx.compose.ui.graphics.Color(0xFFE6E6E6), fontSize = 15.sp,
                            )
                        }
                    }
                    val localDraft = remember { com.abzmdbzb.chat.ui.ConversationDraft() }
                    com.abzmdbzb.chat.ui.MessageNavigationRail(
                        rows = rows, listState = listState, draft = localDraft,
                        modifier = Modifier.align(androidx.compose.ui.Alignment.CenterEnd),
                    )
                }
            }
        }
        fun frame(t0: Long, count: Int, stepMs: Long = 16L) {
            var t = t0
            repeat(count) { scene.render(t * 1_000_000L).close(); t += stepMs }
        }
        val outDir = File("build/reports/ui-review").apply { mkdirs() }
        fun snap(name: String, t: Long) {
            val img = scene.render(t * 1_000_000L)
            outDir.resolve(name).writeBytes(checkNotNull(img.encodeToData()?.bytes))
            img.close()
        }
        try {
            frame(0L, 10)
            // 鼠标移到右侧轨道（12 项时第 index=2 项中心 y = 232 + 32 = 264）悬停展开预览卡片
            scene.sendPointerEvent(
                androidx.compose.ui.input.pointer.PointerEventType.Move,
                androidx.compose.ui.geometry.Offset(961f, 264f), timeMillis = 200L,
            )
            frame(220L, 30)
            snap("message-nav-hover.png", 1200L)
            assertEquals(0, listState.firstVisibleItemIndex)

            // 点击轨道第 9 条横线（index=8，中心 y = 232 + 8*16 = 360）验证精确跳转
            scene.sendPointerEvent(
                androidx.compose.ui.input.pointer.PointerEventType.Press,
                androidx.compose.ui.geometry.Offset(961f, 360f), timeMillis = 1250L,
                buttons = androidx.compose.ui.input.pointer.PointerButtons(isPrimaryPressed = true),
            )
            frame(1270L, 3)
            scene.sendPointerEvent(
                androidx.compose.ui.input.pointer.PointerEventType.Release,
                androidx.compose.ui.geometry.Offset(961f, 360f), timeMillis = 1310L,
                buttons = androidx.compose.ui.input.pointer.PointerButtons(),
            )
            frame(1320L, 80)
            snap("message-nav-jumped.png", 2600L)
            // 同时确认当前高亮已切到跳转目标附近（前 7 条中至少已滚过，且高亮不落后目标行超过 1 行）
            val targetOffset = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == 8 }?.offset
            assertTrue(targetOffset != null && targetOffset in -30..50,
                "点击第 9 条横线后第 8 行应在视口顶部附近，当前 firstVisible=${listState.firstVisibleItemIndex}, targetOffset=$targetOffset")
        } finally {
            scene.close()
        }
    }

    @Test
    fun inlineEditorAndSidePanelRailRenderAndClick() = kotlinx.coroutines.runBlocking {
        val tempHome = Files.createTempDirectory("abz-inline-hub").toFile()
        val dataDir = File(tempHome, ".abzmdbzb-chat")
        val priorData = System.setProperty("abzmdbzb.dataDir", dataDir.absolutePath)
        val scope = CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Unconfined)
        val outDir = File("build/reports/ui-review").apply { mkdirs() }
        try {
            com.abzmdbzb.chat.core.store.ConfigStore().save(localTestConfig())
            val controller = AppController(scope, workspaceMode = true)
            val editMsg = com.abzmdbzb.chat.model.ChatMessage(
                role = com.abzmdbzb.chat.model.Role.USER,
                content = "可以添加一个侧边栏",
                attachments = listOf(
                    com.abzmdbzb.chat.model.ChatAttachment(name = "{68C7A4D5-CA53-491D-AA73-C21E300F8028}.png", kind = "image", imageBase64 = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg=="),
                    com.abzmdbzb.chat.model.ChatAttachment(name = "{9B4C1A3E-C9D4-4561-BB7F-6CD240312C5F}.png", kind = "image", imageBase64 = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg=="),
                ),
            )
            val editorScene = androidx.compose.ui.ImageComposeScene(780, 270) {
                com.abzmdbzb.chat.ui.theme.AppTheme(darkTheme = true, desktopClient = true) {
                    androidx.compose.foundation.layout.Box(
                        Modifier.fillMaxWidth().padding(20.dp).background(androidx.compose.ui.graphics.Color(0xFF1D1D1D)),
                    ) {
                        com.abzmdbzb.chat.ui.InlineUserEditor(controller, controller.activeConversation(), editMsg, onCancel = {})
                    }
                }
            }
            try {
                editorScene.render(0L).close()
                val img = editorScene.render(600_000_000L)
                outDir.resolve("inline-user-editor.png").writeBytes(checkNotNull(img.encodeToData()?.bytes))
                img.close()
            } finally {
                editorScene.close()
            }

            val railStoreFile = File(tempHome, "rail_prefs.json")
            railStoreFile.deleteOnExit()
            val panelStore = com.abzmdbzb.chat.core.store.SidebarPanelStore(railStoreFile.absolutePath)
            val railView = com.abzmdbzb.chat.ui.WorkspaceView(
                com.abzmdbzb.chat.ui.WorkspaceConsole(scope), panelStore,
            )
            railView.openPanel(com.abzmdbzb.chat.ui.DesktopSidePanel.CONTEXT)
            val railScene = androidx.compose.ui.ImageComposeScene(48, 520) {
                com.abzmdbzb.chat.ui.theme.AppTheme(darkTheme = true, desktopClient = true) {
                    androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
                        com.abzmdbzb.chat.ui.SidePanelIconRail(railView)
                    }
                }
            }
            fun clickRailAt(y: Float) {
                railScene.sendPointerEvent(
                    androidx.compose.ui.input.pointer.PointerEventType.Move,
                    androidx.compose.ui.geometry.Offset(24f, y), timeMillis = 10L,
                )
                railScene.render(30_000_000L).close()
                railScene.sendPointerEvent(
                    androidx.compose.ui.input.pointer.PointerEventType.Press,
                    androidx.compose.ui.geometry.Offset(24f, y), timeMillis = 40L,
                    buttons = androidx.compose.ui.input.pointer.PointerButtons(isPrimaryPressed = true),
                )
                railScene.render(60_000_000L).close()
                railScene.sendPointerEvent(
                    androidx.compose.ui.input.pointer.PointerEventType.Release,
                    androidx.compose.ui.geometry.Offset(24f, y), timeMillis = 80L,
                    buttons = androidx.compose.ui.input.pointer.PointerButtons(),
                )
                railScene.render(120_000_000L).close()
            }
            try {
                railScene.render(0L).close()
                val img = railScene.render(200_000_000L)
                outDir.resolve("side-panel-rail.png").writeBytes(checkNotNull(img.encodeToData()?.bytes))
                img.close()

                // 窄图标栏顶部 1dp 分隔线 + 8dp 内边距 + 首个 36dp 图标中心 ≈ y=27；第二个图标中心 ≈ 27 + 42 = 69
                assertEquals(com.abzmdbzb.chat.ui.DesktopSidePanel.CONTEXT, railView.pane)
                clickRailAt(69f)
                assertEquals(com.abzmdbzb.chat.ui.DesktopSidePanel.GIT, railView.pane, "点击第二个图标应打开 Git 面板")
                clickRailAt(69f)
                assertEquals(null, railView.pane, "再次点击同一图标应收起面板")

                // 隐藏 Git 后图标栏第 2 个变为「任务跟踪」，并持久化到磁盘
                railView.setPanelVisible(com.abzmdbzb.chat.ui.DesktopSidePanel.GIT, false)
                val reloaded = com.abzmdbzb.chat.ui.WorkspaceView(
                    com.abzmdbzb.chat.ui.WorkspaceConsole(scope), panelStore,
                )
                assertEquals(
                    com.abzmdbzb.chat.ui.DesktopSidePanel.TRACKING,
                    reloaded.visiblePanels[1],
                    "隐藏 Git 后窄图标栏第二项应为任务跟踪，且配置已从磁盘恢复",
                )
            } finally {
                railScene.close()
            }
        } finally {
            scope.cancel()
            if (priorData != null) System.setProperty("abzmdbzb.dataDir", priorData) else System.clearProperty("abzmdbzb.dataDir")
            tempHome.deleteRecursively()
        }
    }
}
