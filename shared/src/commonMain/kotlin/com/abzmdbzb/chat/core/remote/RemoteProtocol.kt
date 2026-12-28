package com.abzmdbzb.chat.core.remote

import com.abzmdbzb.chat.core.protocol.ToolSpec
import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.ToolCallItem
import com.abzmdbzb.chat.model.UsageInfo
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/** 远程网关 HTTP API 协议（服务端与客户端共用，JSON / NDJSON）。 */

@Serializable
data class RemoteToolSpec(
    val name: String,
    val description: String = "",
    val parameters: JsonObject = JsonObject(emptyMap()),
)

fun ToolSpec.toRemote(): RemoteToolSpec = RemoteToolSpec(name, description, parameters)

@Serializable
data class RemoteChatRequest(
    val model: String,
    val messages: List<ChatMessage>,
    val systemPrompt: String = "",
    val temperature: Float? = null,
    val tools: List<RemoteToolSpec> = emptyList(),
    val maxTokens: Int? = null,
    val reasoningEffort: String? = null,
    val reasoningBudget: Int? = null,
    val requestId: String = "",
    val runId: String = "",
    val stepId: String = "",
    val preferredModel: String = "",
    val supportsReplay: Boolean = false,
    val toolImages: Map<Int, List<String>> = emptyMap(),
    val resumeKey: String = "",
)

@Serializable
data class ReplayRequest(val requestId: String, val resumeKey: String, val afterSeq: Int)

@Serializable
data class RemoteDeltaEvent(
    val type: String = "delta",
    val seq: Int = 0,
    val requestId: String = "",
    val attemptId: String = "",
    val resumeKey: String = "",
    val content: String = "",
    val reasoning: String = "",
    val finishReason: String? = null,
    val usage: UsageInfo? = null,
)

@Serializable
data class RemoteDoneEvent(
    val type: String = "done",
    val seq: Int = 0,
    val requestId: String = "",
    val attemptId: String = "",
    val success: Boolean = false,
    val content: String = "",
    val reasoning: String = "",
    val finishReason: String? = null,
    val usage: UsageInfo? = null,
    val error: String? = null,
    val model: String = "",
    val providerName: String = "",
    val keyLabel: String = "",
    val attempts: Int = 0,
    val resumes: Int = 0,
    val elapsedMs: Long = 0,
    val toolCalls: List<ToolCallItem> = emptyList(),
)

/**
 * 单个模型的思考参数形态（来自上游 / 原网关逐模型元数据）：
 * - top_enum: 顶层 reasoning_effort，tiers 为该模型真实接受的档位；
 * - switch:   仅支持思考开关（chat_template_kwargs.enable_thinking）；
 * - always:   思考恒开，无可调参数；
 * - none:     不支持思考控制。
 */
@Serializable
data class RemoteModelReasoning(
    val supported: Boolean = false,
    val style: String = "none",
    val field: String = "",
    val tiers: List<String> = emptyList(),
    val canDisable: Boolean = false,
    /** tier_none（传 none 关闭）/ switch（关开关键）/ 空 */
    val disableMode: String = "",
    /** 无关闭档时，最低思考档位（仍会思考） */
    val offTier: String = "",
    val switchField: String = "",
    val budgetField: String = "",
    val budgetMax: Int = 0,
    val note: String = "",
    val adaptive: Boolean? = null,
)

@Serializable
data class RemoteModelInfo(
    val id: String,
    val provider: String = "",
    val contextLength: Int? = null,
    val maxOutputTokens: Int? = null,
    val reasoning: RemoteModelReasoning? = null,
    val tools: Boolean? = null,
    val vision: Boolean? = null,
    /** 上游声明的别名列表（请求别名时网关会解析为当前规范 ID） */
    val aliases: List<String> = emptyList(),
    val maxInputTokens: Int? = null,
    val nativeVideo: Boolean = false,
    val nativeAudio: Boolean? = null,
)

