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

class RemoteGatewayStreamTest {
    private val history = listOf(ChatMessage(role = Role.USER, content = "test"))
    private val seen = mutableListOf<String>()
    private val sent = mutableListOf<HttpRequest>()
    private suspend fun replay(vararg scripts: List<String>, serviceDefaults: Boolean = false) = RemoteGatewayClient(object : HttpTransport {
        override fun stream(request: HttpRequest): Flow<String> = flow {
            val script = scripts[sent.size]
            sent += request
            val requestId = Json.parseToJsonElement(request.body!!).jsonObject["requestId"]?.jsonPrimitive?.content.orEmpty()
            script.forEach {
                if (it == "RESET") throw Exception("stream was reset: INTERNAL_ERROR")
                if (it == "TIMEOUT") throw Exception("timeout")
                if (it == "OFFLINE") throw Exception("Unable to resolve host")
                if (it == "HTTP") throw com.abzmdbzb.chat.core.net.HttpStatusException(429, "busy")
                if (it == "CANCEL") throw kotlinx.coroutines.CancellationException("stop")
                emit(it.replace("REQUEST", requestId))
            }
        }
        override suspend fun execute(request: HttpRequest): HttpResult = error("不应发送非流式请求")
    }, serviceDefaults = serviceDefaults).chat(GatewayConfig(), "demo", history, onDelta = { seen += it.content })

    private val first = """{"type":"delta","content":"A","requestId":"REQUEST","attemptId":"a2","seq":1}"""
    private val last = """{"type":"done","content":"A","success":true,"requestId":"REQUEST","attemptId":"a2","seq":2}"""

    @Test
    fun acceptsOlderGatewayAndNeverExecutesFailedDoneTools() = runTest {
        val older = replay(listOf("""{"content":"A"}""", """{"success":true,"content":"A"}"""))
        assertTrue(older.success)
        sent.clear()
        val failed = replay(listOf("""{"type":"done","success":false,"content":"A","toolCalls":[{"id":"x","name":"write_file","arguments":"{}"}]}"""))
        assertFalse(failed.success)
        assertTrue(failed.toolCalls.isEmpty())
    }

    @Test
    fun rejectsInvalidJsonMissingSequenceCrossAttemptAndUncommittedTools() = runTest {
        val badFrames = listOf(
            listOf(first, "broken", last),
            listOf(first.replace("a2", ""), last),
            listOf(first, last.replace("a2", "")),
            listOf(first.dropLast(1) + ""","finishReason":"length"}""", last),
            listOf(
                first.dropLast(1) + ""","finishReason":"stop"}""",
                first.replace(":1}", ":2}"),
                last.replace(":2}", ":3}").replace("\"A\"", "\"AA\""),
            ),
            listOf(first, last.replace(":2}", ":3}")),
            listOf(first, last.replace("a2", "a1")),
            listOf(first, last.replace("REQUEST", "foreign")),
            listOf(first, last.replace("\"A\"", "\"B\"")),
            listOf(first, """{"type":"done","success":true,"content":"A"}"""),
            listOf("""{"type":"done","success":true,"toolCalls":[{"id":"x","name":"write","arguments":"{}"}]}"""),
            listOf("""{"type":"done","success":true,"content":"incomplete","finishReason":"length"}"""),
        )
        for (frames in badFrames) {
            sent.clear()
            val result = replay(frames)
            assertFalse(result.success, frames.toString())
            assertTrue(result.toolCalls.isEmpty())
            if (frames.first() == first) assertEquals("A", result.content)
        }
    }

    @Test
    fun identicalReplaysAndDuplicateDoneAreHandledOnlyOnce() = runTest {
        val result = replay(listOf(first, first, last, last))
        assertTrue(result.success, result.error)
        assertEquals(listOf("A"), seen)
        assertEquals("A", result.content)
    }


