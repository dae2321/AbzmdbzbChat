package com.abzmdbzb.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.dp
import com.abzmdbzb.chat.core.model.WorkspaceConfig
import com.abzmdbzb.chat.ui.WorkspaceHeader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * 侧边栏项目行视觉回归：
 * - 文件夹图标与折叠箭头共用位置、互斥显示（悬浮时箭头接管）；
 * - 行内操作（新会话 / 菜单）常驻不占位，悬浮时才出现。
 */
class WorkspaceHeaderVisualTest {

    @Test
    fun renderWorkspaceHeaderStatesForVisualReview() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = AppController(scope)
        val ws = WorkspaceConfig(id = "ws_demo", name = "AbzmdbzbChat", path = "E:\\User\\AiWork\\AbzmdbzbChat")
        val scene = ImageComposeScene(300, 140) {
            com.abzmdbzb.chat.ui.theme.AppTheme(darkTheme = true, desktopClient = true) {
                Box(Modifier.width(300.dp)) {
                    Column {
                        WorkspaceHeader(
                            controller = controller, workspace = ws, active = true, collapsed = false,
                            onFold = {}, onNew = {}, onSelect = {}, onRename = {}, onDelete = {},
                        )
                        WorkspaceHeader(
                            controller = controller,
                            workspace = WorkspaceConfig(id = "ws_other", name = "AiWork", path = "E:\\User\\AiWork"),
                            active = false, collapsed = true,
                            onFold = {}, onNew = {}, onSelect = {}, onRename = {}, onDelete = {},
                        )
                    }
                }
            }
        }
        try {
            scene.render(0L).close()
            val img = scene.render(400_000_000L)
            val outDir = File("build/reports/ui-review").apply { mkdirs() }
            val bytes = requireNotNull(img.encodeToData()?.bytes)
            outDir.resolve("workspace-header.png").writeBytes(bytes)
            img.close()
            assertTrue(bytes.isNotEmpty())
        } finally {
            scene.close()
        }
    }
}
