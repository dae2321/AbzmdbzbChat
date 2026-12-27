package com.abzmdbzb.chat.core.model

import com.abzmdbzb.chat.core.remote.RemoteModelInfo

/**
 * Agent 模式专用的生成参数策略（不修改设置页里用户填写的原始值，只作用于本次 Agent 运行）。
 *
 * 参考 Codex / Claude Code 等工具型 Agent 的默认值：
 * - 工具调用需要稳定、可复现，用户未显式设置温度时默认用 0.2，而不是聊天场景的 0.7；
 * - 用户把思考设为「自动」时，不为 Agent 选最高档：有档位的模型选中等档，预算型模型给一个适中的上限，
 *   减少无意义的长思考，把预算留给执行和验证；
 * - 用户显式设置的思考档位、预算或温度始终优先，不覆盖。
 */
object AgentModelPolicy {
    const val DEFAULT_TEMPERATURE = 0.2f
    const val AUTO_REASONING_TIER = "medium"
    const val AUTO_REASONING_BUDGET_CAP = 8_192

    fun applyForAgent(settings: AppSettings, model: String, meta: RemoteModelInfo?): AppSettings {
        val original = settings.generationFor(model)
        val updated = resolve(original, meta?.reasoning)
        return if (updated == original) settings else settings.withGenerationFor(model, updated)
    }

    internal fun resolve(original: ModelGenerationSettings, spec: com.abzmdbzb.chat.core.remote.RemoteModelReasoning?): ModelGenerationSettings {
        var updated = original

        if (updated.temperature == null) {
            updated = updated.copy(temperature = DEFAULT_TEMPERATURE)
        }

        val effort = original.reasoningEffort.trim().lowercase()
        if (effort.isEmpty() || effort == "auto") {
            if (spec != null && spec.supported && spec.style != "none") {
                when (spec.style) {
                    "top_enum" -> {
                        val tiers = spec.tiers.ifEmpty {
                            listOf("minimal", "low", "medium", "high")
                        }
                        val chosen = ReasoningResolver.pickTier(AUTO_REASONING_TIER, tiers)
                        if (!chosen.isNullOrBlank()) updated = updated.copy(reasoningEffort = chosen)
                    }
                    "always" -> {
                        // 仅当上游确实声明了思考预算参数且上限较高时，才显式压低预算，避免下发不支持的字段。
                        if (spec.budgetMax > AUTO_REASONING_BUDGET_CAP && spec.budgetField.isNotBlank() && original.reasoningBudget == null) {
                            updated = updated.copy(reasoningBudget = AUTO_REASONING_BUDGET_CAP)
                        }
                    }
                }
            }
        }

        return updated
    }
}