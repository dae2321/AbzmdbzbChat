package com.abzmdbzb.chat.server

import com.abzmdbzb.chat.core.model.GatewayConfig
import com.abzmdbzb.chat.core.model.KeyConfig
import com.abzmdbzb.chat.core.model.ProviderConfig
import com.abzmdbzb.chat.core.model.ProtocolType
import com.abzmdbzb.chat.core.net.createHttpTransport
import com.abzmdbzb.chat.core.remote.RemoteGatewayClient
import com.abzmdbzb.chat.core.remote.RemoteImageRequest
import com.abzmdbzb.chat.core.remote.RemoteVideoRequest
import com.abzmdbzb.chat.core.store.ConfigStore
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.URL
import java.net.URLDecoder
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class MediaGenerationApiTest {
    private val pngBytes = Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAFgwJ/lZc9WQAAAABJRU5ErkJggg=="
    )
    private val pngB64 = Base64.getEncoder().encodeToString(pngBytes)
    private val videoBytes = byteArrayOf(
        0x00, 0x00, 0x00, 0x18, 0x66, 0x74, 0x79, 0x70,
        0x6D, 0x70, 0x34, 0x32, 0x00, 0x00, 0x00, 0x00,
        0x6D, 0x70, 0x34, 0x32, 0x69, 0x73, 0x6F, 0x6D,
    )

    private fun queryParam(raw: String?, key: String): String? {
        if (raw.isNullOrBlank()) return null
        return raw.split("&").firstOrNull { it.substringBefore('=') == key }
            ?.substringAfter('=', "")
            ?.let { URLDecoder.decode(it, "UTF-8") }
    }

    private fun jsonExchange(ex: HttpExchange, code: Int, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        ex.responseHeaders.set("Content-Type", "application/json; charset=utf-8")
        ex.sendResponseHeaders(code, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
    }

    private fun rawRequest(method: String, url: String, token: String, body: String? = null): Pair<Int, String> {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = 10_000
        conn.readTimeout = 60_000
        conn.setRequestProperty("Accept", "application/json")
        if (token.isNotBlank()) conn.setRequestProperty("Authorization", "Bearer $token")
        if (body != null) {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
        conn.disconnect()
        return code to text
    }

    @Test
    fun mediaModelsImagesVideosAndOpenAiCompatibilityWorkEndToEnd() = runBlocking {
        val dir = Files.createTempDirectory("abz-media-gateway-test").toFile()
        val legacyDir = Files.createTempDirectory("abz-media-legacy-test").toFile()
        val oldLegacyDir = System.getProperty("abzmdbzb.legacy.dir")
        System.setProperty("abzmdbzb.legacy.dir", legacyDir.absolutePath)

        val imageBodies = CopyOnWriteArrayList<String>()
        val videoBodies = CopyOnWriteArrayList<String>()
        val agnesQueries = CopyOnWriteArrayList<String>()
        val videoCreateCount = AtomicInteger(0)
        val videoAttempts = AtomicInteger(0)
        val pollCounts = ConcurrentHashMap<String, AtomicInteger>()
        val imageAuthHeaders = CopyOnWriteArrayList<String>()

        val mock = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        mock.executor = Executors.newCachedThreadPool()
        val mockPort = mock.address.port
        val mockBase = "http://127.0.0.1:$mockPort"

        mock.createContext("/v1/images/generations") { ex ->
            val body = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            imageBodies.add(body)
            imageAuthHeaders.add(ex.requestHeaders.getFirst("Authorization").orEmpty())
            if (body.contains("\"url_image\"")) {
                jsonExchange(ex, 200, """{"created":1,"data":[{"url":"$mockBase/files/img.png"}]}""")
            } else {
                jsonExchange(ex, 200, """{"created":1,"data":[{"b64_json":"$pngB64"}]}""")
            }
        }
        mock.createContext("/v1/videos") { ex ->
            val body = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            videoBodies.add(body)
            val attempt = videoAttempts.incrementAndGet()
            if (body.contains("queue_full_all") || attempt == 1) {
                jsonExchange(ex, 503, """{"code":"video_queue_full","message":"video queue is full, please retry later","data":null}""")
            } else {
                val n = videoCreateCount.incrementAndGet()
                jsonExchange(ex, 200, """{"video_id":"up-video-$n","status":"queued","progress":0}""")
            }
        }
        mock.createContext("/agnesapi") { ex ->
            val raw = ex.requestURI.rawQuery.orEmpty()
            agnesQueries.add(raw)
            val videoId = queryParam(raw, "video_id").orEmpty()
            val count = pollCounts.computeIfAbsent(videoId) { AtomicInteger(0) }.incrementAndGet()
            if (videoId == "up-video-1" && count == 1) {
                jsonExchange(ex, 200, """{"video_id":"$videoId","status":"in_progress","progress":42}""")
            } else {
                jsonExchange(
                    ex, 200,
                    """{"video_id":"$videoId","status":"completed","progress":100,"url":"$mockBase/files/video.mp4","metadata":{"url":"$mockBase/files/video.mp4"}}"""
                )
            }
        }
        mock.createContext("/files/img.png") { ex ->
            ex.responseHeaders.set("Content-Type", "image/png")
            ex.sendResponseHeaders(200, pngBytes.size.toLong())
            ex.responseBody.use { it.write(pngBytes) }
        }
        mock.createContext("/files/video.mp4") { ex ->
            ex.responseHeaders.set("Content-Type", "video/mp4")
            ex.sendResponseHeaders(200, videoBytes.size.toLong())
            ex.responseBody.use { it.write(videoBytes) }
        }
        mock.start()

        var server: ServerController? = null
        try {
            ConfigStore(dir.absolutePath).save(
                GatewayConfig(
                    providers = listOf(
                        ProviderConfig(
                            id = "agnes",
                            name = "Agnes AI",
                            protocol = ProtocolType.OPENAI,
                            baseUrl = "$mockBase/v1",
                            keys = listOf(
                                KeyConfig(id = "k1", label = "agnes-1", apiKey = "sk-agnes-1"),
                                KeyConfig(id = "k2", label = "agnes-2", apiKey = "sk-agnes-2"),
                            ),
                            models = emptyList(),
                            enabled = true,
                        )
                    ),
                    defaultModel = "",
                )
            )
            val port = ServerSocket(0).use { it.localPort }
            server = ServerController(
                dir.absolutePath,
                autoStart = false,
                videoSubmitTimeoutMs = 2_500L,
                videoRetryDelayMs = 150L,
            )
            server.updateServerSettings("127.0.0.1", port, "secret-token")
            assertTrue(server.serverRunning, "服务端应成功监听：${server.serverError}")
            val baseUrl = "http://127.0.0.1:$port"
            val token = "secret-token"
            val client = RemoteGatewayClient(createHttpTransport())

            // 未授权无法读取生成模型目录
            assertTrue(client.mediaModels(baseUrl, "").isFailure)

            // 模型目录：Agnes 图片 / 视频模型与参数规格
            val catalog = client.mediaModels(baseUrl, token).getOrElse { error("mediaModels 失败：${it.message}") }
            val images = catalog.models.filter { it.kind == "image" }
            val videos = catalog.models.filter { it.kind == "video" }
            assertEquals(
                listOf("agnes-image-2.5-flash", "agnes-image-2.1-flash", "agnes-image-2.0-flash"),
                images.map { it.id },
            )
            assertEquals(
                listOf("agnes-video-2.5-flash"),
                videos.map { it.id },
            )
            assertEquals("agnes-image-2.5-flash", catalog.defaultImageModel)
            assertEquals("agnes-video-2.5-flash", catalog.defaultVideoModel)
            val img25 = images.first { it.id == "agnes-image-2.5-flash" }
            assertEquals(listOf("1K", "2K", "3K", "4K"), img25.sizes)
            assertEquals(8, img25.aspectRatios.size)
            val img20 = images.first { it.id == "agnes-image-2.0-flash" }
            assertEquals(listOf("1K"), img20.sizes)
            assertEquals(listOf("1:1"), img20.aspectRatios)
            val vid25 = videos.first { it.id == "agnes-video-2.5-flash" }
            assertEquals(listOf("720P"), vid25.sizes)
            assertEquals(6, vid25.aspectRatios.size)
            assertEquals(4, vid25.minSeconds)
            assertEquals(12, vid25.maxSeconds)

            // 图片生成：上游返回 b64_json，经网关缓存后客户端下载得到原图
            val imgRes = client.generateImage(
                baseUrl, token,
                RemoteImageRequest(
                    model = "agnes-image-2.5-flash",
                    prompt = "一只橘猫",
                    aspectRatio = "16:9",
                    size = "2K",
                ),
            ).getOrElse { error("generateImage 失败：${it.message}") }
            assertTrue(imgRes.success, "图片生成应成功：${imgRes.error}")
            assertEquals("agnes-image-2.5-flash", imgRes.model)
            assertEquals(1, imgRes.images.size)
            assertEquals("image/png", imgRes.images.single().mime)
            assertTrue(imgRes.images.single().fileUrl.startsWith("/api/media/files/"))
            val downloadedPng = client.downloadMediaBytes(baseUrl, token, imgRes.images.single().fileUrl)
                .getOrElse { error("下载生成图片失败：${it.message}") }
            assertTrue(pngBytes.contentEquals(downloadedPng))
            val firstImageBody = imageBodies.first()
            assertTrue(firstImageBody.contains("\"model\":\"agnes-image-2.5-flash\""), firstImageBody)
            assertTrue(firstImageBody.contains("\"size\":\"2K\""), firstImageBody)
            assertTrue(firstImageBody.contains("\"aspect_ratio\":\"16:9\""), firstImageBody)
            assertTrue(firstImageBody.contains("\"return_base64\":true"), firstImageBody)
            assertTrue(imageAuthHeaders.any { it == "Bearer sk-agnes-1" || it == "Bearer sk-agnes-2" })

            // 图片生成：上游返回 URL 时网关下载缓存
            val urlImgRes = client.generateImage(
                baseUrl, token,
                RemoteImageRequest(model = "agnes-image-2.1-flash", prompt = "url_image 海报", aspectRatio = "1:1", size = "1K"),
            ).getOrElse { error("URL 图片生成失败：${it.message}") }
            assertTrue(urlImgRes.success)
            val urlPng = client.downloadMediaBytes(baseUrl, token, urlImgRes.images.single().fileUrl)
                .getOrElse { error("下载 URL 图片失败：${it.message}") }
            assertTrue(pngBytes.contentEquals(urlPng))

            // 视频生成：创建异步任务、轮询到完成并下载视频
            val created = client.createVideoTask(
                baseUrl, token,
                RemoteVideoRequest(
                    model = "agnes-video-2.5-flash",
                    prompt = "海浪拍打礁石",
                    mode = "text",
                    seconds = "6",
                    size = "720P",
                    aspectRatio = "9:16",
                ),
            ).getOrElse { error("createVideoTask 失败：${it.message}") }
            assertTrue(created.id.startsWith("video-"), "任务 ID：${created.id}")
            assertTrue(created.status == "queued" || created.status == "in_progress")
            var task = created
            val deadline = System.currentTimeMillis() + 20_000
            while (task.status != "completed" && task.status != "failed" && System.currentTimeMillis() < deadline) {
                delay(400)
                task = client.videoTask(baseUrl, token, created.id).getOrElse { error("查询视频任务失败：${it.message}") }
            }
            assertEquals("completed", task.status, "视频任务未完成：${task.error}")
            assertEquals(100, task.progress)
            assertTrue(task.fileUrl.startsWith("/api/media/files/"))
            val downloadedVideo = client.downloadMediaBytes(baseUrl, token, task.fileUrl)
                .getOrElse { error("下载视频失败：${it.message}") }
            assertTrue(videoBytes.contentEquals(downloadedVideo))
            val firstVideoBody = videoBodies.first()
            assertTrue(firstVideoBody.contains("\"model\":\"agnes-video-2.5-flash\""), firstVideoBody)
            assertTrue(firstVideoBody.contains("\"seconds\":\"6\""), firstVideoBody)
            assertTrue(firstVideoBody.contains("\"size\":\"720P\""), firstVideoBody)
            assertTrue(firstVideoBody.contains("\"aspect_ratio\":\"9:16\""), firstVideoBody)
            assertTrue(agnesQueries.any { it.contains("video_id=up-video-1") && it.contains("model_name=agnes-video-2.5-flash") })

            // 队列满：本地任务立即返回排队中，后台自动轮换密钥重试；全部队列满且超过等待窗口后任务失败并给出队列繁忙原因
            val queuedFull = client.createVideoTask(
                baseUrl, token,
                RemoteVideoRequest(
                    model = "agnes-video-2.5-flash",
                    prompt = "queue_full_all",
                    mode = "text",
                    seconds = "4",
                    size = "720P",
                    aspectRatio = "16:9",
                ),
            ).getOrElse { error("队列满时应先返回本地排队任务而不是直接失败：${it.message}") }
            assertTrue(queuedFull.status == "queued" || queuedFull.status == "in_progress", "本地任务初始状态：${queuedFull.status}")
            var fullTask = queuedFull
            val fullDeadline = System.currentTimeMillis() + 15_000
            while (fullTask.status != "failed" && fullTask.status != "completed" && System.currentTimeMillis() < fullDeadline) {
                delay(200)
                fullTask = client.videoTask(baseUrl, token, queuedFull.id).getOrElse { error("查询队列满任务失败：${it.message}") }
            }
            assertEquals("failed", fullTask.status, "全部队列满超过等待窗口后应失败：${fullTask.error}")
            assertTrue(fullTask.error.orEmpty().contains("队列"), fullTask.error.orEmpty())

            // 视频任务取消
            val cancelCreated = client.createVideoTask(
                baseUrl, token,
                RemoteVideoRequest(model = "agnes-video-2.5", prompt = "取消测试", seconds = "4", size = "720P", aspectRatio = "16:9"),
            ).getOrThrow()
            val canceled = client.cancelVideoTask(baseUrl, token, cancelCreated.id).getOrElse { error("取消任务失败：${it.message}") }
            assertEquals("canceled", canceled.status)

            // OpenAI 兼容端点：模型列表、图片生成（像素尺寸换算 + b64_json）
            val (modelsCode, modelsBody) = rawRequest("GET", "$baseUrl/v1/images/models", token)
            assertEquals(200, modelsCode)
            assertTrue(modelsBody.contains("\"object\":\"list\""), modelsBody)
            assertTrue(modelsBody.contains("agnes-image-2.5-flash"))
            assertTrue(modelsBody.contains("\"media_type\":\"image\""))
            assertTrue(modelsBody.contains("\"media_type\":\"video\""))

            val (imgCode, imgBody) = rawRequest(
                "POST", "$baseUrl/v1/images/generations", token,
                """{"model":"agnes-image-2.5-flash","prompt":"OpenAI 兼容生图","size":"1792x1024","response_format":"b64_json"}""",
            )
            assertEquals(200, imgCode, imgBody)
            assertTrue(imgBody.contains("\"b64_json\":\"$pngB64\""), imgBody)
            val compatBody = imageBodies.last()
            assertTrue(compatBody.contains("\"size\":\"2K\""), compatBody)
            assertTrue(compatBody.contains("\"aspect_ratio\":\"16:9\""), compatBody)

            val (urlImgCode, urlImgBody) = rawRequest(
                "POST", "$baseUrl/v1/images/generations", token,
                """{"model":"agnes-image-2.5-flash","prompt":"OpenAI 兼容 URL","size":"1024x1024"}""",
            )
            assertEquals(200, urlImgCode, urlImgBody)
            val fileUrlPart = Regex("\"url\":\"([^\"]+)\"").find(urlImgBody)?.groupValues?.get(1)
            assertNotNull(fileUrlPart, "OpenAI 图片响应应包含 url：$urlImgBody")
            val localPath = fileUrlPart.removePrefix(baseUrl)
            assertTrue(localPath.startsWith("/api/media/files/"), localPath)
            assertTrue(pngBytes.contentEquals(client.downloadMediaBytes(baseUrl, token, localPath).getOrThrow()))

            // OpenAI 兼容端点：视频模型、同步生成与结果查询
            val (videoModelsCode, videoModelsBody) = rawRequest("GET", "$baseUrl/v1/video/models", token)
            assertEquals(200, videoModelsCode)
            assertTrue(videoModelsBody.contains("agnes-video-2.5-flash"))

            val (videoCode, videoBody) = rawRequest(
                "POST", "$baseUrl/v1/video/generations", token,
                """{"model":"agnes-video-2.5-flash","prompt":"OpenAI 兼容视频","seconds":"5","size":"720P","aspect_ratio":"16:9"}""",
            )
            assertEquals(200, videoCode, videoBody)
            assertTrue(videoBody.contains("\"object\":\"video.generation\""), videoBody)
            assertTrue(videoBody.contains("\"status\":\"completed\""), videoBody)
            val videoId = Regex("\"video_id\":\"([^\"]+)\"").find(videoBody)?.groupValues?.get(1)
            assertNotNull(videoId)
            val (resultCode, resultBody) = rawRequest("GET", "$baseUrl/v1/video/results/$videoId", token)
            assertEquals(200, resultCode, resultBody)
            assertTrue(resultBody.contains("\"status\":\"completed\""), resultBody)
            assertTrue(resultBody.contains("/api/media/files/"), resultBody)

            // 媒体文件支持 HEAD 与 Range
            val headConn = URL("$baseUrl${imgRes.images.single().fileUrl}").openConnection() as HttpURLConnection
            headConn.requestMethod = "HEAD"
            headConn.setRequestProperty("Authorization", "Bearer $token")
            assertEquals(200, headConn.responseCode)
            assertEquals("image/png", headConn.contentType)
            headConn.disconnect()

            val rangeReq = URL("$baseUrl${imgRes.images.single().fileUrl}").openConnection() as HttpURLConnection
            rangeReq.setRequestProperty("Authorization", "Bearer $token")
            rangeReq.setRequestProperty("Range", "bytes=0-7")
            assertEquals(206, rangeReq.responseCode)
            val partial = rangeReq.inputStream.use { it.readBytes() }
            assertTrue(partial.contentEquals(pngBytes.copyOfRange(0, 8)))
            rangeReq.disconnect()
        } finally {
            server?.shutdown()
            mock.stop(0)
            if (oldLegacyDir != null) System.setProperty("abzmdbzb.legacy.dir", oldLegacyDir)
            else System.clearProperty("abzmdbzb.legacy.dir")
            dir.deleteRecursively()
            legacyDir.deleteRecursively()
        }
    }
}