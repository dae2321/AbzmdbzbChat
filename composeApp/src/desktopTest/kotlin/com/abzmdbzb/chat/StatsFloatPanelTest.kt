package com.abzmdbzb.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import com.abzmdbzb.chat.core.model.McpServerConfig
import com.abzmdbzb.chat.model.ContextUsageSnapshot
import com.abzmdbzb.chat.model.TurnDetailStats
import com.abzmdbzb.chat.ui.ContextPanelContent
import com.abzmdbzb.chat.ui.WorkspaceGitSummary
import com.abzmdbzb.chat.ui.theme.AppTheme
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

class StatsFloatPanelTest {
    @Test
    fun rendersContextSidebarCardsForAnActiveConversation() {
        val scene = ImageComposeScene(360, 900) {
            AppTheme(darkTheme = true, desktopClient = true) {
                Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                    ContextPanelContent(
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
                        turn = TurnDetailStats(
                            elapsedMs = 53_000L, modelMs = 48_000L, toolMs = 5_000L,
                            throughputTps = 146.0, avgFirstDeltaMs = 7_500L, steps = 11,
                            promptTokens = 1_200_000, completionTokens = 120_600, cacheReadTokens = 1_080_000,
                            hasUsage = true,
                        ),
                        workspaceName = "AiWork",
                        git = WorkspaceGitSummary("AbzmdbzbChat", "main", 31, 2707, 543),
                        gitChecked = true,
                        mcpServers = listOf(
                            McpServerConfig(id = "chrome", name = "ChromeDevTools", enabled = true),
                            McpServerConfig(id = "github", name = "GitHub", enabled = true),
                            McpServerConfig(id = "pw", name = "Playwright", enabled = false),
                        ),
                        connectedMcpIds = setOf("chrome", "github"),
                    )
                }
            }
        }
        try {
            scene.render(0L).close()
            val bytes = scene.render(200_000_000L).encodeToData()!!.bytes
            val out = File("build/context-panel-preview.png")
            out.parentFile?.mkdirs()
            out.writeBytes(bytes)
            assertTrue(out.length() > 0L, "expected a rendered preview image")
        } finally {
            scene.close()
        }
    }
}
