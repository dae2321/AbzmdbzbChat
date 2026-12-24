package com.abzmdbzb.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.abzmdbzb.chat.ui.BrandLogo
import com.abzmdbzb.chat.ui.theme.AppTheme
import java.awt.BasicStroke
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Frame
import java.awt.MouseInfo
import java.awt.Point
import java.awt.Rectangle
import java.awt.Toolkit
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.geom.Path2D
import java.awt.image.BufferedImage
import kotlin.math.roundToInt

fun main() {
    application {
        val screen = Toolkit.getDefaultToolkit().screenSize
        val targetWdp = minOf(1440f, screen.width * 0.92f)
        val targetHdp = minOf(900f, screen.height * 0.86f)
        val targetW = targetWdp.dp
        val targetH = targetHdp.dp
        val minW = minOf(980f, targetWdp).dp
        val minH = minOf(660f, targetHdp).dp
        val position = WindowPosition.Absolute(
            x = ((screen.width - targetWdp) / 2f).coerceAtLeast(0f).dp,
            y = ((screen.height - targetHdp) / 2f).coerceAtLeast(0f).dp,
        )
        val windowState = rememberWindowState(position = position, width = targetW, height = targetH)
        var isMaximized by remember { mutableStateOf(false) }

        Window(
            onCloseRequest = ::exitApplication,
            title = "Abzmdbzb AI",
            undecorated = true,
            transparent = false,
            resizable = true,
            state = windowState,
        ) {
            DisposableEffect(window) {
                window.iconImage = createBrandWindowIcon()
                // AWT 的 minimumSize 使用桌面逻辑坐标；此处与 dp 一致，不能再乘系统缩放。
                window.minimumSize = Dimension(
                    minW.value.roundToInt().coerceAtMost(screen.width),
                    minH.value.roundToInt().coerceAtMost(screen.height),
                )
                val listener = object : ComponentAdapter() {
                    override fun componentResized(e: ComponentEvent?) {
                        isMaximized = (window.extendedState and Frame.MAXIMIZED_BOTH) == Frame.MAXIMIZED_BOTH
                    }
                }
                window.addComponentListener(listener)
                onDispose { window.removeComponentListener(listener) }
            }

            fun toggleMaximize() {
                if (isMaximized || (window.extendedState and Frame.MAXIMIZED_BOTH) == Frame.MAXIMIZED_BOTH) {
                    window.extendedState = Frame.NORMAL
                    isMaximized = false
                } else {
                    window.extendedState = Frame.MAXIMIZED_BOTH
                    isMaximized = true
                }
            }

            val initialDark = isSystemInDarkTheme()
            var darkTheme by remember { mutableStateOf(initialDark) }

            AppTheme(darkTheme = darkTheme) {
                val colors = MaterialTheme.colorScheme
                Box(Modifier.fillMaxSize().background(colors.background)) {
                    Column(Modifier.fillMaxSize()) {
                        Row(
                            Modifier.fillMaxWidth().height(36.dp)
                                .background(colors.surfaceContainerLowest)
                                .pointerInput(window) {
                                    detectTapGestures(onDoubleTap = { toggleMaximize() })
                                }
                                .pointerInput(window, isMaximized) {
                                    detectDragGestures(
                                        onDragStart = { dragOrigins.remove(window) },
                                        onDragEnd = { dragOrigins.remove(window) },
                                        onDragCancel = { dragOrigins.remove(window) },
                                    ) { change, _ ->
                                        change.consume()
                                        if (isMaximized) return@detectDragGestures
                                        val mouse = MouseInfo.getPointerInfo()?.location ?: return@detectDragGestures
                                        window.location = dragWindowToCursor(window, mouse)
                                    }
                                },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Spacer(Modifier.width(13.dp))
                            BrandLogo(size = 16.dp)
                            Spacer(Modifier.width(8.dp))
                            Text("Abzmdbzb", fontSize = 12.sp, color = colors.onSurface, fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.width(9.dp))
                            Box(Modifier.width(1.dp).height(10.dp).background(colors.outline))
                            Spacer(Modifier.width(9.dp))
                            Text("AI Agent", fontSize = 11.5.sp, color = colors.onSurfaceVariant)
                            Spacer(Modifier.weight(1f))
                            ChromeWindowButton(kind = "min", colors.onSurfaceVariant, colors.surfaceContainerHigh, Color.White) {
                                window.extendedState = Frame.ICONIFIED
                            }
                            ChromeWindowButton(kind = if (isMaximized) "restore" else "max", colors.onSurfaceVariant, colors.surfaceContainerHigh, Color.White) {
                                toggleMaximize()
                            }
                            ChromeWindowButton(kind = "close", colors.onSurfaceVariant, Color(0xFFE81123), Color.White) {
                                exitApplication()
                            }
                        }
                        Box(Modifier.fillMaxWidth().height(1.dp).background(colors.outlineVariant.copy(alpha = 0.8f)))
                        Box(Modifier.weight(1f).fillMaxWidth()) {
                            App(onDarkThemeChanged = { darkTheme = it })
                        }
                    }

                    if (!isMaximized) {
                        WindowResizeHandles(window, colors.outline.copy(alpha = 0.55f))
                    } else {
                        Box(Modifier.fillMaxSize().border(1.dp, colors.outlineVariant))
                    }
                }
            }
        }
    }
}

