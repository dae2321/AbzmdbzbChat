package com.abzmdbzb.chat.core.index

import com.abzmdbzb.chat.core.tools.ToolDef
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** 只读代码库混合检索工具定义；执行逻辑由 AppController 注入。 */
fun codebaseSearchToolDef(search: (query: String, path: String?, limit: Int) -> String): ToolDef = ToolDef(
    name = "codebase_search",
    description = "在当前工作区代码库中按语义向量与关键词混合检索相关代码片段，返回文件相对路径、行号范围与代码内容。适合按功能、概念、接口名查找实现位置；结果为空或需要全文上下文时再配合 list_dir / read_file。",
    parameters = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("query") {
                put("type", "string")
                put("description", "自然语言功能描述或标识符/关键词组合，例如「用户登录鉴权流程」或「AgentRuntime tool approval」")
            }
            putJsonObject("path") {
                put("type", "string")
                put("description", "可选：仅检索该相对子目录（如 composeApp/src），留空检索整个工作区")
            }
            putJsonObject("limit") {
                put("type", "integer")
                put("minimum", 1)
                put("maximum", 20)
                put("description", "返回的最大代码片段数，默认 8")
            }
        }
        putJsonArray("required") { add(JsonPrimitive("query")) }
    },
    requiresApproval = false,
    readOnly = true,
    handler = { args: JsonObject ->
        val query = (args["query"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull.orEmpty().trim()
        require(query.isNotEmpty()) { "codebase_search 缺少非空 query 参数" }
        val path = (args["path"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        val limit = (args["limit"] as? JsonPrimitive)?.intOrNull?.coerceIn(1, 20) ?: 8
        search(query, path, limit)
    },
)
