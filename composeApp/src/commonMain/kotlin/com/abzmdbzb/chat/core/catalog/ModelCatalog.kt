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
)

/**
 * 模型目录缓存 + 标准模型 ID 精确校验（对齐网关「禁止别名请求」的防呆机制）。
 * 客户端也从列表中选择精确 ID，避免 400 invalid_model。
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

    fun validate(model: String, available: List<String>): ModelValidation {
        if (model.isBlank()) {
            return ModelValidation(false, null, emptyList(), "模型 ID 不能为空")
        }
        // 无可用列表时不拦截（允许用户手动输入自定义模型）
        if (available.isEmpty()) {
            return ModelValidation(true, model, emptyList(), "")
        }
        if (model in available) {
            return ModelValidation(true, model, emptyList(), "")
        }
        val suggestions = suggest(model, available)
        val msg = if (suggestions.isEmpty()) {
            "模型 ID「$model」不在当前可用列表中（网关禁止别名请求，需填写精确标准 ID）"
        } else {
            "模型 ID「$model」不是标准值（大小写/分隔符都不能变），是否想用：${suggestions.joinToString("、")}"
        }
        return ModelValidation(false, suggestions.firstOrNull(), suggestions, msg)
    }

    fun suggest(input: String, available: List<String>, limit: Int = 5): List<String> {
        val target = normalize(input)
        if (target.isEmpty()) return emptyList()
        return available.map { id ->
            val norm = normalize(id)
            val score = when {
                norm == target -> 1000.0
                norm.startsWith(target) || norm.endsWith(target) -> 500.0 + norm.length - target.length
                norm.contains(target) -> 300.0
                else -> {
                    val sim = similarity(target, norm)
                    if (sim >= 0.5) sim * 200.0 else 0.0
                }
            }
            id to score
        }.filter { it.second > 0.0 }
            .sortedByDescending { it.second }
            .take(limit)
            .map { it.first }
    }

    private fun normalize(s: String): String =
        s.lowercase().filter { it.isLetterOrDigit() }

    /** 归一化编辑距离相似度（0~1）。 */
    private fun similarity(a: String, b: String): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val dp = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = dp[0]
            dp[0] = i
            for (j in 1..b.length) {
                val temp = dp[j]
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                dp[j] = minOf(dp[j] + 1, dp[j - 1] + 1, prev + cost)
                prev = temp
            }
        }
        val maxLen = max(a.length, b.length)
        return 1.0 - dp[b.length].toDouble() / maxLen
    }
}