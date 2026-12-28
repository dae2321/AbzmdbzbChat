package com.abzmdbzb.chat.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.abzmdbzb.chat.core.browser.BrowserSnapshot
import com.abzmdbzb.chat.core.browser.createEmbeddedBrowser
import com.abzmdbzb.chat.ui.theme.appMonoFont
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * 内置浏览器侧栏面板（参考 Codex 的右侧 Browser 面板）：
 * 复用本机 Edge / Chrome 的无头会话，在侧栏内显示页面截图，支持地址栏导航、前进后退、刷新、点击与滚轮。
 */
@Composable
fun BrowserPanel(
    onQuote: (String) -> Unit,
    modifier: Modifier = Modifier,
    onClose: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val browser = remember { createEmbeddedBrowser() }
    val scope = rememberCoroutineScope()
    val mutex = remember { Mutex() }
    var bitmap by remember { mutableStateOf<ImageBitmap?>(null) }
    var pageUrl by remember { mutableStateOf("") }
    var pageTitle by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var started by remember { mutableStateOf(false) }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    var shared by remember { mutableStateOf(false) }
    val pendingScroll = remember { doubleArrayOf(0.0) }
    val scrollJob = remember { arrayOfNulls<Job>(1) }

    suspend fun perform(
        updateAddress: Boolean = true,
        showLoading: Boolean = true,
        action: () -> BrowserSnapshot,
    ) {
        mutex.withLock {
            if (showLoading) loading = true
            try {
                val snapshot = withContext(Dispatchers.IO) { action() }
                snapshot.imageBytes?.let { bytes ->
                    val decoded = withContext(Dispatchers.Default) { decodeImageBytes(bytes) }
                    if (decoded != null) bitmap = decoded
                }
                pageUrl = snapshot.url
                pageTitle = snapshot.title
                if (updateAddress) {
                    address = if (snapshot.url.isBlank() || snapshot.url == "about:blank") "" else snapshot.url
                }
                error = snapshot.error
            } catch (t: Throwable) {
                error = t.message?.takeIf { it.isNotBlank() } ?: "内置浏览器操作失败"
            } finally {
                if (showLoading) loading = false
            }
        }
    }

    fun go(action: () -> BrowserSnapshot) {
        if (!started) return
        scope.launch { perform { action() } }
    }

    fun retry() {
        scope.launch {
            if (!started) {
                if (!browser.supported) {
                    error = "未找到可用的 Chromium 浏览器（Edge / Chrome），无法启动内置浏览器"
                    return@launch
                }
                perform { browser.start(900, 700) }
                started = error == null
            } else {
                perform { browser.reload() }
            }
        }
    }

    LaunchedEffect(Unit) {
        if (!browser.supported) {
            loading = false
            error = "未找到可用的 Chromium 浏览器（Edge / Chrome），无法启动内置浏览器"
            return@LaunchedEffect
        }
        var waited = 0
        while (viewport.width <= 0 && waited < 40) {
            delay(20)
            waited++
        }
        val width = viewport.width.takeIf { it > 0 } ?: 900
        val height = viewport.height.takeIf { it > 0 } ?: 700
        perform { browser.start(width, height) }
        started = error == null
    }

    LaunchedEffect(viewport.width, viewport.height, started) {
        if (started && viewport.width > 0 && viewport.height > 0) {
            delay(220)
            perform(updateAddress = false, showLoading = false) {
                browser.resize(viewport.width, viewport.height)
            }
        }
    }

    LaunchedEffect(shared, started) {
        if (shared && started) browser.updates?.collect {
            perform(updateAddress = address == pageUrl || address.isBlank(), showLoading = false) { browser.inspect() }
        }
    }

    DisposableEffect(Unit) {
        onDispose { browser.close() }
    }

    Column(modifier.fillMaxSize().background(colors.surfaceContainerLow)) {
        Row(
            Modifier.fillMaxWidth().height(36.dp).padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (browser.updates != null) StudioButton(if (shared) "切回个人" else "查看智能体", onClick = {
                if (started && !loading) scope.launch {
                    val target = !shared
                    bitmap = null
                    perform {
                        browser.followAgent(target)
                        browser.start(viewport.width.coerceAtLeast(320), viewport.height.coerceAtLeast(240))
                    }
                    shared = target
                }
            }, compact = true)
            Spacer(Modifier.width(7.dp))
            Text(
                if (shared) "智能体可读写" else "个人浏览器",
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium,
                color = colors.onSurfaceVariant,
            )
            if (pageTitle.isNotBlank()) {
                Spacer(Modifier.width(8.dp))
                Text(
                    "·  $pageTitle",
                    fontSize = 11.sp,
                    color = colors.onSurfaceVariant.copy(alpha = 0.72f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            } else {
                Spacer(Modifier.weight(1f))
            }
            if (loading) {
                Text("加载中…", fontSize = 10.5.sp, color = colors.onSurfaceVariant.copy(alpha = 0.7f))
                Spacer(Modifier.width(4.dp))
            }
            if (started && !loading) StudioButton("引用正文", onClick = {
                scope.launch {
                    mutex.withLock {
                        loading = true
                        try {
                            val text = withContext(Dispatchers.IO) { browser.pageText() }
                            if (text.isBlank()) error = "当前网页没有可引用的正文"
                            else {
                                error = null
                                onQuote("【网页资料，正文最多 8000 字符】\n$text")
                            }
                        } catch (ce: kotlinx.coroutines.CancellationException) {
                            throw ce
                        } catch (failure: Exception) {
                            error = failure.message ?: "网页正文读取失败"
                        } finally {
                            loading = false
                        }
                    }
                }
            }, compact = true)
            StudioIconButton(AppIcons.Close, "关闭内置浏览器", onClick = onClose, size = 26.dp)
        }

        Row(
            Modifier.fillMaxWidth().height(38.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StudioIconButton(AppIcons.Back, "后退", onClick = { go { browser.back() } }, size = 28.dp)
            StudioIconButton(AppIcons.Forward, "前进", onClick = { go { browser.forward() } }, size = 28.dp)
            StudioIconButton(AppIcons.Refresh, "刷新", onClick = { go { browser.reload() } }, size = 28.dp)
            Spacer(Modifier.width(4.dp))
            Row(
                Modifier.weight(1f).height(30.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(colors.surfaceContainerLowest)
                    .border(1.dp, colors.outlineVariant.copy(alpha = 0.85f), RoundedCornerShape(8.dp))
                    .padding(start = 9.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicTextField(
                    value = address,
                    onValueChange = { address = it },
                    modifier = Modifier.weight(1f).onPreviewKeyEvent { e ->
                        if (e.type == KeyEventType.KeyDown && e.key == Key.Enter) {
                            val target = address.trim()
                            if (target.isNotEmpty() && started) {
                                scope.launch { perform { browser.navigate(target) } }
                            }
                            true
                        } else false
                    },
                    singleLine = true,
                    enabled = started,
                    textStyle = TextStyle(
                        fontSize = 11.5.sp,
                        fontFamily = appMonoFont(),
                        color = colors.onSurface.copy(alpha = if (started) 0.92f else 0.45f),
                    ),
                    cursorBrush = SolidColor(colors.primary),
                    decorationBox = { inner ->
                        Box(contentAlignment = Alignment.CenterStart) {
                            if (address.isEmpty()) {
                                Text(
                                    if (started) "输入网址或 localhost:端口，Enter 打开" else "内置浏览器未启动",
                                    fontSize = 11.5.sp,
                                    fontFamily = appMonoFont(),
                                    color = colors.onSurfaceVariant.copy(alpha = 0.55f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            inner()
                        }
                    },
                )
                if (address.isNotEmpty()) {
                    StudioIconButton(AppIcons.Close, "清空地址", onClick = { address = "" }, size = 24.dp)
                }
            }
        }

        Box(
            Modifier.weight(1f).fillMaxWidth()
                .background(colors.surfaceContainerLowest)
                .onSizeChanged { size ->
                    if (size.width > 0 && size.height > 0) viewport = size
                }
        ) {
            val currentBitmap = bitmap
            if (currentBitmap != null && started) {
                Image(
                    bitmap = currentBitmap,
                    contentDescription = pageTitle.ifBlank { "浏览器页面" },
                    contentScale = ContentScale.FillBounds,
                    modifier = Modifier.fillMaxSize()
                        .pointerInput(Unit) {
                            detectTapGestures { offset ->
                                if (started && !loading) {
                                    scope.launch {
                                        perform {
                                            browser.click(offset.x.toInt().coerceAtLeast(0), offset.y.toInt().coerceAtLeast(0))
                                        }
                                    }
                                }
                            }
                        }
                        .pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    if (event.type == PointerEventType.Scroll) {
                                        val change = event.changes.firstOrNull() ?: continue
                                        val dy = change.scrollDelta.y
                                        if (dy != 0f) {
                                            change.consume()
                                            if (started) {
                                                pendingScroll[0] += dy * 90.0
                                                val px = change.position.x.toInt().coerceAtLeast(0)
                                                val py = change.position.y.toInt().coerceAtLeast(0)
                                                scrollJob[0]?.cancel()
                                                scrollJob[0] = scope.launch {
                                                    delay(120)
                                                    val delta = pendingScroll[0]
                                                    pendingScroll[0] = 0.0
                                                    if (delta != 0.0) {
                                                        perform(updateAddress = false, showLoading = false) {
                                                            browser.scroll(px, py, delta)
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        },
                )
            } else if (!started && loading) {
                Column(
                    Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text("正在启动内置浏览器…", fontSize = 12.sp, color = colors.onSurfaceVariant)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "使用本机 Edge / Chrome 无头模式",
                        fontSize = 10.5.sp,
                        color = colors.onSurfaceVariant.copy(alpha = 0.65f),
                    )
                }
            }

            if (pageUrl.isBlank() || pageUrl == "about:blank") {
                if (started && !loading) {
                    Column(
                        Modifier.align(Alignment.Center).padding(horizontal = 28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text("在侧栏中预览网页", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "在上方输入 localhost 地址或任意网址，按 Enter 打开。点击页面元素、滚轮浏览，与对话对照查看。",
                            fontSize = 11.5.sp,
                            lineHeight = 17.sp,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }
            }

            error?.let { message ->
                Row(
                    Modifier.align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(colors.errorContainer.copy(alpha = 0.5f))
                        .border(1.dp, colors.error.copy(alpha = 0.25f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        message,
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        color = colors.onErrorContainer,
                        modifier = Modifier.weight(1f),
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "重试",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.primary,
                        modifier = Modifier.clip(RoundedCornerShape(4.dp)).clickable { retry() }
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                    )
                }
            }
        }
    }
}