package com.abzmdbzb.chat.server

import com.abzmdbzb.chat.core.catalog.ModelValidator
import com.abzmdbzb.chat.core.engine.GatewayEngine
import com.abzmdbzb.chat.core.model.GatewayConfig
import com.abzmdbzb.chat.core.model.KeyConfig
import com.abzmdbzb.chat.core.model.ProviderConfig
import com.abzmdbzb.chat.core.model.ProtocolType
import com.abzmdbzb.chat.core.store.nowMillis
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

data class EmbeddingOutcome(
    val model: String,
    val providerName: String,
    val vectors: List<List<Float>>,
)

/** 实测可用的嵌入模型目录；unavailable 记录目录里出现但本次实测失败的模型与真实上游原因。 */
data class EmbeddingCatalog(
    val available: List<String>,
    val unavailable: List<Pair<String, String>>,
)

/**
 * 网关嵌入模型路由：
 * - 显式指定模型时按渠道前缀 / 模型列表定位渠道；
 * - auto 时并发读取各 OpenAI 兼容渠道的上游 /models，挑出可用的嵌入模型并实际探测一次；
 * - 记住成功路由，后续请求直接复用，失败再重新发现。
 */
class EmbeddingService(private val engine: GatewayEngine) {
    private data class Route(
        val providerId: String,
        val modelId: String,
        val wireModel: String,
    )

    private data class ProviderDiscovery(
        val routes: List<Route>,
        val aliases: Map<String, List<String>>,
        val failures: Map<String, String> = emptyMap(),
    )

    private val json = Json { ignoreUnknownKeys = true }
    private val cacheMutex = Mutex()
    private var autoRoutes: List<Route> = emptyList()
    private var autoAliases: Map<String, List<String>> = emptyMap()
    private var autoDiscoveredAt: Long = 0L
    /** 后台刷新中的标记：避免并发请求同时触发整轮上游探测。 */
    private var autoRefreshing = false
    private var catalogCache: EmbeddingCatalog? = null
    private var catalogCachedAt: Long = 0L

    /**
     * 供客户端展示的嵌入模型目录：只把实测能返回向量的模型放入 available；
     * 上游目录里存在但实测失败（如 NIM 404 Function Not found / DEGRADED）的放入 unavailable 并附真实原因，避免误选必挂模型。
     */
    suspend fun discoveredModels(config: GatewayConfig): EmbeddingCatalog {
        val cached = cacheMutex.withLock {
            catalogCache?.takeIf { nowMillis() - catalogCachedAt < CATALOG_CACHE_TTL_MS }
        }
        if (cached != null) return cached
        val declared = providers(config).flatMap { p ->
            p.models.filter { isEmbeddingModelName(it) }.map { model ->
                val prefix = p.upstreamModelStripPrefix.trim()
                if (prefix.isNotEmpty() && !model.startsWith(prefix)) prefix + model else model
            }
        }
        val discovered = discover(config, catalogOnly = false)
        val okIds = (discovered.first.map { it.modelId } + declared).distinct()
        val okSet = okIds.toSet()
        val unavailable = discovered.third.entries
            .filter { it.key !in okSet }
            .map { it.key to it.value }
            .sortedBy { it.first }
        val result = EmbeddingCatalog(available = okIds, unavailable = unavailable)
        cacheMutex.withLock {
            catalogCache = result
            catalogCachedAt = nowMillis()
        }
        return result
    }

