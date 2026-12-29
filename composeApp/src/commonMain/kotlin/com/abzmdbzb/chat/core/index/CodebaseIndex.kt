package com.abzmdbzb.chat.core.index

import com.abzmdbzb.chat.core.memory.SemanticIndex
import com.abzmdbzb.chat.core.store.platformDataDir
import com.abzmdbzb.chat.core.store.sha256Hex
import com.abzmdbzb.chat.core.store.writeAtomicTextFile
import com.abzmdbzb.chat.core.store.readTextFile
import com.abzmdbzb.chat.core.store.nowMillis
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.math.ln

data class CodeSourceFile(
    val relativePath: String,
    val text: String,
)

data class CodeChunkDraft(
    val id: String,
    val path: String,
    val startLine: Int,
    val endLine: Int,
    val text: String,
    val fingerprint: String,
)

@Serializable
data class CodeIndexChunk(
    val id: String,
    val path: String,
    val startLine: Int,
    val endLine: Int,
    val text: String,
    val fingerprint: String,
    val vector: String = "",
)

@Serializable
data class CodebaseIndexData(
    val version: Int = 1,
    val workspace: String = "",
    val scope: String = "",
    val fileCount: Int = 0,
    val updatedAt: Long = 0L,
    val chunks: List<CodeIndexChunk> = emptyList(),
)

data class CodeSearchHit(
    val path: String,
    val startLine: Int,
    val endLine: Int,
    val text: String,
    val score: Float,
)

/** 代码库向量缓存按工作区路径哈希单独保存，避免覆盖语义记忆 semantic_index.json。 */
class CodebaseIndexStore(
    private val workspaceDir: String,
    baseDir: String = platformDataDir(),
) {
    private val normalizedRoot = workspaceDir.trim().replace('\\', '/').trimEnd('/')
    private val path = "${baseDir.trimEnd('/', '\\')}/code_indexes/" +
        sha256Hex(normalizedRoot.encodeToByteArray()).take(24) + ".json"
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun load(): CodebaseIndexData {
        val raw = readTextFile(path) ?: return CodebaseIndexData(workspace = workspaceDir)
        return runCatching { json.decodeFromString(CodebaseIndexData.serializer(), raw) }
            .getOrElse { CodebaseIndexData(workspace = workspaceDir) }
    }

    fun save(data: CodebaseIndexData) {
        writeAtomicTextFile(path, json.encodeToString(data))
    }

    fun clear() {
        save(CodebaseIndexData(workspace = workspaceDir))
    }
}

object CodebaseChunker {
    const val MAX_TOTAL_CHUNKS = 6000

    fun embedInput(relativePath: String, text: String): String = "代码文件：$relativePath\n$text"

    fun chunkFile(
        relativePath: String,
        text: String,
        maxChunkChars: Int = 1600,
        overlapLines: Int = 6,
        maxChunksPerFile: Int = 30,
    ): List<CodeChunkDraft> {
        val clean = text.replace("\r\n", "\n").replace('\r', '\n').trim()
        if (clean.isBlank() || '\u0000' in clean) return emptyList()
        val lines = clean.lines()
        val out = ArrayList<CodeChunkDraft>()
        var start = 0
        while (start < lines.size && out.size < maxChunksPerFile) {
            while (start < lines.size && lines[start].isBlank()) start++
            if (start >= lines.size || out.size >= maxChunksPerFile) break
            var end = start
            var chars = 0
            while (end < lines.size) {
                val nextLen = lines[end].length + 1
                if (end > start && chars + nextLen > maxChunkChars && chars >= maxChunkChars / 2) break
                chars += nextLen
                end++
                if (chars >= maxChunkChars) break
            }
            if (end <= start) end = start + 1
            val piece = lines.subList(start, end).joinToString("\n").trim()
            if (piece.isNotEmpty()) {
                val startLine = start + 1
                val endLine = end
                out += CodeChunkDraft(
                    id = "$relativePath:$startLine-$endLine",
                    path = relativePath,
                    startLine = startLine,
                    endLine = endLine,
                    text = piece,
                    fingerprint = SemanticIndex.fingerprint(embedInput(relativePath, piece)),
                )
            }
            if (end >= lines.size) break
            start = (end - overlapLines).coerceAtLeast(start + 1)
        }
        return out
    }
}

object CodebaseIndexer {
    const val BATCH_SIZE = 16

