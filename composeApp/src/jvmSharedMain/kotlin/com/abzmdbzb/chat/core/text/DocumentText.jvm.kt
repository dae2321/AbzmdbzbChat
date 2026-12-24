package com.abzmdbzb.chat.core.text

import org.apache.pdfbox.Loader
import org.apache.pdfbox.text.PDFTextStripper
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.zip.ZipInputStream

actual fun unzipEntries(bytes: ByteArray, maxEntries: Int, maxTotalBytes: Long): Map<String, ByteArray> {
    val out = LinkedHashMap<String, ByteArray>()
    var total = 0L
    try {
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (out.size < maxEntries) {
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory) continue
                val name = entry.name.replace('\\', '/').trimStart('/')
                if (name.isEmpty()) continue
                val buf = ByteArrayOutputStream()
                val chunk = ByteArray(16 * 1024)
                while (true) {
                    val n = zip.read(chunk)
                    if (n < 0) break
                    total += n
                    if (total > maxTotalBytes) break
                    buf.write(chunk, 0, n)
                }
                if (total > maxTotalBytes) break
                out[name] = buf.toByteArray()
            }
        }
    } catch (_: Throwable) {
        // 非法或不完整 zip：返回已读取条目，由调用方决定是否可用
    }
    return out
}

actual fun decodePlainText(bytes: ByteArray): String {
    if (bytes.isEmpty()) return ""
    if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
        return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
    }
    if (bytes.size >= 2) {
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        if (b0 == 0xFF && b1 == 0xFE) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        if (b0 == 0xFE && b1 == 0xFF) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
    }
    val utf8Strict = runCatching {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    }.getOrNull()
    if (utf8Strict != null) return utf8Strict
    return runCatching { String(bytes, Charset.forName("GB18030")) }.getOrElse { String(bytes, Charsets.UTF_8) }
}

actual fun extractPdfText(bytes: ByteArray, startPage: Int, endPage: Int): ExtractedPdf = runCatching {
    Loader.loadPDF(bytes).use { doc ->
        val total = doc.numberOfPages
        if (total <= 0) return@use ExtractedPdf(0, "")
        val s = startPage.coerceIn(1, total)
        val e = endPage.coerceIn(s, total)
        val stripper = PDFTextStripper()
        stripper.startPage = s
        stripper.endPage = e
        ExtractedPdf(total, stripper.getText(doc).trim())
    }
}.getOrDefault(ExtractedPdf(0, ""))
