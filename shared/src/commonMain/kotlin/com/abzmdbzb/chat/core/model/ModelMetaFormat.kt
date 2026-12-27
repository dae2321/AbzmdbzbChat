package com.abzmdbzb.chat.core.model

import com.abzmdbzb.chat.core.remote.RemoteModelReasoning

/**
 * 按模型真实能力解析出的上游思考参数指令：
 * - effort: 顶层 reasoning_effort 值（如 minimal/low/medium/high/xhigh/max/none）
 * - enableThinking: chat_template_kwargs.enable_thinking 布尔开关
 * - budget: 顶层 reasoning_budget（仅声明了预算参数的模型使用）
 */
data class ReasoningDirective(
    val effort: String? = null,
    val enableThinking: Boolean? = null,
    val budget: Int? = null,
    val adaptive: Boolean = false,
)

object ReasoningResolver {
    private val TIER_RANK = mapOf(
        "none" to 0, "minimal" to 1, "low" to 2, "medium" to 3, "high" to 4, "xhigh" to 5, "max" to 6,
    )

    fun tierRank(tier: String): Int = TIER_RANK[tier.trim().lowercase()] ?: -1

    private fun normalizeTier(raw: String?): String {
        val v = raw?.trim()?.lowercase().orEmpty()
        return when (v) {
            "", "auto" -> ""
            "off", "disabled", "none" -> "none"
            else -> v
        }
    }

    fun isOff(requested: String): Boolean {
        val v = requested.trim().lowercase()
        return v == "off" || v == "none" || v == "disabled"
    }

    /** 从模型可用档位里挑最接近请求值的档位（精确命中优先；否则按档位距离就近）。 */
    fun pickTier(requested: String, tiers: List<String>): String? {
        val wanted = requested.trim().lowercase()
        val available = tiers.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()
        if (available.isEmpty()) return null
        if (wanted in available) return wanted
        if (wanted == "off" || wanted == "disabled" || wanted == "none") {
            return if ("none" in available) "none" else available.filter { it != "none" }.minByOrNull { tierRank(it) }
        }
        val reqRank = tierRank(wanted)
        val ranked = available.filter { it != "none" }.filter { tierRank(it) >= 0 }
        if (reqRank < 0 || ranked.isEmpty()) return null
        return ranked.minWithOrNull(compareBy<String> { kotlin.math.abs(tierRank(it) - reqRank) }.thenBy { tierRank(it) })
    }

    fun resolve(spec: RemoteModelReasoning?, requestedEffort: String?, requestedBudget: Int? = null): ReasoningDirective? {
        val raw = requestedEffort?.trim()?.lowercase().orEmpty()
        val auto = raw.isEmpty() || raw == "auto"
        val budget = requestedBudget?.takeIf { it > 0 }?.let { b ->
            if (spec != null && spec.budgetMax > 0) b.coerceIn(1, spec.budgetMax) else b
        }

        // 没有逐模型元数据（例如第三方直连模型）：按通用档位透传，保持老行为
        if (spec == null) {
            if (auto) return budget?.let { ReasoningDirective(budget = it) }
            val tier = normalizeTier(raw)
            if (tier.isEmpty()) return budget?.let { ReasoningDirective(budget = it) }
            return ReasoningDirective(effort = tier, budget = budget)
        }
        if (!spec.supported || spec.style == "none") return null

        if (auto) {
            if (budget == null) return null
            return when (spec.style) {
                "switch" -> ReasoningDirective(enableThinking = true, budget = budget)
                else -> ReasoningDirective(budget = budget)
            }
        }

        if (isOff(raw)) {
            return when (spec.style) {
                "top_enum" -> {
                    val tiers = spec.tiers.map { it.lowercase() }
                    when {
                        "none" in tiers -> ReasoningDirective(effort = "none", budget = budget)
                        spec.canDisable && spec.disableMode == "switch" -> ReasoningDirective(enableThinking = false, budget = budget)
                        spec.offTier.isNotBlank() -> ReasoningDirective(effort = pickTier(spec.offTier, tiers) ?: spec.offTier, budget = budget)
                        else -> null
                    }
                }
                "switch" -> if (spec.canDisable) ReasoningDirective(enableThinking = false, budget = budget) else null
                else -> null
            }
        }

        return when (spec.style) {
            "top_enum" -> {
                val tiers = spec.tiers.map { it.lowercase() }
                val chosen = pickTier(raw, tiers)
                when {
                    chosen != null -> ReasoningDirective(effort = chosen, budget = budget)
                    // 未知档位透传给上游，由上游 400 兜底降级
                    else -> ReasoningDirective(effort = raw, budget = budget)
                }
            }
            "switch" -> ReasoningDirective(enableThinking = true, budget = budget)
            "always" -> budget?.let { ReasoningDirective(budget = it) }
            else -> null
        }
    }
}

object ModelMetaFormat {
    /** 把 token 数格式化为模型列表常用的 128K / 1M 形式。 */
    fun tokens(value: Int?): String {
        if (value == null || value <= 0) return "未公布"
        if (value >= 1_000_000) {
            val m = value / 1_000_000.0
            val rounded = kotlin.math.round(m * 10) / 10
            return if (rounded % 1.0 == 0.0) "${rounded.toInt()}M" else "${rounded}M"
        }
        if (value >= 1024) {
            val k = value / 1024.0
            val rounded = kotlin.math.round(k * 10) / 10
            return if (k >= 100 || rounded % 1.0 == 0.0) "${k.toInt()}K" else "${rounded}K"
        }
        return value.toString()
    }

