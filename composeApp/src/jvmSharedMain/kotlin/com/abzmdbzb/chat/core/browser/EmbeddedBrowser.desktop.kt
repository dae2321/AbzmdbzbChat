package com.abzmdbzb.chat.core.browser

import com.abzmdbzb.chat.core.tools.BrowserException
import com.abzmdbzb.chat.core.tools.BrowserTools
import com.abzmdbzb.chat.core.tools.BrowserSession
import com.abzmdbzb.chat.core.tools.findBrowserExecutable

/** 桌面端内置浏览器：独立的无头 Chromium 会话，仅服务侧栏面板，不与 Agent 浏览器会话抢占配置目录。 */
class JvmEmbeddedBrowser : EmbeddedBrowser {
    private var shared = false
    override val updates get() = BrowserTools.revision
    @Synchronized
    override fun followAgent(enabled: Boolean) { shared = enabled }
    @Synchronized
    override fun inspect() = withSession { snapshot(it) }

    @Synchronized
    override fun pageText(): String {
        fun read(active: BrowserSession): String =
            active.evaluate("(document.querySelector('main') || document.body)?.innerText?.slice(0, 8000) || ''", 5000).trim()
        return if (shared) BrowserTools.panel(::read) else session?.let(::read).orEmpty()
    }
    private var session: BrowserSession? = null
    private var closingThread: Thread? = null

    init {
        runCatching {
            Runtime.getRuntime().addShutdownHook(Thread({
                runCatching { session?.close() }
                session = null
            }, "abz-embedded-browser-shutdown"))
        }
    }

    override val supported: Boolean get() = findBrowserExecutable() != null

    @Synchronized
    override fun start(width: Int, height: Int): BrowserSnapshot {
        if (shared) return resize(width, height)
        closingThread?.let { old ->
            if (old.isAlive) runCatching { old.join(3_000) }
            closingThread = null
        }
        val active = session ?: run {
            val created = BrowserSession.launch(visible = false, profileSubdir = "browser-panel-profile")
            session = created
            created
        }
        active.setViewport(width, height)
        return snapshot(active)
    }

    @Synchronized
    override fun navigate(rawUrl: String): BrowserSnapshot = withSession { s ->
        s.navigate(rawUrl, budgetMs = 12_000, quietMaxMs = 3_000)
        snapshot(s)
    }

    @Synchronized
    override fun back(): BrowserSnapshot = withSession { s ->
        s.goBack()
        snapshot(s)
    }

    @Synchronized
    override fun forward(): BrowserSnapshot = withSession { s ->
        s.goForward()
        snapshot(s)
    }

    @Synchronized
    override fun reload(): BrowserSnapshot = withSession { s ->
        s.reload()
        snapshot(s)
    }

    @Synchronized
    override fun resize(width: Int, height: Int): BrowserSnapshot = withSession { s ->
        s.setViewport(width, height)
        snapshot(s)
    }

    @Synchronized
    override fun click(x: Int, y: Int): BrowserSnapshot = withSession { s ->
        s.clickAt(x, y)
        snapshot(s)
    }

    @Synchronized
    override fun scroll(x: Int, y: Int, deltaY: Double): BrowserSnapshot = withSession { s ->
        s.scrollAt(x, y, deltaY)
        snapshot(s)
    }

    @Synchronized
    override fun close() {
        val old = session
        session = null
        if (old != null) {
            closingThread = Thread({ runCatching { old.close() } }, "abz-embedded-browser-close").apply {
                isDaemon = false
                start()
            }
        }
    }

    private fun withSession(block: (BrowserSession) -> BrowserSnapshot): BrowserSnapshot {
        if (shared) return BrowserTools.panel(block)
        val active = session ?: return BrowserSnapshot(error = "内置浏览器尚未启动")
        return try {
            block(active)
        } catch (t: Throwable) {
            val message = when (t) {
                is BrowserException -> t.message
                else -> t.message ?: t::class.simpleName ?: "未知错误"
            }
            snapshot(active, error = message)
        }
    }

    private fun snapshot(active: BrowserSession, error: String? = null): BrowserSnapshot {
        val url = runCatching { active.currentUrl() }.getOrDefault("")
        val title = runCatching { active.currentTitle() }.getOrDefault("")
        val bytes = runCatching { active.captureScreenshotPng() }.getOrNull()
        return BrowserSnapshot(
            url = url.ifBlank { "about:blank" },
            title = title,
            imageBytes = bytes,
            error = error ?: if (bytes == null) "浏览器页面截图失败" else null,
        )
    }
}

actual fun createEmbeddedBrowser(): EmbeddedBrowser = JvmEmbeddedBrowser()