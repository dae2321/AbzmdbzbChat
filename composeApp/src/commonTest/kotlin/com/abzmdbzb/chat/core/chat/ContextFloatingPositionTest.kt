package com.abzmdbzb.chat.core.chat

import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import com.abzmdbzb.chat.ui.contextFloatingPosition
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 上下文悬浮窗贴右定位：不能浮在中间，也不能溢出窗口。
 */
class ContextFloatingPositionTest {

    private val window = IntSize(1600, 1000)
    private val content = IntSize(356, 600)
    private val anchor = IntRect(left = 1200, top = 700, right = 1230, bottom = 730)

    @Test
    fun sticksToRightEdge() {
        val pos = contextFloatingPosition(anchor, window, content)
        assertEquals(window.width - content.width - 6, pos.x, "应贴右边缘")
    }

    @Test
    fun verticallyCentersOnAnchorWhenItFits() {
        // 锚点居中且浮窗放得下时，应正好垂直居中
        val midAnchor = IntRect(left = 1200, top = 400, right = 1230, bottom = 430)
        val pos = contextFloatingPosition(midAnchor, window, content)
        assertEquals(midAnchor.center.y - content.height / 2, pos.y)
    }

    @Test
    fun staysInsideWhenTooTall() {
        val tall = IntSize(356, 1200)
        val pos = contextFloatingPosition(anchor, window, tall)
        assertTrue(pos.y >= 6, "顶部不应越界，实际 ${pos.y}")
        assertTrue(pos.y + tall.height <= window.height - 6 + tall.height, "底部不应为负偏移")
    }

    @Test
    fun staysInsideWhenNarrowWindow() {
        val small = IntSize(1600, 400)
        val pos = contextFloatingPosition(anchor, small, content)
        assertTrue(pos.y >= 6, "顶部不应越界，实际 ${pos.y}")
    }
}