    fun tierName(tier: String): String = when (tier.trim().lowercase()) {
        "auto" -> "自动"
        "none", "off", "disabled" -> "关闭"
        "minimal" -> "最低"
        "low" -> "低"
        "medium" -> "中"
        "high" -> "高"
        "xhigh" -> "很高"
        "max" -> "最高"
        "true", "on" -> "开启"
        "false" -> "关闭"
        else -> tier.trim()
    }

    /** 模型列表的一行能力摘要：上下文 · 最大输出 · 思考形态。 */
    fun modelBrief(contextLength: Int?, maxOutputTokens: Int?, reasoning: RemoteModelReasoning?): String {
        val parts = mutableListOf<String>()
        if (contextLength != null && contextLength > 0) parts += "上下文 ${tokens(contextLength)}"
        if (maxOutputTokens != null && maxOutputTokens > 0) parts += "输出 ${tokens(maxOutputTokens)}"
        when {
            reasoning == null -> {}
            !reasoning.supported || reasoning.style == "none" -> parts += "不支持思考"
            reasoning.style == "top_enum" -> parts += if (reasoning.tiers.isEmpty()) "思考 可调" else "思考 ${reasoning.tiers.count { !it.equals("none", true) }} 档"
            reasoning.style == "switch" -> parts += if (reasoning.canDisable) "思考 开关" else "思考 常开"
            reasoning.style == "always" -> parts += "思考 常开"
        }
        if ((reasoning?.budgetMax ?: 0) > 0) parts += "预算 ≤${tokens(reasoning?.budgetMax)}"
        return parts.joinToString(" · ")
    }

    /** 设置页可选项；spec 为 null 时返回通用四档兜底。 */
    fun thinkingOptions(spec: RemoteModelReasoning?): List<Pair<String, String>> {
        if (spec == null) {
            return listOf("auto" to "自动", "off" to "关闭", "low" to "低", "medium" to "中", "high" to "高")
        }
        if (!spec.supported || spec.style == "none") return emptyList()
        if (spec.style == "top_enum" && spec.tiers.isEmpty()) {
            return listOf("auto" to "自动", "off" to "关闭", "low" to "低", "medium" to "中", "high" to "高", "xhigh" to "很高", "max" to "最高")
        }
        val out = mutableListOf("auto" to "自动")
        when (spec.style) {
            "top_enum" -> {
                val tiers = spec.tiers.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()
                val hasNone = "none" in tiers
                if (spec.canDisable && !hasNone) out += "off" to "关闭"
                tiers.sortedBy { ReasoningResolver.tierRank(it) }.forEach { t ->
                    if (t == "none") {
                        if (spec.canDisable) out += "off" to "关闭"
                    } else if (t != "off" && t != "disabled") {
                        out += t to tierName(t)
                    }
                }
            }
            "switch" -> if (spec.canDisable) {
                out += "high" to "开启"
                out += "off" to "关闭"
            }
            "always" -> {}
        }
        return out.distinctBy { it.first }
    }

    fun thinkingLabel(spec: RemoteModelReasoning?, value: String): String {
        val v = value.trim().lowercase()
        if (spec?.style == "switch" && v != "auto" && v != "off" && v != "none") return "开启"
        return tierName(v.ifEmpty { "auto" })
    }

    fun thinkingNote(spec: RemoteModelReasoning?): String {
        if (spec == null) return "未提供逐模型元数据，使用通用思考档位"
        if (!spec.supported || spec.style == "none") return "该模型上游未提供思考控制参数"
        if (spec.style == "always") return "思考始终开启，上游不提供档位或关闭参数"
        if (spec.style == "switch" && !spec.canDisable) return "思考始终开启，该模型仅暴露开启开关、无法关闭"
        if (spec.style == "top_enum" && spec.tiers.isEmpty()) return spec.note.ifBlank { "上游声明支持思考参数，但未公布可选档位" }
        if (spec.style == "top_enum" && !spec.canDisable) {
            return "该模型没有关闭档；最低档「${tierName(spec.offTier)}」仍会思考。${spec.note}".trim()
        }
        return spec.note.ifBlank {
            when (spec.style) {
                "switch" -> "该模型仅支持思考开关（chat_template_kwargs.enable_thinking）"
                else -> "档位来自上游模型元数据"
            }
        }
    }

    /** 最大输出 Token 快捷档位：不超过模型上限，选择最多 4 个梯度值。 */
    fun maxTokenChoices(maxOut: Int?): List<Int> {
        if (maxOut == null || maxOut <= 0) return listOf(2048, 4096, 8192, 16384)
        val candidates = listOf(1024, 2048, 4096, 8192, 16384, 32768, 65536, 131072, 262144, 524288, 1048576)
            .filter { it <= maxOut }
        val picked = candidates.takeLast(4).toMutableList()
        if (picked.isEmpty() || (maxOut in 4096..262144 && picked.last() != maxOut)) {
            picked.add(maxOut)
        }
        return picked.distinct().sorted()
    }

    /** 上下文长度可选档位：只能比模型上限更小，默认使用模型上限。 */
    fun contextChoices(maxContext: Int?): List<Int> {
        if (maxContext == null || maxContext <= 0) return emptyList()
        return listOf(524288, 262144, 131072, 65536, 32768, 16384, 8192)
            .filter { it < maxContext }
    }

    fun budgetChoices(budgetMax: Int): List<Int> {
        if (budgetMax <= 0) return emptyList()
        val candidates = listOf(2048, 4096, 8192, 16384, 32768, 65536).filter { it < budgetMax }
        val picked = candidates.takeLast(4).toMutableList()
        picked.add(budgetMax)
        return picked.distinct().sorted()
    }
}