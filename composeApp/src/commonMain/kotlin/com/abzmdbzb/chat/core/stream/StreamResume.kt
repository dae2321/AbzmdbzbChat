package com.abzmdbzb.chat.core.stream

import com.abzmdbzb.chat.core.store.nowMillis

data class ResumeEvent(
    val seq: Int,
    val line: String,
    val ts: Long,
)

/**
 * 单条流的 SSE 事件环形缓冲 —— 对齐网关 stream_resume.py 的 StreamResumeBuffer。
 * 每条事件记录 (seq, rawLine, ts)，seq 单调递增；客户端续传携带 Last-Event-ID 时从 seq+1 重放。
 */
class StreamResumeBuffer(
    val streamId: String,
    private val maxSize: Int = DEFAULT_BUFFER_SIZE,
) {
    private val events = ArrayDeque<ResumeEvent>(maxSize)
    private var seqMax: Int = 0
    var createdAt: Long = nowMillis()
        private set
    var lastAccess: Long = createdAt
        private set
    var finishedAt: Long? = null
        private set
    var totalAppended: Int = 0
        private set

    val isFinished: Boolean get() = finishedAt != null
    val latestSeq: Int get() = seqMax
    val earliestSeq: Int get() = events.firstOrNull()?.seq ?: 0
    val size: Int get() = events.size

    fun append(rawLine: String, seq: Int? = null, now: Long = nowMillis()): Int {
        seqMax++
        val s = seq ?: seqMax
        events.addLast(ResumeEvent(s, rawLine, now))
        while (events.size > maxSize) events.removeFirst()
        lastAccess = now
        totalAppended++
        return s
    }

    fun markFinished(now: Long = nowMillis()) {
        finishedAt = now
        lastAccess = now
    }

    /** 从 lastEventId 之后开始重放（不含 lastEventId 本身）。缓冲已被淘汰时返回全部现存事件。 */
    fun replayFrom(lastEventId: Int, now: Long = nowMillis()): List<String> {
        lastAccess = now
        if (events.isEmpty()) return emptyList()
        val earliest = events.first().seq
        if (lastEventId < earliest) {
            return events.map { "id: ${it.seq}\n${it.line}" }
        }
        return events.filter { it.line.isNotEmpty() && it.seq > lastEventId }
            .map { "id: ${it.seq}\n${it.line}" }
    }

    fun isExpired(ttlMs: Long, now: Long): Boolean = now - lastAccess > ttlMs

    companion object {
        const val DEFAULT_BUFFER_SIZE = 200
    }
}

/** 进程级续传缓冲注册中心（对齐网关 ResumeBufferRegistry）。 */
class ResumeBufferRegistry(
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val finishedTtlMs: Long = FINISHED_TTL_MS,
) {
    private val buffers = HashMap<String, StreamResumeBuffer>()

    fun ensure(streamId: String): StreamResumeBuffer =
        buffers.getOrPut(streamId) { StreamResumeBuffer(streamId) }

    fun put(streamId: String, rawLine: String, seq: Int? = null, now: Long = nowMillis()): Int =
        ensure(streamId).append(rawLine, seq, now)

    fun replay(streamId: String, lastEventId: Int, now: Long = nowMillis()): List<String> =
        buffers[streamId]?.replayFrom(lastEventId, now) ?: emptyList()

    fun markFinished(streamId: String, now: Long = nowMillis()) {
        buffers[streamId]?.markFinished(now)
    }

    fun isFinished(streamId: String): Boolean = buffers[streamId]?.isFinished ?: false

    fun cleanupExpired(now: Long = nowMillis()): Int {
        val expired = buffers.entries.filter { (_, b) ->
            if (b.isFinished) now - b.lastAccess > finishedTtlMs else now - b.lastAccess > ttlMs
        }.map { it.key }
        expired.forEach { buffers.remove(it) }
        return expired.size
    }

    fun bufferCount(): Int = buffers.size

    fun hasBuffer(streamId: String): Boolean = buffers.containsKey(streamId)

    fun get(streamId: String): StreamResumeBuffer? = buffers[streamId]

    fun clear() = buffers.clear()

    companion object {
        const val DEFAULT_TTL_MS = 600_000L
        const val FINISHED_TTL_MS = 60_000L
    }
}