package com.abzmdbzb.chat.core.tools

import com.abzmdbzb.chat.model.ChatMedia
import com.abzmdbzb.chat.model.FileChange
import com.abzmdbzb.chat.model.ToolReceipt
import com.abzmdbzb.chat.model.ToolStatus
import kotlinx.coroutines.CancellationException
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
    /** 执行成功后额外返回给模型查看的图片（base64 编码 PNG），用于截图等需要视觉输入的工具 */
    val images: ((JsonObject) -> List<String>)? = null,
    val handler: (JsonObject) -> String = { "" },
    /** 可选的结构化执行器：需要同时返回文件改动等元信息时优先使用 */
    val richHandler: ((JsonObject) -> ToolOutput)? = null,
)

/** 一次工具执行的完整结果：文本 + 可选的内联图片（base64）、生成的图片/视频与文件改动记录。 */
data class ToolOutput(
    val text: String,
    val imagesBase64: List<String> = emptyList(),
    val fileChanges: List<FileChange> = emptyList(),
    val receipt: ToolReceipt = ToolReceipt(ToolStatus.RETURNED),
    /** 生图/生视频工具产出的媒体，会作为工具消息的一部分展示并随会话保存。 */
    val media: List<ChatMedia> = emptyList(),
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

    fun execute(name: String, args: JsonObject): Result<String> =
        executeOutput(name, args).map { it.text }

    fun executeOutput(name: String, args: JsonObject): Result<ToolOutput> {
        val tool = tools[name] ?: return Result.failure(IllegalArgumentException("未知工具: $name"))
        return executeOutput(tool, args)
    }

    internal fun executeOutput(tool: ToolDef, args: JsonObject): Result<ToolOutput> {
        return try {
            val rich = tool.richHandler
            if (rich != null) {
                val out = rich(args)
                val images = runCatching { tool.images?.invoke(args).orEmpty() }.getOrDefault(emptyList())
                Result.success(out.copy(imagesBase64 = out.imagesBase64 + images))
            } else {
                val text = tool.handler(args)
                val images = runCatching { tool.images?.invoke(args).orEmpty() }.getOrDefault(emptyList())
                Result.success(ToolOutput(text = text, imagesBase64 = images))
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Exception) {
            Result.failure(t)
        }
    }
}
