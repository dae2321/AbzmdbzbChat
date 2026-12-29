package com.abzmdbzb.chat.core.plugin

import com.abzmdbzb.chat.core.kernel.FunctionPlugin
import com.abzmdbzb.chat.core.kernel.Plugin
import com.abzmdbzb.chat.core.store.ConfigStore
import com.abzmdbzb.chat.core.store.ConversationStore
import com.abzmdbzb.chat.core.tools.AgentWorkspace
import com.abzmdbzb.chat.core.tools.BuiltinTools
import com.abzmdbzb.chat.core.tools.MediaGenerationHost
import com.abzmdbzb.chat.core.tools.ToolRegistry
import com.abzmdbzb.chat.core.tools.platformMediaToolDefs
import com.abzmdbzb.chat.core.tools.platformToolDefs

// ---------------------------------------------------------------------------
// 服务对象（插件之间通过服务名协作）
// ---------------------------------------------------------------------------

class StorageService(
    val configStore: ConfigStore,
    val conversationStore: ConversationStore,
)

fun builtinCorePlugins(
    includeTools: Boolean = true,
    supplementSearch: () -> Boolean = { false },
    mediaGenerationHost: MediaGenerationHost? = null,
    extraTools: List<com.abzmdbzb.chat.core.tools.ToolDef> = emptyList(),
): List<Plugin> {
    val plugins = ArrayList<Plugin>()
    plugins += FunctionPlugin(
        name = "core.storage",
        provides = listOf("storage"),
    ) { ctx, _ ->
        ctx.provide(
            "storage",
            StorageService(
                configStore = ConfigStore(),
                conversationStore = ConversationStore(),
            ),
        )
    }
    if (!includeTools) return plugins
    plugins += FunctionPlugin(
        name = "core.tools",
        provides = listOf("tools"),
    ) { ctx, _ ->
        ctx.provide("tools", ToolRegistry())
    }
    plugins += FunctionPlugin(
        name = "tools.builtin",
        inject = listOf("tools"),
    ) { ctx, _ ->
        val registry = ctx.require<ToolRegistry>("tools")
        val tools = BuiltinTools.all + platformToolDefs(supplementSearch) { AgentWorkspace.effectiveRoot } +
            (mediaGenerationHost?.let { platformMediaToolDefs(it) }.orEmpty()) + extraTools
        for (tool in tools) {
            val dispose = registry.register(tool)
            ctx.onDispose("tool:${tool.name}") { dispose() }
        }
    }
    return plugins
}