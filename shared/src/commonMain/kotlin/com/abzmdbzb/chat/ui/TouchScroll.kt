package com.abzmdbzb.chat.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import com.abzmdbzb.chat.core.store.isDesktopPlatform
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * 桌面端触屏/按住拖动滚动：
 * Compose Desktop 的滚动容器默认忽略 Mouse 指针拖拽（Windows 触屏事件由 AWT 以鼠标事件送入），
 * 触屏设备上手指滑动无法滚动列表。这里在桌面端补充竖向拖拽滚动与惯性滑动；
 * Android 保持系统原生触摸滚动，不做重复处理。
 */
@Composable
fun Modifier.touchDragScroll(state: ScrollState, onUserScroll: ((Float) -> Unit)? = null): Modifier =
    desktopTouchDragScroll(state, horizontal = false, onUserScroll = onUserScroll)

@Composable
fun Modifier.touchDragScroll(state: LazyListState, onUserScroll: ((Float) -> Unit)? = null): Modifier =
    desktopTouchDragScroll(state, horizontal = false, onUserScroll = onUserScroll)

/** 横向滚动容器（Markdown 表格、代码块等）的触屏拖拽滚动。 */
@Composable
fun Modifier.touchDragScrollHorizontal(state: ScrollState, onUserScroll: ((Float) -> Unit)? = null): Modifier =
    desktopTouchDragScroll(state, horizontal = true, onUserScroll = onUserScroll)

@Composable
private fun Modifier.desktopTouchDragScroll(
    state: ScrollableState,
    horizontal: Boolean,
    onUserScroll: ((Float) -> Unit)?,
): Modifier {
    if (!isDesktopPlatform) return this
    val scope = rememberCoroutineScope()
    val tracker = remember { VelocityTracker() }
    val currentOnUserScroll by rememberUpdatedState(onUserScroll)
    return pointerInput(state, horizontal) {
        detectDragGestures(
            onDragStart = { tracker.resetTracking() },
            onDragCancel = { tracker.resetTracking() },
            onDragEnd = {
                val velocity = tracker.calculateVelocity()
                tracker.resetTracking()
                val v = if (horizontal) velocity.x else velocity.y
                if (abs(v) > 120f) {
                    scope.launch { state.animateScrollBy(-v * 0.12f) }
                }
            },
        ) { change, dragAmount ->
            tracker.addPointerInputChange(change)
            change.consume()
            val delta = if (horizontal) dragAmount.x else dragAmount.y
            currentOnUserScroll?.invoke(delta)
            state.dispatchRawDelta(-delta)
        }
    }
}
