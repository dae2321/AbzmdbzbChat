package com.abzmdbzb.chat.core.catalog

import com.abzmdbzb.chat.core.store.platformDataDir
import com.abzmdbzb.chat.core.store.readTextFile
import com.abzmdbzb.chat.core.store.writeTextFile
import kotlinx.serialization.json.Json
import kotlin.math.max

data class ModelValidation(
    val valid: Boolean,
    val exactId: String?,
    val suggestions: List<String>,
    val message: String,
    /** 输入是否被自动纠正为更标准的模型 ID（大小写/分隔符/别名/单字偏差） */
    val corrected: Boolean = false,
    /** 命中方式：exact / normalized / alias / prefix / fuzzy */
    val matchedBy: String = "",
)

/**
 * 模型目录缓存 + 模型 ID 解析校验。
 * 网关请求支持：精确 ID、上游别名、大小写/分隔符差异、省略渠道前缀，
 * 以及唯一的单字符偏差（不改变数字/版本号，避免误路由到其他版本）。
 */
class ModelCatalog(
    dir: String = platformDataDir(),
) {
    private val path = "$dir/models_cache.json"
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
    private val cache: MutableMap<String, List<String>> = load()

    private fun load(): MutableMap<String, List<String>> {
        val text = readTextFile(path) ?: return LinkedHashMap()
        return runCatching {
            json.decodeFromString<Map<String, List<String>>>(text).toMutableMap()
        }.getOrElse { LinkedHashMap() }
    }

    private fun persist() {
        runCatching { writeTextFile(path, json.encodeToString(cache.toMap())) }
    }

    fun modelsFor(providerId: String): List<String> = cache[providerId] ?: emptyList()

    fun allCached(): Map<String, List<String>> = cache.toMap()

    fun saveModels(providerId: String, models: List<String>) {
        cache[providerId] = models.distinct()
        persist()
    }

    fun clearProvider(providerId: String) {
        cache.remove(providerId)
        persist()
    }
}

object ModelValidator {

    private fun ok(id: String, matchedBy: String): ModelValidation =
        ModelValidation(true, id, emptyList(), "", corrected = matchedBy != "exact", matchedBy = matchedBy)

    private fun fail(suggestions: List<String>, message: String): ModelValidation =
        ModelValidation(false, suggestions.firstOrNull(), suggestions, message)

    /**
     * 解析并校验请求的模型 ID。
     * - 精确 ID 直接通过；
     * - 上游别名（aliases: 规范 ID -> 别名列表）解析为规范 ID；
     * - 忽略大小写、空白、连字符/下划线/点号/斜杠差异；
     * - 省略渠道前缀时按末段唯一匹配；
     * - 仅允许不改变数字的单字符偏差，且必须唯一命中。
     */
    fun validate(
        model: String,
        available: List<String>,
        aliases: Map<String, List<String>> = emptyMap(),
    ): ModelValidation {
        val raw = model.trim()
        if (raw.isBlank()) {
            return ModelValidation(false, null, emptyList(), "模型 ID 不能为空")
        }
        // 无可用列表时不拦截（允许用户手动输入自定义模型）
        if (available.isEmpty()) return ok(raw, "exact")

        val canonical = available.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (raw in canonical) return ok(raw, "exact")

        val canonicalSet = canonical.toSet()
        val normalized = normalize(raw)
        if (normalized.isEmpty()) {
            return fail(emptyList(), "模型 ID「$raw」无效，需包含字母或数字")
        }

        // 1. 大小写 / 分隔符归一化后唯一命中
        val normMatches = canonical.filter { normalize(it) == normalized }
        if (normMatches.size == 1) return ok(normMatches[0], "normalized")
        if (normMatches.size > 1) {
            val caseExact = normMatches.filter { it.equals(raw, ignoreCase = true) }
            if (caseExact.size == 1) return ok(caseExact[0], "normalized")
            return ambiguous(raw, normMatches)
        }

        // 2. 上游别名（规范模型若本身可用，规范模型优先，不让别名覆盖真实模型）
        val aliasEntries = ArrayList<Pair<String, String>>()
        for ((canon, list) in aliases) {
            if (canon !in canonicalSet) continue
            for (alias in list) {
                val a = alias.trim()
                if (a.isBlank() || a in canonicalSet) continue
                aliasEntries.add(a to canon)
            }
        }
        if (aliasEntries.isNotEmpty()) {
            val aliasFull = aliasEntries.filter { normalize(it.first) == normalized }.map { it.second }.distinct()
            if (aliasFull.size == 1) return ok(aliasFull[0], "alias")
            if (aliasFull.size > 1) return ambiguous(raw, aliasFull)

            // 别名省略渠道前缀 / 请求带了额外前缀时，按末段匹配
            val aliasLeaf = aliasEntries
                .filter { normalize(it.first.substringAfterLast('/')) == normalized || normalize(it.first.substringAfterLast('/')) == normalize(raw.substringAfterLast('/')) }
                .map { it.second }.distinct()
            if (aliasLeaf.size == 1) return ok(aliasLeaf[0], "alias")
            if (aliasLeaf.size > 1) return ambiguous(raw, aliasLeaf)
        }

        // 3. 省略接口前缀（例如 deepseek-ai/deepseek-v3 请求为 deepseek-v3）
        val rawLeaf = normalize(raw.substringAfterLast('/'))
        if (rawLeaf.isNotEmpty()) {
            val leafMatches = canonical.filter { normalize(it.substringAfterLast('/')) == rawLeaf }
            if (leafMatches.size == 1) return ok(leafMatches[0], "prefix")
            if (leafMatches.size > 1) return ambiguous(raw, leafMatches)
        }

        // 4. 单字符偏差自动纠正（含相邻字符写反）；数字必须完全一致，避免把 v4 误路由到 v4.1
        val scored = LinkedHashMap<String, Int>()
        fun consider(candidateText: String, canonicalId: String) {
            val d = oneCharDeviation(raw, candidateText) ?: return
            val prev = scored[canonicalId]
            if (prev == null || d < prev) scored[canonicalId] = d
        }
        for (id in canonical) consider(id, id)
        for ((alias, canon) in aliasEntries) consider(alias, canon)

        if (scored.isNotEmpty()) {
            val best = scored.values.minOrNull() ?: 0
            val top = scored.filterValues { it == best }.keys.toList()
            if (top.size == 1) return ok(top[0], "fuzzy")
            return ambiguous(raw, top)
        }

        val suggestions = suggest(raw, canonical, aliases)
        val msg = if (suggestions.isEmpty()) {
            "模型 ID「$raw」不在当前可用列表中，请从模型列表选择"
        } else {
            "模型 ID「$raw」未匹配到可用模型，是否想用：${suggestions.joinToString("、")}"
        }
        return fail(suggestions, msg)
    }

