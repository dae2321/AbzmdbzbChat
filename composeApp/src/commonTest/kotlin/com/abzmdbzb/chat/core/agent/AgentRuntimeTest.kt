package com.abzmdbzb.chat.core.agent

import com.abzmdbzb.chat.core.engine.GatewayEngine
import com.abzmdbzb.chat.core.model.AgentAccessMode
import com.abzmdbzb.chat.core.model.GatewayConfig
import com.abzmdbzb.chat.core.model.KeyConfig
import com.abzmdbzb.chat.core.model.ProviderConfig
import com.abzmdbzb.chat.core.model.ProtocolType
import com.abzmdbzb.chat.core.net.HttpRequest
import com.abzmdbzb.chat.core.net.HttpResult
import com.abzmdbzb.chat.core.net.HttpTransport
import com.abzmdbzb.chat.core.skill.SkillInfo
import com.abzmdbzb.chat.core.tools.ToolDef
import com.abzmdbzb.chat.core.tools.ToolRegistry
import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.Role
import com.abzmdbzb.chat.model.ToolCallItem
import com.abzmdbzb.chat.model.UsageInfo
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private class ScriptedTransport(script: List<List<String>>) : HttpTransport {
    private val queue = ArrayDeque(script)
    val requests = mutableListOf<HttpRequest>()
    override fun stream(request: HttpRequest): Flow<String> {
        requests.add(request)
        val lines = queue.removeFirstOrNull() ?: error("没有更多脚本化响应（请求数 ${requests.size}）")
        return lines.asFlow()
    }
    override suspend fun execute(request: HttpRequest): HttpResult = error("不应调用 execute")
}

private class FakeAgentSession(private val approve: Boolean = true) : AgentSession {
    var seq = 0
    val assistantIds = mutableListOf<String>()
    val doneCalls = mutableListOf<List<ToolCallItem>>()
    val toolMessages = mutableListOf<ChatMessage>()
    val approvals = mutableListOf<String>()
    val lastContent = mutableListOf<Pair<String, String>>()
    val toolResults = mutableListOf<Pair<String, Boolean>>()

    override suspend fun onAssistantStart(model: String): String {
        val id = "a${seq++}"
        assistantIds.add(id)
        return id
    }
    override suspend fun onAssistantDelta(messageId: String, content: String, reasoning: String, usage: UsageInfo?) {}
    override suspend fun onAssistantDone(
        messageId: String, content: String, reasoning: String, toolCalls: List<ToolCallItem>,
        finishReason: String?, usage: UsageInfo?, error: String?,
    ) {
        doneCalls.add(toolCalls)
        lastContent.add(messageId to content)
    }
    override suspend fun onToolResult(call: ToolCallItem, argsJson: String, result: String, ok: Boolean, durationMs: Long): ChatMessage {
        val msg = ChatMessage(id = "t${seq++}", role = Role.TOOL, content = result, toolCallId = call.id, toolName = call.name, toolArgs = argsJson, toolOk = ok)
        toolMessages.add(msg)
        toolResults.add(result to ok)
        return msg
    }
    override suspend fun requestApproval(tool: ToolDef, args: JsonObject): Boolean {
        approvals.add(tool.name)
        return approve
    }
}

class AgentRuntimeTest {
    private fun testConfig() = GatewayConfig(
        providers = listOf(
            ProviderConfig(
                id = "prov_1", name = "fake", protocol = ProtocolType.OPENAI,
                baseUrl = "https://fake.local/v1",
                keys = listOf(KeyConfig(id = "key_1", apiKey = "sk-test")),
                models = listOf("test-model"),
            )
        ),
        defaultModel = "test-model",
    )

    private fun openAiToolCallChunk(id: String, name: String, args: String, finish: String? = null): String {
        val argJson = escape(args)
        return """data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"$id","type":"function","function":{"name":"$name","arguments":"$argJson"}}]},"finish_reason":${if (finish == null) "null" else "\"$finish\""}}]}"""
    }

