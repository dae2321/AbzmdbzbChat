package com.abzmdbzb.chat.core.tools

import com.abzmdbzb.chat.core.remote.RemoteMediaModelsResponse
import com.abzmdbzb.chat.model.ChatMedia

/** 生图/生视频工具使用的当前默认参数（来自客户端上次选择或网关默认模型）。 */
data class MediaGenerationDefaults(
    val model: String = "",
    val aspectRatio: String = "",
    val size: String = "",
    val seconds: Int = 0,
)

data class MediaImageToolRequest(
    val model: String,
    val prompt: String,
    val aspectRatio: String,
    val size: String,
)

data class MediaVideoToolRequest(
    val model: String,
    val prompt: String,
    val aspectRatio: String,
    val size: String,
    val seconds: Int,
)

/** 桌面端对话内媒体生成工具与 AppController 之间的桥接：模型只负责决定生成内容和参数，实际请求走网关媒体接口。 */
interface MediaGenerationHost {
    /** 返回网关可用生成模型目录；缓存为空时会向网关刷新。 */
    suspend fun mediaCatalog(): RemoteMediaModelsResponse

    /** 当前客户端保存的默认模型与参数（已按模型能力归一化）。 */
    fun defaultsFor(kind: String, catalog: RemoteMediaModelsResponse): MediaGenerationDefaults

    suspend fun generateImage(request: MediaImageToolRequest, onProgress: (progress: Int, status: String) -> Unit): List<ChatMedia>

    suspend fun generateVideo(request: MediaVideoToolRequest, onProgress: (progress: Int, status: String) -> Unit): ChatMedia

    /** 当前工具运行的进度提示（界面 ActiveToolBar 显示）。 */
    fun onToolProgress(status: String, progress: Int?) {}
}

expect fun platformMediaToolDefs(mediaHost: MediaGenerationHost): List<ToolDef>