    suspend fun embed(
        config: GatewayConfig,
        requestedModel: String,
        inputs: List<String>,
        dimensions: Int? = null,
        inputType: String? = null,
        modality: String? = null,
    ): Result<EmbeddingOutcome> {
        if (inputs.isEmpty()) return Result.failure(IllegalArgumentException("嵌入输入不能为空"))
        if (inputs.size > MAX_INPUTS) return Result.failure(IllegalArgumentException("单次嵌入最多 $MAX_INPUTS 条文本"))
        val textChars = inputs.filterNot { it.startsWith("data:image/") }.sumOf { it.length }
        if (textChars > MAX_TOTAL_CHARS) return Result.failure(IllegalArgumentException("单次嵌入文本总长度不能超过 $MAX_TOTAL_CHARS 字符"))
        if (inputs.filter { it.startsWith("data:image/") }.any { it.length > MAX_IMAGE_DATA_URI_CHARS }) {
            return Result.failure(IllegalArgumentException("单张嵌入图片 data URI 过大"))
        }

        val cleanModel = requestedModel.trim()
        val failures = ArrayList<String>()

        if (cleanModel.isNotEmpty() && !cleanModel.equals("auto", ignoreCase = true)) {
            // NIM 文档支持 -query / -passage 后缀指定 input_type；线上托管端点不接受带后缀的 model 名（返回 404），
            // 统一剥离后缀转为 input_type 字段发送，兼容托管与自托管 NIM。
            val baseCandidate = when {
                cleanModel.endsWith("-query", ignoreCase = true) -> cleanModel.dropLast("-query".length)
                cleanModel.endsWith("-passage", ignoreCase = true) -> cleanModel.dropLast("-passage".length)
                else -> cleanModel
            }
            val suffixInputType = when {
                inputType != null -> inputType
                cleanModel.endsWith("-query", ignoreCase = true) -> "query"
                cleanModel.endsWith("-passage", ignoreCase = true) -> "passage"
                else -> null
            }
            val direct = configuredRoutes(config, baseCandidate)
            if (direct.isNotEmpty()) {
                val outcome = tryRoutes(config, direct, inputs, dimensions, failures, suffixInputType, modality)
                if (outcome != null) return Result.success(outcome)
                // 已明确归属渠道：只返回该渠道的真实错误，绝不跨渠道盲试后拿别的渠道错误误导用户
                return Result.failure(IllegalStateException(failures.firstOrNull() ?: "嵌入模型不可用：$cleanModel"))
            }
            // 渠道前缀/声明未命中时，用上游实际发现的目录解析归属（含别名/大小写/单字符偏差），绝不发给无关渠道
            val (routes, aliases) = discover(config, catalogOnly = true)
            val availableIds = routes.map { it.modelId }.distinct()
            val exactRoute = routes.firstOrNull { it.modelId == baseCandidate || it.wireModel == baseCandidate }
            val validation = if (exactRoute == null) ModelValidator.validate(baseCandidate, availableIds, aliases) else null
            val resolvedRoute = exactRoute
                ?: validation?.exactId?.let { id -> routes.firstOrNull { it.modelId == id } }
            if (resolvedRoute != null) {
                val outcome = tryRoutes(
                    config, listOf(resolvedRoute), inputs, dimensions, failures,
                    suffixInputType, modality,
                )
                if (outcome != null) return Result.success(outcome)
                return Result.failure(IllegalStateException(failures.firstOrNull() ?: "嵌入模型不可用：$cleanModel"))
            }
            return Result.failure(IllegalStateException("未在任何上游的嵌入模型目录中找到 $cleanModel，未发送请求"))
        }

        val cached = cacheMutex.withLock { autoRoutes }
        if (cached.isNotEmpty()) {
            val outcome = tryRoutes(config, cached, inputs, dimensions, failures, inputType, modality)
            if (outcome != null) return Result.success(outcome)
        }

        // 缓存过期时的整轮上游探测可能耗时数十秒（多渠道 × 多候选 × 多把 key），
        // 若在请求线程里同步做，会占满嵌入信号量并让后续请求排队到 Cloudflare 超时（502）。
        // 因此：过期只触发「后台刷新」，本次请求仍用上一轮路由兜底；只有从未探测过才同步发现一次。
        val stale = cacheMutex.withLock {
            autoRoutes.isEmpty() || nowMillis() - autoDiscoveredAt >= AUTO_ROUTES_TTL_MS
        }
        if (stale) {
            val shouldRefresh = cacheMutex.withLock {
                if (autoRefreshing) false else { autoRefreshing = true; true }
            }
            if (shouldRefresh) {
                val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
                scope.launch {
                    try {
                        val discovered = discover(config)
                        cacheMutex.withLock {
                            if (discovered.first.isNotEmpty()) {
                                autoRoutes = discovered.first
                                autoAliases = discovered.second
                            }
                            autoDiscoveredAt = nowMillis()
                        }
                    } finally {
                        cacheMutex.withLock { autoRefreshing = false }
                    }
                }
            }
            if (cached.isNotEmpty()) {
                // 旧路由刚试过仍失败：再试一次刚刷新的路由，避免首轮全空
                val refreshed = cacheMutex.withLock { autoRoutes }
                if (refreshed.isNotEmpty() && refreshed != cached) {
                    val outcome = tryRoutes(config, refreshed, inputs, dimensions, failures, inputType, modality)
                    if (outcome != null) return Result.success(outcome)
                }
            }
            if (cached.isEmpty()) {
                // 首次（从未探测过）：同步发现一次并立即使用
                val discovered = discover(config)
                cacheMutex.withLock {
                    autoRoutes = discovered.first
                    autoAliases = discovered.second
                    autoDiscoveredAt = nowMillis()
                }
                if (discovered.first.isEmpty()) {
                    val tail = discovered.third.values.firstOrNull() ?: failures.lastOrNull()
                    return Result.failure(IllegalStateException(tail ?: "上游没有可用的嵌入模型"))
                }
                val outcome = tryRoutes(config, discovered.first, inputs, dimensions, failures, inputType, modality)
                return if (outcome != null) Result.success(outcome)
                else Result.failure(IllegalStateException(failures.lastOrNull() ?: "没有可用的嵌入模型"))
            }
            val tail = failures.lastOrNull() ?: "没有可用的嵌入模型"
            return Result.failure(IllegalStateException(tail))
        }

        val outcome = tryRoutes(config, cached, inputs, dimensions, failures, inputType, modality)
        return if (outcome != null) Result.success(outcome)
        else Result.failure(IllegalStateException(failures.lastOrNull() ?: "没有可用的嵌入模型"))
    }