    @Test
    fun resetBeforeFirstByteResumesOnlyTheOriginalToolRequestFromZero() = runTest {
        val done = """{"type":"done","success":true,"requestId":"REQUEST","attemptId":"a2","seq":1,"finishReason":"tool_calls","toolCalls":[{"id":"x","name":"lookup","arguments":"{}"}]}"""
        val result = replay(listOf("RESET"), listOf(done, done))
        assertTrue(result.success, result.error)
        assertEquals("x", result.toolCalls.single().id)
        assertEquals(1, result.resumes)
        assertEquals(2, sent.size)
        assertTrue(sent.all { it.gatewayStream })
        assertTrue(sent[0].url.endsWith("/api/chat"))
        assertTrue(sent[1].url.endsWith("/api/chat/replay"))
        val firstBody = Json.parseToJsonElement(sent.first().body!!).jsonObject
        val secondBody = Json.parseToJsonElement(sent.last().body!!).jsonObject
        assertEquals(setOf("requestId", "resumeKey", "afterSeq"), secondBody.keys)
        assertEquals("0", secondBody.getValue("afterSeq").jsonPrimitive.content)
        assertEquals(firstBody.getValue("requestId"), secondBody["requestId"])
        assertEquals(36, firstBody.getValue("resumeKey").jsonPrimitive.content.length)
        assertEquals(firstBody.getValue("resumeKey"), secondBody["resumeKey"])
    }

    @Test
    fun transportResetAfterValidDoneDoesNotLoseTheAnswer() = runTest {
        val result = replay(listOf(first, last, "RESET"))
        assertTrue(result.success, result.error)
        assertEquals("A", result.content)
        assertEquals(1, sent.size)
    }

    @Test
    fun cancellationAndMalformedFirstFrameNeverTriggerReplay() = runTest {
        kotlin.test.assertFailsWith<kotlinx.coroutines.CancellationException> { replay(listOf("CANCEL")) }
        assertEquals(1, sent.size)
        sent.clear()
        assertFalse(replay(listOf("broken"), listOf(first, last)).success)
        assertEquals(1, sent.size)
    }


    @Test
    fun earlyConnectionFailureAndHttpRejectionsAreNotReplayed() = runTest {
        for (failure in listOf("OFFLINE", "HTTP")) {
            sent.clear()
            val result = replay(listOf(failure), listOf(first, last))
            assertFalse(result.success)
            assertEquals(1, sent.size)
        }
    }

    @Test
    fun resetCannotAdoptAnotherRequestOrRetryAnIncompleteReplay() = runTest {
        for (second in listOf(listOf(first.replace("REQUEST", "other"), last), listOf("RESET"),
            listOf("""{"success":true,"content":"legacy"}"""), listOf(last))) {
            sent.clear()
            val result = replay(listOf("RESET"), second, listOf(first, last))
            assertFalse(result.success)
            assertTrue(result.toolCalls.isEmpty())
            assertEquals(2, sent.size)
        }
    }

    @Test
    fun reconnectFetchesCommittedEventsWithoutSendingThePromptAgain() = runTest {
        val result = replay(
            listOf(first.dropLast(1) + ""","resumeKey":"replay-token"}"""),
            listOf(last),
        )
        assertTrue(result.success, result.error)
        assertEquals(1, result.resumes)
        assertEquals(2, sent.size)
        assertTrue(sent.last().url.endsWith("/api/chat/replay"))
        assertFalse(sent.last().body!!.contains("messages"))
        assertTrue(sent.last().body!!.contains("replay-token"))
        assertEquals(listOf("A"), seen)
    }

