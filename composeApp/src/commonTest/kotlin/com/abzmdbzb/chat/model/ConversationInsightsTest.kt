package com.abzmdbzb.chat.model

import com.abzmdbzb.chat.core.model.newId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConversationInsightsTest {
    @Test
    fun unrelatedPassingChecksCannotHideFailuresOrPendingFileChanges() {
        fun check(command: String, code: Int) = ChatMessage(
            role = Role.TOOL, toolName = "run_command", toolArgs = """{"command":"$command"}""",
            toolOk = code == 0, toolReceipt = ToolReceipt(if (code == 0) ToolStatus.SUCCESS else ToolStatus.FAILED, code),
        )
        val failed = check("npm test", 7)
        val build = check("npm run build", 0)
        val fixed = check("npm test", 0)
        val write = ChatMessage(role = Role.TOOL, toolName = "write_file", fileChanges = listOf(FileChange("a.txt")),
            toolReceipt = ToolReceipt(ToolStatus.SUCCESS))
        fun stage(vararg messages: ChatMessage) = Conversation(messages = messages.toList()).finishStage()
        assertEquals(TaskStage.CHECK_FAILED, stage(failed, build))
        assertEquals(TaskStage.CHECK_PASSED, stage(failed, build, fixed))
        assertEquals(TaskStage.UNVERIFIED, stage(fixed, write))
        assertEquals(TaskStage.UNVERIFIED, stage(write, check("npm test --help", 0)))
        assertEquals(TaskStage.UNVERIFIED, stage(write, check("gradlew build --dry-run", 0)))
        assertEquals(TaskStage.UNVERIFIED, stage(write, check("pytest --collect-only", 0)))
    }


    private fun assistant(
        content: String,
        completion: Int = 0,
        total: Int = 0,
        durationMs: Long = 0L,
        id: String = newId("a"),
        media: List<ChatMedia> = emptyList(),
        mediaMode: String = "",
    ) = ChatMessage(
        id = id,
        role = Role.ASSISTANT,
        content = content,
        usage = if (completion > 0 || total > 0) UsageInfo(completionTokens = completion, totalTokens = total) else null,
        generationDurationMs = durationMs,
        media = media,
        mediaMode = mediaMode,
    )

    @Test
    fun generationSpeedUsesRecordedDurationAndCompletionTokens() {
        val msg = assistant("hello", completion = 100, total = 160, durationMs = 2_000L)
        val speed = generationSpeedTokensPerSecond(msg)
        assertNotNull(speed)
        assertEquals(50.0, speed, 0.001)
        assertEquals("50", formatTokensPerSecond(50.0))
        assertEquals("42.3", formatTokensPerSecond(42.34))
        assertEquals("620ms", formatDurationMs(620L))
        assertEquals("6.2s", formatDurationMs(6_200L))
        assertEquals("1m 02s", formatDurationMs(62_000L))
    }

    @Test
    fun speedIsUnavailableWithoutUsageOrDuration() {
        assertNull(generationSpeedTokensPerSecond(assistant("hello")))
        assertNull(generationSpeedTokensPerSecond(assistant("hello", completion = 10, durationMs = 0L)))
        val avg = conversationGenerationSpeed(
            Conversation(
                messages = listOf(
                    assistant("a", completion = 100, durationMs = 2_000L),
                    assistant("b", completion = 300, durationMs = 4_000L),
                    assistant("old"),
                ),
            )
        )
        assertEquals(2, avg.samples)
        assertEquals(400, avg.completionTokens)
        assertEquals(6_000L, avg.durationMs)
        assertNotNull(avg.averageTokensPerSecond)
        assertEquals(66.666, avg.averageTokensPerSecond!!, 0.01)
    }

    @Test
    fun summaryCollectsGoalProgressAndResult() {
        val conv = Conversation(
            title = "测试会话",
            plan = listOf(
                PlanStep(title = "一步", status = PlanStepStatus.COMPLETED),
                PlanStep(title = "二步", status = PlanStepStatus.IN_PROGRESS),
            ),
            messages = listOf(
                ChatMessage(role = Role.USER, content = "帮我整理这个目录"),
                ChatMessage(role = Role.ASSISTANT, toolCalls = listOf(ToolCallItem("c1", "list_files", "{}"))),
                ChatMessage(role = Role.TOOL, toolCallId = "c1", toolName = "list_files", content = "ok", toolOk = true),
                assistant("## 结论\n已经整理完成，见 `index.md`。"),
            ),
        )
        val summary = buildConversationSummary(conv, running = false)
        assertEquals("帮我整理这个目录", summary.goal)
        assertEquals("历史记录，未核实", summary.statusLabel)
        assertEquals(1, summary.userTurns)
        assertEquals(1, summary.assistantReplies)
        assertEquals(1, summary.toolCalls)
        assertEquals(0, summary.toolErrors)
        assertEquals(1, summary.planDone)
        assertEquals(2, summary.planTotal)
        assertTrue(summary.latestResult.contains("已经整理完成"))
        assertTrue(!summary.latestResult.contains("`"))
        assertNull(summary.lastError)

        val running = buildConversationSummary(conv, running = true)
        assertEquals("进行中", running.statusLabel)
    }

    @Test
    fun reviewCombinesSuccessiveEditsAndIgnoresRolledBackWrites() {
        fun edit(before: String?, after: String?, undone: Boolean = false) =
            ChatMessage(role = Role.TOOL, toolName = "write_file", fileChanges = listOf(
                com.abzmdbzb.chat.core.tools.FileDiff.create("a.txt", "/work/a.txt", before, after).copy(undone = undone)))
        val edits = listOf(edit(null, "start"), edit("start", "result"), edit("result", "local", undone = true))
        val file = collectConversationArtifacts(Conversation(messages = edits)).single()
        assertEquals("新建", file.status)
        assertEquals(1, file.added)
        assertEquals(0, file.removed)
        val reverted = collectConversationArtifacts(Conversation(messages = listOf(edit("a", "b"), edit("b", "a")))).single()
        assertEquals(0, reverted.added)
        assertEquals(0, reverted.removed)
    }

    @Test
    fun artifactsIncludeFilesMediaAndScreenshots() {
        val fileChange = FileChange(
            path = "notes/a.md",
            filePath = "C:\\work\\notes\\a.md",
            before = "old",
            after = "new",
            diff = "",
            added = 3,
            removed = 1,
        )
        val delete = FileChange(
            path = "tmp/b.txt",
            filePath = "C:\\work\\tmp\\b.txt",
            before = "x",
            after = null,
            diff = "",
            added = 0,
            removed = 2,
            undone = true,
        )
        val conv = Conversation(
            messages = listOf(
                ChatMessage(role = Role.TOOL, toolName = "write_file", content = "ok", fileChanges = listOf(fileChange)),
                ChatMessage(role = Role.TOOL, toolName = "delete_file", content = "ok", fileChanges = listOf(delete)),
                ChatMessage(
                    role = Role.TOOL, toolName = "browser_screenshot", toolOk = true,
                    content = "页面截图已保存：C:\\work\\shots\\home.png",
                ),
                assistant(
                    "",
                    media = listOf(ChatMedia(kind = "video", prompt = "海浪拍打礁石", model = "video-model", aspectRatio = "16:9", durationSec = 5)),
                    mediaMode = "video",
                ),
            ),
        )
        val artifacts = collectConversationArtifacts(conv)
        assertEquals(4, artifacts.size)
        val file = artifacts.first { it.kind == ArtifactKind.FILE && it.title == "a.md" }
        assertEquals("修改", file.status)
        assertEquals(3, file.added)
        assertEquals(1, file.removed)
        assertEquals("C:\\work\\notes\\a.md", file.path)
        val undone = artifacts.first { it.title == "b.txt" }
        assertEquals("已撤销", undone.status)
        val shot = artifacts.first { it.kind == ArtifactKind.SCREENSHOT }
        assertEquals("home.png", shot.title)
        assertEquals("C:\\work\\shots\\home.png", shot.path)
        val video = artifacts.first { it.kind == ArtifactKind.VIDEO }
        assertEquals("生成的视频", video.title)
        assertTrue(video.subtitle.contains("video-model"))
        assertTrue(video.subtitle.contains("海浪拍打礁石"))
        assertEquals("5s · 16:9", video.status)
    }

    @Test
    fun usedSkillsAreParsedFromLoadSkillToolResults() {
        val conv = Conversation(
            messages = listOf(
                ChatMessage(
                    role = Role.TOOL, toolName = "load_skill", toolOk = true,
                    toolArgs = "{\"name\":\"de-ai-ui\"}",
                    content = "技能：de-ai-ui\n描述：网页去 AI 感审查\n技能目录：C:\\skills\\de-ai-ui\n---\n正文",
                ),
                ChatMessage(
                    role = Role.TOOL, toolName = "load_skill", toolOk = true,
                    toolArgs = "{\"name\":\"de-ai-ui\"}",
                    content = "技能：de-ai-ui\n描述：网页去 AI 感审查\n技能目录：C:\\skills\\de-ai-ui",
                ),
                ChatMessage(
                    role = Role.TOOL, toolName = "load_skill", toolOk = false,
                    toolArgs = "{\"name\":\"missing\"}",
                    content = "找不到技能",
                ),
                ChatMessage(role = Role.TOOL, toolName = "read_file", toolOk = true, toolArgs = "{}", content = "x"),
            ),
        )
        val skills = collectUsedSkills(conv)
        assertEquals(1, skills.size)
        assertEquals("de-ai-ui", skills[0].name)
        assertEquals("网页去 AI 感审查", skills[0].description)
        assertEquals(2, skills[0].calls)
    }

    @Test
    fun turnStatsCountsOnlyLatestTurnAndTracksLiveElapsedWhileRunning() {
        val base = 1_000_000L
        val conv = Conversation(
            messages = listOf(
                ChatMessage(id = "u0", role = Role.USER, content = "old", createdAt = base - 500_000L),
                ChatMessage(id = "a0", role = Role.ASSISTANT, content = "old answer", createdAt = base - 490_000L, generationDurationMs = 9_000L),
                ChatMessage(id = "u1", role = Role.USER, content = "new", createdAt = base),
                ChatMessage(id = "a1", role = Role.ASSISTANT, content = "", createdAt = base + 100L, generationDurationMs = 1_100L),
                ChatMessage(id = "t1", role = Role.TOOL, toolName = "run_command", createdAt = base + 1_500L, toolDurationMs = 300L),
                ChatMessage(id = "a2", role = Role.ASSISTANT, content = "done", createdAt = base + 1_600L, generationDurationMs = 500L),
            ),
        )
        val done = conversationTurnStats(conv, running = false)
        assertEquals(2_100L, done.elapsedMs)
        assertEquals(1_600L, done.modelMs)
        assertEquals(300L, done.toolMs)
        val live = conversationTurnStats(conv, running = true, nowMs = base + 3_000L)
        assertEquals(3_000L, live.elapsedMs)
        assertEquals(TurnStats(), conversationTurnStats(Conversation(), running = false))
    }
}