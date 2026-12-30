package com.abzmdbzb.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.dp
import com.abzmdbzb.chat.ui.ConfirmDialog
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * 确认框视觉回归：轻量确认框应无大色块图标、无多余分隔线，宽度收窄。
 */
class ConfirmDialogVisualTest {

    @Test
    fun renderConfirmDialogForVisualReview() {
        val scene = ImageComposeScene(520, 320) {
            com.abzmdbzb.chat.ui.theme.AppTheme(darkTheme = true, desktopClient = true) {
                Box(Modifier.width(520.dp)) {
                    ConfirmDialog(
                        title = "删除这条提问？",
                        message = "将删除这条提问及其本轮回复，更早的对话会保留。",
                        confirmLabel = "删除",
                        danger = true,
                        onDismiss = {},
                        onConfirm = {},
                    )
                }
            }
        }
        try {
            scene.render(0L).close()
            scene.render(400_000_000L).close()
            val img = scene.render(600_000_000L)
            val outDir = File("build/reports/ui-review").apply { mkdirs() }
            val bytes = requireNotNull(img.encodeToData()?.bytes)
            outDir.resolve("confirm-dialog.png").writeBytes(bytes)
            img.close()
            assertTrue(bytes.isNotEmpty())
        } finally {
            scene.close()
        }
    }

}
