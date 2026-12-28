package com.abzmdbzb.chat.server

import com.abzmdbzb.chat.core.catalog.ModelValidator
import com.abzmdbzb.chat.core.engine.GatewayEngine
import com.abzmdbzb.chat.core.model.GatewayConfig
import com.abzmdbzb.chat.core.model.KeyConfig
import com.abzmdbzb.chat.core.model.ProviderConfig
import com.abzmdbzb.chat.core.model.ProtocolType
import com.abzmdbzb.chat.core.store.nowMillis
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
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
    )

    private val json = Json { ignoreUnknownKeys = true }
    private val cacheMutex = Mutex()
    private var autoRoutes: List<Route> = emptyList()
    private var autoAliases: Map<String, List<String>> = emptyMap()
    private var autoDiscoveredAt: Long = 0L

    /** 供客户端展示的嵌入模型目录：合并渠道显式声明与上游自动发现结果。 */
    suspend fun discoveredModels(config: GatewayConfig): List<String> {
        val declared = providers(config).flatMap { p ->
            p.models.filter { isEmbeddingModelName(it) }.map { model ->
                val prefix = p.upstreamModelStripPrefix.trim()
                if (prefix.isNotEmpty() && !model.startsWith(prefix)) prefix + model else model
            }
        }
        val cached = cacheMutex.withLock {
            if (autoRoutes.isNotEmpty() && nowMillis() - autoDiscoveredAt < 600_000L) autoRoutes else emptyList()
        }
        val discovered = if (cached.isNotEmpty()) cached else discover(config).also { pair ->
            if (pair.first.isNotEmpty()) cacheMutex.withLock {
                autoRoutes = pair.first
                autoAliases = pair.second
                autoDiscoveredAt = nowMillis()
            }
        }.first
        return (declared + discovered.map { it.modelId }).distinct()
    }

    suspend fun embed(
        config: GatewayConfig,
        requestedModel: String,
        inputs: List<String>,
        dimensions: Int? = null,
    ): Result<EmbeddingOutcome> {
        if (inputs.isEmpty()) return Result.failure(IllegalArgumentException("嵌入输入不能为空"))
        if (inputs.size > MAX_INPUTS) return Result.failure(IllegalArgumentException("单次嵌入最多 $MAX_INPUTS 条文本"))
        if (inputs.sumOf { it.length } > MAX_TOTAL_CHARS) return Result.failure(IllegalArgumentException("单次嵌入文本总长度不能超过 $MAX_TOTAL_CHARS 字符"))

        val cleanModel = requestedModel.trim()
        val failures = ArrayList<String>()

        if (cleanModel.isNotEmpty() && !cleanModel.equals("auto", ignoreCase = true)) {
            val direct = configuredRoutes(config, cleanModel)
            if (direct.isNotEmpty()) {
                val outcome = tryRoutes(config, direct, inputs, dimensions, failures)
                if (outcome != null) return Result.success(outcome)
            }
            // 显式模型允许别名 / 大小写 / 省略前缀 / 单字符偏差：用已发现的嵌入模型做统一解析
            val cached = cacheMutex.withLock {
                if (autoRoutes.isEmpty()) null else autoRoutes to autoAliases
            }
            val discoveredPair = cached ?: run {
                val pair = discover(config)
                cacheMutex.withLock {
                    autoRoutes = pair.first
                    autoAliases = pair.second
                    autoDiscoveredAt = nowMillis()
                }
                pair
            }
            val (routes, aliases) = discoveredPair
            val availableIds = routes.map { it.modelId }.distinct()
            val validation = ModelValidator.validate(cleanModel, availableIds, aliases)
            val resolvedRoute = validation.exactId?.takeIf { validation.valid }
                ?.let { id -> routes.firstOrNull { it.modelId == id } }
            if (resolvedRoute != null && resolvedRoute !in direct) {
                val outcome = tryRoutes(config, listOf(resolvedRoute), inputs, dimensions, failures)
                if (outcome != null) return Result.success(outcome)
            }
            if (direct.isEmpty()) {
                val outcome = tryRoutes(config, fallbackRoutes(config, cleanModel), inputs, dimensions, failures)
                if (outcome != null) return Result.success(outcome)
            }
            return Result.failure(IllegalStateException(failures.lastOrNull() ?: "嵌入模型不可用：$cleanModel"))
        }

        val cached = cacheMutex.withLock { autoRoutes }
        if (cached.isNotEmpty()) {
            val outcome = tryRoutes(config, cached, inputs, dimensions, failures)
            if (outcome != null) return Result.success(outcome)
        }

        val discovered = discover(config)
        cacheMutex.withLock {
            autoRoutes = discovered.first
            autoAliases = discovered.second
            autoDiscoveredAt = nowMillis()
        }
        if (discovered.first.isEmpty()) {
            val tail = failures.lastOrNull()
            return Result.failure(IllegalStateException(tail ?: "上游没有可用的嵌入模型"))
        }
        val outcome = tryRoutes(config, discovered.first, inputs, dimensions, failures)
        return if (outcome != null) Result.success(outcome)
        else Result.failure(IllegalStateException(failures.lastOrNull() ?: "没有可用的嵌入模型"))
    }

    private fun providers(config: GatewayConfig): List<ProviderConfig> =
        config.providers.filter { p ->
            p.enabled && p.protocol == ProtocolType.OPENAI &&
                p.keys.any { it.enabled && it.apiKey.isNotBlank() }
        }

    /** 显式命中：带渠道前缀的模型 ID，或渠道 models 中声明过的模型（不做盲目兜底）。 */
    private fun configuredRoutes(config: GatewayConfig, model: String): List<Route> {
        val list = providers(config)
        val out = ArrayList<Route>()
        // 1) 带渠道前缀的模型 ID（如 amd/Qwen3-Embedding-8B）优先命中对应渠道
        for (p in list) {
            val prefix = p.upstreamModelStripPrefix.trim()
            if (prefix.isNotEmpty() && model.startsWith(prefix)) {
                out.add(Route(p.id, model, model.removePrefix(prefix)))
            }
        }
        // 2) 渠道 models 中声明过的模型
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

    /** 未匹配到任何显式配置时，裸模型名依次向各渠道尝试（上游会返回 404/400，很快失败）。 */
    private fun fallbackRoutes(config: GatewayConfig, model: String): List<Route> {
        val list = providers(config)
        val out = ArrayList<Route>()
        for (p in list) {
            val prefix = p.upstreamModelStripPrefix.trim()
            val wire = if (prefix.isNotEmpty() && model.startsWith(prefix)) model.removePrefix(prefix) else model
            out.add(Route(p.id, model, wire))
        }
        return out
    }

    private suspend fun tryRoutes(
        config: GatewayConfig,
        routes: List<Route>,
        inputs: List<String>,
        dimensions: Int?,
        failures: MutableList<String>,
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
                )
                if (attempt.success) {
                    return EmbeddingOutcome(
                        model = route.modelId,
                        providerName = provider.name.ifBlank { provider.id },
                        vectors = attempt.embeddings,
                    )
                }
                failures.add("${provider.name.ifBlank { provider.id }}：${attempt.error ?: "嵌入请求失败"}")
                // 模型/参数类错误换 key 无意义；鉴权、限流、5xx 或网络错误才尝试下一把 key
                val retryable = attempt.statusCode == 0 || attempt.statusCode == 401 || attempt.statusCode == 403 ||
                    attempt.statusCode == 429 || attempt.statusCode >= 500
                if (!retryable) break
            }
        }
        return null
    }

    /** 并发发现各渠道的嵌入模型；每个渠道最多实际探测 2 个候选，避免对无效模型反复发请求。 */
    private suspend fun discover(config: GatewayConfig): Pair<List<Route>, Map<String, List<String>>> {
        val list = providers(config)
        if (list.isEmpty()) return emptyList<Route>() to emptyMap()
        val parts = coroutineScope {
            list.map { provider ->
                async { discoverProvider(provider) }
            }.awaitAll()
        }
        val routes = parts.flatMap { it.routes }.sortedByDescending { scoreEmbeddingCandidate(it.modelId) }
        val aliases = LinkedHashMap<String, MutableList<String>>()
        for (part in parts) {
            for ((id, list) in part.aliases) {
                aliases.getOrPut(id) { ArrayList() }.addAll(list)
            }
        }
        return routes to aliases.mapValues { (_, v) -> v.distinct() }
    }

    private suspend fun discoverProvider(provider: ProviderConfig): ProviderDiscovery {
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
            .take(2)

        for (route in candidates) {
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
                    val meta = parsedMeta[route.wireModel]
                        ?: parsedMeta[route.modelId]
                        ?: parsedMeta.entries.firstOrNull { normalizeEmbeddingId(it.key.substringAfterLast('/')) == normalizeEmbeddingId(route.wireModel) }?.value
                    val aliases = meta?.aliases.orEmpty().map { alias ->
                        val a = alias.trim()
                        if (prefix.isNotEmpty() && !a.startsWith(prefix)) prefix + a else a
                    }.filter { it.isNotBlank() && it != route.modelId }.distinct()
                    return ProviderDiscovery(listOf(route), if (aliases.isEmpty()) emptyMap() else mapOf(route.modelId to aliases))
                }
                val retryable = attempt.statusCode == 0 || attempt.statusCode == 401 || attempt.statusCode == 403 ||
                    attempt.statusCode == 429 || attempt.statusCode >= 500
                if (!retryable) break
            }
        }
        return ProviderDiscovery(emptyList(), emptyMap())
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