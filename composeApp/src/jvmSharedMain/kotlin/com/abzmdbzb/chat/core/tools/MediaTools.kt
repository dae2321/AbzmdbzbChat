package com.abzmdbzb.chat.core.tools

import com.abzmdbzb.chat.core.store.defaultWorkspaceDir
import com.abzmdbzb.chat.core.text.DocumentTextExtractor
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.apache.pdfbox.Loader
import org.apache.pdfbox.rendering.PDFRenderer
import org.apache.pdfbox.text.PDFTextStripper
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import kotlin.math.max
import kotlin.math.min

/** 内置多媒体识别工具：图片识别（视觉输入）、视频分析（元数据 + 关键帧）、文档读取（PDF/Office/文本 + 扫描页渲染）。 */
object MediaTools {
    fun build(workspaceDir: () -> String): List<ToolDef> = listOf(
        imageAnalyze(workspaceDir),
        videoAnalyze(workspaceDir),
        documentRead(workspaceDir),
    )

    private fun baseDir(workspaceDir: () -> String): File =
        File(workspaceDir().ifBlank { defaultWorkspaceDir() }).absoluteFile

    private fun arg(args: JsonObject, key: String): String? =
        (args[key] as? JsonPrimitive)?.takeIf { it.isString || it.content.isNotBlank() }?.content

    private fun argInt(args: JsonObject, key: String, default: Int): Int =
        (args[key] as? JsonPrimitive)?.content?.trim()?.toIntOrNull() ?: default

    private fun argBool(args: JsonObject, key: String, default: Boolean): Boolean {
        val raw = (args[key] as? JsonPrimitive)?.content?.trim()?.lowercase() ?: return default
        return when (raw) {
            "true", "1", "yes", "on" -> true
            "false", "0", "no", "off" -> false
            else -> default
        }
    }

    private fun argDouble(args: JsonObject, key: String): Double? =
        (args[key] as? JsonPrimitive)?.content?.trim()?.toDoubleOrNull()

