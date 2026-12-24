package com.abzmdbzb.chat.core.plugin

import com.abzmdbzb.chat.core.catalog.ModelCatalog
import com.abzmdbzb.chat.core.engine.GatewayEngine
import com.abzmdbzb.chat.core.kernel.FunctionPlugin
import com.abzmdbzb.chat.core.kernel.Plugin
import com.abzmdbzb.chat.core.net.HttpTransport
import com.abzmdbzb.chat.core.net.createHttpTransport
import com.abzmdbzb.chat.core.protocol.DefaultProtocolAdapter
import com.abzmdbzb.chat.core.protocol.ProtocolAdapter
import com.abzmdbzb.chat.core.scheduler.SurgeScheduler
import com.abzmdbzb.chat.core.store.ConfigStore
import com.abzmdbzb.chat.core.store.ConversationStore
import com.abzmdbzb.chat.core.tools.AgentWorkspace
import com.abzmdbzb.chat.core.tools.BuiltinTools
import com.abzmdbzb.chat.core.tools.ToolRegistry
import com.abzmdbzb.chat.core.tools.platformToolDefs

// ---------------------------------------------------------------------------
// 服务对象（插件之间通过服务名协作）
// ---------------------------------------------------------------------------

class StorageService(
    val configStore: ConfigStore,
    val conversationStore: ConversationStore,
    val catalog: ModelCatalog,
)

class HttpService(val transport: HttpTransport)

class SchedulerService(val scheduler: SurgeScheduler)

class ModelsService(val adapter: ProtocolAdapter)

class EngineService(val engine: GatewayEngine)

// ---------------------------------------------------------------------------
// 内置核心插件（网关 / 模型 / 工具链路）
// ---------------------------------------------------------------------------

fun builtinCorePlugins(includeGateway: Boolean = true): List<Plugin> {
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
                catalog = ModelCatalog(),
            ),
        )
    }
    plugins += FunctionPlugin(
        name = "core.http",
        provides = listOf("http"),
    ) { ctx, _ ->
        ctx.provide("http", HttpService(createHttpTransport()))
    }
    plugins += FunctionPlugin(
        name = "core.scheduler",
        provides = listOf("scheduler"),
    ) { ctx, _ ->
        ctx.provide("scheduler", SchedulerService(SurgeScheduler()))
    }
    plugins += FunctionPlugin(
        name = "core.models",
        provides = listOf("models"),
    ) { ctx, _ ->
        // 协议适配器：OpenAI / Anthropic / Gemini / Ollama
        ctx.provide("models", ModelsService(DefaultProtocolAdapter))
    }
    if (includeGateway) {
        plugins += FunctionPlugin(
            name = "core.gateway",
            inject = listOf("http", "scheduler", "models"),
            provides = listOf("engine"),
        ) { ctx, _ ->
            val http = ctx.require<HttpService>("http")
            val scheduler = ctx.require<SchedulerService>("scheduler")
            val models = ctx.require<ModelsService>("models")
            val engine = GatewayEngine(
                transport = http.transport,
                scheduler = scheduler.scheduler,
                protocols = models.adapter,
            )
            ctx.provide("engine", EngineService(engine))
        }
    }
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
        val tools = BuiltinTools.all + platformToolDefs { AgentWorkspace.root }
        for (tool in tools) {
            val dispose = registry.register(tool)
            ctx.onDispose("tool:${tool.name}") { dispose() }
        }
    }
    return plugins
}