package com.abzmdbzb.chat.core.browser

private class UnsupportedEmbeddedBrowser : EmbeddedBrowser {
    override val supported: Boolean = false
    override fun start(width: Int, height: Int): BrowserSnapshot = unsupported()
    override fun navigate(rawUrl: String): BrowserSnapshot = unsupported()
    override fun back(): BrowserSnapshot = unsupported()
    override fun forward(): BrowserSnapshot = unsupported()
    override fun reload(): BrowserSnapshot = unsupported()
    override fun resize(width: Int, height: Int): BrowserSnapshot = unsupported()
    override fun click(x: Int, y: Int): BrowserSnapshot = unsupported()
    override fun scroll(x: Int, y: Int, deltaY: Double): BrowserSnapshot = unsupported()
    override fun close() = Unit
    private fun unsupported() = BrowserSnapshot(error = "当前设备不支持内置浏览器")
}

actual fun createEmbeddedBrowser(): EmbeddedBrowser = UnsupportedEmbeddedBrowser()