    private fun openAiTextChunks(vararg texts: String): List<String> =
        texts.map { t ->
            """data: {"choices":[{"delta":{"content":"${escape(t)}"},"finish_reason":null}]}"""
        } + """data: {"choices":[{"delta":{},"finish_reason":"stop"}]}""" + "data: [DONE]"

    private fun escape(s: String) = s.replace("\\", "\\\\").replace("\"", "\\\"")

    private fun echoTool(registry: ToolRegistry, requiresApproval: Boolean = false): List<Int> {
        val calls = mutableListOf<Int>()
        registry.register(
            ToolDef(
                name = "echo",
                description = "回显文本",
                parameters = buildJsonObject {
                    put("type", "object")
                    putJsonObject("properties") { putJsonObject("text") { put("type", "string") } }
                },
                requiresApproval = requiresApproval,
                handler = { args ->
                    calls.add(1)
                    "tool-output:${args["text"]?.toString()?.trim('"') ?: ""}"
                },
            )
        )
        return calls
    }

    @Test
    fun toolLoopExecutesToolAndFinishes() = runTest {
        val transport = ScriptedTransport(
            listOf(
                listOf(openAiToolCallChunk("call_1", "echo", """{"text":"hello"}""", finish = "tool_calls"), "data: [DONE]"),
                openAiTextChunks("完成：", "hello"),
            )
        )
        val registry = ToolRegistry()
        val calls = echoTool(registry)
        val session = FakeAgentSession()
        val runtime = AgentRuntime(GatewayEngine(transport), registry)
        val result = runtime.run(
            testConfig(), "test-model",
            listOf(ChatMessage(role = Role.USER, content = "请回显 hello")),
            registry.list(), session,
        )

        assertTrue(result.success, "Agent 应成功结束: ${result.error}")
        assertEquals("完成：hello", result.content)
        assertEquals(2, result.steps)
        assertEquals(1, result.toolRuns)
        assertEquals(1, calls.size)
        assertEquals(2, session.assistantIds.size)
        assertEquals(1, session.doneCalls[0].size)
        assertEquals("echo", session.doneCalls[0][0].name)
        assertEquals(0, session.doneCalls[1].size)
        assertEquals("tool-output:hello", session.toolResults[0].first)
        assertTrue(session.toolResults[0].second)

        // 第二次请求应带上工具结果，且两次请求都声明了 tools
        assertEquals(2, transport.requests.size)
        assertTrue(transport.requests[0].body!!.contains("\"tools\""))
        val secondBody = transport.requests[1].body!!
        assertTrue(secondBody.contains("\"role\":\"tool\""), "第二次请求缺少 tool 消息: $secondBody")
        assertTrue(secondBody.contains("\"tool_call_id\":\"call_1\""))
        assertTrue(secondBody.contains("tool-output:hello"))
        assertTrue(secondBody.contains("\"tool_calls\""))
        // 系统提示词包含工作目录与可用工具说明
        assertTrue(secondBody.contains("echo"))
    }

    @Test
    fun approvalDeniedSkipsToolExecution() = runTest {
        val transport = ScriptedTransport(
            listOf(
                listOf(openAiToolCallChunk("call_9", "echo", """{"text":"x"}""", finish = "tool_calls"), "data: [DONE]"),
                openAiTextChunks("好的，不执行"),
            )
        )
        val registry = ToolRegistry()
        val calls = echoTool(registry, requiresApproval = true)
        val session = FakeAgentSession(approve = false)
        val runtime = AgentRuntime(GatewayEngine(transport), registry)
        val result = runtime.run(
            testConfig(), "test-model",
            listOf(ChatMessage(role = Role.USER, content = "执行")),
            registry.list(), session,
        )
        assertTrue(result.success)
        assertEquals(listOf("echo"), session.approvals)
        assertEquals(0, calls.size, "被拒绝的工具不应执行")
        assertFalse(session.toolResults[0].second)
        assertTrue(session.toolResults[0].first.contains("用户拒绝"))
        assertTrue(transport.requests[1].body!!.contains("用户拒绝"))
    }

