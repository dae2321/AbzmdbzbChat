package com.abzmdbzb.chat

import com.abzmdbzb.chat.core.model.AgentAccessMode
import com.abzmdbzb.chat.core.model.DirectProviderConfig
import com.abzmdbzb.chat.core.model.directModelKey
import com.abzmdbzb.chat.core.store.ConfigStore
import com.abzmdbzb.chat.core.store.ConversationStore
import com.abzmdbzb.chat.model.ChatAttachment
import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.Conversation
import com.abzmdbzb.chat.model.ConversationStoreData
import com.abzmdbzb.chat.model.Role
import com.abzmdbzb.chat.model.TaskRun
import com.abzmdbzb.chat.model.TaskStage
import com.sun.net.httpserver.HttpServer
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UserMessageActionsTest {
    private fun withController(block: (AppController, Conversation, List<ChatMessage>, File) -> Unit) {
        val tempHome = Files.createTempDirectory("abz-user-msg-actions").toFile()
        val priorData = System.setProperty("abzmdbzb.dataDir", File(tempHome, ".abzmdbzb-chat").absolutePath)
        val priorHome = System.setProperty("user.home", tempHome.absolutePath)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            ConfigStore().save(localTestConfig())
            val u1 = ChatMessage(role = Role.USER, content = "第一问", runId = "r1")
            val a1 = ChatMessage(role = Role.ASSISTANT, content = "第一答", runId = "r1")
            val u2 = ChatMessage(role = Role.USER, content = "第二问", runId = "r2")
            val a2 = ChatMessage(role = Role.ASSISTANT, content = "第二答", runId = "r2")
            val u3 = ChatMessage(role = Role.USER, content = "第三问", runId = "r3")
            val a3 = ChatMessage(role = Role.ASSISTANT, content = "第三答", runId = "r3")
            val conv = Conversation(
                id = "conv-actions",
                messages = listOf(u1, a1, u2, a2, u3, a3),
                runs = listOf("r1", "r2", "r3").map { runId ->
                    val goal = listOf(u1, u2, u3).first { it.runId == runId }
                    TaskRun(runId, goal.id, "default", tempHome.absolutePath, "ASK", "test-model", "", stage = TaskStage.ANSWERED)
                },
            )
            ConversationStore().save(ConversationStoreData(listOf(conv), conv.id, version = 2)).getOrThrow()
            val controller = AppController(scope, workspaceMode = false)
            try {
                block(controller, conv, listOf(u1, a1, u2, a2, u3, a3), tempHome)
            } finally {
                controller.shutdown()
            }
        } finally {
            scope.cancel()
            if (priorData == null) System.clearProperty("abzmdbzb.dataDir") else System.setProperty("abzmdbzb.dataDir", priorData)
            if (priorHome == null) System.clearProperty("user.home") else System.setProperty("user.home", priorHome)
            tempHome.deleteRecursively()
        }
    }

    @Test
    fun rewindRemovesTargetMessageAndAllLaterMessages() = withController { controller, conv, msgs, _ ->
        val (u1, a1, u2) = listOf(msgs[0], msgs[1], msgs[2])
        assertTrue(controller.rewindUserMessage(conv.id, u2.id))
        val updated = controller.store.conversations.single { it.id == conv.id }
        assertEquals(listOf(u1.id, a1.id), updated.messages.map { it.id })
        assertEquals(listOf("r1"), updated.runs.map { it.id })
        assertTrue(controller.notice.orEmpty().contains("第二问"))
    }

    @Test
    fun deleteRemovesOnlyTargetTurnAndKeepsOtherTurns() = withController { controller, conv, msgs, _ ->
        val (u1, a1, u3, a3) = listOf(msgs[0], msgs[1], msgs[4], msgs[5])
        assertTrue(controller.deleteUserMessage(conv.id, msgs[2].id))
        val updated = controller.store.conversations.single { it.id == conv.id }
        assertEquals(listOf(u1.id, a1.id, u3.id, a3.id), updated.messages.map { it.id })
        assertEquals(listOf("r1", "r3"), updated.runs.map { it.id })
    }

    @Test
    fun editEmptyOrRejectedSendRestoresHistory() = withController { controller, conv, msgs, _ ->
        val before = controller.store
        assertEquals(SendResult.REJECTED, controller.editUserMessage(conv.id, msgs[2].id, "   "))
        assertEquals(before.conversations.single { it.id == conv.id }.messages.map { it.id },
            controller.store.conversations.single { it.id == conv.id }.messages.map { it.id })

        // 未连接网关且无可用模型时 startMessage 会拒绝，编辑失败不应破坏原对话
        assertEquals(SendResult.REJECTED, controller.editUserMessage(conv.id, msgs[2].id, "改后的提问"))
        assertEquals(before.conversations.single { it.id == conv.id }.messages.map { it.id },
            controller.store.conversations.single { it.id == conv.id }.messages.map { it.id })
        assertEquals(before.conversations.single { it.id == conv.id }.runs.map { it.id },
            controller.store.conversations.single { it.id == conv.id }.runs.map { it.id })
    }

    @Test
    fun editPreservesOriginalAttachmentsAndContext() = runBlocking {
        val tempHome = Files.createTempDirectory("abz-edit-attach").toFile()
        val priorData = System.setProperty("abzmdbzb.dataDir", File(tempHome, ".abzmdbzb-chat").absolutePath)
        val priorHome = System.setProperty("user.home", tempHome.absolutePath)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        server.createContext("/") { ex ->
            ex.use {
                it.requestBody.bufferedReader().readText()
                val body = "data: {\"choices\":[{\"delta\":{\"content\":\"收到\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n".toByteArray()
                it.responseHeaders.set("Content-Type", "text/event-stream")
                it.sendResponseHeaders(200, body.size.toLong())
                it.responseBody.use { stream -> stream.write(body) }
            }
        }
        try {
            server.start()
            val png = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg=="
            val cfg = localTestConfig()
            ConfigStore().save(cfg.copy(
                defaultModel = directModelKey("test", "fixed"),
                directProviders = listOf(DirectProviderConfig(
                    id = "test", baseUrl = "http://127.0.0.1:${server.address.port}/v1", apiKey = "local", models = listOf("fixed"),
                )),
                settings = cfg.settings.copy(agentAccessMode = AgentAccessMode.ASK, agentEnabled = false),
            ))
            val u1 = ChatMessage(
                role = Role.USER, content = "原始问题", runId = "r1",
                attachments = listOf(ChatAttachment(name = "screen.png", kind = "image", imageBase64 = png, mime = "image/png")),
                attachmentContext = "图片提取出的文字上下文",
            )
            val a1 = ChatMessage(role = Role.ASSISTANT, content = "原始回答", runId = "r1")
            val conv = Conversation(id = "conv-edit-att", messages = listOf(u1, a1))
            ConversationStore().save(ConversationStoreData(listOf(conv), conv.id, version = 2)).getOrThrow()
            val controller = AppController(scope, workspaceMode = false)
            try {
                assertEquals(SendResult.ACCEPTED, controller.editUserMessage(conv.id, u1.id, "改写后的提问"))
                withTimeout(15_000) {
                    while (controller.generatingConversationId != null || controller.activeConversation().messages.lastOrNull()?.content?.contains("收到") != true) {
                        delay(50)
                    }
                }
                val msgs = controller.activeConversation().messages
                val newUser = msgs.firstOrNull { it.role == Role.USER && it.content == "改写后的提问" }
                assertTrue(newUser != null, "应生成改写后的用户提问：${msgs.map { it.content }}")
                assertEquals(1, newUser?.attachments?.size)
                assertEquals("screen.png", newUser?.attachments?.firstOrNull()?.name)
                assertEquals("图片提取出的文字上下文", newUser?.attachmentContext)
                assertTrue(msgs.none { it.content == "原始回答" }, "原回答之后的旧记录应被移除")
            } finally {
                controller.shutdown()
            }
        } finally {
            scope.cancel()
            server.stop(0)
            if (priorData == null) System.clearProperty("abzmdbzb.dataDir") else System.setProperty("abzmdbzb.dataDir", priorData)
            if (priorHome == null) System.clearProperty("user.home") else System.setProperty("user.home", priorHome)
            tempHome.deleteRecursively()
        }
    }

    @Test
    fun destructiveActionsAreBlockedWhileGenerating() = runBlocking {
        val tempHome = Files.createTempDirectory("abz-user-msg-generating").toFile()
        val priorData = System.setProperty("abzmdbzb.dataDir", File(tempHome, ".abzmdbzb-chat").absolutePath)
        val priorHome = System.setProperty("user.home", tempHome.absolutePath)
        val release = CountDownLatch(1)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        server.createContext("/") { ex ->
            ex.use {
                it.requestBody.bufferedReader().readText()
                release.await(10, TimeUnit.SECONDS)
                val body = "data: {\"choices\":[{\"delta\":{\"content\":\"收到\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n".toByteArray()
                it.responseHeaders.set("Content-Type", "text/event-stream")
                it.sendResponseHeaders(200, body.size.toLong())
                it.responseBody.use { stream -> stream.write(body) }
            }
        }
        try {
            server.start()
            val cfg = localTestConfig()
            ConfigStore().save(cfg.copy(
                defaultModel = directModelKey("test", "fixed"),
                directProviders = listOf(DirectProviderConfig(
                    id = "test", baseUrl = "http://127.0.0.1:${server.address.port}/v1", apiKey = "local", models = listOf("fixed"),
                )),
                settings = cfg.settings.copy(agentAccessMode = AgentAccessMode.ASK),
            ))
            val u1 = ChatMessage(role = Role.USER, content = "第一问", runId = "r1")
            val a1 = ChatMessage(role = Role.ASSISTANT, content = "第一答", runId = "r1")
            val u2 = ChatMessage(role = Role.USER, content = "第二问", runId = "r2")
            val a2 = ChatMessage(role = Role.ASSISTANT, content = "第二答", runId = "r2")
            val conv = Conversation(
                id = "conv-actions",
                messages = listOf(u1, a1, u2, a2),
                runs = listOf("r1", "r2").map { runId ->
                    val goal = listOf(u1, u2).first { it.runId == runId }
                    TaskRun(runId, goal.id, "default", tempHome.absolutePath, "ASK", "test-model", "", stage = TaskStage.ANSWERED)
                },
            )
            ConversationStore().save(ConversationStoreData(listOf(conv), conv.id, version = 2)).getOrThrow()
            val controller = AppController(scope, workspaceMode = false)
            try {
                assertEquals(SendResult.ACCEPTED, controller.sendMessage("生成中提问"))
                withTimeout(10_000) {
                    while (controller.generatingConversationId != conv.id) delay(20)
                }
                val before = controller.activeConversation().messages.map { it.id }
                assertFalse(controller.rewindUserMessage(conv.id, u2.id))
                assertFalse(controller.deleteUserMessage(conv.id, u2.id))
                assertEquals(SendResult.REJECTED, controller.editUserMessage(conv.id, u2.id, "改写"))
                assertEquals(before, controller.activeConversation().messages.map { it.id })
            } finally {
                controller.stopGeneration()
                release.countDown()
                controller.shutdown()
            }
        } finally {
            release.countDown()
            scope.cancel()
            server.stop(0)
            if (priorData == null) System.clearProperty("abzmdbzb.dataDir") else System.setProperty("abzmdbzb.dataDir", priorData)
            if (priorHome == null) System.clearProperty("user.home") else System.setProperty("user.home", priorHome)
            tempHome.deleteRecursively()
        }
    }
}
