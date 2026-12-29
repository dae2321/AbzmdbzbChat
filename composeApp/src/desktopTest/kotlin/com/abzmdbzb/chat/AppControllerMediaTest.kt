package com.abzmdbzb.chat

import com.abzmdbzb.chat.model.Role
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AppControllerMediaTest {
    private val pngBytes = Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAFgwJ/lZc9WQAAAABJRU5ErkJggg=="
    )
    private val videoBytes = byteArrayOf(
        0x00, 0x00, 0x00, 0x18, 0x66, 0x74, 0x79, 0x70,
        0x6D, 0x70, 0x34, 0x32, 0x00, 0x00, 0x00, 0x00,
    )

    private fun send(ex: HttpExchange, code: Int, body: String, contentType: String = "application/json; charset=utf-8") {
        val bytes = body.toByteArray(Charsets.UTF_8)
        ex.responseHeaders.set("Content-Type", contentType)
        ex.sendResponseHeaders(code, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
    }

    private suspend fun waitUntil(timeoutMs: Long = 20_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            delay(50)
        }
        assertTrue(condition(), "等待条件超时（${timeoutMs}ms）")
    }

    @Test
    fun mediaGenerationFlowWithCatalogParametersResultsSavingAndRetry() = runBlocking {
        val oldHome = System.getProperty("user.home")
        val tempHome = Files.createTempDirectory("abz-media-controller-home").toFile()
        val priorData = System.setProperty("abzmdbzb.dataDir", java.io.File(tempHome, ".abzmdbzb-chat").absolutePath)
        System.setProperty("user.home", tempHome.absolutePath)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

        val imageBodies = CopyOnWriteArrayList<String>()
        val videoBodies = CopyOnWriteArrayList<String>()
        val taskPollCounts = ConcurrentHashMap<String, AtomicInteger>()
        val taskCounter = AtomicInteger(0)
        val retryFailedOnce = AtomicBoolean(false)

        val mock = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        mock.executor = Executors.newCachedThreadPool()
        val port = mock.address.port
        val baseUrl = "http://127.0.0.1:$port"

        mock.createContext("/api/health") { ex ->
            send(ex, 200, """{"ok":true,"name":"MockGateway","version":"1.1.2","providers":1,"models":1}""")
        }
        mock.createContext("/api/models") { ex ->
            send(ex, 200, """{"models":[{"id":"mock-chat","provider":"Mock"}],"defaultModel":"mock-chat"}""")
        }
        mock.createContext("/api/media/models") { ex ->
            send(
                ex, 200,
                """
                {
                  "models": [
                    {"id":"agnes-image-2.5-flash","provider":"Agnes AI","kind":"image","sizes":["1K","2K","3K","4K"],
                     "aspectRatios":["1:1","16:9"],"defaultSize":"1K","defaultAspectRatio":"1:1"},
                    {"id":"agnes-image-2.0-flash","provider":"Agnes AI","kind":"image","sizes":["1K"],
                     "aspectRatios":["1:1"],"defaultSize":"1K","defaultAspectRatio":"1:1"},
                    {"id":"agnes-video-2.5-flash","provider":"Agnes AI","kind":"video","sizes":["720P","1080P"],
                     "aspectRatios":["16:9","9:16"],"minSeconds":4,"maxSeconds":10,"defaultSize":"720P","defaultAspectRatio":"16:9"}
                  ],
                  "defaultImageModel":"agnes-image-2.5-flash",
                  "defaultVideoModel":"agnes-video-2.5-flash"
                }
                """.trimIndent()
            )
        }
        mock.createContext("/api/media/images") { ex ->
            val body = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            imageBodies.add(body)
            send(
                ex, 200,
                """{"success":true,"model":"agnes-image-2.5-flash","providerName":"Agnes AI","images":[{"id":"mockimg","fileUrl":"/api/media/files/mockimg.png","url":"","mime":"image/png"}],"elapsedMs":12}"""
            )
        }
        mock.createContext("/api/media/files/mockimg.png") { ex ->
            ex.responseHeaders.set("Content-Type", "image/png")
            ex.sendResponseHeaders(200, pngBytes.size.toLong())
            ex.responseBody.use { it.write(pngBytes) }
        }
        mock.createContext("/api/media/files/mockvid.mp4") { ex ->
            ex.responseHeaders.set("Content-Type", "video/mp4")
            ex.sendResponseHeaders(200, videoBytes.size.toLong())
            ex.responseBody.use { it.write(videoBytes) }
        }
        mock.createContext("/api/media/video/tasks") { ex ->
            val suffix = ex.requestURI.path.removePrefix("/api/media/video/tasks").trim('/')
            if (suffix.isEmpty() && ex.requestMethod == "POST") {
                val body = ex.requestBody.readBytes().toString(Charsets.UTF_8)
                videoBodies.add(body)
                if (body.contains("retry_video") && retryFailedOnce.compareAndSet(false, true)) {
                    send(ex, 502, """{"success":false,"error":"上游视频任务创建失败（HTTP 502）：mock failure","message":"上游视频任务创建失败（HTTP 502）：mock failure"}""")
                    return@createContext
                }
                val id = "video-mock-${taskCounter.incrementAndGet()}"
                send(
                    ex, 200,
                    """{"id":"$id","status":"queued","progress":0,"url":"","fileUrl":"","model":"agnes-video-2.5-flash","providerName":"Agnes AI","elapsedSec":0,"createdAt":1}"""
                )
                return@createContext
            }
            val id = suffix.substringBefore('/')
            when (ex.requestMethod) {
                "GET" -> {
                    val count = taskPollCounts.computeIfAbsent(id) { AtomicInteger(0) }.incrementAndGet()
                    if (count == 1) {
                        send(
                            ex, 200,
                            """{"id":"$id","status":"in_progress","progress":35,"url":"","fileUrl":"","model":"agnes-video-2.5-flash","providerName":"Agnes AI","elapsedSec":2.0,"createdAt":1}"""
                        )
                    } else {
                        send(
                            ex, 200,
                            """{"id":"$id","status":"completed","progress":100,"url":"","fileUrl":"/api/media/files/mockvid.mp4","model":"agnes-video-2.5-flash","providerName":"Agnes AI","elapsedSec":4.0,"createdAt":1}"""
                        )
                    }
                }
                "DELETE" -> {
                    send(
                        ex, 200,
                        """{"id":"$id","status":"canceled","progress":0,"url":"","fileUrl":"","error":"已取消生成","model":"agnes-video-2.5-flash","providerName":"Agnes AI","elapsedSec":0,"createdAt":1}"""
                    )
                }
                else -> send(ex, 405, """{"error":"method not allowed"}""")
            }
        }
        mock.start()

        try {
            com.abzmdbzb.chat.core.store.ConfigStore().save(localTestConfig())
            val controller = AppController(scope)
            controller.saveGatewayConnection(baseUrl, "tok")
            waitUntil { controller.gatewayState == GatewayConnectionState.ONLINE && controller.mediaModels.isNotEmpty() }
            assertEquals(2, controller.availableMediaModels("image").size)
            assertEquals(1, controller.availableMediaModels("video").size)
            assertEquals("agnes-image-2.5-flash", controller.effectiveMediaModel("image")?.id)
            assertEquals("agnes-video-2.5-flash", controller.effectiveMediaModel("video")?.id)

            // 设置中指定默认模型；恢复网关默认后清空指定值；已下线模型自动回退
            controller.chooseMediaModel("agnes-image-2.0-flash")
            assertEquals("agnes-image-2.0-flash", controller.config.settings.imageModel)
            assertEquals("agnes-image-2.0-flash", controller.effectiveMediaModel("image")?.id)
            controller.useGatewayDefaultMediaModel("image")
            assertEquals("", controller.config.settings.imageModel)
            assertEquals("agnes-image-2.5-flash", controller.effectiveMediaModel("image")?.id)
            controller.updateSettings(controller.config.settings.copy(videoModel = "removed-video"))
            assertEquals("agnes-video-2.5-flash", controller.effectiveMediaModel("video")?.id)
            controller.useGatewayDefaultMediaModel("video")
            assertEquals("", controller.config.settings.videoModel)
            assertEquals("agnes-video-2.5-flash", controller.effectiveMediaModel("video")?.id)
            assertEquals("chat", controller.composerMode)
            controller.selectComposerMode("image")
            assertEquals("image", controller.composerMode)
            controller.selectComposerMode("bogus")
            assertEquals("chat", controller.composerMode)

            // 模型参数约束：不支持的画幅/档位回退到模型默认值；切换到 2.0 后仅允许 1K + 1:1
            controller.setImageAspectRatio("21:9")
            controller.setImageSize("4K")
            assertEquals("1:1", controller.imageAspectRatio())
            assertEquals("4K", controller.imageSize())
            controller.setImageAspectRatio("16:9")
            controller.setImageSize("2K")
            assertEquals("16:9", controller.imageAspectRatio())
            assertEquals("2K", controller.imageSize())
            controller.chooseMediaModel("agnes-image-2.0-flash")
            assertEquals("agnes-image-2.0-flash", controller.effectiveMediaModel("image")?.id)
            assertEquals("1:1", controller.imageAspectRatio())
            assertEquals("1K", controller.imageSize())
            controller.chooseMediaModel("agnes-image-2.5-flash")
            controller.setImageAspectRatio("3:4") // 不支持的比例，应回退默认 1:1
            assertEquals("1:1", controller.imageAspectRatio())
            controller.setImageAspectRatio("16:9")
            controller.setImageSize("2K")
            assertEquals("16:9", controller.imageAspectRatio())
            assertEquals("2K", controller.imageSize())

            // 视频参数约束：时长夹在模型 4–10 秒之间
            controller.setVideoSeconds(15)
            assertEquals(10, controller.videoSeconds())
            controller.setVideoSeconds(1)
            assertEquals(4, controller.videoSeconds())
            controller.setVideoSeconds(6)
            controller.setVideoSize("1080P")
            controller.setVideoAspectRatio("9:16")
            assertEquals(6, controller.videoSeconds())
            assertEquals("1080P", controller.videoSize())
            assertEquals("9:16", controller.videoAspectRatio())

            // 图片生成：创建消息、下载并内嵌 base64、完成后持久化
            controller.selectComposerMode("image")
            controller.generateMedia("雪地里的橘猫", "image")
            waitUntil {
                val last = controller.activeConversation().messages.lastOrNull()
                last?.role == Role.ASSISTANT && last.mediaStatus == "completed" && controller.generatingConversationId == null
            }
            val imgConv = controller.activeConversation()
            assertEquals("雪地里的橘猫", imgConv.title)
            val imgUser = imgConv.messages.first { it.role == Role.USER }
            assertEquals("image", imgUser.mediaMode)
            val imgAssistant = imgConv.messages.last()
            assertEquals(Role.ASSISTANT, imgAssistant.role)
            assertEquals("completed", imgAssistant.mediaStatus)
            assertEquals(100, imgAssistant.mediaProgress)
            assertNull(imgAssistant.error)
            val imgMedia = imgAssistant.media.single()
            assertEquals("image", imgMedia.kind)
            assertEquals("16:9", imgMedia.aspectRatio)
            assertTrue(imgMedia.base64.isNotBlank())
            assertTrue(pngBytes.contentEquals(Base64.getDecoder().decode(imgMedia.base64)))
            assertEquals("agnes-image-2.5-flash", imgMedia.model)
            assertEquals("Agnes AI", imgMedia.provider)
            val imgBody = imageBodies.single()
            assertTrue(imgBody.contains("\"model\":\"agnes-image-2.5-flash\""), imgBody)
            assertTrue(imgBody.contains("\"aspectRatio\":\"16:9\""), imgBody)
            assertTrue(imgBody.contains("\"size\":\"2K\""), imgBody)
            assertTrue(imgBody.contains("\"prompt\":\"雪地里的橘猫\""), imgBody)

            // 保存图片到下载目录
            controller.saveGeneratedMedia(imgConv.id, imgAssistant.id, 0)
            waitUntil { controller.notice?.startsWith("已保存到") == true }
            val savedPath = controller.notice.orEmpty().removePrefix("已保存到 ").trim()
            val savedFile = File(savedPath)
            assertTrue(savedFile.exists(), "保存的文件不存在：$savedPath")
            assertTrue(pngBytes.contentEquals(savedFile.readBytes()))

            // 视频生成：排队 -> 轮询 -> 完成
            controller.selectComposerMode("video")
            controller.generateMedia("海浪拍打礁石", "video")
            waitUntil(timeoutMs = 25_000) {
                val last = controller.activeConversation().messages.lastOrNull()
                last?.role == Role.ASSISTANT && last.mediaStatus == "completed" && controller.generatingConversationId == null
            }
            val vidConv = controller.activeConversation()
            val vidAssistant = vidConv.messages.last()
            assertEquals("video", vidAssistant.mediaMode)
            assertEquals("completed", vidAssistant.mediaStatus)
            val vidMedia = vidAssistant.media.single()
            assertEquals("video", vidMedia.kind)
            assertEquals("/api/media/files/mockvid.mp4", vidMedia.fileUrl)
            assertEquals(6, vidMedia.durationSec)
            assertEquals("9:16", vidMedia.aspectRatio)
            assertEquals("agnes-video-2.5-flash", vidMedia.model)
            val vidBody = videoBodies.first()
            assertTrue(vidBody.contains("\"model\":\"agnes-video-2.5-flash\""), vidBody)
            assertTrue(vidBody.contains("\"seconds\":\"6\""), vidBody)
            assertTrue(vidBody.contains("\"size\":\"1080P\""), vidBody)
            assertTrue(vidBody.contains("\"aspectRatio\":\"9:16\""), vidBody)

            // 失败与重试：首次创建视频任务失败 -> 记录错误；retryLast 使用原媒体参数重试成功
            controller.newConversation()
            val retryConvId = controller.activeConversation().id
            controller.generateMedia("retry_video 测试", "video")
            waitUntil {
                val last = controller.activeConversation().messages.lastOrNull()
                last?.role == Role.ASSISTANT && last.mediaStatus == "failed" && controller.generatingConversationId == null
            }
            val failedMsg = controller.activeConversation().messages.last()
            assertNotNull(failedMsg.error)
            assertTrue(failedMsg.error!!.contains("mock failure"), failedMsg.error)
            assertEquals(0, failedMsg.media.size)
            assertNotNull(controller.notice)
            assertEquals(SendResult.ACCEPTED, controller.retryLast())
            waitUntil(timeoutMs = 25_000) {
                val conv = controller.store.conversations.firstOrNull { it.id == retryConvId }
                val last = conv?.messages?.lastOrNull()
                last?.role == Role.ASSISTANT && last.mediaStatus == "completed" && controller.generatingConversationId == null
            }
            val retriedConv = controller.store.conversations.first { it.id == retryConvId }
            val retriedLast = retriedConv.messages.last()
            assertNull(retriedLast.error)
            assertEquals(1, retriedLast.media.size)
            assertEquals("/api/media/files/mockvid.mp4", retriedLast.media.single().fileUrl)
            assertEquals(4, retriedConv.messages.count { it.role == Role.USER || it.role == Role.ASSISTANT })
            assertEquals(failedMsg, retriedConv.messages.first { it.id == failedMsg.id })
            assertTrue(controller.generatingConversationId == null)
        } finally {
            scope.cancel()
            mock.stop(0)
            if (priorData == null) System.clearProperty("abzmdbzb.dataDir") else System.setProperty("abzmdbzb.dataDir", priorData)
            System.setProperty("user.home", oldHome)
            tempHome.deleteRecursively()
        }
    }
}