/** 记录拖拽起点屏幕坐标与窗口左上角，避免拖拽过程抖动累积。 */
private val dragOrigins = java.util.WeakHashMap<Frame, Pair<Point, Point>>()

private fun dragWindowToCursor(window: Frame, mouse: Point): Point {
    val (startMouse, startWin) = dragOrigins[window] ?: run {
        val pair = mouse to Point(window.location)
        dragOrigins[window] = pair
        pair
    }
    return Point(startWin.x + (mouse.x - startMouse.x), startWin.y + (mouse.y - startMouse.y))
}

@Composable
private fun ChromeWindowButton(
    kind: String,
    iconColor: Color,
    hoverBg: Color,
    hoverIconColor: Color,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Box(
        Modifier.width(46.dp).height(36.dp)
            .background(if (hovered) hoverBg else Color.Transparent)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        val tint = if (hovered) hoverIconColor else iconColor
        Canvas(Modifier.size(12.dp)) {
            val stroke = Stroke(width = 1.1.dp.toPx())
            when (kind) {
                "min" -> drawLine(tint, androidx.compose.ui.geometry.Offset(1f, size.height / 2), androidx.compose.ui.geometry.Offset(size.width - 1f, size.height / 2), stroke.width)
                "max" -> drawRect(tint, style = stroke)
                "restore" -> {
                    val s = size.width * 0.78f
                    drawRect(tint, topLeft = androidx.compose.ui.geometry.Offset(size.width - s, 0f), size = androidx.compose.ui.geometry.Size(s, s), style = stroke)
                    drawRect(tint, topLeft = androidx.compose.ui.geometry.Offset(0f, size.height - s), size = androidx.compose.ui.geometry.Size(s, s), style = stroke)
                }
                else -> {
                    drawLine(tint, androidx.compose.ui.geometry.Offset(1.5f, 1.5f), androidx.compose.ui.geometry.Offset(size.width - 1.5f, size.height - 1.5f), stroke.width)
                    drawLine(tint, androidx.compose.ui.geometry.Offset(size.width - 1.5f, 1.5f), androidx.compose.ui.geometry.Offset(1.5f, size.height - 1.5f), stroke.width)
                }
            }
        }
    }
}

@Composable
private fun WindowResizeHandles(window: Frame, borderColor: Color) {
    Box(Modifier.fillMaxSize()) {
        @Composable
        fun BoxScope.Handle(alignment: Alignment, width: Dp, height: Dp, cursorType: Int, left: Boolean, right: Boolean, top: Boolean, bottom: Boolean) {
            var startBounds by remember { mutableStateOf<Rectangle?>(null) }
            var totalDx by remember { mutableStateOf(0f) }
            var totalDy by remember { mutableStateOf(0f) }
            Box(
                modifier = Modifier
                    .align(alignment)
                    .width(width)
                    .height(height)
                    .pointerHoverIcon(PointerIcon(Cursor(cursorType)))
                    .pointerInput(Unit) {
                        detectDragGestures(
                            onDragStart = {
                                startBounds = Rectangle(window.bounds)
                                totalDx = 0f
                                totalDy = 0f
                            },
                            onDragEnd = { startBounds = null },
                            onDragCancel = { startBounds = null },
                        ) { change, amount ->
                            change.consume()
                            val start = startBounds ?: return@detectDragGestures
                            totalDx += amount.x
                            totalDy += amount.y
                            val minW = window.minimumSize?.width ?: 900
                            val minH = window.minimumSize?.height ?: 600
                            var nx = start.x
                            var ny = start.y
                            var nw = start.width
                            var nh = start.height
                            if (left) {
                                val nwCandidate = (start.width - totalDx).roundToInt()
                                if (nwCandidate >= minW) {
                                    nw = nwCandidate
                                    nx = start.x + (start.width - nwCandidate)
                                }
                            }
                            if (right) {
                                nw = (start.width + totalDx).roundToInt().coerceAtLeast(minW)
                            }
                            if (top) {
                                val nhCandidate = (start.height - totalDy).roundToInt()
                                if (nhCandidate >= minH) {
                                    nh = nhCandidate
                                    ny = start.y + (start.height - nhCandidate)
                                }
                            }
                            if (bottom) {
                                nh = (start.height + totalDy).roundToInt().coerceAtLeast(minH)
                            }
                            window.bounds = Rectangle(nx, ny, nw, nh)
                        }
                    },
            )
        }

        val sideSize = 8.dp
        Handle(Alignment.TopCenter, width = 1000.dp, height = sideSize, cursorType = Cursor.N_RESIZE_CURSOR, left = false, right = false, top = true, bottom = false)
        Handle(Alignment.BottomCenter, width = 1000.dp, height = sideSize, cursorType = Cursor.S_RESIZE_CURSOR, left = false, right = false, top = false, bottom = true)
        Handle(Alignment.CenterStart, width = sideSize, height = 1000.dp, cursorType = Cursor.W_RESIZE_CURSOR, left = true, right = false, top = false, bottom = false)
        Handle(Alignment.CenterEnd, width = sideSize, height = 1000.dp, cursorType = Cursor.E_RESIZE_CURSOR, left = false, right = true, top = false, bottom = false)
        Handle(Alignment.TopStart, sideSize, sideSize, Cursor.NW_RESIZE_CURSOR, left = true, right = false, top = true, bottom = false)
        Handle(Alignment.TopEnd, sideSize, sideSize, Cursor.NE_RESIZE_CURSOR, left = false, right = true, top = true, bottom = false)
        Handle(Alignment.BottomStart, sideSize, sideSize, Cursor.SW_RESIZE_CURSOR, left = true, right = false, top = false, bottom = true)
        Handle(Alignment.BottomEnd, sideSize, sideSize, Cursor.SE_RESIZE_CURSOR, left = false, right = true, top = false, bottom = true)
    }
    Box(Modifier.fillMaxSize().border(1.dp, borderColor))
}

