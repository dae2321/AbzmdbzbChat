package com.abzmdbzb.chat

import com.abzmdbzb.chat.core.model.AgentConfig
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
            val controller = AppController(scope)

            // 默认智能体与新建会话绑定
            assertEquals(listOf("general", "coder", "researcher"), controller.agents().map { it.id })
            assertEquals("general", controller.activeAgent().id)
            controller.newConversation()
            val conv = controller.activeConversation()
            assertEquals("general", conv.agentId)

            // 重命名对话
            controller.renameConversation(conv.id, "排查登录问题")
            assertEquals("排查登录问题", controller.activeConversation().title)

            // 切换智能体并绑定到当前会话
            controller.selectAgentForActiveConversation("coder")
            assertEquals("coder", controller.activeAgent().id)
            assertEquals("coder", controller.activeConversation().agentId)

            // 归档当前会话后自动切到未归档会话，归档列表可见；取消归档恢复
            controller.archiveConversation(conv.id, archived = true)
            assertTrue(controller.archivedConversations().any { it.id == conv.id })
            assertFalse(controller.activeConversation().id == conv.id)
            assertTrue(controller.conversationsInWorkspace(controller.activeWorkspaceId()).none { it.archived })
            controller.selectConversation(conv.id)
            controller.archiveConversation(conv.id, archived = false)
            assertTrue(controller.archivedConversations().none { it.id == conv.id })
            assertTrue(controller.conversationsInWorkspace(controller.activeWorkspaceId()).any { it.id == conv.id })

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
}
