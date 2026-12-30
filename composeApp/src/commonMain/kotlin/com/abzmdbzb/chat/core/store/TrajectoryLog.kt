package com.abzmdbzb.chat.core.store

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** 轨迹事件类别：覆盖模型看到的一切与框架注入（参考 DeepSeek Harness 仅追加会话日志）。 */
@Serializable
enum class TrajectoryKind {
    SYSTEM_PROMPT,
    USER,
    GUIDANCE,
    ASSISTANT,
    REASONING,
    TOOL_CALL,
    TOOL_RESULT,
    CONTEXT_INJECTION,
    COMPACTION,
    SUBAGENT,
    USAGE,
}

/** 尚未分配序号与时间戳的轨迹事件草稿。 */
data class TrajectoryDraft(
    val kind: TrajectoryKind,
    val source: String = "",
    val text: String = "",
    val runId: String = "",
    val stepId: String = "",
    val ts: Long = 0L,
    val inputTokens: Int = 0,
    val outputTokens: Int = 0,
    val cachedTokens: Int = 0,
)

/** 仅追加日志中的一条事件；seq 在同一会话内从 1 单调递增。 */
@Serializable
data class TrajectoryEvent(
    val seq: Long = 0L,
    val ts: Long = 0L,
    val conversationId: String = "",
    val kind: TrajectoryKind = TrajectoryKind.USER,
    val source: String = "",
    val text: String = "",
    val runId: String = "",
    val stepId: String = "",
    val inputTokens: Int = 0,
    val outputTokens: Int = 0,
    val cachedTokens: Int = 0,
)

/**
 * 会话轨迹日志：每个会话一个独立 JSONL 文件，只追加、不重写，与 Conversation 存储完全解耦。
 * 同一份事件流服务于轨迹查看、全文检索（含思考与工具输出）、恢复与回放。
 */
class TrajectoryStore(private val dir: String = defaultTrajectoryDir()) {
    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Any()
    private val seqByConversation = mutableMapOf<String, Long>()

    fun pathFor(conversationId: String): String {
        val safe = conversationId.filter { it.isLetterOrDigit() || it in "-_." }.take(64)
        val hash = fnv1a(conversationId).toString(16).padStart(8, '0')
        return "$dir/${if (safe.isBlank()) "session" else safe}_$hash.jsonl"
    }

    /** 追加一条事件；写入失败返回 null，绝不影响主流程。 */
    fun append(conversationId: String, draft: TrajectoryDraft): TrajectoryEvent? = synchronized(lock) {
        val id = conversationId.ifBlank { return@synchronized null }
        val nextSeq = (seqByConversation[id] ?: (replay(id).lastOrNull()?.seq ?: 0L)) + 1
        val event = TrajectoryEvent(
            seq = nextSeq,
            ts = draft.ts.takeIf { it > 0 } ?: nowMillis(),
            conversationId = id,
            kind = draft.kind,
            source = draft.source,
            text = draft.text,
            runId = draft.runId,
            stepId = draft.stepId,
            inputTokens = draft.inputTokens,
            outputTokens = draft.outputTokens,
            cachedTokens = draft.cachedTokens,
        )
        val ok = runCatching { appendTextFile(pathFor(id), json.encodeToString(event) + "\n") }.isSuccess
        if (ok) seqByConversation[id] = nextSeq else null
        if (ok) event else null
    }

    /** 按 seq 顺序返回完整事件流，用于回放、恢复与分叉。 */
    fun replay(conversationId: String): List<TrajectoryEvent> {
        val text = runCatching { readTextFile(pathFor(conversationId)) }.getOrNull() ?: return emptyList()
        return text.lineSequence().mapNotNull { line ->
            runCatching { json.decodeFromString<TrajectoryEvent>(line) }.getOrNull()
        }.sortedBy { it.seq }.toList()
    }

    /** 全文检索一次会话的轨迹（含思考与工具输出）；不传关键词时按类别过滤返回最新事件。 */
    fun search(
        conversationId: String,
        keyword: String = "",
        kinds: Set<TrajectoryKind> = emptySet(),
        limit: Int = 200,
    ): List<TrajectoryEvent> {
        val q = keyword.trim().lowercase()
        return replay(conversationId).asReversed().asSequence()
            .filter { kinds.isEmpty() || it.kind in kinds }
            .filter { q.isEmpty() || it.source.lowercase().contains(q) || it.text.lowercase().contains(q) }
            .take(limit.coerceAtLeast(0))
            .toList()
    }

    /** 事件流中出现过的来源（工具名、模型或框架标识），用于轨迹筛选。 */
    fun sources(conversationId: String): List<String> =
        replay(conversationId).mapNotNull { it.source.takeIf { s -> s.isNotBlank() } }.distinct().sorted()

    private fun fnv1a(value: String): Int {
        var hash: Int = 0x811c9dc5.toInt()
        for (byte in value.encodeToByteArray()) {
            hash = (hash xor (byte.toInt() and 0xff)) * 0x01000193
        }
        return hash
    }

    companion object {
        fun defaultTrajectoryDir(): String {
            val base = platformDataDir().trimEnd('/', '\\')
            return if (base.isBlank()) "" else "$base/trajectory"
        }
    }
}
