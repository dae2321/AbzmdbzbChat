package com.abzmdbzb.chat

import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import com.abzmdbzb.chat.ui.ChatScreen
import com.abzmdbzb.chat.ui.TaskOverviewPanel
import com.abzmdbzb.chat.ui.theme.AppTheme
import com.abzmdbzb.chat.core.model.AgentAccessMode
import com.abzmdbzb.chat.core.model.AppSettings
import com.abzmdbzb.chat.core.model.DirectProviderConfig
import com.abzmdbzb.chat.core.model.GatewayConfig
import com.abzmdbzb.chat.core.model.directModelKey
import com.abzmdbzb.chat.core.store.ConfigStore
import com.abzmdbzb.chat.core.store.ConversationStore
import com.abzmdbzb.chat.core.store.platformDataDir
import com.abzmdbzb.chat.model.ChatAttachment
import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.Conversation
import com.abzmdbzb.chat.model.ConversationStoreData
import com.abzmdbzb.chat.model.Role
import com.abzmdbzb.chat.model.ApprovalDecision
import com.abzmdbzb.chat.model.FileChange
import com.abzmdbzb.chat.model.TaskRun
import com.abzmdbzb.chat.model.TaskStage
import com.abzmdbzb.chat.model.ToolCallItem
import com.abzmdbzb.chat.model.ToolStatus
import com.abzmdbzb.chat.model.currentRun
import com.abzmdbzb.chat.model.buildConversationSummary
import kotlinx.serialization.json.JsonPrimitive
import com.abzmdbzb.chat.ui.PastedAttachment
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

internal fun localTestConfig() = GatewayConfig(settings = AppSettings(
    gatewayUrl = "http://127.0.0.1:1",
    pluginMarketUrl = "http://127.0.0.1:1/market",
    checkUpdatesOnLaunch = false,
    semanticMemoryEnabled = false,
))

private object CrashProbe {
    @JvmStatic
    fun main(args: Array<String>) = runBlocking {
        val point = args.single()
        val controller = AppController(CoroutineScope(SupervisorJob() + Dispatchers.Unconfined))
        if (point != "before") controller.updateSettings(controller.config.settings.copy(agentAccessMode = AgentAccessMode.AUTO))
        if (point == "written" || point == "unknown") {
            val registry = requireNotNull(controller.pluginManager.toolRegistry)
            val tool = requireNotNull(registry.get(if (point == "written") "write_file" else "run_command"))
            registry.unregister(tool.name)
            registry.register(tool.copy(richHandler = { input ->
                val out = requireNotNull(tool.richHandler)(input)
                check(out.receipt.ok)
                Runtime.getRuntime().halt(86)
                out
            }))
        }
        check(controller.sendMessage("仅在隔离目录执行一次") == SendResult.ACCEPTED)
        withTimeout(12_000) {
            while (true) {
                if (point == "before" && controller.pendingApproval != null) break
                if (point == "verified" && File("verification-recorded").exists() &&
                    controller.activeConversation().messages.any { it.toolReceipt?.exitCode == 0 }) break
                check(controller.generatingConversationId != null) { controller.notice.orEmpty() }
                delay(20)
            }
        }
        Runtime.getRuntime().halt(86)
    }
}

class TaskContinuityTest {
    private val requests = CopyOnWriteArrayList<String>()
    private val release = CountDownLatch(1)
    private var reply: (Int) -> String = {
        "data: {\"choices\":[{\"delta\":{\"content\":\"收到\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n"
    }

    private suspend fun until(condition: () -> Boolean) = withTimeout(10_000) {
        while (!condition()) delay(20)
    }

    private fun isolated(block: suspend (CoroutineScope, File) -> Unit) = runBlocking {
        val root = Files.createTempDirectory("yunrun-continuity").toFile()
        val userHome = File(root, "home").apply { mkdirs() }
        val dataDir = File(root, "data").apply { mkdirs() }
        val workspace = File(dataDir, "workspace").apply { mkdirs() }
        val priorData = System.getProperty("abzmdbzb.dataDir")
        val old = System.getProperty("user.home")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        try {
            System.setProperty("user.home", userHome.absolutePath)
            System.setProperty("abzmdbzb.dataDir", dataDir.absolutePath)
            server.createContext("/") { ex ->
                ex.use {
                    requests.add(it.requestBody.bufferedReader().readText())
                    val body = reply(requests.size).toByteArray()
                    it.responseHeaders.set("Content-Type", "text/event-stream")
                    it.sendResponseHeaders(200, body.size.toLong())
                    it.responseBody.use { stream -> stream.write(body) }
                }
            }
            server.start()
            val cfg = localTestConfig()
            ConfigStore().save(cfg.copy(
                defaultModel = directModelKey("test", "fixed"),
                directProviders = listOf(DirectProviderConfig(
                    id = "test", baseUrl = "http://127.0.0.1:${server.address.port}/v1", apiKey = "local", models = listOf("fixed"),
                )),
                settings = cfg.settings.copy(agentAccessMode = AgentAccessMode.ASK),
            ))
            block(scope, workspace)
        } finally {
            release.countDown()
            scope.cancel()
            server.stop(0)
            if (priorData == null) System.clearProperty("abzmdbzb.dataDir") else System.setProperty("abzmdbzb.dataDir", priorData)
            System.setProperty("user.home", old)
            root.deleteRecursively()
        }
    }

    private fun tool(id: String, name: String, args: String): String {
        val payload = JsonPrimitive(args)
        return """data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"$id","type":"function","function":{"name":"$name","arguments":$payload}}]},"finish_reason":"tool_calls"}]}""" + "\n\ndata: [DONE]\n\n"
    }

