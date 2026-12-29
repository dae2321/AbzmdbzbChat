package com.abzmdbzb.chat.core.tools

import com.abzmdbzb.chat.core.remote.RemoteMediaModel
import com.abzmdbzb.chat.core.remote.RemoteMediaModelsResponse
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

actual fun platformMediaToolDefs(mediaHost: MediaGenerationHost): List<ToolDef> =
    MediaGenerationTools.build(mediaHost)

/** 桌面端对话内生成工具：模型在普通对话里自行决定是否生图/生视频，并配置模型、提示词与画面参数。 */
object MediaGenerationTools {
    fun build(host: MediaGenerationHost): List<ToolDef> = listOf(
        listModels(host),
        generateImage(host),
        generateVideo(host),
    )

    private fun argText(args: kotlinx.serialization.json.JsonObject, key: String): String? =
        (args[key] as? JsonPrimitive)?.content?.trim()?.takeIf { it.isNotEmpty() }

    private fun argInt(args: kotlinx.serialization.json.JsonObject, key: String): Int? =
        (args[key] as? JsonPrimitive)?.content?.trim()?.toIntOrNull()

    private fun listModels(host: MediaGenerationHost) = ToolDef(
        name = "list_media_models",
        description = "查看网关当前可用的图片生成模型、视频生成模型，以及每个模型支持的宽高比、画质/清晰度、视频时长范围和当前生效的默认模型。需要切换模型或确认某个模型能力时调用；普通生成可省略，直接使用默认模型，参数由你自行决定。",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {}
        },
        handler = {
            val catalog = runBlocking { host.mediaCatalog() }
            formatCatalog(catalog, host)
        },
        readOnly = true,
    )

    private fun generateImage(host: MediaGenerationHost) = ToolDef(
        name = "generate_image",
        description = "生成图片并直接显示在对话中。用户要求画图、生图、制作海报/封面/插画/头像/表情包，或要求修改重画某张图片时调用。你必须理解用户意图，把需求改写成完整、具体的图片提示词（主体、构图、场景、风格、光线、配色、材质、文字要求等），并根据用户需求自行决定画面比例（aspect_ratio）和画质（size）。默认使用设置中指定的图片模型；只有用户明确要求其他模型，或默认模型不支持所需比例/画质时，才先调用 list_media_models 并传 model，否则不要传 model。调用成功后根据工具返回结果简洁说明，不要虚构未生成的内容。",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("prompt") {
                    put("type", "string")
                    put("description", "完整、具体的图片生成提示词：根据用户需求补全主体、构图、风格、光线、配色、背景、画面比例暗示与需要出现的文字等；不要只复述用户原话。")
                }
                putJsonObject("model") {
                    put("type", "string")
                    put("description", "图片模型 ID（可选）。默认使用设置中指定的图片模型；仅当用户明确要求其他模型或默认模型不支持所需参数时填写，可用值先查 list_media_models。")
                }
                putJsonObject("aspect_ratio") {
                    put("type", "string")
                    put("description", "画面宽高比（可选），根据用户需求自行设置，例如 1:1、16:9、9:16、3:4、4:3；必须在所选模型支持列表内，省略用模型默认值。")
                }
                putJsonObject("size") {
                    put("type", "string")
                    put("description", "画质/分辨率档位（可选），根据用户需求自行设置，例如 1K、2K、3K、4K；必须在所选模型支持列表内，省略用模型默认值。")
                }
            }
            put("required", buildJsonArray { add(JsonPrimitive("prompt")) })
        },
        richHandler = { args ->
            val prompt = argText(args, "prompt")
                ?: throw IllegalArgumentException("缺少参数 prompt：请根据用户需求编写完整的图片生成提示词")
            val catalog = runBlocking { host.mediaCatalog() }
            val models = catalog.models.filter { it.kind == "image" }
            if (models.isEmpty()) throw IllegalStateException("网关暂未提供图片生成模型，请确认服务端已配置生成渠道")
            val defaults = host.defaultsFor("image", catalog)
            val model = resolveModel("图片", argText(args, "model"), models, defaults.model, catalog.defaultImageModel)
            val aspectRatio = resolveOption(
                "宽高比", argText(args, "aspect_ratio"), model.aspectRatios,
                model.defaultAspectRatio, defaults.aspectRatio, "1:1", model.id,
                allowPixelSize = false,
            )
            val size = resolveOption(
                "画质", argText(args, "size"), model.sizes,
                model.defaultSize, defaults.size, "1K", model.id,
                allowPixelSize = true,
            )
            val request = MediaImageToolRequest(
                model = model.id,
                prompt = prompt,
                aspectRatio = aspectRatio,
                size = size,
            )
            val media = runBlocking {
                host.generateImage(request) { progress, status -> reportProgress(host, progress, status) }
            }
            if (media.isEmpty()) throw IllegalStateException("图片生成完成，但下载图片失败")
            val first = media.first()
            val result = buildString {
                appendLine("图片已生成并显示在对话中（共 ${media.size} 张）。")
                appendLine("模型：${first.model.ifBlank { model.id }}")
                appendLine("画质：$size")
                appendLine("宽高比：$aspectRatio")
                append("提示词：$prompt")
            }
            ToolOutput(text = result, media = media)
        },
        requiresApproval = false,
        readOnly = false,
    )

    private fun generateVideo(host: MediaGenerationHost) = ToolDef(
        name = "generate_video",
        description = "生成视频并直接显示在对话中（异步任务，可能等待数十秒到数分钟）。用户要求制作视频、短视频、动画、动态镜头或让某场景动起来时调用。你必须理解用户意图，把需求改写成完整、具体的视频提示词（主体与动作、场景、镜头运动、光线、风格、节奏等），并根据用户需求自行决定画面比例（aspect_ratio）、清晰度（size）和视频时长（seconds）。默认使用设置中指定的视频模型；只有用户明确要求其他模型，或默认模型不支持所需时长/清晰度/比例时，才先调用 list_media_models 并传 model，否则不要传 model。调用成功后根据工具返回结果简洁说明，不要虚构未生成的内容。",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("prompt") {
                    put("type", "string")
                    put("description", "完整、具体的视频生成提示词：描述主体、动作过程、场景环境、镜头运动、景别、光线、风格与节奏；不要只复述用户原话。")
                }
                putJsonObject("model") {
                    put("type", "string")
                    put("description", "视频模型 ID（可选）。默认使用设置中指定的视频模型；仅当用户明确要求其他模型或默认模型不支持所需参数时填写，可用值先查 list_media_models。")
                }
                putJsonObject("aspect_ratio") {
                    put("type", "string")
                    put("description", "画面宽高比（可选），根据用户需求自行设置，例如 16:9、9:16、1:1；必须在所选模型支持列表内，省略用模型默认值。")
                }
                putJsonObject("size") {
                    put("type", "string")
                    put("description", "清晰度（可选），根据用户需求自行设置，例如 720P、1080P、1K、2K；必须在所选模型支持列表内，省略用模型默认值。")
                }
                putJsonObject("seconds") {
                    put("type", "integer")
                    put("description", "视频时长（秒，可选），根据用户需求自行设置；必须在所选模型支持的最短/最长时长内，超出范围会按模型上限/下限调整，省略用模型默认值。")
                }
            }
            put("required", buildJsonArray { add(JsonPrimitive("prompt")) })
        },
        richHandler = { args ->
            val prompt = argText(args, "prompt")
                ?: throw IllegalArgumentException("缺少参数 prompt：请根据用户需求编写完整的视频生成提示词")
            val catalog = runBlocking { host.mediaCatalog() }
            val models = catalog.models.filter { it.kind == "video" }
            if (models.isEmpty()) throw IllegalStateException("网关暂未提供视频生成模型，请确认服务端已配置生成渠道")
            val defaults = host.defaultsFor("video", catalog)
            val model = resolveModel("视频", argText(args, "model"), models, defaults.model, catalog.defaultVideoModel)
            val aspectRatio = resolveOption(
                "宽高比", argText(args, "aspect_ratio"), model.aspectRatios,
                model.defaultAspectRatio, defaults.aspectRatio, "16:9", model.id,
                allowPixelSize = false,
            )
            val size = resolveOption(
                "清晰度", argText(args, "size"), model.sizes,
                model.defaultSize, defaults.size, "720P", model.id,
                allowPixelSize = false,
            )
            val minSeconds = model.minSeconds.takeIf { it > 0 } ?: 4
            val maxSeconds = model.maxSeconds.takeIf { it > 0 } ?: 12
            val requestedSeconds = argInt(args, "seconds")?.takeIf { it > 0 } ?: defaults.seconds.takeIf { it > 0 } ?: minSeconds
            val seconds = requestedSeconds.coerceIn(minSeconds, maxSeconds)
            val request = MediaVideoToolRequest(
                model = model.id,
                prompt = prompt,
                aspectRatio = aspectRatio,
                size = size,
                seconds = seconds,
            )
            val media = runBlocking {
                host.generateVideo(request) { progress, status -> reportProgress(host, progress, status) }
            }
            val result = buildString {
                appendLine("视频已生成并显示在对话中。")
                appendLine("模型：${media.model.ifBlank { model.id }}")
                appendLine("清晰度：$size")
                appendLine("画面比例：$aspectRatio")
                appendLine("时长：${seconds} 秒")
                append("提示词：$prompt")
            }
            ToolOutput(text = result, media = listOf(media))
        },
        requiresApproval = false,
        readOnly = false,
    )

    private fun reportProgress(host: MediaGenerationHost, progress: Int, status: String) {
        if (Thread.currentThread().isInterrupted) throw InterruptedException("已停止生成")
        host.onToolProgress(status, progress.coerceIn(0, 100))
    }

    private fun resolveModel(
        kindLabel: String,
        requested: String?,
        models: List<RemoteMediaModel>,
        defaultModel: String,
        catalogDefaultModel: String,
    ): RemoteMediaModel {
        if (requested.isNullOrBlank()) {
            return models.firstOrNull { it.id == defaultModel }
                ?: models.firstOrNull { it.id == catalogDefaultModel }
                ?: models.first()
        }
        return models.firstOrNull { it.id.equals(requested, ignoreCase = true) }
            ?: throw IllegalArgumentException(
                "不支持的${kindLabel}模型“$requested”。可用模型：${models.joinToString("、") { it.id }}；" +
                    "请改用可用模型，或省略 model 使用默认模型。"
            )
    }

    private fun resolveOption(
        label: String,
        requested: String?,
        supported: List<String>,
        modelDefault: String,
        hostDefault: String,
        fallback: String,
        modelId: String,
        allowPixelSize: Boolean,
    ): String {
        val options = supported.filter { it.isNotBlank() }
        val raw = requested?.trim().orEmpty()
        if (raw.isNotEmpty()) {
            val matched = options.firstOrNull { it.equals(raw, ignoreCase = true) }
            if (matched != null) return matched
            if (allowPixelSize && PIXEL_SIZE.matches(raw)) return raw
            if (options.isNotEmpty()) {
                throw IllegalArgumentException(
                    "模型 $modelId 不支持$label“$raw”；可选值：${options.joinToString("、")}。"
                )
            }
            return raw
        }
        hostDefault.takeIf { it.isNotBlank() && (options.isEmpty() || options.any { o -> o.equals(it, true) }) }
            ?.let { value -> options.firstOrNull { it.equals(value, true) } ?: value }
            ?.let { return it }
        modelDefault.takeIf { it.isNotBlank() && (options.isEmpty() || options.any { o -> o.equals(it, true) }) }
            ?.let { value -> options.firstOrNull { it.equals(value, true) } ?: value }
            ?.let { return it }
        return options.firstOrNull() ?: fallback
    }

    private fun formatCatalog(catalog: RemoteMediaModelsResponse, host: MediaGenerationHost): String {
        if (catalog.models.isEmpty()) {
            throw IllegalStateException("网关暂未提供图片或视频生成模型，请确认服务端已配置生成渠道并已联网")
        }
        val images = catalog.models.filter { it.kind == "image" }
        val videos = catalog.models.filter { it.kind == "video" }
        return buildString {
            appendLine("网关可用的媒体生成模型：")
            appendLine("图片模型：")
            if (images.isEmpty()) {
                appendLine("- 暂无可用图片模型")
            } else {
                for (m in images) {
                    appendLine("- ${modelLine(m)}")
                }
            }
            appendLine("视频模型：")
            if (videos.isEmpty()) {
                appendLine("- 暂无可用视频模型")
            } else {
                for (m in videos) {
                    appendLine("- ${modelLine(m)}")
                }
            }
            val imageDefault = host.defaultsFor("image", catalog).model
                .ifBlank { catalog.defaultImageModel.ifBlank { "（目录首个）" } }
            val videoDefault = host.defaultsFor("video", catalog).model
                .ifBlank { catalog.defaultVideoModel.ifBlank { "（目录首个）" } }
            append("当前默认模型：图片=$imageDefault，视频=$videoDefault")
        }
    }

    private fun modelLine(m: RemoteMediaModel): String = buildString {
        append(m.id)
        if (m.provider.isNotBlank()) append("（${m.provider}）")
        if (m.aspectRatios.isNotEmpty()) append("｜宽高比：${m.aspectRatios.joinToString("、")}")
        if (m.sizes.isNotEmpty()) append("｜${if (m.kind == "video") "清晰度" else "画质"}：${m.sizes.joinToString("、")}")
        if (m.kind == "video") {
            val min = m.minSeconds.takeIf { it > 0 } ?: 4
            val max = m.maxSeconds.takeIf { it > 0 } ?: 12
            append("｜时长：${min}–${max} 秒")
        }
        val defaults = buildList {
            if (m.defaultAspectRatio.isNotBlank()) add(m.defaultAspectRatio)
            if (m.defaultSize.isNotBlank()) add(m.defaultSize)
        }
        if (defaults.isNotEmpty()) append("｜默认：${defaults.joinToString(" / ")}")
    }

    private val PIXEL_SIZE = Regex("^\\d{2,5}\\s*[xX×]\\s*\\d{2,5}$")
}