    suspend fun build(
        workspaceDir: String,
        scope: String,
        previous: CodebaseIndexData?,
        embed: suspend (List<String>) -> Result<List<FloatArray>>,
        allowUnembedded: Boolean = false,
        onProgress: (totalChunks: Int, embeddedChunks: Int) -> Unit = { _, _ -> },
    ): CodebaseIndexData = withContext(Dispatchers.Default) {
        val files = platformScanCodebaseFiles(workspaceDir)
        val drafts = ArrayList<CodeChunkDraft>()
        for (file in files) {
            if (drafts.size >= CodebaseChunker.MAX_TOTAL_CHUNKS) break
            drafts += CodebaseChunker.chunkFile(file.relativePath, file.text)
                .take(CodebaseChunker.MAX_TOTAL_CHUNKS - drafts.size)
        }

        val reusable = HashMap<String, String>()
        if (previous != null && previous.scope == scope) {
            for (c in previous.chunks) {
                if (c.vector.isNotBlank() && c.fingerprint !in reusable) reusable[c.fingerprint] = c.vector
            }
        }

        val vectorByFingerprint = HashMap<String, String>(reusable)
        val inputByFingerprint = HashMap<String, String>()
        val allDrafts = drafts.distinctBy { it.fingerprint }
        for (draft in allDrafts) {
            if (draft.fingerprint !in reusable) {
                val input = CodebaseChunker.embedInput(draft.path, draft.text)
                inputByFingerprint[draft.fingerprint] = input
            }
        }
        val missingInputs = inputByFingerprint.values.distinct()
        var embeddedCount = reusable.keys.count { fp -> allDrafts.any { it.fingerprint == fp } }
        onProgress(drafts.size, embeddedCount)

        var failedBatches = 0
        for (batch in missingInputs.chunked(BATCH_SIZE)) {
            currentCoroutineContext().ensureActive()
            val result = embed(batch)
            val vectors = result.getOrNull()
            if (vectors != null && vectors.size == batch.size) {
                batch.forEachIndexed { index, input ->
                    val vec = vectors[index]
                    if (vec.isNotEmpty()) {
                        vectorByFingerprint[SemanticIndex.fingerprint(input)] = SemanticIndex.encodeVector(vec)
                    }
                }
            } else {
                failedBatches++
                if (!allowUnembedded) {
                    throw IllegalStateException("嵌入模型调用失败：${result.exceptionOrNull()?.message ?: "向量返回数量不匹配"}")
                }
            }
            embeddedCount = vectorByFingerprint.size
            onProgress(drafts.size, embeddedCount)
        }

        val chunks = drafts.map { d ->
            CodeIndexChunk(
                id = d.id,
                path = d.path,
                startLine = d.startLine,
                endLine = d.endLine,
                text = d.text,
                fingerprint = d.fingerprint,
                vector = vectorByFingerprint[d.fingerprint].orEmpty(),
            )
        }
        CodebaseIndexData(
            version = 1,
            workspace = workspaceDir,
            scope = scope,
            fileCount = files.size,
            updatedAt = nowMillis(),
            chunks = chunks,
        )
    }
}

object CodebaseHybridSearch {
    private val IDENT_PATTERN = Regex("[A-Za-z0-9_]+")
    private val STOP_WORDS = setOf("the", "a", "an", "to", "of", "in", "on", "for", "and", "or", "is", "it", "val", "var", "fun")

    fun tokenize(text: String): List<String> {
        val out = ArrayList<String>()
        for (match in IDENT_PATTERN.findAll(text)) {
            val raw = match.value
            if (raw.length >= 2) out += raw.lowercase()
            if ('_' in raw) {
                raw.split('_').filter { it.length >= 2 }.forEach { out += it.lowercase() }
            }
            val camel = splitCamel(raw)
            if (camel.size > 1) camel.filter { it.length >= 2 }.forEach { out += it.lowercase() }
        }
        val cjkRun = StringBuilder()
        fun flushCjk() {
            val run = cjkRun.toString()
            if (run.length == 1) out += run
            else for (i in 0 until run.length - 1) out += run.substring(i, i + 2)
            cjkRun.setLength(0)
        }
        for (ch in text) {
            if (ch.code in 0x4E00..0x9FFF) cjkRun.append(ch) else flushCjk()
        }
        flushCjk()
        val filtered = out.filter { it !in STOP_WORDS }
        return (if (filtered.isEmpty()) out else filtered).distinct()
    }

