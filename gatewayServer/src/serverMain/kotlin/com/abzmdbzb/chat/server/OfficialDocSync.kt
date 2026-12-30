package com.abzmdbzb.chat.server

import com.abzmdbzb.chat.core.net.HttpRequest
import com.abzmdbzb.chat.core.net.HttpTransport
import com.abzmdbzb.chat.core.net.createHttpTransport
import com.abzmdbzb.chat.core.remote.RemoteModelReasoning
import com.abzmdbzb.chat.core.store.nowMillis
import com.abzmdbzb.chat.core.store.readTextFile
import com.abzmdbzb.chat.core.store.writeAtomicTextFile
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

// ---------------------------------------------------------------------------
// 上游官方文档模型参数（OpenAPI schema / 官方文档页 / 官方 Markdown）对齐
// 优先级：人工 manual > 本次自动同步的官方文档缓存 > 上游 /models 字段与规则兜底
// 结果独立缓存于 model_docs_cache.json，不修改 Key 配置、不影响 manual 记录。
// ---------------------------------------------------------------------------

@Serializable
data class OfficialDocSpec(
    val contextLength: Int? = null,
    val maxOutputTokens: Int? = null,
    val vision: Boolean? = null,
    val reasoningSpec: RemoteModelReasoning? = null,
    val budgetField: String? = null,
    val budgetMax: Int? = null,
    val sourceUrl: String = "",
    val syncedAt: Long = 0L,
) {
    val hasAny: Boolean
        get() = contextLength != null || maxOutputTokens != null || vision != null || reasoningSpec != null || budgetField != null
}

@Serializable
internal data class OfficialDocCacheFile(
    val models: Map<String, OfficialDocSpec> = emptyMap(),
)

object OfficialDocParsers {
    private val tierOrder = listOf("none", "minimal", "low", "medium", "high", "xhigh", "max")
    private val schemaKeyRegex = Regex("\"(?:type|enum|anyOf|allOf|oneOf|properties|default|maximum)\"")

    /** 从转义后的文本中找到 "key": { ... } 的完整 JSON 对象（跳过字符串内大括号）。 */
    internal fun objectValues(text: String, key: String): List<String> {
        val out = ArrayList<String>()
        val regex = Regex("\"" + Regex.escape(key) + "\"\\s*:\\s*\\{")
        for (m in regex.findAll(text)) {
            val start = m.range.last
            var depth = 0
            var inStr = false
            var esc = false
            var i = start
            while (i < text.length) {
                val c = text[i]
                if (inStr) {
                    when {
                        esc -> esc = false
                        c == '\\' -> esc = true
                        c == '"' -> inStr = false
                    }
                } else {
                    when (c) {
                        '"' -> inStr = true
                        '{' -> depth++
                        '}' -> {
                            depth--
                            if (depth == 0) {
                                out.add(text.substring(start, i + 1))
                                break
                            }
                        }
                    }
                }
                i++
            }
        }
        return out
    }

    private fun looksLikeSchema(obj: String): Boolean = schemaKeyRegex.containsMatchIn(obj)

    private fun switchReasoning(budgetField: String = "", budgetMax: Int = 0) = RemoteModelReasoning(
        supported = true,
        style = "switch",
        field = "chat_template_kwargs.enable_thinking",
        switchField = "chat_template_kwargs.enable_thinking",
        canDisable = true,
        disableMode = "switch",
        budgetField = budgetField,
        budgetMax = budgetMax,
    )

    fun enumReasoning(field: String, values: List<String>, note: String = ""): RemoteModelReasoning {
        val canDisable = "none" in values
        return RemoteModelReasoning(
            supported = true,
            style = "top_enum",
            field = field,
            tiers = values,
            canDisable = canDisable,
            disableMode = if (canDisable) "tier_none" else "",
            offTier = values.firstOrNull { it != "none" } ?: values.firstOrNull().orEmpty(),
            note = note,
        )
    }

    // ---- NIM：官方 -infer OpenAPI / build 模型页内嵌 schema ----