    private fun humanSize(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0)
        else -> String.format(Locale.ROOT, "%.2f MB", bytes / 1024.0 / 1024.0)
    }

    private fun clip(text: String, maxChars: Int): String {
        if (text.length <= maxChars) return text
        return text.take(maxChars) + "\n…（内容过长，已截断 ${text.length - maxChars} 字符）"
    }

    // ---------------------------------------------------------------- 图片识别

    private fun imageAnalyze(workspaceDir: () -> String) = ToolDef(
        name = "image_analyze",
        description = "识别图片内容：支持 png/jpg/jpeg/gif/bmp/webp 等。返回图片格式、尺寸、透明通道、主色调等元数据，并把缩放后的图片作为视觉输入返回给模型，用于识别图中物体、文字、场景、界面、图表等内容。",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("path") {
                    put("type", "string")
                    put("description", "图片文件路径（相对工作目录或绝对路径）")
                }
                putJsonObject("include_image") {
                    put("type", "boolean")
                    put("description", "是否把图片作为视觉输入返回给模型，默认 true；只要元数据时可设为 false")
                }
            }
            put("required", buildJsonArray { add(JsonPrimitive("path")) })
        },
        richHandler = { args ->
            val base = baseDir(workspaceDir)
            val file = DesktopTools.resolve(arg(args, "path") ?: throw IllegalArgumentException("缺少参数 path"), base)
            if (!file.exists()) throw IllegalArgumentException("图片不存在：${file.absolutePath}")
            if (!file.isFile) throw IllegalArgumentException("不是文件：${file.absolutePath}")
            if (file.length() > 80 * 1024 * 1024L) throw IllegalArgumentException("图片过大（${humanSize(file.length())}），请先缩小后再分析")
            val includeImage = argBool(args, "include_image", true)
            val image = readImageForTool(file) ?: throw IllegalArgumentException("无法解码该图片，可能格式不受支持或文件已损坏")
            val ext = file.extension.uppercase().ifBlank { "IMAGE" }
            val alpha = image.colorModel?.hasAlpha() == true
            val frames = countImageFrames(file)
            val stats = sampleImageStats(image)
            val sb = StringBuilder()
            sb.append("图片文件：${file.name}\n")
            sb.append("格式：$ext\n")
            sb.append("尺寸：${image.width} × ${image.height} 像素（宽高比 ${"%.2f".format(Locale.ROOT, image.width.toDouble() / image.height.coerceAtLeast(1))}:1）\n")
            sb.append("文件大小：${humanSize(file.length())}\n")
            sb.append("透明通道：${if (alpha) "有" else "无"}\n")
            if (frames > 1) sb.append("总帧数：$frames（动图，以下为第 1 帧信息）\n")
            sb.append("平均颜色：${stats.avgHex}（亮度 ${"%.0f".format(Locale.ROOT, stats.brightness)}/255，${stats.tone}）\n")
            if (stats.transparentRatio > 0.02) sb.append("透明像素占比约：${(stats.transparentRatio * 100).toInt()}%\n")
            val images = ArrayList<String>()
            if (includeImage) {
                val b64 = encodePngBase64(image, maxDim = 1400, maxBytes = 1_800_000)
                if (b64 != null) {
                    images.add(b64)
                    sb.append("已附上缩放后的图片作为视觉输入：请直接根据图片内容回答用户（识别文字、物体、场景、界面、图表等）。")
                } else {
                    sb.append("图片编码失败，未能附带视觉预览；以上元数据仍可参考。")
                }
            } else {
                sb.append("按要求未附带视觉图片，仅返回元数据。")
            }
            ToolOutput(text = sb.toString().trimEnd(), imagesBase64 = images)
        },
    )

    private data class ImageStats(
        val avgHex: String,
        val brightness: Double,
        val tone: String,
        val transparentRatio: Double,
    )

    private fun sampleImageStats(image: BufferedImage): ImageStats {
        val w = image.width
        val h = image.height
        val stepX = max(1, w / 64)
        val stepY = max(1, h / 64)
        var count = 0
        var transparent = 0
        var rSum = 0.0
        var gSum = 0.0
        var bSum = 0.0
        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                val argb = image.getRGB(x, y)
                val a = (argb ushr 24) and 0xFF
                count++
                if (a < 128) {
                    transparent++
                } else {
                    rSum += (argb ushr 16) and 0xFF
                    gSum += (argb ushr 8) and 0xFF
                    bSum += argb and 0xFF
                }
                x += stepX
            }
            y += stepY
        }
        val opaque = (count - transparent).coerceAtLeast(1)
        val r = (rSum / opaque).toInt().coerceIn(0, 255)
        val g = (gSum / opaque).toInt().coerceIn(0, 255)
        val b = (bSum / opaque).toInt().coerceIn(0, 255)
        val brightness = 0.299 * r + 0.587 * g + 0.114 * b
        val tone = when {
            brightness < 55 -> "很暗"
            brightness < 110 -> "偏暗"
            brightness < 175 -> "中等亮度"
            brightness < 225 -> "偏亮"
            else -> "很亮"
        }
        return ImageStats(
            avgHex = "#%02X%02X%02X".format(r, g, b),
            brightness = brightness,
            tone = tone,
            transparentRatio = transparent.toDouble() / count.coerceAtLeast(1),
        )
    }

    private fun countImageFrames(file: File): Int = runCatching {
        ImageIO.createImageInputStream(file)?.use { iis ->
            val readers = ImageIO.getImageReaders(iis)
            if (!readers.hasNext()) return@use 1
            val reader = readers.next()
            reader.input = iis
            val n = reader.getNumImages(true)
            reader.dispose()
            n
        } ?: 1
    }.getOrDefault(1)

    private fun readImageForTool(file: File): BufferedImage? {
        // 优先交给 ImageIO（常见格式快且保真）
        val direct = runCatching { ImageIO.read(file) }.getOrNull()
        if (direct != null) return direct
        // WebP/HEIC 等 ImageIO 不支持的格式，尝试用 ffmpeg 解码为 PNG
        val ffmpeg = MediaBinaries.find("ffmpeg") ?: return null
        val res = MediaBinaries.run(
            listOf(ffmpeg.absolutePath, "-hide_banner", "-loglevel", "error", "-i", file.absolutePath, "-frames:v", "1", "-f", "image2pipe", "-vcodec", "png", "-"),
            timeoutSec = 20, maxStdout = 24_000_000,
        )
        if (res.exitCode != 0 || res.stdout.isEmpty()) return null
        return runCatching { ImageIO.read(ByteArrayInputStream(res.stdout)) }.getOrNull()
    }

    private fun encodePngBase64(source: BufferedImage, maxDim: Int, maxBytes: Int): String? {
        var dim = maxDim.coerceAtLeast(256)
        repeat(6) {
            val img = scaleImage(source, dim)
            val out = ByteArrayOutputStream()
            if (!ImageIO.write(img, "png", out)) return null
            val bytes = out.toByteArray()
            if (bytes.size <= maxBytes) return Base64.getEncoder().encodeToString(bytes)
            dim = (dim * 3 / 4).coerceAtLeast(320)
        }
        return null
    }

    private fun scaleImage(source: BufferedImage, maxDim: Int): BufferedImage {
        val longest = max(source.width, source.height)
        if (longest <= maxDim) return source
        val ratio = maxDim.toDouble() / longest
        val w = (source.width * ratio).toInt().coerceAtLeast(1)
        val h = (source.height * ratio).toInt().coerceAtLeast(1)
        val target = BufferedImage(w, h, if (source.colorModel.hasAlpha()) BufferedImage.TYPE_INT_ARGB else BufferedImage.TYPE_INT_RGB)
        val g = target.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
        g.drawImage(source, 0, 0, w, h, null)
        g.dispose()
        return target
    }

    // ---------------------------------------------------------------- 视频识别

    private fun videoAnalyze(workspaceDir: () -> String) = ToolDef(
        name = "video_analyze",
        description = "识别/理解视频内容：读取视频时长、分辨率、帧率、视频/音频编码与码率信息，并用 ffmpeg 抽取关键画面帧作为视觉输入返回给模型，用于识别视频中的场景、人物、物体、字幕、动作和画面变化。支持 mp4/mov/mkv/avi/webm/flv 等常见格式（依赖本机 ffmpeg/ffprobe）。",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("path") {
                    put("type", "string")
                    put("description", "视频文件路径（相对工作目录或绝对路径）")
                }
                putJsonObject("frames") {
                    put("type", "integer")
                    put("description", "抽取的关键帧数量，默认 4，范围 1-8")
                }
                putJsonObject("start_sec") {
                    put("type", "number")
                    put("description", "可选，从第几秒开始抽取（默认 0）")
                }
                putJsonObject("duration_sec") {
                    put("type", "number")
                    put("description", "可选，抽取的时间段长度（秒）；默认覆盖整段视频")
                }
                putJsonObject("include_frames") {
                    put("type", "boolean")
                    put("description", "是否抽取画面帧作为视觉输入，默认 true；设为 false 时只返回视频元数据")
                }
            }
            put("required", buildJsonArray { add(JsonPrimitive("path")) })
        },
        richHandler = { args ->
            val base = baseDir(workspaceDir)
            val file = DesktopTools.resolve(arg(args, "path") ?: throw IllegalArgumentException("缺少参数 path"), base)
            if (!file.exists()) throw IllegalArgumentException("视频不存在：${file.absolutePath}")
            if (!file.isFile) throw IllegalArgumentException("不是文件：${file.absolutePath}")
            val includeFrames = argBool(args, "include_frames", true)
            val frameCount = argInt(args, "frames", 4).coerceIn(1, 8)
            val ffprobe = MediaBinaries.find("ffprobe")
            val ffmpeg = MediaBinaries.find("ffmpeg")
            if (ffprobe == null && ffmpeg == null) {
                throw IllegalStateException("未找到 ffprobe/ffmpeg，无法读取视频信息。请安装 ffmpeg 并加入 PATH（或设置 FFMPEG_PATH/FFPROBE_PATH 环境变量）")
            }
            val sb = StringBuilder()
            sb.append("视频文件：${file.name}\n文件大小：${humanSize(file.length())}\n")
            var totalDuration = 0.0
            if (ffprobe != null) {
                val probe = MediaBinaries.run(
                    listOf(ffprobe.absolutePath, "-v", "error", "-print_format", "json", "-show_format", "-show_streams", file.absolutePath),
                    timeoutSec = 25, maxStdout = 2_000_000,
                )
                if (probe.exitCode == 0 && probe.stdout.isNotEmpty()) {
                    val root = runCatching { Json.parseToJsonElement(probe.stdout.decodeToString()).jsonObject }.getOrNull()
                    val format = root?.get("format") as? JsonObject
                    val streams = (root?.get("streams") as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
                    val duration = format?.get("duration")?.jsonPrimitive?.contentOrNull?.toDoubleOrNull() ?: 0.0
                    totalDuration = duration
                    if (duration > 0) {
                        val mins = (duration / 60).toInt()
                        val secs = duration - mins * 60
                        sb.append("时长：${String.format(Locale.ROOT, "%.2f", duration)} 秒（${mins}分${String.format(Locale.ROOT, "%.1f", secs)}秒）\n")
                    }
                    format?.get("format_name")?.jsonPrimitive?.contentOrNull?.let { sb.append("封装格式：$it\n") }
                    format?.get("bit_rate")?.jsonPrimitive?.contentOrNull?.toLongOrNull()?.let {
                        sb.append("总码率：${String.format(Locale.ROOT, "%.0f", it / 1000.0)} kbps\n")
                    }
                    val video = streams.firstOrNull { s ->
                        s["codec_type"]?.jsonPrimitive?.contentOrNull == "video" &&
                            (s["disposition"] as? JsonObject)?.get("attached_pic")?.jsonPrimitive?.contentOrNull != "1"
                    } ?: streams.firstOrNull { it["codec_type"]?.jsonPrimitive?.contentOrNull == "video" }
                    if (video != null) {
                        val w = video["width"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val h = video["height"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val fpsRaw = video["avg_frame_rate"]?.jsonPrimitive?.contentOrNull
                            ?.takeIf { it.isNotBlank() && it != "0/0" }
                            ?: video["r_frame_rate"]?.jsonPrimitive?.contentOrNull
                        val fps = parseFraction(fpsRaw)
                        sb.append("画面：${w}×${h}")
                        if (fps != null) sb.append("，${String.format(Locale.ROOT, "%.2f", fps)} fps")
                        video["codec_name"]?.jsonPrimitive?.contentOrNull?.let { sb.append("，编码 $it") }
                        video["pix_fmt"]?.jsonPrimitive?.contentOrNull?.let { sb.append("（$it）") }
                        sb.append("\n")
                    }
                    val audio = streams.firstOrNull { it["codec_type"]?.jsonPrimitive?.contentOrNull == "audio" }
                    if (audio != null) {
                        sb.append("音轨：")
                        audio["codec_name"]?.jsonPrimitive?.contentOrNull?.let { sb.append("编码 $it，") }
                        audio["channels"]?.jsonPrimitive?.contentOrNull?.let { sb.append("${it} 声道，") }
                        audio["sample_rate"]?.jsonPrimitive?.contentOrNull?.let { sb.append("${it} Hz") }
                        sb.append("\n")
                    } else {
                        sb.append("音轨：无\n")
                    }
                } else {
                    sb.append("ffprobe 读取失败：${probe.stderr.take(300)}\n")
                }
            }
            val images = ArrayList<String>()
            if (!includeFrames) {
                sb.append("按要求未抽取画面帧，仅返回元数据。")
            } else if (ffmpeg == null) {
                sb.append("未找到 ffmpeg，无法抽取画面帧；以上元数据仍可参考。")
            } else {
                val start = (argDouble(args, "start_sec") ?: 0.0).coerceAtLeast(0.0)
                val requestedDuration = argDouble(args, "duration_sec")?.takeIf { it > 0.0 }
                val availableEnd = if (totalDuration > 0.0) totalDuration else start + (requestedDuration ?: 0.0)
                val spanEnd = if (totalDuration > 0.0) {
                    min(totalDuration, start + (requestedDuration ?: (totalDuration - start).coerceAtLeast(0.1)))
                } else {
                    start + (requestedDuration ?: 10.0)
                }
                val actualStart = if (totalDuration > 0.0) start.coerceAtMost(max(0.0, totalDuration - 0.1)) else start
                val actualEnd = max(actualStart + 0.05, spanEnd)
                val timestamps = (0 until frameCount).map { i ->
                    val frac = (i + 0.5) / frameCount
                    (actualStart + (actualEnd - actualStart) * frac).coerceAtLeast(0.0)
                }
                val times = ArrayList<Double>()
                val errors = ArrayList<String>()
                for (ts in timestamps) {
                    val res = MediaBinaries.run(
                        listOf(
                            ffmpeg.absolutePath, "-hide_banner", "-loglevel", "error",
                            "-ss", String.format(Locale.ROOT, "%.3f", ts), "-i", file.absolutePath,
                            "-frames:v", "1", "-vf", "scale=960:960:force_original_aspect_ratio=decrease",
                            "-f", "image2pipe", "-vcodec", "png", "-",
                        ),
                        timeoutSec = 25, maxStdout = 12_000_000,
                    )
                    if (res.exitCode == 0 && res.stdout.isNotEmpty()) {
                        val b64 = Base64.getEncoder().encodeToString(res.stdout)
                        if (b64.length <= 3_500_000) {
                            images.add(b64)
                            times.add(ts)
                        } else {
                            // 个别高细节画面 PNG 过大时再压缩一次
                            val img = runCatching { ImageIO.read(ByteArrayInputStream(res.stdout)) }.getOrNull()
                            val small = img?.let { encodePngBase64(it, 768, 1_500_000) }
                            if (small != null) {
                                images.add(small)
                                times.add(ts)
                            }
                        }
                    } else if (errors.size < 2) {
                        errors.add(res.stderr.take(200).ifBlank { "退出码 ${res.exitCode}" })
                    }
                }
                if (images.isEmpty()) {
                    sb.append("未能抽取到画面帧")
                    if (errors.isNotEmpty()) sb.append("（${errors.joinToString("；")}）")
                    sb.append("，以上元数据仍可参考。")
                } else {
                    sb.append("已抽取 ${images.size} 帧画面（")
                    sb.append(times.joinToString("、") { "${String.format(Locale.ROOT, "%.2f", it)}s" })
                    sb.append("），按时间顺序作为视觉输入附在结果中：请结合这些画面识别视频内容（场景、人物、物体、字幕、动作变化等）。")
                    if (availableEnd <= actualStart) sb.append("\n（视频总时长未知，按给定时间段抽帧）")
                }
            }
            ToolOutput(text = sb.toString().trimEnd(), imagesBase64 = images)
        },
    )

    private fun parseFraction(raw: String?): Double? {
        if (raw.isNullOrBlank()) return null
        val parts = raw.split('/')
        return if (parts.size == 2) {
            val a = parts[0].toDoubleOrNull() ?: return null
            val b = parts[1].toDoubleOrNull() ?: return null
            if (b == 0.0) null else a / b
        } else raw.toDoubleOrNull()
    }

    // ---------------------------------------------------------------- 文档识别

    private fun documentRead(workspaceDir: () -> String) = ToolDef(
        name = "document_read",
        description = "识别并读取文档内容：支持 PDF、Word(.docx)、Excel(.xlsx)、PowerPoint(.pptx)、HTML、TXT/Markdown/CSV/JSON/代码等文本文件，返回提取的文本。支持用 pages 指定 PDF 页码（如 \"1-3\" 或 \"2,5\"）；扫描版 PDF 或 include_page_images=true 时会把页面渲染为图片作为视觉输入，便于识别扫描件、版式、图表。",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("path") {
                    put("type", "string")
                    put("description", "文档路径（相对工作目录或绝对路径）")
                }
                putJsonObject("max_chars") {
                    put("type", "integer")
                    put("description", "最多返回的文本字符数，默认 12000，最大 40000")
                }
                putJsonObject("pages") {
                    put("type", "string")
                    put("description", "仅 PDF：要读取/渲染的页码，如 \"1-3\" 或 \"2,5\"；留空表示全部文本页（渲染图片时默认前 3 页）")
                }
                putJsonObject("include_page_images") {
                    put("type", "boolean")
                    put("description", "仅 PDF：是否把页面渲染成图片作为视觉输入（默认 false；扫描版 PDF 会自动渲染）")
                }
            }
            put("required", buildJsonArray { add(JsonPrimitive("path")) })
        },
        richHandler = { args ->
            val base = baseDir(workspaceDir)
            val file = DesktopTools.resolve(arg(args, "path") ?: throw IllegalArgumentException("缺少参数 path"), base)
            if (!file.exists()) throw IllegalArgumentException("文档不存在：${file.absolutePath}")
            if (!file.isFile) throw IllegalArgumentException("不是文件：${file.absolutePath}")
            val maxChars = argInt(args, "max_chars", 12_000).coerceIn(500, 40_000)
            val includeImages = argBool(args, "include_page_images", false)
            val pagesSpec = arg(args, "pages")?.trim()?.takeIf { it.isNotEmpty() }
            val ext = file.extension.lowercase()
            val sb = StringBuilder()
            val images = ArrayList<String>()
            if (ext == "pdf") {
                if (file.length() > 120L * 1024 * 1024) throw IllegalArgumentException("PDF 过大（${humanSize(file.length())}），请先拆分或压缩")
                val bytes = file.readBytes()
                val totalPages = runCatching { Loader.loadPDF(bytes).use { it.numberOfPages } }.getOrDefault(0)
                if (totalPages <= 0) throw IllegalArgumentException("无法解析 PDF 或文件已损坏")
                val selectedPages = parsePageSpec(pagesSpec, totalPages)
                sb.append("文档：${file.name}\n格式：PDF，共 $totalPages 页")
                if (pagesSpec != null) sb.append("，指定页码：${selectedPages.joinToString(",")}")
                sb.append("，大小 ${humanSize(file.length())}\n")
                val text: String
                if (selectedPages.isNotEmpty() && pagesSpec != null) {
                    text = extractPdfSelectedPages(bytes, selectedPages, maxChars)
                } else {
                    val doc = DocumentTextExtractor.extract(file.name, bytes, maxChars)
                    text = doc?.text.orEmpty()
                }
                val scanned = text.isBlank()
                if (text.isNotBlank()) {
                    sb.append("\n").append(clip(text, maxChars))
                } else {
                    sb.append("\n（未提取到可选文本，可能是扫描版/图片型 PDF，以下尝试渲染页面图片供视觉识别）")
                }
                val needImages = scanned || includeImages
                if (needImages) {
                    val renderPages = if (pagesSpec != null) selectedPages else (1..min(totalPages, 3)).toList()
                    val rendered = renderPdfPages(bytes, renderPages, maxPages = 4)
                    images.addAll(rendered.first)
                    if (rendered.second.isNotEmpty()) {
                        sb.append("\n已渲染第 ${rendered.second.joinToString(",")} 页图片作为视觉输入，请直接识别页面中的文字、表格、图表或版面内容。")
                    } else if (scanned) {
                        sb.append("\n页面渲染也失败了，无法识别该 PDF 内容。")
                    }
                } else {
                    sb.append("\n（如需识别图表/版式，可传 include_page_images=true 追加页面图片）")
                }
            } else {
                if (file.length() > 60L * 1024 * 1024) throw IllegalArgumentException("文件过大（${humanSize(file.length())}），请先拆分后再读取")
                val isPlainTextExt = ext in setOf(
                    "txt", "md", "markdown", "json", "jsonc", "yaml", "yml", "xml", "css", "js", "jsx", "ts", "tsx",
                    "kt", "kts", "java", "py", "go", "rs", "c", "h", "cpp", "cs", "php", "rb", "swift", "dart", "sql",
                    "csv", "tsv", "log", "html", "htm", "srt", "vtt",
                )
                val bytes = if (isPlainTextExt && file.length() > 2_000_000) {
                    file.inputStream().use { it.readNBytes(1_200_000) }
                } else {
                    file.readBytes()
                }
                val doc = DocumentTextExtractor.extract(file.name, bytes, maxChars)
                if (doc == null) {
                    throw IllegalArgumentException("暂不支持识别 .${ext.ifBlank { "未知格式" }} 文件；支持 PDF、docx、xlsx、pptx、HTML 与常见文本/代码文件（旧版 .doc/.xls/.ppt 请先另存为新格式）")
                }
                sb.append("文档：${file.name}\n格式：${doc.kind}${if (doc.meta.isNotBlank()) "（${doc.meta}）" else ""}，大小 ${humanSize(file.length())}\n\n")
                if (doc.text.isBlank()) {
                    sb.append("（文档中没有提取到文本内容）")
                } else {
                    sb.append(clip(doc.text, maxChars))
                    if (doc.truncated) sb.append("\n…（内容较长，仅返回前 $maxChars 字符；可缩小范围或分段读取）")
                }
            }
            ToolOutput(text = sb.toString().trimEnd(), imagesBase64 = images)
        },
    )

    private fun parsePageSpec(spec: String?, total: Int): List<Int> {
        if (spec.isNullOrBlank()) return (1..min(total, 4)).toList()
        val out = ArrayList<Int>()
        for (token in spec.split(',', '，', ';', ' ').map { it.trim() }.filter { it.isNotEmpty() }) {
            if (token.contains('-')) {
                val parts = token.split('-', limit = 2).map { it.trim().toIntOrNull() }
                val a = parts.getOrNull(0)
                val b = parts.getOrNull(1)
                if (a != null && b != null && a <= b) {
                    for (p in a..min(b, total)) if (p in 1..total && out.size < 40) out.add(p)
                }
            } else {
                token.toIntOrNull()?.takeIf { it in 1..total }?.let { if (out.size < 40 && it !in out) out.add(it) }
            }
        }
        if (out.isEmpty()) return (1..min(total, 4)).toList()
        return out.distinct().take(40)
    }

    private fun extractPdfSelectedPages(bytes: ByteArray, pages: List<Int>, maxChars: Int): String = runCatching {
        Loader.loadPDF(bytes).use { doc ->
            val total = doc.numberOfPages
            val sb = StringBuilder()
            for (page in pages.filter { it in 1..total }) {
                val stripper = PDFTextStripper()
                stripper.startPage = page
                stripper.endPage = page
                val txt = stripper.getText(doc).trim()
                if (sb.isNotEmpty()) sb.append("\n\n")
                sb.append("--- 第 $page 页 ---\n").append(txt)
                if (sb.length > maxChars * 2) break
            }
            sb.toString().trim()
        }
    }.getOrDefault("")

    private fun renderPdfPages(bytes: ByteArray, pages: List<Int>, maxPages: Int): Pair<List<String>, List<Int>> {
        val images = ArrayList<String>()
        val renderedPages = ArrayList<Int>()
        runCatching {
            Loader.loadPDF(bytes).use { doc ->
                val renderer = PDFRenderer(doc)
                for (page in pages.take(maxPages)) {
                    if (page !in 1..doc.numberOfPages) continue
                    val img = runCatching { renderer.renderImageWithDPI(page - 1, 110f) }.getOrNull() ?: continue
                    val b64 = encodePngBase64(img, maxDim = 1300, maxBytes = 1_800_000) ?: continue
                    images.add(b64)
                    renderedPages.add(page)
                }
            }
        }
        return images to renderedPages
    }
}