    @Test
    fun anotherResetAfterValidatedProgressOnlyFetchesTheMissingTail() = runTest {
        val second = """{"type":"delta","content":"B","requestId":"REQUEST","attemptId":"a2","seq":2}"""
        val done = """{"type":"done","content":"AB","success":true,"requestId":"REQUEST","attemptId":"a2","seq":3}"""
        val result = replay(
            listOf(first.dropLast(1) + ""","resumeKey":"replay-token"}""", "RESET"),
            listOf(second, "RESET"), listOf(second, done),
        )
        assertTrue(result.success, result.error)
        assertEquals("AB", result.content)
        assertEquals(listOf("A", "B"), seen)
        assertEquals(2, result.resumes)
        assertEquals(1, sent.count { it.url.endsWith("/api/chat") })
        assertEquals(listOf(1, 2), sent.drop(1).map {
            assertTrue(it.url.endsWith("/api/chat/replay"))
            val payload = Json.parseToJsonElement(it.body!!).jsonObject
            assertEquals(setOf("requestId", "resumeKey", "afterSeq"), payload.keys)
            payload.getValue("afterSeq").jsonPrimitive.content.toInt()
        })
    }

    @Test
    fun builtInGatewayUsesAnIdleTimeoutAndOnlyResumesTheOriginalStream() = runTest {
        val result = replay(listOf("", "", "TIMEOUT"), listOf(first, last), serviceDefaults = true)
        assertTrue(result.success, result.error)
        assertEquals(90_000L, sent.first().readTimeoutMs)
        assertEquals(10_000L, sent.last().readTimeoutMs)
        assertEquals(1, sent.count { it.url.endsWith("/api/chat") })
        assertTrue(sent.last().url.endsWith("/api/chat/replay"))
        assertFalse(sent.last().body!!.contains("messages"))
        assertEquals("A", result.content)
        sent.clear()
        assertTrue(replay(listOf(first, last)).success)
        assertEquals(300_000L, sent.single().readTimeoutMs)
    }

    @Test
    fun timeoutWaitingForHeadersCanOnlyLookUpTheCurrentRequest() = runTest {
        val result = replay(listOf("TIMEOUT"), listOf(first, last))
        assertTrue(result.success, result.error)
        assertEquals(2, sent.size)
        assertTrue(sent.last().url.endsWith("/api/chat/replay"))
        assertFalse(sent.last().body!!.contains("messages"))
        assertEquals(listOf("A"), seen)
    }

    @Test
    fun replay410BeforeFirstEventRetriesOriginalPostOnce() = runTest {
        seen.clear()
        val t = ScriptedReplayTransport { index, isReplay ->
            when {
                !isReplay && index == 0 -> listOf("TIMEOUT")
                isReplay && index == 1 -> listOf("HTTP410")
                !isReplay && index == 2 -> listOf(first, last)
                else -> error("unexpected request #$index replay=$isReplay")
            }
        }
        val r = chatWithScript(t)
        assertTrue(r.success, r.error)
        assertEquals("A", r.content)
        assertEquals(3, t.calls, "首包前 410 应重发原请求，而不是直接报缓存失效")
    }

    @Test
    fun furtherDisconnectionIsBoundedAndKeepsTheVerifiedPrefix() = runTest {
        val second = """{"type":"delta","content":"B","requestId":"REQUEST","attemptId":"a2","seq":2}"""
        val third = """{"type":"delta","content":"C","requestId":"REQUEST","attemptId":"a2","seq":3}"""
        val result = replay(
            listOf(first.dropLast(1) + ""","resumeKey":"replay-token"}""", "RESET"),
            listOf(second, "RESET"), listOf(third, "RESET"),
        )
        assertFalse(result.success)
        assertEquals("ABC", result.content)
        assertTrue(result.toolCalls.isEmpty())
        assertEquals(3, sent.size)
        assertEquals(1, sent.count { it.url.endsWith("/api/chat") })
    }

    private val firstWithToken = first.dropLast(1) + ""","resumeKey":"replay-token"}"""