    @Test
    fun builtInServiceWinsStartupWithoutOverridingExplicitDirectSelection() = isolated { scope, _ ->
        val mock = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val hits = CopyOnWriteArrayList<String>()
        var default = "auto"
        mock.createContext("/") { ex ->
            ex.use {
                hits += it.requestURI.path
                val data = when (it.requestURI.path) {
                    "/api/health" -> """{"ok":true,"models":2}"""
                    "/api/models" -> """{"models":[{"id":"auto","vision":true,"tools":true},{"id":"recommended","vision":false},{"id":"text","tools":false}],"defaultModel":"$default","serviceDefaults":true}"""
                    "/api/media/models" -> """{"models":[]}"""
                    else -> "{}"
                }.toByteArray()
                it.sendResponseHeaders(200, data.size.toLong())
                it.responseBody.use { out -> out.write(data) }
            }
        }
        mock.start()
        val cfg = ConfigStore().load()
        ConfigStore().save(cfg.copy(defaultModel = "", settings = cfg.settings.copy(gatewayUrl = "http://127.0.0.1:${mock.address.port}")))
        val mobile = AppController(scope, workspaceMode = false)
        try {
            until { !mobile.gatewayRefreshing }
            assertEquals("recommended", mobile.activeChatModel)
            assertEquals(false, mobile.modelInfo()?.vision)
            assertTrue(mobile.config.defaultModel.isEmpty())
            renderView("mobile-default", 375, 812) { ChatScreen(mobile) }
        } catch (t: Throwable) {
            mock.stop(0)
            throw t
        } finally {
            mobile.shutdown()
        }
        default = "recommended"
        val controller = AppController(scope)
        try {
            until { !controller.gatewayRefreshing }
            assertEquals("recommended", controller.selectedModel)
            val draft = controller.draftFor(controller.activeConversation().id)
            draft.attachments = listOf(PastedAttachment(name = "p.png", mime = "image/png", size = 1, kind = "image", imageBase64 = "YQ=="))
            assertEquals(SendResult.REJECTED, draft.submit(controller, "chat"))
            assertEquals(1, draft.attachments.size)
            assertTrue(controller.activeConversation().messages.isEmpty())
            default = "text"
            controller.refreshGateway()
            until { !controller.gatewayRefreshing }
            assertEquals("text", controller.selectedModel)
            assertEquals(SendResult.REJECTED, controller.sendMessage("需要工作区工具"))
            assertTrue("/api/chat" !in hits)
            controller.chooseModel(cfg.defaultModel)
            controller.refreshGateway()
            until { !controller.gatewayRefreshing }
            assertEquals(cfg.defaultModel, controller.selectedModel)
            assertEquals(SendResult.ACCEPTED, controller.sendMessage("direct"))
            until { controller.generatingConversationId == null }
            assertTrue(requests.single().contains("direct"))
            assertTrue("/api/embeddings" !in hits)
        } finally {
            controller.shutdown()
            mock.stop(0)
        }
    }

    @Test
    fun ordinaryChatUsesSelectedModelWithoutTheAgentBinding() = isolated { scope, _ ->
        val controller = AppController(scope)
        try {
            val bound = controller.activeAgent().copy(model = "offline-model", systemPrompt = "project-only")
            assertTrue(controller.upsertAgent(bound))
            controller.updateSettings(controller.config.settings.copy(agentEnabled = false, systemPrompt = "chat-only"))
            controller.newConversation()
            assertEquals(directModelKey("test", "fixed"), controller.activeConversation().model)
            assertEquals(SendResult.ACCEPTED, controller.sendMessage("你好"))
            until { controller.generatingConversationId == null }
            val body = requests.single()
            assertTrue(body.contains("fixed") && body.contains("chat-only"))
            assertFalse(body.contains("project-only") || body.contains("\"tools\":"))
            controller.updateSettings(controller.config.settings.copy(agentEnabled = true))
            assertEquals(bound, controller.agentForConversation(controller.activeConversation()))
            assertEquals(bound.model, controller.activeChatModel)
        } finally {
            controller.shutdown()
        }
    }