    fun parseNim(html: String, sourceUrl: String, now: Long = nowMillis()): OfficialDocSpec {
        val unesc = html.replace("\\\"", "\"")
        var reasoning: RemoteModelReasoning? = null
        var budgetField: String? = null
        var budgetMax: Int? = null

        val effortKeys = listOf("reasoning_effort", "reasoning_effort_level")
        for (key in effortKeys) {
            for (obj in objectValues(unesc, key)) {
                if (!looksLikeSchema(obj)) continue
                val em = Regex("\"enum\"\\s*:\\s*\\[([^\\]]*)\\]").find(obj) ?: continue
                val vals = Regex("\"([^\"]+)\"").findAll(em.groupValues[1]).map { it.groupValues[1] }.toList()
                if (vals.isNotEmpty()) {
                    reasoning = enumReasoning(key, vals, "官方 OpenAPI schema 实时对齐")
                    break
                }
            }
            if (reasoning != null) break
        }

        if (reasoning == null) {
            ctkLoop@ for (ctk in objectValues(unesc, "chat_template_kwargs")) {
                if (!looksLikeSchema(ctk)) continue
                for (k in listOf("enable_thinking", "thinking")) {
                    val km = Regex("\"$k\"\\s*:\\s*\\{").find(ctk) ?: continue
                    val seg = ctk.substring(km.range.first, (km.range.first + 400).coerceAtMost(ctk.length))
                    if (Regex("\"type\"\\s*:\\s*\"boolean\"").containsMatchIn(seg)) {
                        val swField = "chat_template_kwargs.$k"
                        reasoning = RemoteModelReasoning(
                            supported = true, style = "switch", field = swField, switchField = swField,
                            canDisable = true, disableMode = "switch", note = "官方 OpenAPI 思考开关",
                        )
                        break@ctkLoop
                    }
                }
            }
        }

        // 官方明确注明 enable_thinking=false 关不掉思考的 checkpoint（如 step-5-preview）
        if (reasoning?.style == "switch" && (
                unesc.contains("Reasoning remains enabled on this checkpoint") ||
                    (unesc.contains("does not stop reasoning") && unesc.contains("enable_thinking"))
            )
        ) {
            reasoning = RemoteModelReasoning(supported = true, style = "always", note = "官方说明思考在该 checkpoint 常开")
        }

        if (reasoning == null) {
            for (field in listOf("reasoning_budget", "thinking_budget")) {
                for (obj in objectValues(unesc, field)) {
                    if (!looksLikeSchema(obj)) continue
                    val bm = Regex("\"maximum\"\\s*:\\s*(\\d+)").find(obj)
                    budgetField = field
                    budgetMax = bm?.groupValues?.get(1)?.toIntOrNull()
                    break
                }
                if (budgetField != null) break
            }
            if (budgetField != null) {
                reasoning = switchReasoning(budgetField.orEmpty(), budgetMax ?: 0)
                budgetField = null
                budgetMax = null
            }
        }

        var maxOut: Int? = null
        for (obj in objectValues(unesc, "max_tokens")) {
            if (!looksLikeSchema(obj)) continue
            val mm = Regex("\"maximum\"\\s*:\\s*(\\d+)").find(obj) ?: continue
            val n = mm.groupValues[1].toIntOrNull()
            if (n != null && n in 4096..2_097_152) {
                maxOut = n
                break
            }
        }

        return OfficialDocSpec(
            maxOutputTokens = maxOut,
            reasoningSpec = reasoning,
            budgetField = budgetField,
            budgetMax = budgetMax,
            sourceUrl = sourceUrl,
            syncedAt = now,
        )
    }

    // ---- AMD：官方 Radeon Cloud Docs 模型页（HTML 表格 + Thinking 说明） ----