    private fun providers(config: GatewayConfig): List<ProviderConfig> =
        config.providers.filter { p ->
            p.enabled && p.protocol == ProtocolType.OPENAI &&
                p.keys.any { it.enabled && it.apiKey.isNotBlank() }
        }

    private fun isNvidiaProvider(p: ProviderConfig): Boolean {
        val s = "${p.baseUrl} ${p.id} ${p.name}".lowercase()
        return s.contains("nvidia")
    }

    /** 显式命中：渠道 upstreamModelStripPrefix 前缀、上游发布方前缀（如 NIM 的 nvidia/、snowflake/）、或渠道 models 声明（不做跨渠道盲目兜底）。 */
    private fun configuredRoutes(config: GatewayConfig, model: String): List<Route> {
        val list = providers(config)
        val out = ArrayList<Route>()
        // 1) 带渠道剥离前缀的模型 ID（如 amd/Qwen3-Embedding-8B）
        for (p in list) {
            val prefix = p.upstreamModelStripPrefix.trim()
            if (prefix.isNotEmpty() && model.startsWith(prefix)) {
                out.add(Route(p.id, model, model.removePrefix(prefix)))
            }
        }
        // 2) 按上游模型命名空间归属：NIM 托管模型的 ID 本身带 nvidia/ 或 snowflake/ 等发布方前缀，wireModel 必须保留完整 ID
        val namespace = model.substringBefore('/', missingDelimiterValue = "").trim().lowercase()
        if (namespace.isNotEmpty()) {
            val owner = when (namespace) {
                "nvidia", "snowflake", "baai", "meta", "mistralai" -> list.firstOrNull { isNvidiaProvider(it) }
                else -> list.firstOrNull { p ->
                    p.id.equals(namespace, ignoreCase = true) || p.id.equals("legacy-$namespace", ignoreCase = true)
                }
            }
            if (owner != null && out.none { it.providerId == owner.id }) {
                out.add(Route(owner.id, model, model))
            }
        }
        // 3) 渠道 models 中声明过的模型
        for (p in list) {
            if (out.any { it.providerId == p.id }) continue
            if (p.models.any { it.trim() == model }) {
                val prefix = p.upstreamModelStripPrefix.trim()
                val wire = if (prefix.isNotEmpty() && model.startsWith(prefix)) model.removePrefix(prefix) else model
                out.add(Route(p.id, model, wire))
            }
        }
        return out
    }

