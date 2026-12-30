package com.abzmdbzb.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import com.abzmdbzb.chat.core.model.ProtocolType
import com.abzmdbzb.chat.core.model.withGenerationFor
import com.abzmdbzb.chat.core.plugin.PluginManager
import com.abzmdbzb.chat.core.plugin.PluginRowStore
import com.abzmdbzb.chat.core.plugin.SESSION_INSIGHTS_SERVICE
import com.abzmdbzb.chat.core.plugin.sessionInsightsPlugin
import com.abzmdbzb.chat.core.protocol.ProtocolTranslator
import com.abzmdbzb.chat.core.store.ConversationStore
import com.abzmdbzb.chat.core.store.SidebarPanelStore
import com.abzmdbzb.chat.core.store.moveSidebarKey
import com.abzmdbzb.chat.core.store.normalizeSidebarOrder
import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.Conversation
import com.abzmdbzb.chat.model.ConversationStoreData
import com.abzmdbzb.chat.model.Role
import com.abzmdbzb.chat.model.RoleShareKind
import com.abzmdbzb.chat.model.ToolCallItem
import com.abzmdbzb.chat.model.UsageInfo
import com.abzmdbzb.chat.model.buildSessionInsights
import com.abzmdbzb.chat.model.conversationTurnDetail
import com.abzmdbzb.chat.model.formatIntGrouped
import com.abzmdbzb.chat.model.rawMessageLabel
import com.abzmdbzb.chat.ui.DesktopSidePanel
import com.abzmdbzb.chat.ui.SessionInsightsContent
import com.abzmdbzb.chat.ui.SessionInsightsState
import com.abzmdbzb.chat.ui.SidePanelSettingsDialog
import com.abzmdbzb.chat.ui.WorkspaceConsole
import com.abzmdbzb.chat.ui.WorkspaceView
import com.abzmdbzb.chat.ui.openSessionInsights
import com.abzmdbzb.chat.ui.theme.AppTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SessionInsightsAndRailTest {
    @Test
    fun sidebarPrefsNormalizeMovePersistAndTerminalExclusion() {
        val keys = listOf("A", "B", "C")
        assertEquals(listOf("B", "A", "C"), normalizeSidebarOrder(listOf("X", "B", "B"), keys))
        assertEquals(listOf("B", "A", "C"), moveSidebarKey(keys, "B", -1))
        assertEquals(listOf("B", "C", "A"), moveSidebarKey(keys, "A", 5))
        assertEquals(keys, moveSidebarKey(keys, "MISSING", 1))

        val temp = Files.createTempDirectory("abz-sidebar-prefs").toFile()
        val file = File(temp, "sidebar.json")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val view = WorkspaceView(WorkspaceConsole(scope), SidebarPanelStore(file.absolutePath))
            view.movePanel(DesktopSidePanel.GIT, -1) // GIT 原本在第 2 位，上移后与 CONTEXT 互换
            assertEquals(listOf(DesktopSidePanel.GIT, DesktopSidePanel.CONTEXT), view.panelOrder.take(2))
            view.setPanelVisible(DesktopSidePanel.GIT, false)
            assertFalse(DesktopSidePanel.GIT in view.visiblePanels)
            assertTrue(DesktopSidePanel.GIT in view.panelOrder, "隐藏只影响图标栏，完整顺序仍保留")

            // 从磁盘重新读取，验证持久化
            val reloaded = WorkspaceView(WorkspaceConsole(scope), SidebarPanelStore(file.absolutePath))
            assertEquals(view.panelOrder, reloaded.panelOrder)
            assertEquals(view.visiblePanels, reloaded.visiblePanels)
            reloaded.showAllPanels()
            assertEquals(8, reloaded.visiblePanels.size)

            view.pane = DesktopSidePanel.TERMINAL
            assertTrue(view.terminalStarted)
            assertFalse(view.terminal)
            view.toggleTerminal()
            assertTrue(view.terminal)
            assertNull(view.pane, "打开底部终端时收起侧栏终端，避免共用 console 冲突")
            view.console.close()
        } finally {
            scope.cancel()
            temp.deleteRecursively()
        }
    }

    @Test
    fun sessionInsightsAggregatesRealTokensAndLabels() {
        val user = ChatMessage(role = Role.USER, content = "内置浏览器已经登录", createdAt = 1_000L)
        val a1 = ChatMessage(
            role = Role.ASSISTANT, content = "答复正文", reasoning = "先思考", model = "m",
            toolCalls = listOf(ToolCallItem(name = "shell", arguments = "{}")),
            usage = UsageInfo(1000, 120, 1120, cachedTokens = 800, reasoningTokens = 50, cacheWriteTokens = 40),
            createdAt = 2_000L,
        )
        val t1 = ChatMessage(role = Role.TOOL, toolName = "shell", content = "ok", createdAt = 3_000L)
        val conv = Conversation(title = "统计会话", messages = listOf(user, a1, t1), model = "m")
        val stats = buildSessionInsights(conv)
        assertEquals(3, stats.messageCount)
        assertEquals(1, stats.userCount)
        assertEquals(1, stats.assistantCount)
        assertNull(stats.costText, "未配置单价时成本必须为空，不能伪造 0 成本")
        assertEquals(1000, stats.sessionTotals.input)
        assertEquals(50, stats.sessionTotals.reasoning)
        assertEquals(40, stats.sessionTotals.cacheWrite)
        assertEquals("80%", stats.sessionTotals.cacheHitText)
        assertEquals("user: 内置浏览器已经登录", rawMessageLabel(user))
        assertEquals("reasoning + text + shell", rawMessageLabel(a1))
        assertEquals("tool · shell", rawMessageLabel(t1))
        assertTrue(stats.roleFraction(RoleShareKind.USER) > 0f)
        assertTrue(stats.roleFraction(RoleShareKind.ASSISTANT) > stats.roleFraction(RoleShareKind.TOOL))
        assertEquals("5,483,056", formatIntGrouped(5_483_056))
        assertEquals("0", formatIntGrouped(0))

        val noDetails = ChatMessage(role = Role.ASSISTANT, content = "无明细", usage = UsageInfo(10, 2, 12))
        val noDetailTotals = buildSessionInsights(conv.copy(messages = listOf(noDetails))).sessionTotals
        assertNull(noDetailTotals.reasoning, "上游未返回推理字段时应为 null 而不是 0")
        assertNull(noDetailTotals.cacheWrite)

        val turn = conversationTurnDetail(
            conv.copy(messages = listOf(
                user,
                a1.copy(firstDeltaMs = 100L, generationDurationMs = 1_000L),
                a1.copy(firstDeltaMs = 300L, generationDurationMs = 500L),
            )),
            running = false,
            nowMs = 5_000L,
        )
        assertEquals(2, turn.steps)
        assertEquals(200L, turn.avgFirstDeltaMs)
        assertEquals(2000, turn.promptTokens)
        assertTrue(turn.throughputTps != null)
    }

    @Test
    fun protocolUsageParsesReasoningAndCacheWriteWhenReported() {
        val openAi = ProtocolTranslator.parseNonStreamResponse(
            ProtocolType.OPENAI,
            """{"choices":[{"message":{"role":"assistant","content":"hi"}}],"usage":{"prompt_tokens":120,"completion_tokens":40,"total_tokens":160,"prompt_tokens_details":{"cached_tokens":90},"completion_tokens_details":{"reasoning_tokens":28}}}""",
        ).usage
        assertNotNull(openAi)
        assertEquals(120, openAi.promptTokens)
        assertEquals(90, openAi.cachedTokens)
        assertEquals(28, openAi.reasoningTokens)
        assertNull(openAi.cacheWriteTokens)

        val anthropic = ProtocolTranslator.parseNonStreamResponse(
            ProtocolType.ANTHROPIC,
            """{"content":[{"type":"text","text":"hi"}],"usage":{"input_tokens":20,"cache_read_input_tokens":50,"cache_creation_input_tokens":30}}""",
        ).usage
        assertNotNull(anthropic)
        assertEquals(30, anthropic.cacheWriteTokens)
        assertEquals(100, anthropic.promptTokens)
        assertNull(anthropic.reasoningTokens)

        val gemini = ProtocolTranslator.parseNonStreamResponse(
            ProtocolType.GEMINI,
            """{"candidates":[{"content":{"role":"model","parts":[{"text":"hi"}]}}],"usageMetadata":{"promptTokenCount":30,"candidatesTokenCount":12,"thoughtsTokenCount":7}}""",
        ).usage
        assertNotNull(gemini)
        assertEquals(7, gemini.reasoningTokens)
    }

    @Test
    fun sessionInsightsNativePluginToggleAndServiceLifecycle() {
        val temp = Files.createTempDirectory("abz-insights-plugin").toFile()
        val manager = PluginManager(
            listOf(sessionInsightsPlugin()),
            store = PluginRowStore(File(temp, "plugins.json").absolutePath),
        )
        try {
            assertNotNull(manager.kernel.root.get(SESSION_INSIGHTS_SERVICE))
            manager.setEnabled("session.insights", false)
            assertNull(manager.kernel.root.get(SESSION_INSIGHTS_SERVICE), "停用内置插件后服务应立即从内核卸载")
            manager.setEnabled("session.insights", true)
            assertNotNull(manager.kernel.root.get(SESSION_INSIGHTS_SERVICE), "重新启用后服务应恢复挂载")
        } finally {
            temp.deleteRecursively()
        }
    }

    @Test
    fun sessionInsightsPluginGateAndScreensRender() = kotlinx.coroutines.runBlocking {
        val tempHome = Files.createTempDirectory("abz-insights-ui").toFile()
        val dataDir = File(tempHome, ".abzmdbzb-chat").apply { mkdirs() }
        val priorData = System.getProperty("abzmdbzb.dataDir")
        System.setProperty("abzmdbzb.dataDir", dataDir.absolutePath)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            com.abzmdbzb.chat.core.store.ConfigStore().save(localTestConfig())
            val now = System.currentTimeMillis()
            val conv = Conversation(
                title = "项目初步了解", model = "deepseek-v4.1-flash", createdAt = now - 3_600_000L,
                messages = listOf(
                    ChatMessage(role = Role.USER, content = "内置浏览器已经登录控制台，接下来帮我核对缓存与用量统计，并确认没有伪造数据。", createdAt = now - 3_000_000L),
                    ChatMessage(
                        role = Role.ASSISTANT, content = "已完成上下文与缓存核对，下面是统计结论与后续建议。", reasoning = "先查看当前会话 Token 分布与缓存命中情况，再核对工具执行结果。",
                        model = "deepseek-v4.1-flash", toolCalls = listOf(ToolCallItem(name = "shell", arguments = "{}")),
                        usage = UsageInfo(142_019, 290, 142_309, cachedTokens = 95_000, reasoningTokens = 23_122, cacheWriteTokens = 0),
                        firstDeltaMs = 1_200L, generationDurationMs = 18_000L, createdAt = now - 2_900_000L,
                    ),
                    ChatMessage(role = Role.TOOL, toolName = "shell", content = "命令执行完成，返回缓存统计摘要与用量明细。", toolOk = true, toolDurationMs = 840L, createdAt = now - 2_880_000L),
                    ChatMessage(
                        role = Role.ASSISTANT, content = "核对完毕：缓存命中正常，推理字段与输入输出均已真实记录。",
                        reasoning = "汇总本轮指标并整理给用户可读的中文说明。",
                        model = "deepseek-v4.1-flash",
                        usage = UsageInfo(165_431, 620, 166_051, cachedTokens = 110_000, reasoningTokens = 8_900, cacheWriteTokens = null),
                        firstDeltaMs = 900L, generationDurationMs = 21_000L, createdAt = now - 1_000_000L,
                    ),
                ),
            )
            ConversationStore(dataDir.absolutePath).save(ConversationStoreData(conversations = listOf(conv), activeId = conv.id, version = 2))
            val controller = AppController(scope)
            assertNotNull(controller.sessionInsightsService(), "内置会话洞察插件默认应启用")

            // 停用后入口跳插件设置且不弹空窗；重新启用后可正常打开
            controller.pluginManager.setEnabled("session.insights", false)
            openSessionInsights(controller, conv.id)
            assertFalse(SessionInsightsState.open)
            assertTrue(controller.settingsOpen && controller.settingsTab == "plugins")
            controller.settingsOpen = false
            controller.pluginManager.setEnabled("session.insights", true)
            assertNotNull(controller.sessionInsightsService())
            openSessionInsights(controller, conv.id)
            assertTrue(SessionInsightsState.open && !SessionInsightsState.detached)
            SessionInsightsState.detach()
            assertTrue(SessionInsightsState.detached)
            SessionInsightsState.attach()
            assertFalse(SessionInsightsState.detached)
            SessionInsightsState.close()
            assertFalse(SessionInsightsState.open)

            // 上下文快照兜底：重启（无内存缓存）后能从最后一条带 usage 的助手消息恢复真实输入与缓存
            controller.updateConfig(
                controller.config.copy(
                    settings = controller.config.settings.withGenerationFor(
                        "deepseek-v4.1-flash",
                        com.abzmdbzb.chat.core.model.ModelGenerationSettings(contextWindowTokens = 131_072),
                    ),
                ),
            )
            val fallbackCtx = controller.contextUsageFor(conv.id)
            assertNotNull(fallbackCtx)
            assertEquals(165_431, fallbackCtx.reportedPromptTokens)
            assertEquals(110_000, fallbackCtx.cachedPromptTokens)
            assertEquals(131_072, fallbackCtx.limitTokens)

            val outDir = File("build/reports/ui-review").apply { mkdirs() }
            val cardScene = ImageComposeScene(380, 900) {
                AppTheme(darkTheme = true, desktopClient = true) {
                    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                        com.abzmdbzb.chat.ui.ContextFloatingCard(controller, onDismiss = {})
                    }
                }
            }
            try {
                cardScene.render(0L).close()
                cardScene.render(250_000_000L).encodeToData()!!.bytes.let {
                    outDir.resolve("context-floating-card.png").writeBytes(it)
                }
            } finally {
                cardScene.close()
            }

            val insightsScene = ImageComposeScene(700, 980) {
                AppTheme(darkTheme = true, desktopClient = true) {
                    SessionInsightsContent(controller, conv.id, inDetachedWindow = true)
                }
            }
            try {
                insightsScene.render(0L).close()
                insightsScene.render(200_000_000L).encodeToData()!!.bytes.let {
                    outDir.resolve("session-insights.png").writeBytes(it)
                }
            } finally {
                insightsScene.close()
            }

            val settingsScene = ImageComposeScene(460, 660) {
                AppTheme(darkTheme = true, desktopClient = true) {
                    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                        val view = androidx.compose.runtime.remember {
                            WorkspaceView(WorkspaceConsole(scope), SidebarPanelStore(File(tempHome, "render-prefs.json").absolutePath))
                        }
                        SidePanelSettingsDialog(view, onDismiss = {})
                    }
                }
            }
            try {
                settingsScene.render(0L).close()
                settingsScene.render(200_000_000L).encodeToData()!!.bytes.let {
                    outDir.resolve("side-panel-settings.png").writeBytes(it)
                }
            } finally {
                settingsScene.close()
            }
        } finally {
            SessionInsightsState.close()
            scope.cancel()
            if (priorData != null) System.setProperty("abzmdbzb.dataDir", priorData) else System.clearProperty("abzmdbzb.dataDir")
            tempHome.deleteRecursively()
        }
    }
}
