package com.abzmdbzb.chat

import com.abzmdbzb.chat.core.terminal.PersistentTerminalSession
import com.abzmdbzb.chat.core.tools.FileDiff
import com.abzmdbzb.chat.core.tools.previewFileChange
import com.abzmdbzb.chat.core.tools.restoreFileChange
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AgentExecutionTest {
    @Test
    fun fileDiffComputesStatsAndHunk() {
        val before = "line1\nline2\nline3\nline4\n"
        val after = "line1\nline2 changed\nline3\nline4\nline5\n"
        val change = FileDiff.create("demo.txt", "C:/demo.txt", before, after)
        assertEquals(2, change.added)
        assertEquals(1, change.removed)
        assertTrue(change.diff.contains("@@"))
        assertTrue(change.diff.contains("-line2"))
        assertTrue(change.diff.contains("+line2 changed"))
        assertTrue(change.diff.contains("+line5"))
        assertFalse(change.diff.contains("-line1"))
        // 无变化
        val same = FileDiff.create("demo.txt", "C:/demo.txt", "a\nb", "a\nb")
        assertEquals(0, same.added)
        assertEquals(0, same.removed)
        assertTrue(same.diff.contains("内容无变化"))
    }

    @Test
    fun previewAndRollbackRestoreFileContent() {
        val dir = Files.createTempDirectory("abz-rollback").toFile()
        try {
            val file = File(dir, "note.txt").apply { writeText("alpha\nbeta\n", Charsets.UTF_8) }
            val writeArgs = Json.parseToJsonElement("""{"path":"note.txt","content":"alpha\nbeta changed\n"}""").jsonObject
            val preview = previewFileChange("write_file", writeArgs, dir.absolutePath)
            assertNotNull(preview)
            assertEquals("note.txt", preview.path)
            assertEquals(1, preview.added)
            assertEquals(1, preview.removed)

            // 模拟工具执行
            file.writeText("alpha\nbeta changed\n", Charsets.UTF_8)
            val actual = FileDiff.create("note.txt", file.absolutePath, "alpha\nbeta\n", "alpha\nbeta changed\n")
            assertTrue(restoreFileChange(actual, dir.absolutePath).isSuccess)
            assertEquals("alpha\nbeta\n", file.readText(Charsets.UTF_8))

            // 文件被外部再次修改后拒绝覆盖
            file.writeText("alpha\nbeta changed\n", Charsets.UTF_8)
            file.writeText("外部修改\n", Charsets.UTF_8)
            val result = restoreFileChange(actual, dir.absolutePath)
            assertTrue(result.isFailure)
            assertTrue(result.exceptionOrNull()!!.message!!.contains("又被修改"))
            assertEquals("外部修改\n", file.readText(Charsets.UTF_8))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun persistentTerminalDistinguishesShellExitFromTimeoutAndRestarts() {
        val session = PersistentTerminalSession()
        try {
            val exit = session.run("exit 7", ".", 4)
            assertFalse(exit.contains("超时"), exit)
            assertTrue(exit.contains("退出码: 7"), exit)
            val next = session.run("echo restarted", ".", 4)
            assertTrue(next.contains("restarted"), next)
        } finally {
            session.stop()
        }
    }

    @Test
    fun persistentTerminalPreservesCompletionAndTailAfterLargeOutput() {
        val session = PersistentTerminalSession()
        try {
            val command = if (System.getProperty("os.name").lowercase().contains("win"))
                "for /L %i in (1,1,6000) do @echo ${"a".repeat(100)}%i"
            else "for i in {1..6000}; do echo ${"a".repeat(100)}\$i; done"
            val result = session.run(command, ".", 8)
            assertTrue(result.contains("退出码: 0"), result.take(150))
            assertTrue(result.contains("a6000"), result.takeLast(150))
            assertTrue(result.contains("已截断"))
        } finally {
            session.stop()
        }
    }

    @Test
    fun persistentTerminalKeepsSessionStateBetweenCommands() {
        val dir = Files.createTempDirectory("abz-pterm").toFile()
        val session = PersistentTerminalSession()
        try {
            val isWindows = System.getProperty("os.name").lowercase().contains("win")
            if (isWindows) {
                session.run("set ABZ_TEST_VAR=42", dir.absolutePath, 10)
                val out = session.run("echo %ABZ_TEST_VAR%", dir.absolutePath, 10)
                assertTrue(out.contains("退出码: 0"), out)
                assertTrue(out.contains("42"), out)
            } else {
                session.run("export ABZ_TEST_VAR=42", dir.absolutePath, 10)
                val out = session.run("echo \$ABZ_TEST_VAR", dir.absolutePath, 10)
                assertTrue(out.contains("退出码: 0"), out)
                assertTrue(out.contains("42"), out)
            }
        } finally {
            session.stop()
            dir.deleteRecursively()
        }
    }
}