package com.abzmdbzb.chat.core.index

import com.abzmdbzb.chat.core.memory.SemanticIndex
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CodebaseIndexCoreTest {
    @Test
    fun chunkFileKeepsAccurateLineRangesAndOverlap() {
        val content = (1..120).joinToString("\n") { i ->
            when (i) {
                10 -> "fun authenticateToken(token: String): Boolean {"
                20 -> "}"
                70 -> "fun compressBitmapImage() {"
                else -> "    val value$i = $i // padding line to make chunk grow reasonably long for chunking"
            }
        }
        val chunks = CodebaseChunker.chunkFile("src/Auth.kt", content, maxChunkChars = 500, overlapLines = 4)
        assertTrue(chunks.size >= 2)
        for (c in chunks) {
            val rawLines = content.split("\n")
            assertTrue(c.startLine >= 1 && c.endLine >= c.startLine)
            assertEquals(rawLines[c.startLine - 1].trim(), c.text.lines().first().trim())
        }
        assertTrue(chunks.drop(1).zip(chunks.dropLast(1)).all { (next, prev) -> next.startLine <= prev.endLine })

        assertTrue(CodebaseChunker.chunkFile("a.bin", "abc\u0000def").isEmpty())
        assertTrue(CodebaseChunker.chunkFile("empty.kt", "   \n  ").isEmpty())
    }

    @Test
    fun tokenizeSplitsCamelSnakeAndChineseBigrams() {
        val tokens = CodebaseHybridSearch.tokenize("getUserById read_file 用户登录验证")
        assertTrue("getuserbyid" in tokens)
        assertTrue("user" in tokens)
        assertTrue("read" in tokens && "file" in tokens && "read_file" in tokens)
        assertTrue("用户" in tokens && "登录" in tokens)
    }

    private fun chunk(id: String, path: String, text: String, vector: FloatArray? = null) = CodeIndexChunk(
        id = id, path = path, startLine = 1, endLine = text.lines().size, text = text,
        fingerprint = SemanticIndex.fingerprint(text),
        vector = vector?.let { SemanticIndex.encodeVector(it) }.orEmpty(),
    )

    @Test
    fun keywordOnlySearchRespectsPathFilterAndAvoidsIrrelevantHits() {
        val chunks = listOf(
            chunk("1", "src/auth/LoginService.kt", "class LoginService { fun loginWithToken(token: String) = verifyToken(token) }"),
            chunk("2", "src/media/ImageCompressor.kt", "class ImageCompressor { fun compressBitmap(bitmap: Bitmap) }"),
        )
        val hits = CodebaseHybridSearch.search("登录 token LoginService", null, chunks, limit = 5)
        assertTrue(hits.isNotEmpty())
        assertEquals("src/auth/LoginService.kt", hits.first().path)

        val filtered = CodebaseHybridSearch.search("LoginService", null, chunks, pathFilter = "src/media")
        assertTrue(filtered.isEmpty())

        assertTrue(CodebaseHybridSearch.search("zzzznotfoundxyz", null, chunks).isEmpty())
    }

    @Test
    fun semanticVectorAndKeywordSignalsCombineForRanking() {
        val vecA = floatArrayOf(1f, 0f)
        val vecB = floatArrayOf(0f, 1f)
        val chunks = listOf(
            chunk("vec-hit", "src/a.kt", "parseData helper", vecA),
            chunk("kw-heavy", "src/b.kt", "parseData parseData parseData parseData", vecB),
        )
        val hits = CodebaseHybridSearch.search("parseData", vecA, chunks, limit = 2)
        assertTrue(hits.size >= 1)
        assertEquals("src/a.kt", hits.first().path)
        assertFalse(hits.first().text.isBlank())
    }
}
