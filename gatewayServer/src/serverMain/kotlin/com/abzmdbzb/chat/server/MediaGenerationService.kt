package com.abzmdbzb.chat.server

import com.abzmdbzb.chat.core.model.KeyConfig
import com.abzmdbzb.chat.core.model.ProtocolType
import com.abzmdbzb.chat.core.model.ProviderConfig
import com.abzmdbzb.chat.core.net.HttpRequest
import com.abzmdbzb.chat.core.net.HttpTransport
import com.abzmdbzb.chat.core.net.createHttpTransport
import com.abzmdbzb.chat.core.remote.RemoteGeneratedImage
import com.abzmdbzb.chat.core.remote.RemoteImageRequest
import com.abzmdbzb.chat.core.remote.RemoteImageResult
import com.abzmdbzb.chat.core.remote.RemoteMediaModel
import com.abzmdbzb.chat.core.remote.RemoteMediaModelsResponse
import com.abzmdbzb.chat.core.remote.RemoteVideoRequest
import com.abzmdbzb.chat.core.remote.RemoteVideoTask
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.net.URLEncoder
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * 图片 / 视频生成服务：复用网关里已配置的上游密钥池，向上游 OpenAI 兼容图片接口
 * 或 Agnes 视频任务接口发起请求，并把生成结果缓存到网关本地媒体目录后提供给客户端。
 */
