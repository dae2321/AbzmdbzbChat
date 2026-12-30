package com.abzmdbzb.chat.model

import com.abzmdbzb.chat.core.model.newId
import com.abzmdbzb.chat.core.store.nowMillis
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

@Serializable
enum class Role {
    SYSTEM, USER, ASSISTANT, TOOL
}

/** 一次工具调用的完整信息（由模型返回，id 用于关联工具结果）。 */
@Serializable
data class ToolCallItem(
    val id: String = "",
    val name: String = "",
    val arguments: String = "{}",
)

@Serializable
data class UsageInfo(
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    val totalTokens: Int = 0,
    /** 输入中命中上游缓存的 token 数（OpenAI prompt_tokens_details.cached_tokens / Anthropic cache_read_input_tokens 等）；上游未返回时为 0。 */
    val cachedTokens: Int = 0,
    /** 推理 token 数（上游返回 reasoning_tokens / thoughtsTokenCount 时记录；上游未上报为 null，区别于 0）。 */
    val reasoningTokens: Int? = null,
    /** 写入缓存的 token 数（Anthropic cache_creation_input_tokens 等；上游未上报为 null）。 */
    val cacheWriteTokens: Int? = null,
)

/** 用户随消息附加的图片或文件（图片以 PNG base64 保存在对话中，供视觉模型与历史回看）。 */
@Serializable
data class ChatAttachment(
    val name: String,
    val mime: String = "",
    val size: Long = 0L,
    val path: String = "",
    /** image / text / audio / file */
    val kind: String = "file",
    val imageBase64: String = "",
    /** 音频附件 base64：原生支持音频输入的模型（如 omni 系列）会直接收到 input_audio，不走内置转写。 */
    val audioBase64: String = "",
    val videoBase64: String = "",
    val videoTargetModel: String = "",
)

/** 生成式媒体结果（图片 / 视频）：图片以 base64 内嵌，视频保留网关文件路径与上游兜底 URL。 */
@Serializable
data class ChatMedia(
    /** image / video */
    val kind: String = "image",
    /** 网关媒体文件路径（如 /api/media/files/xxx），下载需要网关令牌 */
    val fileUrl: String = "",
    /** 上游原始地址（兜底） */
    val url: String = "",
    /** 图片内嵌 base64，便于离线回看 */
    val base64: String = "",
    val mime: String = "image/png",
    val aspectRatio: String = "1:1",
    val durationSec: Int = 0,
    val prompt: String = "",
    val model: String = "",
    val provider: String = "",
)

@Serializable
data class ChatMessage(
    val id: String = newId("msg"),
    val role: Role,
    val content: String = "",
    val reasoning: String = "",
    val model: String = "",
    val createdAt: Long = nowMillis(),
    val error: String? = null,
    val usage: UsageInfo? = null,
    /** 助手消息：本轮模型发起的工具调用列表 */
    val toolCalls: List<ToolCallItem> = emptyList(),
    /** 工具消息：关联的调用 id、工具名、参数 JSON 与执行是否成功 */
    val toolCallId: String = "",
    val toolName: String = "",
    val toolArgs: String = "",
    val toolOk: Boolean = true,
    val toolReceipt: ToolReceipt? = null,
    /** 工具返回的内联图片（base64 PNG），仅在本次 Agent 运行的内存消息中保留，不写入对话历史 */
    @Transient
    val imagesBase64: List<String> = emptyList(),
    /** 工具执行产生的文件改动（diff 展示与撤销用） */
    val fileChanges: List<FileChange> = emptyList(),
    /** 工具执行耗时（毫秒） */
    val toolDurationMs: Long = 0L,
    /** 用户消息：粘贴/附加的图片与文件（用于界面展示和视觉模型输入） */
    val attachments: List<ChatAttachment> = emptyList(),
    /** 用户消息：附件合并生成的文本上下文（仅发送给模型，不在气泡里直接显示） */
    val attachmentContext: String = "",
    /** 用户消息：是否是在任务运行过程中注入的「引导」指令 */
    val guidance: Boolean = false,
    val runId: String = "",
    val stepId: String = "",
    val attachmentReference: String = "",
    val searchLinks: List<String> = emptyList(),
    val requestId: String = "",
    val attemptId: String = "",
    val attempts: Int = 0,
    val firstDeltaMs: Long? = null,
    /** 助手消息：生成的图片 / 视频结果 */
    val media: List<ChatMedia> = emptyList(),
    /** 媒体生成模式：用户消息记录本次请求 image/video，助手消息记录对应模式 */
    val mediaMode: String = "",
    val mediaAspectRatio: String = "",
    val mediaSize: String = "",
    val mediaSeconds: Int = 0,
    /** 助手消息：媒体生成状态 queued / in_progress / completed / failed / canceled */
    val mediaStatus: String = "",
    val mediaProgress: Int = 0,
    /** 助手消息：本次模型调用耗时（毫秒，0 表示旧数据或非文本生成未记录） */
    val generationDurationMs: Long = 0L,
    /** 仅生成过程中使用：本次模型调用开始时间戳（不持久化） */
    @Transient
    val generationStartedAtMs: Long = 0L,
)
