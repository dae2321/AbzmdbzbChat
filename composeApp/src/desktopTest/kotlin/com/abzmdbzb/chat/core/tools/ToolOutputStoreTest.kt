package com.abzmdbzb.chat.core.tools

import com.abzmdbzb.chat.core.store.readTextFile
import com.abzmdbzb.chat.core.store.writeTextFile
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ToolOutputStoreTest {
    private val tempDir = File(System.getProperty("java.io.tmpdir"), "abz-tool-out-test-${System.nanoTime()}")
    private val priorDataDir = System.getProperty("abzmdbzb.dataDir")

    init {
        tempDir.mkdirs()
        System.setProperty("abzmdbzb.dataDir", File(tempDir, "data").absolutePath)
    }

    @AfterTest
    fun cleanup() {
        if (priorDataDir != null) System.setProperty("abzmdbzb.dataDir", priorDataDir)
        else System.clearProperty("abzmdbzb.dataDir")
        tempDir.deleteRecursively()
    }

    @Test
    fun shortOutputIsNotTruncatedOrPersisted() {
        val text = "短输出：一切正常，0 errors"
        val out = truncateToolOutputWithStore(text)
        assertEquals(text, out)
        assertFalse(File(toolOutputDirectory()).exists(), "未超阈值不应创建落盘目录")
    }

    @Test
    fun overCharLimitKeepsHeadAndTailAndPersistsFullOutputToDisk() {
        val text = buildString {
            append("HEAD_MARKER_开始\n")
            append("X".repeat(40_000))
            append("\nMIDDLE_SECRET_SNIPPET_关键栈帧\n")
            append("Y".repeat(40_000))
            append("\nTAIL_MARKER_异常退出码 1")
        }
        val out = truncateToolOutputWithStore(text)
        assertTrue(out.length <= AGENT_TOOL_OUTPUT_MAX_CHARS, "截断后长度应不超过 50,000，实际 ${out.length}")
        assertTrue(out.startsWith("HEAD_MARKER_开始"), "开头应保留")
        assertTrue(out.contains("TAIL_MARKER_异常退出码 1"), "结尾失败原因必须保留")
        assertFalse(out.contains("MIDDLE_SECRET_SNIPPET_关键栈帧"), "中间段应被省略")
        assertTrue(out.contains("read_file") && out.contains("start_line") && out.contains("max_lines"), "提示应告诉模型如何用 read_file 分段读")

        val savedPath = Regex("""完整输出已保存到 ([^ ，]+)""").find(out)?.groupValues?.get(1)
        assertNotNull(savedPath, "应从提示中解析出落盘文件路径")
        assertTrue(savedPath.startsWith(toolOutputDirectory()), "落盘文件应在应用数据目录 tool-output 下")
        assertEquals(text, readTextFile(savedPath), "落盘文件必须保存未经截断的完整原文")
    }

    @Test
    fun overLineLimitAlsoTriggersPersistenceEvenWhenUnderCharLimit() {
        val lines = (1..3_500).map { i -> "第${i}行_${"a".repeat(6)}" }
        val text = lines.joinToString("\n")
        assertTrue(text.length < AGENT_TOOL_OUTPUT_MAX_CHARS, "构造样例字符数应小于字符上限")
        val out = truncateToolOutputWithStore(text, maxChars = AGENT_TOOL_OUTPUT_MAX_CHARS, maxLines = AGENT_TOOL_OUTPUT_MAX_LINES)
        assertTrue(out.length < text.length, "超过 2000 行也应触发截断")
        assertTrue(out.startsWith("第1行_"), "行截断保留开头")
        assertTrue(out.contains("第3500行_"), "行截断保留结尾行")
        val savedPath = Regex("""完整输出已保存到 ([^ ，\]\n]+)""").find(out)?.groupValues?.get(1)
        assertNotNull(savedPath)
        val saved = readTextFile(savedPath)
        assertEquals(3_500, saved?.lines()?.size, "落盘原文应完整保留 3500 行")
    }

    @Test
    fun expiredFilesOlderThanSevenDaysAreCleanedOnSave() {
        val dir = toolOutputDirectory()
        val now = System.currentTimeMillis()
        val eightDaysAgo = now - 8L * 24 * 60 * 60 * 1000
        val oneDayAgo = now - 1L * 24 * 60 * 60 * 1000
        val oldPath = "$dir/tool_${eightDaysAgo}_aaaa.txt"
        val recentPath = "$dir/tool_${oneDayAgo}_bbbb.txt"
        writeTextFile(oldPath, "old")
        writeTextFile(recentPath, "recent")

        val newPath = saveFullToolOutput("brand new", nowMs = now)
        assertNotNull(newPath)
        assertFalse(File(oldPath).exists(), "超过 7 天的旧输出文件应被清理")
        assertTrue(File(recentPath).exists(), "7 天内的近期文件必须保留")
        assertTrue(File(newPath).exists())
    }
}