class MediaGenerationService(
    private val controller: ServerController,
    private val dataDir: String,
    private val videoSubmitTimeoutMs: Long = 5 * 60 * 1000L,
    private val videoRetryDelayMs: Long = 4_000L,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mediaDir = File(dataDir, "media").apply { mkdirs() }
    private val transports = ConcurrentHashMap<String, HttpTransport>()
    private val keyCursor = AtomicLong(0)
    private val cooldowns = ConcurrentHashMap<String, Long>()
    private val tasks = ConcurrentHashMap<String, TaskState>()
    private val videoSlots = java.util.concurrent.Semaphore(2)

    init {
        runCatching { pruneMediaDir() }
    }

    fun shutdown() {
        runCatching { scope.cancel() }
    }

    // ------------------------------------------------------------------
    // 模型目录
    // ------------------------------------------------------------------

    fun catalog(): RemoteMediaModelsResponse {
        val models = ArrayList<RemoteMediaModel>()
        val seen = HashSet<String>()
        val providers = activeProviders()
        val agnesProviders = providers.filter { isAgnesProvider(it) }

        for (p in agnesProviders) {
            for (id in AGNES_IMAGE_MODELS) {
                if (seen.add(id)) models.add(imageModel(id, p.name))
            }
            for (id in AGNES_VIDEO_MODELS) {
                // 付费 agnes-video-2.5 在现行 0.1 代币余额下连默认 5 秒都无法预扣（旧网关同样不展示），不作为可选模型
                if (id == "agnes-video-2.5") continue
                if (seen.add(id)) models.add(videoModel(id, p.name))
            }
        }
        for (p in providers) {
            if (isAgnesProvider(p) || isNvidiaProvider(p)) continue
            for (id in p.models) {
                if (LegacyBridge.mediaKind(id) != "image" || !seen.add(id)) continue
                models.add(
                    RemoteMediaModel(
                        id = id,
                        provider = p.name,
                        kind = "image",
                        sizes = listOf("1K"),
                        aspectRatios = COMMON_RATIOS,
                        defaultSize = "1K",
                        defaultAspectRatio = "1:1",
                    )
                )
            }
        }
        val images = models.filter { it.kind == "image" }
        val videos = models.filter { it.kind == "video" }
        return RemoteMediaModelsResponse(
            models = images + videos,
            defaultImageModel = images.firstOrNull()?.id.orEmpty(),
            defaultVideoModel = videos.firstOrNull()?.id.orEmpty(),
        )
    }

    private fun imageModel(id: String, providerName: String): RemoteMediaModel {
        val (sizes, ratios) = when (id) {
            "agnes-image-2.0-flash" -> listOf("1K") to listOf("1:1")
            else -> listOf("1K", "2K", "3K", "4K") to COMMON_RATIOS
        }
        return RemoteMediaModel(
            id = id,
            provider = providerName,
            kind = "image",
            sizes = sizes,
            aspectRatios = ratios,
            defaultSize = sizes.first(),
            defaultAspectRatio = ratios.first(),
        )
    }

    private fun videoModel(id: String, providerName: String): RemoteMediaModel = RemoteMediaModel(
        id = id,
        provider = providerName,
        kind = "video",
        // 官方规格：flash 仅支持 720P，付费 2.5 支持 720P/1080P/1K/2K
        sizes = if (id.contains("flash")) listOf("720P") else AGNES_VIDEO_SIZES,
        aspectRatios = VIDEO_RATIOS,
        minSeconds = 4,
        maxSeconds = 12,
        defaultSize = "720P",
        defaultAspectRatio = "16:9",
    )

    // ------------------------------------------------------------------
    // 图片生成
    // ------------------------------------------------------------------

    suspend fun generateImage(req: RemoteImageRequest): Result<RemoteImageResult> {
        val prompt = req.prompt.trim()
        if (prompt.isBlank()) return Result.failure(IllegalStateException("图片描述不能为空"))
        val model = req.model.trim()
        if (model.isBlank()) return Result.failure(IllegalStateException("缺少图片生成模型"))
        val kind = LegacyBridge.mediaKind(model)
        if (kind == "video") return Result.failure(IllegalStateException("模型 $model 是视频模型，不能用于生成图片"))
        val providers = providersFor(model, "image")
        if (providers.isEmpty()) {
            return Result.failure(IllegalStateException("没有可用于 $model 的图片生成渠道，请在网关上游配置 Agnes AI 或支持 /images/generations 的渠道"))
        }
        val started = System.currentTimeMillis()
        var lastError = "图片生成失败"
        for (provider in providers) {
            val transport = transportFor(provider)
            val keys = rotationKeys(provider, 6)
            for (key in keys) {
                val body = buildImageBody(provider, model, prompt, req)
                val url = "${provider.baseUrl.trimEnd('/')}/images/generations"
                val res = try {
                    transport.execute(
                        HttpRequest(
                            url = url,
                            method = "POST",
                            headers = authHeaders(key.apiKey),
                            body = body.toString(),
                            readTimeoutMs = 300_000,
                        )
                    )
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    lastError = friendlyNetworkError(t)
                    cool(provider, key, 15_000)
                    continue
                }
                if (!res.isSuccessful) {
                    val msg = parseUpstreamError(res.body)
                    lastError = msg
                    if (isKeyFailure(res.code)) {
                        cool(provider, key, if (res.code == 429) 60_000 else 600_000)
                        continue
                    }
                    return Result.failure(IllegalStateException("上游图片生成失败（HTTP ${res.code}）：$msg"))
                }
                val parsed = parseImageItems(res.body)
                if (parsed.isEmpty()) {
                    lastError = "上游未返回图片数据"
                    continue
                }
                val images = ArrayList<RemoteGeneratedImage>()
                for (item in parsed.take(req.n.coerceIn(1, 4))) {
                    val bytes = resolveImageBytes(item, provider, key, transport)
                    if (bytes == null || bytes.isEmpty()) {
                        lastError = "下载生成图片失败"
                        continue
                    }
                    val mime = detectImageMime(bytes, item.url)
                    val fileId = storeFile(bytes, mime, detectExt(bytes, mime, item.url))
                    images.add(
                        RemoteGeneratedImage(
                            id = fileId,
                            fileUrl = "/api/media/files/$fileId",
                            url = item.url.orEmpty(),
                            mime = mime,
                        )
                    )
                }
                if (images.isNotEmpty()) {
                    return Result.success(
                        RemoteImageResult(
                            success = true,
                            model = model,
                            providerName = provider.name,
                            images = images,
                            elapsedMs = System.currentTimeMillis() - started,
                        )
                    )
                }
            }
        }
        return Result.failure(IllegalStateException(lastError))
    }

    private fun buildImageBody(provider: ProviderConfig, model: String, prompt: String, req: RemoteImageRequest): JsonObject {
        val isAgnes = isAgnesProvider(provider)
        val is20 = model == "agnes-image-2.0-flash"
        val (tier, aspect) = normalizeImageSpec(req.size, req.aspectRatio)
        val size = if (is20) "1K" else tier
        val ratio = if (is20) "1:1" else aspect
        return buildJsonObject {
            put("model", model)
            put("prompt", prompt)
            put("n", 1)
            if (isAgnes) {
                put("size", size)
                put("aspect_ratio", ratio)
                put("return_base64", true)
            } else {
                put("size", pixelSizeFor(ratio, size))
                put("response_format", "url")
            }
        }
    }

    /** 兼容 OpenAI 客户端传入的 `1024x1024` 等像素尺寸：换算成档位与最接近的常用画幅比例。 */
private fun normalizeImageSpec(rawSize: String, rawRatio: String): Pair<String, String> {
    val size = rawSize.trim()
    val pixel = PIXEL_SIZE_REGEX.matchEntire(size)
    if (pixel != null) {
        val w = pixel.groupValues[1].toIntOrNull() ?: 0
        val h = pixel.groupValues[2].toIntOrNull() ?: 0
        if (w > 0 && h > 0) {
            val longSide = maxOf(w, h)
            val tier = when {
                longSide >= 3500 -> "4K"
                longSide >= 2500 -> "3K"
                longSide >= 1500 -> "2K"
                else -> "1K"
            }
            val target = w.toDouble() / h
            val ratio = COMMON_RATIOS.minByOrNull { label ->
                val parts = label.split(":")
                val rw = parts.getOrNull(0)?.toDoubleOrNull() ?: 1.0
                val rh = parts.getOrNull(1)?.toDoubleOrNull() ?: 1.0
                kotlin.math.abs(rw / rh - target)
            } ?: "1:1"
            return tier to ratio
        }
    }
    val ratio = rawRatio.trim().ifBlank { "1:1" }.takeIf { it in COMMON_RATIOS } ?: "1:1"
    return size.ifBlank { "1K" } to ratio
}

private fun pixelSizeFor(ratio: String, tier: String): String {
        val base = when (tier.uppercase()) {
            "2K" -> 2048
            "3K" -> 3072
            "4K" -> 4096
            else -> 1024
        }
        val (w, h) = when (ratio) {
            "16:9" -> 16 to 9
            "9:16" -> 9 to 16
            "4:3" -> 4 to 3
            "3:4" -> 3 to 4
            "3:2" -> 3 to 2
            "2:3" -> 2 to 3
            "21:9" -> 21 to 9
            else -> 1 to 1
        }
        val longSide = maxOf(w, h)
        val width = ((base.toDouble() * w / longSide) / 8).toInt() * 8
        val height = ((base.toDouble() * h / longSide) / 8).toInt() * 8
        return "${width.coerceAtLeast(64)}x${height.coerceAtLeast(64)}"
    }

    private data class ImageItem(val url: String?, val b64: String?)

    private fun parseImageItems(body: String): List<ImageItem> {
        val root = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return emptyList()
        val out = ArrayList<ImageItem>()
        fun addFrom(el: JsonElement?) {
            when (el) {
                is JsonPrimitive -> {
                    val v = el.contentOrNull.orEmpty().trim()
                    if (v.startsWith("http://") || v.startsWith("https://")) out.add(ImageItem(v, null))
                    else if (v.length > 64) out.add(ImageItem(null, stripDataUrl(v)))
                }
                is JsonObject -> {
                    val url = str(el, "url") ?: str(el, "image_url") ?: str(el, "video_url")
                    var b64 = str(el, "b64_json") ?: str(el, "base64") ?: str(el, "image_base64")
                    val image = str(el, "image")
                    if (url.isNullOrBlank() && !image.isNullOrBlank()) {
                        if (image.startsWith("http")) {
                            out.add(ImageItem(image, b64))
                            return
                        }
                        if (b64.isNullOrBlank()) b64 = stripDataUrl(image)
                    }
                    if (!url.isNullOrBlank() || !b64.isNullOrBlank()) out.add(ImageItem(url?.takeIf { it.startsWith("http") }, b64?.let(::stripDataUrl)))
                }
                else -> Unit
            }
        }
        (root["data"] as? JsonArray)?.forEach { addFrom(it) }
        (root["images"] as? JsonArray)?.forEach { addFrom(it) }
        if (out.isEmpty()) {
            addFrom(root["url"])
            addFrom(root["b64_json"])
            addFrom(root["image"])
            (root["output"] as? JsonArray)?.forEach { addFrom(it) }
        }
        return out
    }

    private suspend fun resolveImageBytes(
        item: ImageItem,
        provider: ProviderConfig,
        key: KeyConfig,
        transport: HttpTransport,
    ): ByteArray? {
        item.b64?.takeIf { it.isNotBlank() }?.let { raw ->
            runCatching { Base64.getDecoder().decode(raw) }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { return it }
        }
        val url = item.url?.takeIf { it.isNotBlank() } ?: return null
        return try {
            transport.downloadBytes(HttpRequest(url = url, method = "GET", readTimeoutMs = 120_000))
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            // 部分上游 CDN 需要携带同一把密钥
            runCatching {
                transport.downloadBytes(
                    HttpRequest(
                        url = url,
                        method = "GET",
                        headers = mapOf("Authorization" to "Bearer ${key.apiKey}"),
                        readTimeoutMs = 120_000,
                    )
                )
            }.getOrNull()
        }
    }

    // ------------------------------------------------------------------
    // 视频生成（异步任务）
    // ------------------------------------------------------------------

    suspend fun createVideoTask(req: RemoteVideoRequest): Result<RemoteVideoTask> {
        val prompt = req.prompt.trim()
        if (prompt.isBlank()) return Result.failure(IllegalStateException("视频描述不能为空"))
        val model = req.model.trim()
        if (model.isBlank()) return Result.failure(IllegalStateException("缺少视频生成模型"))
        if (LegacyBridge.mediaKind(model) == "image") {
            return Result.failure(IllegalStateException("模型 $model 是图片模型，不能用于生成视频"))
        }
        val providers = providersFor(model, "video")
        if (providers.isEmpty()) {
            return Result.failure(IllegalStateException("没有可用于 $model 的视频生成渠道，请先在网关上游配置 Agnes AI 密钥"))
        }
        pruneTasks()
        val seconds = req.seconds.trim().ifBlank { "5" }.toIntOrNull()?.coerceIn(4, 12)?.toString() ?: "5"
        val isFlash = model.contains("flash", ignoreCase = true)
        val rawSize = req.size.trim().ifBlank { "720P" }.uppercase()
        if (isFlash && rawSize != "720P") {
            return Result.failure(IllegalStateException("模型 $model 仅支持 720P 分辨率"))
        }
        if (!isFlash && rawSize !in AGNES_VIDEO_SIZES) {
            return Result.failure(IllegalStateException("模型 $model 不支持分辨率 $rawSize，仅支持 720P/1080P/1K/2K"))
        }
        val size = rawSize
        val rawRatio = req.aspectRatio.trim().ifBlank { "16:9" }
        if (rawRatio !in VIDEO_RATIOS) {
            return Result.failure(IllegalStateException("画幅比例 $rawRatio 不支持，请选择 16:9/9:16/1:1/4:3/3:4/21:9"))
        }
        // 先返回本地排队任务，后台持续轮换密钥/退避重试提交上游，避免上游队列满时请求直接失败或阻塞超时
        val taskId = "video-${UUID.randomUUID().toString().replace("-", "").take(16)}"
        val state = TaskState(
            id = taskId,
            model = model,
            prompt = prompt,
            mode = req.mode.trim().ifBlank { "text" },
            providerName = providers.first().name,
            size = size,
            aspectRatio = rawRatio,
            seconds = seconds.toIntOrNull() ?: 5,
        )
        if (!videoSlots.tryAcquire()) return Result.failure(IllegalStateException("视频队列已满，请稍后重试"))
        tasks[taskId] = state
        state.job = scope.launch { runVideoTask(state) }.also { job ->
            job.invokeOnCompletion { videoSlots.release() }
        }
        return Result.success(taskView(state))
    }

    /** 后台提交阶段：持续从密钥池轮换尝试创建上游任务，队列满/限流/网络异常按退避等待，直到成功、取消或超时。 */
    private suspend fun runVideoTask(state: TaskState) {
        val submitStarted = System.currentTimeMillis()
        var retryRound = 0
        var accepted = false
        while (scope.isActive && !state.canceled && !accepted) {
            val providers = providersFor(state.model, "video")
            if (providers.isEmpty()) {
                failTask(state, "没有可用于 ${state.model} 的视频生成渠道，请先在网关上游配置 Agnes AI 密钥")
                return
            }
            providerLoop@ for (provider in providers) {
                val transport = transportFor(provider)
                val keys = rotationKeys(provider, 3)
                if (keys.isEmpty()) continue
                for (key in keys) {
                    if (state.canceled) return
                    val body = buildJsonObject {
                        put("model", state.model)
                        put("prompt", state.prompt)
                        put("mode", state.mode)
                        put("seconds", state.seconds.toString())
                        put("size", state.size)
                        put("aspect_ratio", state.aspectRatio)
                    }
                    val res = try {
                        transport.execute(
                            HttpRequest(
                                url = "${provider.baseUrl.trimEnd('/')}/videos",
                                method = "POST",
                                headers = authHeaders(key.apiKey),
                                body = body.toString(),
                                readTimeoutMs = 60_000,
                            )
                        )
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        cool(provider, key, 15_000)
                        continue
                    }
                    if (!res.isSuccessful) {
                        val msg = parseUpstreamError(res.body)
                        val queueFull = msg.contains("queue", true) || res.body.contains("queue", true)
                        if (queueFull) {
                            // 队列满属于上游全局拥堵，不代表密钥失效，不冷却密钥，下一轮继续轮换
                            continue
                        }
                        val quotaExhausted = res.code == 403 &&
                            (res.body.contains("insufficient_user_quota", true) || msg.contains("quota", true))
                        if (quotaExhausted) {
                            cool(provider, key, 60_000)
                            continue
                        }
                        if (isKeyFailure(res.code)) {
                            cool(provider, key, if (res.code == 429) 60_000 else 600_000)
                            continue
                        }
                        failTask(state, "上游视频任务创建失败（HTTP ${res.code}）：$msg")
                        return
                    }
                    val root = runCatching { json.parseToJsonElement(res.body) as? JsonObject }.getOrNull()
                    val upstreamId = root?.let { str(it, "video_id") ?: str(it, "task_id") ?: str(it, "id") }.orEmpty()
                    if (upstreamId.isBlank()) continue
                    state.upstreamId = upstreamId
                    state.providerName = provider.name
                    state.baseUrl = provider.baseUrl
                    state.apiKey = key.apiKey
                    state.transport = transport
                    state.progress = maxOf(state.progress, 5)
                    accepted = true
                    break@providerLoop
                }
            }
            if (accepted) break
            if (System.currentTimeMillis() - submitStarted >= videoSubmitTimeoutMs) {
                failTask(state, "上游视频生成队列持续繁忙，已自动排队等待 ${videoSubmitTimeoutMs / 1000} 秒仍未成功，请稍后重试")
                return
            }
            retryRound++
            val waitMs = minOf(videoRetryDelayMs * retryRound, 15_000L)
            delay(waitMs)
        }
        if (state.canceled || !accepted) return
        state.status = "queued"
        pollVideoTask(state)
    }

    private fun failTask(state: TaskState, message: String) {
        state.status = "failed"
        state.error = message
        state.elapsedSec = (System.currentTimeMillis() - state.createdAt) / 1000.0
    }

    fun videoTask(taskId: String): RemoteVideoTask? = tasks[taskId]?.let(::taskView)

    fun cancelVideoTask(taskId: String): Boolean {
        val state = tasks[taskId] ?: return false
        if (state.status == "completed" || state.status == "failed" || state.status == "canceled") return true
        state.canceled = true
        state.status = "canceled"
        state.error = "已取消生成"
        state.job?.cancel()
        return true
    }

    suspend fun awaitVideo(taskId: String, timeoutMs: Long = 570_000): RemoteVideoTask? {
        val started = System.currentTimeMillis()
        while (System.currentTimeMillis() - started < timeoutMs) {
            val state = tasks[taskId] ?: return null
            if (state.status == "completed" || state.status == "failed" || state.status == "canceled") return taskView(state)
            delay(1000)
        }
        val state = tasks[taskId] ?: return null
        if (state.status != "completed" && state.status != "failed" && state.status != "canceled") {
            state.canceled = true
            state.status = "failed"
            state.error = "视频生成超时（已等待 ${timeoutMs / 1000} 秒）"
            state.job?.cancel()
        }
        return taskView(state)
    }

    private suspend fun pollVideoTask(state: TaskState) {
        val transport = state.transport
        val apiKey = state.apiKey
        val upstreamId = state.upstreamId
        val baseUrl = state.baseUrl
        if (transport == null || apiKey.isBlank() || upstreamId.isBlank() || baseUrl.isBlank()) {
            failTask(state, "视频任务缺少上游提交信息")
            return
        }
        val siteRoot = baseUrl.trimEnd('/').removeSuffix("/v1").trimEnd('/')
        var useFallback = false
        var backoffMs = 2000L
        var lastError: String? = null
        while (scope.isActive && !state.canceled) {
            val elapsed = (System.currentTimeMillis() - state.createdAt) / 1000.0
            if (elapsed > 540.0) {
                state.status = "failed"
                state.error = "视频生成超时（已等待 9 分钟）"
                state.elapsedSec = elapsed
                return
            }
            delay(backoffMs)
            if (state.canceled) return
            state.elapsedSec = (System.currentTimeMillis() - state.createdAt) / 1000.0
            val pollUrl = if (useFallback) {
                "${baseUrl.trimEnd('/')}/videos/$upstreamId"
            } else {
                "$siteRoot/agnesapi?video_id=${encode(upstreamId)}&model_name=${encode(state.model)}"
            }
            val res = try {
                transport.execute(
                    HttpRequest(
                        url = pollUrl,
                        method = "GET",
                        headers = mapOf(
                            "Authorization" to "Bearer $apiKey",
                            "Accept" to "application/json",
                        ),
                        readTimeoutMs = 30_000,
                    )
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                lastError = friendlyNetworkError(t)
                state.status = "in_progress"
                state.progress = maxOf(state.progress, 5)
                continue
            }
            if (res.code == 404 || res.code == 405) {
                if (!useFallback) {
                    useFallback = true
                    continue
                }
                state.status = "failed"
                state.error = "上游视频任务不存在或已过期"
                return
            }
            if (res.code == 429) {
                backoffMs = minOf((backoffMs * 1.5).toLong(), 10_000L)
                continue
            }
            if (!res.isSuccessful) {
                lastError = parseUpstreamError(res.body)
                state.status = "in_progress"
                state.progress = maxOf(state.progress, 5)
                continue
            }
            backoffMs = 2000L
            val root = runCatching { json.parseToJsonElement(res.body) as? JsonObject }.getOrNull()
            if (root == null) {
                lastError = "上游返回状态无法解析"
                continue
            }
            val status = str(root, "status").orEmpty().lowercase()
            val progress = root["progress"]?.jsonPrimitive?.intOrNull ?: state.progress
            when (status) {
                "completed", "succeeded", "success" -> {
                    val url = videoUrlFrom(root)
                    if (url.isBlank()) {
                        state.status = "failed"
                        state.error = "上游返回完成但缺少视频地址"
                        return
                    }
                    state.url = url
                    state.progress = 100
                    state.elapsedSec = (System.currentTimeMillis() - state.createdAt) / 1000.0
                    val bytes = try {
                        transport.downloadBytes(HttpRequest(url = url, method = "GET", readTimeoutMs = 300_000))
                    } catch (t: Throwable) {
                        if (t is CancellationException) throw t
                        runCatching {
                            transport.downloadBytes(
                                HttpRequest(
                                    url = url,
                                    method = "GET",
                                    headers = mapOf("Authorization" to "Bearer $apiKey"),
                                    readTimeoutMs = 300_000,
                                )
                            )
                        }.getOrNull()
                    }
                    if (bytes != null && bytes.isNotEmpty()) {
                        val mime = detectVideoMime(bytes, url)
                        state.fileUrl = "/api/media/files/${storeFile(bytes, mime, detectExt(bytes, mime, url))}"
                    }
                    state.status = "completed"
                    return
                }
                "failed", "error", "canceled", "cancelled" -> {
                    val err = (root["error"] as? JsonObject)?.let { str(it, "message") }
                        ?: (root["error"] as? JsonPrimitive)?.contentOrNull
                        ?: str(root, "message")
                        ?: lastError
                        ?: "视频生成失败"
                    state.status = "failed"
                    state.error = err
                    state.elapsedSec = (System.currentTimeMillis() - state.createdAt) / 1000.0
                    return
                }
                else -> {
                    state.status = if (status == "queued" || status == "pending" || status == "starting") "queued" else "in_progress"
                    state.progress = progress.coerceIn(5, 95)
                    state.elapsedSec = (System.currentTimeMillis() - state.createdAt) / 1000.0
                }
            }
        }
    }

    private fun videoUrlFrom(root: JsonObject): String {
        str(root, "url")?.takeIf { it.isNotBlank() }?.let { return it }
        (root["metadata"] as? JsonObject)?.let { meta ->
            str(meta, "url")?.takeIf { it.isNotBlank() }?.let { return it }
        }
        (root["data"] as? JsonArray)?.firstOrNull()?.let { el ->
            if (el is JsonObject) {
                str(el, "url")?.takeIf { it.isNotBlank() }?.let { return it }
            }
        }
        return ""
    }

    private fun taskView(state: TaskState): RemoteVideoTask = RemoteVideoTask(
        id = state.id,
        status = state.status,
        progress = state.progress,
        url = state.url,
        fileUrl = state.fileUrl,
        error = state.error,
        model = state.model,
        providerName = state.providerName,
        elapsedSec = state.elapsedSec,
        createdAt = state.createdAt,
    )

    private fun pruneTasks() {
        val cutoff = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
        tasks.entries.removeIf { (_, v) ->
            v.status in setOf("completed", "failed", "canceled") && v.createdAt < cutoff
        }
    }

    // ------------------------------------------------------------------
    // 媒体文件读取
    // ------------------------------------------------------------------

    fun resolveMediaFile(fileId: String): File? {
        if (!FILE_ID_REGEX.matches(fileId)) return null
        val direct = mediaDir.listFiles { file -> file.isFile && file.name.startsWith("$fileId.") }?.firstOrNull()
        return direct
    }

    fun contentTypeOf(file: File): String = when (file.extension.lowercase()) {
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "mp4" -> "video/mp4"
        "webm" -> "video/webm"
        "mov" -> "video/quicktime"
        else -> "application/octet-stream"
    }

    private fun storeFile(bytes: ByteArray, mime: String, ext: String): String {
        mediaDir.mkdirs()
        val id = "m${UUID.randomUUID().toString().replace("-", "").take(24)}"
        File(mediaDir, "$id.$ext").writeBytes(bytes)
        return id
    }

    private fun pruneMediaDir() {
        val files = mediaDir.listFiles { f -> f.isFile } ?: return
        val now = System.currentTimeMillis()
        val maxAge = 7L * 24 * 60 * 60 * 1000
        files.filter { now - it.lastModified() > maxAge }.forEach { it.delete() }
        val remain = mediaDir.listFiles { f -> f.isFile }?.sortedBy { it.lastModified() } ?: return
        var total = remain.sumOf { it.length() }
        val cap = 2L * 1024 * 1024 * 1024
        for (f in remain) {
            if (total <= cap) break
            total -= f.length()
            f.delete()
        }
    }

    // ------------------------------------------------------------------
    // 渠道 / 密钥 / 错误处理
    // ------------------------------------------------------------------

    private fun activeProviders(): List<ProviderConfig> = controller.config.providers.filter { p ->
        p.enabled && p.protocol == ProtocolType.OPENAI && p.baseUrl.isNotBlank() &&
            p.keys.any { it.enabled && it.apiKey.isNotBlank() }
    }

    private fun providersFor(model: String, kind: String): List<ProviderConfig> {
        val out = ArrayList<ProviderConfig>()
        for (p in activeProviders()) {
            val agnes = isAgnesProvider(p)
            val isKnownAgnes = agnes && if (kind == "image") model in AGNES_IMAGE_MODELS else model in AGNES_VIDEO_MODELS
            val configured = p.models.any { it == model } && LegacyBridge.mediaKind(model) == kind && !(kind == "video" && !agnes)
            if (isKnownAgnes || configured) out.add(p)
        }
        return out
    }

    private fun isAgnesProvider(p: ProviderConfig): Boolean {
        val text = (p.name + " " + p.baseUrl).lowercase()
        return text.contains("agnes")
    }

    private fun isNvidiaProvider(p: ProviderConfig): Boolean {
        val text = (p.name + " " + p.baseUrl).lowercase()
        return text.contains("nvidia") || text.contains("integrate.api.nvidia.com")
    }

    private fun transportFor(provider: ProviderConfig): HttpTransport {
        val proxy = provider.proxyUrl.trim()
        val key = proxy.ifBlank { "__direct__" }
        return transports.computeIfAbsent(key) {
            runCatching { createHttpTransport(proxy) }.getOrElse { createHttpTransport() }
        }
    }

    private fun rotationKeys(provider: ProviderConfig, limit: Int): List<KeyConfig> {
        val keys = provider.keys.filter { it.enabled && it.apiKey.isNotBlank() }
        if (keys.isEmpty()) return emptyList()
        val now = System.currentTimeMillis()
        val active = keys.filter { (cooldowns[it.id] ?: 0L) <= now }.ifEmpty { keys }
        val start = ((keyCursor.getAndIncrement() % active.size).toInt() + active.size) % active.size
        return (0 until minOf(limit, active.size)).map { active[(start + it) % active.size] }
    }

    private fun cool(provider: ProviderConfig, key: KeyConfig, ms: Long) {
        cooldowns[key.id] = System.currentTimeMillis() + ms
    }

    private fun authHeaders(apiKey: String): Map<String, String> = mapOf(
        "Content-Type" to "application/json; charset=utf-8",
        "Accept" to "application/json",
        "Authorization" to "Bearer ${apiKey.trim()}",
    )

    private fun isKeyFailure(code: Int): Boolean = code == 401 || code == 402 || code == 403 || code == 429 || code in 500..599

    private fun parseUpstreamError(body: String): String {
        val parsed = runCatching {
            val el = json.parseToJsonElement(body)
            val root = el as? JsonObject
            if (root != null) {
                val err = root["error"]
                when (err) {
                    is JsonObject -> str(err, "message") ?: str(err, "code") ?: str(err, "type")
                    is JsonPrimitive -> err.contentOrNull
                    else -> str(root, "message") ?: str(root, "detail")
                }
            } else null
        }.getOrNull()
        return parsed?.takeIf { it.isNotBlank() }?.take(300) ?: body.trim().take(200).ifBlank { "上游请求失败" }
    }

    private fun friendlyNetworkError(t: Throwable): String {
        val msg = t.message ?: t::class.simpleName ?: "未知错误"
        return if (msg.contains("timeout", true)) "连接上游超时：$msg" else "无法连接上游：$msg"
    }

    private fun str(obj: JsonObject, key: String): String? =
        (obj[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    private fun stripDataUrl(value: String): String {
        val idx = value.indexOf(";base64,")
        return if (idx >= 0) value.substring(idx + 8) else value
    }

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")

    private fun detectImageMime(bytes: ByteArray, url: String?): String = when {
        bytes.size >= 8 && bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() -> "image/png"
        bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() -> "image/jpeg"
        bytes.size >= 12 && String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF" && String(bytes, 8, 4, Charsets.US_ASCII) == "WEBP" -> "image/webp"
        bytes.size >= 4 && String(bytes, 0, 4, Charsets.US_ASCII) == "GIF8" -> "image/gif"
        url?.lowercase()?.contains(".webp") == true -> "image/webp"
        url?.lowercase()?.contains(".jpg") == true -> "image/jpeg"
        else -> "image/png"
    }

    private fun detectVideoMime(bytes: ByteArray, url: String?): String = when {
        bytes.size >= 12 && String(bytes, 4, 4, Charsets.US_ASCII) == "ftyp" -> "video/mp4"
        bytes.size >= 4 && bytes[0] == 0x1A.toByte() && bytes[1] == 0x45.toByte() -> "video/webm"
        url?.lowercase()?.contains(".webm") == true -> "video/webm"
        url?.lowercase()?.contains(".mov") == true -> "video/quicktime"
        else -> "video/mp4"
    }

    private fun detectExt(bytes: ByteArray, mime: String, url: String?): String = when (mime) {
        "image/png" -> "png"
        "image/jpeg" -> "jpg"
        "image/webp" -> "webp"
        "image/gif" -> "gif"
        "video/mp4" -> "mp4"
        "video/webm" -> "webm"
        "video/quicktime" -> "mov"
        else -> url?.substringBefore('?')?.substringAfterLast('.', "")?.lowercase()?.takeIf { it in setOf("png", "jpg", "jpeg", "webp", "mp4", "webm", "mov") } ?: "bin"
    }

    private data class TaskState(
        val id: String,
        val model: String,
        val prompt: String,
        val mode: String,
        val size: String,
        val aspectRatio: String,
        val seconds: Int,
        @Volatile var upstreamId: String = "",
        @Volatile var providerName: String = "",
        @Volatile var baseUrl: String = "",
        @Volatile var apiKey: String = "",
        @Volatile var transport: HttpTransport? = null,
        @Volatile var status: String = "queued",
        @Volatile var progress: Int = 0,
        @Volatile var url: String = "",
        @Volatile var fileUrl: String = "",
        @Volatile var error: String? = null,
        @Volatile var elapsedSec: Double = 0.0,
        val createdAt: Long = System.currentTimeMillis(),
        @Volatile var canceled: Boolean = false,
        var job: Job? = null,
    )

    companion object {
        val AGNES_IMAGE_MODELS = listOf(
            "agnes-image-2.5-flash",
            "agnes-image-2.1-flash",
            "agnes-image-2.0-flash",
        )
        val AGNES_VIDEO_MODELS = listOf(
            "agnes-video-2.5-flash",
            "agnes-video-2.5",
        )
        val COMMON_RATIOS = listOf("1:1", "3:4", "4:3", "16:9", "9:16", "2:3", "3:2", "21:9")
        val VIDEO_RATIOS = listOf("16:9", "9:16", "1:1", "4:3", "3:4", "21:9")
        val AGNES_VIDEO_SIZES = listOf("720P", "1080P", "1K", "2K")
        private val FILE_ID_REGEX = Regex("^[A-Za-z0-9_-]{6,80}$")
        private val PIXEL_SIZE_REGEX = Regex("^\\s*(\\d+)\\s*[xX×]\\s*(\\d+)\\s*$")
    }
}