    private fun decodeEntities(s: String): String {
        var out = s
            .replace("&quot;", "\"")
            .replace("&#x27;", "'")
            .replace("&#39;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
        out = Regex("&#x([0-9a-fA-F]+);").replace(out) { m ->
            runCatching { m.groupValues[1].toInt(16).toChar().toString() }.getOrDefault("")
        }
        out = Regex("&#(\\d+);").replace(out) { m ->
            runCatching { m.groupValues[1].toInt().toChar().toString() }.getOrDefault("")
        }
        return out
    }

    private fun cleanHtml(s: String): String =
        decodeEntities(Regex("<[^>]+>").replace(s, " ")).replace(Regex("\\s+"), " ").trim()

    fun parseAmd(html: String, sourceUrl: String, now: Long = nowMillis()): OfficialDocSpec {
        val rows = Regex("<tr[^>]*>([\\s\\S]*?)</tr>").findAll(html).map { m ->
            Regex("<t[dh][^>]*>([\\s\\S]*?)</t[dh]>").findAll(m.groupValues[1])
                .map { cleanHtml(it.groupValues[1]) }.toList()
        }.filter { it.isNotEmpty() }.toList()

        var contextLen: Int? = null
        var vision: Boolean? = null
        var visionDeclared = false
        for (r in rows) {
            val label = r.firstOrNull().orEmpty()
            if (label.contains("Context length", ignoreCase = true)) {
                val num = Regex("([0-9][0-9,]{2,})").find(r.drop(1).joinToString(" "))
                contextLen = num?.groupValues?.get(1)?.replace(",", "")?.toIntOrNull() ?: contextLen
            }
            val inputModalities = label.equals("Input modalities", ignoreCase = true)
            if (inputModalities || (!visionDeclared && label.equals("Input", ignoreCase = true))) {
                val raw = r.drop(1).joinToString(" ").trim()
                if (raw.isNotEmpty() && !raw.startsWith("---")) {
                    // 只取分号/括号前的模态列表，避免 “text only; for images use …” 把纯文本模型误判为支持视觉
                    val value = raw.substringBefore(';').substringBefore('(').trim()
                    vision = value.contains("image", ignoreCase = true)
                    if (inputModalities) visionDeclared = true
                }
            }
        }

        val heading = Regex("<h([234])[^>]*>\\s*Thinking\\s*</h\\1>", RegexOption.IGNORE_CASE).find(html)
        var reasoning: RemoteModelReasoning? = null
        if (heading != null) {
            val level = heading.groupValues[1].toInt()
            val rest = html.substring(heading.range.last + 1)
            val nextHeading = Regex("<h([1-6])[^>]*>", RegexOption.IGNORE_CASE).findAll(rest)
                .firstOrNull { it.groupValues[1].toInt() <= level }
            val frag = if (nextHeading != null) rest.substring(0, nextHeading.range.first) else rest.take(20_000)
            val plain = cleanHtml(frag.replace(Regex("</t[dh]\\s*>"), " | ").replace(Regex("</tr\\s*>"), "\n"))
            val thRows = Regex("<tr[^>]*>([\\s\\S]*?)</tr>").findAll(frag).map { m ->
                Regex("<t[dh][^>]*>([\\s\\S]*?)</t[dh]>").findAll(m.groupValues[1])
                    .map { cleanHtml(it.groupValues[1]) }.toList()
            }.filter { it.size >= 2 }.toList()

            if (plain.contains("never thinks") || plain.contains("answers directly. It does not return separated thinking")) {
                reasoning = RemoteModelReasoning(supported = false, style = "none", note = "官方文档：该模型不产生思考")
            } else {
                val accepted = LinkedHashSet<String>()
                val rejected = mutableSetOf<String>()
                val tokenRegex = Regex("\\b(none|minimal|low|medium|high|xhigh|max)\\b")
                val pureTierCell = Regex("^(?:none|minimal|low|medium|high|xhigh|max)(?:\\s*[,，/|]\\s*(?:none|minimal|low|medium|high|xhigh|max))*$", RegexOption.IGNORE_CASE)
                for (r in thRows) {
                    val first = r.firstOrNull().orEmpty()
                    val outcome = r.drop(1).joinToString(" ")
                    if (first.equals("Value", true) || first.equals("reasoning_effort", true) || first.equals("Tier", true)) continue
                    // 横向档位表（每个 <th>/<td> 就是一个档位）与纵向“档位 | 结果”表都要识别
                    val transposedTiers = r.all { pureTierCell.matches(it.trim()) }
                    val toks = if (transposedTiers) r.flatMap { tokenRegex.findAll(it).map { m -> m.value }.toList() }
                        else tokenRegex.findAll(first).map { it.value }.toList()
                    if (toks.isEmpty()) continue
                    val isRejected = outcome.contains("400") || outcome.contains("422") || outcome.contains("❌") ||
                        outcome.contains("rejected", ignoreCase = true)
                    if (isRejected) rejected.addAll(toks) else accepted.addAll(toks)
                }

                // 显式散文句式兜底/补充（官方文档多处直接写出完整合法值）
                val proseLists = listOf(
                    Regex("Only ([^\\.]{1,140}?) are accepted").find(plain)?.groupValues?.get(1),
                    Regex("Every tier is accepted:\\s*([^\\.\\n]+)").find(plain)?.groupValues?.get(1),
                    Regex("reasoning_effort accepts\\s+([^\\.\\n]+)").find(plain)?.groupValues?.get(1),
                    Regex("accepts all seven values:\\s*([^\\.\\n]+)").find(plain)?.groupValues?.get(1),
                ).filterNotNull()
                for (txt in proseLists) {
                    val toks = tokenRegex.findAll(txt).map { it.value }.toList()
                    if (toks.size >= 2) accepted.addAll(toks)
                }
                // 逗号/竖线分隔的完整档位序列兜底
                if (accepted.isEmpty()) {
                    val seq = Regex("(?:none|minimal|low|medium|high|xhigh|max)(?:\\s*(?:,|\\|)\\s*(?:none|minimal|low|medium|high|xhigh|max))+").find(plain)
                    if (seq != null) accepted.addAll(tokenRegex.findAll(seq.value).map { it.value }.toList())
                }
                rejected.forEach { accepted.remove(it) }

                val textLow = plain.replace("’", "'")
                val noneStillThinks = Regex("none[^.]{0,50}(?:doesn.t turn thinking off|does not turn thinking off|still thinks)", RegexOption.IGNORE_CASE).containsMatchIn(textLow)
                val alwaysOn = plain.contains("Thinking is always on") && plain.contains("none of them changed the result")

                when {
                    alwaysOn -> reasoning = RemoteModelReasoning(supported = true, style = "always", note = "官方文档：思考常开，reasoning_effort 不改结果")
                    accepted.isNotEmpty() -> {
                        if (noneStillThinks) accepted.remove("none")
                        val ordered = tierOrder.filter { it in accepted }
                        if (ordered.isNotEmpty()) {
                            val canDisable = "none" in ordered && !noneStillThinks
                            reasoning = RemoteModelReasoning(
                                supported = true,
                                style = "top_enum",
                                field = "reasoning_effort",
                                tiers = ordered,
                                canDisable = canDisable,
                                disableMode = if (canDisable) "tier_none" else "",
                                offTier = ordered.firstOrNull { it != "none" } ?: ordered.first(),
                                note = "官方文档 Thinking 参数表实时对齐",
                            )
                        }
                    }
                }
                if (reasoning == null && plain.contains("chat_template_kwargs") && plain.contains("enable_thinking")) {
                    reasoning = switchReasoning()
                }
            }
        }

        return OfficialDocSpec(
            contextLength = contextLen,
            vision = vision,
            reasoningSpec = reasoning,
            sourceUrl = sourceUrl,
            syncedAt = now,
        )
    }

    // ---- Agnes：官方 Mintlify .md 文档 ----

    /** 官方用 512K / 1M / 256K 标记（与官方 512K=524288、65,536 同口径，按二进制换算）。 */
    internal fun parseCompactTokens(raw: String): Int? {
        val s = raw.replace("`", "").replace(",", "").trim().uppercase()
        val m = Regex("^([0-9]+(?:\\.[0-9]+)?)\\s*([KM]?)").find(s) ?: return null
        val n = m.groupValues[1].toDoubleOrNull() ?: return null
        val mult = when (m.groupValues[2]) {
            "K" -> 1024.0
            "M" -> 1024.0 * 1024.0
            else -> 1.0
        }
        val v = (n * mult).toLong()
        return if (v in 256..20_000_000L) v.toInt() else null
    }

    fun parseAgnes(md: String, sourceUrl: String, now: Long = nowMillis()): OfficialDocSpec {
        var ctx: Int? = null
        var maxOut: Int? = null
        var vision: Boolean? = null
        var reasoningSpec: RemoteModelReasoning? = null
        for (line in md.lineSequence()) {
            val t = line.trim()
            if (!t.startsWith("|")) continue
            val cells = t.trim('|').split('|').map { it.trim() }
            if (cells.size < 2) continue
            val label = cells[0]
            val value = cells[1]
            when {
                label.contains("上下文窗口") || label.contains("上下文长度") -> ctx = parseCompactTokens(value) ?: ctx
                label.startsWith("最大输出") -> maxOut = parseCompactTokens(value) ?: maxOut
                label == "输入模态" || label == "输入" -> if (value.isNotBlank() && !value.startsWith("---")) vision = value.contains("图像")
                label.equals("Reasoning", ignoreCase = true) -> {
                    reasoningSpec = if (value.contains("是") || value.equals("true", true)) {
                        switchReasoning()
                    } else {
                        RemoteModelReasoning(supported = false, style = "none")
                    }
                }
            }
        }
        return OfficialDocSpec(
            contextLength = ctx,
            maxOutputTokens = maxOut,
            vision = vision,
            reasoningSpec = reasoningSpec ?: if (md.contains("chat_template_kwargs") && md.contains("enable_thinking")) switchReasoning() else null,
            sourceUrl = sourceUrl,
            syncedAt = now,
        )
    }

    fun parseNimProse(md: String, sourceUrl: String, now: Long = nowMillis()): OfficialDocSpec {
        if (!md.contains("reasoning_effort")) return OfficialDocSpec(sourceUrl = sourceUrl, syncedAt = now)
        val tiers = setOf("none", "minimal", "low", "medium", "high", "xhigh", "max")
        val found = LinkedHashSet<String>()
        val positions = Regex("reasoning_effort").findAll(md).map { it.range.first }.take(8).toList()
        for (pos in positions) {
            val end = (pos + 260).coerceAtMost(md.length)
            val win = md.substring(pos, end)
            val plainSeq = Regex("((?:(?:none|minimal|low|medium|high|xhigh|max)\\s*[,、]\\s*)+(?:none|minimal|low|medium|high|xhigh|max))").find(win)
            if (plainSeq != null) {
                val toks = Regex("none|minimal|low|medium|high|xhigh|max").findAll(plainSeq.groupValues[1]).map { it.value }.toList()
                if (toks.size in 2..6) {
                    found.addAll(toks)
                    break
                }
            }
            val ticked = Regex("`([a-z]+)`").findAll(win).map { it.groupValues[1] }.filter { it in tiers }.toList()
            if (ticked.size >= 2) {
                val ordered = listOf("none", "minimal", "low", "medium", "high", "xhigh", "max")
                val inEnum = ordered.filter { it in ticked.toSet() }
                if (inEnum.size in 2..6) {
                    found.addAll(inEnum)
                    break
                }
            }
        }
        return if (found.size >= 2) {
            OfficialDocSpec(reasoningSpec = enumReasoning("reasoning_effort", found.toList(), "官方文档说明实时对齐"), sourceUrl = sourceUrl, syncedAt = now)
        } else {
            OfficialDocSpec(sourceUrl = sourceUrl, syncedAt = now)
        }
    }

    /** NIM /models 中 supported_endpoints 不含 chat/completions 的模型 ID（如 /v1/decisions、/v1/systemone）。 */
    fun nonChatEndpointModelIds(body: String): Set<String> {
        val json = Json { ignoreUnknownKeys = true; isLenient = true }
        val root = runCatching { json.parseToJsonElement(body) as? kotlinx.serialization.json.JsonObject }.getOrNull() ?: return emptySet()
        val arr = (root["data"] as? kotlinx.serialization.json.JsonArray)
            ?: (root["models"] as? kotlinx.serialization.json.JsonArray) ?: return emptySet()
        val out = mutableSetOf<String>()
        for (el in arr) {
            val obj = el as? kotlinx.serialization.json.JsonObject ?: continue
            val id = (obj["id"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: continue
            val eps = obj["supported_endpoints"] as? kotlinx.serialization.json.JsonArray ?: continue
            val paths = eps.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
            if (paths.isNotEmpty() && paths.none { it.endsWith("/chat/completions") }) out.add(id)
        }
        return out
    }

    internal fun slugKey(s: String): String = s.lowercase().filter { it.isLetterOrDigit() }

    internal fun nimSlugVariants(modelId: String): List<String> {
        val org = modelId.substringBefore('/')
        val name = modelId.substringAfter('/')
        val bases = linkedSetOf(name, name.replace(".", "_"), name.replace(".", "-"))
        val out = mutableListOf<String>()
        for (b in bases) out.add("$org-$b")
        return out
    }
}

class OfficialDocSync(
    private val dataDir: String,
    private val directTransport: HttpTransport = createHttpTransport(),
    private val fallbackProxyUrl: String = "",
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }
    private val cachePath = "$dataDir/model_docs_cache.json"
    private val cacheMutex = Any()
    private val specs = LinkedHashMap<String, OfficialDocSpec>()
    private val routePrefs = java.util.concurrent.ConcurrentHashMap<String, String>()

    init {
        runCatching {
            val txt = readTextFile(cachePath) ?: return@runCatching
            val parsed = json.decodeFromString<OfficialDocCacheFile>(txt)
            synchronized(cacheMutex) { specs.putAll(parsed.models) }
        }
    }

    fun snapshot(): Map<String, OfficialDocSpec> = synchronized(cacheMutex) { LinkedHashMap(specs) }

    private fun persistLocked() {
        runCatching { writeAtomicTextFile(cachePath, json.encodeToString(OfficialDocCacheFile(specs.toMap()))) }
    }

    private fun get(
        url: String,
        providerProxy: String = "",
        routeKey: String = "",
        timeoutMs: Long = 12_000L,
        accept: String = "text/html,application/json,*/*",
        validate: (String) -> Boolean = { true },
    ): String? {
        val headers = mapOf(
            "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
            "Accept" to accept,
        )
        val baseOrder = mutableListOf<String>()
        if (providerProxy.isNotBlank()) baseOrder.add(providerProxy)
        baseOrder.add("") // 直连
        if (fallbackProxyUrl.isNotBlank() && fallbackProxyUrl != providerProxy) baseOrder.add(fallbackProxyUrl)
        val preferred = routeKey.takeIf { it.isNotBlank() }?.let { routePrefs[it] }
        val order = if (preferred != null && preferred in baseOrder) listOf(preferred) + baseOrder.filter { it != preferred } else baseOrder
        for (px in order) {
            val t: HttpTransport = if (px.isBlank()) directTransport else runCatching { createHttpTransport(px) }.getOrNull() ?: continue
            val res = runCatching {
                kotlinx.coroutines.runBlocking {
                    t.execute(HttpRequest(url = url, method = "GET", headers = headers, readTimeoutMs = timeoutMs))
                }
            }.getOrNull() ?: continue
            // 防 CDN 软 200 假成功壳：必须通过内容校验才接受该路由
            if (res.isSuccessful && res.body.isNotBlank() && validate(res.body)) {
                if (routeKey.isNotBlank()) routePrefs[routeKey] = px
                return res.body
            }
        }
        return null
    }

    suspend fun syncProvider(provider: com.abzmdbzb.chat.core.model.ProviderConfig, modelIds: Collection<String>): Map<String, OfficialDocSpec> =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val channel = LegacyBridge.officialChannel(provider) ?: return@withContext emptyMap()
            val out = LinkedHashMap<String, OfficialDocSpec>()
            val ids = modelIds.map { it.trim() }.filter { LegacyBridge.isChatModel(it) }.distinct()
            if (ids.isEmpty()) return@withContext emptyMap()

            when (channel) {
                "nvidia" -> {
                    for (id in ids) {
                        val rawId = id.removePrefix(provider.upstreamModelStripPrefix.trim())
                        var found: OfficialDocSpec? = null
                        for (slug in OfficialDocParsers.nimSlugVariants(rawId).take(3)) {
                            val url = "https://docs.api.nvidia.com/nim/reference/$slug-infer"
                            val html = get(url, routeKey = "nvidia", timeoutMs = 15_000L) { body ->
                                val u = body.replace("\\\"", "\"")
                                (u.contains("\"properties\"") || u.contains("\"enum\"")) && (u.contains("reasoning") || u.contains("max_tokens"))
                            }
                            if (html != null) {
                                val spec = OfficialDocParsers.parseNim(html, url)
                                if (spec.reasoningSpec != null || spec.maxOutputTokens != null) {
                                    found = spec
                                    break
                                }
                            }
                        }
                        if (found == null) {
                            val org = rawId.substringBefore('/')
                            val name = rawId.substringAfter('/')
                            val buildCandidates = listOf(name, name.replace(".", "_"), name.replace(".", "-")).distinct()
                            for (bn in buildCandidates) {
                                val url = "https://build.nvidia.com/$org/$bn"
                                val html = get(url, routeKey = "nvidia")
                                if (html != null && html.length > 5000) {
                                    val spec = OfficialDocParsers.parseNim(html, url)
                                    if (spec.reasoningSpec != null || spec.maxOutputTokens != null) {
                                        found = spec
                                        break
                                    }
                                }
                            }
                            if (found == null) {
                                // OpenAPI 为通用模板（未声明 reasoning_effort 枚举）时，解析官方 .md 说明中的档位枚举
                                for (bn in buildCandidates) {
                                    val url = "https://build.nvidia.com/$org/$bn.md"
                                    val md = get(url, routeKey = "nvidia", accept = "text/markdown,*/*") { it.contains("reasoning_effort") }
                                    if (md != null && md.length > 1000) {
                                        val spec = OfficialDocParsers.parseNimProse(md, url)
                                        if (spec.reasoningSpec != null) {
                                            found = spec
                                            break
                                        }
                                    }
                                }
                            }
                        }
                        if (found != null) out[id] = found
                    }
                }
                "amd" -> {
                    // 从官方模型页侧栏收集全部模型 slug，再按去标点归一键匹配，避免硬编码 slug
                    val seedUrl = "https://amd-aim.github.io/radeon-cloud-docs/models/gemma-4-31b-it/"
                    val seedHtml = get(seedUrl, routeKey = "amd")
                    val slugs = LinkedHashSet<String>()
                    slugs.add("gemma-4-31b-it")
                    if (seedHtml != null) {
                        for (m in Regex("href=\"[^\"]*?/models/([a-zA-Z0-9_\\-]+)/\"").findAll(seedHtml)) {
                            slugs.add(m.groupValues[1])
                        }
                    }
                    val byKey = slugs.associateBy { OfficialDocParsers.slugKey(it) }
                    for (id in ids) {
                        val rawId = id.removePrefix(provider.upstreamModelStripPrefix.trim())
                        val slug = byKey[OfficialDocParsers.slugKey(rawId)]
                            ?: listOf(rawId.lowercase(), rawId.lowercase().replace(".", "-")).firstOrNull()
                        val url = "https://amd-aim.github.io/radeon-cloud-docs/models/$slug/"
                        val html = get(url, routeKey = "amd")
                        if (html != null) {
                            val spec = OfficialDocParsers.parseAmd(html, url)
                            if (spec.hasAny) out[id] = spec
                        }
                    }
                }
                "agnes" -> {
                    val ovUrl = "https://www.agnes-ai.com/zh-Hans/docs/overview"
                    val ov = get(ovUrl, provider.proxyUrl.trim(), routeKey = "agnes")
                    val navSlugs = LinkedHashSet<String>()
                    if (ov != null) {
                        for (m in Regex("\"/zh-Hans/docs/([a-zA-Z0-9\\-]+)\"").findAll(ov)) navSlugs.add(m.groupValues[1])
                    }
                    val byKey = navSlugs.associateBy { OfficialDocParsers.slugKey(it) }
                    for (id in ids) {
                        val key = OfficialDocParsers.slugKey(id)
                        val slug = byKey[key]
                        val candidates = mutableListOf<String>()
                        if (slug != null) candidates.add(slug)
                        // agnes-2.5-flash 文档页已合并进 3.0-flash，但 URL 仍返回有效参数页
                        candidates.add("agnes-" + id.removePrefix("agnes-").replace(".", ""))
                        var spec: OfficialDocSpec? = null
                        for (s in candidates.distinct()) {
                            val url = "https://www.agnes-ai.com/zh-Hans/docs/$s.md"
                            val txt = get(url, provider.proxyUrl.trim(), routeKey = "agnes")
                            if (txt != null && txt.length > 500 && !txt.trimStart().startsWith("<!DOCTYPE")) {
                                val parsed = OfficialDocParsers.parseAgnes(txt, url)
                                if (parsed.hasAny) {
                                    // theta 文档未写上下文数值时不覆盖，只采用解析到的字段
                                    spec = parsed
                                    break
                                }
                            }
                        }
                        if (spec != null) out[id] = spec
                    }
                }
            }

            if (out.isNotEmpty()) {
                synchronized(cacheMutex) {
                    out.forEach { (k, v) -> specs[k] = v }
                    persistLocked()
                }
            }
            out
        }
}
