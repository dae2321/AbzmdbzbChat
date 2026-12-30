package com.abzmdbzb.chat.core.remote

import com.abzmdbzb.chat.core.model.GatewayConfig
import com.abzmdbzb.chat.core.net.HttpRequest
import com.abzmdbzb.chat.core.net.HttpResult
import com.abzmdbzb.chat.core.net.HttpTransport
import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.Role
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 端到端：终态事件字段漂移时，客户端要给出可读原因，并保留已收到的内容与用量。
 *
 * 线上曾出现错误文本只剩 `com/abzmdbzb/chat/core/remote/RemoteDoneEvent`，
 * 用户完全看不出发生了什么。
 */
class RemoteDoneEventFailureTest {

    private val history = listOf(ChatMessage(role = Role.USER, content = "test"))
    private val seen = mutableListOf<String>()

    private suspend fun run(script: List<String>) = RemoteGatewayClient(object : HttpTransport {
        override fun stream(request: HttpRequest): Flow<String> = flow {
            val requestId = Json.parseToJsonElement(request.body!!).jsonObject["requestId"]
                ?.jsonPrimitive?.content.orEmpty()
            script.forEach { emit(it.replace("REQUEST", requestId)) }
        }

        override suspend fun execute(request: HttpRequest): HttpResult = error("不应发送非流式请求")
    }).chat(GatewayConfig(), "demo", history, onDelta = { seen += it.content })

    @Test
    fun malformedUsageIsToleratedAndContentIsKept() = runTest {
        val result = run(
            listOf(
                """{"type":"delta","content":"A","requestId":"REQUEST","attemptId":"a1","seq":1,"usage":{"promptTokens":222020,"completionTokens":1623,"totalTokens":223643,"reasoningTokens":1466}}""",
                // usage 被上游写成字符串：畸形统计不应毁掉整条回复
                """{"type":"done","success":true,"content":"A","requestId":"REQUEST","attemptId":"a1","seq":2,"usage":"oops"}""",
            )
        )
        assertTrue(result.success, "畸形 usage 不应让整条回复失败：${result.error}")
        assertEquals("A", result.content)
        // usage 从分片回填
        assertEquals(222020, result.usage?.promptTokens)
    }

    @Test
    fun unreadableDoneYieldsReadableErrorAndKeepsContent() = runTest {
        val result = run(
            listOf(
                """{"type":"delta","content":"A","requestId":"REQUEST","attemptId":"a1","seq":1,"usage":{"promptTokens":222020,"completionTokens":1623,"totalTokens":223643,"reasoningTokens":1466}}""",
                // toolCalls 类型坏了：正文类字段非法，必须给出可读原因而不是裸类名
                """{"type":"done","success":true,"content":"A","requestId":"REQUEST","attemptId":"a1","seq":2,"toolCalls":"oops"}""",
            )
        )
        assertFalse(result.success)
        val error = result.error!!
        assertTrue(error.contains("网关终态事件解析失败"), error)
        assertFalse(error.contains("com/abzmdbzb"), "不应只显示裸类名：$error")
        // 已收到的内容与用量都要保留
        assertEquals("A", result.content)
        assertEquals(222020, result.usage?.promptTokens)
    }

    @Test
    fun validDoneStillSucceeds() = runTest {
        val result = run(
            listOf(
                """{"type":"delta","content":"A","requestId":"REQUEST","attemptId":"a1","seq":1}""",
                """{"type":"done","success":true,"content":"A","requestId":"REQUEST","attemptId":"a1","seq":2,"usage":{"promptTokens":10,"completionTokens":2,"totalTokens":12,"cachedTokens":0,"reasoningTokens":1}}""",
            )
        )
        assertTrue(result.success, result.error)
        assertEquals(10, result.usage?.promptTokens)
    }
}
