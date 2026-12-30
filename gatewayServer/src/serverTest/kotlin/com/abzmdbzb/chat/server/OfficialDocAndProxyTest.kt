package com.abzmdbzb.chat.server

import com.abzmdbzb.chat.core.net.HttpRequest
import com.abzmdbzb.chat.core.net.HttpResult
import com.abzmdbzb.chat.core.net.HttpTransport
import com.abzmdbzb.chat.core.model.GatewayConfig
import com.abzmdbzb.chat.core.model.KeyConfig
import com.abzmdbzb.chat.core.model.ProtocolType
import com.abzmdbzb.chat.core.model.ProviderConfig
import com.abzmdbzb.chat.core.engine.GatewayEngine
import com.abzmdbzb.chat.core.store.nowMillis
import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.Role
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OfficialDocAndProxyTest {
    @Test fun adaptiveRoutesShareNodesButIsolateOutcomes() {
        val rank = NodeRank()
        val options = mapOf("a" to 100L, "b" to 120L)
        fun pick(m: String) = rank.pick(m, options, 100L)
        check(pick("m") == "a")
        rank.begin("a")
        check(pick("m") == "b")
        rank.end("a")
        rank.sample("m", "a", 900L, 100L)
        check(pick("m") == "b")
        check(pick("other") == "a")
        check(rank.pick("m", options, 4000000L) == "a")
        check(rank.pick("m", emptyMap(), 100L) == null)
    }

    @Test fun probeRequiresPayload() {
        check(!probeOutput("""data: {"choices":[{"delta":{"role":"assistant"}}]}"""))
        check(!probeOutput("""{"error":{"message":"failed"}}"""))
        check(!probeOutput("data: [DONE]"))
        check(probeOutput("""data: {"choices":[{"delta":{"reasoning_content":"x"}}]}"""))
        check(probeOutput("""{"choices":[{"message":{"content":"ok"}}]}"""))
    }

    @Test
    fun nimOpenApiSchemaExtractsTiersSwitchBudgetAndMaxTokens(): Unit {
        val html = """
            {"requestBody":{"content":{"application/json":{"schema":{"type":"object","properties":{
              "max_tokens":{"type":"integer","maximum":65536},
              "reasoning_effort":{"type":"string","enum":["low","medium","high","max"],"default":"low"}
            }}}}}}
        """.trimIndent()
        val spec = OfficialDocParsers.parseNim(html, "https://docs.api.nvidia.com/x")
        assertEquals(65536, spec.maxOutputTokens)
        assertNotNull(spec.reasoningSpec)
        assertEquals("top_enum", spec.reasoningSpec!!.style)
        assertEquals(listOf("low", "medium", "high", "max"), spec.reasoningSpec!!.tiers)
        assertEquals("low", spec.reasoningSpec!!.offTier)
        assertFalse(spec.reasoningSpec!!.canDisable)

        val ctk = """
            {"schema":{"type":"object","properties":{"chat_template_kwargs":{"type":"object","properties":{
              "enable_thinking":{"type":"boolean","default":true}
            }}}}}
        """.trimIndent()
        val sw = OfficialDocParsers.parseNim(ctk, "https://build.nvidia.com/b").reasoningSpec
        assertNotNull(sw)
        assertEquals("switch", sw!!.style)
        assertEquals("chat_template_kwargs.enable_thinking", sw.switchField)
        assertTrue(sw.canDisable)

        val always = OfficialDocParsers.parseNim(
            ctk + "<p>Reasoning remains enabled on this checkpoint. Do not set enable_thinking=false: it does not stop reasoning generation.</p>",
            "https://build.nvidia.com/step",
        ).reasoningSpec
        assertNotNull(always)
        assertEquals("always", always!!.style)
        assertFalse(always.canDisable)

        // 示例 payload 不应被当成 schema（无 type/enum 的嵌套布尔示例）
        val exampleOnly = """{"chat_template_kwargs":{"enable_thinking":true}}"""
        assertNull(OfficialDocParsers.parseNim(exampleOnly, "x").reasoningSpec)

        val prose = "Thinking budget is controlled by `reasoning_effort`, which accepts `low`, `high`, or `max`."
        val ps = OfficialDocParsers.parseNimProse(prose, "md")
        assertEquals(listOf("low", "high", "max"), ps.reasoningSpec?.tiers)
    }

    @Test
    fun amdOfficialThinkingTablesMapExactAcceptedValues(): Unit {
        val page = """
            <html><body>
            <table><tr><td>Context length</td><td>262,144 tokens</td></tr></table>
            <h2 id="thinking">Thinking</h2>
            <p>Thinking is on unless you turn it down</p>
            <table>
              <tr><td>Value</td><td>Notes</td></tr>
              <tr><td>none</td><td>✅ thinking off, answers directly</td></tr>
              <tr><td>low</td><td>✅</td></tr>
              <tr><td>medium</td><td>✅</td></tr>
              <tr><td>xhigh</td><td>✅ longest tier</td></tr>
              <tr><td>high minimal max</td><td>❌ 400</td></tr>
            </table>
            <h2 id="limits">Limits</h2></body></html>
        """.trimIndent()
        val s = OfficialDocParsers.parseAmd(page, "url")
        assertEquals(262144, s.contextLength)
        assertNotNull(s.reasoningSpec)
        assertEquals(listOf("none", "low", "medium", "xhigh"), s.reasoningSpec!!.tiers)
        assertTrue(s.reasoningSpec!!.canDisable)

        val hy4 = """
            <h2>Thinking</h2><table>
              <tr><td>reasoning_effort</td><td>Result</td></tr>
              <tr><td>omitted, medium, high, xhigh, max</td><td>thinks</td></tr>
              <tr><td>none</td><td>does not think</td></tr>
              <tr><td>minimal, low</td><td>400</td></tr>
            </table><h2>Limits</h2>
        """.trimIndent()
        val h = OfficialDocParsers.parseAmd(hy4, "url").reasoningSpec
        assertNotNull(h)
        assertEquals(listOf("none", "medium", "high", "xhigh", "max"), h!!.tiers)

        val glm = """
            <h2>Thinking</h2><table>
              <tr><td>Tier</td><td>Notes</td></tr>
              <tr><td>low</td><td></td></tr>
              <tr><td>medium</td><td></td></tr>
              <tr><td>high</td><td>the longest tier</td></tr>
            </table><p>Only low, medium and high are accepted — nothing else. xhigh gives 422 and none gives 422.</p><h2>Limits</h2>
        """.trimIndent()
        val g = OfficialDocParsers.parseAmd(glm, "url").reasoningSpec
        assertNotNull(g)
        assertEquals(listOf("low", "medium", "high"), g!!.tiers)

        val muse = """
            <h2>Thinking</h2><p>The model always thinks before it answers.</p><table>
              <tr><td>omitted, xhigh, max</td><td>xhigh, the longest</td></tr>
              <tr><td>high</td><td>high</td></tr>
              <tr><td>medium</td><td>medium</td></tr>
              <tr><td>low, minimal, none</td><td>low, the shortest</td></tr>
            </table><p>none doesn’t turn thinking off — none and enable_thinking false still thinks.</p><h2>Limits</h2>
        """.trimIndent()
        val m = OfficialDocParsers.parseAmd(muse, "url").reasoningSpec
        assertNotNull(m)
        assertFalse(m!!.tiers.contains("none"))
        assertFalse(m.canDisable)
        assertTrue(m.tiers.contains("minimal"))
        assertTrue(m.tiers.contains("max"))

        val never = OfficialDocParsers.parseAmd(
            "<h2>Thinking</h2><p>This model answers directly. It does not return separated thinking.</p><h2>L</h2>", "u",
        ).reasoningSpec
        assertNotNull(never)
        assertFalse(never!!.supported)
    }

    @Test
    fun amdThinkingHeadingsAtAnyLevelAndTransposedTierTablesParse() {
        val deepseek = """
            <h3 id="thinking">Thinking</h3>
            <p>Omitting <code>reasoning_effort</code> means no thinking. This endpoint accepts all seven values:</p>
            <table><thead><tr><th>none</th><th>minimal</th><th>low</th><th>medium</th><th>high</th><th>xhigh</th><th>max</th></tr></thead>
            <tbody><tr><td>✅</td><td>✅</td><td>✅</td><td>✅</td><td>✅</td><td>✅</td><td>✅</td></tr></tbody></table>
            <h3 id="messages">messages</h3><p>next section</p>
        """.trimIndent()
        val ds = OfficialDocParsers.parseAmd(deepseek, "u").reasoningSpec
        assertNotNull(ds)
        assertEquals("top_enum", ds!!.style)
        assertEquals(listOf("none", "minimal", "low", "medium", "high", "xhigh", "max"), ds.tiers)
        assertTrue(ds.canDisable)

        val gemma = """
            <h3 id="thinking">Thinking</h3>
            <p>Thinking is off by default. To turn it on, send {"chat_template_kwargs": {"enable_thinking": true}}.</p>
            <h3 id="image-input">Image input</h3>
        """.trimIndent()
        val gm = OfficialDocParsers.parseAmd(gemma, "u").reasoningSpec
        assertNotNull(gm)
        assertEquals("switch", gm!!.style)
        assertEquals("chat_template_kwargs.enable_thinking", gm.switchField)

        val mimo = """
            <h3>Thinking</h3><p>Thinking is always on. reasoning_effort is accepted with any value, but in tests none of them changed the result.</p>
            <h3>messages</h3>
        """.trimIndent()
        assertEquals("always", OfficialDocParsers.parseAmd(mimo, "u").reasoningSpec?.style)

        val flashNext = """
            <h3 id="thinking">Thinking</h3>
            <p><code>reasoning_effort</code> accepts <code>none</code> <code>minimal</code> <code>low</code> <code>medium</code> <code>high</code> <code>xhigh</code> <code>max</code>.</p>
            <p>To skip thinking, send reasoning_effort: "none".</p><h3>messages</h3>
        """.trimIndent()
        val fn = OfficialDocParsers.parseAmd(flashNext, "u").reasoningSpec
        assertNotNull(fn)
        assertEquals(7, fn!!.tiers.size)
        assertTrue(fn.canDisable)

        val direct = """
            <h3 id="thinking">Thinking</h3>
            <p>This model answers directly. It does not return separated thinking.</p><h3>messages</h3>
        """.trimIndent()
        val dr = OfficialDocParsers.parseAmd(direct, "u").reasoningSpec
        assertNotNull(dr)
        assertFalse(dr!!.supported)

        val textOnly = """
            <table>
              <tr><td>Input modalities</td><td>text only</td></tr>
              <tr><td>Input</td><td>text only; for images use other-model</td></tr>
            </table>
        """.trimIndent()
        assertEquals(false, OfficialDocParsers.parseAmd(textOnly, "u").vision)

        val textAndImage = """
            <table>
              <tr><td>Input modalities</td><td>text, image</td></tr>
              <tr><td>Input</td><td>text only; legacy note</td></tr>
            </table>
        """.trimIndent()
        assertEquals(true, OfficialDocParsers.parseAmd(textAndImage, "u").vision)
    }

    @Test
    fun agnesMdSpecsAndNonChatEndpointFilters(): Unit {
        val md = """
            | 项目 | 数值 |
            | - | - |
            | 上下文长度 | 1M Token |
            | 最大输出长度 | 256K Token |
            | 输入模态 | 文本、图像、视频画面 |
            | Reasoning | 是 |
        """.trimIndent()
        val s = OfficialDocParsers.parseAgnes(md, "url")
        assertEquals(1048576, s.contextLength)
        assertEquals(262144, s.maxOutputTokens)
        assertEquals(true, s.vision)
        assertEquals("switch", s.reasoningSpec?.style)
        assertEquals(524288, OfficialDocParsers.parseCompactTokens("`512K`"))
        assertEquals(65536, OfficialDocParsers.parseCompactTokens("`65,536`"))

        val body = """
            {"data":[
              {"id":"nvidia/nemotron-3.5-decision-8b","supported_endpoints":["/v1/decisions","/v1/systemone"]},
              {"id":"z-ai/glm-5.3-flash","supported_endpoints":["/v1/chat/completions"]},
              {"id":"no-endpoint"}
            ]}
        """.trimIndent()
        val nonChat = OfficialDocParsers.nonChatEndpointModelIds(body)
        assertEquals(setOf("nvidia/nemotron-3.5-decision-8b"), nonChat)
        assertFalse(LegacyBridge.isChatModel("bigcode/starcoder2-15b"))
        assertFalse(LegacyBridge.isChatModel("nvidia/ai-synthetic-video-detector"))
        assertTrue(LegacyBridge.isChatModel("qwen/qwen4-35b-a3b"))
    }

    @Test
    fun mihomoConfigJsonAndPrivacyMaskAreCorrect(): Unit {
        val dir = Files.createTempDirectory("mh-mgr-test").toFile()
        try {
            val mgr = MihomoProxyManager(dir.absolutePath)
            val secretUrl = "https://example.com/api?token=supersecretvalue123456"
            val masked = MihomoProxyManager.maskSubscriptionUrl(secretUrl)
            assertFalse(masked.contains("supersecretvalue"), masked)
            assertTrue(MihomoProxyManager.isRealNodeName("🇯🇵日本高速01|CTCU", "Vless"))
            assertFalse(MihomoProxyManager.isRealNodeName("剩余流量：647 GB", "Vless"))
            assertFalse(MihomoProxyManager.isRealNodeName("直连", "DIRECT"))
            assertEquals("MODEL-SLOT-1", MihomoProxyManager.groupForSlot(0))
            assertEquals("PROBE-SLOT-1", MihomoProxyManager.groupForSlot(MihomoProxyManager.MODEL_SLOTS))

            val ports = (0 until MihomoProxyManager.TOTAL_SLOTS).associateWith { 19000 + it }
            val cfgText = mgr.buildConfigJson(ports, 19080, "sec-abc", secretUrl, 21600)
            val root = Json.parseToJsonElement(cfgText).jsonObject
            assertEquals(0, root["mixed-port"]?.jsonPrimitive?.content?.toInt())
            val listeners = root["listeners"]!!.jsonArray
            val groups = root["proxy-groups"]!!.jsonArray
            assertEquals(MihomoProxyManager.TOTAL_SLOTS, listeners.size)
            assertEquals(MihomoProxyManager.TOTAL_SLOTS, groups.size)
            assertEquals(secretUrl, root["proxy-providers"]!!.jsonObject["sub"]!!.jsonObject["url"]!!.jsonPrimitive.content)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun engineModelTransportResolverRoutesPerModelAndProbeAcceptsReasoning(): Unit = runBlocking {
        val callsA = AtomicInteger()
        val callsB = AtomicInteger()
        val directCalls = AtomicInteger()
        val okJson = """{"choices":[{"message":{"role":"assistant","content":"hi"},"finish_reason":"stop"}]}"""
        val mk = { counter: AtomicInteger ->
            object : HttpTransport {
                override suspend fun execute(request: HttpRequest): HttpResult {
                    counter.incrementAndGet()
                    return HttpResult(200, okJson)
                }
                override fun stream(request: HttpRequest): Flow<String> = kotlinx.coroutines.flow.flow {
                    counter.incrementAndGet()
                    emit("""data: {"choices":[{"delta":{"content":"hi"}}]}""")
                    emit("""data: {"choices":[{"delta":{},"finish_reason":"stop"}]}""")
                    emit("data: [DONE]")
                }
            }
        }
        val ta = mk(callsA)
        val tb = mk(callsB)
        val direct = mk(directCalls)
        val engine = GatewayEngine(
            direct,
            modelTransportResolver = { _, model ->
                when (model) {
                    "m-a" -> ta
                    "m-b" -> tb
                    else -> null
                }
            },
        )
        val provider = ProviderConfig(
            id = "p", baseUrl = "https://up.test/v1", protocol = ProtocolType.OPENAI,
            keys = listOf(KeyConfig(apiKey = "k")), models = listOf("m-a", "m-b", "m-c"),
        )
        val cfg = GatewayConfig(providers = listOf(provider))
        val prompt = listOf(ChatMessage(role = Role.USER, content = "ping"))
        engine.chat(cfg, "m-a", prompt)
        engine.chat(cfg, "m-b", prompt)
        engine.chat(cfg, "m-c", prompt)
        assertEquals(1, callsA.get())
        assertEquals(1, callsB.get())
        assertEquals(1, directCalls.get())

        // 只有 reasoning 非空的非流式响应也应判探针成功
        val reasonOnly = object : HttpTransport {
            override suspend fun execute(request: HttpRequest) =
                HttpResult(200, """{"choices":[{"message":{"role":"assistant","content":"","reasoning_content":"思考完成"},"finish_reason":"stop"}]}""")
            override fun stream(request: HttpRequest): Flow<String> = throw UnsupportedOperationException()
        }
        assertTrue(GatewayEngine(reasonOnly).probeModel(provider, provider.keys.first(), "m-a").success)
    }

    @Test
    fun removedModelNotReAddedByDiscoveryAndRecoversViaProbeOnce(): Unit = runBlocking {
        var functionAlive = false
        val listed = """{"data":[{"id":"nvidia/nemotron-3-ultra-550b-a55b"}]}"""
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/models") { ex ->
            val b = listed.toByteArray()
            ex.sendResponseHeaders(200, b.size.toLong())
            ex.responseBody.use { it.write(b) }
        }
        server.createContext("/v1/chat/completions") { ex ->
            val req = String(ex.requestBody.readBytes())
            val ok = if (req.contains("ultra")) functionAlive else true
            val body = if (ok) """{"choices":[{"message":{"role":"assistant","content":"pong"},"finish_reason":"stop"}]}"""
                else """{"status":404,"title":"Not Found","detail":"Function '8c5526a6': Not found for account 'acct'"}"""
            val b = body.toByteArray()
            ex.sendResponseHeaders(if (ok) 200 else 404, b.size.toLong())
            ex.responseBody.use { it.write(b) }
        }
        server.start()
        val dir = Files.createTempDirectory("flap-test").toFile()
        var ctrl: ServerController? = null
        try {
            File(dir, "server_config.json").writeText(
                """{"host":"127.0.0.1","port":18792,"probeEnabled":false,"discoveryEnabled":false,"autoRouteEnabled":false,"maxConcurrentChats":2}""",
            )
            val testCfg = GatewayConfig(
                providers = listOf(ProviderConfig(
                    id = "nv", name = "NVIDIA NIM", protocol = ProtocolType.OPENAI,
                    baseUrl = "http://127.0.0.1:${server.address.port}/v1",
                    keys = listOf(KeyConfig(id = "k1", apiKey = "fake-key")),
                    models = listOf("nvidia/nemotron-3-ultra-550b-a55b"),
                )),
                defaultModel = "nvidia/nemotron-3-ultra-550b-a55b",
            )
            File(dir, "gateway_config.json").writeText(Json { encodeDefaults = true }.encodeToString(GatewayConfig.serializer(), testCfg))
            // 初始：ultra 已被探针标记为 removed 且不在可用列表中；但上游静态 /models 仍列出 ultra
            val removedRec = com.abzmdbzb.chat.server.ModelCapabilityRecord(
                modelId = "nvidia/nemotron-3-ultra-550b-a55b", providerId = "nv",
                providerName = "NVIDIA NIM", status = "removed", consecutiveMisses = 2, lastSeenAt = nowMillis(),
            )
            com.abzmdbzb.chat.server.ModelRegistryStore(dir.absolutePath).saveRegistry(listOf(removedRec))
            val removedCfg = testCfg.copy(providers = listOf(testCfg.providers.first().copy(models = emptyList())))
            File(dir, "gateway_config.json").writeText(Json { encodeDefaults = true }.encodeToString(GatewayConfig.serializer(), removedCfg))

            val c3 = ServerController(dataDir = dir.absolutePath, autoStart = false, headless = true)
            ctrl = c3
            assertEquals("removed", c3.automation.modelRecord("nvidia/nemotron-3-ultra-550b-a55b")?.status)
            repeat(3) { c3.automation.runDiscoveryNow() }
            assertTrue("nvidia/nemotron-3-ultra-550b-a55b" !in c3.config.providers.single().models, "discovery 不得把探针下线的模型重新塞回列表")
            assertEquals("removed", c3.automation.modelRecord("nvidia/nemotron-3-ultra-550b-a55b")?.status)

            // 真实请求恢复后，probe 探测 removed 记录并自动恢复、加回列表一次
            functionAlive = true
            c3.automation.runProbeNow()
            assertEquals("active", c3.automation.modelRecord("nvidia/nemotron-3-ultra-550b-a55b")?.status)
            assertTrue("nvidia/nemotron-3-ultra-550b-a55b" in c3.config.providers.single().models)
        } finally {
            ctrl?.shutdown()
            server.stop(0)
            dir.deleteRecursively()
        }
    }
}