@Serializable
data class RemoteModelsResponse(
    val models: List<RemoteModelInfo> = emptyList(),
    val defaultModel: String = "",
    val serviceDefaults: Boolean = false,
    val readOnlyEmbeddingCatalog: Boolean = false,
)

/** 图片 / 视频生成模型信息（与对话模型分开展示、分开选择）。 */
@Serializable
data class RemoteMediaModel(
    val id: String,
    val provider: String = "",
    /** image 或 video */
    val kind: String = "image",
    val sizes: List<String> = emptyList(),
    val aspectRatios: List<String> = emptyList(),
    val minSeconds: Int = 0,
    val maxSeconds: Int = 0,
    val defaultSize: String = "",
    val defaultAspectRatio: String = "",
)

@Serializable
data class RemoteMediaModelsResponse(
    val models: List<RemoteMediaModel> = emptyList(),
    val defaultImageModel: String = "",
    val defaultVideoModel: String = "",
)

@Serializable
data class RemoteImageRequest(
    val model: String,
    val prompt: String,
    val aspectRatio: String = "1:1",
    val size: String = "1K",
    val n: Int = 1,
)

@Serializable
data class RemoteGeneratedImage(
    val id: String = "",
    /** 网关媒体文件接口路径（如 /api/media/files/xxx），需要携带网关令牌下载 */
    val fileUrl: String = "",
    /** 上游返回的原始 URL（可能过期，仅作兜底） */
    val url: String = "",
    val mime: String = "image/png",
)

@Serializable
data class RemoteImageResult(
    val success: Boolean = false,
    val model: String = "",
    val providerName: String = "",
    val images: List<RemoteGeneratedImage> = emptyList(),
    val error: String? = null,
    val elapsedMs: Long = 0,
)

@Serializable
data class RemoteVideoRequest(
    val model: String,
    val prompt: String,
    /** text / image；首版客户端使用 text 文生视频 */
    val mode: String = "text",
    val seconds: String = "5",
    val size: String = "720P",
    val aspectRatio: String = "16:9",
)

@Serializable
data class RemoteVideoTask(
    val id: String = "",
    /** queued / in_progress / completed / failed / canceled */
    val status: String = "queued",
    val progress: Int = 0,
    val url: String = "",
    /** 网关缓存后的视频文件接口路径 */
    val fileUrl: String = "",
    val error: String? = null,
    val model: String = "",
    val providerName: String = "",
    val elapsedSec: Double = 0.0,
    val createdAt: Long = 0,
)

/** 客户端调用网关 /api/embeddings 的结果（网关内部按 OpenAI 格式返回，这里做轻量封装）。 */
data class RemoteEmbeddingResult(
    val vectors: List<List<Float>> = emptyList(),
    val model: String = "",
    val provider: String = "",
)

@Serializable
data class RemoteHealth(
    val ok: Boolean = false,
    val name: String = "YunRuan Gateway",
    val version: String = "",
    val uptimeSec: Long = 0,
    val providers: Int = 0,
    val models: Int = 0,
    val error: String? = null,
    val ready: Boolean = true,
    val activeChats: Int = 0,
    val chatLimit: Int = 0,
    val modelStatus: String = "unknown",
    val recentRequests: Int = 0,
    val recentFailures: Int = 0,
    val recentCancellations: Int = 0,
    val firstDeltaP95Ms: Long? = null,
)

/** Auto 路由中 race 段的单个可编辑字段（布尔开关或数字）。 */
@Serializable
data class RemoteAutoRouteField(
    val key: String,
    val isBool: Boolean = false,
    val boolValue: Boolean = false,
    val numberText: String = "",
)

/** 网关 auto_route.json 的可编辑配置（由服务端从旧网关配置读取并热加载）。 */
@Serializable
data class RemoteAutoRouteInfo(
    val exists: Boolean = false,
    val mtimeMs: Long = 0,
    val error: String? = null,
    val preference: List<String> = emptyList(),
    val flagshipModels: List<String> = emptyList(),
    val fallbackModels: List<String> = emptyList(),
    val fallbackRace: Boolean = false,
    val specifiedModelFallback: Boolean = false,
    val raceFields: List<RemoteAutoRouteField> = emptyList(),
    val autoRouteEnabled: Boolean = true,
)

