package com.abzmdbzb.chat.model

/** 一组消息的 Token 聚合；reasoning 与 cacheWrite 在全部样本都未上报时保持 null，界面显示「—」。 */
data class SessionTokenTotals(
    val input: Int = 0,
    val output: Int = 0,
    val reasoning: Int? = null,
    val cacheRead: Int = 0,
    val cacheWrite: Int? = null,
    val usageSamples: Int = 0,
) {
    val cacheHitText: String
        get() = if (input <= 0) "—" else {
            val pct = kotlin.math.round(cacheRead * 1000.0 / input) / 10.0
            val text = if (pct == kotlin.math.floor(pct)) pct.toLong().toString() else pct.toString()
            "$text%"
        }
}

enum class RoleShareKind { USER, ASSISTANT, TOOL, SYSTEM }

/** 会话详情窗口（图2）的纯统计数据，全部来自会话消息与上下文快照。 */
data class SessionInsightsStats(
    val messageCount: Int,
    val userCount: Int,
    val assistantCount: Int,
    /** 项目无模型单价配置，成本恒为 null（界面显示「—」，绝不伪造 0 成本）。 */
    val costText: String?,
    val sessionTotals: SessionTokenTotals,
    val lastAssistantTotals: SessionTokenTotals?,
    val roleChars: Map<RoleShareKind, Int>,
) {
    val totalRoleChars: Int get() = roleChars.values.sum().coerceAtLeast(1)

    fun roleFraction(kind: RoleShareKind): Float =
        if (roleChars.values.sum() <= 0) 0f else (roleChars[kind] ?: 0).toFloat() / roleChars.values.sum().toFloat()
}

private fun totalsOf(messages: List<ChatMessage>): SessionTokenTotals {
    val usages = messages.mapNotNull { it.usage }
    return SessionTokenTotals(
        input = usages.sumOf { it.promptTokens },
        output = usages.sumOf { it.completionTokens },
        reasoning = if (usages.all { it.reasoningTokens == null }) null else usages.sumOf { it.reasoningTokens ?: 0 },
        cacheRead = usages.sumOf { it.cachedTokens },
        cacheWrite = if (usages.all { it.cacheWriteTokens == null }) null else usages.sumOf { it.cacheWriteTokens ?: 0 },
        usageSamples = usages.size,
    )
}

fun buildSessionInsights(conv: Conversation): SessionInsightsStats {
    val roles = mapOf(
        RoleShareKind.USER to Role.USER,
        RoleShareKind.ASSISTANT to Role.ASSISTANT,
        RoleShareKind.TOOL to Role.TOOL,
        RoleShareKind.SYSTEM to Role.SYSTEM,
    )
    val chars = roles.mapValues { (_, role) ->
        conv.messages.filter { it.role == role }.sumOf { msg ->
            msg.content.length + msg.toolArgs.length + msg.toolCalls.sumOf { it.arguments.length }
        }
    }
    val lastAssistant = conv.messages.lastOrNull { it.role == Role.ASSISTANT && it.usage != null }
        ?: conv.messages.lastOrNull { it.role == Role.ASSISTANT }
    return SessionInsightsStats(
        messageCount = conv.messages.size,
        userCount = conv.messages.count { it.role == Role.USER },
        assistantCount = conv.messages.count { it.role == Role.ASSISTANT },
        costText = null,
        sessionTotals = totalsOf(conv.messages),
        lastAssistantTotals = lastAssistant?.let { listOf(it).let(::totalsOf) },
        roleChars = chars,
    )
}

fun formatIntGrouped(value: Int): String {
    val digits = value.toLong().coerceAtLeast(0L).toString()
    return buildString(digits.length + digits.length / 3) {
        for ((index, ch) in digits.withIndex()) {
            if (index > 0 && (digits.length - index) % 3 == 0) append(',')
            append(ch)
        }
    }
}

/** 原始消息列表左侧标签：与消息真实构成一致，例如 reasoning + text + shell。 */
fun rawMessageLabel(msg: ChatMessage): String = when (msg.role) {
    Role.USER -> {
        val first = msg.content.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
        if (first.isNotBlank()) "user: ${if (first.length > 48) first.take(48) + "…" else first}"
        else if (msg.attachments.isNotEmpty()) "user: 附件 ×${msg.attachments.size}"
        else "user"
    }
    Role.SYSTEM -> {
        val first = msg.content.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
        if (first.isNotBlank()) "system: ${if (first.length > 48) first.take(48) + "…" else first}" else "system"
    }
    Role.TOOL -> "tool · " + msg.toolName.ifBlank { "result" }
    Role.ASSISTANT -> {
        val parts = buildList {
            if (msg.reasoning.isNotBlank()) add("reasoning")
            if (msg.content.isNotBlank()) add("text")
            msg.toolCalls.map { it.name }.distinct().take(3).forEach { if (it.isNotBlank()) add(it) }
        }
        if (parts.isEmpty()) "assistant" else parts.joinToString(" + ")
    }
}
