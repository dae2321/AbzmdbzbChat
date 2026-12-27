package com.abzmdbzb.chat

import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.Conversation
import com.abzmdbzb.chat.model.Role
import com.abzmdbzb.chat.model.ToolCallItem
import com.abzmdbzb.chat.ui.ConversationDraft
import com.abzmdbzb.chat.ui.GitLines
import com.abzmdbzb.chat.ui.ProjectFiles
import com.abzmdbzb.chat.ui.reviewComment
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProjectFilesTest {
    private fun project(block: (File, ProjectFiles) -> Unit) {
        val temp = Files.createTempDirectory("yunruan-project-").toFile()
        try {
            val dir = temp.resolve("repo").apply { mkdir() }
            dir.resolve("src").mkdir()
            dir.resolve("src/主 File.kt").writeText("first\r\nSecond Needle\r\nthird\r\n")
            dir.resolve("README.md").writeText("start")
            dir.resolve(".env").writeText("NEEDLE")
            dir.resolve(".git").mkdir()
            dir.resolve(".git/data").writeText("needle")
            dir.resolve("asset.bin").writeBytes(byteArrayOf(0, 1, 3))
            temp.resolve("outside").writeText("outside")
            block(dir, ProjectFiles(dir.absolutePath))
        } finally {
            temp.deleteRecursively()
        }
    }

    @Test
    fun browseAndSearchUseOnlyTheCurrentProject() = project { dir, files ->
        val children = files.children("").entries
        assertTrue(children.first().directory)
        assertEquals("src", children.first().path)
        assertFalse(children.any { it.path == ".git" || it.path == ".env" })
        assertEquals("src/主 File.kt", files.children("src").entries.single().path)
        assertEquals("src/主 File.kt", files.search("主 file", false).entries.single().path)
        val hit = files.search("nEedLe", true).entries.single()
        assertEquals("src/主 File.kt", hit.path)
        assertEquals(2, hit.line)
        assertTrue(hit.snippet.contains("Second"))
        assertFails { files.read("../outside") }
        assertFails { files.read(dir.resolve("README.md").absolutePath) }
        assertFails { files.children("..") }
        assertFails { files.read(".env") }
        assertFails { files.read(".git/data") }
        assertFails { files.read("asset.bin") }
        assertFails { ProjectFiles("").children("") }
    }

    @Test
    fun aRangeIsBoundedAndAppendsToTheRightDraft() = project { dir, files ->
        val text = files.read("src/主 File.kt")
        assertEquals("Second Needle", text.lines[1])
        val part = text.reference(2, 3)
        assertTrue(part.contains("src/主 File.kt") && part.contains("L2-L3") && part.contains("Second Needle\nthird"))
        assertFalse(part.contains("first"))
        assertFails { text.reference(0, 1) }
        assertFails { text.reference(3, 1) }
        assertFails { text.reference(1, 10) }
        val draft = ConversationDraft()
        draft.insertText("说明")
        draft.appendReference(part)
        assertTrue(draft.value.text.startsWith("说明\n"))
        assertEquals(draft.value.text.length, draft.value.selection.start)
        dir.resolve("huge.txt").writeText("x".repeat(2_000_000))
        assertFails { files.read("huge.txt") }
        dir.resolve("bad.txt").writeBytes(byteArrayOf(-1, -2, 17))
        assertFails { files.read("bad.txt") }
    }

    @Test
    fun aReviewNoteDistinguishesDeletedLinesFromAddedLines() {
        val diff = GitLines("@@ -7,1 +12,1 @@\n-old line\n+new line\n")
        val old = reviewComment("src/a.kt", diff.lines[1], false, "为什么删除？")
        val new = reviewComment("src/a.kt", diff.lines[2], true, "补一个测试")
        assertTrue(old.contains("src/a.kt") && old.contains("旧行 7") && old.contains("old line") && old.contains("为什么删除？"))
        assertTrue(new.contains("已暂存") && new.contains("新行 12") && new.contains("补一个测试"))
        assertFails { reviewComment("src/a.kt", diff.lines[0], false, "不应生效") }
        assertFails { reviewComment("src/a.kt", diff.lines[1], true, "  ") }
    }

    @Test
    fun forkCopiesOnlyCompletedHistoryAndNeverCopiesApprovals() {
        val q = ChatMessage(role = Role.USER, content = "问题", runId = "r")
        val call = ChatMessage(role = Role.ASSISTANT, toolCalls = listOf(ToolCallItem("call", "read", "{}")))
        val answer = ChatMessage(role = Role.ASSISTANT, content = "答案", requestId = "x")
        val original = Conversation(title = "任务", workspaceId = "w", agentId = "agent", model = "model",
            messages = listOf(q, call, ChatMessage(role = Role.TOOL, toolCallId = "call", content = "done"), answer, q.copy(id = "next")),
            approvedTools = listOf("write_file"))
        val fork = requireNotNull(original.branchAt(answer.id))
        assertNotEquals(original.id, fork.id)
        assertEquals("w", fork.workspaceId)
        assertEquals("agent", fork.agentId)
        assertEquals("model", fork.model)
        assertEquals(4, fork.messages.size)
        assertEquals(5, original.messages.size)
        assertTrue(fork.approvedTools.isEmpty() && fork.runs.isEmpty() && fork.plan.isEmpty())
        assertTrue(fork.messages.none { it.runId.isNotBlank() || it.requestId.isNotBlank() })
        assertTrue(fork.messages.none { m -> original.messages.any { it.id == m.id } })
        assertEquals(fork.messages[1].toolCalls.single().id, fork.messages[2].toolCallId)
        assertNull(original.branchAt(call.id))
        assertNull(original.branchAt("absent"))
        assertEquals(1, original.branchAt(q.id)?.messages?.size)
    }

    @Test
    fun diagnosesWithoutLosingTheRecoveryBoundary() {
        assertEquals("候选模型响应超时，部分上游额度不足",
            com.abzmdbzb.chat.ui.replyProblem("首段超过 30 秒，HTTP 403 Insufficient user quota", false))
        assertEquals("回复中断，已保留收到的内容", com.abzmdbzb.chat.ui.replyProblem("stream was reset: INTERNAL_ERROR", true))
        assertEquals("已停止", com.abzmdbzb.chat.ui.replyProblem("已停止生成", false))
    }
}
