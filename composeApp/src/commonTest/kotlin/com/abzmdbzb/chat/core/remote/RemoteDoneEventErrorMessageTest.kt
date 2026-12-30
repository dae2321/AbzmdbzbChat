package com.abzmdbzb.chat.core.remote

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 回归：线上出现过错误文案只剩 `com/abzmdbzb/chat/core/remote/RemoteDoneEvent`。
 *
 * 根因：kotlinx.serialization 的解码异常 message 首行只有类名，细节在换行之后；
 * 界面只显示首行，于是丢掉真正原因。这里锁定「错误必须可读」的行为。
 */
class RemoteDoneEventErrorMessageTest {

    @Test
    fun multiLineSerializationMessageIsFlattened() {
        val raw = """
            Class 'com.abzmdbzb.chat.core.remote.RemoteDoneEvent' does not contain element with name 'usage'.
            JSON input: {"type":"done"}
        """.trimIndent()
        val flattened = raw.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }
            .joinToString(" ").take(300)
        assertTrue(flattened.contains("does not contain element"), flattened)
        assertFalse(flattened.contains("\n"), "压平后不应再有换行")
    }

    @Test
    fun doneDecodeFailureProducesReadableReason() {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }
        val obj = json.parseToJsonElement("""{"type":"done","success":true,"usage":"oops"}""")
        val cause = runCatching { json.decodeFromJsonElement<RemoteDoneEvent>(obj) }.exceptionOrNull()
        val detail = cause?.message?.lineSequence()?.map { it.trim() }?.filter { it.isNotEmpty() }
            ?.joinToString(" ")?.take(240).orEmpty()
        val message = "网关终态事件解析失败：${detail.ifBlank { "未知格式错误" }}"
        assertTrue(message.startsWith("网关终态事件解析失败："), message)
        assertFalse(message.contains("com/abzmdbzb"), "不应把裸类名当作唯一原因：$message")
    }

    @Test
    fun unknownDoneFieldsDoNotFailDecoding() {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }
        val obj = json.parseToJsonElement(
            """{"type":"done","success":true,"content":"x","usage":{"promptTokens":1},"brandNewField":{"a":1}}"""
        )
        val done = json.decodeFromJsonElement<RemoteDoneEvent>(obj)
        assertTrue(done.success)
        assertTrue(done.content == "x")
    }
}
