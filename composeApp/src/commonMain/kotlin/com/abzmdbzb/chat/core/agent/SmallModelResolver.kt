package com.abzmdbzb.chat.core.agent

import com.abzmdbzb.chat.ModelOption
import com.abzmdbzb.chat.core.model.AppSettings
import com.abzmdbzb.chat.core.model.parseDirectModelKey

data class SmallModelResolution(
    val key: String,
    val source: Source,
) {
    enum class Source { EXPLICIT, SETTINGS, SAME_CHANNEL_LIGHT, SESSION_FALLBACK }
}

/** 轻量模型解析：请求显式指定 → 设置覆盖 → 同渠道 flash/haiku/mini 等轻量档 → 会话模型兜底。 */
object SmallModelResolver {
    private val LIGHT_TIERS = listOf("flash", "haiku", "mini", "lite", "small")

    fun isLightweight(modelId: String): Boolean = lightRank(modelId) >= 0

    fun lightRank(modelId: String): Int {
        val normalized = modelId.substringAfterLast('/').lowercase()
        LIGHT_TIERS.forEachIndexed { index, token ->
            if (normalized.contains(token)) return index
        }
        return -1
    }

    fun resolve(
        settings: AppSettings,
        sessionModel: String,
        candidates: List<ModelOption>,
        explicit: String = "",
    ): SmallModelResolution {
        val explicitKey = explicit.trim()
        if (explicitKey.isNotEmpty()) return SmallModelResolution(explicitKey, SmallModelResolution.Source.EXPLICIT)

        val candidateKeys = candidates.map { it.key }.toSet()
        val settingsKey = settings.smallModel.trim()
        if (settingsKey.isNotEmpty() && (candidates.isEmpty() || settingsKey in candidateKeys)) {
            return SmallModelResolution(settingsKey, SmallModelResolution.Source.SETTINGS)
        }

        val channelCandidates = sameChannelCandidates(sessionModel, candidates)
        val light = channelCandidates
            .mapNotNull { option ->
                val nameRank = lightRank(option.name)
                val rank = if (nameRank >= 0) nameRank else lightRank(option.key)
                if (rank >= 0) option to rank else null
            }
            .sortedWith(compareBy({ it.second }, { it.first.name }))
            .map { it.first }
        light.firstOrNull()?.let { return SmallModelResolution(it.key, SmallModelResolution.Source.SAME_CHANNEL_LIGHT) }

        val fallback = sessionModel.trim()
        return SmallModelResolution(fallback, SmallModelResolution.Source.SESSION_FALLBACK)
    }

    private fun sameChannelCandidates(sessionModel: String, candidates: List<ModelOption>): List<ModelOption> {
        val direct = parseDirectModelKey(sessionModel)
        return if (direct != null) {
            candidates.filter { it.key.startsWith("direct:") && parseDirectModelKey(it.key)?.first == direct.first }
        } else {
            candidates.filter { !it.isDirect && parseDirectModelKey(it.key) == null }
        }
    }

    /** 清理模型返回的标题文本：去引号、书名号与「标题：」前缀，压成单行并限制长度。 */
    fun sanitizeTitle(raw: String, maxLength: Int = 40): String {
        var s = raw.trim().lineSequence().firstOrNull().orEmpty().trim()
        listOf("标题：", "标题:", "Title:", "title:").forEach { prefix ->
            if (s.startsWith(prefix)) s = s.removePrefix(prefix).trim()
        }
        s = s.trim().trimEnd('。', '.', '，', ',', '！', '!').trim()
        val wrappers = listOf("\"" to "\"", "'" to "'", "`" to "`", "“" to "”", "《" to "》", "**" to "**")
        for ((start, end) in wrappers) {
            if (s.length >= start.length + end.length && s.startsWith(start) && s.endsWith(end)) {
                s = s.substring(start.length, s.length - end.length).trim()
            }
        }
        return s.trim().trimEnd('。', '.', '，', ',', '！', '!').take(maxLength).trim()
    }
}
