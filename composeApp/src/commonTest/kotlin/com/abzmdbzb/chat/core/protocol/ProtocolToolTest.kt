package com.abzmdbzb.chat.core.protocol

import com.abzmdbzb.chat.core.model.KeyConfig
import com.abzmdbzb.chat.core.model.ProviderConfig
import com.abzmdbzb.chat.core.model.ProtocolType
import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.Role
import com.abzmdbzb.chat.model.ToolCallItem
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ProtocolToolTest {
    private val key = KeyConfig(id = "k1", apiKey = "sk-test")
    private fun provider(type: ProtocolType) = ProviderConfig(
        id = "p1", name = "test", protocol = type, baseUrl = "https://api.example.com/v1",
        keys = listOf(key),
    )

    private val calcSchema = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("expression") { put("type", "string") }
        }
    }
    private val calcTool = ToolSpec("calculator", "计算表达式", calcSchema)

    private val history = listOf(
        ChatMessage(role = Role.USER, content = "帮我算 1+2"),
        ChatMessage(
            role = Role.ASSISTANT,
            content = "我来算一下",
            toolCalls = listOf(ToolCallItem(id = "call_1", name = "calculator", arguments = """{"expression":"1+2"}""")),
        ),
        ChatMessage(role = Role.TOOL, content = "1+2 = 3", toolCallId = "call_1", toolName = "calculator"),
    )

    private fun JsonObject.messages(): JsonArray = this["messages"]!!.jsonArray

    @Test
    fun openAiRequestIncludesToolsAssistantToolCallsAndToolResult() {
        val req = ProtocolTranslator.buildChatRequest(
            provider(ProtocolType.OPENAI), key, "gpt-test", history, tools = listOf(calcTool),
        )
        val body = Json.parseToJsonElement(req.body).jsonObject
        val tools = body["tools"]!!.jsonArray
        assertEquals(1, tools.size)
        val fn = tools[0].jsonObject["function"]!!.jsonObject
        assertEquals("calculator", fn["name"]!!.jsonPrimitive.content)
        assertEquals("计算表达式", fn["description"]!!.jsonPrimitive.content)
        assertEquals("object", fn["parameters"]!!.jsonObject["type"]!!.jsonPrimitive.content)

        val msgs = body.messages()
        assertEquals("user", msgs[0].jsonObject["role"]!!.jsonPrimitive.content)
        val assistant = msgs[1].jsonObject
        assertEquals("assistant", assistant["role"]!!.jsonPrimitive.content)
        val tc = assistant["tool_calls"]!!.jsonArray[0].jsonObject
        assertEquals("call_1", tc["id"]!!.jsonPrimitive.content)
        assertEquals("function", tc["type"]!!.jsonPrimitive.content)
        assertEquals("calculator", tc["function"]!!.jsonObject["name"]!!.jsonPrimitive.content)
        val toolMsg = msgs[2].jsonObject
        assertEquals("tool", toolMsg["role"]!!.jsonPrimitive.content)
        assertEquals("call_1", toolMsg["tool_call_id"]!!.jsonPrimitive.content)
        assertEquals("1+2 = 3", toolMsg["content"]!!.jsonPrimitive.content)
    }

    @Test
    fun openAiStreamParsesToolCallFragments() {
        val state = StreamParseState()
        val d1 = ProtocolTranslator.parseStreamLine(
            ProtocolType.OPENAI,
            """data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_1","type":"function","function":{"name":"calculator","arguments":"{\"expression\":"}}]},"finish_reason":null}]}""",
            state,
        )
        val d2 = ProtocolTranslator.parseStreamLine(
            ProtocolType.OPENAI,
            """data: {"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"\"1+2\"}"}}]},"finish_reason":null}]}""",
            state,
        )
        val d3 = ProtocolTranslator.parseStreamLine(
            ProtocolType.OPENAI,
            """data: {"choices":[{"delta":{},"finish_reason":"tool_calls"}]}""",
            state,
        )
        val deltas = (d1 + d2 + d3).flatMap { it.toolCalls }
        assertEquals("call_1", deltas.first().id)
        assertEquals("calculator", deltas.map { it.name }.joinToString(""))
        assertEquals("""{"expression":"1+2"}""", deltas.joinToString("") { it.arguments })
        assertEquals("tool_calls", (d1 + d2 + d3).last().finishReason)
    }

    @Test
    fun anthropicRequestUsesToolBlocksAndGroupsToolResults() {
        val req = ProtocolTranslator.buildChatRequest(
            provider(ProtocolType.ANTHROPIC), key, "claude-test", history + ChatMessage(
                role = Role.TOOL, content = "second", toolCallId = "call_2", toolName = "calc",
            ), tools = listOf(calcTool),
        )
        val body = Json.parseToJsonElement(req.body).jsonObject
        val tools = body["tools"]!!.jsonArray
        assertEquals("calculator", tools[0].jsonObject["name"]!!.jsonPrimitive.content)
        assertTrue("input_schema" in tools[0].jsonObject)
        val msgs = body.messages()
        assertEquals(3, msgs.size)
        val assistant = msgs[1].jsonObject
        val blocks = assistant["content"]!!.jsonArray
        assertEquals("text", blocks[0].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("tool_use", blocks[1].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("call_1", blocks[1].jsonObject["id"]!!.jsonPrimitive.content)
        assertEquals("1+2", blocks[1].jsonObject["input"]!!.jsonObject["expression"]!!.jsonPrimitive.content)
        // 两条 tool 结果合并进同一条 user 消息
        val user = msgs[2].jsonObject
        assertEquals("user", user["role"]!!.jsonPrimitive.content)
        val results = user["content"]!!.jsonArray
        assertEquals(2, results.size)
        assertEquals("tool_result", results[0].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("call_1", results[0].jsonObject["tool_use_id"]!!.jsonPrimitive.content)
        assertEquals("call_2", results[1].jsonObject["tool_use_id"]!!.jsonPrimitive.content)
    }

    @Test
    fun anthropicStreamParsesToolUseBlocks() {
        val state = StreamParseState()
        val start = ProtocolTranslator.parseStreamLine(
            ProtocolType.ANTHROPIC,
            """data: {"type":"content_block_start","index":1,"content_block":{"type":"tool_use","id":"toolu_1","name":"calculator","input":{}}}""",
            state,
        )
        val frag1 = ProtocolTranslator.parseStreamLine(
            ProtocolType.ANTHROPIC,
            """data: {"type":"content_block_delta","index":1,"delta":{"type":"input_json_delta","partial_json":"{\"expression\":"}}""",
            state,
        )
        val frag2 = ProtocolTranslator.parseStreamLine(
            ProtocolType.ANTHROPIC,
            """data: {"type":"content_block_delta","index":1,"delta":{"type":"input_json_delta","partial_json":"\"1+2\"}"}}""",
            state,
        )
        val stop = ProtocolTranslator.parseStreamLine(
            ProtocolType.ANTHROPIC,
            """data: {"type":"message_delta","delta":{"stop_reason":"tool_use"},"usage":{"output_tokens":10}}""",
            state,
        )
        val all = (start + frag1 + frag2).flatMap { it.toolCalls }
        assertEquals(1, all[0].index)
        assertEquals("toolu_1", all[0].id)
        assertEquals("calculator", all[0].name)
        assertEquals("""{"expression":"1+2"}""", all.joinToString("") { it.arguments })
        assertEquals("tool_calls", stop.last().finishReason)
    }

    @Test
    fun geminiRequestAndStreamSupportFunctionCalls() {
        val req = ProtocolTranslator.buildChatRequest(
            provider(ProtocolType.GEMINI), key, "gemini-test", history, tools = listOf(calcTool),
        )
        val body = Json.parseToJsonElement(req.body).jsonObject
        val decls = body["tools"]!!.jsonArray[0].jsonObject["functionDeclarations"]!!.jsonArray
        assertEquals("calculator", decls[0].jsonObject["name"]!!.jsonPrimitive.content)
        val contents = body["contents"]!!.jsonArray
        val modelTurn = contents[1].jsonObject
        assertEquals("model", modelTurn["role"]!!.jsonPrimitive.content)
        val parts = modelTurn["parts"]!!.jsonArray
        val fc = parts[1].jsonObject["functionCall"]!!.jsonObject
        assertEquals("calculator", fc["name"]!!.jsonPrimitive.content)
        assertEquals("1+2", fc["args"]!!.jsonObject["expression"]!!.jsonPrimitive.content)
        val toolTurn = contents[2].jsonObject
        assertEquals("user", toolTurn["role"]!!.jsonPrimitive.content)
        val fr = toolTurn["parts"]!!.jsonArray[0].jsonObject["functionResponse"]!!.jsonObject
        assertEquals("calculator", fr["name"]!!.jsonPrimitive.content)
        assertEquals("1+2 = 3", fr["response"]!!.jsonObject["result"]!!.jsonPrimitive.content)

        val state = StreamParseState()
        val delta = ProtocolTranslator.parseStreamLine(
            ProtocolType.GEMINI,
            """data: {"candidates":[{"content":{"parts":[{"functionCall":{"name":"calculator","args":{"expression":"2*3"}}}]},"finishReason":"STOP"}]}""",
            state,
        )
        val call = delta.flatMap { it.toolCalls }.single()
        assertEquals("calculator", call.name)
        assertEquals("""{"expression":"2*3"}""", call.arguments)
        assertEquals("call_0", call.id)
    }

    @Test
    fun ollamaRequestAndStreamSupportToolCalls() {
        val req = ProtocolTranslator.buildChatRequest(
            provider(ProtocolType.OLLAMA), key, "llama-test", history, tools = listOf(calcTool),
        )
        val body = Json.parseToJsonElement(req.body).jsonObject
        assertEquals("calculator", body["tools"]!!.jsonArray[0].jsonObject["function"]!!.jsonObject["name"]!!.jsonPrimitive.content)
        val msgs = body.messages()
        assertTrue(msgs[1].jsonObject["tool_calls"]!!.jsonArray[0].jsonObject["function"]!!.jsonObject["arguments"] is JsonObject)
        assertEquals("calculator", msgs[2].jsonObject["tool_name"]!!.jsonPrimitive.content)

        val state = StreamParseState()
        val delta = ProtocolTranslator.parseStreamLine(
            ProtocolType.OLLAMA,
            """{"message":{"role":"assistant","content":"","tool_calls":[{"function":{"name":"calculator","arguments":{"expression":"3+4"}}}]},"done":false}""",
            state,
        )
        val call = delta.flatMap { it.toolCalls }.single()
        assertEquals("calculator", call.name)
        assertEquals("""{"expression":"3+4"}""", call.arguments)
        assertFalse(state.finished)
    }
}