package com.abzmdbzb.chat

import com.abzmdbzb.chat.core.model.AgentAccessMode
import com.abzmdbzb.chat.core.model.DirectProviderConfig
import com.abzmdbzb.chat.core.model.directModelKey
import com.abzmdbzb.chat.core.store.ConfigStore
import com.abzmdbzb.chat.model.Role
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 验证普通桌面对话里由聊天模型自主调用 generate_image / generate_video，而不是靠输入框正则或手动生成模式。 */
class AgentMediaGenerationTest {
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

    private fun sendBytes(ex: HttpExchange, bytes: ByteArray, contentType: String) {
        ex.responseHeaders.set("Content-Type", contentType)
        ex.sendResponseHeaders(200, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
    }

    private fun sseToolCall(id: String, name: String, args: String): String {
        val payload = JsonPrimitive(args)
        return """data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"$id","type":"function","function":{"name":"$name","arguments":$payload}}]},"finish_reason":"tool_calls"}]}""" +
            "\n\ndata: [DONE]\n\n"
    }

    private fun sseText(text: String): String =
        """data: {"choices":[{"delta":{"content":${JsonPrimitive(text)}},"finish_reason":null}]}""" +
            "\n\n" +
            """data: {"choices":[{"delta":{},"finish_reason":"stop"}]}""" +
            "\n\ndata: [DONE]\n\n"

    private suspend fun waitUntil(timeoutMs: Long = 25_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            delay(50)
        }
        assertTrue(condition(), "等待条件超时（${timeoutMs}ms）")
    }