/** ffmpeg/ffprobe 等本机媒体可执行文件的定位与进程执行封装。 */
internal object MediaBinaries {
    data class Result(val exitCode: Int, val stdout: ByteArray, val stderr: String)

    private val cache = java.util.concurrent.ConcurrentHashMap<String, java.util.Optional<File>>()

    fun find(name: String): File? {
        val key = name.lowercase()
        cache[key]?.let { return it.orElse(null) }
        val found = locate(key)
        cache[key] = java.util.Optional.ofNullable(found)
        return found
    }

    private fun locate(name: String): File? {
        val isWindows = System.getProperty("os.name").lowercase().contains("win")
        val exe = if (isWindows) "$name.exe" else name
        val envKey = name.uppercase() + "_PATH"
        System.getenv(envKey)?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
            val f = File(raw)
            if (f.isFile) return f
            File(f, exe).takeIf { it.isFile }?.let { return it }
        }
        val dirs = ArrayList<File?>()
        System.getenv("PATH")?.split(File.pathSeparatorChar)?.forEach { if (it.isNotBlank()) dirs.add(File(it)) }
        if (isWindows) {
            listOf(
                "E:\\app\\ffmpeg", "C:\\ffmpeg", "C:\\Program Files\\ffmpeg",
                "C:\\ProgramData\\chocolatey\\bin", System.getProperty("user.home") + "\\scoop\\shims",
            ).forEach { dirs.add(File(it)) }
            // 常见绿色版目录：E:\app\ffmpeg\ffmpeg-xxx\bin
            runCatching {
                listOf("E:\\app\\ffmpeg", "C:\\ffmpeg").map(::File).filter { it.isDirectory }.forEach { root ->
                    root.listFiles()?.filter { it.isDirectory }?.forEach { sub ->
                        dirs.add(File(sub, "bin"))
                        dirs.add(sub)
                    }
                }
            }
        } else {
            listOf("/usr/bin", "/usr/local/bin", "/opt/homebrew/bin", "/snap/bin", "/usr/local/ffmpeg/bin").forEach { dirs.add(File(it)) }
        }
        for (dir in dirs) {
            if (dir == null || !dir.isDirectory) continue
            val f = File(dir, exe)
            if (f.isFile) return f
        }
        // Windows 下兜底在 PATH 中查找带扩展名但大小写不同
        return null
    }

    fun run(command: List<String>, timeoutSec: Long = 30, maxStdout: Int = 4_000_000): Result {
        val proc = try {
            ProcessBuilder(command).start()
        } catch (e: Exception) {
            return Result(-1, ByteArray(0), "无法启动 ${command.firstOrNull()}: ${e.message}")
        }
        val outBuf = ByteArrayOutputStream()
        val errBuf = ByteArrayOutputStream()
        val tOut = Thread {
            runCatching {
                proc.inputStream.use { input ->
                    val buf = ByteArray(32 * 1024)
                    var total = 0
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        if (total < maxStdout) {
                            val take = min(n, maxStdout - total)
                            outBuf.write(buf, 0, take)
                            total += take
                        }
                    }
                }
            }
        }.apply { isDaemon = true; start() }
        val tErr = Thread {
            runCatching {
                proc.errorStream.use { input ->
                    val buf = ByteArray(4096)
                    var total = 0
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        if (total < 64_000) {
                            val take = min(n, 64_000 - total)
                            errBuf.write(buf, 0, take)
                            total += take
                        }
                    }
                }
            }
        }.apply { isDaemon = true; start() }
        val finished = runCatching { proc.waitFor(timeoutSec, TimeUnit.SECONDS) }.getOrDefault(false)
        if (!finished) {
            proc.destroyForcibly()
            runCatching { proc.waitFor(2, TimeUnit.SECONDS) }
        }
        tOut.join(1200)
        tErr.join(1200)
        val code = if (finished) runCatching { proc.exitValue() }.getOrDefault(-1) else -1
        val errText = errBuf.toByteArray().toString(Charsets.UTF_8).trim()
        return Result(code, outBuf.toByteArray(), if (finished) errText else "命令超时（${timeoutSec}s）${if (errText.isNotBlank()) "：$errText" else ""}")
    }
}