private fun createBrandWindowIcon(): BufferedImage {
    val s = 64
    val img = BufferedImage(s, s, BufferedImage.TYPE_INT_ARGB)
    val g = img.createGraphics()
    try {
        g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(java.awt.RenderingHints.KEY_STROKE_CONTROL, java.awt.RenderingHints.VALUE_STROKE_PURE)
        // 与 BrandLogo 相同的 108 网格几何：曜石蓝底 + 冰白/钴蓝折面 A
        val k = s / 108f
        fun px(v: Float) = v * k
        val tileShape = java.awt.geom.RoundRectangle2D.Float(0f, 0f, s.toFloat(), s.toFloat(), px(52f), px(52f))
        val oldClip = g.clip
        g.clip(tileShape)
        g.paint = java.awt.GradientPaint(px(16f), 0f, java.awt.Color(0x1D, 0x27, 0x40), px(92f), s.toFloat(), java.awt.Color(0x07, 0x0A, 0x13))
        g.fillRect(0, 0, s, s)
        g.paint = java.awt.RadialGradientPaint(
            java.awt.geom.Point2D.Float(px(54f), px(60f)),
            px(64f),
            floatArrayOf(0f, 1f),
            arrayOf(java.awt.Color(0x3D, 0x5B, 0xFF, 92), java.awt.Color(0x3D, 0x5B, 0xFF, 0)),
        )
        g.fillRect(0, 0, s, s)
        g.clip = oldClip

        fun path(points: List<Pair<Float, Float>>): Path2D.Float = Path2D.Float().apply {
            moveTo(px(points.first().first), px(points.first().second))
            for ((x, y) in points.drop(1)) lineTo(px(x), px(y))
            closePath()
        }
        val left = path(listOf(
            50.2f to 20f, 54f to 20f, 54f to 43f, 46.2f to 61f, 54f to 61f, 54f to 70f,
            44.3f to 70f, 38f to 82f, 23f to 82f,
        ))
        val right = path(listOf(
            54f to 20f, 57.8f to 20f, 85f to 82f, 70f to 82f, 63.7f to 70f, 54f to 70f,
            54f to 61f, 61.8f to 61f, 54f to 43f,
        ))
        val highlight = path(listOf(54f to 20f, 57.8f to 20f, 71.5f to 53f, 54f to 43f))

        val oldTransform = g.transform
        g.translate(px(1.1f).toDouble(), px(1.4f).toDouble())
        g.color = java.awt.Color(0, 0, 0, 88)
        g.fill(left)
        g.fill(right)
        g.transform = oldTransform

        g.paint = java.awt.GradientPaint(px(54f), px(20f), java.awt.Color(0x9C, 0xC8, 0xFF), px(85f), px(82f), java.awt.Color(0x3D, 0x5B, 0xFF))
        g.fill(right)
        g.paint = java.awt.GradientPaint(px(55f), px(20f), java.awt.Color(255, 255, 255, 122), px(70f), px(52f), java.awt.Color(255, 255, 255, 10))
        g.fill(highlight)
        g.paint = java.awt.GradientPaint(px(23f), px(24f), java.awt.Color(255, 255, 255, 255), px(54f), px(82f), java.awt.Color(0xAD, 0xC5, 0xFF))
        g.fill(left)

        g.color = java.awt.Color(255, 255, 255, 105)
        g.stroke = BasicStroke(px(0.7f), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        g.draw(java.awt.geom.Line2D.Float(px(54f), px(20f), px(54f), px(43f)))
        g.color = java.awt.Color(255, 255, 255, 42)
        g.draw(java.awt.geom.Line2D.Float(px(46.2f), px(61f), px(61.8f), px(61f)))

        // 圆角描边
        g.stroke = BasicStroke(px(1.1f), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        g.color = java.awt.Color(255, 255, 255, 68)
        g.draw(java.awt.geom.RoundRectangle2D.Float(px(0.9f), px(0.9f), px(106.2f), px(106.2f), px(50.4f), px(50.4f)))
    } finally {
        g.dispose()
    }
    return img
}


