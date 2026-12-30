package com.abzmdbzb.chat

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AppControllerWorkspaceTest {
    @Test
    fun workspaceLifecycleKeepsConversationsAndAgentDirInSync() = runBlocking {
        val oldHome = System.getProperty("user.home")
        val tempHome = Files.createTempDirectory("abz-ws-home").toFile()
        val priorData = System.setProperty("abzmdbzb.dataDir", java.io.File(tempHome, ".abzmdbzb-chat").absolutePath)
        System.setProperty("user.home", tempHome.absolutePath)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            com.abzmdbzb.chat.core.store.ConfigStore().save(localTestConfig())
            val seeded = com.abzmdbzb.chat.model.Conversation(
                id = "conv_ws_seed_a", title = "已有会话A", workspaceId = "default", agentId = "general",
            )
            val remain = com.abzmdbzb.chat.model.Conversation(
                id = "conv_ws_seed_b", title = "已有会话B", workspaceId = "default", agentId = "general",
            )
            com.abzmdbzb.chat.core.store.ConversationStore().save(
                com.abzmdbzb.chat.model.ConversationStoreData(conversations = listOf(seeded, remain), activeId = seeded.id),
            )
            val controller = AppController(scope)

            // 初始：仅默认工作区，已有会话归于默认工作区，Agent 目录为默认目录
            assertEquals(1, controller.workspaces().size)
            assertEquals("default", controller.workspaces().single().id)
            assertEquals("default", controller.activeWorkspaceId())
            val defaultConv = controller.activeConversation()
            assertEquals(seeded.id, defaultConv.id)
            assertEquals("default", controller.workspaceFor(defaultConv).id)
            assertTrue(controller.conversationsInWorkspace("default").any { it.id == defaultConv.id })
            val defaultDir = controller.effectiveWorkspaceDir()

            // 创建并选择新工作区：目录同步，打开该工作区的未发送新对话草稿（不立刻写入会话列表）
            val projectDir = File(tempHome, "DemoProject").apply { mkdirs() }
            val ws = controller.createWorkspace(projectDir.absolutePath)!!
            assertEquals("DemoProject", ws.name)
            assertEquals(ws.id, controller.activeWorkspaceId())
            assertEquals(projectDir.absolutePath, controller.config.settings.workspaceDir)
            assertEquals(projectDir.absolutePath, controller.effectiveWorkspaceDir())
            val convInWs = controller.activeConversation()
            assertEquals(ws.id, convInWs.workspaceId)
            assertTrue(controller.conversationsInWorkspace(ws.id).isEmpty(), "未发送草稿不进入会话列表")
            assertTrue(controller.conversationsInWorkspace("default").any { it.id == defaultConv.id })

            // 当前工作区下再次点新对话继续编辑同一份草稿，不新增会话
            controller.newConversation()
            assertEquals(convInWs.id, controller.activeConversation().id)
            assertEquals(ws.id, controller.activeConversation().workspaceId)
            assertTrue(controller.conversationsInWorkspace(ws.id).isEmpty())

            // 切换到默认工作区：切回该工作区最近会话并恢复工作目录
            controller.selectWorkspace("default")
            assertEquals("default", controller.activeWorkspaceId())
            assertEquals(defaultDir, controller.effectiveWorkspaceDir())
            assertEquals(defaultConv.id, controller.activeConversation().id)

            // 切回自定义工作区（没有已发送会话）：回到该工作区的新对话草稿并恢复其目录
            controller.selectWorkspace(ws.id)
            assertEquals(ws.id, controller.activeWorkspaceId())
            assertEquals(projectDir.absolutePath, controller.effectiveWorkspaceDir())
            assertEquals(ws.id, controller.activeConversation().workspaceId)

            // 重复选择同一目录不新增工作区
            val count = controller.workspaces().size
            val same = controller.createWorkspace(projectDir.absolutePath + File.separator)!!
            assertEquals(ws.id, same.id)
            assertEquals(count, controller.workspaces().size)

            // 后台手动修改工作区目录时同步工作区记录和 Agent 目录
            val newDir = File(tempHome, "DemoProject2").apply { mkdirs() }
            controller.updateActiveWorkspacePath(newDir.absolutePath)
            assertEquals(newDir.absolutePath, controller.workspaces().first { it.id == ws.id }.path)
            assertEquals(newDir.absolutePath, controller.effectiveWorkspaceDir())

            // 删除当前工作区已发送会话后，活动会话与当前工作区同步到剩余的默认工作区会话
            assertTrue(controller.moveConversationToWorkspace(defaultConv.id, ws.id))
            assertTrue(controller.conversationsInWorkspace(ws.id).any { it.id == defaultConv.id })
            controller.selectConversation(defaultConv.id)
            controller.deleteConversation(defaultConv.id)
            assertTrue(controller.conversationsInWorkspace(ws.id).isEmpty())
            assertEquals("default", controller.activeWorkspaceId())
            assertEquals(remain.id, controller.activeConversation().id)
            assertEquals(defaultDir, controller.effectiveWorkspaceDir())

            // 重命名工作区
            assertTrue(controller.renameWorkspace(ws.id, "演示工作区"))
            assertEquals("演示工作区", controller.workspaces().first { it.id == ws.id }.name)
            assertTrue(!controller.renameWorkspace(ws.id, "   "))

            // 移动会话到另一个工作区
            assertTrue(controller.moveConversationToWorkspace(remain.id, ws.id))
            assertTrue(controller.conversationsInWorkspace(ws.id).any { it.id == remain.id })
            assertTrue(!controller.moveConversationToWorkspace(remain.id, ws.id))

            // 删除工作区：其中会话回到默认工作区、活动工作区回默认，默认工作区不可删
            controller.selectWorkspace(ws.id)
            assertTrue(controller.deleteWorkspace(ws.id))
            assertTrue(controller.workspaces().none { it.id == ws.id })
            assertTrue(controller.conversationsInWorkspace("default").any { it.id == remain.id })
            assertEquals("default", controller.activeWorkspaceId())
            assertEquals(defaultDir, controller.effectiveWorkspaceDir())
            assertTrue(!controller.deleteWorkspace("default"))
        } finally {
            scope.cancel()
            if (priorData == null) System.clearProperty("abzmdbzb.dataDir") else System.setProperty("abzmdbzb.dataDir", priorData)
            System.setProperty("user.home", oldHome)
            tempHome.deleteRecursively()
        }
    }
}