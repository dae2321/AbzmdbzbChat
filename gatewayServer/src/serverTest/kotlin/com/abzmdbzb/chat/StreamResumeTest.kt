package com.abzmdbzb.chat

import com.abzmdbzb.chat.core.stream.ResumeBufferRegistry
import com.abzmdbzb.chat.core.stream.StreamResumeBuffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StreamResumeTest {

    @Test
    fun buffer_appendAndReplayFromLastEventId() {
        val buffer = StreamResumeBuffer("s1", maxSize = 10)
        val now = 1_000L
        assertEquals(1, buffer.append("data: a", now = now))
        assertEquals(2, buffer.append("data: b", now = now))
        assertEquals(3, buffer.append("data: c", now = now))
        assertEquals(3, buffer.latestSeq)
        assertEquals(1, buffer.earliestSeq)

        val all = buffer.replayFrom(0, now)
        assertEquals(listOf("id: 1\ndata: a", "id: 2\ndata: b", "id: 3\ndata: c"), all)
        val after2 = buffer.replayFrom(2, now)
        assertEquals(listOf("id: 3\ndata: c"), after2)
        assertEquals(emptyList(), buffer.replayFrom(3, now))
    }

    @Test
    fun buffer_evictsOldEventsAndReplayReturnsRemainingWhenBehind() {
        val buffer = StreamResumeBuffer("s2", maxSize = 3)
        repeat(5) { buffer.append("data: $it", now = 1_000L + it) }
        assertEquals(5, buffer.latestSeq)
        assertEquals(3, buffer.earliestSeq)
        assertEquals(3, buffer.size)
        // lastEventId 早于最早事件 → 直接重放全部现存事件
        val replayed = buffer.replayFrom(1, 2_000L)
        assertEquals(3, replayed.size)
        assertEquals("id: 3\ndata: 2", replayed.first())
        assertEquals("id: 5\ndata: 4", replayed.last())
    }

    @Test
    fun buffer_markFinished() {
        val buffer = StreamResumeBuffer("s3")
        assertFalse(buffer.isFinished)
        buffer.markFinished(5_000L)
        assertTrue(buffer.isFinished)
        assertEquals(5_000L, buffer.finishedAt)
    }

    @Test
    fun registry_ttlCleanupAndFinishedBuffer() {
        val registry = ResumeBufferRegistry(ttlMs = 600_000L, finishedTtlMs = 60_000L)
        val now = 10_000L
        registry.put("a", "data: x", now = now)
        registry.put("b", "data: y", now = now)
        registry.markFinished("b", now = now)
        assertEquals(2, registry.bufferCount())
        assertTrue(registry.hasBuffer("a"))
        assertTrue(registry.isFinished("b"))

        // 61 秒后：已结束的 b 过期清理，a 仍在
        assertEquals(1, registry.cleanupExpired(now + 61_000L))
        assertFalse(registry.hasBuffer("b"))
        assertTrue(registry.hasBuffer("a"))

        // 601 秒后：a 也过期
        assertEquals(1, registry.cleanupExpired(now + 601_000L))
        assertEquals(0, registry.bufferCount())
    }

    @Test
    fun onlyContiguousCommittedEventsAreEligibleForNativeReplay() {
        val buffer = StreamResumeBuffer("native", maxSize = 3)
        buffer.append("one")
        buffer.append("two")
        assertEquals(null, buffer.committedAfter(1))
        buffer.append("four", seq = 4)
        buffer.append("done")
        buffer.markFinished()
        assertEquals(null, buffer.committedAfter(0))
        assertEquals(null, buffer.committedAfter(1))
        assertEquals(null, buffer.committedAfter(2))
        assertEquals(listOf("four", "done"), buffer.committedAfter(3))
        assertEquals(listOf("done"), buffer.committedAfter(4))
        assertEquals(null, buffer.committedAfter(5))
        assertTrue(runCatching { buffer.append("extra") }.isFailure)
    }

    @Test
    fun largePayloadAndCapacityLimitsNeverProduceAPartialReplay() {
        val registry = ResumeBufferRegistry()
        repeat(13) { registry.put("task$it", "text", now = it.toLong()) }
        assertEquals(12, registry.bufferCount())
        assertFalse(registry.hasBuffer("task0"))
        registry.put("task12", "x".repeat(512_001), now = 13)
        registry.put("task12", "done", now = 14)
        registry.markFinished("task12", now = 15)
        val buffer = requireNotNull(registry.get("task12"))
        assertEquals(1, buffer.size)
        assertEquals(null, buffer.committedAfter(1))
        assertEquals(listOf("done"), buffer.committedAfter(2))
        assertEquals(1, registry.cleanupExpired(now = 60_016))
        assertFalse(registry.hasBuffer("task12"))
    }

    @Test
    fun registry_replayUsesBuffer() {
        val registry = ResumeBufferRegistry()
        registry.put("r1", "data: 1", now = 1_000L)
        registry.put("r1", "data: 2", now = 1_000L)
        val replayed = registry.replay("r1", 1, 1_000L)
        assertEquals(listOf("id: 2\ndata: 2"), replayed)
    }

    @Test
    fun reservedLiveBuffersSurviveOtherTrafficAndIdleCleanupWithinChatLimit() {
        val registry = ResumeBufferRegistry()
        val live = (1..16).associate { "active$it" to registry.ensure("active$it") }
        for ((key, original) in live) {
            assertTrue(registry.get(key) === original, key)
            registry.put(key, "first", now = 1_000)
        }
        registry.cleanupExpired(1_000_000)
        for ((key, original) in live) assertTrue(registry.get(key) === original, key)
        for ((key, original) in live) {
            registry.put(key, "done", now = 1_000_001)
            registry.markFinished(key, now = 1_000_002)
            assertEquals(listOf("first", "done"), registry.get(key)?.committedAfter(0), key)
            assertTrue(registry.get(key) === original)
        }
        assertTrue(registry.bufferCount() <= 12)
    }

    @Test
    fun activeRequestDoesNotLoseItsPrefixToFinishedTraffic() {
        val registry = ResumeBufferRegistry()
        val original = registry.ensure("generating")
        registry.put("generating", "first", now = 1)
        repeat(40) {
            registry.put("old$it", "done", now = it + 2L)
            registry.markFinished("old$it", now = it + 2L)
        }
        assertTrue(registry.get("generating") === original)
        assertEquals(listOf("first"), original.pendingAfter(0))
        registry.put("generating", "done", now = 44)
        registry.markFinished("generating", now = 44)
        assertEquals(listOf("done"), original.committedAfter(1))
        assertEquals(12, registry.bufferCount())
    }
}
