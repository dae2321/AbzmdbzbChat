package com.abzmdbzb.chat.core.browser

/** 内置浏览器侧栏的一帧页面状态：地址、标题与 PNG 截图。 */
data class BrowserSnapshot(
    val url: String = "about:blank",
    val title: String = "",
    val imageBytes: ByteArray? = null,
    val error: String? = null,
)

/**
 * 桌面端内置浏览器侧栏控制器：复用本机 Chromium 内核浏览器（Edge / Chrome）的无头 CDP 会话，
 * 在侧栏内渲染页面截图并转发点击、滚轮与导航操作。Android 端不支持。
 */
interface EmbeddedBrowser {
    val updates: kotlinx.coroutines.flow.StateFlow<Long>? get() = null
    fun followAgent(enabled: Boolean) {}
    fun inspect(): BrowserSnapshot = BrowserSnapshot()
    fun pageText(): String = ""
    val supported: Boolean
    fun start(width: Int, height: Int): BrowserSnapshot
    fun navigate(rawUrl: String): BrowserSnapshot
    fun back(): BrowserSnapshot
    fun forward(): BrowserSnapshot
    fun reload(): BrowserSnapshot
    fun resize(width: Int, height: Int): BrowserSnapshot
    fun click(x: Int, y: Int): BrowserSnapshot
    fun scroll(x: Int, y: Int, deltaY: Double): BrowserSnapshot
    fun close()
}

expect fun createEmbeddedBrowser(): EmbeddedBrowser