@Serializable
data class RemoteAutoRouteSaveRequest(
    val preference: List<String> = emptyList(),
    val flagshipModels: List<String> = emptyList(),
    val fallbackModels: List<String> = emptyList(),
    val fallbackRace: Boolean = false,
    val specifiedModelFallback: Boolean = false,
    val raceValues: Map<String, String> = emptyMap(),
    val raceBools: Map<String, Boolean> = emptyMap(),
)

@Serializable
data class RemoteProxyModelRoute(
    val modelId: String,
    val mode: String = "auto",
    val isDirect: Boolean = true,
    val nodeName: String = "",
    val latencyMs: Long = -1,
    val healthy: Boolean = true,
    val note: String = "",
    val updatedAt: Long = 0,
)

@Serializable
data class RemoteProxyStatus(
    val enabled: Boolean = false,
    val running: Boolean = false,
    val policyMode: String = "per_model",
    val subscriptionMasked: String = "",
    val hasSubscription: Boolean = false,
    val subscriptionIntervalSec: Int = 21600,
    val optimizeIntervalSec: Int = 1800,
    val directMaxLatencyMs: Long = 8000,
    val binaryPath: String = "",
    val nodeCount: Int = 0,
    val balancedNode: String = "",
    val balancedNodeLatencyMs: Long = -1,
    val runningTask: String = "",
    val lastOptimizeAt: Long = 0,
    val lastSubscriptionRefreshAt: Long = 0,
    val lastError: String = "",
    val overrides: Map<String, String> = emptyMap(),
    val manualNodes: Map<String, String> = emptyMap(),
    val nodes: List<String> = emptyList(),
    val assignments: List<RemoteProxyModelRoute> = emptyList(),
)

@Serializable
data class RemoteProxyConfigRequest(
    val enabled: Boolean? = null,
    val subscriptionUrl: String? = null,
    val policyMode: String? = null,
    val subscriptionIntervalSec: Int? = null,
    val optimizeIntervalSec: Int? = null,
    val directMaxLatencyMs: Long? = null,
)

@Serializable
data class RemoteProxyActionRequest(
    val action: String,
    val model: String = "",
    val mode: String = "",
    val node: String = "",
)

@Serializable
data class RemoteProxyActionResponse(
    val ok: Boolean = true,
    val message: String = "",
    val status: RemoteProxyStatus? = null,
)

@Serializable
data class RemoteAmdKeyUsage(
    val keyId: String = "",
    val label: String = "",
    val maskedKey: String = "",
    val enabled: Boolean = true,
    val ok: Boolean = false,
    val error: String = "",
    val rpmLimit: Int = 0,
    val dailyLimitUsd: Double = 0.0,
    val dailyUsedUsd: Double = 0.0,
    val dailyRemainingUsd: Double = 0.0,
    val resetAt: String = "",
    val resetEpoch: Long = 0,
    val resetTimezone: String = "",
    val todayRequests: Int = 0,
    val todayCostUsd: Double = 0.0,
    val creditsTier: String = "",
    val paidToday: Boolean = false,
)

/** AMD Radeon 每日额度汇总（来源：官方 /usage 接口）。 */
@Serializable
data class RemoteAmdUsage(
    val enabled: Boolean = false,
    val providerName: String = "",
    val keyCount: Int = 0,
    val okCount: Int = 0,
    val failedCount: Int = 0,
    val totalDailyLimitUsd: Double = 0.0,
    val totalDailyUsedUsd: Double = 0.0,
    val totalDailyRemainingUsd: Double = 0.0,
    val exhaustedCount: Int = 0,
    val nextResetAt: String = "",
    val nextResetEpoch: Long = 0,
    val lastResetAt: String = "",
    val resetTimezone: String = "",
    val lastUpdatedAt: Long = 0,
    val refreshing: Boolean = false,
    val error: String = "",
    val keys: List<RemoteAmdKeyUsage> = emptyList(),
)