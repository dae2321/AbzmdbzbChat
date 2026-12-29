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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import com.abzmdbzb.chat.core.app.SingleInstance
import com.abzmdbzb.chat.core.store.platformDataDir
import com.abzmdbzb.chat.ui.AppIcons
import com.abzmdbzb.chat.ui.BrandLogo
import com.abzmdbzb.chat.ui.GitPanel
import com.abzmdbzb.chat.ui.LocalDesktopGit
import com.abzmdbzb.chat.ui.LocalExplorer
import com.abzmdbzb.chat.ui.ProjectFilesPanel
import com.abzmdbzb.chat.ui.StatsFloatState
import com.abzmdbzb.chat.ui.StatsFloatWindowContent
import com.abzmdbzb.chat.ui.StudioIconButton
import com.abzmdbzb.chat.ui.theme.AppTheme
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Frame
import java.awt.GraphicsEnvironment
import java.awt.MouseInfo
import java.awt.Point
import java.awt.Rectangle
import java.awt.Toolkit
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.image.BufferedImage
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import javax.imageio.ImageIO
import javax.imageio.stream.MemoryCacheImageInputStream
import kotlin.math.roundToInt

fun main() {
    val mainWindowRef = AtomicReference<java.awt.Window?>(null)
    val singleInstance = SingleInstance.acquire(File(platformDataDir(), "client-ui.lock")) {
        mainWindowRef.get()?.let { SingleInstance.bringToFront(it) }
    }
    if (singleInstance == null) return
    try {
    application {
        val appScope = rememberCoroutineScope()
        val controller = remember { AppController(appScope).apply { pirtenBackend = DesktopPirtenBackend() } }
        DisposableEffect(controller) { onDispose { controller.shutdown() } }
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
        var normalBounds by remember { mutableStateOf<Rectangle?>(null) }
        var mainBounds by remember { mutableStateOf<Rectangle?>(null) }
        val initialDark = isSystemInDarkTheme()
        var darkTheme by remember { mutableStateOf(initialDark) }

        Window(
            onCloseRequest = ::exitApplication,
            title = "YunRuan",
            undecorated = true,
            transparent = false,
            resizable = true,
            state = windowState,
        ) {
            DisposableEffect(window) {
                mainWindowRef.set(window)
                window.iconImage = createBrandWindowIcon()
                mainBounds = window.bounds
                // AWT 的 minimumSize 使用桌面逻辑坐标；此处与 dp 一致，不能再乘系统缩放。
                window.minimumSize = Dimension(
                    minW.value.roundToInt().coerceAtMost(screen.width),
                    minH.value.roundToInt().coerceAtMost(screen.height),
                )
                // 无边框窗口用 MAXIMIZED_BOTH 会盖住 Windows 任务栏；系统级最大化也限制在工作区内。
                window.maximizedBounds = screenWorkArea(window)
                val listener = object : ComponentAdapter() {
                    override fun componentResized(e: ComponentEvent?) {
                        val osMaximized = (window.extendedState and Frame.MAXIMIZED_BOTH) == Frame.MAXIMIZED_BOTH
                        isMaximized = osMaximized || window.bounds == screenWorkArea(window)
                        mainBounds = window.bounds
                    }

                    override fun componentMoved(e: ComponentEvent?) {
                        mainBounds = window.bounds
                    }
                }
                window.addComponentListener(listener)
                onDispose {
                    if (mainWindowRef.get() === window) mainWindowRef.set(null)
                    window.removeComponentListener(listener)
                }
            }

            fun toggleMaximize() {
                val area = screenWorkArea(window)
                if (isMaximized || (window.extendedState and Frame.MAXIMIZED_BOTH) == Frame.MAXIMIZED_BOTH) {
                    window.extendedState = Frame.NORMAL
                    normalBounds?.let { window.bounds = it }
                    isMaximized = false
                } else {
                    normalBounds = window.bounds
                    window.extendedState = Frame.NORMAL
                    window.bounds = area
                    isMaximized = true
                }
            }

            val initialDark = isSystemInDarkTheme()
            // darkTheme 由 application 作用域持有，主窗口与统计悬浮窗共用同一主题

            AppTheme(darkTheme = darkTheme, desktopClient = true) {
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
                            BrandLogo(size = 20.dp)
                            Spacer(Modifier.width(8.dp))
                            Text("YunRuan", fontSize = 13.sp, color = colors.onSurface, fontWeight = FontWeight.SemiBold)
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
                            CompositionLocalProvider(LocalDesktopGit provides GitPanel, LocalExplorer provides ProjectFilesPanel) {
                                App(onDarkThemeChanged = { darkTheme = it }, providedController = controller)
                            }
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

        if (StatsFloatState.visible) {
            val anchor = mainBounds
            val floatPosition = remember {
                val width = 340f
                val x = if (anchor != null) anchor.x + anchor.width - width - 28f else screen.width - width - 28f
                val y = if (anchor != null) anchor.y + 88f else 88f
                WindowPosition.Absolute(x.coerceAtLeast(0f).dp, y.coerceAtLeast(0f).dp)
            }
            val floatState = rememberWindowState(position = floatPosition, width = 340.dp, height = 424.dp)
            Window(
                onCloseRequest = { StatsFloatState.visible = false },
                title = "会话统计",
                undecorated = true,
                transparent = false,
                resizable = false,
                alwaysOnTop = StatsFloatState.pinned,
                state = floatState,
            ) {
                AppTheme(darkTheme = darkTheme, desktopClient = true) {
                    val colors = MaterialTheme.colorScheme
                    Column(Modifier.fillMaxSize().background(colors.background)) {
                        Row(
                            Modifier.fillMaxWidth().height(38.dp)
                                .pointerInput(window) {
                                    detectDragGestures(
                                        onDragStart = { dragOrigins.remove(window) },
                                        onDragEnd = { dragOrigins.remove(window) },
                                        onDragCancel = { dragOrigins.remove(window) },
                                    ) { change, _ ->
                                        change.consume()
                                        val mouse = MouseInfo.getPointerInfo()?.location ?: return@detectDragGestures
                                        window.location = dragWindowToCursor(window, mouse)
                                    }
                                }
                                .padding(start = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            BrandLogo(size = 14.dp)
                            Spacer(Modifier.width(7.dp))
                            Text("会话统计", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = colors.onSurfaceVariant)
                            Spacer(Modifier.weight(1f))
                            StudioIconButton(
                                AppIcons.Pin,
                                if (StatsFloatState.pinned) "取消置顶" else "置顶",
                                onClick = { StatsFloatState.pinned = !StatsFloatState.pinned },
                                active = StatsFloatState.pinned,
                                size = 28.dp,
                            )
                            ChromeWindowButton(kind = "min", colors.onSurfaceVariant, colors.surfaceContainerHigh, Color.White) {
                                window.extendedState = Frame.ICONIFIED
                            }
                            ChromeWindowButton(kind = "close", colors.onSurfaceVariant, Color(0xFFE81123), Color.White) {
                                StatsFloatState.visible = false
                            }
                        }
                        Box(Modifier.fillMaxWidth().height(1.dp).background(colors.outlineVariant.copy(alpha = 0.8f)))
                        Box(Modifier.fillMaxSize()) {
                            StatsFloatWindowContent(controller)
                        }
                    }
                }
            }
        }
    }
    } finally {
        singleInstance.close()
    }
}

/** 记录拖拽起点屏幕坐标与窗口左上角，避免拖拽过程抖动累积。 */
private val dragOrigins = java.util.WeakHashMap<Frame, Pair<Point, Point>>()

/** 当前窗口所在显示器的工作区（屏幕范围扣除任务栏/停靠栏），最大化时保证任务栏仍可见。 */
private fun screenWorkArea(window: Frame): Rectangle {
    val gc = window.graphicsConfiguration
        ?: GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.defaultConfiguration
    val bounds = gc.bounds
    val insets = Toolkit.getDefaultToolkit().getScreenInsets(gc)
    return Rectangle(
        bounds.x + insets.left,
        bounds.y + insets.top,
        (bounds.width - insets.left - insets.right).coerceAtLeast(1),
        (bounds.height - insets.top - insets.bottom).coerceAtLeast(1),
    )
}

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
    val stream = Thread.currentThread().contextClassLoader.getResourceAsStream("brand-icon.png")
    if (stream != null) {
        stream.use { input ->
            val image = MemoryCacheImageInputStream(input)
            ImageIO.read(image)?.let { return it }
            image.close()
        }
    }
    return BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB)
}
