package com.abzmdbzb.chat.core.tools

import com.abzmdbzb.chat.core.text.DocumentTextExtractor
import com.abzmdbzb.chat.core.text.decodePlainText
import com.abzmdbzb.chat.core.text.extractPdfText
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.font.Standard14Fonts
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.imageio.ImageIO
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class NewMediaArchiveTest {
    private lateinit var root: File
    private lateinit var tools: Map<String, ToolDef>

    @BeforeTest
    fun setup() {
        root = Files.createTempDirectory("abz_media_tools").toFile()
        tools = DesktopTools.build { root.absolutePath }.associateBy { it.name }
    }

    @AfterTest
    fun teardown() {
        root.deleteRecursively()
    }

    private fun output(name: String, args: JsonObject): ToolOutput {
        val t = tools.getValue(name)
        return t.richHandler?.invoke(args) ?: ToolOutput(t.handler(args))
    }

    private fun makeDocx(file: File, text: String) {
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("word/document.xml"))
            val xml = """<?xml version="1.0" encoding="UTF-8"?><w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body><w:p><w:r><w:t>$text</w:t></w:r></w:p><w:p><w:r><w:t>第二段内容</w:t></w:r></w:p></w:body></w:document>"""
            zip.write(xml.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
    }

    @Test
    fun documentTextExtractorHandlesTextDocxAndPdf() {
        val txt = "你好，世界\nHello 文档".toByteArray(Charsets.UTF_8)
        assertEquals("你好，世界\nHello 文档", decodePlainText(txt))
        val gbk = "中文 GBK 文件".toByteArray(charset("GB18030"))
        assertEquals("中文 GBK 文件", decodePlainText(gbk))

        val docx = File(root, "note.docx")
        makeDocx(docx, "第一段内容")
        val docResult = assertNotNull(DocumentTextExtractor.extract("note.docx", docx.readBytes(), 10_000))
        assertEquals("docx", docResult.kind)
        assertTrue(docResult.text.contains("第一段内容"), docResult.text)
        assertTrue(docResult.text.contains("第二段内容"), docResult.text)

        val pdf = File(root, "sample.pdf")
        PDDocument().use { doc ->
            val page = PDPage()
            doc.addPage(page)
            PDPageContentStream(doc, page).use { cs ->
                cs.beginText()
                cs.setFont(PDType1Font(Standard14Fonts.FontName.HELVETICA), 14f)
                cs.newLineAtOffset(72f, 700f)
                cs.showText("Hello PDF Extractor")
                cs.endText()
            }
            doc.save(pdf)
        }
        val pdfOut = extractPdfText(pdf.readBytes())
        assertEquals(1, pdfOut.pageCount)
        assertTrue(pdfOut.text.contains("Hello PDF Extractor"), pdfOut.text)
        val pdfResult = assertNotNull(DocumentTextExtractor.extract("sample.pdf", pdf.readBytes(), 10_000))
        assertEquals("pdf", pdfResult.kind)
        assertTrue(pdfResult.text.contains("Hello PDF Extractor"))
    }

    private fun makeZip(file: File, entries: Map<String, String>) {
        ZipOutputStream(file.outputStream()).use { zip ->
            for ((name, content) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
    }

    @Test
    fun archiveToolsListExtractAndRejectTraversal() {
        val zipFile = File(root, "demo.zip")
        makeZip(zipFile, mapOf("a.txt" to "alpha", "sub/b.txt" to "beta"))
        val list = output("archive_list", buildJsonObject { put("path", "demo.zip") })
        assertTrue(list.text.contains("a.txt"), list.text)
        assertTrue(list.text.contains("sub/b.txt"), list.text)
        assertTrue(list.text.contains("共 2 个条目"), list.text)

        val extract = output("archive_extract", buildJsonObject {
            put("path", "demo.zip")
            put("dest", "out")
        })
        assertTrue(extract.text.contains("已解压 2 个文件"), extract.text)
        assertEquals("alpha", File(root, "out/a.txt").readText())
        assertEquals("beta", File(root, "out/sub/b.txt").readText())

        // 已存在的非空目录未传 overwrite 时应拒绝
        val again = runCatching { output("archive_extract", buildJsonObject { put("path", "demo.zip"); put("dest", "out") }) }
        assertTrue(again.isFailure)
        assertTrue(again.exceptionOrNull()!!.message!!.contains("非空"))

        // 路径穿越压缩包必须拒绝
        val badZip = File(root, "bad.zip")
        makeZip(badZip, mapOf("../evil.txt" to "oops", "ok.txt" to "fine"))
        val bad = runCatching { output("archive_extract", buildJsonObject { put("path", "bad.zip"); put("dest", "badout") }) }
        assertTrue(bad.isFailure)
        assertTrue(bad.exceptionOrNull()!!.message!!.contains("不安全"), bad.exceptionOrNull()!!.message)
        assertFalse(File(root, "evil.txt").exists())

        // gzip 单文件
        val gz = File(root, "hello.txt.gz")
        GZIPOutputStream(gz.outputStream()).use { it.write("gzip content".toByteArray()) }
        val gzOut = output("archive_extract", buildJsonObject { put("path", "hello.txt.gz"); put("dest", "gzout") })
        assertTrue(gzOut.text.contains("已解压 1 个文件"), gzOut.text)
        assertEquals("gzip content", File(root, "gzout/hello.txt").readText())
    }

    @Test
    fun mediaToolsAnalyzeImageAndReadDocument() {
        val imgFile = File(root, "pic.png")
        val img = BufferedImage(320, 160, BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics()
        g.color = Color(30, 120, 200)
        g.fillRect(0, 0, 320, 160)
        g.dispose()
        ImageIO.write(img, "png", imgFile)

        val imgOut = output("image_analyze", buildJsonObject {
            put("path", "pic.png")
            put("include_image", true)
        })
        assertTrue(imgOut.text.contains("320"), imgOut.text)
        assertTrue(imgOut.text.contains("160"), imgOut.text)
        assertTrue(imgOut.text.contains("PNG", ignoreCase = true), imgOut.text)
        assertNotNull(imgOut.imagesBase64)
        assertFalse(imgOut.imagesBase64!!.isEmpty())

        val docx = File(root, "doc.docx")
        makeDocx(docx, "工具读取测试")
        val docOut = output("document_read", buildJsonObject { put("path", "doc.docx") })
        assertTrue(docOut.text.contains("工具读取测试"), docOut.text)
        assertTrue(docOut.text.contains("第二段内容"), docOut.text)

        val txtOut = output("document_read", buildJsonObject { put("path", "doc.docx"); put("query", "读取") })
        assertTrue(txtOut.text.contains("工具读取测试"), txtOut.text)
    }

    @Test
    fun mediaToolsAnalyzeVideoWithFfmpegWhenAvailable() {
        val ffmpeg = MediaBinaries.find("ffmpeg") ?: return
        val video = File(root, "clip.mp4")
        val gen = MediaBinaries.run(
            listOf(ffmpeg.absolutePath, "-y", "-f", "lavfi", "-i", "testsrc=size=320x180:rate=12", "-t", "1", "-pix_fmt", "yuv420p", video.absolutePath),
            timeoutSec = 30,
        )
        if (gen.exitCode != 0 || !video.exists()) return
        val out = output("video_analyze", buildJsonObject {
            put("path", "clip.mp4")
            put("frames", 2)
        })
        assertTrue(out.text.contains("320"), out.text)
        assertTrue(out.text.contains("180"), out.text)
        assertTrue(out.text.contains("h264", ignoreCase = true) || out.text.contains("视频"), out.text)
        assertNotNull(out.imagesBase64)
        assertTrue(out.imagesBase64!!.isNotEmpty())
    }

    @Test
    fun archiveToolsHandle7zWhenAvailable() {
        val seven = MediaBinaries.find("7z") ?: return
        val src = File(root, "src7").apply { mkdirs() }
        File(src, "hello.txt").writeText("sevenzip")
        val arc = File(root, "demo.7z")
        val created = MediaBinaries.run(listOf(seven.absolutePath, "a", "-bd", arc.absolutePath, File(src, "hello.txt").absolutePath), timeoutSec = 30)
        if (created.exitCode != 0 || !arc.exists()) return
        val list = output("archive_list", buildJsonObject { put("path", "demo.7z") })
        assertTrue(list.text.contains("hello.txt"), list.text)
        val out = output("archive_extract", buildJsonObject { put("path", "demo.7z"); put("dest", "out7") })
        assertTrue(out.text.contains("已解压 1 个文件"), out.text)
        assertEquals("sevenzip", File(root, "out7/hello.txt").readText())
    }
    @Test
    fun archiveToolsHandleTarAndTarGz() {
        val src = File(root, "tarsrc/sub").apply { mkdirs() }
        File(src, "one.txt").writeText("tar-one")
        val tar = File(root, "demo.tar")
        val tarCreate = runCatching {
            ProcessBuilder("tar", "-cf", tar.absolutePath, "-C", File(root, "tarsrc").absolutePath, "sub")
                .redirectErrorStream(true).start().also { it.inputStream.readBytes() }.waitFor()
        }.getOrNull() ?: return
        if (tarCreate != 0 || !tar.exists()) return

        val list = output("archive_list", buildJsonObject { put("path", "demo.tar") })
        assertTrue(list.text.contains("sub/one.txt"), list.text)
        val extract = output("archive_extract", buildJsonObject { put("path", "demo.tar"); put("dest", "tarout") })
        assertTrue(extract.text.contains("已解压 1 个文件"), extract.text)
        assertEquals("tar-one", File(root, "tarout/sub/one.txt").readText())

        val tgz = File(root, "demo.tar.gz")
        val tgzCreate = runCatching {
            ProcessBuilder("tar", "-czf", tgz.absolutePath, "-C", File(root, "tarsrc").absolutePath, "sub")
                .redirectErrorStream(true).start().also { it.inputStream.readBytes() }.waitFor()
        }.getOrNull() ?: return
        if (tgzCreate != 0 || !tgz.exists()) return
        val listTgz = output("archive_list", buildJsonObject { put("path", "demo.tar.gz") })
        assertTrue(listTgz.text.contains("sub/one.txt"), listTgz.text)
        // 默认解压到同级同名目录
        val extractTgz = output("archive_extract", buildJsonObject { put("path", "demo.tar.gz") })
        assertTrue(extractTgz.text.contains("已解压 1 个文件"), extractTgz.text)
        assertEquals("tar-one", File(root, "demo/sub/one.txt").readText())
    }
}