    @Test
    fun modelCallsImageAndVideoGenerationToolsFromNormalChat(): Unit = runBlocking {
        val oldHome = System.getProperty("user.home")
        val tempHome = Files.createTempDirectory("abz-agent-media-home").toFile()
        val priorData = System.setProperty("abzmdbzb.dataDir", java.io.File(tempHome, ".abzmdbzb-chat").absolutePath)
        System.setProperty("user.home", tempHome.absolutePath)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

        val chatBodies = CopyOnWriteArrayList<String>()
        val imageBodies = CopyOnWriteArrayList<String>()
        val videoBodies = CopyOnWriteArrayList<String>()
        val chatCalls = AtomicInteger(0)
        val modeRef = java.util.concurrent.atomic.AtomicReference("image")

        val mock = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        mock.executor = Executors.newCachedThreadPool()
        val baseUrl = "http://127.0.0.1:${mock.address.port}"

        mock.createContext("/api/health") { ex ->
            send(ex, 200, """{"ok":true,"name":"MockGateway","version":"1.1.2","providers":1,"models":1}""")
        }
        mock.createContext("/api/models") { ex ->
            send(ex, 200, """{"models":[{"id":"mock-chat","provider":"Mock","tools":true}],"defaultModel":"mock-chat"}""")
        }
        mock.createContext("/api/media/models") { ex ->
            send(
                ex, 200,
                """
                {
                  "models": [
                    {"id":"agnes-image-2.5-flash","provider":"Agnes AI","kind":"image","sizes":["1K","2K","3K","4K"],
                     "aspectRatios":["1:1","16:9","9:16"],"defaultSize":"1K","defaultAspectRatio":"1:1"},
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
            imageBodies.add(ex.requestBody.readBytes().toString(Charsets.UTF_8))
            send(
                ex, 200,
                """{"success":true,"model":"agnes-image-2.5-flash","providerName":"Agnes AI","images":[{"id":"mockimg","fileUrl":"/api/media/files/mockimg.png","url":"","mime":"image/png"}],"elapsedMs":12}"""
            )
        }
        mock.createContext("/api/media/files/mockimg.png") { ex ->
            sendBytes(ex, pngBytes, "image/png")
        }
        mock.createContext("/api/media/files/mockvid.mp4") { ex ->
            sendBytes(ex, videoBytes, "video/mp4")
        }
        mock.createContext("/api/media/video/tasks") { ex ->
            val suffix = ex.requestURI.path.removePrefix("/api/media/video/tasks").trim('/')
            if (suffix.isEmpty() && ex.requestMethod == "POST") {
                videoBodies.add(ex.requestBody.readBytes().toString(Charsets.UTF_8))
                send(
                    ex, 200,
                    """{"id":"video-mock-1","status":"queued","progress":0,"url":"","fileUrl":"","model":"agnes-video-2.5-flash","providerName":"Agnes AI","elapsedSec":0,"createdAt":1}"""
                )
                return@createContext
            }
            when (ex.requestMethod) {
                "GET" -> send(
                    ex, 200,
                    """{"id":"video-mock-1","status":"completed","progress":100,"url":"","fileUrl":"/api/media/files/mockvid.mp4","model":"agnes-video-2.5-flash","providerName":"Agnes AI","elapsedSec":4.0,"createdAt":1}"""
                )
                "DELETE" -> send(
                    ex, 200,
                    """{"id":"video-mock-1","status":"canceled","progress":0,"url":"","fileUrl":"","error":"已取消生成","model":"agnes-video-2.5-flash","providerName":"Agnes AI","elapsedSec":0,"createdAt":1}"""
                )
                else -> send(ex, 405, """{"error":"method not allowed"}""")
            }
        }
        mock.createContext("/v1/chat/completions") { ex ->
            val body = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            chatBodies.add(body)
            val call = chatCalls.incrementAndGet()
            val reply = if (call == 1) {
                if (modeRef.get() == "video") {
                    sseToolCall(
                        "call_video", "generate_video",
                        """{"prompt":"海浪拍打礁石，镜头缓慢推进，电影感光线","model":"agnes-video-2.5-flash","aspect_ratio":"9:16","size":"1080P","seconds":6}"""
                    )
                } else {
                    sseToolCall(
                        "call_image", "generate_image",
                        """{"prompt":"一只橘猫坐在雪地里，逆光电影感，毛发细节清晰","model":"agnes-image-2.5-flash","aspect_ratio":"16:9","size":"2K"}"""
                    )
                }
            } else {
                sseText(if (modeRef.get() == "video") "视频已生成，已显示在对话中。" else "图片已生成，已显示在对话中。")
            }
            send(ex, 200, reply, "text/event-stream")
        }
        mock.start()

        try {
            val cfg = localTestConfig()
            ConfigStore().save(
                cfg.copy(
                    defaultModel = directModelKey("test", "fixed"),
                    directProviders = listOf(
                        DirectProviderConfig(
                            id = "test", baseUrl = "$baseUrl/v1", apiKey = "local", models = listOf("fixed"),
                        )
                    ),
                    settings = cfg.settings.copy(agentAccessMode = AgentAccessMode.ASK),
                )
            )
            val controller = AppController(scope)
            controller.saveGatewayConnection(baseUrl, "tok")
            waitUntil { controller.gatewayState == GatewayConnectionState.ONLINE && controller.mediaModels.isNotEmpty() }

            val toolNames = controller.pluginManager.toolRegistry!!.list().map { it.name }
            assertTrue("list_media_models" in toolNames)
            assertTrue("generate_image" in toolNames)
            assertTrue("generate_video" in toolNames)

            // 普通对话：由模型决定调用 generate_image（不再靠正则拦截“生成一张图片”）
            controller.sendMessage("帮我生成一张雪地里的橘猫图片，要 16:9、2K 画质")
            waitUntil {
                controller.generatingConversationId == null &&
                    controller.activeConversation().messages.any { it.role == Role.ASSISTANT && it.content.contains("图片已生成") }
            }
            val imgConv = controller.activeConversation()
            assertEquals("帮我生成一张雪地里的橘猫图片，要 16:9、2K 画质", imgConv.messages.first { it.role == Role.USER }.content)
            val imgTool = imgConv.messages.first { it.role == Role.TOOL }
            assertEquals("generate_image", imgTool.toolName)
            assertTrue(imgTool.toolOk, imgTool.content)
            val imgMedia = imgTool.media.single()
            assertEquals("image", imgMedia.kind)
            assertEquals("16:9", imgMedia.aspectRatio)
            assertEquals("agnes-image-2.5-flash", imgMedia.model)
            assertEquals("Agnes AI", imgMedia.provider)
            assertTrue(pngBytes.contentEquals(Base64.getDecoder().decode(imgMedia.base64)))
            assertTrue(imgTool.content.contains("图片已生成并显示在对话中"), imgTool.content)
            assertTrue(chatBodies.first().contains("\"generate_image\""), chatBodies.first().take(500))
            assertTrue(chatBodies.first().contains("\"generate_video\""))
            assertTrue(imgConv.messages.last().role == Role.ASSISTANT && imgConv.messages.last().content.contains("图片已生成"))
            val imgBody = imageBodies.single()
            assertTrue(imgBody.contains("\"model\":\"agnes-image-2.5-flash\""), imgBody)
            assertTrue(imgBody.contains("\"aspectRatio\":\"16:9\""), imgBody)
            assertTrue(imgBody.contains("\"size\":\"2K\""), imgBody)
            assertTrue(imgBody.contains("一只橘猫坐在雪地里"), imgBody)

            // 视频：同样由模型自主调用 generate_video，工具消息中展示并保存视频
            modeRef.set("video")
            chatCalls.set(0)
            controller.newConversation()
            controller.sendMessage("帮我生成一段海浪拍打礁石、镜头缓慢推进的 6 秒竖屏视频")
            waitUntil(timeoutMs = 30_000) {
                controller.generatingConversationId == null &&
                    controller.activeConversation().messages.any { it.role == Role.ASSISTANT && it.content.contains("视频已生成") }
            }
            val vidConv = controller.activeConversation()
            val vidTool = vidConv.messages.first { it.role == Role.TOOL }
            assertEquals("generate_video", vidTool.toolName)
            assertTrue(vidTool.toolOk, vidTool.content)
            val vidMedia = vidTool.media.single()
            assertEquals("video", vidMedia.kind)
            assertEquals("/api/media/files/mockvid.mp4", vidMedia.fileUrl)
            assertEquals(6, vidMedia.durationSec)
            assertEquals("9:16", vidMedia.aspectRatio)
            assertEquals("agnes-video-2.5-flash", vidMedia.model)
            val vidBody = videoBodies.single()
            assertTrue(vidBody.contains("\"model\":\"agnes-video-2.5-flash\""), vidBody)
            assertTrue(vidBody.contains("\"seconds\":\"6\""), vidBody)
            assertTrue(vidBody.contains("\"size\":\"1080P\""), vidBody)
            assertTrue(vidBody.contains("\"aspectRatio\":\"9:16\""), vidBody)
            assertNotNull(vidTool.toolReceipt)
        } finally {
            scope.cancel()
            mock.stop(0)
            if (priorData == null) System.clearProperty("abzmdbzb.dataDir") else System.setProperty("abzmdbzb.dataDir", priorData)
            System.setProperty("user.home", oldHome)
            tempHome.deleteRecursively()
        }
    }
}