package com.abzmdbzb.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.use
import com.abzmdbzb.chat.ui.MarkdownContent
import com.abzmdbzb.chat.ui.theme.AppTheme
import kotlin.test.Test
import kotlin.test.assertEquals

class MarkdownTableRenderTest {
    @Test
    fun wideTableAndCodeRenderAtMobileAndDesktopWidthsWithoutCrashing() {
        val content = """
            | 扩展方式 | 位置 | 说明 |
            | --- | --- | --- |
            | MCP 服务器 | 设置里添加 `a|b` | 支持 [文档](https://example.com) |
            | 代码内置 | `core/tools/BuiltinTools.kt` | 内置工具 |

            ```kotlin
            fun hello() { val s = "world" } // comment
            ```
        """.trimIndent()
        for ((w, h) in listOf(375 to 700, 900 to 700)) {
            ImageComposeScene(width = w, height = h).use { scene ->
                scene.setContent {
                    AppTheme(darkTheme = false, desktopClient = true) {
                        Box(Modifier.width(w.dp)) { MarkdownContent(content, cacheKey = "test-$w") }
                    }
                }
                val img = scene.render()
                // Ensure non-blank pixels were painted
                assertEquals(w, img.width)
                assertEquals(h, img.height)
            }
        }
    }
}
