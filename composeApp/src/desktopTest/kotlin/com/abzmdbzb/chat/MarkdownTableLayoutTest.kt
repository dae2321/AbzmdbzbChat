package com.abzmdbzb.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.use
import com.abzmdbzb.chat.ui.MarkdownContent
import com.abzmdbzb.chat.ui.theme.AppTheme
import java.io.ByteArrayInputStream
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertTrue

class MarkdownTableLayoutTest {
    /**
     * 回归：表格外有 horizontalScroll 时，BoxWithConstraints 若写在滚动内部会读到无限宽约束，
     * tableWidth = minTableWidth.coerceAtLeast(maxWidth) 变成 Dp.Infinity，表格被量成巨大空白，
     * 把后续正文挤出屏幕（表现为对话结束后上方一大片空白、往下滑才看到字）。
     * 断言：标题+表格+后续总结段落在 900px 高视口内全部绘制，表格下方区域有大量正文像素。
     */
    @Test
    fun tableDoesNotExpandToInfiniteWidthAndHideFollowingContent() {
        val content = """
            # 报告标题

            ## 系统临时/缓存类

            | 位置 | 大小 | 说明 |
            |---|---|---|
            | `C:\Users\Administrator\AppData\Local\Temp` | **1305.9 MB** | 用户临时文件，最大头 |
            | 回收站 | 24.3 MB | 可清空 |

            **小计：约 1.37 GB**

            ## 总结

            - 无风险可清：约 1.37 GB
            - 开发缓存可清：约 11.2 GB
        """.trimIndent()
        var textPixelsBelowTable = 0
        var lastTextRow = -1
        ImageComposeScene(width = 900, height = 900).use { scene ->
            scene.setContent {
                AppTheme(darkTheme = true, desktopClient = true) {
                    Box(Modifier.width(780.dp)) { MarkdownContent(content, cacheKey = "table-layout-regression") }
                }
            }
            repeat(4) { scene.render(it * 60_000_000L).close() }
            scene.render(400_000_000L).use { img ->
                val bytes = requireNotNull(img.encodeToData()).bytes
                val outFile = File("build/tmp/shots/table-layout-regression.png").apply { parentFile.mkdirs() }
                outFile.writeBytes(bytes)
                val decoded = requireNotNull(ImageIO.read(ByteArrayInputStream(bytes)))
                val w = decoded.width
                val h = decoded.height
                // 以左上角空白区域像素作为背景色，统计下半部分与背景明显不同的正文像素
                val bg = decoded.getRGB(w - 2, h - 2)
                val bgR = bg ushr 16 and 0xFF
                val bgG = bg ushr 8 and 0xFF
                val bgB = bg and 0xFF
                // 表格本身占上方约 200px，这里只统计表格之后区域（「小计 / 总结 / 无风险可清」等后续正文）
                val startY = 230
                for (y in startY until h) {
                    for (x in 0 until w step 2) {
                        val rgb = decoded.getRGB(x, y)
                        val r = rgb ushr 16 and 0xFF
                        val g = rgb ushr 8 and 0xFF
                        val b = rgb and 0xFF
                        if (kotlin.math.abs(r - bgR) + kotlin.math.abs(g - bgG) + kotlin.math.abs(b - bgB) > 60) {
                            textPixelsBelowTable++
                            if (y > lastTextRow) lastTextRow = y
                        }
                    }
                }
            }
        }
        assertTrue(
            textPixelsBelowTable > 100 && lastTextRow > 280,
            "表格下方应有后续正文绘制（实际正文像素=$textPixelsBelowTable，最低正文行=$lastTextRow）；若接近 0 说明表格宽度被量成无限大导致空白",
        )
    }
}
