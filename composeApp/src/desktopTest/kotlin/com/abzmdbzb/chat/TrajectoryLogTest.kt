package com.abzmdbzb.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import com.abzmdbzb.chat.core.store.TrajectoryDraft
import com.abzmdbzb.chat.core.store.TrajectoryKind
import com.abzmdbzb.chat.core.store.TrajectoryStore
import com.abzmdbzb.chat.core.store.readTextFile
import com.abzmdbzb.chat.ui.TrajectoryDialog
import com.abzmdbzb.chat.ui.theme.AppTheme
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class TrajectoryLogTest {
    @Test
    fun appendOnlyJsonlAssignsSeqSupportsReplaySearchAndSurvivesReopen() {
        val dir = Files.createTempDirectory("abz-trajectory").toFile().absolutePath
        val store = TrajectoryStore(dir)
        val id = "conv-1"
        assertNotNull(store.append(id, TrajectoryDraft(TrajectoryKind.SYSTEM_PROMPT, "harness", "你是一个编码助手")))
        assertNotNull(store.append(id, TrajectoryDraft(TrajectoryKind.USER, "user", "请检查缓存")))
        assertNotNull(store.append(id, TrajectoryDraft(TrajectoryKind.REASONING, "m", "先看缓存命中率")))
        assertNotNull(store.append(id, TrajectoryDraft(TrajectoryKind.TOOL_CALL, "run_command", "{\"command\":\"echo ZSTD_xyz\"}")))
        assertNotNull(store.append(id, TrajectoryDraft(TrajectoryKind.TOOL_RESULT, "run_command", "ZSTD_xyz 已确认")))
        assertNotNull(store.append(id, TrajectoryDraft(TrajectoryKind.USAGE, "m", "输入 100 / 输出 20")))

        val replay = store.replay(id)
        assertEquals((1L..6L).toList(), replay.map { it.seq })
        assertEquals(listOf("harness", "user", "m", "run_command", "run_command", "m"), replay.map { it.source })
        assertEquals(2, store.search(id, keyword = "zstd_xyz").size, "工具调用参数与工具结果都包含该关键词")
        assertEquals(TrajectoryKind.TOOL_RESULT, store.search(id, keyword = "ZSTD_xyz 已确认").single().kind)
        assertEquals(listOf(TrajectoryKind.REASONING), store.search(id, kinds = setOf(TrajectoryKind.REASONING)).map { it.kind })
        assertEquals(listOf("harness", "m", "run_command", "user"), store.sources(id))

        val lines = requireNotNull(readTextFile(store.pathFor(id))).lineSequence().filter { it.isNotBlank() }.count()
        assertEquals(6, lines)

        // 重新打开存储后序号从 7 继续，已有内容不被重写
        val reopened = TrajectoryStore(dir)
        val seventh = reopened.append(id, TrajectoryDraft(TrajectoryKind.GUIDANCE, "harness", "继续"))
        assertEquals(7L, seventh?.seq)
        assertEquals(7, reopened.replay(id).size)
        assertTrue(requireNotNull(readTextFile(store.pathFor(id))).startsWith("{\"seq\":1,"))
    }

    @Test
    fun distinctConversationIdsMapToDistinctFiles() {
        val dir = Files.createTempDirectory("abz-trajectory-ids").toFile().absolutePath
        val store = TrajectoryStore(dir)
        assertTrue(store.pathFor("a/b:c") != store.pathFor("a/b_c"))
        assertNotNull(store.append("a/b:c", TrajectoryDraft(TrajectoryKind.USER, "user", "one")))
        assertNotNull(store.append("a/b_c", TrajectoryDraft(TrajectoryKind.USER, "user", "two")))
        assertEquals("one", store.replay("a/b:c").single().text)
        assertEquals("two", store.replay("a/b_c").single().text)
    }

    @Test
    fun trajectoryDialogRendersRealEvents() {
        val tempHome = Files.createTempDirectory("abz-trajectory-ui").toFile()
        val dataDir = File(tempHome, ".abzmdbzb-chat").apply { mkdirs() }
        val prior = System.getProperty("abzmdbzb.dataDir")
        System.setProperty("abzmdbzb.dataDir", dataDir.absolutePath)
        try {
            val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Unconfined)
            val controller = AppController(scope)
            val convId = controller.activeConversation().id
            controller.trajectoryStore.append(convId, TrajectoryDraft(TrajectoryKind.SYSTEM_PROMPT, "harness", "你是一个编码助手"))
            controller.trajectoryStore.append(convId, TrajectoryDraft(TrajectoryKind.REASONING, "m", "核对上下文占比与缓存命中"))
            controller.trajectoryStore.append(convId, TrajectoryDraft(TrajectoryKind.TOOL_RESULT, "run_command", "缓存命中 66.7%"))

            val out = File("build/reports/ui-review").apply { mkdirs() }
            val scene = ImageComposeScene(760, 700) {
                AppTheme(darkTheme = true, desktopClient = true) {
                    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                        TrajectoryDialog(controller, convId, onDismiss = {})
                    }
                }
            }
            try {
                scene.render(0L).close()
                scene.render(200_000_000L).encodeToData()!!.bytes.let {
                    out.resolve("trajectory-search.png").writeBytes(it)
                }
            } finally {
                scene.close()
            }
        } finally {
            if (prior == null) System.clearProperty("abzmdbzb.dataDir") else System.setProperty("abzmdbzb.dataDir", prior)
        }
    }
}
