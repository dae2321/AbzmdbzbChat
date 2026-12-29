package com.abzmdbzb.chat

import com.abzmdbzb.chat.core.agent.SubagentRunStatus
import com.abzmdbzb.chat.core.model.AgentAccessMode
import com.abzmdbzb.chat.core.model.DirectProviderConfig
import com.abzmdbzb.chat.core.model.directModelKey
import com.abzmdbzb.chat.core.store.ConfigStore
import com.abzmdbzb.chat.model.ApprovalDecision
import com.abzmdbzb.chat.model.Role
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SubagentAndSmallModelIntegrationTest {
    private fun sseText(content: String, model: String = "main-model"): String {
        val textJson = JsonPrimitive(content).toString()
        return "data: {\"model\":\"$model\",\"choices\":[{\"delta\":{\"content\":$textJson},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n"
    }

    private fun sseTool(id: String, name: String, argsJson: String): String {
        val payload = JsonPrimitive(argsJson).toString()
        return "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"$id\",\"type\":\"function\",\"function\":{\"name\":\"$name\",\"arguments\":$payload}}]},\"finish_reason\":\"tool_calls\"}]}\n\ndata: [DONE]\n\n"
    }

    private class Env {
        val home: File = Files.createTempDirectory("abz-agent-feat-home").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val requests = CopyOnWriteArrayList<String>()
        val counter = AtomicInteger(0)
        var reply: (String, Int) -> String = { _, _ -> "" }
        val priorData: String? = System.getProperty("abzmdbzb.dataDir")
        val priorHome: String = System.getProperty("user.home")
        var controller: AppController? = null

        fun prepare() {
            System.setProperty("user.home", home.absolutePath)
            System.setProperty("abzmdbzb.dataDir", File(home, ".abzmdbzb-chat").absolutePath)
        }

        fun start(replyFn: (String, Int) -> String): AppController {
            reply = replyFn
            prepare()
            server.executor = Executors.newCachedThreadPool()
            server.createContext("/") { ex ->
                ex.use {
                    val body = it.requestBody.bufferedReader().readText()
                    requests.add(body)
                    val bodyText = reply(body, counter.incrementAndGet()).toByteArray(Charsets.UTF_8)
                    it.responseHeaders.set("Content-Type", "text/event-stream")
                    it.sendResponseHeaders(200, bodyText.size.toLong())
                    it.responseBody.use { out -> out.write(bodyText) }
                }
            }
            server.start()
            return AppController(scope)
        }

        fun configFor(
            mode: AgentAccessMode,
            smallModel: String = "",
        ) = localTestConfig().let { base ->
            base.copy(
                defaultModel = directModelKey("p1", "main-model"),
                directProviders = listOf(DirectProviderConfig(
                    id = "p1", name = "本地直连", baseUrl = "http://127.0.0.1:${server.address.port}/v1",
                    apiKey = "local", models = listOf("main-model", "small-flash"),
                )),
                settings = base.settings.copy(
                    agentAccessMode = mode,
                    agentEnabled = true,
                    smallModel = smallModel,
                ),
            )
        }

        fun close() {
            runCatching { controller?.shutdown() }
            scope.cancel()
            runCatching { server.stop(0) }
            (server.executor as? java.util.concurrent.ExecutorService)?.shutdownNow()
            if (priorData == null) System.clearProperty("abzmdbzb.dataDir") else System.setProperty("abzmdbzb.dataDir", priorData)
            System.setProperty("user.home", priorHome)
            home.deleteRecursively()
        }
    }

    private suspend fun until(timeoutMs: Long = 15_000, condition: () -> Boolean) = withTimeout(timeoutMs) {
        while (!condition()) delay(25)
    }

    @Test
    fun foregroundExploreSubagentReadsWithoutNestingOrWriteToolsAndReturnsResultToParent() = runBlocking {
        val env = Env()
        env.prepare()
        val childBodies = CopyOnWriteArrayList<String>()
        try {
            val projectDir = File(env.home, "Workspace").apply { mkdirs() }
            File(projectDir, "note.txt").writeText("hello-subagent-content", Charsets.UTF_8)
            ConfigStore().save(env.configFor(AgentAccessMode.READ_ONLY))

            val app = env.start lit@ { body, _ ->
                if (body.contains("会话标题生成器")) {
                    return@lit sseText("读取笔记")
                }
                val isChild = !body.contains("\"name\":\"subagent\"")
                if (!isChild) {
                    if (body.contains("子智能体（") && body.contains("已完成任务并返回结果")) {
                        sseText("父任务已收到子智能体汇报")
                    } else {
                        sseTool("p-sub", "subagent", """{"task":"读取 note.txt 并汇报内容","agent_type":"explore"}""")
                    }
                } else {
                    childBodies.add(body)
                    if (body.contains("\"role\":\"tool\"") && body.contains("hello-subagent-content")) {
                        sseText("子智能体结论：note.txt 包含 hello-subagent-content")
                    } else {
                        sseTool("c-read", "read_file", """{"path":"note.txt"}""")
                    }
                }
            }
            env.controller = app
            app.createWorkspace(projectDir.absolutePath)
            app.updateSettings(app.config.settings.copy(agentAccessMode = AgentAccessMode.READ_ONLY))

            assertEquals(SendResult.ACCEPTED, app.sendMessage("请用 explore 子智能体读取 note.txt"), "notice=${app.notice} model=${app.activeChatModel} providers=${app.config.directProviders.map { it.id + ":" + it.enabled }}")
            until { app.generatingConversationId == null }

            assertEquals(2, childBodies.size, "子智能体应经历一次读文件工具往返")
            childBodies.forEach { childBody ->
                assertFalse(childBody.contains("\"name\":\"subagent\""), "子智能体工具列表不得包含 subagent")
                assertFalse(childBody.contains("\"name\":\"write_file\""), "只读 explore 子智能体不应获得 write_file")
            }
            val run = app.subagentRuns.single { it.typeId == "explore" }
            assertEquals(SubagentRunStatus.COMPLETED, run.status)
            assertTrue(app.subagentTranscript(run.id).any { it.role == Role.TOOL && it.content.contains("hello-subagent-content") })
            val finalAssistant = app.storeConversationsLastAssistant(app.activeConversation().id)
            assertTrue(finalAssistant.contains("父任务已收到子智能体汇报"), finalAssistant)
        } finally {
            env.close()
        }
    }

    @Test
    fun askSubagentWriteDelegatesApprovalToParentPromptAndExecutesAfterAllow() = runBlocking {
        val env = Env()
        env.prepare()
        try {
            val projectDir = File(env.home, "Workspace").apply { mkdirs() }
            ConfigStore().save(env.configFor(AgentAccessMode.ASK))

            val app = env.start lit@ { body, _ ->
                if (body.contains("会话标题生成器")) return@lit sseText("写入测试")
                val isChild = !body.contains("\"name\":\"subagent\"")
                if (!isChild) {
                    if (body.contains("已完成任务并返回结果")) sseText("父任务写入流程结束")
                    else sseTool("p-sub", "subagent", """{"task":"写入 out.txt 文件","agent_type":"general"}""")
                } else {
                    if (body.contains("\"role\":\"tool\"")) sseText("子任务已写入 out.txt")
                    else sseTool("c-write", "write_file", """{"path":"./out.txt","content":"written-by-child"}""")
                }
            }
            env.controller = app
            app.createWorkspace(projectDir.absolutePath)
            app.updateSettings(app.config.settings.copy(agentAccessMode = AgentAccessMode.ASK))

            assertEquals(SendResult.ACCEPTED, app.sendMessage("请派 general 子智能体写入文件"), "notice=${app.notice} model=${app.activeChatModel} providers=${app.config.directProviders.map { it.id + ":" + it.enabled }}")
            until { app.pendingApproval != null }
            val approval = app.pendingApproval!!
            assertEquals("write_file", approval.toolName)
            assertTrue(approval.goal.contains("子智能体"), approval.goal)
            app.resolveApproval(ApprovalDecision.ALLOW_ONCE, approval.id)

            until { app.generatingConversationId == null && app.subagentRuns.none { it.status == SubagentRunStatus.RUNNING } }
            assertEquals("written-by-child", File(projectDir, "out.txt").readText(Charsets.UTF_8))
            val finalAssistant = app.storeConversationsLastAssistant(app.activeConversation().id)
            assertTrue(finalAssistant.contains("父任务写入流程结束"), finalAssistant)
        } finally {
            env.close()
        }
    }

    @Test
    fun smallModelIsUsedForReviewAndFirstTurnTitleGeneration() = runBlocking {
        val env = Env()
        env.prepare()
        val reviewModels = ConcurrentLinkedQueue<String>()
        val titleModels = ConcurrentLinkedQueue<String>()
        try {
            val projectDir = File(env.home, "Workspace").apply { mkdirs() }
            ConfigStore().save(env.configFor(AgentAccessMode.REVIEW, smallModel = directModelKey("p1", "small-flash")))

            val app = env.start lit@ { body, _ ->
                val root = Json.parseToJsonElement(body).jsonObject
                val model = root["model"]?.jsonPrimitive?.content.orEmpty()
                val messages = root["messages"]?.jsonArray.orEmpty()
                val systemText = messages.firstOrNull { it.jsonObject["role"]?.jsonPrimitive?.content == "system" }
                    ?.jsonObject?.get("content")?.jsonPrimitive?.content.orEmpty()
                when {
                    systemText.contains("本地操作审查员") -> {
                        reviewModels += model
                        sseText("""{"allow":true}""", model)
                    }
                    systemText.contains("会话标题生成器") -> {
                        titleModels += model
                        sseText("登录模块排查", model)
                    }
                    else -> {
                        if (messages.any { it.jsonObject["role"]?.jsonPrimitive?.content == "tool" }) {
                            sseText("安全写入已完成", model)
                        } else {
                            sseTool("w1", "write_file", """{"path":"./safe.txt","content":"safe-content"}""")
                        }
                    }
                }
            }
            env.controller = app
            app.createWorkspace(projectDir.absolutePath)
            app.updateSettings(app.config.settings.copy(agentAccessMode = AgentAccessMode.REVIEW, smallModel = directModelKey("p1", "small-flash")))

            assertEquals(SendResult.ACCEPTED, app.sendMessage("请修改 safe.txt 文件"), "notice=${app.notice} model=${app.activeChatModel} providers=${app.config.directProviders.map { it.id + ":" + it.enabled }}")
            until { File(projectDir, "safe.txt").exists() }
            assertEquals("safe-content", File(projectDir, "safe.txt").readText(Charsets.UTF_8))
            assertEquals(null, app.pendingApproval, "低风险写操作被轻量审查模型放行，不应弹用户审批")
            until { titleModels.isNotEmpty() }
            assertTrue(reviewModels.isNotEmpty())
            assertTrue(reviewModels.all { it == "small-flash" }, reviewModels.toString())
            assertTrue(titleModels.all { it == "small-flash" }, titleModels.toString())
            val convId = app.activeConversation().id
            until { app.storeConversationsTitle(convId) == "登录模块排查" }
        } finally {
            env.close()
        }
    }

    @Test
    fun manualRenameIsNotOverwrittenByAsyncSmallModelTitle() = runBlocking {
        val env = Env()
        env.prepare()
        val titleStarted = CountDownLatch(1)
        val releaseTitle = CountDownLatch(1)
        try {
            val projectDir = File(env.home, "Workspace").apply { mkdirs() }
            ConfigStore().save(env.configFor(AgentAccessMode.AUTO, smallModel = directModelKey("p1", "small-flash")))

            val app = env.start lit@ { body, _ ->
                if (body.contains("会话标题生成器")) {
                    titleStarted.countDown()
                    releaseTitle.await(5, TimeUnit.SECONDS)
                    sseText("自动生成的标题")
                } else {
                    sseText("直接回答完成")
                }
            }
            env.controller = app
            app.createWorkspace(projectDir.absolutePath)
            app.updateSettings(app.config.settings.copy(agentAccessMode = AgentAccessMode.AUTO, smallModel = directModelKey("p1", "small-flash")))
            val convId = app.activeConversation().id

            assertEquals(SendResult.ACCEPTED, app.sendMessage("帮我梳理一下登录模块的问题"), "notice=${app.notice} model=${app.activeChatModel} providers=${app.config.directProviders.map { it.id + ":" + it.enabled }}")
            until { app.generatingConversationId == null }
            assertTrue(titleStarted.await(5, TimeUnit.SECONDS), "应触发轻量模型生成会话标题")
            app.renameConversation(convId, "用户手动指定的标题")
            releaseTitle.countDown()
            delay(500)
            assertEquals("用户手动指定的标题", app.storeConversationsTitle(convId))
        } finally {
            releaseTitle.countDown()
            env.close()
        }
    }

    private fun AppController.storeConversationsLastAssistant(convId: String): String {
        val conv = allConversations().firstOrNull { it.id == convId }
            ?: conversationsInWorkspace(activeWorkspaceId()).firstOrNull { it.id == convId }
            ?: activeConversation()
        return conv.messages.lastOrNull { it.role == Role.ASSISTANT }?.content.orEmpty()
    }

    private fun AppController.storeConversationsTitle(convId: String): String =
        allConversations().firstOrNull { it.id == convId }?.title ?: activeConversation().title
}