    @Test
    fun approvalGrantedExecutesTool() = runTest {
        val transport = ScriptedTransport(
            listOf(
                listOf(openAiToolCallChunk("call_2", "echo", """{"text":"ok"}""", finish = "tool_calls"), "data: [DONE]"),
                openAiTextChunks("done"),
            )
        )
        val registry = ToolRegistry()
        val calls = echoTool(registry, requiresApproval = true)
        val session = FakeAgentSession(approve = true)
        val runtime = AgentRuntime(GatewayEngine(transport), registry)
        val result = runtime.run(
            testConfig(), "test-model",
            listOf(ChatMessage(role = Role.USER, content = "执行")),
            registry.list(), session,
        )
        assertTrue(result.success)
        assertEquals(1, calls.size)
        assertEquals("tool-output:ok", session.toolResults[0].first)
        assertTrue(session.toolResults[0].second)
    }

    @Test
    fun maxStepsStopsLoop() = runTest {
        val transport = ScriptedTransport(
            listOf(
                listOf(openAiToolCallChunk("call_1", "echo", """{"text":"1"}""", finish = "tool_calls"), "data: [DONE]"),
                listOf(openAiToolCallChunk("call_2", "echo", """{"text":"2"}""", finish = "tool_calls"), "data: [DONE]"),
                openAiTextChunks("不应到达"),
            )
        )
        val registry = ToolRegistry()
        echoTool(registry)
        val session = FakeAgentSession()
        val runtime = AgentRuntime(GatewayEngine(transport), registry, maxSteps = 2)
        val result = runtime.run(
            testConfig(), "test-model",
            listOf(ChatMessage(role = Role.USER, content = "一直调用")),
            registry.list(), session,
        )
        assertFalse(result.success)
        assertTrue(result.error!!.contains("最大工具调用轮数"))
        assertEquals(2, result.steps)
        assertEquals(2, result.toolRuns)
        assertEquals(2, transport.requests.size)
    }

    @Test
    fun autoModeSkipsApprovalAndExecutesTool() = runTest {
        val transport = ScriptedTransport(
            listOf(
                listOf(openAiToolCallChunk("call_1", "echo", """{"text":"auto"}""", finish = "tool_calls"), "data: [DONE]"),
                openAiTextChunks("完成"),
            )
        )
        val registry = ToolRegistry()
        val calls = echoTool(registry, requiresApproval = true)
        val session = FakeAgentSession(approve = false)
        val runtime = AgentRuntime(GatewayEngine(transport), registry)
        val result = runtime.run(
            testConfig(), "test-model",
            listOf(ChatMessage(role = Role.USER, content = "执行")),
            registry.list(), session, accessMode = AgentAccessMode.AUTO,
        )
        assertTrue(result.success, result.error)
        assertTrue(session.approvals.isEmpty(), "自动模式不应请求审批")
        assertEquals(1, calls.size)
        assertEquals("tool-output:auto", session.toolResults[0].first)
        assertTrue(transport.requests[0].body!!.contains("当前权限模式：自动"), transport.requests[0].body!!)
    }

    @Test
    fun readOnlyModeBlocksNonReadOnlyTool() = runTest {
        val transport = ScriptedTransport(
            listOf(
                listOf(openAiToolCallChunk("call_1", "echo", """{"text":"blocked"}""", finish = "tool_calls"), "data: [DONE]"),
                openAiTextChunks("好的，不执行"),
            )
        )
        val registry = ToolRegistry()
        val calls = echoTool(registry, requiresApproval = true)
        val session = FakeAgentSession(approve = true)
        val runtime = AgentRuntime(GatewayEngine(transport), registry)
        val result = runtime.run(
            testConfig(), "test-model",
            listOf(ChatMessage(role = Role.USER, content = "执行")),
            registry.list(), session, accessMode = AgentAccessMode.READ_ONLY,
        )
        assertTrue(result.success, result.error)
        assertEquals(0, calls.size, "只读模式下不应执行有副作用的工具")
        assertTrue(session.approvals.isEmpty())
        assertFalse(session.toolResults[0].second)
        assertTrue(session.toolResults[0].first.contains("只读模式"), session.toolResults[0].first)
        assertTrue(transport.requests[0].body!!.contains("当前权限模式：只读"), transport.requests[0].body!!)
    }

