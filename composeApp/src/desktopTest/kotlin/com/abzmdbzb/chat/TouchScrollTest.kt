package com.abzmdbzb.chat

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.dp
import com.abzmdbzb.chat.ui.touchDragScroll
import kotlin.test.Test
import kotlin.test.assertTrue

class TouchScrollTest {
    @Test
    fun desktopMouseDragScrollsContainerWithTouchScrollModifier() {
        val state = ScrollState(0)
        val scene = ImageComposeScene(320, 320) {
            Column(Modifier.fillMaxSize().verticalScroll(state).touchDragScroll(state)) {
                repeat(40) { Text("row $it", Modifier.height(30.dp)) }
            }
        }
        try {
            scene.render(0L).close()
            val pressed = PointerButtons(isPrimaryPressed = true)
            scene.sendPointerEvent(PointerEventType.Press, Offset(160f, 260f), timeMillis = 100L, buttons = pressed)
            for (i in 1..12) {
                scene.sendPointerEvent(
                    PointerEventType.Move,
                    Offset(160f, 260f - i * 15f),
                    timeMillis = 100L + i * 16L,
                    buttons = pressed,
                )
                scene.render((100L + i * 16L) * 1_000_000L).close()
            }
            scene.sendPointerEvent(PointerEventType.Release, Offset(160f, 80f), timeMillis = 320L, buttons = PointerButtons())
            scene.render(400_000_000L).close()
            assertTrue(state.value > 0, "expected mouse/touch drag to scroll, got ${state.value}")
        } finally {
            scene.close()
        }
    }
}