    @Test
    fun mobileKeepsConversationAliveAndOnlySendsReadableAttachments() = isolated { scope, home ->
        val original = reply
        reply = { release.await(5, TimeUnit.SECONDS); original(it) }
        val controller = AppController(scope, workspaceMode = false)
        try {
            assertTrue(controller.pluginManager.toolRegistry == null)
            assertTrue(controller.config.settings.agents.isEmpty())
            assertTrue(controller.config.settings.workspaces.isEmpty())
            assertTrue(controller.activeConversation().workspaceId.isBlank())
            val first = controller.activeConversation().id
            val draft = controller.draftFor(first)
            val file = File(home, "unsupported.bin").apply { writeBytes(byteArrayOf(0, 1)) }
            draft.attachments = listOf(PastedAttachment(file.name, "application/octet-stream", 2, file.path, "file"))
            assertEquals(SendResult.REJECTED, draft.submit(controller, "chat"))
            assertEquals(1, draft.attachments.size)
            assertTrue(requests.isEmpty())
            val png = requireNotNull(javaClass.getResourceAsStream("/brand-icon.png")).use { it.readBytes() }
            val encoded = java.util.Base64.getEncoder().encodeToString(png)
            assertTrue(com.abzmdbzb.chat.ui.decodeImageBase64(encoded) != null)
            draft.attachments = listOf(
                PastedAttachment("notes.txt", "text/plain", 4, file.path, "text", textContent = "note"),
                PastedAttachment("brand.png", "image/png", png.size.toLong(), kind = "image", imageBase64 = encoded),
            )
            assertEquals(SendResult.ACCEPTED, draft.submit(controller, "chat"))
            until { requests.isNotEmpty() }
            controller.newConversation()
            val second = controller.activeConversation().id
            assertTrue(controller.activeConversation().agentId.isBlank())
            assertTrue(controller.activeConversation().workspaceId.isBlank())
            assertEquals(first, controller.generatingConversationId)
            assertTrue(controller.draftFor(second).attachments.isEmpty())
            release.countDown()
            until { controller.generatingConversationId == null }
            assertEquals(second, controller.activeConversation().id)
            controller.selectConversation(first)
            assertEquals("收到", controller.activeConversation().messages.last().content)
            val payload = requests.single()
            assertTrue(payload.contains(encoded) && payload.contains("note"))
            assertFalse(payload.contains("unsupported.bin") || payload.contains("write_file") || payload.contains("run_command\","))
            assertFalse(payload.contains("\"tools\":"))
            assertEquals(SendResult.ACCEPTED, controller.sendMessage("这份资料的重点呢"))
            until { controller.generatingConversationId == null }
            assertTrue(requests.last().contains(encoded) && requests.last().contains("note"))
            assertTrue(controller.activeConversation().runs.isEmpty())
            renderView("conversation", 375, 812) { ChatScreen(controller) }
        } finally {
            controller.shutdown()
        }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun mobileSuggestionIsEditableAndNeverAutoSends() = isolated { scope, _ ->
        val controller = AppController(scope, workspaceMode = false)
        val draft = controller.draftFor(controller.activeConversation().id)
        val destination = File("build/reports/desktop-review").apply { mkdirs() }
        val scene = ImageComposeScene(375, 812) { AppTheme(darkTheme = false) { ChatScreen(controller) } }
        try {
            repeat(14) { scene.render(it * 60_000_000L).close() }
            scene.render(900_000_000L).use { img ->
                File(destination, "mobile.png").writeBytes(requireNotNull(img.encodeToData()).bytes)
            }
            val position = Offset(130f, 392f)
            scene.sendPointerEvent(PointerEventType.Press, position)
            scene.sendPointerEvent(PointerEventType.Release, position)
            repeat(6) { scene.render(950_000_000L + it * 60_000_000L).close() }
            assertTrue(draft.value.text.isNotBlank())
            val start = draft.value.text
            draft.value = draft.value.copy(selection = androidx.compose.ui.text.TextRange(1, 0))
            draft.insertText("补充")
            assertEquals("补充" + start.drop(1), draft.value.text)
            assertEquals(2, draft.value.selection.start)
            draft.insertText("问题")
            assertEquals("补充问题" + start.drop(1), draft.value.text)
            assertTrue(requests.isEmpty())
            assertTrue(controller.activeConversation().messages.isEmpty())
        } finally {
            scene.close()
            controller.shutdown()
        }
    }

    @Test
    fun aQueuedTurnDoesNotSilentlyChangeItsModelOrPermission() = isolated { scope, _ ->
        val original = reply
        reply = { release.await(4, TimeUnit.SECONDS); original(it) }
        val controller = AppController(scope)
        try {
            assertEquals(SendResult.ACCEPTED, controller.sendMessage("first"))
            until { requests.isNotEmpty() }
            val id = controller.activeConversation().id
            assertEquals(SendResult.QUEUED, controller.sendMessage("pending"))
            controller.updateSettings(controller.config.settings.copy(agentAccessMode = AgentAccessMode.AUTO))
            release.countDown()
            until { controller.generatingConversationId == null && controller.queuePaused || requests.size > 1 }
            assertEquals(1, requests.size)
            assertEquals("pending", controller.queuedMessagesFor(id).single().text)
            controller.updateSettings(controller.config.settings.copy(agentAccessMode = AgentAccessMode.ASK))
            controller.resumeQueue()
            until { controller.generatingConversationId == null && requests.size > 1 }
            assertTrue(controller.queuedMessagesFor(id).isEmpty())
        } finally {
            controller.shutdown()
        }
    }

    @Test
    fun queuedTaskCannotInheritANewToolExemption() = isolated { scope, _ ->
        val original = reply
        reply = { release.await(5, TimeUnit.SECONDS); original(it) }
        val controller = AppController(scope)
        try {
            assertEquals(SendResult.ACCEPTED, controller.sendMessage("first"))
            until { requests.isNotEmpty() }
            assertEquals(SendResult.QUEUED, controller.sendMessage("pending"))
            controller.updateSettings(controller.config.settings.copy(alwaysAllowTools = listOf("write_file")))
            release.countDown()
            until { controller.queuePaused || requests.size > 1 }
            assertEquals(1, requests.size)
            assertEquals("pending", controller.queuedMessages.single().text)
        } finally {
            controller.shutdown()
        }
    }

    @Test
    fun mobileInterruptionRetainsTheDraftAndWaitsForExplicitRetry() = isolated { scope, _ ->
        val input = ChatMessage(role = Role.USER, content = "文件重点", runId = "turn",
            attachments = listOf(ChatAttachment("notes.txt", "text/plain", 4, kind = "text")), attachmentContext = "note")
        val pending = ChatMessage(role = Role.ASSISTANT, model = "fixed", runId = "turn")
        val conv = Conversation(messages = listOf(input, pending))
        ConversationStore().save(ConversationStoreData(listOf(conv), conv.id))
        val controller = AppController(scope, workspaceMode = false)
        try {
            val messages = controller.activeConversation().messages
            assertTrue(messages.last().error.orEmpty().contains("中断"))
            assertEquals(input.id, messages.first().id)
            assertTrue(requests.isEmpty())
            assertEquals(SendResult.ACCEPTED, controller.retryLast())
            until { controller.generatingConversationId == null }
            assertEquals("收到", controller.activeConversation().messages.last().content)
            assertEquals(1, requests.single().split("文件重点").size - 1)
            assertTrue(requests.single().contains("note"))
        } finally {
            controller.shutdown()
        }
    }

    @Test
    fun concurrentReadsFinishOutOfOrderAndKeepSingleGuidanceAcrossReopen() = isolated { scope, _ ->
        val controller = AppController(scope)
        val completed = CopyOnWriteArrayList<String>()
        val late = CountDownLatch(1)
        val early = CountDownLatch(1)
        val original = reply
        reply = { index ->
            if (index == 1) {
                val a = tool("a", "ordered_read", """{"value":"A"}""").substringBefore("data: [DONE]")
                    .replace("\"finish_reason\":\"tool_calls\"", "\"finish_reason\":null")
                a + tool("b", "ordered_read", """{"value":"B"}""").replace("\"index\":0", "\"index\":1")
            } else original(index)
        }
        val cleanup = requireNotNull(controller.pluginManager.toolRegistry).register(com.abzmdbzb.chat.core.tools.ToolDef(
            name = "ordered_read", description = "仅测试回执顺序", parameters = kotlinx.serialization.json.buildJsonObject {},
            readOnly = true, handler = { input ->
                val key = (input["value"] as JsonPrimitive).content
                if (key == "A") {
                    late.countDown()
                    check(release.await(12, TimeUnit.SECONDS))
                }
                completed.add(key)
                if (key == "B") early.countDown()
                "return-$key"
            }
        ))
        try {
            controller.sendMessage("同时读取两个值")
            until { late.count == 0L && early.count == 0L }
            assertEquals(SendResult.ACCEPTED, controller.sendGuidance("保留原顺序"))
            release.countDown()
            until { controller.generatingConversationId == null }
            assertEquals(listOf("B","A"), completed.toList())
            assertEquals(listOf("a","b"), controller.activeConversation().messages.filter { it.role == Role.TOOL }.map { it.toolCallId })
            fun verify(body: String) {
                for (value in listOf("同时读取两个值", "保留原顺序", "return-A", "return-B")) assertEquals(1, body.split(value).size - 1, value)
                assertTrue(body.indexOf("return-A") < body.indexOf("return-B"))
                assertTrue(body.indexOf("return-B") < body.indexOf("保留原顺序"))
            }
            verify(requests[1])
            cleanup()
            controller.shutdown()
            val next = AppController(scope)
            next.sendMessage("接着说明")
            until { next.generatingConversationId == null }
            verify(requests.last())
            next.shutdown()
        } finally {
            release.countDown()
            controller.shutdown()
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun stopBeforeFirstDispatchReleasesTheSession() = isolated { _, _ ->
        val dispatcher = kotlinx.coroutines.test.StandardTestDispatcher()
        val queued = CoroutineScope(SupervisorJob() + dispatcher)
        val controller = AppController(queued)
        try {
            assertEquals(SendResult.ACCEPTED, controller.sendMessage("立即停止"))
            controller.stopGeneration()
            dispatcher.scheduler.runCurrent()
            assertEquals(null, controller.generatingConversationId)
            assertEquals(TaskStage.CANCELLED, controller.activeConversation().currentRun()?.stage)
            assertTrue(requests.isEmpty())
        } finally {
            controller.shutdown()
            queued.cancel()
        }
    }

    @Test
    fun approvalSurvivesGuidanceAndInvalidatesOnPermissionChanges() = isolated { scope, home ->
        val original = reply
        reply = { if (it == 1 || it == 3) tool("call$it", "write_file", """{"path":"file.txt","content":"denied"}""") else original(it) }
        val controller = AppController(scope)
        assertEquals(SendResult.ACCEPTED, controller.sendMessage("写入"))
        until { controller.pendingApproval != null || controller.generatingConversationId == null }
        assertEquals(TaskStage.APPROVAL, controller.activeConversation().currentRun()?.stage)
        val oldApproval = requireNotNull(controller.pendingApproval)
        assertEquals(SendResult.ACCEPTED, controller.sendGuidance("只做检查"))
        // 引导不再自动拒绝待审批，也不立即提交给模型；等用户处理完审批、工具结束后才在下一模型请求前加载
        assertEquals(oldApproval.id, controller.pendingApproval?.id)
        assertTrue(controller.activeConversation().messages.single { it.guidance }.stepId.isBlank())
        assertEquals(1, requests.size)
        controller.resolveApproval(ApprovalDecision.REJECT, oldApproval.id)
        until { controller.generatingConversationId == null }
        val conv = controller.activeConversation()
        assertFalse(File(home, "file.txt").exists())
        assertEquals("写入", buildConversationSummary(conv, false).goal)
        assertEquals(1, requests[1].split("只做检查").size - 1)
        assertTrue(conv.messages.single { it.guidance }.stepId.isNotBlank())
        controller.sendMessage("第二轮")
        until { controller.pendingApproval != null || controller.generatingConversationId == null }
        val current = requireNotNull(controller.pendingApproval)
        assertTrue(current.id != oldApproval.id)
        val second = File(home, "second").apply { mkdir() }
        controller.createWorkspace(second.absolutePath)
        assertEquals(second.absolutePath, controller.effectiveWorkspaceDir())
        controller.resolveApproval(ApprovalDecision.ALLOW_ALWAYS, oldApproval.id)
        assertEquals(current.id, controller.pendingApproval?.id)
        controller.updateSettings(controller.config.settings.copy(agentAccessMode = AgentAccessMode.READ_ONLY))
        controller.resolveApproval(ApprovalDecision.ALLOW_ALWAYS, current.id)
        until { controller.generatingConversationId == null }
        assertFalse(File(home, "file.txt").exists())
        assertFalse(File(second, "file.txt").exists())
        assertTrue(controller.config.settings.alwaysAllowTools.isEmpty())
        controller.shutdown()
    }

    @OptIn(ExperimentalComposeUiApi::class)
    private fun renderView(name: String, width: Int, height: Int, content: @androidx.compose.runtime.Composable () -> Unit) {
        val destination = File("build/reports/desktop-review").apply { mkdirs() }
        val scene = ImageComposeScene(width, height) { AppTheme(darkTheme = width >= 760, desktopClient = width >= 760) {
            androidx.compose.material3.Surface { content() }
        } }
        try {
            repeat(10) { scene.render(it * 60_000_000L).close() }
            scene.render(680_000_000L).use { img ->
                File(destination, "$name.png").writeBytes(requireNotNull(img.encodeToData()).bytes)
            }
        } finally {
            scene.close()
        }
    }

    @Test
    fun approvedBackgroundWriteRemainsInTheWorkspaceShownInThePrompt() = isolated { scope, home ->
        val original = reply
        reply = { if (it == 1) tool("folder", "write_file", """{"path":"result.txt","content":"first"}""") else original(it) }
        val controller = AppController(scope)
        val first = File(home, "first").apply { mkdir() }
        val second = File(home, "second").apply { mkdir() }
        controller.createWorkspace(first.absolutePath)
        renderView("home", 1360, 820) { ChatScreen(controller) }
        controller.sendMessage("写入第一个工作区")
        until { controller.pendingApproval != null }
        val approval = requireNotNull(controller.pendingApproval)
        assertEquals(first.absolutePath, approval.workspace)
        assertEquals("写入第一个工作区", approval.goal)
        renderView("approval", 612, 360) { com.abzmdbzb.chat.ui.ToolApprovalContent(approval) }
        controller.createWorkspace(second.absolutePath)
        controller.resolveApproval(ApprovalDecision.ALLOW_ONCE, approval.id)
        until { controller.generatingConversationId == null }
        assertEquals("first", File(first, "result.txt").readText())
        assertFalse(File(second, "result.txt").exists())
        assertEquals(second.absolutePath, controller.effectiveWorkspaceDir())
        controller.shutdown()
    }

    @Test
    fun changedFileBetweenPromptAndApprovalIsNotOverwritten() = isolated { scope, home ->
        val original = reply
        reply = { if (it == 1) tool("w", "write_file", """{"path":"draft.txt","content":"model"}""") else original(it) }
        val controller = AppController(scope)
        controller.sendMessage("写入")
        until { controller.pendingApproval != null }
        val file = File(home, "draft.txt")
        file.writeText("external")
        controller.resolveApproval(ApprovalDecision.ALLOW_ONCE, requireNotNull(controller.pendingApproval).id)
        until { controller.generatingConversationId == null }
        assertEquals("external", file.readText())
        assertEquals(ToolStatus.SKIPPED, controller.activeConversation().messages.single { it.role == Role.TOOL }.toolReceipt?.status)
        controller.shutdown()
    }

    @Test
    fun resumeAfterWriteKeepsOneReceiptAndStopsWhenFileChanges() = isolated { scope, home ->
        val original = reply
        reply = { when (it) {
            1, 3 -> tool("w$it", "write_file", """{"path":"draft.txt","content":"model"}""")
            2 -> "data: {\"choices\":[{\"delta\":{\"content\":\"部分回复\"}}]}\n\n"
            else -> original(it)
        } }
        val controller = AppController(scope)
        controller.sendMessage("执行并检查")
        until { controller.pendingApproval != null }
        controller.resolveApproval(ApprovalDecision.ALLOW_ONCE, requireNotNull(controller.pendingApproval).id)
        until { controller.generatingConversationId == null }
        val file = File(home, "draft.txt")
        assertEquals("model", file.readText())
        val initial = controller.activeConversation().currentRun()!!
        assertTrue(initial.stage.resumable)
        assertTrue(initial.events.any { it.callId == "w1" && it.approval == "ALLOW_ONCE" && it.status == null })
        assertTrue(initial.events.any { it.callId == "w1" && it.status == ToolStatus.SUCCESS })
        controller.shutdown()
        val restarted = AppController(scope)
        file.writeText("external")
        assertEquals(SendResult.REJECTED, restarted.continueTask())
        assertEquals(2, requests.size)
        file.writeText("model")
        assertEquals(SendResult.ACCEPTED, restarted.continueTask())
        until { restarted.generatingConversationId == null || restarted.pendingApproval != null }
        assertEquals(null, restarted.pendingApproval)
        val conv = restarted.activeConversation()
        assertEquals(initial.id, conv.currentRun()?.id)
        assertEquals(1, conv.messages.count { it.role == Role.USER })
        assertEquals(1, conv.messages.count { it.fileChanges.isNotEmpty() })
        assertEquals(1, conv.messages.count { it.toolReceipt?.status == ToolStatus.SKIPPED })
        assertTrue(requests[2].contains("执行并检查"))
        restarted.shutdown()
    }

    private fun crashAt(point: String) = isolated { scope, home ->
        val original = reply
        val verify = if (File.separatorChar == '\\') "python -m unittest test_value" else "python3 -m unittest test_value"
        if (point == "verified") File(home, "test_value.py").writeText(
            "import unittest\nclass ValueCheck(unittest.TestCase):\n    def test_value(self): self.assertEqual(2 + 2, 4)\n"
        )
        reply = { index ->
            if (index > 1) {
                if (point == "verified") File(home, "verification-recorded").createNewFile()
                release.await(18, TimeUnit.SECONDS)
                original(index)
            } else when (point) {
                "unknown" -> tool("cmd", "run_command", """{"command":"echo once >> actions.txt"}""")
                "verified" -> tool("test", "run_command", """{"command":"$verify"}""")
                else -> tool("write", "write_file", """{"path":"once.txt","content":"saved"}""")
            }
        }
        val classPath = generateSequence(javaClass.classLoader) { it.parent }
            .filterIsInstance<java.net.URLClassLoader>().flatMap { it.getURLs().asSequence() }
            .filter { it.protocol == "file" }.map { File(it.toURI()).absolutePath }.distinct()
            .joinToString(File.pathSeparator).ifBlank { System.getProperty("java.class.path") }
        val args = File(home, "probe.args").apply { writeText("-cp\n\"${classPath.replace('\\', '/')}\"\n") }
        val log = File(home, "probe.log")
        val process = ProcessBuilder(
            File(System.getProperty("java.home"), "bin/java").absolutePath,
            "-Djava.awt.headless=true", "-Duser.home=$home", "-Dabzmdbzb.dataDir=${platformDataDir()}",
            "@${args.absolutePath}", CrashProbe::class.java.name, point,
        ).directory(home).redirectErrorStream(true).redirectOutput(log).start()
        try {
            assertTrue(process.waitFor(25, TimeUnit.SECONDS), "测试进程未按预期退出")
            assertEquals(86, process.exitValue(), log.readText().takeLast(1800))
        } finally {
            release.countDown()
            if (process.isAlive) process.destroyForcibly().waitFor()
        }
        val controller = AppController(scope)
        try {
            val conv = controller.activeConversation()
            val run = requireNotNull(conv.currentRun())
            val msg = conv.messages.single { it.role == Role.TOOL }
            val expected = when (point) {
                "before" -> ToolStatus.SKIPPED
                "unknown" -> ToolStatus.UNKNOWN
                else -> ToolStatus.SUCCESS
            }
            assertEquals(expected, msg.toolReceipt?.status)
            assertEquals(if (point == "unknown") TaskStage.REVIEW else TaskStage.INTERRUPTED, run.stage)
            when (point) {
                "before" -> assertFalse(File(home, "once.txt").exists())
                "written" -> assertEquals("saved", File(home, "once.txt").readText())
                "verified" -> assertEquals(0, msg.toolReceipt?.exitCode)
                "unknown" -> {
                    assertEquals(SendResult.REJECTED, controller.continueTask())
                    assertEquals(1, File(home, "actions.txt").readLines().size)
                }
            }
            assertEquals(null, controller.generatingConversationId)
            assertEquals(if (point == "verified") 2 else 1, requests.size)
        } finally {
            controller.shutdown()
        }
    }

    @Test fun processExitBeforeApprovalDoesNotCreateAFile() = crashAt("before")
    @Test fun processExitAfterWriteReconcilesByReadingTheFile() = crashAt("written")
    @Test fun processExitAfterUnknownSideEffectRequiresReview() = crashAt("unknown")
    @Test fun processExitAfterVerificationPreservesEvidence() = crashAt("verified")

    @Test
    fun crashRecoveryDistinguishesNotStartedUnknownAndReadBack() = isolated { scope, home ->
        val file = File(home, "ready.txt").apply { writeText("saved") }
        val goal = ChatMessage(role = Role.USER, content = "执行", runId = "r")
        val assistant = ChatMessage(
            id = "step", role = Role.ASSISTANT, runId = "r", stepId = "step",
            toolCalls = listOf(ToolCallItem("a", "write_file"), ToolCallItem("b", "run_command")),
        )
        val run = TaskRun(
            "r", goal.id, "default", home.absolutePath, "ASK", directModelKey("test", "fixed"), "general",
            stage = TaskStage.EXECUTING, steps = 1, activeCallId = "a",
            preview = FileChange(path = "ready.txt", filePath = file.absolutePath, after = "saved"),
        )
        val conv = Conversation(messages = listOf(goal, assistant), runs = listOf(run))
        val second = conv.copy(id = "second", runs = listOf(run.copy(activeCallId = "b", preview = null)))
        ConversationStore().save(ConversationStoreData(listOf(conv, second), second.id)).getOrThrow()
        val controller = AppController(scope)
        val first = controller.store.conversations.first { it.id == conv.id }
        assertEquals(TaskStage.INTERRUPTED, first.currentRun()?.stage)
        assertEquals(listOf(ToolStatus.SUCCESS, ToolStatus.SKIPPED), first.messages.mapNotNull { it.toolReceipt?.status })
        val uncertain = controller.activeConversation()
        assertEquals(TaskStage.REVIEW, uncertain.currentRun()?.stage)
        assertEquals(ToolStatus.UNKNOWN, uncertain.messages.last().toolReceipt?.status)
        assertEquals(SendResult.REJECTED, controller.continueTask())
        assertTrue(requests.isEmpty())
        controller.shutdown()
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun desktopReviewAndScrollFollowTheActiveTask() = isolated { scope, _ ->
        val original = reply
        reply = { when (it) {
            1 -> tool("write", "write_file", """{"path":"draft.txt","content":"local"}""")
            2 -> tool("verify", "run_command", """{"command":"exit 7"}""")
            else -> original(it).replace("收到", "已写入 draft.txt，验证命令退出码为 7，尚未通过。")
        } }
        val controller = AppController(scope)
        controller.updateSettings(controller.config.settings.copy(agentAccessMode = AgentAccessMode.AUTO))
        controller.sendMessage("生成 draft.txt 并检查命令退出状态")
        until { controller.generatingConversationId == null }
        val conv = controller.activeConversation()
        assertTrue(conv.messages.any { it.toolReceipt?.exitCode == 7 })
        renderView("review", 436, 812) { TaskOverviewPanel(controller, initialReview = true) }
        renderView("before-resize", 800, 640) { ChatScreen(controller) }
        val draft = controller.draftFor(conv.id)
        val destination = File("build/reports/desktop-review").apply { mkdirs() }
        val scene = ImageComposeScene(1360, 820) { AppTheme(darkTheme = false) { ChatScreen(controller) } }
        val panel = ImageComposeScene(375, 820) { AppTheme(darkTheme = false) { TaskOverviewPanel(controller) } }
        try {
            repeat(8) { scene.render(it * 50_000_000L).close(); panel.render(it * 50_000_000L).close() }
            scene.render(500_000_000L).use { img ->
                File(destination, "task.png").writeBytes(requireNotNull(img.encodeToData()).bytes)
            }
            panel.render(500_000_000L).use { img ->
                File(destination, "panel.png").writeBytes(requireNotNull(img.encodeToData()).bytes)
            }
            val initialRows = draft.listState.layoutInfo.totalItemsCount
            reply = { original(it).replace("收到", "进度更新。".repeat(1200)) }
            controller.sendMessage("请展示长回复")
            until { controller.generatingConversationId == null }
            Snapshot.sendApplyNotifications()
            repeat(15) { scene.render(600_000_000L + it * 50_000_000L).close() }
            assertTrue(draft.listState.layoutInfo.totalItemsCount > initialRows, "长回复没有出现在列表中")
            assertTrue(draft.listState.canScrollBackward)
            assertTrue(draft.follow)
            assertFalse(draft.listState.canScrollForward)
            scene.constraints = androidx.compose.ui.unit.Constraints(maxWidth = 1360, maxHeight = 678)
            repeat(6) { scene.render(1_305_000_000L + it * 15_000_000L).close() }
            assertTrue(draft.follow)
            assertFalse(draft.listState.canScrollForward, "缩小工作区后应保留最新回复")
            val position = Offset(800f, 355f)
            scene.sendPointerEvent(PointerEventType.Move, position)
            scene.sendPointerEvent(PointerEventType.Scroll, position, scrollDelta = Offset(0f, -8f))
            repeat(15) { scene.render(1_400_000_000L + it * 50_000_000L).close() }
            if (!draft.listState.canScrollForward) scene.render(2_200_000_000L).use { img ->
                File(destination, "scroll.png").writeBytes(requireNotNull(img.encodeToData()).bytes)
            }
            assertTrue(draft.listState.canScrollForward, "scroll back=" + draft.listState.canScrollBackward +
                ", follow=" + draft.follow + ", index=" + draft.listState.firstVisibleItemIndex +
                ", offset=" + draft.listState.firstVisibleItemScrollOffset + ", rows=" + draft.listState.layoutInfo.totalItemsCount +
                ", reply=" + controller.activeConversation().messages.last().content.length)
            assertFalse(draft.follow)
            val before = draft.listState.firstVisibleItemIndex to draft.listState.firstVisibleItemScrollOffset
            controller.sendMessage("继续输出")
            until { controller.generatingConversationId == null }
            Snapshot.sendApplyNotifications()
            repeat(10) { scene.render(2_300_000_000L + it * 50_000_000L).close() }
            assertEquals(before, draft.listState.firstVisibleItemIndex to draft.listState.firstVisibleItemScrollOffset)
            draft.follow = true
            Snapshot.sendApplyNotifications()
            repeat(10) { scene.render(3_000_000_000L + it * 50_000_000L).close() }
            assertFalse(draft.listState.canScrollForward)
        } finally {
            scene.close()
            panel.close()
            controller.shutdown()
        }
    }

    @Test
    fun fileReviewOnlyRevertsTheLatestWriteAndNeverOverwritesAnExternalEdit() = isolated { scope, home ->
        val original = reply
        val file = File(home, "draft.txt").apply { writeText("original") }
        reply = { when (it) {
            1 -> tool("first", "write_file", """{"path":"draft.txt","content":"first"}""")
            2 -> tool("second", "write_file", """{"path":"draft.txt","content":"second"}""")
            else -> original(it)
        } }
        val controller = AppController(scope)
        try {
            controller.updateSettings(controller.config.settings.copy(agentAccessMode = AgentAccessMode.AUTO))
            controller.sendMessage("写两次同一个文件")
            until { controller.generatingConversationId == null }
            val conv = controller.activeConversation()
            val edits = conv.messages.filter { it.fileChanges.isNotEmpty() }
            assertEquals(2, edits.size)
            renderView("narrow", 760, 680) { ChatScreen(controller) }
            controller.rollbackMessageChanges(conv.id, edits.first().id, file.absolutePath)
            assertTrue(controller.notice.orEmpty().contains("重新审阅"))
            assertEquals("second", file.readText())
            controller.rollbackMessageChanges(conv.id, edits.last().id, file.absolutePath)
            assertEquals("first", file.readText())
            val active = com.abzmdbzb.chat.model.collectConversationArtifacts(controller.activeConversation()).single()
            assertEquals("original", active.changes.single().before)
            assertEquals("first", active.changes.single().after)
            file.writeText("external")
            controller.rollbackMessageChanges(conv.id, edits.first().id, file.absolutePath)
            assertEquals("external", file.readText())
            assertFalse(controller.activeConversation().messages.first { it.id == edits.first().id }.fileChanges.single().undone)
        } finally {
            controller.shutdown()
        }
    }

    @Test
    fun undoInvalidatesAPassingCheckAndIsVisibleAfterReopen() = isolated { scope, home ->
        val verify = if (File.separatorChar == '\\') "python -m unittest test_value" else "python3 -m unittest test_value"
        File(home, "test_value.py").writeText(
            "import unittest,pathlib\nclass ValueCheck(unittest.TestCase):\n    def test_value(self): self.assertEqual(pathlib.Path('draft.txt').read_text(), 'new')\n"
        )
        val original = reply
        val file = File(home, "draft.txt").apply { writeText("old") }
        reply = { when (it) {
            1 -> tool("write", "write_file", """{"path":"draft.txt","content":"new"}""")
            2 -> tool("verify", "run_command", """{"command":"$verify"}""")
            else -> original(it)
        } }
        val controller = AppController(scope)
        controller.updateSettings(controller.config.settings.copy(agentAccessMode = AgentAccessMode.AUTO))
        controller.sendMessage("更新并验证")
        until { controller.generatingConversationId == null }
        val conv = controller.activeConversation()
        assertEquals(TaskStage.CHECK_PASSED, conv.currentRun()?.stage)
        controller.rollbackMessageChanges(conv.id, conv.messages.single { it.fileChanges.isNotEmpty() }.id)
        assertEquals("old", file.readText(), controller.notice)
        assertEquals(TaskStage.UNVERIFIED, controller.activeConversation().currentRun()?.stage, controller.notice)
        assertEquals(TaskStage.UNVERIFIED, ConversationStore().load().conversations.single().currentRun()?.stage, controller.notice)
        controller.shutdown()
        val reopened = AppController(scope)
        assertEquals(TaskStage.UNVERIFIED, reopened.activeConversation().currentRun()?.stage)
        reopened.continueTask()
        until { reopened.generatingConversationId == null }
        assertEquals(TaskStage.UNVERIFIED, reopened.activeConversation().currentRun()?.stage)
        assertTrue("已撤销" in requests.last())
        reopened.shutdown()
    }

    @Test
    fun staleWritersAndUnexpectedSnapshotVersionsNeverOverwriteHistory() = isolated { _, _ ->
        val first = ConversationStore()
        val data = first.load().copy(activeId = "first")
        first.save(data).getOrThrow()
        val second = ConversationStore()
        second.load()
        first.save(data.copy(activeId = "latest")).getOrThrow()
        assertTrue(second.save(data.copy(activeId = "stale")).isFailure)
        assertEquals("latest", ConversationStore().load().activeId)
        val file = File(platformDataDir(), "conversations.v2.json")
        val backup = File(file.absolutePath + ".bak")
        val previous = backup.readText()
        file.writeText("""{"version":99,"activeId":"future"}""")
        assertTrue(first.save(data).isFailure)
        val reader = ConversationStore()
        assertEquals("first", reader.load().activeId)
        assertTrue(reader.loadError != null)
        assertTrue(reader.save(data).isFailure)
        assertEquals(previous, backup.readText())
        assertTrue(file.readText().contains("future"))
    }

    @Test
    fun failedCheckpointBeforeWriteStopsWithoutMutatingTheFile() = isolated { scope, home ->
        reply = { tool("w", "write_file", """{"path":"must-not-exist.txt","content":"secret"}""") }
        val controller = AppController(scope)
        controller.sendMessage("测试写入前的检查点")
        until { controller.pendingApproval != null }
        val backup = File(platformDataDir(), "conversations.v2.json.bak")
        assertTrue(backup.renameTo(File(platformDataDir(), "previous.json")))
        assertTrue(backup.mkdir())
        controller.resolveApproval(ApprovalDecision.ALLOW_ONCE, requireNotNull(controller.pendingApproval).id)
        until { controller.generatingConversationId == null }
        assertFalse(File(home, "must-not-exist.txt").exists())
        assertTrue(controller.activeConversation().currentRun()?.stage?.resumable == true)
        assertEquals(1, requests.size)
        controller.shutdown()
    }

    @Test
    fun legacyConversationSurvivesInvalidSnapshotAndFailedSave() = isolated { _, _ ->
        val file = File(platformDataDir(), "conversations.json")
        val legacy = """{"activeId":"old","conversations":[{"id":"old","title":"旧对话"}]}"""
        file.writeText(legacy)
        val storage = ConversationStore()
        val data = storage.load()
        assertEquals("旧对话", data.conversations.single().title)
        storage.save(data.copy(activeId = "new"))
        assertEquals(legacy, file.readText())
        assertEquals("new", ConversationStore().load().activeId)
    }

    @Test
    fun damagedHistoryIsNeverReplacedWithAnEmptyConversation() = isolated { scope, _ ->
        val file = File(platformDataDir(), "conversations.json")
        file.writeText("{broken")
        val controller = AppController(scope)
        assertEquals("{broken", file.readText())
        assertTrue(controller.notice.orEmpty().contains("读取"))
        controller.shutdown()
    }

    @Test
    fun attachmentOnlyRetryPreservesTheOriginalTurnAndTheImage() = isolated { scope, _ ->
        val image = ChatAttachment("test.png", "image/png", 4, kind = "image", imageBase64 = "aGVsbG8=")
        val input = ChatMessage(role = Role.USER, attachments = listOf(image), attachmentContext = "图像副本")
        val failed = ChatMessage(role = Role.ASSISTANT, error = "断流")
        val conv = Conversation(messages = listOf(input, failed))
        ConversationStore().save(ConversationStoreData(listOf(conv), conv.id))
        val controller = AppController(scope)
        controller.retryLast()
        until { controller.generatingConversationId == null }
        val msgs = controller.activeConversation().messages
        assertEquals(listOf(input.id, failed.id), msgs.take(2).map { it.id })
        assertEquals(listOf(image), msgs.last { it.role == Role.USER }.attachments)
        assertEquals("收到", msgs.last().content)
        assertEquals(1, requests.single().split("aGVsbG8=").size - 1)
        controller.shutdown()
    }

    @Test
    fun fullQueueAndRejectedInputStayAvailableUntilResumed() = isolated { scope, _ ->
        val original = reply
        reply = { release.await(5, TimeUnit.SECONDS); original(it) }
        val controller = AppController(scope)
        val first = controller.activeConversation().id
        val draft = controller.draftFor(first)
        val input = androidx.compose.ui.text.input.TextFieldValue("保留输入", androidx.compose.ui.text.TextRange(2))
        draft.value = input
        val attached = PastedAttachment("image.png", "image/png", 2, kind = "image", imageBase64 = "eHg=")
        draft.attachments = listOf(attached)
        controller.newConversation()
        // 未发送的新对话草稿再次点击新对话时继续编辑，输入框内容保留且不新增会话。
        assertEquals(first, controller.activeConversation().id)
        assertEquals(input, controller.draftFor(first).value)
        assertEquals(listOf(attached), controller.draftFor(first).attachments)
        controller.chooseModel("")
        assertEquals(SendResult.REJECTED, draft.submit(controller, "chat"))
        assertEquals(listOf(attached), draft.attachments)
        controller.chooseModel(directModelKey("test", "fixed"))
        controller.sendMessage("执行中")
        until { requests.isNotEmpty() }
        repeat(20) { assertEquals(SendResult.QUEUED, controller.sendMessage("排队$it")) }
        assertEquals(SendResult.REJECTED, draft.submit(controller, "chat"))
        assertEquals(input, draft.value)
        controller.stopGeneration()
        release.countDown()
        until { controller.generatingConversationId == null }
        assertEquals(20, controller.queuedMessages.size)
        val last = controller.queuedMessages.last()
        controller.prioritizeQueuedMessage(last.id)
        controller.editQueuedMessage(last.id, "修订")
        assertEquals(last.copy(text = "修订"), controller.queuedMessages.first())
        assertEquals("排队0", controller.queuedMessages[1].text)
        controller.chooseModel("")
        controller.resumeQueue()
        assertEquals(20, controller.queuedMessages.size)
        assertTrue(controller.queuePaused)
        controller.clearQueuedMessages(first)
        controller.chooseModel(directModelKey("test", "fixed"))
        assertEquals(SendResult.ACCEPTED, draft.submit(controller, "chat"))
        until { controller.generatingConversationId == null }
        assertTrue(draft.value.text.isBlank() && draft.attachments.isEmpty())
        controller.shutdown()
    }

    @Test
    fun stoppingDuringApprovalDoesNotAuthorizeOrDispatchAnotherRound() = isolated { scope, home ->
        reply = { tool("need-confirmation", "write_file", """{"path":"blocked.txt","content":"skip"}""") }
        val c = AppController(scope)
        try {
            assertEquals(SendResult.ACCEPTED, c.sendMessage("等待确认"))
            until { c.pendingApproval != null }
            val prompt = requireNotNull(c.pendingApproval)
            c.stopGeneration()
            until { c.generatingConversationId == null }
            c.resolveApproval(ApprovalDecision.ALLOW_ALWAYS, prompt.id)
            assertEquals(null, c.pendingApproval)
            assertEquals(TaskStage.CANCELLED, c.activeConversation().currentRun()?.stage)
            assertEquals(ToolStatus.CANCELLED, c.activeConversation().messages.last().toolReceipt?.status)
            assertFalse("write_file" in c.config.settings.alwaysAllowTools)
            assertFalse(File(home, "blocked.txt").exists())
            assertEquals(1, requests.size)
        } finally {
            c.shutdown()
        }
    }

    @Test
    fun stoppingDoesNotDispatchOrDeleteTheQueue() = isolated { scope, _ ->
        val previous = reply
        reply = { release.await(5, TimeUnit.SECONDS); previous(it) }
        val controller = AppController(scope)
        controller.sendMessage("一")
        until { requests.isNotEmpty() }
        val attachment = PastedAttachment("note.txt", "text/plain", 2, kind = "text", textContent = "ok")
        controller.sendMessage("二", listOf(attachment))
        controller.stopGeneration()
        release.countDown()
        until { controller.generatingConversationId == null }
        assertEquals(1, requests.size)
        assertEquals(attachment, controller.queuedMessages.single().attachments.single())
        assertFalse(controller.guidanceAvailable)
        controller.resumeQueue()
        until { controller.generatingConversationId == null }
        assertEquals(2, requests.size)
        assertTrue(controller.queuedMessages.isEmpty())
        assertTrue(requests.last().contains("note.txt"))
        controller.shutdown()
    }

    @Test
    fun cancellingAContextLookupDoesNotWaitForTheResponseBody() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val entered = CountDownLatch(1)
        try {
            server.createContext("/") { ex ->
                ex.use {
                    it.sendResponseHeaders(200, 0)
                    it.responseBody.flush()
                    entered.countDown()
                    release.await(4, TimeUnit.SECONDS)
                }
            }
            server.start()
            val job = CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
                com.abzmdbzb.chat.core.net.createHttpTransport().execute(
                    com.abzmdbzb.chat.core.net.HttpRequest(url = "http://127.0.0.1:${server.address.port}/")
                )
            }
            try {
                assertTrue(entered.await(3, TimeUnit.SECONDS))
                job.cancel()
                withTimeout(1_500) { job.join() }
                assertTrue(job.isCancelled)
            } finally {
                release.countDown()
                job.cancel()
            }
        } finally {
            release.countDown()
            server.stop(0)
        }
    }

    @Test
    fun forkingACompletedStepPersistsWithoutModifyingTheOtherConversation() = isolated { scope, _ ->
        val controller = AppController(scope)
        try {
            assertEquals(SendResult.ACCEPTED, controller.sendMessage("在隔离项目中测试分支"))
            until { controller.generatingConversationId == null }
            val original = controller.activeConversation()
            val target = original.messages.last()
            assertEquals(Role.ASSISTANT, target.role)
            controller.draftFor(original.id).appendReference("原对话草稿")
            controller.forkConversation(target.id)
            val branch = controller.activeConversation()
            assertTrue(original.id != branch.id)
            assertTrue(branch.runs.isEmpty() && branch.approvedTools.isEmpty())
            assertTrue(branch.messages.all { it.runId.isEmpty() && it.requestId.isEmpty() })
            assertTrue(controller.draftFor(branch.id).value.text.isBlank())
            val stored = ConversationStore().load()
            assertEquals(branch.id, stored.activeId)
            assertEquals(original, stored.conversations.first { it.id == original.id })
            assertEquals(1, requests.size)
            controller.selectConversation(original.id)
            assertEquals("原对话草稿\n", controller.draftFor(original.id).value.text)
        } finally {
            controller.shutdown()
        }
    }

    @Test
    fun interruptedAnswerDoesNotLeaveADuplicateOrStaleBanner() = isolated { scope, _ ->
        val success = reply
        reply = { n ->
            if (n == 1) "data: {\"choices\":[{\"delta\":{\"content\":\"片段\"}}]}\n\n" else success(n)
        }
        val c = AppController(scope)
        try {
            assertEquals(SendResult.ACCEPTED, c.sendMessage("继续检查"))
            until { c.generatingConversationId == null }
            val partial = c.activeConversation().messages.last()
            assertEquals("片段", partial.content)
            assertTrue(partial.error != null)
            assertEquals(null, c.notice)
            c.notice = partial.error
            assertEquals(SendResult.ACCEPTED, c.continueTask())
            until { c.generatingConversationId == null }
            assertEquals(null, c.notice)
            assertEquals("收到", c.activeConversation().messages.last().content)
            assertEquals(2, requests.size)
        } finally {
            c.shutdown()
        }
    }

    @Test
    fun failedOrdinaryResponsePausesQueuedFollowUpUntilExplicitResume() = isolated { scope, _ ->
        val c = AppController(scope)
        try {
            c.updateSettings(c.config.settings.copy(agentEnabled = false))
            val success = reply
            reply = { n ->
                if (n == 1) {
                    release.await(4, TimeUnit.SECONDS)
                    "data: {\"error\":{\"message\":\"closed\"}}\n\n"
                } else success(n)
            }
            assertEquals(SendResult.ACCEPTED, c.sendMessage("第一条"))
            until { requests.size == 1 }
            assertEquals(SendResult.QUEUED, c.sendMessage("第二条"))
            release.countDown()
            until { c.generatingConversationId == null }
            assertTrue(c.queuePaused)
            assertEquals(1, c.queuedMessages.size)
            assertEquals(1, requests.size)
            assertTrue(c.activeConversation().messages.last().error != null)
            c.resumeQueue()
            until { requests.size == 2 && c.generatingConversationId == null }
            assertTrue(c.queuedMessages.isEmpty())
        } finally {
            release.countDown()
            c.shutdown()
        }
    }

    @Test
    fun gatewayDiscoveryOverlapsHealthAndModelsWithoutMakingAChatRequest() = isolated { scope, _ ->
        val mock = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(3)
        val catalogRead = CountDownLatch(1)
        val simultaneous = java.util.concurrent.atomic.AtomicBoolean()
        val available = java.util.concurrent.atomic.AtomicBoolean()
        val chats = java.util.concurrent.atomic.AtomicInteger()
        mock.executor = pool
        mock.createContext("/") { ex ->
            ex.use {
                val text = when (it.requestURI.path) {
                    "/api/health" -> {
                        simultaneous.set(catalogRead.await(2, TimeUnit.SECONDS))
                        if (available.get()) """{"ok":true,"ready":true}""" else """{"ok":false}"""
                    }
                    "/api/models" -> {
                        catalogRead.countDown()
                        """{"models":[{"id":"auto","tools":true},{"id":"mock","tools":true}],"defaultModel":"mock"}"""
                    }
                    "/api/chat" -> { chats.incrementAndGet(); "{}" }
                    else -> "{}"
                }.toByteArray()
                it.sendResponseHeaders(200, text.size.toLong())
                it.responseBody.use { sink -> sink.write(text) }
            }
        }
        mock.start()
        val cfg = localTestConfig()
        ConfigStore().save(cfg.copy(settings = cfg.settings.copy(gatewayUrl = "http://127.0.0.1:${mock.address.port}")))
        val client = AppController(scope)
        try {
            until { !client.gatewayRefreshing }
            assertTrue(simultaneous.get())
            assertEquals(GatewayConnectionState.OFFLINE, client.gatewayState)
            val draft = client.draftFor(client.activeConversation().id)
            draft.insertText("保留这条草稿")
            assertEquals(SendResult.REJECTED, client.sendMessage(draft.value.text))
            assertTrue(client.notice.orEmpty().contains("未发送"))
            available.set(true)
            client.refreshGateway()
            until { !client.gatewayRefreshing }
            assertEquals(null, client.notice)
            assertEquals("保留这条草稿", draft.value.text)
            assertTrue(client.activeConversation().messages.isEmpty())
            assertEquals(GatewayConnectionState.ONLINE, client.gatewayState)
            assertEquals("mock", client.activeChatModel)
            assertEquals(0, chats.get())
        } finally {
            client.shutdown()
            mock.stop(0)
            pool.shutdownNow()
        }
    }
}
