package com.abzmdbzb.chat.core.engine

import com.abzmdbzb.chat.core.model.GatewayConfig
import com.abzmdbzb.chat.core.model.KeyConfig
import com.abzmdbzb.chat.core.model.ProtocolType
import com.abzmdbzb.chat.core.model.ProviderConfig
import com.abzmdbzb.chat.core.net.HttpRequest
import com.abzmdbzb.chat.core.net.HttpResult
import com.abzmdbzb.chat.core.net.HttpStatusException
import com.abzmdbzb.chat.core.model.ReasoningDirective
import com.abzmdbzb.chat.core.protocol.DefaultProtocolAdapter
import com.abzmdbzb.chat.core.protocol.ToolSpec
import com.abzmdbzb.chat.core.protocol.GenerationControls
import com.abzmdbzb.chat.core.protocol.WireTarget
import com.abzmdbzb.chat.model.ToolCallItem
import com.abzmdbzb.chat.core.net.HttpTransport
import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.Role
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GatewayStreamTest {
    private val text = """data: {"choices":[{"delta":{"content":"second"}}]}"""
    private val end = """data: {"choices":[{"delta":{},"finish_reason":"stop"}]}"""
    private val call = """data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"a","function":{"name":"read_file","arguments":"{}"}}]}}]}"""
    private val toolEnd = """data: {"choices":[{"delta":{},"finish_reason":"tool_calls"}]}"""
    private val done = "data: [DONE]"

    private suspend fun runStream(vararg attempts: List<String>, protocol: ProtocolType = ProtocolType.OPENAI): ChatResult {
        val provider = ProviderConfig(
            baseUrl = "https://example.test", protocol = protocol, models = listOf("m"),
            keys = attempts.indices.map { KeyConfig(id = "key$it", apiKey = "fake") },
        )
        val transport = object : HttpTransport {
            var index = 0
            override fun stream(request: HttpRequest): Flow<String> = flow {
                for (line in attempts[index++]) {
                    if (line == "disconnect") error("synthetic disconnect")
                    emit(line)
                }
            }
            override suspend fun execute(request: HttpRequest): HttpResult = error("unexpected execute")
        }
        return GatewayEngine(transport).chat(GatewayConfig(providers = listOf(provider)), "m",
            listOf(ChatMessage(role = Role.USER, content = "hi")))
    }

    @Test
    fun failedToolAttemptCannotLeakIntoNextResponse() = runTest {
        val r = runStream(listOf(call, "disconnect"), listOf(text, end, done))
        assertTrue(r.success, r.error)
        assertEquals(2, r.attempts)
        assertEquals("second", r.content)
        assertTrue(r.toolCalls.isEmpty(), r.toolCalls.toString())
        val next = call.replace("read_file", "list_dir").replace("\"a\"", "\"b\"")
        val t = runStream(listOf(call, "disconnect"), listOf(next, toolEnd, done))
        assertEquals("list_dir", t.toolCalls.single().name)
        assertEquals("{}", t.toolCalls.single().arguments)
    }

    @Test
    fun eofCannotCommitAnUnfinishedResponseOrTool() = runTest {
        for (lines in listOf(listOf(text), listOf(call), listOf(call, end, done), listOf(text, "data: {broken", end, done))) {
            val r = runStream(lines)
            assertFalse(r.success, r.toString())
            assertTrue(r.toolCalls.isEmpty())
        }
    }

    @Test
    fun partialOutputCannotBeSplicedWithAnotherAttempt() = runTest {
        val r = runStream(listOf(text, "disconnect"), listOf(text, end, done))
        assertFalse(r.success)
        assertEquals("second", r.content)
        assertEquals(1, r.attempts)
    }

    @Test
    fun onlyOneTerminalReasonMayCommitToolsAndTrailingUsageIsRetained() = runTest {
        val usage = """data: {"choices":[],"usage":{"prompt_tokens":2,"completion_tokens":3,"total_tokens":5}}"""
        for (lines in listOf(
            listOf(text, end, call, toolEnd, done),
            listOf(text, done, call, toolEnd),
            listOf(call, toolEnd, end.replace("stop", "length"), toolEnd, done),
            listOf(call.replace("\"id\":\"a\",", ""), toolEnd, done),
            listOf(call.replace("\"index\":0", "\"index\":\"oops\""), toolEnd, done),
            listOf(call, toolEnd, call.replace("\"index\":0", "\"index\":1"), done),
        )) {
            val r = runStream(lines)
            assertFalse(r.success, lines.toString())
            assertTrue(r.toolCalls.isEmpty())
        }
        val complete = runStream(listOf(text, end, usage, done))
        assertTrue(complete.success, complete.error)
        assertEquals(5, complete.usage?.totalTokens)
    }

    @Test
    fun nativeToolInputsAndTruncationAreProtocolSpecific() = runTest {
        val start = """data: {"type":"content_block_start","index":1,"content_block":{"type":"tool_use","id":"c","name":"read","input":{"path":"ok"}}}"""
        val close = """data: {"type":"content_block_stop","index":1}"""
        val toolUse = """data: {"type":"message_delta","delta":{"stop_reason":"tool_use"}}"""
        val stop = """data: {"type":"message_stop"}"""
        val a = runStream(listOf(start, close, toolUse, stop), protocol = ProtocolType.ANTHROPIC)
        assertEquals("""{"path":"ok"}""", a.toolCalls.single().arguments)
        assertFalse(runStream(listOf(start, close, toolUse), protocol = ProtocolType.ANTHROPIC).success)
        val g = """data: {"candidates":[{"content":{"parts":[{"functionCall":{"name":"read","args":{"path":"ok"}}}]},"finishReason":"STOP"}]}"""
        val o = """{"message":{"tool_calls":[{"function":{"name":"read","arguments":{"path":"ok"}}}]},"done":true,"done_reason":"stop"}"""
        for ((type, packet, truncated) in listOf(
            Triple(ProtocolType.GEMINI, g, g.replace("STOP", "MAX_TOKENS")),
            Triple(ProtocolType.OLLAMA, o, o.replace("stop", "length")),
        )) {
            val r = runStream(listOf(packet), protocol = type)
            assertEquals("read", r.toolCalls.single().name)
            val cut = runStream(listOf(truncated), protocol = type)
            assertFalse(cut.success)
            assertTrue(cut.toolCalls.isEmpty())
        }
    }

    @Test
    fun requireProtocolSpecificCompletion() = runTest {
        val samples = listOf(
            Triple(ProtocolType.ANTHROPIC, """data: {"type":"content_block_delta","delta":{"type":"text_delta","text":"hello"}}""",
                """data: {"type":"message_stop"}"""),
            Triple(ProtocolType.GEMINI, """data: {"candidates":[{"content":{"parts":[{"text":"hello"}]}}]}""",
                """data: {"candidates":[{"finishReason":"STOP"}]}"""),
            Triple(ProtocolType.OLLAMA, """{"message":{"content":"hello"},"done":false}""", """{"done":true}"""),
        )
        for ((type, content, stop) in samples) {
            val ok = runStream(listOf(content, stop), protocol = type)
            assertTrue(ok.success, "$type ${ok.error}")
            assertEquals("hello", ok.content)
            val cut = runStream(listOf(content), protocol = type)
            assertFalse(cut.success, type.name)
            assertEquals("hello", cut.content)
        }
    }

    private fun channel(id: String, count: Int = 1, protocol: ProtocolType = ProtocolType.OPENAI) = ProviderConfig(
        id = id, name = id, baseUrl = "https://$id.example.test", protocol = protocol, models = listOf("m", "other"),
        keys = (1..count).map { KeyConfig(id = "$id-$it", apiKey = "fake") },
    )

    private val prompt = listOf(ChatMessage(role = Role.USER, content = "test max_tokens"))
    private inner class ScriptedTransport(val action: (Int) -> Unit) : HttpTransport {
        val requests = mutableListOf<HttpRequest>()
        val bodies get() = requests.map { Json.parseToJsonElement(it.body!!).jsonObject }
        override suspend fun execute(request: HttpRequest): HttpResult = error("unexpected execute")
        override fun stream(request: HttpRequest): Flow<String> = flow {
            requests.add(request)
            action(requests.size)
            emit(text)
            emit(end)
            emit(done)
        }
    }

    @Test
    fun completionFieldTranslationIsScopedAndOnlyLearnedAfterSuccess() = runTest {
        val net = ScriptedTransport {
            if (it == 1) throw HttpStatusException(400,
                """{"error":{"param":"max_tokens","code":"unsupported_parameter","message":"Use max_completion_tokens instead."}}""")
        }
        val engine = GatewayEngine(net)
        val cfg = GatewayConfig(providers = listOf(channel("one")))
        val first = engine.chat(cfg, "m", prompt, maxTokens = 321)
        assertTrue(first.success, first.error)
        assertEquals(2, first.attempts)
        assertEquals("321", net.bodies[1]["max_completion_tokens"].toString())
        assertFalse("max_tokens" in net.bodies[1])
        assertTrue(net.bodies[1].getValue("messages").toString().contains("test max_tokens"))
        assertEquals(1, engine.chat(cfg, "m", prompt, maxTokens = 123).attempts)
        assertEquals("123", net.bodies[2]["max_completion_tokens"].toString())
        engine.chat(cfg, "other", prompt, maxTokens = 765)
        engine.chat(cfg.copy(providers = listOf(channel("two"))), "m", prompt, maxTokens = 888)
        assertEquals("765", net.bodies[3]["max_tokens"].toString())
        assertEquals("888", net.bodies[4]["max_tokens"].toString())
        assertEquals(0, engine.scheduler.stats.totalFailures)
    }

    @Test
    fun explicitParameterRejectionDoesNotRemoveIndependentFieldsOrLeakAcrossChannels() = runTest {
        val net = ScriptedTransport {
            if (it == 1) throw HttpStatusException(422, "Unsupported parameter: reasoning_budget")
            if (it == 2) throw HttpStatusException(503, "busy")
        }
        val engine = GatewayEngine(net)
        val config = GatewayConfig(providers = listOf(channel("one"), channel("two")))
        val reply = engine.chatWithDirective(config, "m", prompt, "", 0.3f, emptyList(), 500,
            ReasoningDirective(effort = "low", budget = 128)) {}
        assertTrue(reply.success, reply.error)
        assertEquals(3, reply.attempts)
        assertTrue("reasoning_budget" !in net.bodies[1])
        assertEquals("low", net.bodies[1]["reasoning_effort"]?.jsonPrimitive?.content)
        assertTrue(net.requests[2].url.startsWith("https://two."))
        assertEquals("128", net.bodies[2]["reasoning_budget"].toString())
        assertEquals("low", net.bodies[2]["reasoning_effort"]?.jsonPrimitive?.content)
        assertTrue(net.bodies.all { it["max_tokens"].toString() == "500" })
    }

    @Test
    fun requestValidationDoesNotRetryEveryKeyOrRemoveLimits() = runTest {
        for ((code, message) in listOf(
            400 to "Invalid request: max_tokens must be less than 5000",
            400 to "Unsupported value: max_tokens must be less than 5000",
            413 to "payload too large",
            422 to "invalid tool result, missing tool_call_id",
            400 to "invalid messages, think about correct order",
        )) {
            val net = ScriptedTransport { throw HttpStatusException(code, message) }
            val engine = GatewayEngine(net)
            val result = engine.chatWithDirective(GatewayConfig(providers = listOf(channel("one", 4))),
                "m", prompt, "", 0.5f, emptyList(), 5000, ReasoningDirective(effort = "high")) {}
            assertFalse(result.success)
            assertEquals(1, result.attempts, message)
            assertEquals(0, engine.scheduler.stats.totalCooldownsTriggered)
            assertEquals(0, engine.scheduler.stats.totalFailovers)
            assertTrue(engine.scheduler.snapshotBuckets(emptyList()).all { it.inflight == 0 })
        }
    }

    @Test
    fun recoveryHonorsTheSharedWireBudgetAndDoesNotLearnFromRejectedRequests() = runTest {
        val net = ScriptedTransport {
            if (it == 1) throw HttpStatusException(400, "Unsupported parameter: temperature")
        }
        val engine = GatewayEngine(net)
        val config = GatewayConfig(providers = listOf(channel("one", 2)))
        var claims = 0
        val result = withContext(UpstreamAttempts(0) { if (++claims <= 1) 1 else 0 }) {
            engine.chat(config, "m", prompt, temperature = 0.75f)
        }
        assertFalse(result.success)
        assertEquals(1, net.requests.size)
        assertEquals(1, result.attempts)
        assertEquals(0, engine.scheduler.stats.totalRetries)
        assertTrue(engine.chat(config, "m", prompt, temperature = 0.8f).success)
        assertEquals("0.8", net.bodies.last()["temperature"].toString())
    }

    @Test
    fun unsupportedTemperatureIsRepairedOnceWithoutDisablingTools() = runTest {
        val net = ScriptedTransport {
            if (it == 1) throw HttpStatusException(400, "Unsupported value: 'temperature'. Only the default value is supported.")
        }
        val engine = GatewayEngine(net)
        val spec = ToolSpec("search", "", Json.parseToJsonElement("{}").jsonObject)
        val config = GatewayConfig(providers = listOf(channel("one")))
        val result = engine.chat(config, "m", prompt, temperature = 0.7f, tools = listOf(spec), maxTokens = 90)
        assertTrue(result.success, result.error)
        assertEquals(2, result.attempts)
        assertFalse("temperature" in net.bodies.last())
        assertTrue("tools" in net.bodies.last())
        assertEquals("90", net.bodies.last()["max_tokens"].toString())
        assertEquals(1, engine.scheduler.stats.totalRetries)
        val bucket = engine.scheduler.snapshotBuckets(emptyList()).single()
        assertEquals(2, bucket.rpm)
        assertEquals(1, bucket.totalSuccess)
        assertEquals(0, bucket.totalFailures)
    }

    @Test
    fun rateLimitCanUseHttpDateAndToolHistoryRequiresToolsEvenWithoutNewDefinitions() {
        assertEquals(90, DefaultProtocolAdapter.parseRetryAfter(mapOf(
            "Date" to "Wed, 21 Oct 2015 07:28:00 GMT", "rEtRy-AfTeR" to "Wed, 21 Oct 2015 07:29:30 GMT",
        )))
        assertEquals(27, DefaultProtocolAdapter.parseRetryAfter(mapOf("Retry-After" to "27")))
        assertEquals(null, DefaultProtocolAdapter.parseRetryAfter(mapOf("Retry-After" to "-5")))
        assertEquals(null, DefaultProtocolAdapter.parseRetryAfter(mapOf("Retry-After" to "not a date")))
        for (history in listOf(
            ChatMessage(role = Role.ASSISTANT, toolCalls = listOf(ToolCallItem("a", "read", "{}"))),
            ChatMessage(role = Role.TOOL, toolCallId = "a", toolName = "read", content = "ok"),
        )) assertTrue("tools" in requiredCapabilities(listOf(history), emptyList()))
    }

    @Test
    fun completeJsonFromStreamingUpstreamsKeepsUsageAndToolIdentity() = runTest {
        val open = """{"choices":[{"message":{"content":"ok","reasoning_content":"preview"},"finish_reason":"stop"}],"usage":{"prompt_tokens":3,"completion_tokens":1,"total_tokens":4}}"""
        val tool = """{"choices":[{"message":{"tool_calls":[{"id":"original","function":{"name":"read","arguments":"{}"}}]},"finish_reason":"tool_calls"}]}"""
        val anthropic = """{"type":"message","role":"assistant","content":[{"type":"tool_use","id":"original","name":"read","input":{}}],"stop_reason":"tool_use"}"""
        val gemini = """{"candidates":[{"content":{"parts":[{"functionCall":{"id":"original","name":"read","args":{}}}]},"finishReason":"STOP"}]}"""
        val ollama = """{"message":{"tool_calls":[{"id":"original","function":{"name":"read","arguments":{}}}]},"done":true}"""
        for (packet in listOf(open, "data: $open")) {
            val r = runStream(listOf(packet))
            assertTrue(r.success, r.error)
            assertEquals("ok", r.content)
            assertEquals("preview", r.reasoning)
            assertEquals(4, r.usage?.totalTokens)
        }
        for ((protocol, packet) in listOf(ProtocolType.OPENAI to tool, ProtocolType.ANTHROPIC to anthropic,
            ProtocolType.GEMINI to gemini, ProtocolType.GEMINI to "data: $gemini", ProtocolType.OLLAMA to ollama)) {
            val r = runStream(listOf(packet), protocol = protocol)
            assertTrue(r.success, "$protocol ${r.error}")
            assertEquals(ToolCallItem("original", "read", "{}"), r.toolCalls.single(), protocol.name)
        }
        assertFalse(runStream(listOf(tool.replace("tool_calls\"}]", "length\"}]"))).success)
        assertFalse(runStream(listOf(anthropic.replace("tool_use\"}", "max_tokens\"}")), protocol = ProtocolType.ANTHROPIC).success)
    }

    @Test
    fun fieldNamesFollowProtocolAndThinkingCannotIncreaseRequestedMax() {
        fun request(protocol: ProtocolType, cap: Int?, directive: ReasoningDirective) =
            Json.parseToJsonElement(DefaultProtocolAdapter.buildChatRequest(
                channel("one", protocol = protocol), KeyConfig(apiKey = "fake"), "m", prompt,
                maxTokens = cap, reasoningDirective = directive,
            ).body).jsonObject
        val high = ReasoningDirective(effort = "high", budget = 8192)
        val disabled = ReasoningDirective(enableThinking = false, budget = 4096)
        val small = request(ProtocolType.ANTHROPIC, 512, high)
        assertEquals("512", small["max_tokens"].toString())
        assertTrue("thinking" !in small || small["thinking"]?.jsonObject?.get("type")?.jsonPrimitive?.content == "disabled")
        val large = request(ProtocolType.ANTHROPIC, 4096, high)
        assertEquals("4096", large["max_tokens"].toString())
        assertTrue(large.getValue("thinking").jsonObject.getValue("budget_tokens").jsonPrimitive.content.toInt() in 1024..4095)
        val minimal = request(ProtocolType.ANTHROPIC, 4096, ReasoningDirective(effort = "minimal"))
        assertEquals("1024", minimal["thinking"]?.jsonObject?.get("budget_tokens").toString())
        val off = request(ProtocolType.ANTHROPIC, 2048, disabled)
        assertEquals("disabled", off["thinking"]?.jsonObject?.get("type")?.jsonPrimitive?.content)
        assertEquals("2048", off["max_tokens"].toString())
        assertEquals("0", request(ProtocolType.GEMINI, null, disabled).getValue("generationConfig")
            .jsonObject.getValue("thinkingConfig").jsonObject["thinkingBudget"].toString())
        assertEquals("0", request(ProtocolType.GEMINI, null, ReasoningDirective(enableThinking = false)).getValue("generationConfig")
            .jsonObject.getValue("thinkingConfig").jsonObject["thinkingBudget"].toString())
        assertEquals("false", request(ProtocolType.OLLAMA, 1024, disabled)["think"].toString())
        assertTrue("reasoning_budget" !in request(ProtocolType.OPENAI, 1024, disabled))
        assertTrue("reasoning_budget" !in request(ProtocolType.OPENAI, 1024, ReasoningDirective("none", budget = 999)))
    }

    @Test
    fun parallelToolResultsMatchByIdEvenWhenReceivedInReverseOrder() {
        val history = prompt + listOf(
            ChatMessage(role = Role.ASSISTANT, toolCalls = listOf(ToolCallItem("id-A", "weather", "{}"), ToolCallItem("id-B", "clock", "{}"))),
            ChatMessage(role = Role.TOOL, content = "time", toolCallId = "id-B"),
            ChatMessage(role = Role.TOOL, content = "sky", toolCallId = "id-A"),
        )
        fun wire(type: ProtocolType) = DefaultProtocolAdapter.buildChatRequest(
            channel("one", protocol = type), KeyConfig(apiKey = "fake"), "m", history,
        ).body
        val g = wire(ProtocolType.GEMINI)
        assertEquals(2, g.split("id-A").size - 1)
        assertEquals(2, g.split("id-B").size - 1)
        assertTrue(g.substringAfter("functionResponse").substringBefore("functionResponse").contains("clock"))
        assertTrue(g.substringAfterLast("functionResponse").contains("weather"))
        val o = wire(ProtocolType.OLLAMA)
        assertTrue(o.contains("\"tool_name\":\"clock\""))
        assertTrue(o.contains("\"tool_name\":\"weather\""))
        for (protocol in listOf(ProtocolType.OPENAI, ProtocolType.ANTHROPIC)) {
            assertEquals(2, wire(protocol).split("id-A").size - 1)
            assertEquals(2, wire(protocol).split("id-B").size - 1)
        }
    }

    @Test
    fun sseErrorInsideSuccessfulHttpResponseIsNotAnUnknownConnectionFailure() = runTest {
        val error = """data: {"error":{"code":429,"message":"busy"}}"""
        val r = runStream(listOf(error))
        assertFalse(r.success)
        assertTrue(r.error?.contains("429") == true, r.error)
        val partial = runStream(listOf(text, error), listOf(text, end, done))
        assertFalse(partial.success)
        assertEquals(1, partial.attempts)
        assertEquals("second", partial.content)
    }

    @Test
    fun quotaMessageAndStructuredBillingFailuresAvoidOnlyThatKeyAcrossModels() = runTest {
        for ((code, body) in listOf(
            403 to """{"error":{"message":"Insufficient user quota, remaining: $0.000000 (request id: fixture)"}}""",
            402 to """{"error":{"message":"Insufficient balance"}}""",
            429 to """{"error":{"code":"insufficient_quota","message":"check billing"}}""",
            403 to """{"error":{"message":"用户额度不足，剩余额度为 0"}}""",
        )) {
            val net = ScriptedTransport { throw HttpStatusException(code, body) }
            val engine = GatewayEngine(net)
            val cfg = GatewayConfig(providers = listOf(channel("one")))
            engine.scheduler.tuning.authFailDeactivateThreshold = 1
            val failed = engine.chat(cfg, "m", prompt)
            assertTrue(!failed.success && "额度" in failed.error.orEmpty() && "fixture" !in failed.error.orEmpty(), failed.error)
            assertEquals(null, engine.scheduler.autoDeactivatedReason("one-1", "one"))
            assertTrue(engine.availableForAuto(cfg, listOf("m", "other"), GenerationControls()).isEmpty())
            assertEquals(0, engine.chat(cfg, "other", prompt).attempts)
            assertEquals(1, net.requests.size)
        }
    }

    @Test
    fun exhaustedKeyCanFailOverToItsHealthyPeerAndStaysOutOfTheNextModel() = runTest {
        val net = ScriptedTransport { if (it == 1) throw HttpStatusException(403, "Insufficient user quota, remaining: 0") }
        val engine = GatewayEngine(net)
        val peer = channel("one", 2).let { it.copy(keys = it.keys.map { key -> key.copy(apiKey = key.id) }) }
        val cfg = GatewayConfig(providers = listOf(peer))
        assertTrue(engine.chat(cfg, "m", prompt).success)
        assertTrue(engine.chat(cfg, "other", prompt).success)
        val keys = net.requests.map { it.headers.getValue("Authorization") }
        assertEquals(3, keys.size)
        assertTrue(keys[0] != keys[1])
        assertEquals(keys[1], keys[2])
    }

    @Test
    fun quotaEventInsideStreamDoesNotOverruleAuthOrNormalRateLimits() = runTest {
        val cfg = GatewayConfig(providers = listOf(channel("one")))
        val net = object : HttpTransport {
            override fun stream(request: HttpRequest): Flow<String> = flow {
                emit("""data: {"error":{"type":"insufficient_quota","message":"check plan"}}""")
            }
            override suspend fun execute(request: HttpRequest): HttpResult = error("unexpected request")
        }
        val engine = GatewayEngine(net)
        assertFalse(engine.chat(cfg, "m", prompt).success)
        assertEquals(0, engine.chat(cfg, "other", prompt).attempts)
        for ((code, message) in listOf(429 to "requests per minute exceeded", 403 to "permission denied", 401 to "invalid API key")) {
            val normal = GatewayEngine(ScriptedTransport { throw HttpStatusException(code, message) })
            normal.scheduler.tuning.authFailDeactivateThreshold = 1
            assertFalse(normal.chat(cfg, "m", prompt).success)
            assertEquals(code != 429, normal.scheduler.autoDeactivatedReason("one-1", "one") != null)
            assertEquals(code == 429, "other" in normal.availableForAuto(cfg, listOf("other"), GenerationControls()))
        }
    }

    @Test
    fun billingErrorsNeverAutoDisableAValidCredentialAsAnAuthFailure() = runTest {
        val net = ScriptedTransport {
            throw HttpStatusException(403, """{"error":{"code":"insufficient_quota","message":"quota exhausted"}}""")
        }
        val engine = GatewayEngine(net)
        val cfg = GatewayConfig(providers = listOf(channel("one")))
        engine.scheduler.tuning.authFailDeactivateThreshold = 1
        val result = engine.chat(cfg, "m", prompt)
        assertFalse(result.success)
        val bucket = engine.scheduler.snapshotBuckets(engine.allKeyRefs(cfg)).single()
        assertTrue(bucket.cooldownRemainingMs > 0)
        assertFalse(bucket.autoDeactivated)
    }

    @Test
    fun explicitStreamRejectionFallsBackToOneFullResponseInsideBudget() = runTest {
        val calls = mutableListOf<String>()
        val transport = object : HttpTransport {
            override fun stream(request: HttpRequest): Flow<String> = flow {
                calls.add("stream")
                throw HttpStatusException(400, "Unsupported parameter: stream")
            }
            override suspend fun execute(request: HttpRequest): HttpResult {
                calls.add("full")
                val body = Json.parseToJsonElement(request.body!!).jsonObject
                assertTrue(body["stream"].toString() != "true")
                assertEquals("10", body["max_tokens"].toString())
                return HttpResult(200, """{"choices":[{"message":{"content":"complete"},"finish_reason":"stop"}]}""")
            }
        }
        val engine = GatewayEngine(transport)
        val cfg = GatewayConfig(providers = listOf(channel("one")))
        val first = engine.chat(cfg, "m", prompt, maxTokens = 10)
        assertTrue(first.success, first.error)
        assertEquals("complete", first.content)
        assertEquals(2, first.attempts)
        assertEquals(1, engine.chat(cfg, "m", prompt, maxTokens = 10).attempts)
        assertEquals(listOf("stream", "full", "full"), calls)
    }

    @Test
    fun partialTextDoesNotTrainParameterFallbackOrStartNewWireAttempt() = runTest {
        val requests = mutableListOf<HttpRequest>()
        val transport = object : HttpTransport {
            override fun stream(request: HttpRequest): Flow<String> = flow {
                requests += request
                emit(text)
                throw HttpStatusException(400, "Unsupported parameter: temperature")
            }
            override suspend fun execute(request: HttpRequest): HttpResult = error("unexpected execute")
        }
        val engine = GatewayEngine(transport)
        val cfg = GatewayConfig(providers = listOf(channel("one", 3)))
        repeat(2) {
            val result = engine.chat(cfg, "m", prompt, temperature = 0.4f)
            assertFalse(result.success)
            assertEquals("second", result.content)
            assertEquals(1, result.attempts)
        }
        assertEquals(2, requests.size)
        assertTrue(requests.all { it.body!!.contains("temperature") })
    }

    @Test
    fun unsupportedTierDoesNotDisableOtherValidValuesForTheModel() = runTest {
        val net = ScriptedTransport {
            if (it == 1) throw HttpStatusException(400,
                """{"error":{"param":"reasoning_effort","code":"unsupported_value","message":"Unsupported value medium. Use low or high."}}""")
        }
        val engine = GatewayEngine(net)
        val config = GatewayConfig(providers = listOf(channel("one")))
        val first = engine.chatWithDirective(config, "m", prompt, "", null, emptyList(), 1200, ReasoningDirective(effort = "medium")) {}
        assertTrue(first.success, first.error)
        assertEquals(2, first.attempts)
        assertFalse("reasoning_effort" in net.bodies[1])
        val next = engine.chatWithDirective(config, "m", prompt, "", null, emptyList(), 1200, ReasoningDirective(effort = "high")) {}
        assertTrue(next.success, next.error)
        assertEquals(1, next.attempts)
        assertEquals("high", net.bodies.last()["reasoning_effort"]?.jsonPrimitive?.content)
    }

    @Test
    fun canceledAttemptsCountTowardsTheUpstreamRateButNotAgainstHealth() = runTest {
        val net = ScriptedTransport { if (it == 1) throw kotlinx.coroutines.CancellationException("lost race") }
        val engine = GatewayEngine(net)
        val config = GatewayConfig(providers = listOf(channel("one")))
        val cancelled = runCatching { engine.chat(config, "m", prompt) }.exceptionOrNull()
        assertTrue(cancelled is kotlinx.coroutines.CancellationException)
        assertTrue(engine.chat(config, "m", prompt).success)
        val bucket = engine.scheduler.snapshotBuckets(emptyList()).single()
        assertEquals(2, bucket.rpm)
        assertEquals(0, bucket.totalFailures)
        assertEquals(1, bucket.totalSuccess)
        assertEquals(0, bucket.inflight)
    }

    @Test
    fun signedToolTurnsRestoreOnlyTheMatchingChannelAndNeverExposeSignaturesInCallIds() = runTest {
        val signed = """{"type":"thinking","thinking":"","signature":"opaque-1"}"""
        val masked = """{"type":"redacted_thinking","data":"opaque-2"}"""
        val claude = """{"type":"message","content":[$signed,$masked,{"type":"tool_use","id":"toolu_a","name":"read","input":{}}],"stop_reason":"tool_use"}"""
        val events = listOf(
            """data: {"type":"content_block_start","index":0,"content_block":{"type":"thinking","thinking":""}}""",
            """data: {"type":"content_block_delta","index":0,"delta":{"type":"signature_delta","signature":"opaque-"}}""",
            """data: {"type":"content_block_delta","index":0,"delta":{"type":"signature_delta","signature":"1"}}""",
            """data: {"type":"content_block_stop","index":0}""",
            """data: {"type":"content_block_start","index":1,"content_block":$masked}""",
            """data: {"type":"content_block_stop","index":1}""",
            """data: {"type":"content_block_start","index":2,"content_block":{"type":"tool_use","id":"toolu_a","name":"read","input":{}}}""",
            """data: {"type":"content_block_stop","index":2}""",
            """data: {"type":"message_delta","delta":{"stop_reason":"tool_use"}}""",
            """data: {"type":"message_stop"}""",
        )
        val google = """data: {"candidates":[{"content":{"parts":[{"thoughtSignature":"opaque-1","functionCall":{"name":"read","args":{}}},
            {"functionCall":{"id":"plain","name":"read","args":{}}}]},"finishReason":"STOP"}]}"""
        for ((protocol, frames) in listOf(ProtocolType.ANTHROPIC to listOf(claude), ProtocolType.ANTHROPIC to events,
            ProtocolType.GEMINI to listOf(google))) {
            val transport = object : HttpTransport {
                val requests = mutableListOf<String>()
                override suspend fun execute(request: HttpRequest): HttpResult = error("unexpected execute")
                override fun stream(request: HttpRequest): Flow<String> = flow {
                    requests.add(request.body!!)
                    if (requests.size == 1) frames.forEach { emit(it) }
                    else if (protocol == ProtocolType.ANTHROPIC) emit("""{"type":"message","content":[{"type":"text","text":"ok"}],"stop_reason":"end_turn"}""")
                    else emit("""data: {"candidates":[{"content":{"parts":[{"text":"ok"}]},"finishReason":"STOP"}]}""")
                }
            }
            val engine = GatewayEngine(transport)
            val cfg = GatewayConfig(providers = listOf(channel("one", protocol = protocol)))
            val tools = listOf(ToolSpec("read", "", Json.parseToJsonElement("{}").jsonObject))
            val emitted = mutableListOf<String>()
            val first = engine.chat(cfg, "m", prompt, tools = tools) { d -> emitted += d.toolCalls.map { it.id } }
            assertTrue(first.success, first.error)
            assertTrue(first.toolCalls.isNotEmpty())
            assertEquals(first.toolCalls.map { it.id }, emitted)
            assertTrue(first.toolCalls.none { "opaque" in it.id || "opaque" in it.arguments })
            val history = prompt + ChatMessage(role = Role.ASSISTANT, toolCalls = first.toolCalls) +
                first.toolCalls.reversed().map { ChatMessage(role = Role.TOOL, toolCallId = it.id, content = "done") }
            val reply = engine.chat(cfg, "m", history, tools = tools)
            assertTrue(reply.success, reply.error)
            val sent = transport.requests.last()
            assertEquals(1, sent.split("opaque-1").size - 1, protocol.name)
            if (protocol == ProtocolType.ANTHROPIC) {
                assertTrue("$signed,$masked" in sent)
                assertEquals(2, sent.split("toolu_a").size - 1)
            } else {
                assertTrue("thoughtSignature" in sent)
                assertEquals(2, sent.split("plain").size - 1)
                assertTrue(first.toolCalls.first().id !in sent)
            }
            val other = cfg.copy(providers = listOf(channel("two", protocol = protocol)))
            assertTrue(engine.chat(other, "m", history, tools = tools).success)
            assertFalse("opaque" in transport.requests.last())
            assertTrue(engine.chat(cfg, "other", history, tools = tools).success)
            assertFalse("opaque" in transport.requests.last())
            assertEquals(4, transport.requests.size)
        }
    }

    @Test
    fun idleMaintenanceExpiresFinishedResponseDataWithoutEvictingALiveStream() = runTest {
        val engine = GatewayEngine(ScriptedTransport {})
        val registry = engine.resumeRegistry
        registry.ensure("active")
        registry.put("active", "pending", now = 1)
        registry.put("finished", "done", now = 1)
        registry.markFinished("finished", now = 2)
        engine.tickScheduler(GatewayConfig())
        assertFalse(registry.hasBuffer("finished"))
        assertTrue(registry.hasBuffer("active"))
    }

    @Test
    fun controlFieldsKeepStrictRequirementsWhenAProviderRejectsAnotherParameter() = runTest {
        val format = Json.parseToJsonElement("""{"type":"json_schema","json_schema":{"name":"r","schema":{"type":"object"}}}""").jsonObject
        val controls = GenerationControls(topP = 0.7, stop = listOf("END"), format = format)
        for (param in listOf("response_format", "response_format.json_schema.schema.properties.temperature",
            "output_config.format", "tool_choice", "top_p")) {
            val protocol = if (param == "output_config.format") ProtocolType.ANTHROPIC else ProtocolType.OPENAI
            val net = ScriptedTransport {
                throw HttpStatusException(400, """{"error":{"param":"$param","code":"unsupported_parameter","message":"unsupported parameter $param"}}""")
            }
            val result = GatewayEngine(net).chatWithDirective(GatewayConfig(providers = listOf(channel("one", 3, protocol))),
                "m", prompt, "", 0.6f, emptyList(), 1024, ReasoningDirective(effort = "high", adaptive = true),
                controls = controls) {}
            assertFalse(result.success)
            assertEquals(1, net.bodies.size, param)
            assertTrue(param in result.error.orEmpty(), result.error)
        }
        val fixed = ScriptedTransport {
            if (it == 1) throw HttpStatusException(400, "unsupported parameter temperature")
        }
        val failed = GatewayEngine(fixed).chatWithDirective(GatewayConfig(providers = listOf(channel("one", 3))),
            "m", prompt, "", 0.6f, emptyList(), 1024, controls = controls) {}
        assertEquals(2, fixed.bodies.size)
        assertFalse(failed.success)
        assertTrue("response_format" in failed.error.orEmpty())
        assertTrue("temperature" !in fixed.bodies.last())
        assertTrue(fixed.bodies.all { it["response_format"] == format && it["top_p"].toString() == "0.7" })
    }

    @Test
    fun controlFieldsRecoverLocalStopOrSerialModeButNeverReplayTheFirstOutput() = runTest {
        val stop = GenerationControls(stop = listOf("END"))
        val script = ScriptedTransport {
            if (it == 1) throw HttpStatusException(400, "unknown parameter: stop")
        }
        val config = GatewayConfig(providers = listOf(channel("one", 3)))
        val result = GatewayEngine(script).chatWithDirective(config, "m", prompt, "", null, emptyList(), controls = stop) {}
        assertTrue(result.success, result.error)
        assertEquals(2, result.attempts)
        assertTrue("stop" in script.bodies.first() && "stop" !in script.bodies.last())
        val parallel = ScriptedTransport {
            if (it == 1) throw HttpStatusException(422, "unsupported parameter parallel_tool_calls")
        }
        val controls = GenerationControls(parallel = false, choice = "required")
        val tool = ToolSpec("lookup", "test", Json.parseToJsonElement("{}").jsonObject)
        val invalid = GatewayEngine(parallel).chatWithDirective(config, "m", prompt, "", null, listOf(tool), controls = controls) {}
        assertFalse(invalid.success)
        assertTrue("tool_choice" in invalid.error.orEmpty(), invalid.error)
        assertEquals(2, parallel.bodies.size)
        assertTrue("parallel_tool_calls" !in parallel.bodies.last())
        assertTrue(parallel.bodies.all { it["tool_choice"]?.jsonPrimitive?.content == "required" })
        var sent = 0
        val broken = object : HttpTransport {
            override suspend fun execute(request: HttpRequest): HttpResult = error("unexpected execute")
            override fun stream(request: HttpRequest): Flow<String> = flow {
                sent++
                emit(text)
                throw HttpStatusException(400, "unknown parameter stop")
            }
        }
        val interrupted = GatewayEngine(broken).chatWithDirective(config, "m", prompt, "", null, emptyList(), controls = stop) {}
        assertFalse(interrupted.success)
        assertTrue(interrupted.content.isNotEmpty())
        assertEquals(1, sent)
    }

    @Test
    fun controlFieldsStopAtTheSamePositionAcrossAllChunkBoundaries() {
        val cases = listOf(
            Triple(listOf("abcde", "bc"), "xabcdeother", "xa" to "bc"),
            Triple(listOf("END", "##END"), "xx##ENDtail", "xx" to "##END"),
            Triple(listOf("END"), "ENDafter", "" to "END"),
            Triple(listOf("aab", "ab"), "aaaaabafter", "aaa" to "aab"),
            Triple(listOf("🙂完成"), "文字🙂完成剩余", "文字" to "🙂完成"),
            Triple(listOf("abc", "abcde"), "xxab", "xxab" to null),
        )
        for ((words, raw, expected) in cases) for (size in 1..raw.length) {
            val matcher = com.abzmdbzb.chat.core.protocol.StopMatcher(words)
            val delivered = buildString {
                for (part in raw.chunked(size)) {
                    append(matcher.filter(com.abzmdbzb.chat.core.protocol.ChatDelta(content = part)).content)
                    if (matcher.found != null) break
                }
                append(matcher.remainder())
            }
            assertEquals(expected, delivered to matcher.found, "$words $size")
        }
    }

    @Test
    fun stabilityProbeRequiresACompletedNonemptyAnswerOnTheActualProtocol() = runTest {
        var packet = ""
        val net = object : HttpTransport {
            override fun stream(request: HttpRequest): Flow<String> = error("unexpected stream")
            override suspend fun execute(request: HttpRequest) = HttpResult(200, packet)
        }
        val engine = GatewayEngine(net)
        for ((protocol, valid) in listOf(
            ProtocolType.OPENAI to """{"choices":[{"message":{"role":"assistant","content":"ok"},"finish_reason":"stop"}]}""",
            ProtocolType.ANTHROPIC to """{"type":"message","role":"assistant","content":[{"type":"text","text":"ok"}],"stop_reason":"end_turn"}""",
            ProtocolType.GEMINI to """{"candidates":[{"content":{"parts":[{"text":"ok"}]},"finishReason":"STOP"}]}""",
            ProtocolType.OLLAMA to """{"message":{"content":"ok"},"done":true}""",
        )) {
            val p = channel("probe", protocol = protocol)
            packet = valid
            val result = engine.probeModel(p, p.keys.single(), "m")
            assertTrue(result.success, "$protocol $result")
            for (invalid in listOf("""<html>not an answer</html>""", "{}", """{"error":{"message":"temporary"}}""",
                valid.replace("\"ok\"", "\"   \""), """{"choices":[{"delta":{"content":"partial"}}]}""")) {
                packet = invalid
                val bad = engine.probeModel(p, p.keys.single(), "m")
                assertFalse(bad.success, "$protocol $invalid")
            }
        }
        assertEquals(0, engine.scheduler.stats.totalRequests.toInt())
    }

    @Test
    fun stabilityClockDrivesSingleTrialBackoffCancellationAndReset() {
        var now = 10_000L
        val health = ModelAvailability { now }
        val model = WireTarget("one","https://one.test",ProtocolType.OPENAI,"m")
        fun failed(target: WireTarget = model, code: Int = 503, kind: String = "5xx", complete: Boolean = true) {
            val call = health.Call()
            assertTrue(call.enter(target))
            repeat(6) { call.failed(target, code, kind) }
            call.finish(complete)
        }
        failed()
        assertTrue(health.available(model))
        failed(code = 400, kind = "400")
        failed(complete = false)
        assertTrue(health.available(model))
        failed(code = 0, kind = "timeout")
        assertFalse(health.available(model))
        for (other in listOf(model.copy(model = "other"), model.copy(providerId = "other"), model.copy(url = "https://two.test"),
            model.copy(protocol = ProtocolType.ANTHROPIC))) assertTrue(health.available(other))
        for (cooldown in listOf(60, 120, 240, 300, 300)) {
            now += cooldown * 1000 - 1
            assertFalse(health.available(model))
            now++
            assertTrue(health.available(model))
            val competing = List(32) { health.Call() }
            val winners = competing.parallelStream().filter { it.enter(model) }.toList()
            assertEquals(1, winners.size)
            health.cleanup(now + 600_000)
            assertFalse(health.available(model))
            winners.single().finish(false)
            assertTrue(health.available(model))
            failed()
        }
        now += 300_000
        val trial = health.Call()
        assertTrue(trial.enter(model))
        trial.success = model
        trial.finish(true)
        assertTrue(health.available(model))
        failed()
        now += 300_001
        failed()
        assertTrue(health.available(model))
        failed()
        assertFalse(health.available(model))
        health.cleanup(now + 600_000)
        assertTrue(health.available(model))
    }

    @Test
    fun stabilityOnlyValidatedProbeReturnsTheOriginalChannelToAuto() = runTest {
        var healthy = false
        val provider = channel("one", 4)
        val net = object : HttpTransport {
            override suspend fun execute(request: HttpRequest) = HttpResult(200,
                if (healthy) """{"choices":[{"message":{"content":"pong"},"finish_reason":"stop"}]}""" else "<html/>")
            override fun stream(request: HttpRequest): Flow<String> = error("unexpected stream")
        }
        val engine = GatewayEngine(net)
        val health = engine.availability
        val target = WireTarget(provider.id, provider.baseUrl, provider.protocol, "m")
        repeat(2) {
            health.Call().apply { failed(target, 503, "5xx"); finish(true) }
        }
        val keys = provider.keys
        assertFalse(engine.probeModel(provider, keys.first(), "m").success)
        assertFalse(health.available(target))
        healthy = true
        assertTrue(engine.probeModel(provider.copy(id = "other"), keys.first(), "m").success)
        assertFalse(health.available(target))
        assertTrue(engine.probeModel(provider, keys.first(), "m").success)
        assertTrue(health.available(target))
    }

    @Test
    fun stabilityOtherProviderWithSameModelRemainsAvailableAndWins() = runTest {
        val one = channel("one")
        val two = channel("two")
        val net = ScriptedTransport {}
        val engine = GatewayEngine(net)
        val key = WireTarget(one.id, one.baseUrl, one.protocol, "m")
        repeat(2) {
            engine.availability.Call().apply { failed(key, 0, "conn_error"); finish(true) }
        }
        val config = GatewayConfig(providers = listOf(one, two))
        assertEquals(setOf("m"), engine.availableForAuto(config, listOf("m"), GenerationControls()))
        val answer = withContext(AutoBatch(3, 1, false)) {
            engine.chatWithDirective(config, "m", prompt, "", null, emptyList()) {}
        }
        assertTrue(answer.success)
        assertTrue(net.requests.single().url.startsWith(two.baseUrl))
        assertFalse(engine.availability.available(key))
        assertTrue(engine.availableForAuto(GatewayConfig(providers = listOf(one)), listOf("m"), GenerationControls()).isEmpty())
    }

    @Test
    fun stabilityRealFailureAndCancelledRaceHaveDifferentHealthOutcomes() = runTest {
        val provider = channel("one", 12)
        val config = GatewayConfig(providers = listOf(provider))
        val target = WireTarget(provider.id, provider.baseUrl, provider.protocol, "m")
        val net = object : HttpTransport {
            override suspend fun execute(request: HttpRequest): HttpResult = error("unexpected execute")
            override fun stream(request: HttpRequest) = flow<String> {
                kotlinx.coroutines.delay(90_000)
                emit(text)
            }
        }
        val engine = GatewayEngine(net)
        suspend fun attempt() = withContext(AutoBatch(3, 2, true) + UpstreamAttempts(30_000)) {
            engine.chatCancelNeutral(config, "m", prompt, "", null, emptyList()) {}
        }
        repeat(3) {
            val result = kotlinx.coroutines.withTimeoutOrNull(2_000) { attempt() }
            assertEquals(null, result)
            assertTrue(engine.availability.available(target))
        }
        repeat(2) {
            val r = attempt()
            assertFalse(r.success)
            assertEquals(1, r.attempts)
            assertTrue(r.error.orEmpty().contains("首段"), r.error)
        }
        assertFalse(engine.availability.available(target))
        val skipped = attempt()
        assertEquals(0, skipped.attempts)
    }
}