    private suspend fun tryRoutes(
        config: GatewayConfig,
        routes: List<Route>,
        inputs: List<String>,
        dimensions: Int?,
        failures: MutableList<String>,
        inputType: String? = null,
        modality: String? = null,
    ): EmbeddingOutcome? {
        for (route in routes) {
            val provider = config.providers.firstOrNull { it.id == route.providerId && it.enabled } ?: continue
            val keys = provider.keys.filter { it.enabled && it.apiKey.isNotBlank() }.sortedByDescending { it.weight }
            for (key in keys.take(MAX_KEYS_PER_ROUTE)) {
                val attempt = engine.embed(
                    provider = provider,
                    key = key,
                    model = route.wireModel,
                    inputs = inputs,
                    dimensions = dimensions,
                    inputType = inputType,
                    modality = modality,
                )
                if (attempt.success) {
                    return EmbeddingOutcome(
                        model = route.modelId,
                        providerName = provider.name.ifBlank { provider.id },
                        vectors = attempt.embeddings,
                    )
                }
                val codePart = if (attempt.statusCode > 0 && !(attempt.error ?: "").startsWith("HTTP ")) "HTTP ${attempt.statusCode}: " else ""
                failures.add("${provider.name.ifBlank { provider.id }}：$codePart${attempt.error ?: "嵌入请求失败"}")
                // 模型/参数类错误换 key 无意义；鉴权、限流、5xx 或网络错误才尝试下一把 key
                val retryable = attempt.statusCode == 0 || attempt.statusCode == 401 || attempt.statusCode == 403 ||
                    attempt.statusCode == 429 || attempt.statusCode >= 500
                if (!retryable) break
            }
        }
        return null
    }

    /** 并发发现各渠道的嵌入模型：返回 (实测可用的全部 Route, 别名映射, 模型 -> 失败原因)；catalogOnly=true 时只拉目录不探测。 */
    private suspend fun discover(
        config: GatewayConfig,
        catalogOnly: Boolean = false,
    ): Triple<List<Route>, Map<String, List<String>>, Map<String, String>> {
        val list = providers(config)
        if (list.isEmpty()) return Triple(emptyList(), emptyMap(), emptyMap())
        val parts = coroutineScope {
            list.map { provider ->
                async { discoverProvider(provider, catalogOnly) }
            }.awaitAll()
        }
        val routes = parts.flatMap { it.routes }.sortedByDescending { scoreEmbeddingCandidate(it.modelId) }
        val aliases = LinkedHashMap<String, MutableList<String>>()
        for (part in parts) {
            for ((id, list) in part.aliases) {
                aliases.getOrPut(id) { ArrayList() }.addAll(list)
            }
        }
        val failures = LinkedHashMap<String, String>()
        parts.forEach { failures.putAll(it.failures) }
        return Triple(routes, aliases.mapValues { (_, v) -> v.distinct() }, failures)
    }

