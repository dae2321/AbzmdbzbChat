package com.abzmdbzb.chat

import com.abzmdbzb.chat.core.model.DirectProviderConfig
import com.abzmdbzb.chat.core.model.directModelKey
import com.abzmdbzb.chat.core.store.ConfigStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import com.sun.net.httpserver.HttpServer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * 新对话草稿（参考 OpenChamber）：
 * 未发送的新对话不加入侧边栏/会话存储；输入框已有草稿时再次点击新对话继续编辑；
 * 第一次发送才正式写入会话，并落在目标项目、排在该项目会话列表最前。
 */
class NewConversationPlacementTest {

    @Test
    fun unsentNewConversationStaysDraftAndMaterializesOnFirstSend() = runBlocking {
        val oldHome = System.getProperty("user.home")
        val tempHome = Files.createTempDirectory("abz-new-chat").toFile()
        val priorData = System.setProperty("abzmdbzb.dataDir", File(tempHome, ".abzmdbzb-chat").absolutePath)
        System.setProperty("user.home", tempHome.absolutePath)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        try {
            server.createContext("/") { ex ->
                ex.use {
                    it.requestBody.bufferedReader().readText()
                    val body = ("data: {\"choices\":[{\"delta\":{\"content\":\"收到\"},\"finish_reason\":\"stop\"}]}\n\n" +
                        "data: [DONE]\n\n").toByteArray()
                    it.responseHeaders.set("Content-Type", "text/event-stream")
                    it.sendResponseHeaders(200, body.size.toLong())
                    it.responseBody.use { out -> out.write(body) }
                }
            }
            server.start()
            val base = localTestConfig()
            ConfigStore().save(base.copy(
                defaultModel = directModelKey("test", "fixed"),
                directProviders = listOf(DirectProviderConfig(
                    id = "test", baseUrl = "http://127.0.0.1:${server.address.port}/v1", apiKey = "local", models = listOf("fixed"),
                )),
            ))
            val controller = AppController(scope)

            val projectDir = File(tempHome, "Proj").apply { mkdirs() }
            val ws = controller.createWorkspace(projectDir.absolutePath)!!
            val other = controller.createWorkspace(File(tempHome, "Other").apply { mkdirs() }.absolutePath)!!

            controller.selectWorkspace(ws.id)
            controller.newConversation()
            val draft = controller.activeConversation()
            assertEquals(ws.id, draft.workspaceId)
            assertTrue(controller.store.conversations.isEmpty(), "未发送的新对话不进入会话列表")

            // 连续点击新对话、切换项目后再点新对话，都继续使用同一份草稿而不新增会话。
            controller.newConversation()
            assertEquals(draft.id, controller.activeConversation().id)
            controller.selectWorkspace(other.id)
            assertEquals(draft.id, controller.activeConversation().id)
            assertEquals(other.id, controller.activeConversation().workspaceId)
            controller.selectWorkspace(ws.id)
            assertEquals(draft.id, controller.activeConversation().id)
            assertEquals(ws.id, controller.activeConversation().workspaceId)
            assertTrue(controller.store.conversations.isEmpty())

            // 输入框已有草稿时点击新对话：继续编辑该草稿。
            val input = androidx.compose.ui.text.input.TextFieldValue("第一条消息")
            controller.draftFor(draft.id).value = input
            controller.newConversation()
            assertEquals(draft.id, controller.activeConversation().id)
            assertEquals(input, controller.draftFor(draft.id).value)

            // 第一次发送才正式落到当前项目并排在该项目会话列表最前。
            assertEquals(SendResult.ACCEPTED, controller.sendMessage("第一条消息"))
            withTimeout(10_000) { while (controller.generatingConversationId != null) delay(20) }
            val groupAfterFirst = controller.store.conversations.filter { it.workspaceId == ws.id }
            assertEquals(1, groupAfterFirst.size)
            assertEquals(draft.id, groupAfterFirst.single().id)

            // 发送后再点新对话才会得到新的未发送草稿，且在发送前仍不进入列表。
            controller.newConversation()
            val secondDraft = controller.activeConversation()
            assertNotEquals(draft.id, secondDraft.id)
            assertEquals(ws.id, secondDraft.workspaceId)
            assertEquals(1, controller.store.conversations.size)
            assertEquals(SendResult.ACCEPTED, controller.sendMessage("第二条消息"))
            withTimeout(10_000) { while (controller.generatingConversationId != null) delay(20) }

            val group = controller.store.conversations.filter { it.workspaceId == ws.id }
            assertEquals(2, group.size)
            assertEquals(secondDraft.id, group.first().id, "新对话应排在该项目会话列表最前")
            assertEquals(draft.id, group[1].id, "原有会话相对顺序不变")
            assertTrue(controller.conversationsInWorkspace(ws.id).contains(group.first()))
            controller.shutdown()
        } finally {
            scope.cancel()
            server.stop(0)
            System.setProperty("user.home", oldHome)
            if (priorData == null) System.clearProperty("abzmdbzb.dataDir") else System.setProperty("abzmdbzb.dataDir", priorData)
            tempHome.deleteRecursively()
        }
    }
}