    private fun ambiguous(raw: String, candidates: List<String>): ModelValidation {
        val top = candidates.distinct().take(5)
        return fail(top, "模型 ID「$raw」可能对应多个模型：${top.joinToString("、")}，请填写更完整的 ID")
    }

    /** 请求串与候选串（规范全名或去前缀末段）的归一化编辑距离；只接受 1 个字符差异且数字序列一致。 */
    private fun oneCharDeviation(raw: String, candidate: String): Int? {
        val rawForms = LinkedHashSet<String>()
        rawForms.add(normalize(raw))
        val rawLeaf = normalize(raw.substringAfterLast('/'))
        if (rawLeaf.isNotEmpty()) rawForms.add(rawLeaf)
        val candForms = LinkedHashSet<String>()
        candForms.add(normalize(candidate))
        val candLeaf = normalize(candidate.substringAfterLast('/'))
        if (candLeaf.isNotEmpty()) candForms.add(candLeaf)

        var best: Int? = null
        for (a in rawForms) {
            if (a.length < 4) continue
            val aDigits = a.filter { it.isDigit() }
            for (b in candForms) {
                if (b.length < 4) continue
                if (aDigits != b.filter { it.isDigit() }) continue
                if (kotlin.math.abs(a.length - b.length) > 1) continue
                val d = damerauDistance(a, b)
                if (d == 1) {
                    val prev = best
                    if (prev == null || d < prev) best = d
                }
            }
        }
        return best
    }

    fun suggest(
        input: String,
        available: List<String>,
        aliases: Map<String, List<String>> = emptyMap(),
        limit: Int = 5,
    ): List<String> {
        val target = normalize(input)
        if (target.isEmpty()) return emptyList()
        val targetLeaf = normalize(input.substringAfterLast('/'))
        val aliasByCanon = aliases.mapValues { (_, list) -> list.map { normalize(it) } }
        return available.map { id ->
            val norm = normalize(id)
            val leaf = normalize(id.substringAfterLast('/'))
            val aliasNorms = aliasByCanon[id].orEmpty()
            fun scoreOf(n: String, allowLeaf: Boolean): Double = when {
                n == target -> 1000.0
                allowLeaf && n == targetLeaf -> 900.0
                n.startsWith(target) || n.endsWith(target) -> 500.0 + n.length - target.length
                n.contains(target) -> 300.0
                else -> {
                    val sim = similarity(target, n)
                    if (sim >= 0.5) sim * 200.0 else 0.0
                }
            }
            val candidates = listOf(scoreOf(norm, true), scoreOf(leaf, true)) +
                aliasNorms.map { scoreOf(it, true) }
            id to (candidates.maxOrNull() ?: 0.0)
        }.filter { it.second > 0.0 }
            .sortedByDescending { it.second }
            .take(limit)
            .map { it.first }
    }

    private fun normalize(s: String): String =
        s.trim().lowercase().filter { it.isLetterOrDigit() }

    /** 归一化编辑距离相似度（0~1）。 */
    private fun similarity(a: String, b: String): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val maxLen = max(a.length, b.length)
        return 1.0 - damerauDistance(a, b).toDouble() / maxLen
    }

    /** Damerau-Levenshtein（OSA）距离：相邻字符写反算一次操作。 */
    private fun damerauDistance(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        val d = Array(a.length + 1) { IntArray(b.length + 1) }
        for (i in 0..a.length) d[i][0] = i
        for (j in 0..b.length) d[0][j] = j
        for (i in 1..a.length) {
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                var v = minOf(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + cost)
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                    v = minOf(v, d[i - 2][j - 2] + 1)
                }
                d[i][j] = v
            }
        }
        return d[a.length][b.length]
    }
}