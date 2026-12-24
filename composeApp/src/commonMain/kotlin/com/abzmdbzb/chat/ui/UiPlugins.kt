package com.abzmdbzb.chat.ui

import com.abzmdbzb.chat.core.kernel.Context
import com.abzmdbzb.chat.core.kernel.FunctionPlugin
import com.abzmdbzb.chat.core.kernel.Plugin

/**
 * 内置 UI 插件：页面注册表 + 对话页 + 管理后台页 + 插件管理 Tab。
 * 页面通过 `ui.pages` 服务注册，卸载插件即移除页面。
 */
fun builtinUiPlugins(): List<Plugin> = listOf(
    FunctionPlugin(
        name = "ui.pages",
        provides = listOf("ui.pages"),
    ) { ctx, _ ->
        ctx.provide("ui.pages", PageRegistry())
    },

    FunctionPlugin(
        name = "ui.chat",
        inject = listOf("ui.pages"),
    ) { ctx, _ ->
        val registry = ctx.require<PageRegistry>("ui.pages")
        val dispose = registry.registerRoot(
            RootPage(id = "chat", title = "对话", order = 0) { controller -> ChatScreen(controller) }
        )
        ctx.onDispose("root:chat") { dispose() }
    },

    FunctionPlugin(
        name = "ui.admin",
        inject = listOf("ui.pages"),
    ) { ctx, _ ->
        val registry = ctx.require<PageRegistry>("ui.pages")
        val dispose = registry.registerRoot(
            RootPage(id = "admin", title = "网关后台", order = 10) { controller -> AdminScreen(controller) }
        )
        ctx.onDispose("root:admin") { dispose() }
    },

    FunctionPlugin(
        name = "ui.admin.plugins",
        inject = listOf("ui.pages"),
    ) { ctx, _ ->
        registerPluginsAdminTab(ctx)
    },
)

private fun registerPluginsAdminTab(ctx: Context) {
    val registry = ctx.require<PageRegistry>("ui.pages")
    val dispose = registry.registerAdminTab(
        AdminTabEntry(id = "plugins", title = "插件", order = 90) { controller -> PluginsTab(controller) }
    )
    ctx.onDispose("adminTab:plugins") { dispose() }
}