    private fun splitCamel(raw: String): List<String> {
        val parts = ArrayList<String>()
        val cur = StringBuilder()
        for (i in raw.indices) {
            val ch = raw[i]
            val prev = raw.getOrNull(i - 1)
            if (prev != null && ch.isUpperCase() && prev.isLowerCase() && cur.isNotEmpty()) {
                parts += cur.toString()
                cur.setLength(0)
            }
            cur.append(ch)
        }
        if (cur.isNotEmpty()) parts += cur.toString()
        return parts
    }

    fun search(
        query: String,
        queryVector: FloatArray?,
        chunks: List<CodeIndexChunk>,
        limit: Int = 8,
        pathFilter: String? = null,
    ): List<CodeSearchHit> {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) return emptyList()
        val prefix = pathFilter?.trim()?.replace('\\', '/')?.trim('/')?.let { if (it == "." || it.isEmpty()) null else "$it/" }
        val candidates = if (prefix == null) chunks else chunks.filter { it.path.replace('\\', '/').startsWith(prefix) }
        if (candidates.isEmpty()) return emptyList()

        val queryTokens = tokenize(cleanQuery).take(24)
        val queryLower = cleanQuery.lowercase()
        val hasVectors = queryVector != null && candidates.any { it.vector.isNotBlank() }
        val n = candidates.size.coerceAtLeast(1)

        val df = HashMap<String, Int>()
        val tokenized = ArrayList<Pair<CodeIndexChunk, Map<String, Float>>>()
        for (c in candidates) {
            val textTokens = tokenize(c.text).groupingBy { it }.eachCount()
            val pathTokens = tokenize(c.path.replace('/', ' ')).toSet()
            val weights = HashMap<String, Float>()
            for ((token, count) in textTokens) weights[token] = count.toFloat()
            for (pt in pathTokens) weights[pt] = (weights[pt] ?: 0f) + 3f
            for (token in queryTokens) if (weights.containsKey(token)) df[token] = (df[token] ?: 0) + 1
            tokenized += c to weights
        }

        val kwScores = HashMap<String, Float>()
        val cosines = HashMap<String, Float>()
        var maxKw = 0f
        for ((chunk, weights) in tokenized) {
            var kw = 0f
            for (token in queryTokens) {
                val tf = weights[token] ?: continue
                val idf = ln(1.0 + (n + 0.5) / ((df[token] ?: 0) + 0.5)).toFloat().coerceAtLeast(0.1f)
                kw += idf * (tf * 2.5f / (tf + 1.5f))
            }
            if (queryLower.length >= 2 && chunk.text.lowercase().contains(queryLower)) kw += 2f
            if (kw > 0f) kwScores[chunk.id] = kw
            if (kw > maxKw) maxKw = kw

            if (queryVector != null && chunk.vector.isNotBlank()) {
                val vec = SemanticIndex.decodeVector(chunk.vector)
                if (vec != null) cosines[chunk.id] = SemanticIndex.cosineSimilarity(queryVector, vec)
            }
        }
        val maxKwRaw = maxKw
        if (kwScores.isEmpty() && cosines.values.none { it >= 0.38f }) return emptyList()

        val scored = ArrayList<Pair<CodeIndexChunk, Float>>()
        for (chunk in candidates) {
            val kwNorm = if (maxKwRaw > 0f) (kwScores[chunk.id] ?: 0f) / maxKwRaw else 0f
            val cos = cosines[chunk.id]
            val vecNorm = if (cos != null) ((cos - 0.2f) / 0.6f).coerceIn(0f, 1f) else 0f
            val combined = if (hasVectors) 0.55f * vecNorm + 0.45f * kwNorm else kwNorm
            val relevant = kwNorm >= 0.12f || (cos != null && cos >= 0.38f)
            if (relevant && combined > 0.02f) scored += chunk to combined
        }
        return scored
            .sortedWith(compareByDescending<Pair<CodeIndexChunk, Float>> { it.second }
                .thenByDescending { kwScores[it.first.id] ?: 0f }
                .thenBy { it.first.path }
                .thenBy { it.first.startLine })
            .take(limit.coerceIn(1, 30))
            .map { (c, score) ->
                CodeSearchHit(c.path, c.startLine, c.endLine, c.text, score)
            }
    }
}
