package com.abzmdbzb.chat.core.remote

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 用真实网关返回的 done 事件做解码回归：
 * 字段缺失、类型漂移、多余字段都不能让客户端崩掉。
 */
class RemoteDoneEventDecodeTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    @Test
    fun decodesRealGatewayDoneEvent() {
        val raw = """
            {"type":"done","seq":92,"requestId":"req_diag_done_2","attemptId":"a1","success":true,
             "content":"Hi there!","reasoning":"thinking","finishReason":"stop",
             "usage":{"promptTokens":13,"completionTokens":264,"totalTokens":277,"cachedTokens":0,"reasoningTokens":215},
             "model":"z-ai/glm-5.3-flash","providerName":"NVIDIA NIM","keyLabel":"NIM-033",
             "attempts":1,"resumes":0,"elapsedMs":4354,"toolCalls":[]}
        """.trimIndent()
        val done = json.decodeFromString<RemoteDoneEvent>(raw)
        assertEquals(true, done.success)
        assertEquals("z-ai/glm-5.3-flash", done.model)
        assertEquals(92, done.seq)
        assertEquals(215, done.usage?.reasoningTokens)
        assertEquals(0, done.toolCalls.size)
    }

    @Test
    fun decodesDoneWithToolCalls() {
        val raw = """
            {"type":"done","seq":5,"requestId":"r","attemptId":"a1","success":true,
             "content":"","finishReason":"tool_calls","toolCalls":[
               {"id":"call_1","name":"read_file","arguments":"{\"path\":\"a.txt\"}"}]}
        """.trimIndent()
        val done = json.decodeFromString<RemoteDoneEvent>(raw)
        assertEquals(1, done.toolCalls.size)
        assertEquals("read_file", done.toolCalls.first().name)
    }

    @Test
    fun ignoresUnknownFields() {
        val raw = """{"type":"done","success":true,"futureField":123,"nested":{"a":1}}"""
        val done = json.decodeFromString<RemoteDoneEvent>(raw)
        assertEquals(true, done.success)
    }

    @Test
    fun decodesDoneWithoutUsage() {
        val raw = """{"type":"done","success":true,"content":"x"}"""
        val done = json.decodeFromString<RemoteDoneEvent>(raw)
        assertEquals(null, done.usage)
    }
}
