package com.abzmdbzb.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import com.abzmdbzb.chat.model.ContextUsageSnapshot
import com.abzmdbzb.chat.model.TurnStats
import com.abzmdbzb.chat.ui.StatsFloatContent
import com.abzmdbzb.chat.ui.theme.AppTheme
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

class StatsFloatPanelTest {
    @Test
    fun rendersAllThreeCardsForAnActiveConversation() {
        val scene = ImageComposeScene(340, 448) {
            AppTheme(darkTheme = true, desktopClient = true) {
                Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                    StatsFloatContent(
                        usage = ContextUsageSnapshot(
                            systemPromptTokens = 1200,
                            toolsTokens = 4000,
                            messagesTokens = 12000,
                            limitTokens = 200_000,
                            reportedPromptTokens = 41_600,
                            cachedPromptTokens = 40_800,
                            model = "nvidia/glm-5.3-flash",
                        ),
                        images = listOf("screenshot-1.png", "screenshot-2.png"),
                        skills = listOf("de-ai-ui", "seo"),
                        mcpNames = listOf("github"),
                        turn = TurnStats(elapsedMs = 1200L, modelMs = 1100L, toolMs = 0L),
                    )
                }
            }
        }
        try {
            val bytes = scene.render(0L).encodeToData()!!.bytes
            val out = File("build/stats-float-preview.png")
            out.parentFile?.mkdirs()
            out.writeBytes(bytes)
            assertTrue(out.length() > 0L, "expected a rendered preview image")
        } finally {
            scene.close()
        }
    }
}
