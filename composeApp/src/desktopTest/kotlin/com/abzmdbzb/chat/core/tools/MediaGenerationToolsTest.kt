package com.abzmdbzb.chat.core.tools

import com.abzmdbzb.chat.core.remote.RemoteMediaModel
import com.abzmdbzb.chat.core.remote.RemoteMediaModelsResponse
import com.abzmdbzb.chat.model.ChatMedia
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MediaGenerationToolsTest {
    private val catalog = RemoteMediaModelsResponse(
        models = listOf(
            RemoteMediaModel(
                id = "img-1", provider = "Test", kind = "image",
                sizes = listOf("1K", "2K", "4K"), aspectRatios = listOf("1:1", "9:16"),
                defaultSize = "1K", defaultAspectRatio = "1:1",
            ),
            RemoteMediaModel(
                id = "img-2", provider = "Test", kind = "image",
                sizes = listOf("1K", "2K", "3K", "4K"), aspectRatios = listOf("1:1", "16:9", "9:16"),
                defaultSize = "2K", defaultAspectRatio = "16:9",
            ),
            RemoteMediaModel(
                id = "vid-1", provider = "Test", kind = "video",
                sizes = listOf("720P", "1080P"), aspectRatios = listOf("16:9", "9:16"),
                minSeconds = 4, maxSeconds = 10, defaultSize = "720P", defaultAspectRatio = "16:9",
            ),
        ),
        defaultImageModel = "img-2",
        defaultVideoModel = "vid-1",
    )

    private class FakeHost(private val catalog: RemoteMediaModelsResponse) : MediaGenerationHost {
        var imageRequest: MediaImageToolRequest? = null
        var videoRequest: MediaVideoToolRequest? = null
        val progressEvents = mutableListOf<Pair<Int, String>>()

        override suspend fun mediaCatalog(): RemoteMediaModelsResponse = catalog

        override fun defaultsFor(kind: String, catalog: RemoteMediaModelsResponse): MediaGenerationDefaults =
            if (kind == "image") MediaGenerationDefaults("img-2", "16:9", "2K", 0)
            else MediaGenerationDefaults("vid-1", "16:9", "720P", 6)

        override suspend fun generateImage(
            request: MediaImageToolRequest,
            onProgress: (progress: Int, status: String) -> Unit,
        ): List<ChatMedia> {
            imageRequest = request
            onProgress(100, "图片生成完成")
            return listOf(
                ChatMedia(
                    kind = "image", base64 = "AAAA", mime = "image/png",
                    aspectRatio = request.aspectRatio, model = request.model, prompt = request.prompt,
                )
            )
        }

        override suspend fun generateVideo(
            request: MediaVideoToolRequest,
            onProgress: (progress: Int, status: String) -> Unit,
        ): ChatMedia {
            videoRequest = request
            onProgress(100, "视频生成完成")
            return ChatMedia(
                kind = "video", fileUrl = "/api/media/files/v.mp4", mime = "video/mp4",
                aspectRatio = request.aspectRatio, durationSec = request.seconds, model = request.model,
                prompt = request.prompt,
            )
        }

        override fun onToolProgress(status: String, progress: Int?) {
            if (progress != null) progressEvents.add(progress to status)
        }
    }

    @Test
    fun exposesGenerationToolsAndListsCatalog() {
        val tools = MediaGenerationTools.build(FakeHost(catalog))
        assertEquals(listOf("list_media_models", "generate_image", "generate_video"), tools.map { it.name })
        assertTrue(tools.first { it.name == "list_media_models" }.readOnly)
        assertTrue(!tools.first { it.name == "generate_image" }.readOnly)
        assertTrue(tools.first { it.name == "generate_image" }.parameters.toString().contains("aspect_ratio"))
        assertTrue(tools.first { it.name == "generate_video" }.parameters.toString().contains("seconds"))
        assertTrue(tools.first { it.name == "generate_image" }.description.contains("设置中指定"))
        assertTrue(tools.first { it.name == "generate_video" }.description.contains("设置中指定"))

        val registry = ToolRegistry()
        tools.forEach { registry.register(it) }
        val listed = registry.execute("list_media_models", buildJsonObject {}).getOrThrow()
        assertTrue(listed.contains("img-2（Test）"), listed)
        assertTrue(listed.contains("1:1、16:9、9:16"), listed)
        assertTrue(listed.contains("4–10 秒"), listed)
        assertTrue(listed.contains("当前默认模型：图片=img-2，视频=vid-1"), listed)
    }

    @Test
    fun generateImageUsesDefaultsAndRewrittenPrompt() {
        val host = FakeHost(catalog)
        val registry = ToolRegistry()
        MediaGenerationTools.build(host).forEach { registry.register(it) }
        val out = registry.executeOutput(
            "generate_image",
            buildJsonObject { put("prompt", "一只橘猫坐在雪地里，逆光，电影感构图") },
        ).getOrThrow()
        val req = assertNotNull(host.imageRequest)
        assertEquals("img-2", req.model)
        assertEquals("16:9", req.aspectRatio)
        assertEquals("2K", req.size)
        assertEquals("一只橘猫坐在雪地里，逆光，电影感构图", req.prompt)
        assertEquals(1, out.media.size)
        assertEquals("image", out.media.single().kind)
        assertTrue(out.text.contains("图片已生成"), out.text)
        assertTrue(out.text.contains("img-2"), out.text)
        assertTrue(host.progressEvents.isNotEmpty())
    }

    @Test
    fun generateImageHonorsExplicitModelAndRejectsUnsupportedParameters() {
        val host = FakeHost(catalog)
        val registry = ToolRegistry()
        MediaGenerationTools.build(host).forEach { registry.register(it) }
        val out = registry.executeOutput(
            "generate_image",
            buildJsonObject {
                put("prompt", "竖版海报")
                put("model", "img-1")
                put("aspect_ratio", "9:16")
                put("size", "4k")
            },
        ).getOrThrow()
        val req = assertNotNull(host.imageRequest)
        assertEquals("img-1", req.model)
        assertEquals("9:16", req.aspectRatio)
        assertEquals("4K", req.size)
        assertTrue(out.text.contains("4K"), out.text)

        val badRatio = registry.executeOutput(
            "generate_image",
            buildJsonObject {
                put("prompt", "海报")
                put("model", "img-1")
                put("aspect_ratio", "16:9")
            },
        )
        assertTrue(badRatio.isFailure)
        assertTrue(badRatio.exceptionOrNull()!!.message!!.contains("可选值：1:1、9:16"))

        val badModel = registry.executeOutput(
            "generate_image",
            buildJsonObject { put("prompt", "海报"); put("model", "missing") },
        )
        assertTrue(badModel.isFailure)
        assertTrue(badModel.exceptionOrNull()!!.message!!.contains("img-1、img-2"))
    }

    @Test
    fun generateVideoClampsDurationAndUsesDefaults() {
        val host = FakeHost(catalog)
        val registry = ToolRegistry()
        MediaGenerationTools.build(host).forEach { registry.register(it) }
        val out = registry.executeOutput(
            "generate_video",
            buildJsonObject {
                put("prompt", "海浪拍打礁石，镜头缓慢推进，电影感")
                put("seconds", 99)
            },
        ).getOrThrow()
        val req = assertNotNull(host.videoRequest)
        assertEquals("vid-1", req.model)
        assertEquals("16:9", req.aspectRatio)
        assertEquals("720P", req.size)
        assertEquals(10, req.seconds)
        assertEquals("video", out.media.single().kind)
        assertTrue(out.text.contains("时长：10 秒"), out.text)
    }

    @Test
    fun rejectsMissingPrompt() {
        val host = FakeHost(catalog)
        val registry = ToolRegistry()
        MediaGenerationTools.build(host).forEach { registry.register(it) }
        val out = registry.executeOutput("generate_video", buildJsonObject {})
        assertTrue(out.isFailure)
        assertTrue(out.exceptionOrNull()!!.message!!.contains("prompt"))
        assertNull(host.videoRequest)
    }
}