    private class ScriptedReplayTransport(
        private val onCall: (index: Int, isReplay: Boolean) -> List<String>,
    ) : HttpTransport {
        var calls = 0
        val afterSeqs = mutableListOf<Int>()
        override fun stream(request: HttpRequest): Flow<String> = flow {
            val isReplay = request.url.endsWith("/api/chat/replay")
            val index = calls++
            val requestId = Json.parseToJsonElement(request.body!!).jsonObject.getValue("requestId").jsonPrimitive.content
            if (isReplay) {
                afterSeqs += Json.parseToJsonElement(request.body).jsonObject.getValue("afterSeq").jsonPrimitive.content.toInt()
            }
            onCall(index, isReplay).forEach {
                when (it) {
                    "HTTP410" -> throw com.abzmdbzb.chat.core.net.HttpStatusException(410, "replay_unavailable")
                    "RESET" -> throw java.io.IOException("stream was reset: INTERNAL_ERROR")
                    "TIMEOUT" -> throw java.io.IOException("timeout")
                    else -> emit(it.replace("REQUEST", requestId))
                }
            }
        }
        override suspend fun execute(request: HttpRequest): HttpResult = error("no")
    }

    private suspend fun chatWithScript(transport: HttpTransport) =
        RemoteGatewayClient(transport).chat(GatewayConfig(), "demo", history, onDelta = { seen += it.content })

    @Test
    fun replay410IsRetriedInsteadOfAbortingImmediately() = runTest {
        sent.clear(); seen.clear()
        val second = """{"type":"delta","content":"B","requestId":"REQUEST","attemptId":"a2","seq":2}"""
        val done = """{"type":"done","content":"AB","success":true,"requestId":"REQUEST","attemptId":"a2","seq":3}"""
        val t = ScriptedReplayTransport { _, isReplay ->
            if (!isReplay) listOf(firstWithToken, "RESET")
            else listOf(second, done)
        }
        val r = chatWithScript(t)
        assertTrue(r.success, r.error)
        assertEquals("AB", r.content)
        assertEquals(2, t.calls)
    }
    @Test
    fun replayCheckpointsPollUntilDoneWithoutConsumingResumeBudget() = runTest {
        seen.clear()
        val cp1 = """{"type":"replay_checkpoint","requestId":"REQUEST","seq":1}"""
        val second = """{"type":"delta","content":"B","requestId":"REQUEST","attemptId":"a2","seq":2}"""
        val cp2 = """{"type":"replay_checkpoint","requestId":"REQUEST","seq":2}"""
        val done = """{"type":"done","content":"ABC","success":true,"requestId":"REQUEST","attemptId":"a2","seq":4}"""
        val third = """{"type":"delta","content":"C","requestId":"REQUEST","attemptId":"a2","seq":3}"""
        var replayRound = 0
        val t = ScriptedReplayTransport { _, isReplay ->
            if (!isReplay) listOf(firstWithToken, "RESET")
            else when (replayRound++) {
                0 -> listOf(cp1, cp2)
                1 -> listOf(second, cp2)
                2 -> listOf(third, done)
                else -> error("unexpected extra replay call")
            }
        }
        val r = chatWithScript(t)
        assertTrue(r.success, r.error)
        assertEquals("ABC", r.content)
        assertEquals(listOf("A", "B", "C"), seen)
        assertEquals(listOf(1, 1, 2), t.afterSeqs)
        assertEquals(1, r.resumes, "checkpoints alone do not inflate resume count")
    }

    @Test
    fun persistentReplay410StopsBoundedWithClearMessageAndKeepsContent() = runTest {
        seen.clear()
        val t = ScriptedReplayTransport { _, isReplay ->
            if (!isReplay) listOf(firstWithToken, "RESET") else listOf("HTTP410")
        }
        val r = chatWithScript(t)
        assertFalse(r.success)
        assertEquals("A", r.content)
        assertTrue(r.error!!.contains("缓存已失效") || r.error!!.contains("410"), r.error!!)
        val replayCalls = t.calls - 1
        assertTrue(replayCalls in 2..5, "bounded retry count, got $replayCalls")
    }
}
