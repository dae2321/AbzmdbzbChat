package com.abzmdbzb.chat.core.memory

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SemanticIndexTest {
    @Test
    fun vectorBase64RoundTripPreservesBits() {
        val vec = floatArrayOf(0f, 1f, -1f, 0.125f, -3.14159f, 1024.5f, Float.MAX_VALUE, Float.MIN_VALUE)
        val encoded = SemanticIndex.encodeVector(vec)
        val decoded = SemanticIndex.decodeVector(encoded)
        assertNotNull(decoded)
        assertEquals(vec.size, decoded.size)
        for (i in vec.indices) assertEquals(vec[i].toRawBits(), decoded[i].toRawBits())
        assertEquals(null, SemanticIndex.decodeVector(""))
        assertEquals(null, SemanticIndex.decodeVector("not-base64!!"))
    }

    @Test
    fun cosineSimilarityRanksRelatedVectorsHigher() {
        val query = floatArrayOf(1f, 0f, 0f)
        val close = SemanticIndex.cosineSimilarity(query, floatArrayOf(0.9f, 0.1f, 0f))
        val far = SemanticIndex.cosineSimilarity(query, floatArrayOf(0f, 0f, 1f))
        assertTrue(close > 0.99f)
        assertTrue(abs(far) < 0.001f)
        assertEquals(0f, SemanticIndex.cosineSimilarity(query, floatArrayOf(1f, 0f)))
    }

    @Test
    fun chunkTextRespectsLimitsAndMakesProgress() {
        val long = buildString { repeat(120) { append("第${it}段内容，介绍网关调度与重试机制。") } }
        val chunks = SemanticIndex.chunkText(long, maxChars = 140, overlap = 20, maxChunks = 2)
        assertEquals(2, chunks.size)
        assertTrue(chunks.all { it.length <= 140 })
        assertTrue(chunks.all { it.isNotBlank() })
        assertEquals(emptyList(), SemanticIndex.chunkText("   "))
        assertEquals(listOf("短文本"), SemanticIndex.chunkText("短文本"))
    }

    @Test
    fun fingerprintIsStableAndDetectsChanges() {
        assertEquals(SemanticIndex.fingerprint("跨对话记忆"), SemanticIndex.fingerprint("跨对话记忆"))
        assertTrue(SemanticIndex.fingerprint("跨对话记忆") != SemanticIndex.fingerprint("跨对话记忆！"))
    }

    @Test
    fun rankFiltersConversationDedupesMessagesAndAppliesLimits() {
        val query = floatArrayOf(1f, 0f, 0f)
        fun entry(id: String, conv: String, msg: String, vec: FloatArray, text: String = id) = MemoryEntry(
            id = id,
            conversationId = conv,
            messageId = msg,
            text = text,
            vector = SemanticIndex.encodeVector(vec),
        )
        val entries = listOf(
            entry("a1", "c1", "m1", floatArrayOf(1f, 0f, 0f)),
            entry("a2", "c1", "m1", floatArrayOf(0.99f, 0.01f, 0f)), // 同一消息的另一个片段，应去重
            entry("b1", "c1", "m2", floatArrayOf(0.95f, 0.05f, 0f)),
            entry("c1", "c2", "m3", floatArrayOf(0.9f, 0.1f, 0f)),
            entry("d1", "c2", "m4", floatArrayOf(0.85f, 0.15f, 0f)), // 每个对话最多 2 条
            entry("e1", "c3", "m5", floatArrayOf(0f, 0f, 1f)), // 不相关
            entry("f1", "c4", "m6", floatArrayOf(1f, 0f, 0f)), // 被排除的对话
        )
        val hits = SemanticIndex.rank(
            query = query,
            entries = entries,
            excludeConversationId = "c4",
            limit = 10,
            minScore = 0.5f,
            maxPerConversation = 2,
        )
        assertEquals(listOf("a1", "b1", "c1", "d1"), hits.map { it.entry.id })
        assertTrue(hits.none { it.entry.conversationId == "c4" })
        assertTrue(hits.none { it.entry.id == "a2" })
    }

    @Test
    fun recallContextRespectsCharacterBudget() {
        val hits = (1..5).map { i ->
            SemanticHit(
                MemoryEntry(id = "e$i", conversationId = "c$i", text = "片段内容".repeat(80)),
                score = 0.9f - i * 0.05f,
            )
        }
        val text = SemanticIndex.formatRecallContext(hits = hits, titleOf = { "对话" }, maxChars = 700)
        assertTrue(text.startsWith("以下是用户其他历史对话中可能相关的片段"))
        assertTrue(text.length <= 700)
        assertTrue(text.contains("【对话】"))
    }
}