package com.abzmdbzb.chat.core.memory

import com.abzmdbzb.chat.core.store.platformDataDir
import com.abzmdbzb.chat.core.store.readTextFile
import com.abzmdbzb.chat.core.store.writeTextFile
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.math.sqrt

/** 本地语义索引中的一个片段：向量用 base64 float32 存储，避免 JSON 浮点数组膨胀。 */
@Serializable
data class MemoryEntry(
    val id: String,
    val conversationId: String,
    val messageId: String = "",
    val role: String = "user",
    val text: String,
    val fingerprint: String = "",
    val vector: String = "",
    val createdAt: Long = 0L,
)

@Serializable
data class SemanticIndexData(
    val version: Int = 1,
    val entries: List<MemoryEntry> = emptyList(),
)

data class SemanticHit(
    val entry: MemoryEntry,
    val score: Float,
)

class SemanticIndexStore(private val dir: String = platformDataDir()) {
    private val path = "$dir/semantic_index.json"
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun load(): SemanticIndexData {
        val text = readTextFile(path) ?: return SemanticIndexData()
        return runCatching { json.decodeFromString<SemanticIndexData>(text) }
            .getOrElse { SemanticIndexData() }
    }

    fun save(data: SemanticIndexData) {
        runCatching { writeTextFile(path, json.encodeToString(data)) }
    }

    fun clear() {
        save(SemanticIndexData())
    }
}

object SemanticIndex {
    const val DEFAULT_DIMENSIONS = 1024

    /** 把一条消息切成适合嵌入的片段；控制片段数量，避免长对话索引无上限增长。 */
    fun chunkText(
        text: String,
        maxChars: Int = 700,
        overlap: Int = 80,
        maxChunks: Int = 2,
    ): List<String> {
        val clean = text.replace("\r\n", "\n").trim()
        if (clean.isEmpty()) return emptyList()
        if (clean.length <= maxChars) return listOf(clean)
        val out = ArrayList<String>()
        var start = 0
        while (start < clean.length && out.size < maxChunks) {
            val limit = (start + maxChars).coerceAtMost(clean.length)
            var end = limit
            if (limit < clean.length) {
                val minBreak = start + maxChars / 2
                val window = clean.substring(minBreak, limit)
                val rel = window.indexOfLast { it == '\n' || it == '。' || it == '！' || it == '？' || it == '.' || it == '!' || it == '?' || it == '；' || it == ';' || it == ' ' }
                if (rel >= 0) end = minBreak + rel + 1
            }
            val piece = clean.substring(start, end).trim()
            if (piece.isNotEmpty()) out.add(piece)
            if (end >= clean.length) break
            start = (end - overlap).coerceAtLeast(start + 1)
        }
        return out
    }

    /** 跨平台稳定的内容指纹（FNV-1a 32 位 + 长度），内容没变时复用旧向量，避免重复调用嵌入模型。 */
    fun fingerprint(text: String): String {
        var h = -2128831035 // 0x811c9dc5
        for (ch in text) {
            h = h xor ch.code
            h *= 16777619
        }
        return text.length.toString(16) + ":" + (h.toUInt().toString(16))
    }

    fun encodeVector(vector: FloatArray): String {
        val bytes = ByteArray(vector.size * 4)
        for (i in vector.indices) {
            val bits = vector[i].toRawBits()
            bytes[i * 4] = (bits and 0xFF).toByte()
            bytes[i * 4 + 1] = ((bits ushr 8) and 0xFF).toByte()
            bytes[i * 4 + 2] = ((bits ushr 16) and 0xFF).toByte()
            bytes[i * 4 + 3] = ((bits ushr 24) and 0xFF).toByte()
        }
        return base64Encode(bytes)
    }

