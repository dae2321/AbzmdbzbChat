package com.abzmdbzb.chat.core.remote

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * done 事件解码的边界情况。
 *
 * 线上出现过错误文本只剩 `com/abzmdbzb/chat/core/remote/RemoteDoneEvent`，
 * 说明 `decodeFromJsonElement<RemoteDoneEvent>` 抛了异常，而异常 message 只有类名。
 * 这里逐个验证可能的失败输入，确保解码要么成功、要么给出可读原因。
 */
class RemoteDoneEventDecodeEdgeTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    private fun decode(raw: String): RemoteDoneEvent = json.decodeFromString<RemoteDoneEvent>(raw)

    @Test
    fun usageWithNullFieldsStillDecodes() {
        val done = decode(
            """{"type":"done","success":true,"usage":{"promptTokens":10,"completionTokens":20,
               "totalTokens":30,"cachedTokens":0,"reasoningTokens":null,"cacheWriteTokens":null}}"""
        )
        assertEquals(10, done.usage?.promptTokens)
    }

    @Test
    fun usageWithExtraUnknownKeysStillDecodes() {
        val done = decode(
            """{"type":"done","success":true,"usage":{"promptTokens":10,"future":true,"nested":{"x":1}}}"""
        )
        assertEquals(10, done.usage?.promptTokens)
    }

    @Test
    fun usageAsStringIsReportedWithReadableMessage() {
        // 上游偶发把 usage 写成字符串或 null 时，必须给出可读错误而不是只有类名。
        val failure = runCatching { decode("""{"type":"done","success":true,"usage":"unknown"}""") }
            .exceptionOrNull()
        assertEquals(true, failure != null, "非法 usage 应解码失败")
        val message = failure?.message.orEmpty()
        assertEquals(true, message.isNotBlank(), "异常应带可读信息，实际为：$message")
        assertEquals(true, message.contains("usage") || message.contains("Json") || message.contains("expected"),
            "异常信息应指向 usage，实际为：$message")
    }
}