    @Test
    fun skillsAreInjectedIntoSystemPrompt() = runTest {
        val transport = ScriptedTransport(listOf(openAiTextChunks("ok")))
        val registry = ToolRegistry()
        val session = FakeAgentSession()
        val runtime = AgentRuntime(GatewayEngine(transport), registry)
        val skill = SkillInfo(
            name = "code-review",
            description = "审查代码改动并指出风险",
            path = "C:/skills/code-review/SKILL.md",
            dir = "C:/skills/code-review",
            source = "C:/skills",
        )
        val result = runtime.run(
            testConfig(), "test-model",
            listOf(ChatMessage(role = Role.USER, content = "帮我审查")),
            emptyList(), session, listOf(skill),
        )
        assertTrue(result.success, result.error)
        val body = transport.requests[0].body!!
        assertTrue(body.contains("可用技能"), body)
        assertTrue(body.contains("code-review：审查代码改动并指出风险"), body)
        assertTrue(body.contains("load_skill"), body)
    }

    @Test
    fun toolImagesAreForwardedToNextModelRequest() = runTest {
        val transport = ScriptedTransport(
            listOf(
                listOf(openAiToolCallChunk("call_img", "screen", "{}", finish = "tool_calls"), "data: [DONE]"),
                openAiTextChunks("已看到截图"),
            )
        )
        val registry = ToolRegistry()
        registry.register(
            ToolDef(
                name = "screen",
                description = "截图",
                parameters = buildJsonObject { put("type", "object") },
                images = { listOf("QUJDREVGRw==") },
                handler = { "截图已保存：C:/shot.png" },
            )
        )
        val session = FakeAgentSession()
        val runtime = AgentRuntime(GatewayEngine(transport), registry)
        val result = runtime.run(
            testConfig(), "test-model",
            listOf(ChatMessage(role = Role.USER, content = "看一下屏幕")),
            registry.list(), session,
        )
        assertTrue(result.success, result.error)
        assertEquals("已看到截图", result.content)
        val secondBody = transport.requests[1].body!!
        assertTrue(secondBody.contains("\"role\":\"tool\""), secondBody)
        assertTrue(secondBody.contains("截图已保存"), secondBody)
        assertTrue(secondBody.contains("\"type\":\"image_url\""), secondBody)
        assertTrue(secondBody.contains("data:image/png;base64,QUJDREVGRw=="), secondBody)
        // 图片只保留在本次运行的内存消息中，不写入持久化的工具消息
        assertTrue(session.toolMessages[0].imagesBase64.isEmpty())
        // 序列化对话历史时不应包含内联图片字段
        val serialized = Json.encodeToString(ChatMessage.serializer(), session.toolMessages[0])
        assertFalse(serialized.contains("imagesBase64"), serialized)
    }

    @Test
    fun unknownToolReturnsErrorResultInsteadOfCrashing() = runTest {
        val transport = ScriptedTransport(
            listOf(
                listOf(openAiToolCallChunk("call_x", "no_such_tool", "{}", finish = "tool_calls"), "data: [DONE]"),
                openAiTextChunks("抱歉，工具不可用"),
            )
        )
        val registry = ToolRegistry()
        val session = FakeAgentSession()
        val runtime = AgentRuntime(GatewayEngine(transport), registry)
        val result = runtime.run(
            testConfig(), "test-model",
            listOf(ChatMessage(role = Role.USER, content = "试试")),
            listOf(
                ToolDef(
                    name = "other", description = "占位",
                    parameters = buildJsonObject { put("type", "object") },
                    handler = { "x" },
                )
            ),
            session,
        )
        assertTrue(result.success)
        assertFalse(session.toolResults[0].second)
        assertTrue(session.toolResults[0].first.contains("未知工具"))
    }
}