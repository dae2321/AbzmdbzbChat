package com.abzmdbzb.chat.core.tools

import kotlinx.serialization.json.JsonObject

/** 工具定义：模型可调用的函数，含名称、描述、参数 JSON Schema 与执行器。 */
data class ToolDef(
    val name: String,
    val description: String,
    val parameters: JsonObject,
    /** 为 true 时每次执行前都需要用户在对话界面确认（写文件、执行命令等有副作用的工具） */
    val requiresApproval: Boolean = false,
    /** 是否只读工具（不修改本地文件、不执行命令、不对网页/外部服务产生副作用）；只读权限模式只提供只读工具 */
    val readOnly: Boolean = !requiresApproval,
    val handler: (JsonObject) -> String,
)

/** 工具注册表服务（服务名 `tools`）。工具本身由插件注册，卸载插件自动注销。 */
class ToolRegistry {
    private val tools = LinkedHashMap<String, ToolDef>()

    fun register(tool: ToolDef): () -> Unit {
        if (tools.containsKey(tool.name)) {
            throw IllegalStateException("工具 ${tool.name} 已注册")
        }
        tools[tool.name] = tool
        return { tools.remove(tool.name) }
    }

    fun unregister(name: String) {
        tools.remove(name)
    }

    fun get(name: String): ToolDef? = tools[name]

    fun list(): List<ToolDef> = tools.values.toList()

    fun execute(name: String, args: JsonObject): Result<String> {
        val tool = tools[name] ?: return Result.failure(IllegalArgumentException("未知工具: $name"))
        return try {
            Result.success(tool.handler(args))
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }
}