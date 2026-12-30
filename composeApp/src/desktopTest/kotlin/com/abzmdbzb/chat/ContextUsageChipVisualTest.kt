package com.abzmdbzb.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.dp
import com.abzmdbzb.chat.model.ContextUsageSnapshot
import com.abzmdbzb.chat.ui.ContextUsageChip
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * 上下文用量圆环视觉回归：小尺寸、无突兀底色方块，悬浮提示可换行。
 */
class ContextUsageChipVisualTest {

    @Test
    fun renderUsageChipForVisualReview() {
        val usage = ContextUsageSnapshot(
            systemPromptTokens = 5_000,
            toolsTokens = 23_000,
            messagesTokens = 97_000,
            connectorsTokens = 42_000,
            skillsTokens = 2_400,
            limitTokens = 300_000,
        )
        val scene = ImageComposeScene(420, 90) {
            com.abzmdbzb.chat.ui.theme.AppTheme(darkTheme = true, desktopClient = true) {
                Box(Modifier.size(420.dp, 90.dp)) {
                    Row {
                        ContextUsageChip(usage) { }
                    }
                }
            }
        }
        try {
            scene.render(0L).close()
            val img = scene.render(400_000_000L)
            val outDir = File("build/reports/ui-review").apply { mkdirs() }
            val bytes = requireNotNull(img.encodeToData()?.bytes)
            outDir.resolve("context-usage-chip.png").writeBytes(bytes)
            img.close()
            assertTrue(bytes.isNotEmpty())
        } finally {
            scene.close()
        }
    }
}