    private suspend fun discoverProvider(provider: ProviderConfig, catalogOnly: Boolean): ProviderDiscovery {
        val keys = provider.keys.filter { it.enabled && it.apiKey.isNotBlank() }.sortedByDescending { it.weight }
        val key = keys.firstOrNull() ?: return ProviderDiscovery(emptyList(), emptyMap())
        val body = engine.fetchUpstreamModelsBody(provider, key, timeoutMs = 4_000L).getOrNull()
            ?: return ProviderDiscovery(emptyList(), emptyMap())
        val prefix = provider.upstreamModelStripPrefix.trim()
        val parsedMeta = runCatching { ModelMetaParser.parse(body) }.getOrDefault(emptyMap())
        val candidates = parseModelIds(body)
            .filter { isEmbeddingModelName(it) }
            .map { raw ->
                val wire = if (prefix.isNotEmpty() && raw.startsWith(prefix)) raw.removePrefix(prefix) else raw
                val modelId = if (prefix.isNotEmpty()) "$prefix$wire" else raw
                Route(provider.id, modelId, wire) to raw
            }
            .sortedByDescending { scoreEmbeddingCandidate(it.second) }
            .map { it.first }
            .distinctBy { it.wireModel }

        fun aliasesFor(route: Route): List<String> {
            val meta = parsedMeta[route.wireModel]
                ?: parsedMeta[route.modelId]
                ?: parsedMeta.entries.firstOrNull { normalizeEmbeddingId(it.key.substringAfterLast('/')) == normalizeEmbeddingId(route.wireModel) }?.value
            return meta?.aliases.orEmpty().map { alias ->
                val a = alias.trim()
                if (prefix.isNotEmpty() && !a.startsWith(prefix)) prefix + a else a
            }.filter { it.isNotBlank() && it != route.modelId }.distinct()
        }
        if (catalogOnly) return ProviderDiscovery(candidates, candidates.associate { it.modelId to aliasesFor(it) })

        // 并发实测每个候选（最多 16 个/渠道），保留全部实测可用模型，不再只留第一个
        val outcomes = coroutineScope {
            candidates.take(MAX_CANDIDATES_PER_PROVIDER).map { route ->
                async {
                    var lastError = "未尝试"
                    var ok = false
                    for (probeKey in keys.take(2)) {
                        val attempt = engine.embed(
                            provider = provider,
                            key = probeKey,
                            model = route.wireModel,
                            inputs = listOf("ping"),
                            dimensions = null,
                            timeoutMs = 12_000L,
                        )
                        if (attempt.success) {
                            ok = true
                            break
                        }
                        val codePart = if (attempt.statusCode > 0 && !(attempt.error ?: "").startsWith("HTTP ")) "HTTP ${attempt.statusCode}: " else ""
                        lastError = codePart + (attempt.error ?: "嵌入探测失败")
                        val retryable = attempt.statusCode == 0 || attempt.statusCode == 401 || attempt.statusCode == 403 ||
                            attempt.statusCode == 429 || attempt.statusCode >= 500
                        if (!retryable) break
                    }
                    Triple(route, ok, lastError)
                }
            }.awaitAll()
        }
        val okRoutes = outcomes.filter { it.second }.map { it.first }
        val okIds = okRoutes.map { it.modelId }.toSet()
        val failures = outcomes.filter { !it.second }.associate { it.first.modelId to it.third }
        return ProviderDiscovery(okRoutes, okIds.associateWith { id -> okRoutes.first { it.modelId == id }.let { aliasesFor(it) } }, failures)
    }

    private fun normalizeEmbeddingId(s: String): String =
        s.trim().lowercase().filter { it.isLetterOrDigit() }

    private fun parseModelIds(body: String): List<String> {
        return runCatching {
            val root = json.parseToJsonElement(body) as? JsonObject ?: return emptyList()
            val arr: JsonArray = root["data"]?.jsonArray ?: root["models"]?.jsonArray ?: return emptyList()
            arr.mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                obj["id"]?.jsonPrimitive?.contentOrNull ?: obj["model"]?.jsonPrimitive?.contentOrNull
            }.filter { it.isNotBlank() }
        }.getOrDefault(emptyList())
    }

    companion object {
        const val MAX_INPUTS = 32
        const val MAX_TOTAL_CHARS = 40_000
        private const val MAX_KEYS_PER_ROUTE = 3
        private const val MAX_CANDIDATES_PER_PROVIDER = 16
        private const val CATALOG_CACHE_TTL_MS = 5 * 60 * 1000L
        /** auto 路由有效期：到期后后台刷新，不阻塞请求。 */
        private const val AUTO_ROUTES_TTL_MS = 5 * 60 * 1000L
        private const val MAX_IMAGE_DATA_URI_CHARS = 16_000_000

        fun isEmbeddingModelName(modelId: String): Boolean {
            val lower = modelId.trim().lowercase()
            if (lower.isEmpty()) return false
            if (lower.contains("rerank") || lower.contains("reranker")) return false
            return lower.contains("embed") || lower.contains("bge-") ||
                lower.contains("e5-large") || lower.contains("e5-v5")
        }

        fun scoreEmbeddingCandidate(modelId: String): Int {
            val lower = modelId.lowercase()
            return when {
                lower.contains("qwen3-embedding-8b") -> 100
                lower.contains("qwen3-embedding") -> 85
                lower.contains("bge-m3") -> 70
                lower.contains("embedqa") || lower.contains("embed-qa") -> 60
                lower.contains("embed") -> 50
                lower.contains("bge") -> 40
                else -> 10
            }
        }
    }
}