    fun decodeVector(encoded: String): FloatArray? {
        if (encoded.isBlank()) return null
        val bytes = base64Decode(encoded) ?: return null
        if (bytes.isEmpty() || bytes.size % 4 != 0) return null
        val out = FloatArray(bytes.size / 4)
        for (i in out.indices) {
            val b0 = bytes[i * 4].toInt() and 0xFF
            val b1 = bytes[i * 4 + 1].toInt() and 0xFF
            val b2 = bytes[i * 4 + 2].toInt() and 0xFF
            val b3 = bytes[i * 4 + 3].toInt() and 0xFF
            out[i] = Float.fromBits(b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24))
        }
        return out
    }

    fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
        if (a.isEmpty() || a.size != b.size) return 0f
        var dot = 0.0
        var na = 0.0
        var nb = 0.0
        for (i in a.indices) {
            val x = a[i].toDouble()
            val y = b[i].toDouble()
            dot += x * y
            na += x * x
            nb += y * y
        }
        if (na <= 0.0 || nb <= 0.0) return 0f
        return (dot / (sqrt(na) * sqrt(nb))).toFloat()
    }

    /** 按余弦相似度排序，过滤低相关结果，同一条消息只保留最相关的片段并限制每个对话的命中数。 */
    fun rank(
        query: FloatArray,
        entries: List<MemoryEntry>,
        excludeConversationId: String? = null,
        limit: Int = 10,
        minScore: Float = 0.2f,
        maxPerConversation: Int = 2,
    ): List<SemanticHit> {
        if (query.isEmpty() || entries.isEmpty()) return emptyList()
        val scored = entries.mapNotNull { entry ->
            if (excludeConversationId != null && entry.conversationId == excludeConversationId) return@mapNotNull null
            val vec = decodeVector(entry.vector) ?: return@mapNotNull null
            val score = cosineSimilarity(query, vec)
            if (score >= minScore) SemanticHit(entry, score) else null
        }.sortedByDescending { it.score }

        val seenMessages = HashSet<String>()
        val perConv = HashMap<String, Int>()
        val out = ArrayList<SemanticHit>()
        for (hit in scored) {
            val msgKey = hit.entry.conversationId + ":" + hit.entry.messageId.ifBlank { hit.entry.id }
            if (!seenMessages.add(msgKey)) continue
            val count = perConv[hit.entry.conversationId].orZero()
            if (count >= maxPerConversation) continue
            perConv[hit.entry.conversationId] = count + 1
            out.add(hit)
            if (out.size >= limit) break
        }
        return out
    }

    private fun Int?.orZero(): Int = this ?: 0

    /** 把检索到的历史片段整理成注入系统提示词的上下文。 */
    fun formatRecallContext(
        hits: List<SemanticHit>,
        titleOf: (String) -> String,
        maxChars: Int = 2600,
    ): String {
        if (hits.isEmpty()) return ""
        val sb = StringBuilder(
            "以下是用户其他历史对话中可能相关的片段。只有在确实有助于回答当前问题时才参考；" +
                "不要提及检索、记忆或片段来源，也不要编造片段中没有的信息：",
        )
        var used = sb.length
        for (hit in hits) {
            val title = titleOf(hit.entry.conversationId).trim().ifBlank { "历史对话" }.take(40)
            val snippet = hit.entry.text.trim().replace(Regex("\\s+"), " ").take(600)
            val line = "\n- 【$title】$snippet"
            if (used + line.length > maxChars) break
            sb.append(line)
            used += line.length
        }
        return sb.toString()
    }

    private const val B64_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    internal fun base64Encode(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        val out = StringBuilder((bytes.size + 2) / 3 * 4)
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 0xFF
            val b1 = if (i + 1 < bytes.size) bytes[i + 1].toInt() and 0xFF else 0
            val b2 = if (i + 2 < bytes.size) bytes[i + 2].toInt() and 0xFF else 0
            val triple = (b0 shl 16) or (b1 shl 8) or b2
            out.append(B64_ALPHABET[(triple ushr 18) and 0x3F])
            out.append(B64_ALPHABET[(triple ushr 12) and 0x3F])
            out.append(if (i + 1 < bytes.size) B64_ALPHABET[(triple ushr 6) and 0x3F] else '=')
            out.append(if (i + 2 < bytes.size) B64_ALPHABET[triple and 0x3F] else '=')
            i += 3
        }
        return out.toString()
    }

    internal fun base64Decode(text: String): ByteArray? {
        val clean = text.filterNot { it == '\n' || it == '\r' || it == ' ' }
        if (clean.isEmpty()) return ByteArray(0)
        if (clean.length % 4 != 0) return null
        val out = ArrayList<Byte>(clean.length / 4 * 3)
        var i = 0
        while (i < clean.length) {
            val c0 = B64_ALPHABET.indexOf(clean[i])
            val c1 = B64_ALPHABET.indexOf(clean[i + 1])
            val c2 = if (clean[i + 2] == '=') -2 else B64_ALPHABET.indexOf(clean[i + 2])
            val c3 = if (clean[i + 3] == '=') -2 else B64_ALPHABET.indexOf(clean[i + 3])
            if (c0 < 0 || c1 < 0 || c2 == -1 || c3 == -1 || (clean[i + 2] == '=' && clean[i + 3] != '=')) return null
            val triple = (c0 shl 18) or (c1 shl 12) or ((if (c2 == -2) 0 else c2) shl 6) or (if (c3 == -2) 0 else c3)
            out.add(((triple ushr 16) and 0xFF).toByte())
            if (c2 != -2) out.add(((triple ushr 8) and 0xFF).toByte())
            if (c3 != -2) out.add((triple and 0xFF).toByte())
            i += 4
        }
        return out.toByteArray()
    }
}