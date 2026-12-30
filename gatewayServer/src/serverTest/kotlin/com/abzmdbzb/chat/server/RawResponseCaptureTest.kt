package com.abzmdbzb.chat.server

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 原始上游响应落盘：排查「上游到底返回了什么」时要有据可查。
 */
class RawResponseCaptureTest {

    @Test
    fun savesRawResponseWithHeaderAndLines() {
        val dir = Files.createTempDirectory("abz-raw").toFile()
        try {
            val diagnostics = GatewayDiagnostics(dir.absolutePath)
            diagnostics.saveRawResponse("req_1", "z-ai/glm-5.3-flash", listOf("""{"a":1}""", """{"b":2}"""))
            val files = File(dir, "responses").listFiles { f -> f.name.endsWith(".ndjson") }.orEmpty()
            assertEquals(1, files.size, "应落盘一个原始响应文件")
            val text = files.first().readText()
            assertTrue(text.contains("# requestId=req_1"), text)
            assertTrue(text.contains("# model=z-ai/glm-5.3-flash"), text)
            assertTrue(text.contains("""{"a":1}"""), text)
            assertTrue(text.contains("""{"b":2}"""), text)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun ignoresEmptyLines() {
        val dir = Files.createTempDirectory("abz-raw-empty").toFile()
        try {
            val diagnostics = GatewayDiagnostics(dir.absolutePath)
            diagnostics.saveRawResponse("req_2", "m", emptyList())
            assertTrue(!File(dir, "responses").exists() || File(dir, "responses").listFiles().orEmpty().isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun truncatesOversizedResponse() {
        val dir = Files.createTempDirectory("abz-raw-big").toFile()
        try {
            val diagnostics = GatewayDiagnostics(dir.absolutePath)
            val huge = List(5000) { "x".repeat(400) }
            diagnostics.saveRawResponse("req_3", "m", huge)
            val file = File(dir, "responses").listFiles { f -> f.name.endsWith(".ndjson") }!!.first()
            val size = file.length()
            assertTrue(size <= GatewayDiagnostics.MAX_RESPONSE_BYTES + 4096, "文件应被截断，实际 $size")
            assertTrue(file.readText().contains("已截断"), "应标注截断")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun keepsOnlyRecentFiles() {
        val dir = Files.createTempDirectory("abz-raw-many").toFile()
        try {
            val diagnostics = GatewayDiagnostics(dir.absolutePath)
            repeat(GatewayDiagnostics.MAX_RESPONSE_FILES + 10) { i ->
                diagnostics.saveRawResponse("req_$i", "m", listOf("""{"i":$i}"""))
            }
            val files = File(dir, "responses").listFiles { f -> f.name.endsWith(".ndjson") }.orEmpty()
            assertTrue(files.size <= GatewayDiagnostics.MAX_RESPONSE_FILES, "保留文件数应受限，实际 ${files.size}")
        } finally {
            dir.deleteRecursively()
        }
    }
}
