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
    private var chars = 0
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
        val s = seq ?: (seqMax + 1)
        require(s > seqMax && !isFinished)
        seqMax = s
        chars += rawLine.length
        events.addLast(ResumeEvent(s, rawLine, now))
        while (events.size > maxSize || chars > 512_000) chars -= events.removeFirst().line.length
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

    fun committedAfter(seq: Int): List<String>? =
        if (!isFinished || seq >= latestSeq) null else pendingAfter(seq)

    internal fun pendingAfter(seq: Int): List<String>? {
        if (seq < 0 || seq > latestSeq || seq < earliestSeq - 1) return null
        val tail = events.filter { it.seq > seq }
        if (tail.size != latestSeq - seq) return null
        return tail.map { it.line }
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
    private val buffers = LinkedHashMap<String, StreamResumeBuffer>()

    private val active = HashSet<String>()

    private fun trim(limit: Int) {
        while (buffers.size - active.size > limit) {
            val oldest = buffers.entries.filterNot { it.key in active }.minByOrNull { it.value.lastAccess } ?: break
            buffers.remove(oldest.key)
        }
    }

    fun ensure(streamId: String): StreamResumeBuffer {
        active.add(streamId)
        return buffers.getOrPut(streamId) { StreamResumeBuffer(streamId) }
    }

    fun release(streamId: String) {
        if (active.remove(streamId)) {
            val finished = buffers.remove(streamId)
            if (finished != null && finished.latestSeq > 0) buffers[streamId] = finished
        }
        trim(12)
    }

    fun hasRequest(requestId: String): Boolean = buffers.keys.any { it.startsWith("$requestId:") }

    fun put(streamId: String, rawLine: String, seq: Int? = null, now: Long = nowMillis()): Int =
        buffers.getOrPut(streamId) {
            trim(11)
            StreamResumeBuffer(streamId)
        }.append(rawLine, seq, now)

    fun replay(streamId: String, lastEventId: Int, now: Long = nowMillis()): List<String> =
        buffers[streamId]?.replayFrom(lastEventId, now) ?: emptyList()

    fun markFinished(streamId: String, now: Long = nowMillis()) {
        buffers[streamId]?.markFinished(now)
        release(streamId)
    }

    fun isFinished(streamId: String): Boolean = buffers[streamId]?.isFinished ?: false

    fun cleanupExpired(now: Long = nowMillis()): Int {
        val expired = buffers.entries.filter { (id, b) ->
            id !in active && b.isExpired(if (b.isFinished) finishedTtlMs else ttlMs, now)
        }.map { it.key }
        expired.forEach { buffers.remove(it) }
        return expired.size
    }

    fun bufferCount(): Int = buffers.size

    fun hasBuffer(streamId: String): Boolean = buffers.containsKey(streamId)

    fun get(streamId: String): StreamResumeBuffer? = buffers[streamId]

    fun clear() {
        buffers.clear()
        active.clear()
    }

    companion object {
        const val DEFAULT_TTL_MS = 600_000L
        const val FINISHED_TTL_MS = 60_000L
    }
}