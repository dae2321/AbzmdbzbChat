package com.abzmdbzb.chat.ui

import com.abzmdbzb.chat.core.kernel.Context
import com.abzmdbzb.chat.core.kernel.FunctionPlugin
import com.abzmdbzb.chat.core.kernel.Plugin

/**
 * 内置 UI 插件：页面注册表 + 对话页 + 设置页（连接网关 / 通用 / MCP / Skill / 插件）。
 * 网关后台属于 Ubuntu 服务端程序，客户端不再注册 ui.admin 页面。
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
        name = "ui.admin.plugins",
        inject = listOf("ui.pages"),
    ) { ctx, _ ->
        registerSettingsPage(ctx)
    },
)

/** 设置页独立于对话页：连接网关 / 通用 / MCP / Skill / 插件，对齐 Codex 的信息架构。 */
private fun registerSettingsPage(ctx: Context) {
    val registry = ctx.require<PageRegistry>("ui.pages")
    val dispose = registry.registerRoot(
        RootPage(id = "settings", title = "设置", order = 20) { controller -> SettingsScreen(controller) }
    )
    ctx.onDispose("root:settings") { dispose() }
}