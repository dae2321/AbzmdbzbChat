package com.abzmdbzb.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.abzmdbzb.chat.core.catalog.ModelValidator
import com.abzmdbzb.chat.core.chat.ContextWindow
import com.abzmdbzb.chat.core.chat.MobileChatPolicy
import com.abzmdbzb.chat.core.agent.AgentRunResult
import com.abzmdbzb.chat.core.agent.AgentRuntime
import com.abzmdbzb.chat.core.agent.AuxiliaryTask
import com.abzmdbzb.chat.core.agent.GoalEvaluator
import com.abzmdbzb.chat.core.agent.GoalVerdict
import com.abzmdbzb.chat.core.agent.SessionGoal
import com.abzmdbzb.chat.core.agent.SmallModelResolution
import com.abzmdbzb.chat.core.agent.SmallModelResolver
import com.abzmdbzb.chat.core.agent.StreamingReply
import com.abzmdbzb.chat.core.agent.SubagentHost
import com.abzmdbzb.chat.core.agent.SubagentPolicy
import com.abzmdbzb.chat.core.agent.SubagentRunInfo
import com.abzmdbzb.chat.core.agent.SubagentRunInput
import com.abzmdbzb.chat.core.agent.SubagentRunStatus
import com.abzmdbzb.chat.core.agent.SubagentRunner
import com.abzmdbzb.chat.core.agent.ToolRiskPolicy
import com.abzmdbzb.chat.core.agent.subagentToolDef
import com.abzmdbzb.chat.core.index.CodebaseHybridSearch
import com.abzmdbzb.chat.core.index.CodebaseIndexData
import com.abzmdbzb.chat.core.index.CodebaseIndexer
import com.abzmdbzb.chat.core.index.CodebaseIndexStore
import com.abzmdbzb.chat.core.index.codebaseSearchToolDef
import com.abzmdbzb.chat.core.remote.StreamPhase
import com.abzmdbzb.chat.core.remote.StreamProgress
import com.abzmdbzb.chat.core.model.AgentModelPolicy
import com.abzmdbzb.chat.core.agent.AgentSession
import com.abzmdbzb.chat.core.agent.InstructionsLoader
import com.abzmdbzb.chat.core.agent.LlmHistorySummarizer
import com.abzmdbzb.chat.core.engine.ChatBackend
import com.abzmdbzb.chat.core.memory.MemoryEntry
import com.abzmdbzb.chat.core.memory.SemanticHit
import com.abzmdbzb.chat.core.memory.SemanticIndex
import com.abzmdbzb.chat.core.memory.SemanticIndexData
import com.abzmdbzb.chat.core.memory.SemanticIndexStore
import com.abzmdbzb.chat.core.mcp.McpRuntime
import com.abzmdbzb.chat.core.mcp.createMcpRuntime
import com.abzmdbzb.chat.core.model.AgentAccessMode
import com.abzmdbzb.chat.core.model.AgentConfig
import com.abzmdbzb.chat.core.model.AppSettings
import com.abzmdbzb.chat.core.model.DEFAULT_AGENTS
import com.abzmdbzb.chat.core.model.DEFAULT_WORKSPACE_ID
import com.abzmdbzb.chat.core.model.DEFAULT_WORKSPACE_NAME
import com.abzmdbzb.chat.core.model.DirectProviderConfig
import com.abzmdbzb.chat.core.model.GatewayConfig
import com.abzmdbzb.chat.core.model.ProtocolType
import com.abzmdbzb.chat.core.model.WorkspaceConfig
import com.abzmdbzb.chat.core.model.directModelKey
import com.abzmdbzb.chat.core.model.ensureAgents
import com.abzmdbzb.chat.core.model.ensureWorkspaces
import com.abzmdbzb.chat.core.model.migrateLegacyDefaultWorkspace
import com.abzmdbzb.chat.core.model.parseDirectModelKey
import com.abzmdbzb.chat.core.model.resolveContextWindowTokens
import com.abzmdbzb.chat.core.model.workspaceNameFromPath
import com.abzmdbzb.chat.core.model.McpServerConfig
import com.abzmdbzb.chat.core.model.McpServerStatus
import com.abzmdbzb.chat.core.model.McpSyncResult
import com.abzmdbzb.chat.core.model.ModeConfig
import com.abzmdbzb.chat.core.model.ModeToolGroups
import com.abzmdbzb.chat.core.model.builtInModeConfigs
import com.abzmdbzb.chat.core.model.ensureModes
import com.abzmdbzb.chat.core.model.ModelGenerationSettings
import com.abzmdbzb.chat.core.model.generationFor
import com.abzmdbzb.chat.core.model.migrateLegacyGatewayUrl
import com.abzmdbzb.chat.core.model.withGenerationFor
import com.abzmdbzb.chat.core.remote.RemoteAutoRouteInfo
import com.abzmdbzb.chat.core.remote.RemoteAutoRouteSaveRequest
import com.abzmdbzb.chat.core.remote.RemoteImageRequest
import com.abzmdbzb.chat.core.remote.RemoteMediaModel
import com.abzmdbzb.chat.core.remote.RemoteMediaModelsResponse
import com.abzmdbzb.chat.core.remote.RemoteVideoRequest
import com.abzmdbzb.chat.core.skill.SkillCatalog
import com.abzmdbzb.chat.core.skill.SkillInfo
import com.abzmdbzb.chat.core.tools.SkillTools
import com.abzmdbzb.chat.core.model.newId
import com.abzmdbzb.chat.core.remote.DirectApiBackend
import com.abzmdbzb.chat.core.remote.PirtenBackend
import com.abzmdbzb.chat.model.PirtenSession
import com.abzmdbzb.chat.core.remote.RemoteHealth
import com.abzmdbzb.chat.core.remote.RemoteGatewayClient
import com.abzmdbzb.chat.core.remote.RemoteModelInfo
import com.abzmdbzb.chat.core.net.createHttpTransport
import com.abzmdbzb.chat.core.plugin.BuiltinPluginSkill
import com.abzmdbzb.chat.core.plugin.ExternalPluginHostBridge
import com.abzmdbzb.chat.core.plugin.ExternalPluginInfo
import com.abzmdbzb.chat.core.plugin.ExternalPluginManager
import com.abzmdbzb.chat.core.plugin.PluginManager
import com.abzmdbzb.chat.core.plugin.DESKTOP_HOST_SERVICE
import com.abzmdbzb.chat.core.plugin.DesktopHostService
import com.abzmdbzb.chat.core.plugin.SESSION_INSIGHTS_SERVICE
import com.abzmdbzb.chat.core.plugin.desktopHostPlugin
import com.abzmdbzb.chat.core.plugin.SessionInsightsService
import com.abzmdbzb.chat.core.plugin.sessionInsightsPlugin
import com.abzmdbzb.chat.core.plugin.PluginMarketEntry
import com.abzmdbzb.chat.core.plugin.PluginMarketIndex
import com.abzmdbzb.chat.core.plugin.PluginMarketplace
import com.abzmdbzb.chat.core.plugin.builtinCorePlugins
import com.abzmdbzb.chat.core.net.HttpRequest
import com.abzmdbzb.chat.core.update.AppUpdateInfo
import com.abzmdbzb.chat.core.update.AppUpdateManager
import com.abzmdbzb.chat.core.store.exitAppNow
import com.abzmdbzb.chat.core.store.installDownloadedUpdate
import com.abzmdbzb.chat.core.store.isInstalledDesktopApp
import com.abzmdbzb.chat.core.store.openDownloadedUpdate
import com.abzmdbzb.chat.core.store.openExternalUrl
import com.abzmdbzb.chat.core.store.platformDataDir
import com.abzmdbzb.chat.core.store.platformName
import com.abzmdbzb.chat.core.search.BingWebSearchClient
import com.abzmdbzb.chat.core.store.ConfigStore
import com.abzmdbzb.chat.core.store.ConversationStore
import com.abzmdbzb.chat.core.store.currentDateTimeText
import com.abzmdbzb.chat.core.store.defaultWorkspaceDir
import com.abzmdbzb.chat.core.store.legacyDefaultWorkspaceDir
import com.abzmdbzb.chat.core.store.fileExists
import com.abzmdbzb.chat.core.store.isDesktopPlatform
import com.abzmdbzb.chat.core.store.TrajectoryDraft
import com.abzmdbzb.chat.core.store.TrajectoryKind
import com.abzmdbzb.chat.core.store.TrajectoryStore
import com.abzmdbzb.chat.core.store.nowMillis
import com.abzmdbzb.chat.core.tools.AgentWorkspace
import com.abzmdbzb.chat.core.tools.BuiltinTools
import com.abzmdbzb.chat.core.tools.MediaGenerationDefaults
import com.abzmdbzb.chat.core.tools.MediaGenerationHost
import com.abzmdbzb.chat.core.tools.MediaImageToolRequest
import com.abzmdbzb.chat.core.tools.MediaVideoToolRequest
import com.abzmdbzb.chat.core.tools.ToolDef
import com.abzmdbzb.chat.core.tools.ToolOutput
import com.abzmdbzb.chat.core.tools.ToolRegistry
import com.abzmdbzb.chat.core.tools.platformToolDefs
import com.abzmdbzb.chat.core.tools.previewFileChange
import com.abzmdbzb.chat.core.tools.restoreFileChange
import com.abzmdbzb.chat.model.ApprovalDecision
import com.abzmdbzb.chat.model.ChatMedia
import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.Conversation
import com.abzmdbzb.chat.model.ConversationStoreData
import com.abzmdbzb.chat.model.ContextUsageSnapshot
import com.abzmdbzb.chat.model.FileChange
import com.abzmdbzb.chat.model.PlanStep
import com.abzmdbzb.chat.model.Role
import com.abzmdbzb.chat.model.ToolCallItem
import com.abzmdbzb.chat.model.ToolReceipt
import com.abzmdbzb.chat.model.ToolStatus
import com.abzmdbzb.chat.model.TaskRun
import com.abzmdbzb.chat.model.TaskStage
import com.abzmdbzb.chat.model.TaskEvent
import com.abzmdbzb.chat.model.currentRun
import com.abzmdbzb.chat.model.finishStage
import com.abzmdbzb.chat.model.interruptRun
import com.abzmdbzb.chat.core.store.readTextFile
import com.abzmdbzb.chat.model.UsageInfo
import com.abzmdbzb.chat.ui.ATTACHMENT_INLINE_LIMIT_CHARS
import com.abzmdbzb.chat.ui.AdminTabEntry
import com.abzmdbzb.chat.ui.PageRegistry
import com.abzmdbzb.chat.ui.PastedAttachment
import com.abzmdbzb.chat.ui.RootPage
import com.abzmdbzb.chat.ui.buildAttachmentContext
import com.abzmdbzb.chat.ui.builtinUiPlugins
import com.abzmdbzb.chat.ui.mediaCacheDir
import com.abzmdbzb.chat.ui.openLocalMedia
import com.abzmdbzb.chat.ui.saveMediaToDownloads
import com.abzmdbzb.chat.ui.toChatAttachment
import com.abzmdbzb.chat.ui.writeMediaCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.yield
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.io.encoding.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** 等待用户确认的工具调用（写文件 / 执行命令）。 */
data class PendingToolApproval(
    val id: String,
    val toolName: String,
    val description: String,
    val args: String,
    val diffPreview: FileChange? = null,
    val workspace: String = "",
    val model: String = "",
    val goal: String = "",
    val deferred: CompletableDeferred<ApprovalDecision>,
)

/** 正在执行的工具（界面用于显示实时进度）。 */
data class ActiveToolRun(
    val callId: String,
    val toolName: String,
    val args: String,
    val startedAt: Long,
    val status: String = "",
    val progress: Int? = null,
)

data class QueueTarget(
    val model: String,
    val endpoint: String,
    val workspace: WorkspaceConfig? = null,
    val agentId: String = "",
    val access: AgentAccessMode? = null,
    val exemptTools: Set<String> = emptySet(),
)

/** 生成过程中用户发送的消息，会按顺序排队，当前轮结束后自动发出。 */
data class QueuedOutgoingMessage(
    val id: String = newId("queued"),
    val conversationId: String,
    val text: String,
    val attachments: List<PastedAttachment> = emptyList(),
    val target: QueueTarget,
    /** 非空表示这是一条图片 / 视频生成请求（image / video） */
    val mediaMode: String = "",
    val mediaAspectRatio: String = "",
    val mediaSize: String = "",
    val mediaSeconds: Int = 0,
)

/** 语义搜索命中的一条历史对话片段。 */
data class SemanticSearchHit(
    val conversationId: String,
    val conversationTitle: String,
    val messageId: String,
    val role: String,
    val text: String,
    val createdAt: Long,
    val score: Float,
    val keywordMatch: Boolean = false,
)

internal fun Conversation.branchAt(messageId: String): Conversation? {
    val index = messages.indexOfFirst { it.id == messageId }
    val target = messages.getOrNull(index) ?: return null
    if (target.role !in setOf(Role.USER, Role.ASSISTANT) || target.toolCalls.isNotEmpty() ||
        target.error != null || target.generationStartedAtMs > 0L || target.mediaStatus in setOf("queued", "in_progress")) return null
    val history = messages.take(index + 1).map { message ->
        message.copy(
            id = newId("msg"), runId = "", stepId = "", requestId = "", attemptId = "",
            toolReceipt = null, fileChanges = emptyList(), generationStartedAtMs = 0L,
        )
    }
    return Conversation(title = title.take(60) + " · 分支", model = model,
        workspaceId = workspaceId, agentId = agentId, modeId = modeId, messages = history)
}

internal fun modeMcpConfigSignature(servers: List<McpServerConfig>): String =
    servers.filter { it.enabled }.joinToString("\u001e") { s ->
        listOf(
            s.id, s.name, s.transport.name, s.command,
            s.args.joinToString("\u001f"),
            s.env.toSortedMap().entries.joinToString("\u001f") { "${it.key}=${it.value}" },
            s.cwd, s.url, s.token, s.autoApprove.toString(),
        ).joinToString("\u001d")
    }

enum class SendResult { ACCEPTED, QUEUED, REJECTED }

enum class GatewayConnectionState { CHECKING, ONLINE, OFFLINE }

internal const val GATEWAY_NOT_SENT = "网关暂时不可用，请求未发送"

/** 跨对话记忆注入的最低余弦相似度；低于该值视为不相关，避免把无关历史塞进上下文。 */
private const val MEMORY_RECALL_MIN_SCORE = 0.42f
    private const val QUERY_INSTRUCTION_PREFIX =
        "Instruct: Given a web search query, retrieve relevant passages that answer the query\nQuery: "

/**
 * 全局状态控制器：配置、会话、生成任务。所有状态写操作都在 Compose 主线程协程里执行。
 * 底层能力来自 Cordis 微内核插件；对话通过远程网关或第三方 API 直连。
 */
const val PIRTEN_GEMINI_PROVIDER_ID: String = "pirten_gemini"

class AppController internal constructor(private val scope: CoroutineScope, val workspaceMode: Boolean) {
    constructor(scope: CoroutineScope) : this(scope, isDesktopPlatform)

    private val subagentTool: ToolDef by lazy { subagentToolDef { args -> executeSubagentTool(args) } }

    private val codebaseSearchTool: ToolDef by lazy {
        codebaseSearchToolDef { q, p, l -> runBlocking { performCodebaseSearch(q, p, l, null) } }
    }

    val pluginManager = PluginManager(
        builtinCorePlugins(
            includeTools = workspaceMode,
            supplementSearch = { config.settings.duckDuckGoEnabled },
            mediaGenerationHost = if (workspaceMode) ControllerMediaGenerationHost() else null,
            extraTools = if (workspaceMode) listOf(subagentTool, codebaseSearchTool) else emptyList(),
        ) + builtinUiPlugins() + listOf(sessionInsightsPlugin())
    )

    private val fallbackConfigStore by lazy { ConfigStore() }
    private val fallbackConversationStore by lazy { ConversationStore() }
    private val gatewayHttp = createHttpTransport()
    private val remoteGateway = RemoteGatewayClient(gatewayHttp)
    private val builtInModels = RemoteGatewayClient(gatewayHttp, serviceDefaults = true)
    private val directApiBackend = DirectApiBackend(createHttpTransport())
    internal var pirtenBackend: PirtenBackend? = null
    private val pirtenKeys = androidx.compose.runtime.mutableStateMapOf<String, String>()
    private var currentPirtenGeminiKey: String = ""
    private val pirtenGeminiBackend = com.abzmdbzb.chat.core.remote.PirtenGeminiBackend(createHttpTransport()) {
        currentPirtenGeminiKey
    }
    val pirtenActive: Boolean get() = store.activeId.startsWith("pirten_")
    val pirtenConnected: Boolean get() = pirtenActive && store.activeId in pirtenKeys
    /** 当前是否为 GPT（OpenAI 分组）的 Codex CLI 会话；Gemini 会话走客户端自己的 Gemini 原生接口。 */
    val pirtenCodexActive: Boolean
        get() = pirtenActive && (activeConversation().pirten?.channel ?: "openai") == "openai"

    fun pirtenStoredKey(): String = pirtenKeys[store.activeId].orEmpty()

    fun openPirten(key: String, create: Boolean, channel: String = "openai", model: String = "", effort: String = "auto") {
        val cleanKey = key.trim()
        if (!workspaceMode || cleanKey.isBlank() || cleanKey.any { it.isWhitespace() }) {
            notice = "请在桌面端填写有效的 Pirten 分组密钥"
            return
        }
        val isGemini = channel == "gemini"
        val chosenModel = model.trim().ifBlank {
            if (isGemini) PirtenBackend.GEMINI_DEFAULT_MODEL else PirtenBackend.MODEL
        }
        val convModel = if (isGemini) directModelKey(PIRTEN_GEMINI_PROVIDER_ID, chosenModel) else chosenModel
        // 切换了渠道或请求新建会话时，新建对应渠道的独立会话，避免 Codex 线程与 Gemini 历史混用
        val needNew = create || !pirtenActive || (activeConversation().pirten?.channel ?: "openai") != channel
        val conv = if (needNew) emptyConversation(activeWorkspaceId(), convModel).copy(
            id = newId("pirten"), model = convModel, title = if (isGemini) "Pirten · Gemini" else "Pirten 编程",
            pirten = PirtenSession(activeWorkspace().path.trim(), channel = channel, model = chosenModel, effort = effort),
        ) else {
            val current = activeConversation()
            current.copy(
                model = convModel,
                pirten = (current.pirten ?: PirtenSession(activeWorkspace().path.trim(), channel = channel, model = chosenModel))
                    .copy(channel = channel, model = chosenModel, effort = effort),
            )
        }
        if (conv.pirten?.directory.isNullOrBlank()) {
            notice = "请先选择可公开的个人项目目录"
            return
        }
        val list = if (needNew) listOf(conv) + store.conversations else store.conversations.map { if (it.id == conv.id) conv else it }
        val next = store.copy(conversations = list, activeId = conv.id)
        if (conversationStore.save(next).isFailure) {
            notice = "无法保存 Pirten 新会话"
            return
        }
        store = next
        pirtenKeys[conv.id] = cleanKey
        currentPirtenGeminiKey = cleanKey
        notice = null
    }

    /** 在 Pirten 会话内切换渠道内模型（GPT 渠道切换 Codex 模型，Gemini 渠道切换原生接口模型）。 */
    fun choosePirtenModel(modelId: String) {
        if (!pirtenActive || modelId.isBlank()) return
        val conv = activeConversation()
        val ps = conv.pirten ?: return
        val chosen = modelId.trim()
        val convModel = if (ps.channel == "gemini") directModelKey(PIRTEN_GEMINI_PROVIDER_ID, chosen) else chosen
        val updated = conv.copy(model = convModel, pirten = ps.copy(model = chosen), updatedAt = nowMillis())
        val next = store.copy(conversations = store.conversations.map { if (it.id == conv.id) updated else it })
        if (conversationStore.save(next).isSuccess) store = next
        ticker++
    }

    /** Codex 会话设置思考档位：下一轮 turn/start 直接传给 CLI。 */
    fun choosePirtenEffort(effort: String) {
        if (!pirtenCodexActive) return
        val conv = activeConversation()
        val ps = conv.pirten ?: return
        val updated = conv.copy(pirten = ps.copy(effort = effort), updatedAt = nowMillis())
        val next = store.copy(conversations = store.conversations.map { if (it.id == conv.id) updated else it })
        if (conversationStore.save(next).isSuccess) store = next
    }

    fun disconnectPirten() {
        if (!pirtenActive) return
        pirtenKeys.remove(store.activeId)
        currentPirtenGeminiKey = ""
        if (generatingConversationId == store.activeId) stopGeneration()
        notice = "已移除本会话的临时密钥"
    }
    private val webSearchClient = BingWebSearchClient(createHttpTransport())
    private val pluginHttp = createHttpTransport()
    private val pluginMarketplace = PluginMarketplace(pluginHttp)
    private val appUpdateManager = AppUpdateManager(createHttpTransport())
    private val externalPluginBridge = object : ExternalPluginHostBridge {
        override val platform: String get() = platformName()
        override val appVersion: String get() = APP_VERSION_NAME
        override fun currentConfigJson(): String = Json.encodeToString(GatewayConfig.serializer(), config)
        override fun applyConfigJson(json: String): Boolean = runCatching {
            val parsed = Json { ignoreUnknownKeys = true }.decodeFromString(GatewayConfig.serializer(), json)
            updateConfig(parsed)
            true
        }.getOrDefault(false)
        override fun notify(message: String) { notice = message }
        override fun openSettings(tab: String) {
            settingsTab = tab.ifBlank { "plugins" }
            settingsOpen = true
        }
        override fun requestCheckUpdate() { checkForUpdates(silent = false) }
        override fun requestInstallUpdate() { downloadUpdate() }
    }
    val externalPlugins: ExternalPluginManager by lazy { ExternalPluginManager(externalPluginBridge) }
    private var externalPluginsStarted = false

    var pluginMarket by mutableStateOf<PluginMarketIndex?>(null)
        private set
    var pluginMarketLoading by mutableStateOf(false)
        private set
    var pluginMarketError by mutableStateOf<String?>(null)
    var pluginMarketMessage by mutableStateOf<String?>(null)
    var pluginBusyId by mutableStateOf<String?>(null)
        private set
    private var pluginMarketJob: Job? = null

    var updateInfo by mutableStateOf<AppUpdateInfo?>(null)
        private set
    var updateChecking by mutableStateOf(false)
        private set
    var updateDownloading by mutableStateOf(false)
        private set
    var updateDismissed by mutableStateOf(false)
    var updateError by mutableStateOf<String?>(null)
    var updateMessage by mutableStateOf<String?>(null)
    var updateDownloadedPath by mutableStateOf<String?>(null)
        private set
    var updateRestarting by mutableStateOf(false)
        private set
    private var updateJob: Job? = null

    private val configStore get() = pluginManager.storage?.configStore ?: fallbackConfigStore
    private val conversationStore get() = pluginManager.storage?.conversationStore ?: fallbackConversationStore

    var gatewayState by mutableStateOf(GatewayConnectionState.CHECKING)
        private set
    var gatewayHealth by mutableStateOf<RemoteHealth?>(null)
        private set
    var gatewayError by mutableStateOf<String?>(null)
        private set
    private var catalog by mutableStateOf(ClientModelCatalog())
    /** 网关上游实际可用的嵌入模型（由网关 /api/embedding-models 提供，旧网关为空）。 */
    var embeddingModels by mutableStateOf<List<String>>(emptyList())
        private set
    val remoteModels get() = catalog.models
    val serviceDefaultModel get() = catalog.defaultModel
    var mediaModels by mutableStateOf<List<RemoteMediaModel>>(emptyList())
        private set
    var defaultImageModel by mutableStateOf("")
        private set
    var defaultVideoModel by mutableStateOf("")
        private set
    /** 输入框模式：chat 对话 / image 图片生成 / video 视频生成 */
    var composerMode by mutableStateOf("chat")
        private set
    var gatewayRefreshing by mutableStateOf(false)
        private set
    private var embeddingCatalogJob: Job? = null
    private var gatewayRefreshJob: Job? = null

    var autoRouteInfo by mutableStateOf<RemoteAutoRouteInfo?>(null)
        private set
    var autoRouteLoading by mutableStateOf(false)
        private set
    var autoRouteSaving by mutableStateOf(false)
        private set
    var autoRouteMessage by mutableStateOf<String?>(null)
    var autoRouteMessageOk by mutableStateOf<Boolean?>(null)
    private var autoRouteJob: Job? = null

    var config by mutableStateOf(loadConfig())
        private set
    /** 尚未发送的新对话草稿：只存在于内存和当前输入框，不写入会话列表。 */
    private var draftConversation by mutableStateOf<Conversation?>(null)
    var store by mutableStateOf(initStore())
        private set
    var selectedModel by mutableStateOf(config.defaultModel)
        private set
    var settingsOpen by mutableStateOf(false)
    var settingsTab by mutableStateOf("connection")
    /** 设置页「模式管理」当前聚焦的模式 ID（由会话/模式入口跳转时设置） */
    var settingsModeId by mutableStateOf("")
    internal var generationStatus by mutableStateOf("")
        private set
    /** 最近一次模型请求的上下文构成（用于桌面端上下文用量面板）。 */
    /** 仅追加会话轨迹日志（独立 JSONL，不改 Conversation 存储格式）。 */
    val trajectoryStore = TrajectoryStore()

    private fun trajectorySink(convId: String): (TrajectoryDraft) -> Unit = { draft ->
        runCatching { trajectoryStore.append(convId, draft) }
    }

    private val usageByConversation = androidx.compose.runtime.mutableStateMapOf<String, ContextUsageSnapshot>()
    val contextUsage: ContextUsageSnapshot? get() = contextUsageFor(store.activeId)

    /**
     * 当前会话上下文用量：优先用本轮采集的上游用量；重启或切回历史会话导致内存快照缺失时，
     * 用最后一条带 usage 的助手消息 + 会话消息字符估算兜底，避免圆环与面板显示「暂无数据」或 0。
     */
    fun contextUsageFor(conversationId: String): ContextUsageSnapshot? {
        val id = conversationId.ifBlank { store.activeId }
        val cached = usageByConversation[id]
        val conv = store.conversations.firstOrNull { it.id == id } ?: return cached
        val limit = contextWindowLimitFor(conv)
        if (cached != null && cached.totalTokens > 0) {
            return if (cached.limitTokens > 0 || limit <= 0) cached else cached.copy(limitTokens = limit)
        }
        val sysChars = config.settings.systemPrompt.length +
            conv.messages.filter { it.role == Role.SYSTEM }.sumOf { it.content.length }
        val msgChars = conv.messages.filter { it.role != Role.SYSTEM }.sumOf {
            it.content.length + it.reasoning.length + it.attachmentContext.length +
                it.toolCalls.sumOf { call -> call.arguments.length }
        }
        val estimate = ContextUsageSnapshot.fromChars(
            systemPromptChars = sysChars,
            messagesChars = msgChars,
            limitTokens = limit,
            model = conv.model,
        )
        val lastUsage = conv.messages.lastOrNull { it.role == Role.ASSISTANT && (it.usage?.promptTokens ?: 0) > 0 }?.usage
        return if (lastUsage != null) {
            estimate.withReported(lastUsage.promptTokens).copy(cachedPromptTokens = lastUsage.cachedTokens)
        } else {
            estimate
        }
    }

    /** 当前会话生效的上下文窗口上限（用户配置与模型元数据取小，未配置时取模型上限；未知为 0）。 */
    fun contextWindowLimitFor(conv: Conversation): Int {
        val model = conv.model.ifBlank { activeChatModel }
        val meta = modelInfo(model)
        return resolveContextWindowTokens(config.settings.generationFor(model).contextWindowTokens, meta?.contextLength)
            .takeIf { it > 0 } ?: meta?.contextLength ?: 0
    }

    /** 设置或清除会话目标（OpenChamber Session Goals）；留空即清除。 */
    fun setSessionGoal(convId: String, description: String, maxRounds: Int = 5) {
        val conv = store.conversations.firstOrNull { it.id == convId } ?: return
        val goal = description.trim()
        admitConversation(
            conv.copy(goal = goal, goalRounds = 0, goalMaxRounds = if (goal.isNotEmpty()) maxRounds.coerceIn(1, 10) else 0),
            activate = false,
        )
        ticker++
    }

    fun clearSessionGoal(convId: String) = setSessionGoal(convId, "")

    private fun updateGoalRound(convId: String, round: Int) {
        val conv = store.conversations.firstOrNull { it.id == convId } ?: return
        admitConversation(conv.copy(goalRounds = round), activate = false)
    }

    /** 用轻量模型按真实工具证据判定目标是否达成或阻塞；不可用时按达成处理，避免无限续跑。 */
    private suspend fun evaluateSessionGoal(
        goal: SessionGoal,
        history: List<ChatMessage>,
        sessionModel: String,
    ): GoalVerdict {
        val target = resolveSmallModelTarget(sessionModel, task = AuxiliaryTask.REVIEW) ?: return GoalVerdict.DONE
        val evidence = history.takeLast(8).joinToString("\n") { m ->
            val body = when (m.role) {
                Role.TOOL -> "工具 ${m.toolName}（${if (m.toolOk) "成功" else "失败"}）：${m.content.take(600)}"
                Role.ASSISTANT -> "助手：${m.content.take(400)}"
                Role.USER -> "用户：${m.content.take(200)}"
                else -> return@joinToString ""
            }
            body.replace('\n', ' ')
        }
        val prompt = buildString {
            append("目标：").append(goal.description).append('\n')
            append("已完成的第 ${goal.maxRounds} 轮上限内，请只根据下面真实工具证据判断目标是否达成或明确阻塞。\n")
            append("证据：\n").append(evidence).append('\n')
            append("只输出严格 JSON：{\"done\":true|false,\"blocked\":true|false}，不要解释。")
        }
        val text = withTimeoutOrNull(15_000L) {
            target.first.chat(
                config = config,
                model = target.second,
                messages = listOf(ChatMessage(role = Role.USER, content = prompt)),
                systemPrompt = "你是会话目标审查员，只依据真实工具结果判定，不臆测未验证的进度。",
                temperature = 0f,
                maxTokens = 64,
            ).content
        }.orEmpty()
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return GoalVerdict.DONE
        val obj = runCatching {
            kotlinx.serialization.json.Json.parseToJsonElement(text.substring(start, end + 1)).jsonObject
        }.getOrNull() ?: return GoalVerdict.DONE
        val blocked = obj["blocked"]?.jsonPrimitive?.booleanOrNull == true
        if (blocked) return GoalVerdict.BLOCKED
        val done = obj["done"]?.jsonPrimitive?.booleanOrNull == true
        return if (done) GoalVerdict.DONE else GoalVerdict.CONTINUE
    }

    /** 桌面入口注入受控桌面服务；可在插件设置中启停，未注入时返回 null。 */
    fun attachDesktopHost(service: DesktopHostService) {
        pluginManager.register(desktopHostPlugin(service))
    }

    fun desktopHostService(): DesktopHostService? =
        ticker.let { pluginManager.kernel.root.get(DESKTOP_HOST_SERVICE) as? DesktopHostService }

    /** 「会话洞察」原生插件提供的服务；插件停用或服务未挂载时返回 null（读取 ticker 以订阅启停变化）。 */
    fun sessionInsightsService(): SessionInsightsService? = ticker.let {
        pluginManager.kernel.root.get(SESSION_INSIGHTS_SERVICE) as? SessionInsightsService
    }
    internal var stopping by mutableStateOf(false)
        private set
    private val streamProgress = StreamProgress { phase ->
        generationStatus = when (phase) {
            StreamPhase.CONNECTING -> "正在连接网关"
            StreamPhase.WAITING -> "等待模型首段"
            StreamPhase.RESUMING -> "连接中断，正在续传"
            StreamPhase.RECEIVING -> "正在接收回复"
        }
    }
    var generatingConversationId by mutableStateOf<String?>(null)
        private set
    var generatingMessageId by mutableStateOf<String?>(null)
        private set
    /** 当前生成任务开始时间戳（用于任务概览里的用时展示；无任务时为 0）。 */
    var generationStartedAtMs by mutableStateOf(0L)
        private set
    var notice by mutableStateOf(conversationStore.loadError)
    var ticker by mutableStateOf(0)
        private set
    var pendingApproval by mutableStateOf<PendingToolApproval?>(null)
        private set
    var activeTools by mutableStateOf<List<ActiveToolRun>>(emptyList())
        private set
    /** 正在排队的消息（生成中发送的消息会进入队列，当前轮结束后自动继续发送） */
    var queuedMessages by mutableStateOf<List<QueuedOutgoingMessage>>(emptyList())
        private set
    /** 当前正在运行的桌面端 Agent 是否支持运行中「引导」 */
    var guidanceAvailable by mutableStateOf(false)
        private set
    var queuePaused by mutableStateOf(false)
        private set
    private val drafts = mutableMapOf<String, com.abzmdbzb.chat.ui.ConversationDraft>()
    internal fun draftFor(conversationId: String) = drafts.getOrPut(conversationId) { com.abzmdbzb.chat.ui.ConversationDraft() }
    private var activeAgentSession: ChatAgentSession? = null
    private var chatJob: Job? = null
    private var activeVideoTaskId: String? = null
    private val checkedFirstAdmitForRun = java.util.Collections.synchronizedSet(HashSet<String>())

    fun queuedMessagesFor(conversationId: String): List<QueuedOutgoingMessage> =
        queuedMessages.filter { it.conversationId == conversationId }

    fun pauseQueue() {
        if (queuedMessages.isNotEmpty()) queuePaused = true
    }

    fun editQueuedMessage(id: String, text: String) {
        queuedMessages = queuedMessages.map {
            if (it.id == id && text.isNotBlank()) it.copy(text = text) else it
        }
    }

    fun prioritizeQueuedMessage(id: String) {
        val item = queuedMessages.firstOrNull { it.id == id } ?: return
        val first = queuedMessages.indexOfFirst { it.conversationId == item.conversationId }
        queuedMessages = queuedMessages.toMutableList().apply { remove(item); add(first, item) }
    }

    fun removeQueuedMessage(id: String) {
        queuedMessages = queuedMessages.filterNot { it.id == id }
        if (queuedMessages.isEmpty()) queuePaused = false
    }

    fun clearQueuedMessages(conversationId: String) {
        queuedMessages = queuedMessages.filterNot { it.conversationId == conversationId }
        if (queuedMessages.isEmpty()) queuePaused = false
    }

    // 本地语义记忆与搜索（使用网关嵌入模型，本地保存向量索引）
    private val semanticIndexStore by lazy { SemanticIndexStore() }
    private var memoryEntries: List<MemoryEntry> = emptyList()
    private var memoryLoaded = false
    private var memoryIndexJob: Job? = null
    private val titleJobs = mutableMapOf<String, Job>()
    private val manualTitleConvIds = mutableSetOf<String>()
    private val autoTitleConvIds = mutableSetOf<String>()
    private val pendingMemoryIndexConvIds = LinkedHashSet<String>()
    private var initialMemoryScanStarted = false
    private val queryEmbeddingCache = LinkedHashMap<String, FloatArray>()
    private val attachmentVectorCache = LinkedHashMap<String, FloatArray>()

    var searchOpen by mutableStateOf(false)
    var semanticSearchQuery by mutableStateOf("")
        private set
    var semanticSearchResults by mutableStateOf<List<SemanticSearchHit>>(emptyList())
        private set
    var semanticSearching by mutableStateOf(false)
        private set
    var semanticSearchFallback by mutableStateOf(false)
        private set
    var semanticSearchError by mutableStateOf<String?>(null)
        private set
    private var semanticSearchJob: Job? = null
    var memoryIndexCount by mutableStateOf(0)
        private set
    var memoryIndexing by mutableStateOf(false)
        private set

    // MCP 运行时与状态（桌面端生效）
    private val mcpRuntime: McpRuntime by lazy { createMcpRuntime() }
    private var mcpRegisteredTools: List<String> = emptyList()
    private var mcpRefreshJob: Job? = null
    private var mcpGeneration = 0
    var mcpStatuses by mutableStateOf<Map<String, McpServerStatus>>(emptyMap())
        private set
    var mcpSyncing by mutableStateOf(false)
        private set

    private data class ModeMcpState(
        val modeId: String,
        val runtime: McpRuntime,
        var signature: String = "",
        var tools: List<ToolDef> = emptyList(),
        var statuses: Map<String, McpServerStatus> = emptyMap(),
        var errors: List<String> = emptyList(),
    )

    internal data class ModeToolScope(
        val mode: ModeConfig,
        val tools: List<ToolDef>,
        val registry: ToolRegistry,
        val skills: List<SkillInfo>,
        val skillRoots: List<String>,
        val mcpErrors: List<String> = emptyList(),
    )

    private val modeMcpLock = Any()
    private val modeMcpStates = HashMap<String, ModeMcpState>()

    private fun loadConfig(): GatewayConfig {
        val loaded = configStore.load()
        val migrated = loaded.settings.migrateLegacyGatewayUrl()
        val withModes = ensureModes(migrated)
        val settings = if (workspaceMode) {
            val fallback = defaultWorkspaceDir()
            ensureAgents(ensureWorkspaces(withModes.migrateLegacyDefaultWorkspace(legacyDefaultWorkspaceDir(), fallback), fallback))
        } else withModes
        if (settings == loaded.settings) return loaded
        val updated = loaded.copy(settings = settings)
        configStore.save(updated)
        return updated
    }

    private fun initStore(): ConversationStoreData {
        val loaded = conversationStore.load()
        if (loaded.conversations.isNotEmpty()) {
            val recovered = loaded.copy(
                activeId = loaded.activeId.takeIf { id -> loaded.conversations.any { it.id == id } }
                    ?: loaded.conversations.first().id,
                conversations = loaded.conversations.map { conv ->
                    val task = conv.currentRun()
                    val last = conv.messages.lastOrNull()
                    when {
                        task?.stage?.active == true -> conv.interruptRun(TaskStage.INTERRUPTED, "上次运行意外中断")
                        task != null || last == null || last.role != Role.ASSISTANT || last.error != null -> conv
                        last.mediaMode.isNotBlank() && last.media.isEmpty() && last.mediaStatus in setOf("queued", "in_progress") ->
                            conv.copy(messages = conv.messages.dropLast(1) + last.copy(
                                mediaStatus = "failed", error = "生成进度已中断，服务端可能仍在处理。重试前请先核对结果。",
                            ))
                        last.runId.isNotBlank() && last.content.isBlank() && last.reasoning.isBlank() &&
                            last.toolCalls.isEmpty() && last.mediaMode.isBlank() && last.generationDurationMs == 0L &&
                            conv.messages.getOrNull(conv.messages.lastIndex - 1)?.let {
                                it.role == Role.USER && it.runId == last.runId
                            } == true -> conv.copy(messages = conv.messages.dropLast(1) +
                                last.copy(error = "上次回复已中断，原消息和附件已保留。"))
                        else -> conv
                    }
                },
            )
            if (recovered != loaded) conversationStore.save(recovered)
            else if (loaded.conversations.any { c -> c.messages.any { m ->
                m.media.any { it.base64.length > com.abzmdbzb.chat.core.store.ImageBlobs.MIN_EXTERNALIZE_CHARS } || m.attachments.any { maxOf(it.imageBase64.length, it.videoBase64.length, it.audioBase64.length) >= com.abzmdbzb.chat.core.store.ImageBlobs.MIN_EXTERNALIZE_CHARS }
            } }) {
                // 首次加载到旧版内嵌大图的会话：立即做一次外置迁移落盘（内存本轮保持原引用兼容调用方，重启后即变轻）
                conversationStore.save(recovered)
            }
            return recovered
        }
        val c = emptyConversation(activeWorkspaceId(), config.defaultModel)
        draftConversation = c
        return ConversationStoreData(conversations = emptyList(), activeId = c.id)
    }

    // ------------------------------------------------------------------
    // 配置 / 模型
    // ------------------------------------------------------------------

    fun updateConfig(newConfig: GatewayConfig) {
        val oldSettings = config.settings
        val selectionChanged = config.defaultModel != newConfig.defaultModel
        val mcpChanged = config.mcpServers != newConfig.mcpServers
        config = newConfig
        if (oldSettings.agentAccessMode != newConfig.settings.agentAccessMode ||
            oldSettings.agentEnabled != newConfig.settings.agentEnabled ||
            oldSettings.alwaysAllowTools.any { it !in newConfig.settings.alwaysAllowTools } ||
            oldSettings.workspaces.any { old -> newConfig.settings.workspaces.none { it.id == old.id && it.path == old.path } }
        ) rejectPendingApproval()
        configStore.save(newConfig)
        syncWorkspace(newConfig)
        if (selectionChanged) selectedModel = catalog.selection(newConfig)
        if (oldSettings.gatewayUrl != newConfig.settings.gatewayUrl || oldSettings.gatewayToken != newConfig.settings.gatewayToken) {
            catalog = ClientModelCatalog()
            gatewayHealth = null
            selectedModel = catalog.selection(newConfig)
            applyMediaCatalog(RemoteMediaModelsResponse())
            refreshGateway()
        }
        if (indexScope(oldSettings) != indexScope()) {
            memoryIndexJob?.cancel()
            memoryIndexJob = null
            pendingMemoryIndexConvIds.clear()
            initialMemoryScanStarted = false
            maybeIndexRecentConversations()
        }
        if (oldSettings.semanticMemoryEnabled != newConfig.settings.semanticMemoryEnabled) {
            if (newConfig.settings.semanticMemoryEnabled) maybeIndexRecentConversations()
            else {
                memoryIndexJob?.cancel()
                memoryIndexJob = null
                pendingMemoryIndexConvIds.clear()
                initialMemoryScanStarted = false
            }
        }
        ticker++
        if (mcpChanged) refreshMcpServers()
        if (externalPluginsStarted && oldSettings != newConfig.settings && !externalPlugins.isMutatingHost()) {
            externalPlugins.dispatch("settings:changed", externalPluginBridge.currentConfigJson())
        }
    }

    private fun syncWorkspace(cfg: GatewayConfig) {
        if (!workspaceMode) return
        AgentWorkspace.root = cfg.settings.workspaceDir.trim().ifBlank { defaultWorkspaceDir() }
        AgentWorkspace.extraSkillsDir = cfg.settings.skillsDir.trim()
    }

    fun effectiveWorkspaceDir(): String = AgentWorkspace.root.ifBlank { defaultWorkspaceDir() }

    private fun rejectPendingApproval() {
        pendingApproval?.let { resolveApproval(ApprovalDecision.REJECT, it.id) }
    }

    fun resolveApproval(decision: ApprovalDecision, approvalId: String) {
        val pending = pendingApproval?.takeIf { it.id == approvalId } ?: return
        pendingApproval = null
        pending.deferred.complete(decision)
    }

    fun clearAlwaysAllowedTools() {
        val list = config.settings.alwaysAllowTools
        if (list.isEmpty()) return
        updateSettings(config.settings.copy(alwaysAllowTools = emptyList()))
        notice = "已清除始终允许的工具（${list.size} 个）"
    }

    fun clearConversationApprovedTools(convId: String = activeConversation().id) {
        val conv = store.conversations.firstOrNull { it.id == convId } ?: return
        if (conv.approvedTools.isEmpty()) return
        val updated = conv.copy(approvedTools = emptyList())
        store = store.copy(conversations = store.conversations.map { if (it.id == convId) updated else it })
        conversationStore.save(store)
        notice = "已清除本对话允许的工具（${conv.approvedTools.size} 个）"
    }

    /** 撤销某条工具消息产生的全部文件改动；文件在改动后又被修改时拒绝覆盖并提示。 */
    fun rollbackMessageChanges(convId: String, msgId: String, filePath: String? = null) {
        val conv = store.conversations.firstOrNull { it.id == convId } ?: return
        val msg = conv.messages.firstOrNull { it.id == msgId } ?: return
        if (msg.fileChanges.none { !it.undone && (filePath == null || it.filePath == filePath) }) return
        if (filePath != null && (conv.currentRun()?.id != msg.runId || conv.messages.lastOrNull { message ->
                message.fileChanges.any { it.filePath == filePath && !it.undone }
            }?.id != msgId)) {
            notice = "任务或文件改动已更新，请重新审阅。"
            return
        }
        if (generatingConversationId != null || conversationStore.loadError != null) {
            notice = "请在任务停止、会话可保存时再撤销。"
            return
        }
        conversationStore.save(store).onFailure {
            notice = "会话记录已变化或无法保存，未撤销。请先核对当前状态。"
            return
        }
        val workspace = workspaceFor(conv).path.ifBlank { effectiveWorkspaceDir() }
        val failures = mutableListOf<String>()
        val undonePaths = mutableListOf<String>()
        val updatedChanges = msg.fileChanges.map { change ->
            if (change.undone || filePath != null && change.filePath != filePath) change
            else restoreFileChange(change, workspace).fold(
                onSuccess = { undonePaths.add(change.path); change.copy(undone = true) },
                onFailure = { e -> failures.add(e.message ?: "撤销 ${change.path} 失败"); change },
            )
        }
        if (undonePaths.isNotEmpty()) {
            val now = nowMillis()
            val updated = conv.copy(
                messages = conv.messages.map { if (it.id == msgId) it.copy(fileChanges = updatedChanges) else it },
                runs = conv.runs.map { run ->
                    if (run.id != msg.runId) run else {
                        val stage = if (run.stage in setOf(TaskStage.CHECK_PASSED, TaskStage.CHECK_FAILED, TaskStage.ANSWERED)) {
                            TaskStage.UNVERIFIED
                        } else run.stage
                        run.copy(stage = stage, lastRollbackAt = now, events = run.events + TaskEvent(now, stage, messageId = msgId))
                    }
                },
                updatedAt = now,
            )
            store = store.copy(conversations = store.conversations.map { if (it.id == convId) updated else it })
            conversationStore.save(store).onFailure {
                notice = "文件已撤销，但会话未能保存。请核对原文件后再继续。"
                return
            }
        }
        notice = when {
            failures.isNotEmpty() -> "撤销失败：${failures.joinToString("；")}"
            undonePaths.isNotEmpty() -> "已撤销改动：${undonePaths.joinToString("、")}"
            else -> null
        }
    }

    fun updateSettings(settings: AppSettings) {
        updateConfig(config.copy(settings = settings))
    }

    // ------------------------------------------------------------------
    // 工作区（桌面端会话分组）
    // ------------------------------------------------------------------

    fun workspaces(): List<WorkspaceConfig> = config.settings.workspaces

    fun activeWorkspaceId(): String =
        config.settings.activeWorkspaceId.takeIf { id -> workspaces().any { it.id == id } }
            ?: workspaces().firstOrNull()?.id
            ?: DEFAULT_WORKSPACE_ID

    fun activeWorkspace(): WorkspaceConfig {
        val id = activeWorkspaceId()
        return workspaces().firstOrNull { it.id == id } ?: WorkspaceConfig(
            id = DEFAULT_WORKSPACE_ID,
            name = DEFAULT_WORKSPACE_NAME,
            path = effectiveWorkspaceDir(),
        )
    }

    /** 会话所属工作区；旧会话或失效的工作区 ID 归入默认工作区。 */
    fun workspaceFor(conv: Conversation): WorkspaceConfig {
        val list = workspaces()
        val id = conv.workspaceId.ifBlank { DEFAULT_WORKSPACE_ID }
        return list.firstOrNull { it.id == id }
            ?: list.firstOrNull { it.id == DEFAULT_WORKSPACE_ID }
            ?: list.firstOrNull()
            ?: WorkspaceConfig(id = DEFAULT_WORKSPACE_ID, name = DEFAULT_WORKSPACE_NAME, path = effectiveWorkspaceDir())
    }

    fun conversationsInWorkspace(workspaceId: String): List<Conversation> =
        store.conversations.filter { !it.archived && workspaceFor(it).id == workspaceId }

    /** 移动端纯对话列表：不区分工作区，仅按最近更新时间倒序展示未归档会话。 */
    fun allConversations(): List<Conversation> =
        store.conversations.filter { !it.archived }.sortedByDescending { it.updatedAt }

fun archivedConversations(): List<Conversation> =
        store.conversations.filter { it.archived }.sortedByDescending { it.updatedAt }

    // ------------------------------------------------------------------
    // 智能体
    // ------------------------------------------------------------------

    fun agents(): List<AgentConfig> = config.settings.agents.ifEmpty { DEFAULT_AGENTS }

    fun activeAgent(): AgentConfig {
        val list = agents()
        return list.firstOrNull { it.id == config.settings.activeAgentId } ?: list.first()
    }

    /** 会话绑定的智能体：优先使用会话自身绑定的 ID，失效时回落到当前默认智能体。 */
    fun agentForConversation(conv: Conversation): AgentConfig {
        val list = agents()
        return list.firstOrNull { it.id == conv.agentId } ?: activeAgent()
    }

    /** 切换当前会话使用的智能体，同时记为后续新对话的默认智能体。 */
    fun selectAgentForActiveConversation(agentId: String) {
        val agent = agents().firstOrNull { it.id == agentId } ?: return
        val conv = activeConversation()
        if (conv.modeId.isNotBlank()) {
            notice = "当前会话已锁定模式，使用模式专有指令，不能切换智能体"
            return
        }
        if (config.settings.activeAgentId != agent.id) {
            updateSettings(config.settings.copy(activeAgentId = agent.id))
        }
        if (conv.agentId != agent.id) {
            if (draftConversation?.id == conv.id) {
                draftConversation = draftConversation?.copy(agentId = agent.id)
                return
            }
            store = store.copy(conversations = store.conversations.map {
                if (it.id == conv.id) it.copy(agentId = agent.id, updatedAt = nowMillis()) else it
            })
            conversationStore.save(store)
        }
    }

    fun upsertAgent(agent: AgentConfig): Boolean {
        val clean = agent.copy(name = agent.name.trim())
        if (clean.name.isEmpty()) return false
        val list = agents()
        val exists = list.any { it.id == clean.id }
        val next = if (exists) list.map { if (it.id == clean.id) clean else it } else list + clean
        val active = config.settings.activeAgentId.takeIf { id -> next.any { it.id == id } } ?: clean.id
        updateSettings(config.settings.copy(agents = next, activeAgentId = if (exists) active else clean.id))
        return true
    }

    fun deleteAgent(id: String): Boolean {
        val list = agents()
        if (list.size <= 1 || list.none { it.id == id }) return false
        val next = list.filterNot { it.id == id }
        val fallbackId = next.first().id
        updateSettings(
            config.settings.copy(
                agents = next,
                activeAgentId = if (config.settings.activeAgentId == id) fallbackId else config.settings.activeAgentId,
            ),
        )
        val bound = store.conversations.map { if (it.agentId == id) it.copy(agentId = fallbackId) else it }
        if (bound != store.conversations) {
            store = store.copy(conversations = bound)
            conversationStore.save(store)
        }
        return true
    }

    // ------------------------------------------------------------------
    // 会话模式（Mode）
    // ------------------------------------------------------------------

    fun modes(): List<ModeConfig> =
        config.settings.modes.ifEmpty { builtInModeConfigs() }

    fun modeById(id: String): ModeConfig? = modes().firstOrNull { it.id == id }

    fun modeForConversation(conv: Conversation): ModeConfig? =
        conv.modeId.takeIf { it.isNotBlank() }?.let { modeById(it) }

    fun modeInUse(modeId: String): Boolean =
        store.conversations.any { it.modeId == modeId } ||
            draftConversation?.modeId == modeId

    /** 只有新建空会话可以选择模式；选择后立即锁定，之后不能改其它模式也不能退出。 */
    fun selectConversationMode(modeId: String): Boolean {
        val conv = activeConversation()
        if (conv.modeId.isNotBlank()) {
            val currentName = modeById(conv.modeId)?.name ?: conv.modeId
            notice = "当前会话已锁定为「$currentName」，不能切换其它模式或退出模式"
            return false
        }
        val mode = modeById(modeId) ?: run {
            notice = "模式不存在或已删除"
            return false
        }
        if (conv.messages.isNotEmpty() || conv.currentRun() != null) {
            notice = "已有内容的会话不能选择模式，请新建对话"
            return false
        }
        if (!workspaceMode) {
            notice = "模式仅支持桌面端"
            return false
        }
        val updated = conv.copy(modeId = mode.id)
        if (draftConversation?.id == conv.id) {
            draftConversation = updated
        } else {
            store = store.copy(conversations = store.conversations.map { if (it.id == conv.id) updated else it })
            conversationStore.save(store)
        }
        notice = "已锁定模式「${mode.name}」，当前会话不能切换或退出模式"
        ticker++
        return true
    }

    /** 新增或更新模式。内置模式工具组固定，只允许用户修改提示词、MCP 与 Skill 目录。 */
    fun upsertModeConfig(mode: ModeConfig): Boolean {
        val id = mode.id.trim()
        val name = mode.name.trim()
        if (id.isEmpty() || name.isEmpty()) {
            notice = "模式名称不能为空"
            return false
        }
        val current = modes()
        val existing = current.firstOrNull { it.id == id }
        val cleanedDirs = mode.skillDirs.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val next = if (existing?.builtIn == true) {
            existing.copy(
                name = name,
                description = mode.description.trim(),
                systemPrompt = mode.systemPrompt,
                mcpServers = mode.mcpServers,
                skillDirs = cleanedDirs,
            )
        } else {
            mode.copy(
                id = id,
                name = name,
                description = mode.description.trim(),
                builtIn = false,
                toolGroups = ModeToolGroups.normalize(mode.toolGroups).ifEmpty { ModeToolGroups.defaultCustomGroups() },
                skillDirs = cleanedDirs,
            )
        }
        val nextModes = if (existing == null) current + next else current.map { if (it.id == id) next else it }
        updateSettings(config.settings.copy(modes = nextModes))
        notice = "已保存模式「$name」"
        ticker++
        return true
    }

    fun deleteModeConfig(modeId: String): Boolean {
        val current = modes()
        val target = current.firstOrNull { it.id == modeId } ?: return false
        if (target.builtIn) {
            notice = "内置模式不能删除"
            return false
        }
        if (modeInUse(modeId)) {
            notice = "该模式正在被会话使用，不能删除；如需弃用请新建会话并更换模式"
            return false
        }
        updateSettings(config.settings.copy(modes = current.filterNot { it.id == modeId }))
        synchronized(modeMcpLock) {
            modeMcpStates.remove(modeId)?.let { state -> runCatching { state.runtime.shutdown() } }
        }
        notice = "已删除模式「${target.name}」"
        ticker++
        return true
    }

    private fun syncActiveWorkspaceWithConversation(conv: Conversation) {
        if (!workspaceMode) return
        val ws = workspaceFor(conv)
        if (config.settings.activeWorkspaceId != ws.id || config.settings.workspaceDir != ws.path) {
            updateSettings(config.settings.copy(activeWorkspaceId = ws.id, workspaceDir = ws.path))
        }
    }

    /** 选择工作区：切换 Agent 工作目录，并切到该工作区最近的会话（没有则新建一个）。 */
    fun selectWorkspace(id: String) {
        val ws = workspaces().firstOrNull { it.id == id } ?: return
        if (config.settings.activeWorkspaceId != ws.id || config.settings.workspaceDir != ws.path) {
            updateSettings(config.settings.copy(activeWorkspaceId = ws.id, workspaceDir = ws.path))
        }
        val current = activeConversation()
        if (store.conversations.any { it.id == store.activeId } && workspaceFor(current).id == ws.id) return
        val target = conversationsInWorkspace(ws.id).firstOrNull()
        if (target != null) {
            store = store.copy(activeId = target.id)
            conversationStore.save(store)
        } else {
            newConversation(ws.id)
        }
    }

    /** 新增工作区并立即选中；路径已存在时直接选中已有工作区。 */
    fun createWorkspace(path: String, preferredName: String? = null): WorkspaceConfig? {
        val raw = path.trim()
        if (raw.isEmpty()) return null
        fun normalize(p: String): String = p.trim().trimEnd('/', '\\').lowercase()
        val existing = workspaces().firstOrNull { normalize(it.path) == normalize(raw) }
        if (existing != null) {
            selectWorkspace(existing.id)
            return existing
        }
        val baseName = preferredName?.trim()?.takeIf { it.isNotEmpty() } ?: workspaceNameFromPath(raw)
        val usedNames = workspaces().map { it.name }.toMutableSet()
        var name = baseName
        var seq = 2
        while (!usedNames.add(name)) {
            name = "$baseName ($seq)"
            seq++
        }
        val ws = WorkspaceConfig(id = newId("ws"), name = name, path = raw)
        updateSettings(config.settings.copy(workspaces = workspaces() + ws))
        selectWorkspace(ws.id)
        return ws
    }

    /** 后台设置页手动修改当前工作区目录时保持工作区记录与 workspaceDir 同步。 */
    fun updateActiveWorkspacePath(path: String) {
        val target = path.trim().ifBlank { defaultWorkspaceDir() }
        val activeId = activeWorkspaceId()
        val list = workspaces().map { if (it.id == activeId) it.copy(path = target) else it }
        updateSettings(config.settings.copy(workspaces = list, activeWorkspaceId = activeId, workspaceDir = target))
    }

    /** 重命名工作区（不修改文件夹）；名称为空返回 false。 */
    fun renameWorkspace(id: String, name: String): Boolean {
        val clean = name.trim()
        if (clean.isEmpty()) return false
        if (workspaces().none { it.id == id }) return false
        updateSettings(
            config.settings.copy(
                workspaces = workspaces().map { if (it.id == id) it.copy(name = clean) else it },
            ),
        )
        return true
    }

    /** 删除工作区（默认工作区不可删）：其中的会话归入默认工作区，不会删除本地文件夹。 */
    fun deleteWorkspace(id: String): Boolean {
        if (id == DEFAULT_WORKSPACE_ID) return false
        if (workspaces().none { it.id == id }) return false
        if (generatingMessageId != null && generatingConversationId != null) {
            val genConv = store.conversations.firstOrNull { it.id == generatingConversationId }
            if (genConv != null && workspaceFor(genConv).id == id) stopGeneration()
        }
        val currentActiveId = activeWorkspaceId()
        val remaining = workspaces().filterNot { it.id == id }
        val defaultPath = remaining.firstOrNull { it.id == DEFAULT_WORKSPACE_ID }?.path ?: defaultWorkspaceDir()
        val moved = store.conversations.map {
            if (workspaceFor(it).id == id) it.copy(workspaceId = DEFAULT_WORKSPACE_ID) else it
        }
        draftConversation?.takeIf { workspaceFor(it).id == id }?.let {
            draftConversation = it.copy(workspaceId = DEFAULT_WORKSPACE_ID)
        }
        store = store.copy(conversations = moved)
        conversationStore.save(store)
        val activeDeleted = currentActiveId == id
        updateSettings(
            config.settings.copy(
                workspaces = remaining,
                activeWorkspaceId = if (activeDeleted) DEFAULT_WORKSPACE_ID else currentActiveId,
                workspaceDir = if (activeDeleted) defaultPath else config.settings.workspaceDir,
            ),
        )
        return true
    }

    /** 把会话移动到另一个工作区；若移动的是当前会话，同时把当前工作区与 Agent 目录切过去。 */
    fun moveConversationToWorkspace(convId: String, workspaceId: String): Boolean {
        val conv = store.conversations.firstOrNull { it.id == convId } ?: return false
        val target = workspaces().firstOrNull { it.id == workspaceId } ?: return false
        if (workspaceFor(conv).id == target.id) return false
        if (generatingConversationId == convId && generatingMessageId != null) stopGeneration()
        store = store.copy(
            conversations = store.conversations.map {
                if (it.id == convId) it.copy(workspaceId = target.id) else it
            },
        )
        conversationStore.save(store)
        if (store.activeId == convId) {
            updateSettings(config.settings.copy(activeWorkspaceId = target.id, workspaceDir = target.path))
        }
        return true
    }

    fun availableModelOptions(): List<ModelOption> = catalog.options(config)

    private fun chatAgent(conv: Conversation): AgentConfig? =
        if (workspaceMode && config.settings.agentEnabled && conv.modeId.isBlank()) agentForConversation(conv) else null

    private fun chatModel(agent: AgentConfig?, fallback: String = selectedModel): String =
        agent?.model?.trim().orEmpty().ifBlank { fallback.trim() }

    val activeChatModel: String
        get() = if (pirtenActive) {
            val ps = activeConversation().pirten
            val id = ps?.model.orEmpty().ifBlank { PirtenBackend.MODEL }
            if (ps?.channel == "gemini") directModelKey(PIRTEN_GEMINI_PROVIDER_ID, id) else id
        } else chatModel(chatAgent(activeConversation()))

    fun chooseModel(model: String) {
        selectedModel = model.ifBlank { serviceDefaultModel }
        if (config.defaultModel != model) {
            config = config.copy(defaultModel = model)
            configStore.save(config)
        }
        ticker++
    }

    /** 模型在界面上的显示名：直连模型显示「服务名 / 模型 ID」，网关模型原样显示。 */
    fun modelLabel(key: String): String {
        if (key.isBlank()) return "未选择模型"
        val pair = parseDirectModelKey(key) ?: return key
        if (pair.first == PIRTEN_GEMINI_PROVIDER_ID) return "Pirten / ${pair.second}"
        val provider = config.directProviders.firstOrNull { it.id == pair.first }
        val name = provider?.name?.trim().orEmpty().ifBlank { "第三方服务" }
        return "$name / ${pair.second}"
    }

    /** 当前选中模型的逐模型元数据；直连模型 / 未知模型返回 null。 */
    fun modelInfo(key: String = activeChatModel): RemoteModelInfo? =
        remoteModels.firstOrNull { it.id == key }

    /** 当前模型已生效的生成参数（未单独配置时返回全局兜底值）。 */
    fun currentGeneration(): ModelGenerationSettings =
        config.settings.generationFor(activeChatModel)

    /** 只更新当前模型的生成参数，不影响其他模型。 */
    fun updateCurrentModelGeneration(transform: (ModelGenerationSettings) -> ModelGenerationSettings) {
        val key = activeChatModel
        if (key.isEmpty()) return
        val next = transform(config.settings.generationFor(key))
        updateSettings(config.settings.withGenerationFor(key, next))
    }

    fun availableModels(): List<Pair<String, String>> =
        availableModelOptions().map { it.key to it.group }

    // ------------------------------------------------------------------
    // 图片 / 视频生成：模型目录与参数
    // ------------------------------------------------------------------

    fun selectComposerMode(mode: String) {
        val next = if (mode == "image" || mode == "video") mode else "chat"
        if (composerMode == next) return
        composerMode = next
        if (next != "chat" && mediaModels.isEmpty() && gatewayState == GatewayConnectionState.ONLINE) {
            refreshMediaModels()
        }
        ticker++
    }

    private fun applyMediaCatalog(catalog: com.abzmdbzb.chat.core.remote.RemoteMediaModelsResponse) {
        mediaModels = catalog.models
        defaultImageModel = catalog.defaultImageModel
        defaultVideoModel = catalog.defaultVideoModel
        ticker++
    }

    private var mediaRefreshJob: Job? = null

    fun refreshMediaModels() {
        val url = config.settings.gatewayUrl
        val token = config.settings.gatewayToken
        mediaRefreshJob?.cancel()
        mediaRefreshJob = scope.launch {
            val res = withContext(Dispatchers.Default) { remoteGateway.mediaModels(url, token) }
            if (url == config.settings.gatewayUrl && token == config.settings.gatewayToken) {
                applyMediaCatalog(res.getOrNull() ?: RemoteMediaModelsResponse())
            }
        }
    }

    fun availableMediaModels(kind: String): List<RemoteMediaModel> =
        mediaModels.filter { it.kind == kind }

    fun effectiveMediaModel(kind: String): RemoteMediaModel? {
        val list = availableMediaModels(kind)
        if (list.isEmpty()) return null
        val settings = config.settings
        val stored = if (kind == "image") settings.imageModel else settings.videoModel
        val preferred = if (kind == "image") defaultImageModel else defaultVideoModel
        return list.firstOrNull { it.id == stored }
            ?: list.firstOrNull { it.id == preferred }
            ?: list.first()
    }

    private fun settingsWithMediaModel(model: RemoteMediaModel, explicit: Boolean): AppSettings {
        val settings = config.settings
        return if (model.kind == "image") {
            settings.copy(
                imageModel = if (explicit) model.id else "",
                imageAspectRatio = settings.imageAspectRatio.takeIf { it in model.aspectRatios }
                    ?: model.defaultAspectRatio.ifBlank { model.aspectRatios.firstOrNull().orEmpty() },
                imageSize = settings.imageSize.takeIf { it in model.sizes }
                    ?: model.defaultSize.ifBlank { model.sizes.firstOrNull().orEmpty() },
            )
        } else {
            settings.copy(
                videoModel = if (explicit) model.id else "",
                videoAspectRatio = settings.videoAspectRatio.takeIf { it in model.aspectRatios }
                    ?: model.defaultAspectRatio.ifBlank { model.aspectRatios.firstOrNull().orEmpty() },
                videoSize = settings.videoSize.takeIf { it in model.sizes }
                    ?: model.defaultSize.ifBlank { model.sizes.firstOrNull().orEmpty() },
                videoSeconds = clampSeconds(settings.videoSeconds, model),
            )
        }
    }

    fun chooseMediaModel(modelId: String) {
        val model = mediaModels.firstOrNull { it.id == modelId } ?: return
        updateSettings(settingsWithMediaModel(model, explicit = true))
        tick()
    }

    /** 取消指定模型，恢复使用网关当前默认模型（模型不可用时仍自动回退）。 */
    fun useGatewayDefaultMediaModel(kind: String) {
        val image = kind == "image"
        val list = availableMediaModels(if (image) "image" else "video")
        val preferred = if (image) defaultImageModel else defaultVideoModel
        val target = list.firstOrNull { it.id == preferred } ?: list.firstOrNull()
        val settings = config.settings
        val next = if (target != null) {
            settingsWithMediaModel(target, explicit = false)
        } else if (image) {
            settings.copy(imageModel = "")
        } else {
            settings.copy(videoModel = "")
        }
        updateSettings(next)
        tick()
    }

    private fun clampSeconds(value: Int, model: RemoteMediaModel?): Int {
        val min = model?.minSeconds?.takeIf { it > 0 } ?: 4
        val max = model?.maxSeconds?.takeIf { it > 0 } ?: 12
        return value.coerceIn(min, max)
    }

    fun imageAspectRatio(): String {
        val model = effectiveMediaModel("image") ?: return config.settings.imageAspectRatio.ifBlank { "1:1" }
        val stored = config.settings.imageAspectRatio
        return stored.takeIf { model.aspectRatios.isEmpty() || it in model.aspectRatios }
            ?: model.defaultAspectRatio.ifBlank { model.aspectRatios.firstOrNull().orEmpty() }.ifBlank { "1:1" }
    }

    fun imageSize(): String {
        val model = effectiveMediaModel("image") ?: return config.settings.imageSize.ifBlank { "1K" }
        val stored = config.settings.imageSize
        return stored.takeIf { model.sizes.isEmpty() || it in model.sizes }
            ?: model.defaultSize.ifBlank { model.sizes.firstOrNull().orEmpty() }.ifBlank { "1K" }
    }

    fun videoAspectRatio(): String {
        val model = effectiveMediaModel("video") ?: return config.settings.videoAspectRatio.ifBlank { "16:9" }
        val stored = config.settings.videoAspectRatio
        return stored.takeIf { model.aspectRatios.isEmpty() || it in model.aspectRatios }
            ?: model.defaultAspectRatio.ifBlank { model.aspectRatios.firstOrNull().orEmpty() }.ifBlank { "16:9" }
    }

    fun videoSize(): String {
        val model = effectiveMediaModel("video") ?: return config.settings.videoSize.ifBlank { "720P" }
        val stored = config.settings.videoSize
        return stored.takeIf { model.sizes.isEmpty() || it in model.sizes }
            ?: model.defaultSize.ifBlank { model.sizes.firstOrNull().orEmpty() }.ifBlank { "720P" }
    }

    fun videoSeconds(): Int = clampSeconds(config.settings.videoSeconds, effectiveMediaModel("video"))

    fun setImageAspectRatio(value: String) {
        if (value.isBlank()) return
        updateSettings(config.settings.copy(imageAspectRatio = value))
        tick()
    }

    fun setImageSize(value: String) {
        if (value.isBlank()) return
        updateSettings(config.settings.copy(imageSize = value))
        tick()
    }

    fun setVideoAspectRatio(value: String) {
        if (value.isBlank()) return
        updateSettings(config.settings.copy(videoAspectRatio = value))
        tick()
    }

    fun setVideoSize(value: String) {
        if (value.isBlank()) return
        updateSettings(config.settings.copy(videoSize = value))
        tick()
    }

    fun setVideoSeconds(value: Int) {
        val next = clampSeconds(value, effectiveMediaModel("video"))
        if (next == config.settings.videoSeconds) return
        updateSettings(config.settings.copy(videoSeconds = next))
        tick()
    }

    /** 直接请求第三方 API 的模型列表（/models 等），用于设置页拉取模型 / 测试连接。 */
    fun fetchDirectModels(provider: DirectProviderConfig, onResult: (Result<List<String>>) -> Unit) {
        scope.launch {
            val res = withContext(Dispatchers.Default) { directApiBackend.fetchModels(provider) }
            onResult(res)
        }
    }

    /** 保存或更新一个客户端直连的第三方模型服务。 */
    fun saveDirectProvider(provider: DirectProviderConfig) {
        val normalized = provider.copy(
            name = provider.name.trim().ifBlank { "第三方服务" },
            baseUrl = provider.baseUrl.trim().trimEnd('/'),
            apiKey = provider.apiKey.trim(),
            models = provider.models.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
            anthropicVersion = provider.anthropicVersion.trim().ifBlank { "2023-06-01" },
        )
        val list = config.directProviders.toMutableList()
        val idx = list.indexOfFirst { it.id == normalized.id }
        if (idx < 0) list.add(normalized) else list[idx] = normalized
        updateConfig(config.copy(directProviders = list))
        val selectedPair = parseDirectModelKey(selectedModel)
        if (selectedPair != null && selectedPair.first == normalized.id) {
            val stillValid = normalized.enabled && selectedPair.second in normalized.models
            if (!stillValid) chooseFallbackModel()
        }
        tick()
    }

    fun deleteDirectProvider(id: String) {
        val wasSelected = parseDirectModelKey(selectedModel)?.first == id
        updateConfig(config.copy(directProviders = config.directProviders.filterNot { it.id == id }))
        if (wasSelected) chooseFallbackModel()
        tick()
    }

    private fun chooseFallbackModel() = chooseModel("")

    /** 远程网关健康检查 + 拉取模型列表；网络请求在后台线程执行，不阻塞界面。 */
    fun refreshGateway() {
        embeddingCatalogJob?.cancel()
        gatewayRefreshJob?.cancel()
        mediaRefreshJob?.cancel()
        val settings = config.settings
        val url = settings.gatewayUrl
        val token = settings.gatewayToken
        gatewayRefreshing = true
        gatewayState = GatewayConnectionState.CHECKING
        gatewayError = null
        gatewayRefreshJob = scope.launch {
            try {
                val (health, models) = coroutineScope {
                    val catalogRequest = async { remoteGateway.listModels(url, token) }
                    val status = remoteGateway.health(url, token).getOrThrow()
                    check(status.ok) { status.error ?: "服务端健康检查失败" }
                    status to catalogRequest.await().getOrThrow()
                }
                if (url != config.settings.gatewayUrl || token != config.settings.gatewayToken) return@launch
                catalog = ClientModelCatalog(models)
                embeddingModels = emptyList()
                if (models.readOnlyEmbeddingCatalog) embeddingCatalogJob = scope.launch {
                    val ids = remoteGateway.fetchEmbeddingModels(url, token).getOrDefault(emptyList())
                    if (kotlin.coroutines.coroutineContext[Job]?.isActive == true &&
                        url == config.settings.gatewayUrl && token == config.settings.gatewayToken) embeddingModels = ids
                }
                selectedModel = catalog.selection(config)
                gatewayHealth = health
                gatewayError = null
                gatewayState = GatewayConnectionState.ONLINE
                if (notice == GATEWAY_NOT_SENT) notice = null
                refreshMediaModels()
                maybeIndexRecentConversations()
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                gatewayState = GatewayConnectionState.OFFLINE
                gatewayHealth = null
                gatewayError = t.message ?: "连接失败"
            } finally {
                if (kotlin.coroutines.coroutineContext[Job]?.isActive == true) gatewayRefreshing = false
                ticker++
            }
        }
    }

    /** 设置页测试连接（不保存配置）。 */
    fun testGatewayConnection(url: String, token: String, onResult: (Result<RemoteHealth>) -> Unit) {
        scope.launch {
            val res = withContext(Dispatchers.Default) { remoteGateway.health(url, token) }
            onResult(res)
        }
    }

    /** 保存远程网关地址与访问令牌并立即重连。 */
    fun saveGatewayConnection(url: String, token: String) {
        val cleanUrl = url.trim().trimEnd('/').ifBlank { "http://127.0.0.1:8787" }
        val next = config.settings.copy(gatewayUrl = cleanUrl, gatewayToken = token.trim())
        if (config.settings == next) refreshGateway() else updateSettings(next)
    }

    /** 读取网关的 auto_route.json 配置。 */
    fun loadAutoRoute() {
        autoRouteJob?.cancel()
        val settings = config.settings
        autoRouteLoading = true
        autoRouteJob = scope.launch {
            val res = withContext(Dispatchers.Default) {
                remoteGateway.autoRoute(settings.gatewayUrl, settings.gatewayToken)
            }
            res.onSuccess { info ->
                autoRouteInfo = info
                if (info.exists) {
                    autoRouteMessage = null
                    autoRouteMessageOk = null
                }
            }.onFailure { t ->
                autoRouteMessage = t.message ?: "读取 Auto 路由配置失败"
                autoRouteMessageOk = false
            }
            autoRouteLoading = false
        }
    }

    /** 保存 Auto 路由配置到网关，成功后网关自动热加载。 */
    fun saveAutoRoute(request: RemoteAutoRouteSaveRequest) {
        if (autoRouteSaving) return
        autoRouteJob?.cancel()
        val settings = config.settings
        autoRouteSaving = true
        autoRouteMessage = null
        autoRouteMessageOk = null
        autoRouteJob = scope.launch {
            val res = withContext(Dispatchers.Default) {
                remoteGateway.saveAutoRoute(settings.gatewayUrl, settings.gatewayToken, request)
            }
            res.onSuccess { info ->
                autoRouteInfo = info
                autoRouteMessage = "已保存，网关已热加载配置"
                autoRouteMessageOk = true
            }.onFailure { t ->
                autoRouteMessage = t.message ?: "保存 Auto 路由配置失败"
                autoRouteMessageOk = false
            }
            autoRouteSaving = false
        }
    }

    fun clearAutoRouteMessage() {
        autoRouteMessage = null
        autoRouteMessageOk = null
    }

    fun tick() {
        ticker++
    }

    // ------------------------------------------------------------------
    // 会话管理
    // ------------------------------------------------------------------

    fun activeConversation(): Conversation {
        store.conversations.firstOrNull { it.id == store.activeId }?.let { return it }
        draftConversation?.takeIf { it.id == store.activeId }?.let { return it }
        if (store.conversations.isNotEmpty()) return store.conversations.first()
        return draftConversation ?: emptyConversation(activeWorkspaceId(), selectedModel).also { draftConversation = it }
    }

    private fun draftConversationById(id: String): Conversation? = draftConversation?.takeIf { it.id == id }

    private fun findConversation(id: String): Conversation? =
        draftConversationById(id) ?: store.conversations.firstOrNull { it.id == id }

    private fun emptyConversation(workspaceId: String, model: String): Conversation {
        if (!workspaceMode) return Conversation(model = model)
        val agent = activeAgent()
        return Conversation(
            model = chatModel(agent.takeIf { config.settings.agentEnabled }, model),
            workspaceId = workspaceId,
            agentId = agent.id,
        )
    }

    internal fun forkConversation(messageId: String) {
        if (pirtenCodexActive) {
            notice = "Pirten 会话不复制历史，请新建独立任务"
            return
        }
        if (!workspaceMode) return
        val branch = activeConversation().branchAt(messageId)
        if (branch == null) {
            notice = "请选择一条已完成的提问或回复"
            return
        }
        val updated = store.copy(conversations = listOf(branch) + store.conversations, activeId = branch.id)
        conversationStore.save(updated).onSuccess {
            store = updated
            notice = "已从所选消息创建分支，原对话已保留"
        }.onFailure { notice = it.message ?: "无法保存对话分支" }
    }

    /** 移除指定用户提问及其之后的全部消息与对应运行记录；返回被移除的提问。 */
    private fun truncateFromMessage(convId: String, msgId: String): ChatMessage? {
        val targetConv = store.conversations.firstOrNull { it.id == convId }
        if (convId.startsWith("pirten_") && (targetConv?.pirten?.channel ?: "openai") == "openai") {
            notice = "Codex 原生线程保留历史，请直接追加更正"
            return null
        }
        val conv = store.conversations.firstOrNull { it.id == convId } ?: return null
        val index = conv.messages.indexOfFirst { it.id == msgId && it.role == Role.USER && !it.guidance }
        if (index < 0) return null
        val removed = conv.messages[index]
        val kept = conv.messages.take(index)
        val keptIds = kept.map { it.id }.toSet()
        val updated = conv.copy(
            messages = kept,
            runs = conv.runs.filter { it.goalId in keptIds },
            updatedAt = nowMillis(),
        )
        store = store.copy(conversations = store.conversations.map { if (it.id == convId) updated else it })
        conversationStore.save(store)
        return removed
    }

    /** 回退到指定用户提问之前：删除该提问及之后的消息，由界面把原文放回输入框。 */
    fun rewindUserMessage(convId: String, msgId: String): Boolean {
        if (generatingConversationId == convId) {
            notice = "正在生成，请先停止后再回退"
            return false
        }
        val removed = truncateFromMessage(convId, msgId) ?: return false
        notice = "已回退到「${removed.content.replace("\n", " ").take(24)}」之前"
        return true
    }

    /** 编辑已发送的用户提问并从该处重新发送：删除该提问及之后的消息，再以新文本发起新一轮。 */
    fun editUserMessage(convId: String, msgId: String, newText: String): SendResult {
        if (generatingConversationId == convId) {
            notice = "正在生成，请先停止后再编辑"
            return SendResult.REJECTED
        }
        val text = newText.trim()
        if (text.isEmpty()) {
            notice = "消息内容不能为空"
            return SendResult.REJECTED
        }
        val previous = store
        val removed = truncateFromMessage(convId, msgId) ?: return SendResult.REJECTED
        // 沿用原提问的附件、附件提取文本与引用来源，编辑文字重发不丢附件
        val snapshot = removed.copy(content = text)
        val result = startMessage(text, targetConversationId = convId, original = snapshot)
        if (result == SendResult.REJECTED) {
            store = previous
            conversationStore.save(store)
        }
        return result
    }

    /** 删除指定用户提问及其同一轮的后续助手/工具消息，保留更早的对话。 */
    fun deleteUserMessage(convId: String, msgId: String): Boolean {
        if (convId.startsWith("pirten_")) {
            notice = "无法单独删除 Codex 原生线程中的一轮，请直接追加更正"
            return false
        }
        if (generatingConversationId == convId) {
            notice = "正在生成，请先停止后再删除"
            return false
        }
        val conv = store.conversations.firstOrNull { it.id == convId } ?: return false
        val index = conv.messages.indexOfFirst { it.id == msgId && it.role == Role.USER && !it.guidance }
        if (index < 0) return false
        var end = index + 1
        while (end < conv.messages.size && conv.messages[end].role != Role.USER) end++
        val kept = conv.messages.take(index) + conv.messages.drop(end)
        val keptIds = kept.map { it.id }.toSet()
        val updated = conv.copy(
            messages = kept,
            runs = conv.runs.filter { it.goalId in keptIds },
            updatedAt = nowMillis(),
        )
        store = store.copy(conversations = store.conversations.map { if (it.id == convId) updated else it })
        conversationStore.save(store)
        notice = "已删除该条提问及本轮回复"
        return true
    }

    /**
     * 新建对话（参考 OpenChamber 的草稿会话）。
     *
     * 尚未发送的新对话只作为内存草稿存在，不立刻加入侧边栏或写入会话存储；
     * 第一次发送时才正式落到目标项目并排在该项目会话列表最前。
     * 已存在未发送草稿时再次点击新对话会继续编辑它，输入框里的文字和附件保持不动。
     */
    fun newConversation(workspaceId: String = activeWorkspaceId()) {
        notice = null
        val targetWorkspaceId = if (workspaceMode) {
            workspaces().firstOrNull { it.id == workspaceId }?.id ?: activeWorkspaceId()
        } else ""
        val current = activeConversation()
        val currentIsDraft = draftConversation?.id == current.id
        val draft = (draftConversation ?: emptyConversation(targetWorkspaceId, selectedModel))
            .let { if (!workspaceMode || it.workspaceId == targetWorkspaceId) it else it.copy(workspaceId = targetWorkspaceId) }
        if (!currentIsDraft && current.id != draft.id) {
            // 从已有会话点新对话：把当前输入框里的未发送草稿带过去继续编辑；
            // 当前会话没有草稿而之前的新对话草稿还在时，继续编辑之前那份草稿。
            val visibleDraft = drafts[current.id]
            if (visibleDraft != null && visibleDraft.hasContent()) {
                drafts[draft.id] = visibleDraft
                drafts.remove(current.id)
            }
        }
        draftConversation = draft
        syncActiveWorkspaceWithConversation(draft)
        store = store.copy(activeId = draft.id)
    }

    /** 归档 / 取消归档会话；归档当前会话后自动切到同工作区的下一个未归档会话。 */
    fun archiveConversation(id: String, archived: Boolean = true) {
        val conv = store.conversations.firstOrNull { it.id == id } ?: return
        if (conv.archived == archived) return
        if (archived && generatingConversationId == id && generatingMessageId != null) stopGeneration()
        val updated = conv.copy(archived = archived, updatedAt = nowMillis())
        var nextActive = store.activeId
        var list = store.conversations.map { if (it.id == id) updated else it }
        var createdDraft: Conversation? = null
        if (archived && store.activeId == id) {
            val wsId = if (workspaceMode) workspaceFor(conv).id else ""
            val next = list.firstOrNull { !it.archived && (!workspaceMode || workspaceFor(it).id == wsId) }
                ?: list.firstOrNull { !it.archived }
            if (next != null) {
                nextActive = next.id
            } else {
                // 所有会话都归档后回到未发送草稿，不额外写入空白对话。
                val fresh = draftConversation?.takeIf { !workspaceMode || workspaceFor(it).id == wsId }
                    ?: emptyConversation(wsId, selectedModel)
                createdDraft = fresh
                draftConversation = fresh
                nextActive = fresh.id
            }
        } else if (!archived && store.activeId == id) {
            nextActive = id
        }
        store = store.copy(conversations = list, activeId = nextActive)
        conversationStore.save(store)
        if (createdDraft != null) {
            syncActiveWorkspaceWithConversation(createdDraft)
        } else if (archived && store.activeId != id) syncActiveWorkspaceWithConversation(activeConversation())
    }

    fun selectConversation(id: String) {
        val conv = store.conversations.firstOrNull { it.id == id } ?: return
        if (id == store.activeId) return
        notice = null
        syncActiveWorkspaceWithConversation(conv)
        store = store.copy(activeId = id)
        conversationStore.save(store)
    }

    fun deleteConversation(id: String) {
        pirtenKeys.remove(id)
        val activeDeleted = store.activeId == id
        if (generatingConversationId == id) stopGeneration()
        val deletedDraft = draftConversationById(id)
        drafts.remove(id)
        clearQueuedMessages(id)
        if (deletedDraft != null) {
            val wsId = if (workspaceMode) workspaceFor(deletedDraft).id else ""
            val fresh = emptyConversation(wsId, selectedModel)
            draftConversation = fresh
            store = store.copy(activeId = if (activeDeleted) fresh.id else store.activeId)
            if (activeDeleted) syncActiveWorkspaceWithConversation(fresh)
            return
        }
        val deleted = store.conversations.firstOrNull { it.id == id }
        val fallbackWorkspaceId = if (workspaceMode) deleted?.let { workspaceFor(it).id } ?: activeWorkspaceId() else ""
        val remaining = store.conversations.filterNot { it.id == id }
        val nextActive: String
        if (remaining.isEmpty()) {
            val fresh = draftConversation?.takeIf { !workspaceMode || workspaceFor(it).id == fallbackWorkspaceId }
                ?: emptyConversation(fallbackWorkspaceId, selectedModel)
            draftConversation = fresh
            nextActive = fresh.id
        } else {
            nextActive = if (activeDeleted) {
                remaining.firstOrNull { !it.archived && (!workspaceMode || workspaceFor(it).id == fallbackWorkspaceId) }?.id
                    ?: remaining.firstOrNull { !it.archived }?.id
                    ?: remaining.first().id
            } else store.activeId
        }
        if (remaining.isEmpty()) {
            store = store.copy(conversations = emptyList(), activeId = nextActive)
        } else {
            store = store.copy(conversations = remaining, activeId = nextActive)
            conversationStore.save(store)
        }
        ensureMemoryLoaded()
        updateConversationMemory(id, emptyList())
        if (activeDeleted) syncActiveWorkspaceWithConversation(activeConversation())
    }

    fun renameConversation(id: String, title: String) {
        val newTitle = title.trim().ifBlank { "新对话" }
        if (draftConversation?.id == id) {
            draftConversation = draftConversation?.copy(title = newTitle)
            return
        }
        manualTitleConvIds.add(id)
        synchronized(titleJobs) { titleJobs.remove(id)?.cancel() }
        store = store.copy(conversations = store.conversations.map {
            if (it.id == id) it.copy(title = newTitle, updatedAt = nowMillis()) else it
        })
        conversationStore.save(store)
        scheduleMemoryIndex(id)
    }

    // ------------------------------------------------------------------
    // 语义记忆与搜索（网关嵌入模型 + 本地向量索引）
    // ------------------------------------------------------------------

    private fun ensureMemoryLoaded() {
        if (memoryLoaded) return
        memoryLoaded = true
        memoryEntries = semanticIndexStore.load().entries
        memoryIndexCount = memoryEntries.size
    }

    private fun indexScope(settings: AppSettings = config.settings): String {
        val custom = settings.embeddingProviders.firstOrNull {
            com.abzmdbzb.chat.core.model.CUSTOM_EMBEDDING_PREFIX + it.id == settings.indexModel
        }
        return SemanticIndex.fingerprint(listOf(settings.indexModel, custom?.baseUrl ?: settings.gatewayUrl,
            custom?.model.orEmpty(), custom?.enabled.toString()).joinToString("\u0000")) + ":"
    }

    private fun indexAvailable(): Boolean {
        val settings = config.settings
        val prefix = com.abzmdbzb.chat.core.model.CUSTOM_EMBEDDING_PREFIX
        if (!settings.indexModel.startsWith(prefix)) return gatewayState == GatewayConnectionState.ONLINE
        return settings.embeddingProviders.any { it.enabled && prefix + it.id == settings.indexModel }
    }

    private suspend fun embedTexts(inputs: List<String>): Result<List<FloatArray>> {
        if (inputs.isEmpty()) return Result.success(emptyList())
        if (!indexAvailable()) return Result.failure(IllegalStateException("所选索引服务未连接或已停用"))
        val settings = config.settings
        val customId = settings.indexModel.removePrefix(com.abzmdbzb.chat.core.model.CUSTOM_EMBEDDING_PREFIX)
            .takeIf { settings.indexModel.startsWith(com.abzmdbzb.chat.core.model.CUSTOM_EMBEDDING_PREFIX) }
        val custom = customId?.let { id -> settings.embeddingProviders.firstOrNull { it.enabled && it.id == id } }
        if (custom != null) {
            return embedWithCustomProvider(custom, inputs)
        }
        val res = withContext(Dispatchers.Default) {
            remoteGateway.embed(
                baseUrl = settings.gatewayUrl,
                token = settings.gatewayToken,
                inputs = inputs,
                dimensions = SemanticIndex.DEFAULT_DIMENSIONS,
                model = settings.indexModel.ifBlank { "auto" },
            )
        }
        return res.mapCatching { result -> result.vectors.map { it.toFloatArray() } }
    }

    /** 用户自行添加的第三方 OpenAI 兼容 /embeddings 服务。 */
    private suspend fun embedWithCustomProvider(
        provider: com.abzmdbzb.chat.core.model.EmbeddingProviderConfig,
        inputs: List<String>,
    ): Result<List<FloatArray>> = withContext(Dispatchers.Default) {
        val base = provider.baseUrl.trim().trimEnd('/')
        if (base.isEmpty() || provider.model.isBlank()) {
            return@withContext Result.failure(IllegalStateException("第三方索引模型地址或模型 ID 未填写"))
        }
        val body = buildJsonObject {
            put("model", provider.model.trim())
            putJsonArray("input") { inputs.forEach { add(it) } }
            if (provider.dimensions > 0) put("dimensions", provider.dimensions)
        }.toString()
        try {
            val headers = mutableMapOf("Content-Type" to "application/json")
            if (provider.apiKey.isNotBlank()) headers["Authorization"] = "Bearer ${provider.apiKey.trim()}"
            val res = gatewayHttp.execute(
                HttpRequest(
                    url = if (base.endsWith("/embeddings")) base else "$base/embeddings",
                    method = "POST", headers = headers, body = body, readTimeoutMs = 30_000,
                )
            )
            if (!res.isSuccessful) throw IllegalStateException("第三方索引模型返回 HTTP ${res.code}")
            val parser = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
            val root = parser.parseToJsonElement(res.body).jsonObject
            val data = root["data"]?.jsonArray ?: error("第三方索引模型响应缺少 data")
            val vectors = data.mapIndexedNotNull { idx, el ->
                val obj = el as? kotlinx.serialization.json.JsonObject ?: return@mapIndexedNotNull null
                val vector = obj["embedding"]?.jsonArray?.mapNotNull { it.jsonPrimitive.floatOrNull } ?: return@mapIndexedNotNull null
                if (vector.isEmpty()) return@mapIndexedNotNull null
                (obj["index"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: idx) to vector
            }.sortedBy { it.first }.map { it.second.toFloatArray() }
            if (vectors.size != inputs.size) error("第三方索引模型返回的向量数量与输入不一致")
            Result.success(vectors)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(IllegalStateException("第三方索引模型调用失败：${t.message.orEmpty()}"))
        }
    }

    /** 查询向量短期缓存：跨对话记忆与长附件检索共用同一次嵌入请求。 */
    private suspend fun embedQuery(text: String): FloatArray? {
        val query = text.trim()
        if (query.isEmpty()) return null
        val key = indexScope() + query
        queryEmbeddingCache[key]?.let { return it }
        val vec = embedTexts(listOf(QUERY_INSTRUCTION_PREFIX + query)).getOrNull()?.firstOrNull() ?: return null
        queryEmbeddingCache[key] = vec
        while (queryEmbeddingCache.size > 8) {
            queryEmbeddingCache.remove(queryEmbeddingCache.keys.first())
        }
        return vec
    }

    /**
     * 长文本附件按当前问题检索：内联只保留前 24,000 字，其余内容分块嵌入后挑出最相关的片段补充给模型。
     * 分块向量在本次进程内缓存，连续追问同一个大文件时不会重复嵌入。
     */
    private suspend fun buildSemanticAttachmentContext(query: String, items: List<PastedAttachment>): String {
        val longTexts = items.filter { it.kind == "text" && it.textContent.length > ATTACHMENT_INLINE_LIMIT_CHARS }
        if (longTexts.isEmpty() || !indexAvailable()) return ""
        val q = query.trim().ifBlank { longTexts.first().textContent.take(40) }
        val queryVec = embedQuery(q) ?: return ""
        val sections = ArrayList<String>()
        for (item in longTexts) {
            val chunks = SemanticIndex.chunkText(item.textContent, maxChars = 1800, overlap = 120, maxChunks = 30)
            if (chunks.size <= 1) continue
            val fingerprints = chunks.map { indexScope() + SemanticIndex.fingerprint(it) }
            val missingIdx = chunks.indices.filter { fingerprints[it] !in attachmentVectorCache }
            var failed = false
            for (batch in missingIdx.chunked(8)) {
                val result = embedTexts(batch.map { chunks[it] })
                val vectors = result.getOrNull()
                if (vectors == null || vectors.size != batch.size) {
                    failed = true
                    break
                }
                batch.forEachIndexed { i, chunkIdx ->
                    val vec = vectors[i]
                    if (vec.isNotEmpty()) {
                        attachmentVectorCache[fingerprints[chunkIdx]] = vec
                        while (attachmentVectorCache.size > 256) {
                            attachmentVectorCache.remove(attachmentVectorCache.keys.first())
                        }
                    }
                }
            }
            if (failed) continue
            val ranked = chunks.indices.mapNotNull { idx ->
                val vec = attachmentVectorCache[fingerprints[idx]] ?: return@mapNotNull null
                val score = SemanticIndex.cosineSimilarity(queryVec, vec)
                if (score >= 0.25f) Triple(idx, chunks[idx], score) else null
            }.sortedByDescending { it.third }.take(4).sortedBy { it.first }
            if (ranked.isEmpty()) continue
            sections.add(buildString {
                append("【长文件按当前问题检索到的片段：${item.name}（共 ${chunks.size} 段，仅列出最相关的 ${ranked.size} 段）】")
                ranked.forEach { (idx, text, _) ->
                    append("\n- 第 ${idx + 1} 段：")
                    append(text.replace(Regex("\\s+"), " ").take(900))
                }
            })
        }
        return sections.joinToString("\n\n")
    }

    private fun pruneDeletedMemory() {
        val validIds = store.conversations.map { it.id }.toSet()
        if (memoryEntries.none { it.conversationId !in validIds }) return
        memoryEntries = memoryEntries.filter { it.conversationId in validIds }
        memoryIndexCount = memoryEntries.size
        semanticIndexStore.save(SemanticIndexData(entries = memoryEntries))
    }

    private fun scheduleMemoryIndex(convIds: Collection<String>) {
        if (!config.settings.semanticMemoryEnabled || convIds.isEmpty()) return
        ensureMemoryLoaded()
        pendingMemoryIndexConvIds.addAll(convIds)
        if (memoryIndexJob?.isActive == true) return
        memoryIndexJob = scope.launch { drainMemoryIndexQueue() }
    }

    private fun scheduleMemoryIndex(convId: String) = scheduleMemoryIndex(listOf(convId))

    private fun maybeIndexRecentConversations() {
        if (!config.settings.semanticMemoryEnabled || initialMemoryScanStarted || !indexAvailable()) return
        initialMemoryScanStarted = true
        val recent = store.conversations.sortedByDescending { it.updatedAt }.take(20)
        scheduleMemoryIndex(recent.map { it.id })
    }

    /** 重建本地语义索引：按最近更新时间重新索引最多 40 个对话；内容未变的消息会复用已有向量。 */
    fun rebuildSemanticIndex() {
        if (!config.settings.semanticMemoryEnabled) {
            notice = "请先开启语义记忆"
            return
        }
        ensureMemoryLoaded()
        pruneDeletedMemory()
        initialMemoryScanStarted = true
        val recent = store.conversations.sortedByDescending { it.updatedAt }.take(40)
        scheduleMemoryIndex(recent.map { it.id })
        notice = "正在后台重建语义索引…"
    }

    /** 清除本地语义索引；历史对话本身不受影响，新消息仍会继续索引。 */
    fun clearSemanticMemory() {
        memoryIndexJob?.cancel()
        memoryIndexJob = null
        pendingMemoryIndexConvIds.clear()
        ensureMemoryLoaded()
        initialMemoryScanStarted = true
        memoryEntries = emptyList()
        memoryIndexCount = 0
        semanticIndexStore.clear()
        semanticSearchResults = emptyList()
        semanticSearchFallback = false
        semanticSearchError = null
        notice = "已清除本地语义索引"
    }

    private suspend fun drainMemoryIndexQueue() {
        memoryIndexing = true
        try {
            while (pendingMemoryIndexConvIds.isNotEmpty()) {
                val convId = pendingMemoryIndexConvIds.first()
                pendingMemoryIndexConvIds.remove(convId)
                indexConversationMemory(convId)
            }
        } finally {
            memoryIndexing = false
        }
    }

    private suspend fun indexConversationMemory(convId: String) {
        if (convId.startsWith("pirten_")) return
        ensureMemoryLoaded()
        val conv = store.conversations.firstOrNull { it.id == convId }
        val existingById = memoryEntries.filter { it.conversationId == convId }.associateBy { it.id }
        if (conv == null) {
            updateConversationMemory(convId, emptyList())
            return
        }
        // 只索引最近 24 条有内容的用户 / 助手消息，控制后台嵌入请求量
        val messages = conv.messages.filter { m ->
            (m.role == Role.USER || m.role == Role.ASSISTANT) && m.content.isNotBlank()
        }.takeLast(24)
        val titlePrefix = conv.title.trim().takeIf { it.isNotEmpty() && it != "新对话" }?.let { "$it\n" }.orEmpty()

        val desired = ArrayList<Pair<MemoryEntry, String>>()
        for (msg in messages) {
            val role = if (msg.role == Role.USER) "user" else "assistant"
            SemanticIndex.chunkText(msg.content, maxChars = 700, overlap = 80, maxChunks = 2)
                .forEachIndexed { idx, chunk ->
                    val id = "$convId:${msg.id}:$idx"
                    val embedInput = titlePrefix + chunk
                    val fp = indexScope() + SemanticIndex.fingerprint(embedInput)
                    val prev = existingById[id]
                    if (prev != null && prev.fingerprint == fp && prev.text == chunk && prev.vector.isNotBlank()) {
                        desired.add(prev to "")
                    } else {
                        desired.add(
                            MemoryEntry(
                                id = id,
                                conversationId = convId,
                                messageId = msg.id,
                                role = role,
                                text = chunk,
                                fingerprint = fp,
                                createdAt = msg.createdAt,
                            ) to embedInput
                        )
                    }
                }
        }

        val missing = desired.filter { it.second.isNotEmpty() }
        if (missing.isEmpty()) {
            updateConversationMemory(convId, desired.map { it.first })
            return
        }
        if (!indexAvailable()) return

        val embedded = HashMap<String, MemoryEntry>()
        for (batch in missing.chunked(8)) {
            val result = embedTexts(batch.map { it.second })
            val vectors = result.getOrNull() ?: return
            if (vectors.size != batch.size) return
            batch.forEachIndexed { i, (entry, _) ->
                val vec = vectors[i]
                if (vec.isEmpty()) return
                embedded[entry.id] = entry.copy(vector = SemanticIndex.encodeVector(vec))
            }
        }
        if (embedded.size != missing.size) return
        val finalEntries = desired.map { (entry, _) -> embedded[entry.id] ?: entry }
        updateConversationMemory(convId, finalEntries)
    }

    private fun updateConversationMemory(convId: String, entries: List<MemoryEntry>) {
        val next = memoryEntries.filterNot { it.conversationId == convId } + entries
        if (next == memoryEntries) return
        memoryEntries = next
        memoryIndexCount = next.size
        semanticIndexStore.save(SemanticIndexData(entries = next))
    }

    /** 发送消息前从其他历史对话里检索相关片段；失败或关闭时静默跳过，不阻断对话。 */
    private suspend fun buildMemoryContext(query: String, currentConvId: String): String {
        if (!config.settings.semanticMemoryEnabled) return ""
        val q = query.trim()
        if (q.length < 2 || !indexAvailable()) return ""
        ensureMemoryLoaded()
        val workspace = store.conversations.firstOrNull { it.id == currentConvId }?.let { workspaceFor(it) } ?: return ""
        val allowed = store.conversations.filter { it.id != currentConvId && workspaceFor(it).id == workspace.id }.map { it.id }.toSet()
        val index = indexScope()
        val candidates = memoryEntries.filter { it.fingerprint.startsWith(index) && it.conversationId in allowed && it.vector.isNotBlank() }
        if (candidates.isEmpty()) return ""
        val queryVec = embedQuery(q) ?: return ""
        val hits = SemanticIndex.rank(
            query = queryVec,
            entries = candidates,
            excludeConversationId = currentConvId,
            limit = 4,
            minScore = MEMORY_RECALL_MIN_SCORE,
            maxPerConversation = 2,
        )
        if (hits.isEmpty()) return ""
        val titles = store.conversations.associate { it.id to it.title }
        return SemanticIndex.formatRecallContext(hits = hits, titleOf = { id -> titles[id].orEmpty() })
    }

    /** 语义搜索历史对话（混合关键词匹配）；在输入停止后由界面调用。 */
    fun searchSemantic(rawQuery: String) {
        semanticSearchQuery = rawQuery
        semanticSearchJob?.cancel()
        val q = rawQuery.trim()
        if (q.isEmpty()) {
            semanticSearching = false
            semanticSearchResults = emptyList()
            semanticSearchFallback = false
            semanticSearchError = null
            return
        }
        ensureMemoryLoaded()
        pruneDeletedMemory()
        semanticSearching = true
        semanticSearchError = null
        semanticSearchFallback = false
        semanticSearchJob = scope.launch {
            try {
                val keywordHits = keywordSearch(q)
                val merged = ArrayList<SemanticSearchHit>()
                val seen = HashSet<String>()
                fun addHit(hit: SemanticSearchHit) {
                    val key = hit.conversationId + ":" + hit.messageId.ifBlank { "title" }
                    if (seen.add(key) && merged.size < 12) merged.add(hit)
                }
                var embeddingError: String? = null
                if (memoryEntries.isNotEmpty()) {
                    val queryVec = embedQuery(q)
                    if (queryVec != null) {
                        val hits = SemanticIndex.rank(
                            query = queryVec,
                            entries = memoryEntries.filter { it.fingerprint.startsWith(indexScope()) },
                            limit = 10,
                            minScore = 0.38f,
                            maxPerConversation = 2,
                        )
                        hits.forEach { hit -> semanticHitToResult(hit)?.let(::addHit) }
                    } else if (gatewayState == GatewayConnectionState.OFFLINE) {
                        embeddingError = "网关未连接"
                    } else {
                        embeddingError = "嵌入模型暂时不可用"
                    }
                }
                keywordHits.forEach(::addHit)
                if (semanticSearchQuery.trim() != q) return@launch
                semanticSearchResults = merged
                semanticSearchFallback = embeddingError != null
                semanticSearchError = embeddingError
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                if (semanticSearchQuery.trim() == q) {
                    semanticSearchResults = keywordSearch(q)
                    semanticSearchFallback = true
                    semanticSearchError = t.message ?: "语义检索失败"
                }
            } finally {
                if (semanticSearchQuery.trim() == q) semanticSearching = false
            }
        }
    }

    private fun semanticHitToResult(hit: SemanticHit): SemanticSearchHit? {
        val conv = store.conversations.firstOrNull { it.id == hit.entry.conversationId } ?: return null
        return SemanticSearchHit(
            conversationId = conv.id,
            conversationTitle = conv.title.ifBlank { "新对话" },
            messageId = hit.entry.messageId,
            role = hit.entry.role,
            text = hit.entry.text,
            createdAt = hit.entry.createdAt,
            score = hit.score,
        )
    }

    private fun keywordSearch(query: String): List<SemanticSearchHit> {
        val q = query.lowercase()
        val tokens = q.split(Regex("[\\s,，。？！?!]+")).filter { it.length >= 2 }.ifEmpty { listOf(q) }
        fun contains(text: String): Boolean {
            val lower = text.lowercase()
            return tokens.any { lower.contains(it) }
        }
        val out = ArrayList<SemanticSearchHit>()
        val conversations = store.conversations.sortedByDescending { it.updatedAt }
        for (conv in conversations) {
            val title = conv.title.ifBlank { "新对话" }
            if (contains(title)) {
                val first = conv.messages.firstOrNull { it.role == Role.USER && it.content.isNotBlank() }?.content.orEmpty()
                out.add(
                    SemanticSearchHit(
                        conversationId = conv.id,
                        conversationTitle = title,
                        messageId = "",
                        role = "title",
                        text = first.ifBlank { title }.take(180),
                        createdAt = conv.updatedAt,
                        score = 0f,
                        keywordMatch = true,
                    )
                )
            }
            for (msg in conv.messages.asReversed()) {
                if (msg.role != Role.USER && msg.role != Role.ASSISTANT) continue
                if (msg.content.isBlank() || !contains(msg.content)) continue
                val lower = msg.content.lowercase()
                val idx = tokens.map { lower.indexOf(it) }.filter { it >= 0 }.minOrNull() ?: 0
                val start = (idx - 40).coerceAtLeast(0)
                val snippet = msg.content.substring(start, (start + 180).coerceAtMost(msg.content.length)).trim()
                out.add(
                    SemanticSearchHit(
                        conversationId = conv.id,
                        conversationTitle = title,
                        messageId = msg.id,
                        role = if (msg.role == Role.USER) "user" else "assistant",
                        text = snippet,
                        createdAt = msg.createdAt,
                        score = 0f,
                        keywordMatch = true,
                    )
                )
                if (out.size >= 12) return out
            }
            if (out.size >= 12) return out
        }
        return out
    }

    // ------------------------------------------------------------------
    // 对话生成
    // ------------------------------------------------------------------

    private fun updateMessage(
        convId: String,
        msgId: String,
        persist: Boolean,
        transform: (ChatMessage) -> ChatMessage,
    ) {
        val conv = store.conversations.firstOrNull { it.id == convId } ?: return
        var changed = false
        val msgs = conv.messages.map {
            if (it.id == msgId) {
                changed = true
                transform(it)
            } else it
        }
        if (!changed) return
        val newConv = conv.copy(messages = msgs, updatedAt = nowMillis())
        store = store.copy(conversations = store.conversations.map { if (it.id == convId) newConv else it })
        if (persist) conversationStore.save(store).onFailure { notice = "会话未能保存。${it.message.orEmpty()}" }
    }

    private suspend fun prepareReferences(
        text: String,
        conversationId: String,
        userId: String,
        searchEnabled: Boolean,
        original: ChatMessage?,
        attachments: List<PastedAttachment>,
        includeMemory: Boolean = true,
    ) = coroutineScope {
        generationStatus = "准备上下文"
        val search = async {
            if (!searchEnabled) "" else withTimeoutOrNull(8_000) {
                buildWebSearchContext(text)
            } ?: run {
                notice = "联网搜索超时，本轮将使用现有上下文回答"
                ""
            }
        }
        val memory = if (includeMemory) withTimeoutOrNull(2_500) { buildMemoryContext(text, conversationId) }.orEmpty() else ""
        val extra = original?.attachmentReference ?: if (attachments.none {
            it.kind == "text" && it.textContent.length > ATTACHMENT_INLINE_LIMIT_CHARS
        }) "" else {
            generationStatus = "检索长附件"
            withTimeoutOrNull(12_000) { buildSemanticAttachmentContext(text, attachments) } ?: run {
                notice = "长附件检索超时，本轮仅使用已附加的文本片段"
                ""
            }
        }
        if (!search.isCompleted) generationStatus = "正在联网搜索"
        val context = search.await()
        val links = context.lineSequence().filter { it.startsWith("   链接：") }
            .map { it.substringAfter("链接：").trim() }.distinct().take(5).toList()
        if (extra.isNotEmpty() && original == null || links.isNotEmpty()) {
            updateMessage(conversationId, userId, persist = true) {
                it.copy(attachmentReference = extra, searchLinks = (it.searchLinks + links).distinct().takeLast(20))
            }
        }
        Triple(memory, extra, context)
    }

    /** 使用免费 Bing 网页搜索（HTML 解析，RSS 兜底），返回可注入系统提示词的上下文；失败时提示但不阻断对话。 */
    private suspend fun buildWebSearchContext(query: String): String {
        val q = MobileChatPolicy.extractSearchQuery(query)
        if (q.isEmpty()) return ""
        return try {
            val results = webSearchClient.search(q, maxResults = 5, supplement = config.settings.duckDuckGoEnabled)
            MobileChatPolicy.formatSearchContext(q, results)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            notice = "联网搜索暂时不可用，已直接回答：${t.message?.take(90) ?: "网络异常"}"
            MobileChatPolicy.formatSearchContext(q, emptyList())
        }
    }

    private suspend fun hydrateHistoryImages(messages: List<ChatMessage>, model: String): List<ChatMessage> {
        val latest = messages.indexOfLast { it.role == Role.USER && !it.guidance }
        val current = messages.getOrNull(latest)
        val keepPreviousMedia = current?.attachments.orEmpty().none { it.kind == "audio" || it.kind == "video" }
        val previous = if (keepPreviousMedia) messages.indexOfLast { m ->
            m.role == Role.USER && m.attachments.any { it.kind == "audio" || it.kind == "video" }
        } else -1
        val omni = "nvidia/nemotron-3-nano-omni-30b-a3b-reasoning"
        val direct = parseDirectModelKey(model)
        val openAi = direct != null && config.directProviders.any { it.id == direct.first && it.protocol == ProtocolType.OPENAI }
        val allowAudio = openAi || (direct == null && (modelInfo(model)?.nativeAudio ?: (model == omni)))
        val allowVideo = modelInfo(model)?.nativeVideo == true || (openAi && direct?.second == omni)
        val bounded = messages.mapIndexed { index, message ->
            if (message.attachments.none { it.kind == "audio" || it.kind == "video" }) message
            else message.copy(attachments = message.attachments.map {
                it.copy(audioBase64 = if ((index == previous || index == latest) && allowAudio) it.audioBase64 else "",
                    videoBase64 = if ((index == previous || index == latest) && allowVideo) it.videoBase64 else "",
                    videoTargetModel = if (it.kind == "video" && allowVideo) direct?.second ?: model else "")
            })
        }
        if (bounded.none { m -> m.attachments.any { a ->
                listOf(a.imageBase64, a.videoBase64, a.audioBase64).any { com.abzmdbzb.chat.core.store.ImageBlobs.isRef(it) }
            } }) return bounded
        return withContext(Dispatchers.IO) { com.abzmdbzb.chat.core.store.ImageBlobs.hydrate(bounded) }
    }

    private fun appendSystemPrompt(cfg: GatewayConfig, extra: String): GatewayConfig {
        if (extra.isBlank()) return cfg
        val merged = listOf(cfg.settings.systemPrompt.trim(), extra.trim())
            .filter { it.isNotEmpty() }.joinToString("\n\n")
        return cfg.copy(settings = cfg.settings.copy(systemPrompt = merged))
    }

    /** 上游返回真实 promptTokens 时，按已采集的分类占比校准上下文用量。 */
    private fun recordUsage(id: String, usage: UsageInfo?, limitTokens: Int = 0) {
        val promptTokens = usage?.promptTokens?.takeIf { it > 0 } ?: return
        val cachedTokens = usage.cachedTokens.coerceIn(0, promptTokens)
        val current = contextUsageFor(id)
        val resolvedLimit = limitTokens.takeIf { it > 0 }
            ?: current?.limitTokens?.takeIf { it > 0 }
            ?: modelInfo(activeChatModel)?.contextLength ?: 0
        usageByConversation[id] = if (current != null) {
            current.withReported(promptTokens).copy(limitTokens = resolvedLimit, cachedPromptTokens = cachedTokens)
        } else {
            ContextUsageSnapshot(
                reportedPromptTokens = promptTokens,
                cachedPromptTokens = cachedTokens,
                limitTokens = resolvedLimit,
                model = activeChatModel,
            )
        }
    }

    private fun admitConversation(updated: Conversation, activate: Boolean): Boolean {
        val exists = store.conversations.any { it.id == updated.id }
        val next = store.copy(
            conversations = if (exists) {
                store.conversations.map { if (it.id == updated.id) updated else it }
            } else {
                // 草稿第一次发送才正式加入会话列表，并在所属项目里排最前。
                listOf(updated) + store.conversations
            },
            activeId = if (activate) updated.id else store.activeId,
        )
        conversationStore.save(next).onFailure {
            notice = "会话保存失败，尚未发送。${it.message.orEmpty()}"
            return false
        }
        if (notice == GATEWAY_NOT_SENT && next.activeId == updated.id) notice = null
        if (notice != null && next.activeId == updated.id) {
            val previous = store.conversations.firstOrNull { it.id == updated.id }
            if (notice == previous?.currentRun()?.error || notice == previous?.messages?.lastOrNull()?.error) notice = null
        }
        store = next
        if (draftConversation?.id == updated.id) draftConversation = null
        return true
    }

    private fun queuedTarget(conv: Conversation, media: String = ""): QueueTarget {
        val agent = if (media.isEmpty()) chatAgent(conv) else null
        val key = if (conv.id.startsWith("pirten_")) PirtenBackend.MODEL else if (media.isEmpty()) chatModel(agent)
            else effectiveMediaModel(media)?.id.orEmpty()
        val providerId = if (media.isEmpty()) parseDirectModelKey(key)?.first else null
        val url = if (conv.id.startsWith("pirten_")) PirtenBackend.URL else if (providerId == null) config.settings.gatewayUrl
            else config.directProviders.firstOrNull { it.id == providerId }?.baseUrl.orEmpty()
        return QueueTarget(
            model = key, endpoint = url,
            workspace = if (agent != null) workspaceFor(conv) else null,
            agentId = agent?.id.orEmpty(),
            access = config.settings.agentAccessMode.takeIf { agent != null },
            exemptTools = if (agent != null && config.settings.agentAccessMode == AgentAccessMode.ASK)
                (config.settings.alwaysAllowTools + conv.approvedTools).toSet() else emptySet(),
        )
    }

    fun sendMessage(
        raw: String,
        pastedAttachments: List<PastedAttachment> = emptyList(),
        targetConversationId: String? = null,
        activate: Boolean = true,
    ): SendResult = startMessage(raw, pastedAttachments, targetConversationId, activate)

    private fun startPirten(conv: Conversation, text: String, activate: Boolean): SendResult {
        val runner = pirtenBackend ?: return SendResult.REJECTED
        val token = pirtenKeys[conv.id] ?: return SendResult.REJECTED
        val session = conv.pirten ?: PirtenSession(workspaceFor(conv).path.trim())
        val codexModel = session.model.ifBlank { PirtenBackend.MODEL }
        val user = ChatMessage(role = Role.USER, content = text)
        val reply = ChatMessage(role = Role.ASSISTANT, model = "Pirten / $codexModel", generationStartedAtMs = nowMillis())
        val updated = conv.copy(messages = conv.messages + user + reply, updatedAt = nowMillis(), pirten = session,
            title = if (conv.messages.isEmpty()) text.lineSequence().first().take(24) else conv.title)
        if (!admitConversation(updated, activate)) return SendResult.REJECTED
        val readOnly = config.settings.agentAccessMode == AgentAccessMode.READ_ONLY
        generationStartedAtMs = reply.generationStartedAtMs
        generatingConversationId = conv.id
        generatingMessageId = reply.id
        generationStatus = "正在连接本机 Codex CLI"
        guidanceAvailable = false
        chatJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var failure: String? = null
            try {
                yield()
                runner.run(conv.id, session, token, text, readOnly, model = codexModel, effort = session.effort, persist = { state ->
                    val current = store.conversations.firstOrNull { it.id == conv.id } ?: throw CancellationException()
                    check(admitConversation(current.copy(pirten = state), false)) { "会话检查点保存失败，已暂停" }
                }, render = { content, status, usage ->
                    generationStatus = status
                    updateMessage(conv.id, reply.id, false) {
                        it.copy(content = content, usage = usage ?: it.usage,
                            generationDurationMs = (nowMillis() - reply.generationStartedAtMs).coerceAtLeast(1L))
                    }
                }, approve = { name, details ->
                    val request = PendingToolApproval(newId("codex"), name, "Codex CLI 请求本次授权", details,
                        workspace = session.directory, model = reply.model, goal = text, deferred = CompletableDeferred())
                    pendingApproval = request
                    try {
                        request.deferred.await() == ApprovalDecision.ALLOW_ONCE &&
                            generatingConversationId == conv.id && pirtenKeys[conv.id] == token &&
                            workspaceFor(updated).path.trim() == session.directory &&
                            config.settings.agentAccessMode != AgentAccessMode.READ_ONLY
                    } finally {
                        if (pendingApproval?.id == request.id) pendingApproval = null
                    }
                })
            } catch (e: CancellationException) {
                failure = "已停止 Codex 任务，保留当前对话"
                throw e
            } catch (e: Exception) {
                failure = if (e is IllegalStateException) e.message?.replace(token, "[已隐藏]") ?: "Codex 任务中断"
                    else "无法连接本机 Codex CLI，请检查安装、项目权限和独立配置。未切换上游。"
            } finally {
                updateMessage(conv.id, reply.id, true) {
                    it.copy(error = failure, generationStartedAtMs = 0L, generationDurationMs = nowMillis() - reply.generationStartedAtMs)
                }
                if (failure != null) {
                    notice = failure
                    if (queuedMessages.isNotEmpty()) queuePaused = true
                }
                generatingMessageId = null
                generatingConversationId = null
                generationStartedAtMs = 0L
                generationStatus = ""
                stopping = false
                dispatchNextQueuedMessage()
            }
        }
        return SendResult.ACCEPTED
    }

    private fun startMessage(
        raw: String,
        pastedAttachments: List<PastedAttachment> = emptyList(),
        targetConversationId: String? = null,
        activate: Boolean = true,
        original: ChatMessage? = null,
        resume: TaskRun? = null,
    ): SendResult {
        val text = raw.trim()
        var attachments = original?.attachments ?: pastedAttachments.map { it.toChatAttachment() }
        if (text.isEmpty() && attachments.isEmpty()) return SendResult.REJECTED
        val desktopUi = workspaceMode
        val baseCfg = config
        val conv = if (targetConversationId != null) {
            findConversation(targetConversationId) ?: return SendResult.REJECTED
        } else activeConversation()
        val lockedMode = conv.modeId.takeIf { it.isNotBlank() }?.let { id -> modeById(id) }
        if (conv.modeId.isNotBlank() && lockedMode == null) {
            notice = "当前会话绑定的模式不存在或已删除（${conv.modeId}），无法继续发送"
            return SendResult.REJECTED
        }
        val activeModePrompt = lockedMode?.let { it.systemPrompt.trim().ifBlank { "你当前处于「${it.name}」模式。" } }
        val pirten = conv.id.startsWith("pirten_") && (conv.pirten?.channel ?: "openai") == "openai"
        val isPirtenGemini = conv.id.startsWith("pirten_") && conv.pirten?.channel == "gemini"
        if (isPirtenGemini) {
            val geminiKey = pirtenKeys[conv.id].orEmpty()
            when {
                !desktopUi || geminiKey.isBlank() -> {
                    notice = "请从侧栏「Pirten 编程」填写 Gemini 分组密钥"
                    return SendResult.REJECTED
                }
                text.contains(geminiKey) -> {
                    notice = "消息可能含有密钥，已阻止发送"
                    return SendResult.REJECTED
                }
            }
            currentPirtenGeminiKey = geminiKey
        }
        if (pirten) {
            val reason = when {
                !desktopUi || conv.id !in pirtenKeys -> "请从侧栏「Pirten 编程」为本会话填写临时密钥"
                pirtenBackend == null -> "当前平台未接入本机 Codex CLI"
                text.contains(pirtenKeys.getValue(conv.id)) || PirtenBackend.secret.containsMatchIn(text) -> "消息可能含有密钥，已阻止发送"
                conv.pirten != null && conv.pirten.directory != workspaceFor(conv).path.trim() -> "请恢复此 Codex 会话原来的项目目录"
                workspaceFor(conv).path.isBlank() -> "请先选择可公开的个人项目目录"
                conv.runs.any { it.workspaceDir != workspaceFor(conv).path.trim() } -> "项目目录已变更，请恢复原目录或新建 Pirten 会话"
                attachments.isNotEmpty() -> "Pirten 仅接收文字，请使用项目内的本地文件工具"
                original != null -> "Pirten 不重复发送历史提问，请直接补充任务"
                else -> null
            }
            if (reason != null) {
                notice = reason
                return SendResult.REJECTED
            }
        }
        if (!desktopUi && (attachments.any { it.kind !in setOf("image", "text", "audio", "video") } ||
                pastedAttachments.any { it.kind == "text" && it.textContent.isBlank() })) {
            notice = "无法读取这个附件。请选择图片或能提取文字的文档。"
            return SendResult.REJECTED
        }
        if (attachments.any { (it.kind == "image" && it.imageBase64.isBlank()) ||
                (it.kind == "file" && (it.path.isBlank() || !fileExists(it.path))) ||
                (it.kind == "text" && original != null && original.attachmentContext.isBlank()) }) {
            notice = "附件内容缺失，请重新选择附件后发送。"
            return SendResult.REJECTED
        }
        // 生成中不丢弃输入：进入该对话的排队列表，当前轮结束后自动顺序发送
        if (generatingConversationId != null) {
            if (original != null) return SendResult.REJECTED
            if (queuedMessages.size >= 20) {
                notice = "排队消息已达上限（20 条），请等待当前回复完成"
                return SendResult.REJECTED
            }
            queuedMessages = queuedMessages + QueuedOutgoingMessage(
                conversationId = conv.id, text = text, attachments = pastedAttachments, target = queuedTarget(conv),
            )
            return SendResult.QUEUED
        }
        if (pirten) return startPirten(conv, text, activate)
        val agent = chatAgent(conv)
        // 模式会话只使用模式专有指令；普通桌面端保持“智能体提示词 + 用户自定义提示词”；
        // 移动端普通对话为豆包式纯对话：明确声明无 Agent/工具能力，避免旧会话历史诱导模型自称具备本地工具。
        var mergedPrompt = when {
            activeModePrompt != null -> activeModePrompt
            desktopUi -> listOf(agent?.systemPrompt.orEmpty().trim(), baseCfg.settings.systemPrompt.trim())
                .filter { it.isNotEmpty() }.joinToString("\n\n")
            else -> listOf(
                MobileChatPolicy.buildPrompt(currentDateTimeText()),
                baseCfg.settings.systemPrompt.trim(),
            ).filter { it.isNotEmpty() }.joinToString("\n\n")
        }
        var modelKey = if (isPirtenGemini) {
            directModelKey(PIRTEN_GEMINI_PROVIDER_ID, conv.pirten?.model.orEmpty().ifBlank { PirtenBackend.GEMINI_DEFAULT_MODEL })
        } else chatModel(agent)
        // 外部插件可完整改写普通对话发送前的系统提示词与模型选择；模式会话不加载公共插件 hook
        if (lockedMode == null) runCatching {
            val hookPayload = buildJsonObject {
                put("systemPrompt", mergedPrompt)
                put("userText", text)
                put("model", modelKey)
                put("conversationId", conv.id)
                put("platform", platformName())
            }.toString()
            val out = externalPlugins.dispatch("chat:beforeSend", hookPayload)
            Json.parseToJsonElement(out) as? JsonObject
        }.getOrNull()?.let { hooked ->
            hooked["systemPrompt"]?.jsonPrimitive?.contentOrNull?.let { mergedPrompt = it }
            hooked["model"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let { modelKey = it }
        }
        val cfg = baseCfg.copy(settings = baseCfg.settings.copy(systemPrompt = mergedPrompt))
        if (modelKey.isEmpty()) {
            notice = when {
                gatewayState != GatewayConnectionState.ONLINE -> GATEWAY_NOT_SENT
                availableModelOptions().isEmpty() -> "暂无可用模型，请在设置中检查模型服务"
                else -> "请先选择模型"
            }
            return SendResult.REJECTED
        }
        val directPair = parseDirectModelKey(modelKey)
        val backend: ChatBackend
        val displayModel: String
        var resolvedGatewayModel: String? = null
        if (directPair != null && directPair.first == PIRTEN_GEMINI_PROVIDER_ID) {
            if (currentPirtenGeminiKey.isBlank()) {
                notice = "请先填写 Gemini 分组密钥"
                return SendResult.REJECTED
            }
            backend = pirtenGeminiBackend
            displayModel = "Pirten / ${directPair.second}"
        } else if (directPair != null) {
            val provider = baseCfg.directProviders.firstOrNull { it.id == directPair.first && it.enabled }
            if (provider == null) {
                notice = "所选第三方模型服务已删除或停用，请重新选择模型"
                return SendResult.REJECTED
            }
            val providerName = provider.name.trim().ifBlank { "第三方服务" }
            if (provider.models.isNotEmpty() && directPair.second !in provider.models) {
                notice = "模型 ${directPair.second} 已不在「$providerName」的模型列表中，请重新选择"
                return SendResult.REJECTED
            }
            if (provider.baseUrl.isBlank() || (provider.protocol != ProtocolType.OLLAMA && provider.apiKey.isBlank())) {
                notice = "「$providerName」配置不完整：请到「设置 → 模型」填写 Base URL 与 API Key"
                return SendResult.REJECTED
            }
            backend = directApiBackend
            displayModel = "$providerName / ${directPair.second}"
        } else {
            if (gatewayState == GatewayConnectionState.OFFLINE) {
                notice = GATEWAY_NOT_SENT
                return SendResult.REJECTED
            }
            val available = remoteModels.map { it.id }
            val aliasMap = remoteModels.associate { it.id to it.aliases }
            val validation = ModelValidator.validate(modelKey, available, aliasMap)
            if (!validation.valid) {
                notice = validation.message
                return SendResult.REJECTED
            }
            val resolved = validation.exactId ?: modelKey
            resolvedGatewayModel = resolved
            backend = if (catalog.serviceDefaults) builtInModels else remoteGateway
            displayModel = resolved
        }
        val model = resolvedGatewayModel ?: modelKey
        val modelMeta = modelInfo(model)
        val omni = "nvidia/nemotron-3-nano-omni-30b-a3b-reasoning"
        val directOpenAi = directPair != null && baseCfg.directProviders.any { it.id == directPair.first && it.protocol == ProtocolType.OPENAI }
        val nativeVideo = modelMeta?.nativeVideo == true || (directOpenAi && directPair?.second == omni)
        val nativeAudio = directOpenAi || (directPair == null && (modelMeta?.nativeAudio ?: (model == omni)))
        if (directPair == null && attachments.sumOf { it.audioBase64.length.toLong() + it.videoBase64.length + it.imageBase64.length } > 7_500_000L &&
            attachments.any { it.kind == "audio" || (it.kind == "video" && nativeVideo) }) {
            notice = "本轮媒体合计过大，请压缩或分批发送。"
            return SendResult.REJECTED
        }
        if (attachments.any { it.kind == "video" } && !nativeVideo) {
            if (!desktopUi || attachments.any { it.kind == "video" && (it.path.isBlank() || !fileExists(it.path)) }) {
                notice = "需要支持原生视频的模型和网关，或选择直连 NVIDIA Omni。"
                return SendResult.REJECTED
            }
            attachments = attachments.map { if (it.kind == "video") it.copy(kind = "file", videoBase64 = "") else it }
        }
        if (attachments.any { it.kind == "audio" } && !nativeAudio) {
            notice = "当前模型或协议未声明音频输入，请切换到支持音频的模型。"
            return SendResult.REJECTED
        }
        if (modelMeta?.vision == false && attachments.any { it.kind == "image" }) {
            notice = "当前模型不支持看图，请选择支持图片的模型。"
            return SendResult.REJECTED
        }
        // 最大输出默认使用当前模型元数据支持的最大值；上游未公布时保持 null，由上游决定
        val modelMetaMaxOutput = modelMeta?.maxOutputTokens?.takeIf { it > 0 }
        val modelGeneration = cfg.settings.generationFor(model)
        // 上下文默认不限制（直接使用模型最大上下文）；用户调小时不会超过模型元数据上限
        val configuredContextTokens = resolveContextWindowTokens(modelGeneration.contextWindowTokens, modelMeta?.contextLength)
        // 未手动限制时按模型元数据取真实上下文；用于 Agent 预算精算和首次历史裁剪
        val effectiveContextTokens = configuredContextTokens.takeIf { it > 0 }
            ?: modelMeta?.contextLength?.takeIf { it > 0 }
            ?: 0
        val initialInputTokens = ContextWindow.initialInputTokenBudget(effectiveContextTokens, modelMetaMaxOutput)

        val attachmentContext = original?.attachmentContext ?: buildAttachmentContext(
            if (desktopUi) pastedAttachments else pastedAttachments.map { it.copy(path = "") },
        )
        val runId = resume?.id ?: newId("run")
        val userMsg = if (resume != null) requireNotNull(original) else ChatMessage(
            role = Role.USER, content = text, attachments = attachments, attachmentContext = attachmentContext,
            attachmentReference = original?.attachmentReference.orEmpty(), runId = runId,
        )
        val inputMessages = if (resume != null) conv.messages else conv.messages + userMsg
        val modelHistory = when {
            resume != null -> conv.messages
            original != null -> conv.messages.takeWhile { it.id != original.id } + userMsg
            else -> inputMessages
        }
        val isFirstUser = conv.messages.none { it.role == Role.USER }
        val titleSource = text.ifBlank { attachments.firstOrNull()?.name ?: "新对话" }
        val title = if (isFirstUser) titleSource.replace("\n", " ").take(24) else conv.title
        val toolRegistry = pluginManager.toolRegistry
        val accessMode = cfg.settings.agentAccessMode
        // 移动端定位为豆包式纯对话客户端：不提供 Agent 工具循环、MCP/Skill、工作区与本地命令能力
        val allAgentTools = if (agent != null) toolRegistry?.list().orEmpty() else emptyList()
        // 只读权限模式：只向模型提供只读工具
        val agentTools = if (accessMode == AgentAccessMode.READ_ONLY) allAgentTools.filter { it.readOnly } else allAgentTools
        // 模式会话：桌面端只要模式白名单里有内置工具/技能，或配置了启用的 MCP，就进入 Agent 循环
        val modePreviewTools = if (lockedMode != null) modeToolPreview(lockedMode.id) else emptyList()
        val modeHasTools = lockedMode != null && desktopUi &&
            (modePreviewTools.isNotEmpty() || lockedMode.mcpServers.any { it.enabled })
        val useAgent = if (lockedMode != null) modeHasTools else agent != null && agentTools.isNotEmpty()
        if (useAgent && modelMeta?.tools == false) {
            notice = if (lockedMode != null) "当前模式需要工具调用，但所选模型不支持工具调用。请切换支持工具的模型。"
            else "当前模型不支持工具调用。请选择支持工具的模型，或关闭智能体后聊天。"
            return SendResult.REJECTED
        }
        val taskAgentId = if (lockedMode != null) "mode:${lockedMode.id}" else agent?.id.orEmpty()
        if (resume != null && (!useAgent || resume.model != model || resume.agentId != taskAgentId)) {
            notice = if (lockedMode != null) "请恢复原任务的模型和模式后继续。" else "请恢复原任务的模型和智能体后继续。"
            return SendResult.REJECTED
        }
        if (useAgent) {
            val historyRaw = sanitizeHistoryForModel(modelHistory.filterNot {
                it.role == Role.ASSISTANT && it.content.isBlank() && it.reasoning.isBlank() && it.toolCalls.isEmpty()
            })
            val runWorkspaceDir = workspaceFor(conv).path.trim().ifBlank { effectiveWorkspaceDir() }
            generationStartedAtMs = nowMillis()
            val task = (resume ?: TaskRun(
                id = runId, goalId = userMsg.id, workspaceId = workspaceFor(conv).id,
                workspaceDir = runWorkspaceDir, model = model, accessMode = accessMode.name, agentId = taskAgentId,
            )).let { it.copy(
                stage = TaskStage.PREPARING, error = null, activeCallId = "", preview = null,
                events = it.events + TaskEvent(
                    generationStartedAtMs, TaskStage.PREPARING, messageId = userMsg.id,
                    approval = if (resume?.stage == TaskStage.REVIEW) "REVIEWED" else "",
                ),
            ) }
            val updated = conv.copy(
                messages = inputMessages, updatedAt = nowMillis(), model = model, title = title,
                agentId = agent?.id ?: conv.agentId,
                runs = conv.runs.filterNot { it.id == runId } + task, plan = task.plan,
            )
            if (!admitConversation(updated, activate)) {
                generationStartedAtMs = 0L
                return SendResult.REJECTED
            }
            generatingConversationId = updated.id
            chatJob = scope.launch(streamProgress, start = CoroutineStart.UNDISPATCHED) {
                // 任务启动时绑定所属工作区：用户切到其他工作区浏览时，后台任务仍读写原工作区。
                val previousRunRoot = AgentWorkspace.runRoot
                AgentWorkspace.runRoot = runWorkspaceDir
                val session = ChatAgentSession(updated.id, task, backend)
                activeAgentSession = session
                guidanceAvailable = true
                try {
                    yield()
                    val searchAllowed = lockedMode == null || ModeToolGroups.SEARCH in lockedMode.toolGroups
                    val (memoryContext, attachmentExtra, searchContext) = prepareReferences(
                        text, updated.id, userMsg.id, cfg.settings.webSearchEnabled && searchAllowed, original, pastedAttachments,
                        includeMemory = lockedMode == null,
                    )
                    val recoveryContext = if (resume == null) "" else buildString {
                        appendLine("从任务检查点继续，保留原目标和所有补充要求。先核对已有工具回执，勿重复执行已产生副作用的操作。")
                        resume.plan.forEach { appendLine("${it.status.label} ${it.title}") }
                        resume.error?.let { appendLine("中断时的状态 $it") }
                    }
                    val referenceContext = listOf(memoryContext, attachmentExtra, searchContext, recoveryContext)
                        .filter { it.isNotBlank() }
                        .joinToString("\n\n")
                    val runCfg = if (backend === builtInModels) cfg else cfg.copy(
                        settings = AgentModelPolicy.applyForAgent(cfg.settings, model, modelMeta),
                    )
                    val modeScope = if (lockedMode != null) {
                        runCatching { buildModeToolScope(lockedMode, runWorkspaceDir, accessMode) }.getOrElse { t ->
                            throw IllegalStateException("模式能力初始化失败：${t.message ?: "未知错误"}", t)
                        }
                    } else null
                    if (modeScope != null && modeScope.mcpErrors.isNotEmpty() && notice == null) {
                        notice = "部分 MCP 连接失败：${modeScope.mcpErrors.take(2).joinToString("；")}"
                    }
                    val runtime = AgentRuntime(
                        backend, modeScope?.registry ?: toolRegistry!!, maxSteps = (AgentRuntime.MAX_STEPS - task.steps).coerceAtLeast(0),
                        contextTokens = effectiveContextTokens,
                        historySummarizer = LlmHistorySummarizer(
                            backend,
                            resolveModel = { resolveSmallModelTarget(it, task = AuxiliaryTask.SUMMARY) },
                        ),
                        trajectory = trajectorySink(updated.id),
                    )
                    val activeGoal = SessionGoal(updated.goal, updated.goalMaxRounds)
                        .takeIf { it.isActive && updated.goalRounds < it.maxRounds }
                    val skills = if (modeScope != null) modeScope.skills else withContext(Dispatchers.Default) {
                        SkillCatalog.discover(runWorkspaceDir, cfg.settings.skillsDir)
                    }
                    val runTools = modeScope?.tools ?: agentTools
                    val history = hydrateHistoryImages(historyRaw, model)
                    val run = runtime.run(
                        runCfg, model, history, runTools, session, skills, accessMode, displayModel,
                        maxOutputTokens = modelMetaMaxOutput,
                        referenceContext = referenceContext,
                        onContextUsage = { snapshot ->
                            usageByConversation[updated.id] = snapshot.copy(
                                limitTokens = effectiveContextTokens,
                                model = displayModel,
                            )
                        },
                        goal = activeGoal,
                        goalEvaluator = activeGoal?.let { g ->
                            GoalEvaluator { goal, hist ->
                                val verdict = evaluateSessionGoal(goal, hist, model)
                                if (verdict != GoalVerdict.CONTINUE) clearSessionGoal(updated.id)
                                verdict
                            }
                        },
                        onGoalRound = { round -> updateGoalRound(updated.id, round) },
                        modePrompt = activeModePrompt,
                    )
                    if (run.success) {
                        session.finish()
                        maybeGenerateConversationTitle(updated.id, isFirstUser, title, text, model, run.content)
                    } else finalizeStopped(updated.id, if (run.needsReview) TaskStage.REVIEW else TaskStage.FAILED, run.error ?: "任务未完成")
                } catch (ce: CancellationException) {
                    finalizeStopped(updated.id, TaskStage.CANCELLED, "已停止生成")
                } catch (t: Throwable) {
                    finalizeStopped(updated.id, TaskStage.INTERRUPTED, t.message ?: "Agent 运行出错")
                } finally {
                    AgentWorkspace.runRoot = previousRunRoot
                    pendingApproval = null
                    activeTools = emptyList()
                    if (activeAgentSession === session) {
                        activeAgentSession = null
                        guidanceAvailable = false
                    }
                    generatingMessageId = null
                    generatingConversationId = null
                    generationStartedAtMs = 0L
                    generationStatus = ""
                    stopping = false
                    scheduleMemoryIndex(updated.id)
                    if (store.activeId != updated.id && notice == null) {
                        val title = store.conversations.firstOrNull { it.id == updated.id }?.title ?: updated.title
                        notice = "后台任务已结束：$title"
                    }
                    dispatchNextQueuedMessage()
                }
            }
            return SendResult.ACCEPTED
        }

        val startedAt = nowMillis()
        val assistantMsg = ChatMessage(
            role = Role.ASSISTANT, content = "", model = displayModel,
            generationStartedAtMs = startedAt, runId = runId,
        )
        val plainHistory = if (desktopUi) sanitizeHistoryForModel(modelHistory) else MobileChatPolicy.cleanHistory(modelHistory)
        val trimmedHistory = ContextWindow.trimToTokenBudget(
            plainHistory.filterNot {
                it.role == Role.ASSISTANT && it.content.isBlank() && it.reasoning.isBlank() && it.toolCalls.isEmpty()
            },
            initialInputTokens,
        )
        // 模型请求需要真实 base64：在后台 IO 线程把水合外置 blob 还原出来
        val trimmedForModel = trimmedHistory
        val updated = conv.copy(
            title = title,
            messages = inputMessages + assistantMsg, plan = emptyList(),
            updatedAt = nowMillis(),
            model = model,
            agentId = agent?.id ?: conv.agentId,
        )
        if (!admitConversation(updated, activate)) return SendResult.REJECTED
        generationStartedAtMs = startedAt
        generatingConversationId = updated.id
        generatingMessageId = assistantMsg.id

        chatJob = scope.launch(streamProgress, start = CoroutineStart.UNDISPATCHED) {
            try {
                yield()
                val searchAllowed = lockedMode == null || ModeToolGroups.SEARCH in lockedMode.toolGroups
                val (memoryContext, attachmentExtra, searchContext) = prepareReferences(
                    text, updated.id, userMsg.id, cfg.settings.webSearchEnabled && searchAllowed, original, pastedAttachments,
                    includeMemory = lockedMode == null,
                )
                val runCfg = appendSystemPrompt(
                    cfg,
                    listOf(memoryContext, attachmentExtra, searchContext).filter { it.isNotBlank() }.joinToString("\n\n"),
                )
                trajectorySink(updated.id).let { emit ->
                    emit(TrajectoryDraft(TrajectoryKind.SYSTEM_PROMPT, "harness", runCfg.settings.systemPrompt, runId))
                    emit(TrajectoryDraft(TrajectoryKind.USER, "user", userMsg.content, runId))
                    listOf(memoryContext, attachmentExtra, searchContext).filter { it.isNotBlank() }.forEach { extra ->
                        emit(TrajectoryDraft(TrajectoryKind.CONTEXT_INJECTION, "harness", extra, runId))
                    }
                }
                usageByConversation[updated.id] = ContextUsageSnapshot.fromChars(
                    systemPromptChars = runCfg.settings.systemPrompt.length,
                    messagesChars = trimmedForModel.sumOf { it.content.length + it.reasoning.length + it.attachmentContext.length } +
                        listOf(memoryContext, attachmentExtra, searchContext).sumOf { it.length },
                    limitTokens = effectiveContextTokens,
                    model = displayModel,
                )
                generationStatus = "等待模型首段"
                val updates = StreamingReply(
                    publish = { content, reasoning, usage ->
                        recordUsage(updated.id, usage)
                        updateMessage(updated.id, assistantMsg.id, persist = false) { m ->
                            val elapsed = (nowMillis() - startedAt).coerceAtLeast(0L)
                            m.copy(
                                content = content, reasoning = reasoning, usage = usage ?: m.usage,
                                firstDeltaMs = m.firstDeltaMs ?: elapsed.takeIf { content.isNotEmpty() || reasoning.isNotEmpty() },
                                generationDurationMs = elapsed,
                            )
                        }
                    },
                    paceMs = AgentRuntime.PACING_WINDOW_MS,
                )
                val ticker = scope.launch {
                    while (isActive) {
                        kotlinx.coroutines.delay(24L)
                        if (updates.hasPendingReveal) updates.advancePacing(nowMillis())
                    }
                }
                val result = try {
                    backend.chat(
                        config = runCfg,
                        model = model,
                        messages = hydrateHistoryImages(trimmedForModel, model),
                        systemPrompt = runCfg.settings.systemPrompt,
                        maxOutputTokens = modelMetaMaxOutput,
                        onDelta = { updates.accept(it) },
                    )
                } finally {
                    ticker.cancel()
                    updates.flush()
                }
                if (!result.success && queuedMessages.isNotEmpty()) queuePaused = true
                updateMessage(updated.id, assistantMsg.id, persist = true) { m ->
                    val rawContent = result.content.ifEmpty { m.content }
                    val finalContent = if (desktopUi) rawContent else {
                        MobileChatPolicy.cleanAssistantOutput(rawContent).ifBlank {
                            if (rawContent.isBlank()) "" else "刚才的回复格式异常，已忽略，请再试一次。"
                        }
                    }
                    m.copy(
                        content = finalContent,
                        reasoning = result.reasoning.ifEmpty { m.reasoning },
                        usage = result.usage ?: m.usage,
                        model = result.model.ifBlank { m.model }, requestId = result.requestId,
                        attempts = result.attempts, attemptId = result.attemptId,
                        error = if (result.success) null else result.error ?: "模型未返回完整回复",
                        generationDurationMs = (nowMillis() - startedAt).coerceAtLeast(1L),
                        generationStartedAtMs = 0L,
                    )
                }
                val finalUsage = result.usage ?: updates.usage
                trajectorySink(updated.id).let { emit ->
                    val source = result.model.ifBlank { displayModel }
                    emit(TrajectoryDraft(TrajectoryKind.ASSISTANT, source, result.content, runId, assistantMsg.id))
                    if (result.reasoning.isNotBlank()) {
                        emit(TrajectoryDraft(TrajectoryKind.REASONING, source, result.reasoning, runId, assistantMsg.id))
                    }
                    if (finalUsage != null) {
                        emit(
                            TrajectoryDraft(
                                TrajectoryKind.USAGE, source,
                                "输入 ${finalUsage.promptTokens} / 输出 ${finalUsage.completionTokens} / 缓存读取 ${finalUsage.cachedTokens}",
                                runId, assistantMsg.id,
                                inputTokens = finalUsage.promptTokens, outputTokens = finalUsage.completionTokens,
                                cachedTokens = finalUsage.cachedTokens,
                            ),
                        )
                    }
                }
                recordUsage(updated.id, finalUsage, effectiveContextTokens)
                if (result.success) {
                    maybeGenerateConversationTitle(updated.id, isFirstUser, title, text, model, result.content)
                }
            } catch (ce: CancellationException) {
                updateMessage(updated.id, assistantMsg.id, persist = true) { m ->
                    m.copy(
                        error = "已停止生成",
                        generationDurationMs = (nowMillis() - startedAt).coerceAtLeast(1L),
                        generationStartedAtMs = 0L,
                    )
                }
            } catch (t: Throwable) {
                if (queuedMessages.isNotEmpty()) queuePaused = true
                updateMessage(updated.id, assistantMsg.id, persist = true) { m ->
                    m.copy(
                        error = t.message ?: "未知错误",
                        generationDurationMs = (nowMillis() - startedAt).coerceAtLeast(1L),
                        generationStartedAtMs = 0L,
                    )
                }
            } finally {
                if (generatingMessageId == assistantMsg.id) {
                    generatingMessageId = null
                    generatingConversationId = null
                    generationStartedAtMs = 0L
                    generationStatus = ""
                    stopping = false
                    if (store.activeId != updated.id && notice == null) {
                        val title = store.conversations.firstOrNull { it.id == updated.id }?.title ?: updated.title
                        notice = "后台任务已结束：$title"
                    }
                }
                scheduleMemoryIndex(updated.id)
                dispatchNextQueuedMessage()
            }
        }
        return SendResult.ACCEPTED
    }

    /** 用户在当前回复生成过程中发送补充/纠正指令：桌面端 Agent 会在下一步模型调用前立即生效。 */
    // ------------------------------------------------------------------
    // 图片 / 视频生成
    // ------------------------------------------------------------------

    /** 对话内生成工具桥接：模型调用 generate_image / generate_video 时由这里执行网关请求并回传媒体。 */
    private inner class ControllerMediaGenerationHost : MediaGenerationHost {
        override suspend fun mediaCatalog(): RemoteMediaModelsResponse {
            val cached = mediaModels
            if (cached.isNotEmpty()) return RemoteMediaModelsResponse(cached, defaultImageModel, defaultVideoModel)
            val url = config.settings.gatewayUrl
            val token = config.settings.gatewayToken
            val res = withContext(Dispatchers.Default) { remoteGateway.mediaModels(url, token) }
                .getOrElse { throw IllegalStateException("获取生成模型目录失败：${it.message ?: "网关暂不可用"}") }
            if (res.models.isEmpty()) throw IllegalStateException("网关暂未提供图片或视频生成模型，请确认服务端已配置生成渠道")
            if (url == config.settings.gatewayUrl && token == config.settings.gatewayToken) {
                scope.launch { applyMediaCatalog(res) }
            }
            return res
        }

        override fun defaultsFor(kind: String, catalog: RemoteMediaModelsResponse): MediaGenerationDefaults {
            val list = catalog.models.filter { it.kind == kind }
            val settings = config.settings
            val storedModel = if (kind == "image") settings.imageModel else settings.videoModel
            val preferredId = if (kind == "image") catalog.defaultImageModel else catalog.defaultVideoModel
            val model = list.firstOrNull { it.id == storedModel }
                ?: list.firstOrNull { it.id == preferredId }
                ?: list.firstOrNull()
                ?: return MediaGenerationDefaults()
            fun pick(options: List<String>, modelDefault: String, fallback: String): String {
                val allowed = options.filter { it.isNotBlank() }
                val chosen = modelDefault.takeIf {
                    it.isNotBlank() && (allowed.isEmpty() || allowed.any { o -> o.equals(it, true) })
                } ?: allowed.firstOrNull().orEmpty()
                if (chosen.isBlank()) return fallback
                return allowed.firstOrNull { it.equals(chosen, true) } ?: chosen
            }
            val ratio = pick(model.aspectRatios, model.defaultAspectRatio, if (kind == "image") "1:1" else "16:9")
            val size = pick(model.sizes, model.defaultSize, if (kind == "image") "1K" else "720P")
            val seconds = if (kind == "video") clampSeconds(5, model) else 0
            return MediaGenerationDefaults(model.id, ratio, size, seconds)
        }

        override suspend fun generateImage(
            request: MediaImageToolRequest,
            onProgress: (progress: Int, status: String) -> Unit,
        ): List<ChatMedia> {
            val url = config.settings.gatewayUrl
            val token = config.settings.gatewayToken
            onProgress(8, "正在生成图片")
            val res = withContext(Dispatchers.Default) {
                remoteGateway.generateImage(
                    url, token,
                    RemoteImageRequest(
                        model = request.model,
                        prompt = request.prompt,
                        aspectRatio = request.aspectRatio,
                        size = request.size,
                        n = 1,
                    ),
                )
            }.getOrElse { throw IllegalStateException("图片生成失败：${it.message ?: "网关请求失败"}") }
            if (!res.success || res.images.isEmpty()) throw IllegalStateException(res.error ?: "图片生成失败")
            val mediaList = ArrayList<ChatMedia>()
            val total = res.images.size
            res.images.forEachIndexed { index, img ->
                onProgress(60 + index * 35 / total.coerceAtLeast(1), "正在下载图片 ${index + 1}/$total")
                var bytes: ByteArray? = null
                if (img.fileUrl.isNotBlank()) {
                    bytes = withContext(Dispatchers.Default) { remoteGateway.downloadMediaBytes(url, token, img.fileUrl) }.getOrNull()
                }
                if ((bytes == null || bytes.isEmpty()) && img.url.isNotBlank()) {
                    bytes = withContext(Dispatchers.Default) { remoteGateway.downloadMediaBytes(url, token, img.url) }.getOrNull()
                }
                if (bytes == null || bytes.isEmpty()) return@forEachIndexed
                mediaList.add(
                    ChatMedia(
                        kind = "image",
                        fileUrl = img.fileUrl,
                        url = img.url,
                        base64 = Base64.Default.encode(bytes),
                        mime = img.mime.ifBlank { "image/png" },
                        aspectRatio = request.aspectRatio,
                        prompt = request.prompt,
                        model = res.model.ifBlank { request.model },
                        provider = res.providerName,
                    )
                )
            }
            if (mediaList.isEmpty()) throw IllegalStateException("图片生成完成，但下载图片失败")
            onProgress(100, "图片生成完成")
            return mediaList
        }

        override suspend fun generateVideo(
            request: MediaVideoToolRequest,
            onProgress: (progress: Int, status: String) -> Unit,
        ): ChatMedia {
            val url = config.settings.gatewayUrl
            val token = config.settings.gatewayToken
            onProgress(3, "正在创建视频任务")
            val created = withContext(Dispatchers.Default) {
                remoteGateway.createVideoTask(
                    url, token,
                    RemoteVideoRequest(
                        model = request.model,
                        prompt = request.prompt,
                        mode = "text",
                        seconds = request.seconds.toString(),
                        size = request.size,
                        aspectRatio = request.aspectRatio,
                    ),
                )
            }.getOrElse { throw IllegalStateException("视频任务创建失败：${it.message ?: "网关请求失败"}") }
            var taskId: String? = created.id.takeIf { it.isNotBlank() }
            try {
                var task = created
                var transientFailures = 0
                if (task.status == "queued" || task.status == "in_progress") {
                    val progress = task.progress.coerceAtLeast(5)
                    onProgress(progress, "视频生成中 $progress%")
                }
                while (task.status == "queued" || task.status == "in_progress") {
                    delay(2000)
                    val polled = withContext(Dispatchers.Default) { remoteGateway.videoTask(url, token, created.id) }
                    if (polled.isFailure) {
                        transientFailures++
                        if (transientFailures >= 5) throw IllegalStateException(polled.exceptionOrNull()?.message ?: "查询视频任务失败")
                        continue
                    }
                    transientFailures = 0
                    task = polled.getOrThrow()
                    if (task.status != "queued" && task.status != "in_progress") break
                    val progress = task.progress.coerceIn(5, 99)
                    onProgress(progress, "视频生成中 $progress%")
                }
                when (task.status) {
                    "completed" -> {
                        if (task.fileUrl.isBlank() && task.url.isBlank()) throw IllegalStateException("视频生成完成，但未返回视频地址")
                        taskId = null
                        onProgress(100, "视频生成完成")
                        return ChatMedia(
                            kind = "video",
                            fileUrl = task.fileUrl,
                            url = task.url,
                            mime = "video/mp4",
                            aspectRatio = request.aspectRatio,
                            durationSec = request.seconds,
                            prompt = request.prompt,
                            model = task.model.ifBlank { request.model },
                            provider = task.providerName,
                        )
                    }
                    "canceled" -> throw IllegalStateException("视频生成已取消")
                    else -> throw IllegalStateException(task.error ?: "视频生成失败")
                }
            } catch (t: Throwable) {
                val id = taskId
                taskId = null
                if (id != null) {
                    withContext(NonCancellable) { runCatching { remoteGateway.cancelVideoTask(url, token, id) } }
                }
                throw t
            }
        }

        override fun onToolProgress(status: String, progress: Int?) {
            val names = setOf("generate_image", "generate_video")
            scope.launch {
                if (activeTools.none { it.toolName in names }) return@launch
                activeTools = activeTools.map {
                    if (it.toolName in names) it.copy(status = status, progress = progress) else it
                }
            }
        }
    }

    fun generateMedia(
        raw: String,
        mode: String,
        aspectRatio: String = "",
        size: String = "",
        seconds: Int = 0,
        targetConversationId: String? = null,
        activate: Boolean = true,
    ): SendResult {
        val text = raw.trim()
        if (text.isEmpty()) return SendResult.REJECTED
        val kind = if (mode == "video") "video" else if (mode == "image") "image" else return SendResult.REJECTED
        val conv = if (targetConversationId != null) {
            findConversation(targetConversationId) ?: return SendResult.REJECTED
        } else activeConversation()
        if (conv.id.startsWith("pirten_")) return SendResult.REJECTED
        if (generatingConversationId != null) {
            if (queuedMessages.size >= 20) {
                notice = "排队消息已达上限（20 条），请等待当前回复完成"
                return SendResult.REJECTED
            }
            queuedMessages = queuedMessages + QueuedOutgoingMessage(
                conversationId = conv.id, text = text, target = queuedTarget(conv, kind), mediaMode = kind,
                mediaAspectRatio = aspectRatio.ifBlank { if (kind == "video") videoAspectRatio() else imageAspectRatio() },
                mediaSize = size.ifBlank { if (kind == "video") videoSize() else imageSize() },
                mediaSeconds = if (kind == "video" && seconds == 0) videoSeconds() else seconds,
            )
            notice = "已加入排队，将在当前生成完成后开始"
            return SendResult.QUEUED
        }
        if (gatewayState == GatewayConnectionState.OFFLINE) {
            notice = GATEWAY_NOT_SENT
            return SendResult.REJECTED
        }
        val model = effectiveMediaModel(kind)
        if (model == null) {
            notice = if (kind == "image") {
                "网关暂未提供图片生成模型，请确认服务端已升级并配置 Agnes AI 渠道"
            } else {
                "网关暂未提供视频生成模型，请确认服务端已升级并配置 Agnes AI 渠道"
            }
            refreshMediaModels()
            return SendResult.REJECTED
        }
        val effectiveRatio = when {
            kind == "image" -> aspectRatio.takeIf { it.isNotBlank() && (model.aspectRatios.isEmpty() || it in model.aspectRatios) } ?: imageAspectRatio()
            else -> aspectRatio.takeIf { it.isNotBlank() && (model.aspectRatios.isEmpty() || it in model.aspectRatios) } ?: videoAspectRatio()
        }
        val effectiveSize = when {
            kind == "image" -> size.takeIf { it.isNotBlank() && (model.sizes.isEmpty() || it in model.sizes) } ?: imageSize()
            else -> size.takeIf { it.isNotBlank() && (model.sizes.isEmpty() || it in model.sizes) } ?: videoSize()
        }
        val effectiveSeconds = if (kind == "video") clampSeconds(seconds.takeIf { it > 0 } ?: videoSeconds(), model) else 0
        val url = config.settings.gatewayUrl
        val token = config.settings.gatewayToken
        val isFirstUser = conv.messages.none { it.role == Role.USER }
        val title = if (isFirstUser) text.replace("\n", " ").take(24) else conv.title
        val userMsg = ChatMessage(
            role = Role.USER,
            content = text,
            mediaMode = kind,
            mediaAspectRatio = effectiveRatio,
            mediaSize = effectiveSize,
            mediaSeconds = effectiveSeconds,
        )
        val assistantMsg = ChatMessage(
            role = Role.ASSISTANT,
            content = "",
            model = model.id,
            mediaMode = kind,
            mediaStatus = "queued",
            mediaProgress = 0,
            mediaAspectRatio = effectiveRatio,
            mediaSize = effectiveSize,
            mediaSeconds = effectiveSeconds,
        )
        val updated = conv.copy(
            title = title,
            messages = conv.messages + userMsg + assistantMsg,
            updatedAt = nowMillis(),
            model = model.id, plan = emptyList(),
        )
        if (!admitConversation(updated, activate)) return SendResult.REJECTED
        val convId = updated.id
        val msgId = assistantMsg.id
        generationStartedAtMs = nowMillis()
        generatingConversationId = convId
        generatingMessageId = msgId
        activeVideoTaskId = null
        notice = null
        chatJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                yield()
                updateMessage(convId, msgId, persist = false) {
                    it.copy(mediaStatus = "in_progress", mediaProgress = 8, error = null)
                }
                if (kind == "image") {
                    val req = RemoteImageRequest(
                        model = model.id,
                        prompt = text,
                        aspectRatio = effectiveRatio,
                        size = effectiveSize,
                        n = 1,
                    )
                    val res = withContext(Dispatchers.Default) { remoteGateway.generateImage(url, token, req) }
                        .getOrElse { error(it.message ?: "图片生成失败") }
                    if (!res.success || res.images.isEmpty()) error(res.error ?: "图片生成失败")
                    val mediaList = ArrayList<ChatMedia>()
                    for (img in res.images) {
                        updateMessage(convId, msgId, persist = false) {
                            it.copy(mediaStatus = "in_progress", mediaProgress = 70)
                        }
                        var bytes: ByteArray? = null
                        if (img.fileUrl.isNotBlank()) {
                            bytes = withContext(Dispatchers.Default) { remoteGateway.downloadMediaBytes(url, token, img.fileUrl) }.getOrNull()
                        }
                        if ((bytes == null || bytes.isEmpty()) && img.url.isNotBlank()) {
                            bytes = withContext(Dispatchers.Default) { remoteGateway.downloadMediaBytes(url, token, img.url) }.getOrNull()
                        }
                        if (bytes == null || bytes.isEmpty()) continue
                        mediaList.add(
                            ChatMedia(
                                kind = "image",
                                fileUrl = img.fileUrl,
                                url = img.url,
                                base64 = Base64.Default.encode(bytes),
                                mime = img.mime.ifBlank { "image/png" },
                                aspectRatio = effectiveRatio,
                                prompt = text,
                                model = res.model.ifBlank { model.id },
                                provider = res.providerName,
                            )
                        )
                    }
                    if (mediaList.isEmpty()) error("图片生成完成，但下载图片失败")
                    updateMessage(convId, msgId, persist = true) {
                        it.copy(
                            media = mediaList,
                            mediaStatus = "completed",
                            mediaProgress = 100,
                            model = res.model.ifBlank { model.id },
                            error = null,
                        )
                    }
                } else {
                    val req = RemoteVideoRequest(
                        model = model.id,
                        prompt = text,
                        mode = "text",
                        seconds = effectiveSeconds.toString(),
                        size = effectiveSize,
                        aspectRatio = effectiveRatio,
                    )
                    val created = withContext(Dispatchers.Default) { remoteGateway.createVideoTask(url, token, req) }
                        .getOrElse { error(it.message ?: "视频任务创建失败") }
                    activeVideoTaskId = created.id
                    if (created.status in setOf("queued", "in_progress")) updateMessage(convId, msgId, persist = false) {
                        it.copy(mediaStatus = created.status, mediaProgress = created.progress.coerceAtLeast(5), error = null)
                    }
                    var task = created
                    var transientFailures = 0
                    while (task.status == "queued" || task.status == "in_progress") {
                        delay(2000)
                        val polled = withContext(Dispatchers.Default) { remoteGateway.videoTask(url, token, created.id) }
                        if (polled.isFailure) {
                            transientFailures++
                            if (transientFailures >= 5) error(polled.exceptionOrNull()?.message ?: "查询视频任务失败")
                            continue
                        }
                        transientFailures = 0
                        task = polled.getOrThrow()
                        if (task.status != "queued" && task.status != "in_progress") break
                        updateMessage(convId, msgId, persist = false) {
                            it.copy(
                                mediaStatus = task.status,
                                mediaProgress = task.progress.coerceIn(5, 99),
                                error = null,
                            )
                        }
                    }
                    activeVideoTaskId = null
                    when (task.status) {
                        "completed" -> {
                            val media = ChatMedia(
                                kind = "video",
                                fileUrl = task.fileUrl,
                                url = task.url,
                                mime = "video/mp4",
                                aspectRatio = effectiveRatio,
                                durationSec = effectiveSeconds,
                                prompt = text,
                                model = task.model.ifBlank { model.id },
                                provider = task.providerName,
                            )
                            updateMessage(convId, msgId, persist = true) {
                                it.copy(
                                    media = listOf(media),
                                    mediaStatus = "completed",
                                    mediaProgress = 100,
                                    model = task.model.ifBlank { model.id },
                                    error = null,
                                )
                            }
                        }
                        "canceled" -> updateMessage(convId, msgId, persist = true) {
                            it.copy(mediaStatus = "canceled", error = "已取消生成")
                        }
                        else -> error(task.error ?: "视频生成失败")
                    }
                }
            } catch (ce: CancellationException) {
                val taskId = activeVideoTaskId
                activeVideoTaskId = null
                if (taskId != null) {
                    withContext(NonCancellable) {
                        runCatching { remoteGateway.cancelVideoTask(url, token, taskId) }
                    }
                }
                updateMessage(convId, msgId, persist = true) { m ->
                    m.copy(mediaStatus = "canceled", error = if (m.media.isEmpty()) "已停止生成" else null)
                }
            } catch (t: Throwable) {
                val taskId = activeVideoTaskId
                activeVideoTaskId = null
                if (taskId != null) {
                    withContext(NonCancellable) {
                        runCatching { remoteGateway.cancelVideoTask(url, token, taskId) }
                    }
                }
                val msg = t.message ?: "生成失败"
                updateMessage(convId, msgId, persist = true) { m ->
                    m.copy(mediaStatus = "failed", error = msg)
                }
                notice = msg
            } finally {
                activeVideoTaskId = null
                if (generatingMessageId == msgId) generatingMessageId = null
                if (generatingConversationId == convId) {
                    generatingConversationId = null
                    generationStartedAtMs = 0L
                    generationStatus = ""
                    stopping = false
                    if (store.activeId != convId && notice == null) {
                        val title = store.conversations.firstOrNull { it.id == convId }?.title ?: updated.title
                        notice = "后台任务已结束：$title"
                    }
                }
                scheduleMemoryIndex(convId)
                dispatchNextQueuedMessage()
            }
        }
        return SendResult.ACCEPTED
    }

    /** 生成媒体缓存文件名：同一结果重复打开 / 保存时复用同一个缓存文件。 */
    private fun mediaCacheName(media: ChatMedia): String {
        val key = media.fileUrl.ifBlank { media.url }.ifBlank { media.base64.take(48) }
        val hash = key.hashCode().toUInt().toString(16)
        val ext = when {
            media.mime.contains("png") -> "png"
            media.mime.contains("jpeg") || media.mime.contains("jpg") -> "jpg"
            media.mime.contains("webp") -> "webp"
            media.mime.contains("webm") -> "webm"
            media.kind == "video" -> "mp4"
            else -> "png"
        }
        return "gen-$hash.$ext"
    }

    private suspend fun mediaBytes(media: ChatMedia): Result<ByteArray> {
        if (media.base64.isNotBlank()) {
            val decoded = withContext(Dispatchers.IO) { com.abzmdbzb.chat.core.store.ImageBlobs.resolveBytes(media.base64) }
            if (decoded != null && decoded.isNotEmpty()) return Result.success(decoded)
        }
        val url = config.settings.gatewayUrl
        val token = config.settings.gatewayToken
        val source = media.fileUrl.ifBlank { media.url }
        if (source.isNotBlank()) {
            val first = withContext(Dispatchers.Default) { remoteGateway.downloadMediaBytes(url, token, source) }
            if (first.isSuccess) return first
            if (media.url.isNotBlank() && media.url != source) {
                return withContext(Dispatchers.Default) { remoteGateway.downloadMediaBytes(url, token, media.url) }
            }
            return first
        }
        return Result.failure(IllegalStateException("没有可下载的媒体地址"))
    }

    /** 用系统播放器打开生成的视频（先下载到本地缓存）。 */
    fun openGeneratedMedia(convId: String, msgId: String, index: Int = 0) {
        val msg = store.conversations.firstOrNull { it.id == convId }?.messages?.firstOrNull { it.id == msgId } ?: return
        val media = msg.media.getOrNull(index) ?: return
        scope.launch {
            val fileName = mediaCacheName(media)
            val bytes = mediaBytes(media).getOrElse {
                notice = "下载${if (media.kind == "video") "视频" else "图片"}失败：${it.message}"
                return@launch
            }
            val path = writeMediaCache(fileName, bytes)
            if (path == null) {
                notice = "无法写入本地缓存"
                return@launch
            }
            val mime = media.mime.ifBlank { if (media.kind == "video") "video/mp4" else "image/png" }
            if (!openLocalMedia(path, mime)) {
                notice = "无法调用系统播放器，请尝试保存到本地后打开"
            }
        }
    }

    /** 保存生成的图片 / 视频到系统相册或下载目录。 */
    fun saveGeneratedMedia(convId: String, msgId: String, index: Int = 0) {
        val msg = store.conversations.firstOrNull { it.id == convId }?.messages?.firstOrNull { it.id == msgId } ?: return
        val media = msg.media.getOrNull(index) ?: return
        scope.launch {
            val bytes = mediaBytes(media).getOrElse {
                notice = "下载${if (media.kind == "video") "视频" else "图片"}失败：${it.message}"
                return@launch
            }
            val ext = mediaCacheName(media).substringAfterLast('.', "png")
            val fileName = "abzmdbzb-${if (media.kind == "video") "video" else "image"}-${nowMillis()}.$ext"
            val mime = media.mime.ifBlank { if (media.kind == "video") "video/mp4" else "image/png" }
            val saved = saveMediaToDownloads(fileName, mime, bytes)
            notice = if (saved != null) "已保存到 $saved" else "保存失败，请检查存储权限"
        }
    }

    fun sendGuidance(raw: String, pastedAttachments: List<PastedAttachment> = emptyList()): SendResult {
        if (pirtenActive && pastedAttachments.isNotEmpty()) {
            notice = "Pirten 仅接收文字引导"
            return SendResult.REJECTED
        }
        val text = raw.trim()
        if (text.isEmpty() && pastedAttachments.isEmpty()) return SendResult.REJECTED
        val conv = activeConversation()
        val session = activeAgentSession
        if (session == null || session.convId != conv.id || generatingConversationId != conv.id) {
            return sendMessage(raw, pastedAttachments)
        }
        val msg = ChatMessage(
            role = Role.USER, content = text, attachments = pastedAttachments.map { it.toChatAttachment() },
            attachmentContext = buildAttachmentContext(pastedAttachments), guidance = true, runId = session.task.id,
        )
        if (!admitConversation(conv.copy(messages = conv.messages + msg, updatedAt = nowMillis()), false)) return SendResult.REJECTED
        session.enqueueGuidance(msg)
        notice = "已记录引导，将在当前思考与命令完成后生效"
        return SendResult.ACCEPTED
    }

    fun resumeQueue() {
        if (generatingConversationId != null) return
        queuePaused = false
        dispatchNextQueuedMessage()
    }

    private fun dispatchNextQueuedMessage() {
        if (generatingConversationId != null || queuePaused) return
        val activeId = store.activeId
        val next = queuedMessages.firstOrNull { it.conversationId == activeId } ?: queuedMessages.firstOrNull() ?: return
        val current = findConversation(next.conversationId)?.let { queuedTarget(it, next.mediaMode) }
        val target = next.target
        val reason = when {
            current == null -> "原对话已不可用"
            target.model != current.model || target.endpoint != current.endpoint -> "模型服务已变化"
            target.workspace?.id != current.workspace?.id || target.workspace?.path != current.workspace?.path -> "工作区已变化"
            target.access != current.access || target.agentId != current.agentId || target.exemptTools != current.exemptTools -> "智能体或权限已变化"
            else -> null
        }
        if (reason != null) {
            queuePaused = true
            notice = "$reason，已暂停排队。请恢复原设置后继续，或移除后重新发送。"
            return
        }
        val result = if (next.mediaMode.isNotBlank()) {
            generateMedia(
                raw = next.text,
                mode = next.mediaMode,
                aspectRatio = next.mediaAspectRatio,
                size = next.mediaSize,
                seconds = next.mediaSeconds,
                targetConversationId = next.conversationId,
                activate = false,
            )
        } else {
            sendMessage(next.text, next.attachments, targetConversationId = next.conversationId, activate = false)
        }
        if (result == SendResult.ACCEPTED) removeQueuedMessage(next.id)
        else queuePaused = true
    }

    fun stopGeneration() {
        if (generatingConversationId == null || stopping) return
        stopping = true
        queuePaused = queuedMessages.isNotEmpty()
        if (queuePaused) notice = "已暂停排队，待发送消息已保留"
        guidanceAvailable = false
        val stoppedConvId = generatingConversationId
        chatJob?.cancel()
        rejectPendingApproval()
        if (stoppedConvId != null) subagentHost.cancelForConversation(stoppedConvId)
    }

    /** 打开对话产物中的本地文件（未能打开时在提示条里说明原因）。 */
    fun openArtifact(path: String) {
        val target = path.trim().trim('"')
        if (target.isBlank()) return
        if (!fileExists(target)) {
            notice = "找不到产物文件：$target"
            return
        }
        val ext = target.substringAfterLast('.', "").lowercase()
        val mime = when (ext) {
            "png" -> "image/png"; "jpg", "jpeg" -> "image/jpeg"; "webp" -> "image/webp"
            "gif" -> "image/gif"; "mp4" -> "video/mp4"; "md", "txt", "json" -> "text/plain"
            "html", "htm" -> "text/html"; "pdf" -> "application/pdf"
            else -> "application/octet-stream"
        }
        if (!openLocalMedia(target, mime)) notice = "无法打开产物：$target"
    }

    /** 上下文消息窗口：只保留最近 limit 条消息，并从第一条用户消息开始，避免截断出孤立的助手/工具消息。 */
    private fun trimContextMessages(messages: List<ChatMessage>, limit: Int): List<ChatMessage> =
        com.abzmdbzb.chat.core.chat.ContextWindow.trim(messages, limit)

    private fun sanitizeHistoryForModel(messages: List<ChatMessage>): List<ChatMessage> =
        com.abzmdbzb.chat.core.chat.ContextWindow.forModel(messages)

    private fun finalizeStopped(convId: String, stage: TaskStage, reason: String) {
        val conv = store.conversations.firstOrNull { it.id == convId } ?: return
        val stopped = conv.interruptRun(stage, reason)
        if (stage != TaskStage.CANCELLED && store.activeId == convId && stopped.messages.lastOrNull()?.error != reason) {
            notice = reason
        }
        store = store.copy(conversations = store.conversations.map { if (it.id == convId) stopped else it })
        if (queuedMessages.isNotEmpty()) queuePaused = true
        conversationStore.save(store).onFailure { notice = "未能保存中断记录。${it.message.orEmpty()}" }
    }

    private fun appendMessage(convId: String, msg: ChatMessage, persist: Boolean) {
        val conv = store.conversations.firstOrNull { it.id == convId } ?: return
        val newConv = conv.copy(messages = conv.messages + msg, updatedAt = nowMillis())
        store = store.copy(conversations = store.conversations.map { if (it.id == convId) newConv else it })
        if (persist) conversationStore.save(store).onFailure { notice = "会话未能保存。${it.message.orEmpty()}" }
    }

    // ------------------------------------------------------------------
    // 子智能体（#32）与代码库索引（#33）
    // ------------------------------------------------------------------

    var subagentRuns by mutableStateOf<List<SubagentRunInfo>>(emptyList())
        private set

    /** 选择项目文件夹后等待确认的「配置工作区」目录（仅内存 UI 状态）。 */
    var pendingWorkspacePath by mutableStateOf<String?>(null)
    /** 侧边栏打开当前工作区「目录与代码索引」弹窗的开关。 */
    var workspaceSettingsDialogOpen by mutableStateOf(false)
    /** Pirten 编程入口弹窗（侧栏与底栏模型菜单共用）。 */
    var pirtenDialogOpen by mutableStateOf(false)

    var codeIndexBuilding by mutableStateOf(false)
        private set
    var codeIndexStatus by mutableStateOf("")
        private set
    var codeIndexFileCount by mutableStateOf(0)
        private set
    var codeIndexChunkCount by mutableStateOf(0)
        private set
    /** 索引构建进度：已处理片段数 / 总片段数（总数为 0 表示尚未开始统计）。 */
    var codeIndexProgressDone by mutableStateOf(0)
        private set
    var codeIndexProgressTotal by mutableStateOf(0)
        private set

    private var codeIndexJob: Job? = null
    private val codeIndexMutex = Mutex()
    private val approvalMutex = Mutex()
    private val codeIndexCacheLock = Any()
    private val codeIndexCache = LinkedHashMap<String, CodebaseIndexData>()
    private val codeIndexLastBuiltAt = HashMap<String, Long>()
    private val subagentExtraLock = Any()
    private val subagentTranscripts = LinkedHashMap<String, List<ChatMessage>>()
    private val subagentFileChanges = LinkedHashMap<String, List<FileChange>>()

    private val subagentRunner = object : SubagentRunner {
        override suspend fun run(
            run: SubagentRunInfo,
            agent: AgentConfig,
            accessMode: AgentAccessMode,
            report: (progress: String, toolCountDelta: Int) -> Unit,
        ): AgentRunResult = runSubagentChild(run, agent, accessMode, report)
    }

    private val subagentHost: SubagentHost by lazy {
        SubagentHost(
            parentScope = scope,
            maxConcurrent = 4,
            currentGlobalAccessMode = { config.settings.agentAccessMode },
            runner = subagentRunner,
            onRunsChanged = { list -> subagentRuns = list },
            onBackgroundResult = { info -> deliverSubagentBackgroundResult(info) },
        )
    }

    fun subagentTranscript(runId: String): List<ChatMessage> = synchronized(subagentExtraLock) {
        subagentTranscripts[runId].orEmpty()
    }

    fun cancelSubagent(runId: String): Boolean = subagentHost.cancel(runId, "用户已取消子任务")

    private fun executeSubagentTool(args: JsonObject): ToolOutput {
        val task = (args["task"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull.orEmpty().trim()
        val typeInput = (args["agent_type"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
            ?: (args["type"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
            ?: (args["agent"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
            ?: "general"
        val background = (args["run_in_background"] as? kotlinx.serialization.json.JsonPrimitive)?.content
            ?.equals("true", ignoreCase = true) == true

        val session = activeAgentSession
        val conv = if (session != null) store.conversations.firstOrNull { it.id == session.convId } else activeConversation()
        val workspaceDir = session?.task?.workspaceDir?.ifBlank { null }
            ?: conv?.let { workspaceFor(it).path.trim().ifBlank { effectiveWorkspaceDir() } }
            ?: effectiveWorkspaceDir()
        val parentConvId = session?.convId ?: conv?.id.orEmpty()
        val parentMode = session?.task?.accessMode?.let { name -> AgentAccessMode.entries.firstOrNull { it.name == name } }
            ?: config.settings.agentAccessMode
        val parentModel = session?.task?.model?.ifBlank { null } ?: chatModel(conv?.let { chatAgent(it) })
        val parentCallId = activeTools.lastOrNull { it.toolName == "subagent" }?.callId.orEmpty()
        val parentModeId = session?.let { s -> store.conversations.firstOrNull { it.id == s.convId }?.modeId }
            ?: conv?.modeId.orEmpty()

        val handle = subagentHost.launch(
            SubagentRunInput(
                task = task,
                typeInput = typeInput,
                parentConversationId = parentConvId,
                parentToolCallId = parentCallId,
                workspaceDir = workspaceDir,
                parentModel = parentModel,
                parentAccessMode = parentMode,
                parentJob = chatJob.takeIf { it?.isActive == true },
                parentModeId = parentModeId,
            ),
            // 模式会话不允许子智能体选择全局自定义智能体（避免加载公共智能体指令）
            customAgents = if (parentModeId.isNotBlank()) emptyList() else agents(),
            background = background,
        )
        if (!handle.success) {
            return ToolOutput(text = "启动子智能体失败：${handle.error.orEmpty()}", receipt = ToolReceipt(ToolStatus.FAILED, readOnly = true))
        }

        if (background) {
            val info = handle.run!!
            return ToolOutput(
                text = "已启动后台子智能体（id=${handle.runId}，类型 ${info.typeName}）。它会独立并行工作，完成后结果自动回传当前会话；你可以先继续处理其他部分。",
                receipt = ToolReceipt(ToolStatus.RETURNED, readOnly = true),
            )
        }

        val finalInfo = try {
            runBlocking { handle.awaitResult() }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            null
        } ?: subagentHost.getRun(handle.runId)

        val files = synchronized(subagentExtraLock) { subagentFileChanges[handle.runId].orEmpty() }
        return when (finalInfo?.status) {
            SubagentRunStatus.COMPLETED -> ToolOutput(
                text = "子智能体（${finalInfo.typeName}）已完成任务并返回结果：\n\n${finalInfo.result}",
                fileChanges = files,
                receipt = ToolReceipt(ToolStatus.RETURNED, readOnly = true),
            )
            SubagentRunStatus.CANCELLED -> ToolOutput(
                text = "子智能体（${finalInfo.typeName}）已取消。",
                receipt = ToolReceipt(ToolStatus.CANCELLED, readOnly = true),
            )
            else -> ToolOutput(
                text = "子智能体（${finalInfo?.typeName ?: typeInput}）执行未完成：${finalInfo?.error ?: "未知原因"}\n部分输出：${finalInfo?.result.orEmpty().take(1500)}",
                fileChanges = files,
                receipt = ToolReceipt(ToolStatus.FAILED, readOnly = true),
            )
        }
    }

    private suspend fun runSubagentChild(
        run: SubagentRunInfo,
        agent: AgentConfig,
        accessMode: AgentAccessMode,
        report: (progress: String, toolCountDelta: Int) -> Unit,
    ): AgentRunResult {
        val modelKey = agent.model.trim().ifBlank { run.model }
        val target = resolveModelTarget(modelKey)
            ?: return AgentRunResult(success = false, error = "子智能体模型服务不可用：$modelKey")
        val parentMode = run.modeId.takeIf { it.isNotBlank() }?.let { id -> config.settings.modes.firstOrNull { it.id == id } }
        if (run.modeId.isNotBlank() && parentMode == null) {
            return AgentRunResult(success = false, error = "父会话绑定的模式不存在或已删除（${run.modeId}），子智能体停止执行")
        }
        val modeScope = parentMode?.let { mode -> buildModeToolScope(mode, run.workspaceDir, accessMode) }
        val registryAndTools = if (modeScope != null) {
            val filtered = SubagentPolicy.filterTools(run.typeId, accessMode, modeScope.tools)
                .filter { it.name != "subagent" }
                .distinctBy { it.name }
            val scoped = ToolRegistry()
            for (tool in filtered) scoped.register(tool)
            scoped to filtered
        } else {
            buildSubagentToolRegistry(run.typeId, accessMode, run.workspaceDir)
        }
        val registry = registryAndTools.first
        val tools = registryAndTools.second
        val modelMeta = modelInfo(target.model)
        val subagentRolePrompt = SubagentPolicy.buildSystemPrompt(agent, run.workspaceDir)
        val modePrompt = parentMode?.let { mode ->
            mode.systemPrompt.trim().ifBlank { "你当前处于「${mode.name}」模式。" } + "\n\n" + subagentRolePrompt
        }
        val systemPrompt = modePrompt ?: subagentRolePrompt
        val childSettings = config.settings.copy(systemPrompt = systemPrompt)
        val runSettings = if (target.backend === builtInModels) childSettings
            else AgentModelPolicy.applyForAgent(childSettings, target.model, modelMeta)
        val childCfg = config.copy(settings = runSettings)
        val session = SubagentChildSession(run, accessMode, report)
        try {
            val skills = if (modeScope != null) modeScope.skills else runCatching {
                withContext(Dispatchers.Default) { SkillCatalog.discover(run.workspaceDir, config.settings.skillsDir) }
            }.getOrDefault(emptyList())
            report("开始子任务推理", 0)
            val runtime = AgentRuntime(
                engine = target.backend,
                registry = registry,
                maxSteps = 30,
                contextTokens = modelMeta?.contextLength?.takeIf { it > 0 } ?: 0,
                historySummarizer = LlmHistorySummarizer(
                    target.backend,
                    resolveModel = { resolveSmallModelTarget(it, task = AuxiliaryTask.SUMMARY) },
                ),
                trajectory = trajectorySink(run.parentConversationId),
            )
            return runtime.run(
                config = childCfg,
                model = target.model,
                history = listOf(ChatMessage(role = Role.USER, content = run.task, runId = run.id)),
                tools = tools,
                session = session,
                skills = skills,
                accessMode = accessMode,
                displayModel = target.displayModel,
                maxOutputTokens = modelMeta?.maxOutputTokens?.takeIf { it > 0 },
                modePrompt = modePrompt,
            )
        } finally {
            synchronized(subagentExtraLock) {
                subagentTranscripts[run.id] = session.snapshotMessages()
                subagentFileChanges[run.id] = session.fileChanges.toList()
                while (subagentTranscripts.size > 40) {
                    val oldest = subagentTranscripts.keys.first()
                    subagentTranscripts.remove(oldest)
                    subagentFileChanges.remove(oldest)
                }
            }
        }
    }

    private fun buildSubagentToolRegistry(
        typeId: String,
        accessMode: AgentAccessMode,
        workspaceDir: String,
    ): Pair<ToolRegistry, List<ToolDef>> {
        val registry = ToolRegistry()
        val boundCodeSearch = codebaseSearchToolDef { q, p, l ->
            runBlocking { performCodebaseSearch(q, p, l, workspaceDir) }
        }
        val base = BuiltinTools.all +
            platformToolDefs(supplementSearch = { config.settings.duckDuckGoEnabled }, workspaceDir = { workspaceDir }) +
            listOf(boundCodeSearch)
        val baseNames = base.map { it.name }.toSet()
        val extras = pluginManager.toolRegistry?.list().orEmpty().filter {
            it.name != "subagent" && it.name !in baseNames && (accessMode != AgentAccessMode.READ_ONLY || it.readOnly)
        }
        val filtered = SubagentPolicy.filterTools(typeId, accessMode, base + extras)
            .filter { it.name != "subagent" }
            .distinctBy { it.name }
        for (tool in filtered) registry.register(tool)
        return registry to filtered
    }

    private inner class SubagentChildSession(
        private val runInfo: SubagentRunInfo,
        private val childAccessMode: AgentAccessMode,
        private val report: (progress: String, toolCountDelta: Int) -> Unit,
    ) : AgentSession {
        private val lock = Any()
        private val messages = ArrayList<ChatMessage>()
        private var stepId = ""
        private var approvedTool = ""
        val fileChanges = mutableListOf<FileChange>()

        fun snapshotMessages(): List<ChatMessage> = synchronized(lock) { messages.toList() }

        override suspend fun onAssistantStart(model: String): String {
            val id = newId("substep")
            stepId = id
            approvedTool = ""
            report("模型推理中", 0)
            synchronized(lock) {
                messages += ChatMessage(id = id, stepId = id, runId = runInfo.id, role = Role.ASSISTANT, model = model)
            }
            return id
        }

        override suspend fun onStepResponse(messageId: String, result: com.abzmdbzb.chat.core.engine.ChatResult) {
            val actual = result.model.takeIf { it.isNotBlank() && parseDirectModelKey(runInfo.model) == null }
            if (actual != null) {
                synchronized(lock) {
                    val idx = messages.indexOfFirst { it.id == messageId }
                    if (idx >= 0) messages[idx] = messages[idx].copy(model = actual)
                }
            }
        }

        override suspend fun onAssistantDelta(messageId: String, content: String, reasoning: String, usage: UsageInfo?) {
            synchronized(lock) {
                val idx = messages.indexOfFirst { it.id == messageId }
                if (idx >= 0) messages[idx] = messages[idx].copy(content = content, reasoning = reasoning, usage = usage ?: messages[idx].usage)
            }
        }

        override suspend fun onAssistantDone(
            messageId: String,
            content: String,
            reasoning: String,
            toolCalls: List<ToolCallItem>,
            finishReason: String?,
            usage: UsageInfo?,
            error: String?,
        ) {
            synchronized(lock) {
                val idx = messages.indexOfFirst { it.id == messageId }
                if (idx >= 0) {
                    messages[idx] = messages[idx].copy(
                        content = content.ifEmpty { messages[idx].content },
                        reasoning = reasoning.ifEmpty { messages[idx].reasoning },
                        toolCalls = toolCalls,
                        usage = usage ?: messages[idx].usage,
                        error = error,
                    )
                }
            }
        }

        override suspend fun onToolStart(call: ToolCallItem, argsJson: String) {
            approvedTool = ""
            report("正在执行 ${call.name}", 1)
        }

        override suspend fun onToolResult(
            call: ToolCallItem,
            argsJson: String,
            result: String,
            ok: Boolean,
            durationMs: Long,
            fileChanges: List<FileChange>,
            receipt: ToolReceipt,
            media: List<ChatMedia>,
        ): ChatMessage {
            if (fileChanges.isNotEmpty()) synchronized(lock) { this.fileChanges.addAll(fileChanges) }
            report("已完成 ${call.name}", 0)
            val msg = ChatMessage(
                role = Role.TOOL, runId = runInfo.id, stepId = stepId,
                content = result, toolCallId = call.id, toolName = call.name, toolArgs = argsJson,
                toolOk = ok, toolReceipt = receipt, toolDurationMs = durationMs,
                fileChanges = fileChanges, media = media,
            )
            synchronized(lock) { messages += msg }
            return msg
        }

        override suspend fun beforeToolExecution(call: ToolCallItem, tool: ToolDef, approval: String): String? {
            currentCoroutineContext().ensureActive()
            val effective = SubagentPolicy.minMode(childAccessMode, config.settings.agentAccessMode)
            return when {
                !config.settings.agentEnabled && !conversationIsMode(runInfo.parentConversationId) -> "Agent 功能已关闭，子智能体停止执行。"
                store.conversations.none { it.id == runInfo.parentConversationId } -> "父会话已不存在，子智能体停止执行。"
                effective == AgentAccessMode.READ_ONLY && !tool.readOnly -> "当前权限为只读，子智能体不可执行 ${tool.name}。"
                effective != AgentAccessMode.AUTO && tool.requiresApproval && approvedTool != tool.name ->
                    "子智能体工具授权未确认，未执行 ${tool.name}。"
                else -> null
            }
        }

        override suspend fun requestApproval(tool: ToolDef, args: JsonObject): Boolean =
            requestApprovalDecision(tool, args) != ApprovalDecision.REJECT

        override suspend fun requestApprovalDecision(tool: ToolDef, args: JsonObject): ApprovalDecision {
            val effective = SubagentPolicy.minMode(childAccessMode, config.settings.agentAccessMode)
            val decision = requestSubagentApproval(
                runInfo = runInfo,
                tool = tool,
                args = args,
                workspaceDir = runInfo.workspaceDir,
                effectiveMode = effective,
            )
            if (decision != ApprovalDecision.REJECT) approvedTool = tool.name
            return decision
        }
    }

    private fun conversationIsMode(convId: String): Boolean =
        (store.conversations.firstOrNull { it.id == convId } ?: draftConversation?.takeIf { it.id == convId })
            ?.modeId?.isNotBlank() == true

    private suspend fun requestSubagentApproval(
        runInfo: SubagentRunInfo,
        tool: ToolDef,
        args: JsonObject,
        workspaceDir: String,
        effectiveMode: AgentAccessMode,
    ): ApprovalDecision {
        if ((!config.settings.agentEnabled && !conversationIsMode(runInfo.parentConversationId)) || effectiveMode == AgentAccessMode.READ_ONLY) return ApprovalDecision.REJECT
        val conv = store.conversations.firstOrNull { it.id == runInfo.parentConversationId }
        if (tool.name in config.settings.alwaysAllowTools || tool.name in conv?.approvedTools.orEmpty()) {
            return if (tool.name in config.settings.alwaysAllowTools) ApprovalDecision.ALLOW_ALWAYS else ApprovalDecision.ALLOW_CONVERSATION
        }
        if (effectiveMode == AgentAccessMode.AUTO) return ApprovalDecision.ALLOW_ONCE
        if (effectiveMode == AgentAccessMode.REVIEW &&
            !ToolRiskPolicy.requiresUserConfirmation(tool.name, args, workspaceDir)
        ) {
            val reviewed = reviewSubagentToolCall(runInfo, tool, args, workspaceDir)
            if (reviewed == ApprovalDecision.ALLOW_ONCE) return reviewed
        }

        approvalMutex.lock()
        try {
            val liveMode = SubagentPolicy.minMode(runInfo.accessMode, config.settings.agentAccessMode)
            if (liveMode == AgentAccessMode.READ_ONLY) return ApprovalDecision.REJECT
            if (liveMode == AgentAccessMode.AUTO) return ApprovalDecision.ALLOW_ONCE
            val preview = previewFileChange(tool.name, args, workspaceDir)
            val approval = PendingToolApproval(
                id = newId("appr"),
                toolName = tool.name,
                description = tool.description,
                args = args.toString(),
                diffPreview = preview,
                workspace = workspaceDir,
                model = modelLabel(runInfo.model),
                goal = "[子智能体 ${runInfo.typeName}] ${runInfo.task.take(180)}",
                deferred = CompletableDeferred(),
            )
            pendingApproval = approval
            val decision = try {
                approval.deferred.await()
            } finally {
                if (pendingApproval?.id == approval.id) pendingApproval = null
            }
            currentCoroutineContext().ensureActive()
            when (decision) {
                ApprovalDecision.ALLOW_CONVERSATION -> {
                    val current = store.conversations.firstOrNull { it.id == runInfo.parentConversationId }
                    if (current != null && tool.name !in current.approvedTools) {
                        val updated = current.copy(approvedTools = current.approvedTools + tool.name)
                        val next = store.copy(conversations = store.conversations.map { if (it.id == current.id) updated else it })
                        store = next
                        conversationStore.save(next)
                    }
                }
                ApprovalDecision.ALLOW_ALWAYS -> {
                    if (tool.name !in config.settings.alwaysAllowTools) {
                        updateSettings(config.settings.copy(alwaysAllowTools = config.settings.alwaysAllowTools + tool.name))
                    }
                }
                else -> Unit
            }
            return decision
        } finally {
            approvalMutex.unlock()
        }
    }

    private suspend fun reviewSubagentToolCall(
        runInfo: SubagentRunInfo,
        tool: ToolDef,
        args: JsonObject,
        workspaceDir: String,
    ): ApprovalDecision? {
        val prompt = buildString {
            append("你是本地 Agent 的操作审查员。只根据以下事实判断这次子智能体工具调用是否属于低风险、且符合任务目标。\n")
            append("工作目录：$workspaceDir\n")
            append("子任务目标：").append(runInfo.task.take(300)).append('\n')
            append("工具：${tool.name}\n说明：${tool.description.take(300)}\n参数：${args.toString().take(1200)}\n")
            append("规则：工作区外写入、删除、破坏性命令、联网下载执行、提交表单或操控鼠标键盘一律不允许。")
            append("只输出严格 JSON：{\"allow\":true} 或 {\"allow\":false}，不要解释。")
        }
        val smallTarget = resolveSmallModelTarget(runInfo.model, task = AuxiliaryTask.REVIEW)
        val result = withTimeoutOrNull(12_000L) {
            (smallTarget?.first ?: remoteGateway).chat(
                config = config,
                model = smallTarget?.second ?: runInfo.model,
                messages = listOf(ChatMessage(role = Role.USER, content = prompt)),
                systemPrompt = "你是谨慎的本地操作审查员，只输出 JSON。",
                temperature = 0f,
                maxTokens = 40,
            )
        } ?: return null
        if (!result.success) return null
        val answer = result.content
        val allow = Regex("\"allow\"\\s*:\\s*true", RegexOption.IGNORE_CASE).containsMatchIn(answer) &&
            !Regex("\"allow\"\\s*:\\s*false", RegexOption.IGNORE_CASE).containsMatchIn(answer)
        return if (allow) ApprovalDecision.ALLOW_ONCE else null
    }

    private suspend fun deliverSubagentBackgroundResult(runInfo: SubagentRunInfo) {
        if (!runInfo.background) return
        val summary = if (runInfo.status == SubagentRunStatus.COMPLETED) {
            "后台子智能体（${runInfo.typeName}）已完成任务。\n\n任务：${runInfo.task.take(200)}\n\n结果：\n${runInfo.result.ifBlank { "（子智能体未返回文本）" }}"
        } else {
            "后台子智能体（${runInfo.typeName}）未正常完成（${runInfo.error ?: runInfo.status.name}）。\n\n任务：${runInfo.task.take(160)}\n\n已产出内容：\n${runInfo.result.take(1000)}"
        }
        val session = activeAgentSession
        if (session != null && session.convId == runInfo.parentConversationId &&
            generatingConversationId == runInfo.parentConversationId
        ) {
            val msg = ChatMessage(role = Role.USER, content = summary, guidance = true, runId = session.task.id)
            val conv = store.conversations.firstOrNull { it.id == runInfo.parentConversationId } ?: return
            val next = store.copy(conversations = store.conversations.map {
                if (it.id == conv.id) it.copy(messages = it.messages + msg, updatedAt = nowMillis()) else it
            })
            store = next
            conversationStore.save(next)
            session.enqueueGuidance(msg)
            notice = "后台子智能体已回传结果，将纳入当前任务下一步"
        } else {
            val msg = ChatMessage(role = Role.ASSISTANT, content = summary, model = runInfo.model)
            val conv = store.conversations.firstOrNull { it.id == runInfo.parentConversationId } ?: return
            val next = store.copy(conversations = store.conversations.map {
                if (it.id == conv.id) it.copy(messages = it.messages + msg, updatedAt = nowMillis()) else it
            })
            store = next
            conversationStore.save(next)
            notice = if (runInfo.status == SubagentRunStatus.COMPLETED) "后台子智能体已完成，结果已回传到会话" else "后台子智能体未完成，已回传详情"
        }
    }

    private fun currentCodebaseWorkspaceDir(): String =
        activeWorkspace().path.trim().ifBlank {
            workspaceFor(activeConversation()).path.trim().ifBlank { effectiveWorkspaceDir() }
        }

    fun codebaseWorkspaceDir(): String = currentCodebaseWorkspaceDir()

    fun refreshCodebaseIndexStats() {
        val dir = currentCodebaseWorkspaceDir()
        if (dir.isBlank()) return
        scope.launch(Dispatchers.Default) {
            val data = loadCachedCodeIndex(dir)
            codeIndexFileCount = data.fileCount
            codeIndexChunkCount = data.chunks.size
            if (!codeIndexBuilding && codeIndexStatus.isBlank()) {
                codeIndexStatus = if (data.chunks.isEmpty()) "尚未为当前工作区构建代码索引" else "已索引 ${data.fileCount} 个文件、${data.chunks.size} 个片段"
            }
        }
    }

    fun buildCodebaseIndex(forceRebuild: Boolean = false) {
        if (!workspaceMode) return
        if (codeIndexJob?.isActive == true) {
            notice = "代码库索引正在构建中…"
            return
        }
        val dir = currentCodebaseWorkspaceDir()
        if (dir.isBlank()) {
            codeIndexStatus = "请先设置当前工作区目录"
            return
        }
        codeIndexBuilding = true
        codeIndexProgressDone = 0
        codeIndexProgressTotal = 0
        codeIndexStatus = "正在扫描并分块工作区代码…"
        codeIndexJob = scope.launch {
            codeIndexMutex.lock()
            try {
                val data = withContext(Dispatchers.Default) {
                    buildCodebaseIndexInternal(dir, forceRebuild, allowUnembedded = false) { total, embedded ->
                        codeIndexProgressTotal = total
                        codeIndexProgressDone = embedded
                        codeIndexStatus = "正在构建向量索引：已处理 $embedded / $total 个片段（已复用未变化片段缓存）"
                    }
                }
                codeIndexFileCount = data.fileCount
                codeIndexChunkCount = data.chunks.size
                codeIndexProgressDone = codeIndexProgressTotal
                codeIndexStatus = "索引完成：${data.fileCount} 个文件，${data.chunks.size} 个代码片段（可混合语义+关键词检索）"
            } catch (ce: CancellationException) {
                codeIndexStatus = "代码库索引构建已取消"
                throw ce
            } catch (t: Throwable) {
                codeIndexStatus = "索引构建失败：${t.message ?: "未知错误"}"
                notice = codeIndexStatus
            } finally {
                codeIndexMutex.unlock()
                codeIndexBuilding = false
            }
        }
    }

    fun rebuildCodebaseIndex() = buildCodebaseIndex(forceRebuild = true)

    fun clearCodebaseIndex() {
        codeIndexJob?.cancel()
        codeIndexJob = null
        codeIndexBuilding = false
        val dir = currentCodebaseWorkspaceDir()
        synchronized(codeIndexCacheLock) {
            codeIndexCache.remove(dir)
            codeIndexLastBuiltAt.remove(dir)
        }
        runBlocking(Dispatchers.Default) {
            runCatching { CodebaseIndexStore(dir, platformDataDir()).clear() }
        }
        codeIndexFileCount = 0
        codeIndexChunkCount = 0
        codeIndexStatus = "已清除当前工作区的代码库索引"
        notice = "已清除当前工作区的代码库索引"
    }

    private fun cacheCodeIndex(dir: String, data: CodebaseIndexData) {
        synchronized(codeIndexCacheLock) {
            codeIndexCache.remove(dir)
            codeIndexCache[dir] = data
            while (codeIndexCache.size > 2) codeIndexCache.remove(codeIndexCache.keys.first())
            codeIndexLastBuiltAt[dir] = nowMillis()
        }
    }

    private suspend fun loadCachedCodeIndex(dir: String): CodebaseIndexData {
        synchronized(codeIndexCacheLock) { codeIndexCache[dir] }?.let { return it }
        val loaded = withContext(Dispatchers.Default) { CodebaseIndexStore(dir, platformDataDir()).load() }
        synchronized(codeIndexCacheLock) {
            codeIndexCache[dir] = loaded
            while (codeIndexCache.size > 2) codeIndexCache.remove(codeIndexCache.keys.first())
        }
        return loaded
    }

    private suspend fun buildCodebaseIndexInternal(
        dir: String,
        forceRebuild: Boolean,
        allowUnembedded: Boolean,
        onProgress: (total: Int, embedded: Int) -> Unit,
    ): CodebaseIndexData {
        val store = CodebaseIndexStore(dir, platformDataDir())
        val previous = if (forceRebuild) null else loadCachedCodeIndex(dir)
        val data = CodebaseIndexer.build(
            workspaceDir = dir,
            scope = indexScope(),
            previous = previous,
            embed = { inputs -> embedTexts(inputs) },
            allowUnembedded = allowUnembedded,
            onProgress = onProgress,
        )
        withContext(Dispatchers.Default) { store.save(data) }
        cacheCodeIndex(dir, data)
        return data
    }

    private suspend fun performCodebaseSearch(
        query: String,
        pathFilter: String?,
        limit: Int,
        workspaceOverride: String?,
    ): String {
        val dir = (workspaceOverride?.trim().orEmpty().ifBlank { currentCodebaseWorkspaceDir() })
            .ifBlank { effectiveWorkspaceDir() }
        return codeIndexMutex.withLockResult {
            val store = CodebaseIndexStore(dir, platformDataDir())
            val lastBuilt = synchronized(codeIndexCacheLock) { codeIndexLastBuiltAt[dir] } ?: 0L
            var data: CodebaseIndexData = loadCachedCodeIndex(dir)
            val fresh = nowMillis() - lastBuilt < 30_000L && data.chunks.isNotEmpty() && data.scope == indexScope()
            var degradedNote = ""
            if (!fresh) {
                try {
                    data = buildCodebaseIndexInternal(dir, forceRebuild = false, allowUnembedded = true) { _, _ -> }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    degradedNote = "\n（增量索引刷新失败：${t.message ?: "未知错误"}，使用已有索引检索。）"
                }
            }
            val scopeChanged = data.scope != indexScope()
            if (data.chunks.isEmpty()) {
                return@withLockResult "工作区代码索引为空（目录：$dir）。可在设置中构建索引，或先用 list_dir / read_file 查看目录。"
            }
            val hasVectors = data.chunks.any { it.vector.isNotBlank() && !scopeChanged }
            val queryVector = if (hasVectors && indexAvailable()) {
                runCatching { embedTexts(listOf(query)).getOrNull()?.firstOrNull() }.getOrNull()
            } else null
            if (queryVector == null && !hasVectors) {
                degradedNote += "\n（当前仅有本地关键词索引，语义向量不可用或尚未构建；可在设置中重建索引。）"
            }
            val hits = CodebaseHybridSearch.search(
                query = query,
                queryVector = queryVector,
                chunks = data.chunks,
                limit = limit,
                pathFilter = pathFilter,
            )
            if (hits.isEmpty()) {
                return@withLockResult "代码库索引中未找到与「${query.take(80)}」匹配的代码片段（目录：$dir）。可换用符号名、函数名或更具体的关键词重试，或配合 read_file 阅读已知文件。$degradedNote"
            }
            if (dir == currentCodebaseWorkspaceDir()) {
                codeIndexFileCount = data.fileCount
                codeIndexChunkCount = data.chunks.size
            }
            val sb = StringBuilder()
            sb.append("代码库混合检索（").append(dir).append("）：命中 ").append(hits.size).append(" 个片段，相关度由高到低：")
            sb.append(degradedNote).append("\n")
            val sbLenLimit = 14_000
            for ((index, hit) in hits.withIndex()) {
                val section = buildString {
                    append("### ").append(index + 1).append(". ").append(hit.path)
                        .append(':').append(hit.startLine).append('-').append(hit.endLine)
                        .append("（相关度 ").append(kotlin.math.round(hit.score * 100f) / 100f).append("）\n")
                    append("````kotlin\n").append(hit.text.take(2400)).append("\n````\n\n")
                }
                if (sb.length + section.length > sbLenLimit) break
                sb.append(section)
            }
            sb.toString().trimEnd()
        }
    }

    private suspend fun <T> Mutex.withLockResult(action: suspend () -> T): T {
        lock()
        try {
            return action()
        } finally {
            unlock()
        }
    }

    private class ResolvedModelTarget(
        val backend: ChatBackend,
        val model: String,
        val displayModel: String,
    )

    private fun resolveModelTarget(modelKey: String): ResolvedModelTarget? {
        val key = modelKey.trim()
        if (key.isEmpty()) return null
        val directPair = parseDirectModelKey(key)
        return if (directPair != null && directPair.first == PIRTEN_GEMINI_PROVIDER_ID) {
            ResolvedModelTarget(pirtenGeminiBackend, key, "Pirten / ${directPair.second}")
        } else if (directPair != null) {
            val provider = config.directProviders.firstOrNull { it.id == directPair.first && it.enabled } ?: return null
            val providerName = provider.name.trim().ifBlank { "第三方服务" }
            ResolvedModelTarget(directApiBackend, key, "$providerName / ${directPair.second}")
        } else {
            val backend = if (catalog.serviceDefaults) builtInModels else remoteGateway
            ResolvedModelTarget(backend, key, key)
        }
    }

    /** 解析轻量辅助模型目标：显式指定 → 设置覆盖 → 同渠道轻量档 → 会话模型兜底，并映射到对应后端。 */
    fun resolveSmallModelTarget(
        sessionModel: String,
        explicit: String = "",
        task: AuxiliaryTask? = null,
    ): Pair<ChatBackend, String>? {
        val candidates = availableModelOptions()
        val resolution = SmallModelResolver.resolveForTask(config.settings, sessionModel, candidates, task, explicit)
        val target = resolveModelTarget(resolution.key) ?: resolveModelTarget(sessionModel)
            ?: candidates.firstOrNull()?.let { resolveModelTarget(it.key) }
        return target?.let { it.backend to it.model }
    }

    private fun maybeGenerateConversationTitle(
        convId: String,
        isFirstUser: Boolean,
        placeholderTitle: String,
        userText: String,
        sessionModel: String,
        assistantSnippet: String,
    ) {
        if (!isFirstUser || sessionModel.isBlank()) return
        val resolution = SmallModelResolver.resolveForTask(
            config.settings, sessionModel, availableModelOptions(), AuxiliaryTask.TITLE,
        )
        if (resolution.source == SmallModelResolution.Source.SESSION_FALLBACK) return
        synchronized(titleJobs) {
            if (convId in autoTitleConvIds || convId in manualTitleConvIds || titleJobs.containsKey(convId)) return
            val conv = store.conversations.firstOrNull { it.id == convId } ?: return
            if (conv.title != placeholderTitle) return
            val job = scope.launch {
                try {
                    val target = resolveModelTarget(resolution.key) ?: return@launch
                    val prompt = buildString {
                        append("请根据下面的首轮对话生成一个简短、贴切的会话标题。\n")
                        append("只输出标题本身，不要引号、书名号、结尾标点或任何解释。\n\n")
                        append("用户：").append(userText.take(500)).append('\n')
                        if (assistantSnippet.isNotBlank()) append("助手：").append(assistantSnippet.take(300))
                    }
                    val result = withTimeoutOrNull(15_000L) {
                        target.backend.chat(
                            config = config,
                            model = target.model,
                            messages = listOf(ChatMessage(role = Role.USER, content = prompt)),
                            systemPrompt = "你是会话标题生成器，只输出不超过 16 个字（或 8 个英文单词）的纯文本标题。",
                            temperature = 0.3f,
                            maxTokens = 64,
                        )
                    } ?: return@launch
                    if (!result.success) return@launch
                    val clean = SmallModelResolver.sanitizeTitle(result.content)
                    if (clean.isBlank()) return@launch
                    val current = store.conversations.firstOrNull { it.id == convId } ?: return@launch
                    if (convId in manualTitleConvIds || current.title != placeholderTitle) return@launch
                    val next = store.copy(conversations = store.conversations.map {
                        if (it.id == convId) it.copy(title = clean) else it
                    })
                    store = next
                    conversationStore.save(next)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    // 标题美化失败时保留本地截断标题，不影响对话。
                } finally {
                    synchronized(titleJobs) { titleJobs.remove(convId) }
                }
            }
            titleJobs[convId] = job
        }
    }

    /** Agent 会话回调：把每一步助手输出、工具调用、工具结果、计划与改动记录落到当前会话里并驱动 UI。 */
    private inner class ChatAgentSession(
        val convId: String,
        val task: TaskRun,
        private val reviewBackend: com.abzmdbzb.chat.core.engine.ChatBackend,
    ) : AgentSession {
        private val guidanceQueue = ArrayDeque<ChatMessage>()
        private val consumed = mutableSetOf<String>()
        private var stepId = ""
        private var preview: FileChange? = null
        private var approvedTool = ""
        private fun conversation(): Conversation = store.conversations.firstOrNull { it.id == convId }
            ?: throw CancellationException("会话已关闭")

        private fun checkpoint(
            stage: TaskStage, callId: String = "", approval: String = "",
            message: ChatMessage? = null, starting: Boolean = false, newStep: Boolean = false,
        ) {
            val conv = conversation()
            val run = conv.currentRun()?.takeIf { it.id == task.id } ?: error("当前任务已变化，暂停执行")
            val event = TaskEvent(nowMillis(), stage, stepId, callId, approval, message?.toolReceipt?.status, message?.id.orEmpty())
            val updated = run.copy(
                stage = stage, events = run.events + event, steps = run.steps + if (newStep) 1 else 0,
                activeCallId = if (starting) callId else "", preview = if (starting) preview else null,
                plan = conv.plan,
                actualModel = conv.messages.lastOrNull { it.runId == task.id && it.role == Role.ASSISTANT && it.requestId.isNotBlank() }?.model ?: run.actualModel,
            )
            val next = conv.copy(
                runs = conv.runs.map { if (it.id == run.id) updated else it },
                messages = if (message == null) conv.messages else conv.messages + message,
                updatedAt = event.at,
            )
            if (!admitConversation(next, false)) {
                if (message?.role == Role.TOOL) {
                    store = store.copy(conversations = store.conversations.map { if (it.id == convId) next else it })
                }
                error("检查点写入失败，后续操作已暂停。请检查数据目录。")
            }
        }

        fun finish() = checkpoint(conversation().finishStage())

        fun enqueueGuidance(message: ChatMessage) {
            synchronized(guidanceQueue) { guidanceQueue.add(message) }
        }

        override suspend fun takeGuidanceMessages(): List<ChatMessage> = synchronized(guidanceQueue) {
            val out = guidanceQueue.toList()
            consumed += out.map { it.id }
            guidanceQueue.clear()
            out
        }

        override suspend fun onAssistantStart(model: String): String {
            stepId = newId("step")
            val conv = conversation()
            if (task.steps > 0) consumed += conv.messages.filter { it.runId == task.id && it.guidance && it.stepId.isEmpty() }
                .filterNot { pending -> guidanceQueue.any { it.id == pending.id } }.map { it.id }
            if (consumed.isNotEmpty()) {
                val updated = conv.copy(messages = conv.messages.map {
                    if (it.id in consumed) it.copy(stepId = stepId) else it
                })
                store = store.copy(conversations = store.conversations.map { if (it.id == convId) updated else it })
                consumed.clear()
            }
            generationStatus = "等待模型首段"
            val msg = ChatMessage(
                id = stepId, stepId = stepId, runId = task.id, role = Role.ASSISTANT,
                model = model, generationStartedAtMs = nowMillis(),
            )
            checkpoint(TaskStage.MODEL, message = msg, newStep = true)
            generatingMessageId = msg.id
            return msg.id
        }

        override suspend fun onStepResponse(messageId: String, result: com.abzmdbzb.chat.core.engine.ChatResult) {
            val actual = result.model.takeIf { it.isNotBlank() && parseDirectModelKey(task.model) == null }
            updateMessage(convId, messageId, false) {
                it.copy(requestId = result.requestId, attemptId = result.attemptId, attempts = result.attempts, model = actual ?: it.model)
            }
        }

        override suspend fun onAssistantDelta(messageId: String, content: String, reasoning: String, usage: UsageInfo?) {
            recordUsage(convId, usage)
            updateMessage(convId, messageId, persist = false) { m ->
                val elapsed = m.generationStartedAtMs.takeIf { it > 0L }?.let { (nowMillis() - it).coerceAtLeast(0L) }
                m.copy(
                    content = content,
                    reasoning = reasoning,
                    usage = usage ?: m.usage,
                    firstDeltaMs = m.firstDeltaMs ?: elapsed?.takeIf { content.isNotEmpty() || reasoning.isNotEmpty() },
                    generationDurationMs = elapsed ?: m.generationDurationMs,
                )
            }
        }

        override suspend fun onAssistantDone(
            messageId: String,
            content: String,
            reasoning: String,
            toolCalls: List<ToolCallItem>,
            finishReason: String?,
            usage: UsageInfo?,
            error: String?,
        ) {
            recordUsage(convId, usage)
            updateMessage(convId, messageId, persist = false) { m ->
                val elapsed = m.generationStartedAtMs.takeIf { it > 0L }?.let { (nowMillis() - it).coerceAtLeast(1L) }
                m.copy(
                    content = content.ifEmpty { m.content },
                    reasoning = reasoning.ifEmpty { m.reasoning },
                    toolCalls = toolCalls,
                    usage = usage ?: m.usage,
                    error = error,
                    generationDurationMs = elapsed ?: m.generationDurationMs,
                    generationStartedAtMs = 0L,
                )
            }
            checkpoint(if (toolCalls.isEmpty()) TaskStage.MODEL else TaskStage.EXECUTING)
            if (generatingMessageId == messageId) generatingMessageId = null
        }

        override suspend fun onToolStart(call: ToolCallItem, argsJson: String) {
            preview = null
            approvedTool = ""
            activeTools = activeTools.filterNot { it.callId == call.id } + ActiveToolRun(
                callId = call.id,
                toolName = call.name,
                args = argsJson,
                startedAt = nowMillis(),
                status = when (call.name) {
                    "generate_image" -> "正在准备生成图片"
                    "generate_video" -> "正在准备生成视频"
                    else -> ""
                },
            )
        }

        private fun executionBlock(): String? {
            val workspace = workspaceFor(conversation())
            val modeSession = conversation().modeId.isNotBlank()
            return when {
                (!config.settings.agentEnabled && !modeSession) || config.settings.agentAccessMode.name != task.accessMode -> "权限已变更，已暂停执行。"
                task.workspaceId != workspace.id || task.workspaceDir != workspace.path.trim().ifBlank { effectiveWorkspaceDir() } ||
                    AgentWorkspace.effectiveRoot != task.workspaceDir -> "原工作区已变更，已暂停执行。"
                else -> null
            }
        }

        override suspend fun beforeToolExecution(call: ToolCallItem, tool: ToolDef, approval: String): String? {
            executionBlock()?.let { return it }
            if (tool.readOnly) return null
            if (task.accessMode != AgentAccessMode.AUTO.name && tool.requiresApproval && approvedTool != tool.name) {
                return "授权已失效，未执行。"
            }
            if (tool.name == "write_file" || tool.name == "replace_in_file") {
                val args = Json.parseToJsonElement(call.arguments.trim()).jsonObject
                val current = previewFileChange(tool.name, args, task.workspaceDir) ?: return "无法核对文件，请先重新读取。"
                if (preview != null && preview != current) return "文件在确认期间已变化，操作未执行，请重新读取。"
                if (current.before == null && fileExists(current.filePath)) return "无法核对原文件，操作未执行。"
                preview = current
            }
            checkpoint(TaskStage.EXECUTING, call.id, approval, starting = true)
            return executionBlock()
        }

        override suspend fun onToolResult(
            call: ToolCallItem,
            argsJson: String,
            result: String,
            ok: Boolean,
            durationMs: Long,
            fileChanges: List<FileChange>,
            receipt: ToolReceipt,
            media: List<ChatMedia>,
        ): ChatMessage {
            activeTools = activeTools.filterNot { it.callId == call.id }
            val toolMsg = ChatMessage(
                role = Role.TOOL, runId = task.id, stepId = stepId,
                content = result,
                toolCallId = call.id,
                toolName = call.name,
                toolArgs = argsJson,
                toolOk = ok,
                toolReceipt = receipt,
                model = modelLabel(task.model),
                fileChanges = fileChanges,
                toolDurationMs = durationMs,
                media = media,
                mediaMode = media.firstOrNull()?.kind.orEmpty(),
            )
            checkpoint(TaskStage.EXECUTING, call.id, receipt.approval, message = toolMsg)
            return toolMsg
        }

        override suspend fun onPlanUpdate(steps: List<PlanStep>) {
            val conv = store.conversations.firstOrNull { it.id == convId } ?: return
            val updated = conv.copy(plan = steps, updatedAt = nowMillis())
            store = store.copy(conversations = store.conversations.map { if (it.id == convId) updated else it })
            checkpoint(TaskStage.EXECUTING)
        }

        override suspend fun onContextSummaryStarted() {
            if (generatingConversationId == convId) generationStatus = "正在整理早期上下文摘要…"
        }

        override suspend fun onContextCompacted(removedMessages: Int, beforeChars: Int, afterChars: Int) {
            notice = if (removedMessages > 0) {
                "上下文较长，已自动压缩早期对话（省略 $removedMessages 条消息，约 ${beforeChars / 1000}k → ${afterChars / 1000}k 字符）"
            } else {
                "上下文较长，已自动裁剪早期工具输出（约 ${beforeChars / 1000}k → ${afterChars / 1000}k 字符）"
            }
        }

        override suspend fun requestApproval(tool: ToolDef, args: JsonObject): Boolean =
            requestApprovalDecision(tool, args) != ApprovalDecision.REJECT

        /** 「代我审批」：仅对工作区内低风险操作交由审查模型判断，任何不确定或失败都回退到用户确认。 */
        private suspend fun reviewToolCall(tool: ToolDef, args: JsonObject, workspaceDir: String): ApprovalDecision? {
            if (com.abzmdbzb.chat.core.agent.ToolRiskPolicy.requiresUserConfirmation(tool.name, args, workspaceDir)) {
                return null
            }
            val prompt = buildString {
                append("你是本地 Agent 的操作审查员。只根据以下事实判断这次工具调用是否属于低风险、且符合用户目标。\n")
                append("工作目录：$workspaceDir\n")
                append("任务目标：").append(conversation().messages.firstOrNull { it.id == task.goalId }?.content?.take(300).orEmpty()).append('\n')
                append("工具：${tool.name}\n")
                append("说明：${tool.description.take(300)}\n")
                append("参数：${args.toString().take(1200)}\n")
                append("规则：工作区外写入、删除、破坏性命令、联网下载执行、提交表单或操控鼠标键盘一律不允许。")
                append("只输出严格 JSON：{\"allow\":true} 或 {\"allow\":false}，不要解释。")
            }
            val smallTarget = resolveSmallModelTarget(task.model, task = AuxiliaryTask.REVIEW)
            val result = withTimeoutOrNull(12_000L) {
                (smallTarget?.first ?: reviewBackend).chat(
                    config = config,
                    model = smallTarget?.second ?: task.model,
                    messages = listOf(ChatMessage(role = Role.USER, content = prompt)),
                    systemPrompt = "你是谨慎的本地操作审查员，只输出 JSON。",
                    temperature = 0f,
                    maxTokens = 40,
                )
            } ?: return null
            if (!result.success) return null
            val answer = result.content
            val allow = Regex("\"allow\"\\s*:\\s*true", RegexOption.IGNORE_CASE).containsMatchIn(answer) &&
                !Regex("\"allow\"\\s*:\\s*false", RegexOption.IGNORE_CASE).containsMatchIn(answer)
            return if (allow) ApprovalDecision.ALLOW_ONCE else null
        }

        override suspend fun requestApprovalDecision(tool: ToolDef, args: JsonObject): ApprovalDecision {
            if (executionBlock() != null) return ApprovalDecision.REJECT
            val currentConv = conversation()
            preview = previewFileChange(tool.name, args, task.workspaceDir)
            if (tool.name in config.settings.alwaysAllowTools || tool.name in currentConv.approvedTools) {
                approvedTool = tool.name
                return if (tool.name in config.settings.alwaysAllowTools) ApprovalDecision.ALLOW_ALWAYS else ApprovalDecision.ALLOW_CONVERSATION
            }
            if (config.settings.agentAccessMode == AgentAccessMode.REVIEW &&
                reviewToolCall(tool, args, task.workspaceDir) == ApprovalDecision.ALLOW_ONCE
            ) {
                approvedTool = tool.name
                return ApprovalDecision.ALLOW_ONCE
            }
            checkpoint(TaskStage.APPROVAL, activeTools.lastOrNull()?.callId.orEmpty())
            val approval = PendingToolApproval(
                id = newId("appr"),
                toolName = tool.name,
                description = tool.description,
                args = args.toString(),
                diffPreview = preview,
                workspace = task.workspaceDir,
                model = modelLabel(task.model),
                goal = currentConv.messages.firstOrNull { it.id == task.goalId }?.let { goal ->
                    goal.content.ifBlank { goal.attachments.joinToString { it.name } }
                }.orEmpty(),
                deferred = CompletableDeferred(),
            )
            pendingApproval = approval
            val decision = try {
                approval.deferred.await()
            } finally {
                if (pendingApproval?.id == approval.id) pendingApproval = null
            }
            if (executionBlock() != null) return ApprovalDecision.REJECT
            if (decision != ApprovalDecision.REJECT) approvedTool = tool.name
            when (decision) {
                ApprovalDecision.ALLOW_CONVERSATION -> {
                    val conv = store.conversations.firstOrNull { it.id == convId }
                    if (conv != null && tool.name !in conv.approvedTools) {
                        val updated = conv.copy(approvedTools = conv.approvedTools + tool.name)
                        store = store.copy(conversations = store.conversations.map { if (it.id == convId) updated else it })
                        conversationStore.save(store)
                    }
                    notice = "本对话已允许 ${tool.name} 免确认执行（可在智能体菜单中清除）"
                }
                ApprovalDecision.ALLOW_ALWAYS -> {
                    val list = config.settings.alwaysAllowTools
                    if (tool.name !in list) {
                        updateSettings(config.settings.copy(alwaysAllowTools = list + tool.name))
                    }
                    notice = "已始终允许 ${tool.name} 免确认执行（可在智能体菜单中清除）"
                }
                else -> Unit
            }
            return decision
        }
    }

    fun retryLast(): SendResult {
        if (generatingConversationId != null) return SendResult.REJECTED
        val conv = activeConversation()
        val original = conv.messages.lastOrNull { it.role == Role.USER && !it.guidance } ?: return SendResult.REJECTED
        val run = conv.currentRun()
        if (run != null && run.stage.resumable) return continueTask()
        if (run != null && conv.messages.any { it.runId == run.id && it.role == Role.TOOL && it.toolReceipt?.readOnly != true }) {
            notice = "此任务已有操作记录，请发送新的要求，避免重复执行。"
            return SendResult.REJECTED
        }
        return if (original.mediaMode.isNotBlank()) {
            generateMedia(
                raw = original.content, mode = original.mediaMode, aspectRatio = original.mediaAspectRatio,
                size = original.mediaSize, seconds = original.mediaSeconds,
            )
        } else startMessage(original.content, original = original)
    }

    fun continueTask(reviewed: Boolean = false): SendResult {
        if (generatingConversationId != null) return SendResult.REJECTED
        val conv = activeConversation()
        val task = conv.currentRun()?.takeIf { it.stage.resumable } ?: return SendResult.REJECTED
        val original = conv.messages.firstOrNull { it.id == task.goalId } ?: return SendResult.REJECTED
        val workspace = workspaceFor(conv)
        val runDir = workspace.path.trim().ifBlank { effectiveWorkspaceDir() }
        val conflict = when {
            task.workspaceId != workspace.id || runDir != task.workspaceDir -> "工作区已变更，请恢复原目录后继续。"
            task.accessMode != config.settings.agentAccessMode.name -> "权限已变更，请核对原权限或另发新任务。"
            task.steps >= AgentRuntime.MAX_STEPS -> "本次任务已达到轮数上限，请整理剩余目标后另发任务。"
            task.stage == TaskStage.REVIEW && !reviewed -> "上次操作结果待核对，确认实际状态后才能继续。"
            else -> null
        }
        if (conflict != null) {
            notice = conflict
            return SendResult.REJECTED
        }
        val changes = conv.messages.filter { it.runId == task.id }.flatMap { it.fileChanges }
            .filterNot { it.undone }.associateBy { it.filePath }
        for ((path, change) in changes) {
            if (runCatching { readTextFile(path) == change.after }.getOrDefault(false)) continue
            notice = "文件 ${change.path} 已变化或不可读，暂停恢复以免覆盖，请重新核对。"
            return SendResult.REJECTED
        }
        return startMessage(original.content, original = original, resume = task)
    }

    // ------------------------------------------------------------------
    // MCP Server 管理
    // ------------------------------------------------------------------

    private fun mcpServerKey(server: McpServerConfig): String {
        val raw = server.name.ifBlank { server.id }
        val cleaned = buildString {
            for (ch in raw) append(if (ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == '_' || ch == '-') ch else '_')
        }.trim('_')
        return cleaned.ifBlank { server.id.filter { it.isLetterOrDigit() || it == '_' || it == '-' }.ifBlank { "srv" } }
    }

    private fun mcpToolName(serverKey: String, toolName: String): String {
        val t = buildString {
            for (ch in toolName) append(if (ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == '_' || ch == '-') ch else '_')
        }.trim('_').ifBlank { "tool" }
        val prefix = "mcp__${serverKey}__"
        val maxTool = (64 - prefix.length).coerceAtLeast(8)
        return prefix + t.take(maxTool)
    }

    private fun uniqueModeMcpServerKey(server: McpServerConfig, used: MutableSet<String>): String {
        val base = mcpServerKey(server)
        var candidate = base
        var suffix = 2
        while (!used.add(candidate) && suffix < 100) {
            val tail = "_$suffix"
            candidate = base.take((40 - tail.length).coerceAtLeast(1)) + tail
            suffix++
        }
        return candidate
    }

    /** 按模式独立同步 MCP：不触碰全局 mcpRuntime 与 pluginManager.toolRegistry。 */
    private suspend fun ensureModeMcpTools(mode: ModeConfig): Pair<List<ToolDef>, List<String>> {
        if (!workspaceMode) return emptyList<ToolDef>() to emptyList()
        return withContext(Dispatchers.Default) {
            synchronized(modeMcpLock) {
                val signature = modeMcpConfigSignature(mode.mcpServers)
                val state = modeMcpStates.getOrPut(mode.id) {
                    ModeMcpState(mode.id, createMcpRuntime())
                }
                if (state.signature == signature) return@synchronized state.tools to state.errors

                val enabledIds = mode.mcpServers.filter { it.enabled }.map { it.id }.toSet()
                runCatching { state.runtime.retain(enabledIds) }
                val tools = ArrayList<ToolDef>()
                val usedNames = HashSet<String>()
                val usedKeys = HashSet<String>()
                val statuses = LinkedHashMap<String, McpServerStatus>()
                val errors = ArrayList<String>()
                for (server in mode.mcpServers) {
                    if (!server.enabled) {
                        runCatching { state.runtime.disconnect(server.id) }
                        statuses[server.id] = McpServerStatus(server.id, false, error = "已停用")
                        continue
                    }
                    val result = runCatching { state.runtime.sync(server) }.getOrElse { t ->
                        McpSyncResult(server.id, false, error = t.message ?: "连接失败")
                    }
                    if (!result.ok) {
                        val msg = result.error ?: "连接失败"
                        statuses[server.id] = McpServerStatus(server.id, false, error = msg)
                        errors.add("${server.name.ifBlank { server.id }}：$msg")
                        continue
                    }
                    val serverKey = uniqueModeMcpServerKey(server, usedKeys)
                    val registered = ArrayList<String>()
                    for (tool in result.tools) {
                        val baseName = mcpToolName(serverKey, tool.name)
                        var candidate = baseName
                        var suffix = 2
                        while (candidate in usedNames && suffix < 100) {
                            candidate = baseName.take(60) + "_" + suffix
                            suffix++
                        }
                        if (!usedNames.add(candidate)) continue
                        val schema = runCatching { Json.parseToJsonElement(tool.inputSchema).jsonObject }
                            .getOrElse { buildJsonObject { put("type", kotlinx.serialization.json.JsonPrimitive("object")) } }
                        val runtime = state.runtime
                        val def = ToolDef(
                            name = candidate,
                            description = "[模式 MCP · ${server.name.ifBlank { server.id }}] ${tool.description}",
                            parameters = schema,
                            requiresApproval = !tool.readOnly && !server.autoApprove,
                            readOnly = tool.readOnly,
                            handler = { args -> runtime.call(server, tool.name, args) },
                        )
                        tools.add(def)
                        registered.add(candidate)
                    }
                    statuses[server.id] = McpServerStatus(server.id, true, registered)
                }
                state.signature = signature
                state.tools = tools
                state.statuses = statuses
                state.errors = errors
                tools to errors
            }
        }
    }

    /** 组装模式隔离运行时：模式白名单内置工具 + 模式 MCP；load_skill 只扫描模式 Skill 目录。 */
    internal suspend fun buildModeToolScope(
        mode: ModeConfig,
        workspaceDir: String,
        accessMode: AgentAccessMode,
    ): ModeToolScope {
        val skillRoots = SkillCatalog.modeRoots(mode.id, mode.skillDirs)
        val skills = runCatching {
            withContext(Dispatchers.Default) { SkillCatalog.discoverRoots(skillRoots) }
        }.getOrDefault(emptyList())
        val (mcpTools, mcpErrors) = ensureModeMcpTools(mode)
        val all = ArrayList<ToolDef>()
        pluginManager.toolRegistry?.list().orEmpty().forEach { tool ->
            if (tool.name != "load_skill" && ModeToolGroups.allows(mode.toolGroups, tool.name)) all.add(tool)
        }
        if (ModeToolGroups.SKILLS in mode.toolGroups) {
            all.add(SkillTools.loadSkillDef(workspaceDir = { workspaceDir }, scopedRoots = { skillRoots }))
        }
        all.addAll(mcpTools)
        val visible = all.distinctBy { it.name }
            .filter { accessMode != AgentAccessMode.READ_ONLY || it.readOnly }
        val registry = ToolRegistry()
        for (tool in visible) registry.register(tool)
        return ModeToolScope(mode, visible, registry, skills, skillRoots, mcpErrors)
    }

    internal fun modeToolPreview(modeId: String): List<String> {
        val mode = modeById(modeId) ?: return emptyList()
        val builtins = pluginManager.toolRegistry?.list().orEmpty()
            .filter { it.name != "load_skill" && ModeToolGroups.allows(mode.toolGroups, it.name) }
            .map { it.name }
        return if (ModeToolGroups.SKILLS in mode.toolGroups) builtins + "load_skill" else builtins
    }

    /** 重新连接所有启用的 MCP Server，并把它们的工具注册/注销到 ToolRegistry。 */
    private fun refreshMcpServers() {
        if (!workspaceMode) return
        val servers = config.mcpServers
        val generation = ++mcpGeneration
        mcpRefreshJob?.cancel()
        mcpSyncing = true
        mcpRefreshJob = scope.launch {
            try {
                val results = withContext(Dispatchers.Default) {
                    val enabledIds = servers.filter { it.enabled }.map { it.id }.toSet()
                    mcpRuntime.retain(enabledIds)
                    servers.map { s ->
                        s to if (!s.enabled) {
                            mcpRuntime.disconnect(s.id)
                            McpSyncResult(s.id, false, error = "已停用")
                        } else {
                            mcpRuntime.sync(s)
                        }
                    }
                }
                if (generation != mcpGeneration) return@launch
                val registry = pluginManager.toolRegistry
                val statuses = LinkedHashMap<String, McpServerStatus>()
                if (registry != null) {
                    mcpRegisteredTools.forEach { registry.unregister(it) }
                    val newTools = ArrayList<String>()
                    for ((server, result) in results) {
                        if (!server.enabled) {
                            statuses[server.id] = McpServerStatus(server.id, false, error = "已停用")
                            continue
                        }
                        if (!result.ok) {
                            statuses[server.id] = McpServerStatus(server.id, false, error = result.error ?: "连接失败")
                            continue
                        }
                        val serverKey = mcpServerKey(server)
                        val registered = ArrayList<String>()
                        for (tool in result.tools) {
                            val baseName = mcpToolName(serverKey, tool.name)
                            var candidate = baseName
                            var suffix = 2
                            while (registry.get(candidate) != null && suffix < 100) {
                                candidate = baseName.take(60) + "_" + suffix
                                suffix++
                            }
                            val schema = runCatching { Json.parseToJsonElement(tool.inputSchema).jsonObject }
                                .getOrElse { buildJsonObject { put("type", kotlinx.serialization.json.JsonPrimitive("object")) } }
                            val def = ToolDef(
                                name = candidate,
                                description = "[MCP · ${server.name.ifBlank { server.id }}] ${tool.description}",
                                parameters = schema,
                                requiresApproval = !tool.readOnly && !server.autoApprove,
                                readOnly = tool.readOnly,
                                handler = { args -> mcpRuntime.call(server, tool.name, args) },
                            )
                            if (runCatching { registry.register(def) }.isSuccess) {
                                registered.add(candidate)
                                newTools.add(candidate)
                            }
                        }
                        statuses[server.id] = McpServerStatus(server.id, true, registered)
                    }
                    mcpRegisteredTools = newTools
                }
                mcpStatuses = statuses
                ticker++
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                if (generation == mcpGeneration) notice = "MCP 刷新失败：${t.message ?: "未知错误"}"
            } finally {
                if (generation == mcpGeneration) mcpSyncing = false
            }
        }
    }

    /** 手动触发一次 MCP 重连刷新。 */
    fun reloadMcp() {
        refreshMcpServers()
    }

    /** 测试连接（不修改已保存配置），结果通过 notice 与可选回调提示。 */
    fun testMcpServer(server: McpServerConfig, onResult: ((String) -> Unit)? = null) {
        if (!workspaceMode) {
            val msg = "MCP 目前仅支持桌面端（Windows）"
            notice = msg
            onResult?.invoke(msg)
            return
        }
        val label = server.name.ifBlank { server.id }
        scope.launch {
            val pending = "正在连接 MCP：$label…"
            notice = pending
            onResult?.invoke(pending)
            // 使用独立的临时运行时测试连接，避免未保存的草稿配置覆盖正在使用的连接
            val probe = createMcpRuntime()
            val res = withContext(Dispatchers.Default) {
                try {
                    probe.sync(server)
                } finally {
                    runCatching { probe.shutdown() }
                }
            }
            val msg = if (res.ok) {
                val names = res.tools.joinToString("、") { it.name }.take(240)
                "MCP 连接成功：${res.tools.size} 个工具${if (names.isNotBlank()) "（$names）" else ""}"
            } else {
                "MCP 连接失败：${res.error ?: "未知错误"}"
            }
            notice = msg
            onResult?.invoke(msg)
        }
    }

    /** 应用退出时关闭 MCP 子进程与连接。 */
    fun shutdown() {
        pirtenKeys.clear()
        embeddingCatalogJob?.cancel()
        gatewayRefreshJob?.cancel()
        chatJob?.cancel()
        mcpRefreshJob?.cancel()
        pluginMarketJob?.cancel()
        updateJob?.cancel()
        runCatching { externalPlugins.shutdown() }
        mcpGeneration++
        if (workspaceMode) runCatching { mcpRuntime.shutdown() }
        synchronized(modeMcpLock) {
            modeMcpStates.values.forEach { state -> runCatching { state.runtime.shutdown() } }
            modeMcpStates.clear()
        }
        mediaRefreshJob?.cancel()
        memoryIndexJob?.cancel()
        codeIndexJob?.cancel()
        subagentHost.shutdown()
        synchronized(titleJobs) {
            titleJobs.values.forEach { it.cancel() }
            titleJobs.clear()
        }
    }

    // ------------------------------------------------------------------
    // 插件 / 页面注册表
    // ------------------------------------------------------------------

    fun rootPages(): List<RootPage> =
        (pluginManager.kernel.root.get("ui.pages") as? PageRegistry)?.rootPages ?: emptyList()

    fun adminTabs(): List<AdminTabEntry> =
        (pluginManager.kernel.root.get("ui.pages") as? PageRegistry)?.adminTabs ?: emptyList()

    // ------------------------------------------------------------------
    // 外部插件（GitHub 插件市场 + 本地 .abzplugin）
    // ------------------------------------------------------------------

    fun externalPluginInfos(): List<ExternalPluginInfo> = externalPlugins.infos()

    fun pluginHasUpdate(info: ExternalPluginInfo): Boolean {
        val remote = pluginMarket?.plugins?.firstOrNull { it.id == info.manifest.id } ?: return false
        return compareAppVersions(remote.version, info.manifest.version) > 0
    }

    fun refreshPluginMarket(silent: Boolean = false) {
        pluginMarketJob?.cancel()
        pluginMarketLoading = true
        pluginMarketError = null
        if (!silent) pluginMarketMessage = "正在读取插件市场…"
        pluginMarketJob = scope.launch {
            val result = withContext(Dispatchers.Default) {
                pluginMarketplace.fetchIndex(config.settings.pluginMarketUrl)
            }
            result.onSuccess { index ->
                pluginMarket = index
                if (!silent) pluginMarketMessage = "已加载 ${index.plugins.size} 个插件"
            }.onFailure { t ->
                pluginMarketError = t.message ?: "插件市场加载失败"
                if (!silent) pluginMarketMessage = null
            }
            pluginMarketLoading = false
        }
    }

    fun installMarketplacePlugin(entry: PluginMarketEntry) {
        if (pluginBusyId != null) return
        pluginBusyId = entry.id
        pluginMarketError = null
        pluginMarketMessage = "正在下载 ${entry.name}…"
        scope.launch {
            val pkgResult = withContext(Dispatchers.Default) {
                pluginMarketplace.downloadPackage(entry)
            }
            val installResult = pkgResult.mapCatching { text ->
                externalPlugins.installPackageJson(text, "marketplace", entry.packageUrl).getOrThrow()
            }
            installResult.onSuccess { manifest ->
                pluginMarketMessage = "已安装 ${manifest.name} v${manifest.version}"
                pluginMarketError = null
            }.onFailure { t ->
                pluginMarketError = "安装失败：${t.message ?: "未知错误"}"
                pluginMarketMessage = null
            }
            pluginBusyId = null
            ticker++
        }
    }

    fun installPluginFromUrl(url: String) {
        val trimmed = url.trim()
        if (trimmed.isBlank()) {
            pluginMarketError = "请输入 .abzplugin 包地址"
            return
        }
        if (pluginBusyId != null) return
        pluginBusyId = "__url__"
        pluginMarketError = null
        pluginMarketMessage = "正在下载插件包…"
        scope.launch {
            val result = withContext(Dispatchers.Default) {
                runCatching {
                    val entry = PluginMarketEntry(id = "", name = "", version = "", packageUrl = trimmed)
                    val text = pluginMarketplace.downloadPackage(entry).getOrThrow()
                    externalPlugins.installPackageJson(text, "url", trimmed).getOrThrow()
                }
            }
            result.onSuccess { manifest ->
                pluginMarketMessage = "已安装 ${manifest.name} v${manifest.version}"
                pluginMarketError = null
            }.onFailure { t ->
                pluginMarketError = "安装失败：${t.message ?: "未知错误"}"
                pluginMarketMessage = null
            }
            pluginBusyId = null
            ticker++
        }
    }

    fun installPluginPackageText(text: String): Result<String> {
        return externalPlugins.installPackageJson(text, "local")
            .map { manifest ->
                pluginMarketMessage = "已安装 ${manifest.name} v${manifest.version}"
                pluginMarketError = null
                ticker++
                "${manifest.name} v${manifest.version}"
            }
            .onFailure { t ->
                pluginMarketError = "安装失败：${t.message ?: "未知错误"}"
                pluginMarketMessage = null
            }
    }

    fun installPluginFromFile(path: String) {
        val text = runCatching { com.abzmdbzb.chat.core.store.readTextFile(path) }.getOrNull()
        if (text.isNullOrBlank()) {
            pluginMarketError = "无法读取文件：$path"
            return
        }
        installPluginPackageText(text).onFailure { pluginMarketError = "安装失败：${it.message}" }
    }

    fun uninstallExternalPlugin(id: String) {
        if (externalPlugins.uninstall(id)) {
            pluginMarketMessage = "已卸载插件"
            pluginMarketError = null
            ticker++
        }
    }

    fun setExternalPluginEnabled(id: String, enabled: Boolean) {
        externalPlugins.setEnabled(id, enabled)
        ticker++
    }

    fun reloadExternalPlugin(id: String) {
        externalPlugins.reload(id)
        ticker++
    }

    fun updateExternalPluginConfig(id: String, configJson: String): Result<Unit> {
        val obj = runCatching { Json.parseToJsonElement(configJson) as? JsonObject }.getOrNull()
            ?: return Result.failure(IllegalArgumentException("配置需要是 JSON 对象"))
        return externalPlugins.updatePluginConfig(id, obj).also {
            ticker++
            if (it.isSuccess) pluginMarketMessage = "插件配置已保存" else pluginMarketError = it.exceptionOrNull()?.message
        }
    }

    fun invokeExternalPluginAction(pluginId: String, actionId: String) {
        externalPlugins.invokeAction(pluginId, actionId).onFailure {
            notice = "插件动作执行失败：${it.message}"
        }
        ticker++
    }

    // ------------------------------------------------------------------
    // 客户端更新（GitHub Releases）
    // ------------------------------------------------------------------

    fun checkForUpdates(silent: Boolean = false) {
        if (updateChecking || updateDownloading) return
        updateChecking = true
        updateError = null
        if (!silent) updateMessage = "正在检查更新…"
        updateJob = scope.launch {
            val result = withContext(Dispatchers.Default) { appUpdateManager.checkLatest() }
            result.onSuccess { info ->
                updateInfo = info
                if (info != null) {
                    updateDismissed = false
                    updateMessage = "发现新版本 v${info.version}"
                } else if (!silent) {
                    updateMessage = "当前已是最新版本 v$APP_VERSION_NAME"
                }
            }.onFailure { t ->
                updateError = t.message ?: "检查更新失败"
                if (!silent) updateMessage = null
            }
            updateChecking = false
        }
    }

    fun downloadUpdate() {
        val info = updateInfo ?: return
        if (updateDownloading) return
        updateDownloading = true
        updateError = null
        updateMessage = "正在下载 v${info.version}…"
        updateJob = scope.launch {
            val destDir = platformDataDir().trimEnd('/', '\\') + "/updates"
            val result = withContext(Dispatchers.Default) {
                appUpdateManager.download(info, destDir, platformName(), installed = isInstalledDesktopApp())
            }
            result.onSuccess { path ->
                updateDownloadedPath = path
                updateMessage = "已下载 v${info.version}：$path"
                if (platformName() != "windows") {
                    openDownloadedUpdate(path).onFailure { t ->
                        updateError = "已下载，但无法打开安装器：${t.message ?: "请手动安装"}"
                    }
                }
            }.onFailure { t ->
                updateError = t.message ?: "下载更新失败"
                updateMessage = null
            }
            updateDownloading = false
        }
    }

    fun openDownloadedUpdateNow() {
        val path = updateDownloadedPath ?: return
        openDownloadedUpdate(path).onSuccess {
            notice = "已打开更新安装包"
        }.onFailure {
            updateError = "无法打开更新包：${it.message ?: "请手动打开"}"
        }
    }

    /** 下载完成后一键重启更新：拉起安装/覆盖脚本，退出当前进程，脚本完成替换后自动重启客户端。 */
    fun restartToApplyUpdate() {
        val path = updateDownloadedPath ?: return
        if (updateRestarting) return
        updateError = null
        updateRestarting = true
        updateMessage = "正在启动更新，客户端即将重启…"
        installDownloadedUpdate(path).onSuccess {
            scope.launch {
                delay(600)
                runCatching { shutdown() }
                exitAppNow()
            }
        }.onFailure { t ->
            updateRestarting = false
            updateError = "无法启动更新：${t.message ?: "请手动运行安装包"}"
        }
    }

    fun openUpdatePage() {
        val url = updateInfo?.htmlUrl?.takeIf { it.isNotBlank() } ?: "https://github.com/$APP_GITHUB_REPO/releases/latest"
        openExternalUrl(url)
    }

    fun dismissUpdateBanner() {
        updateDismissed = true
    }

    init {
        syncActiveWorkspaceWithConversation(activeConversation())
        syncWorkspace(config)
        if (workspaceMode) BuiltinPluginSkill.ensureInstalled()
        externalPlugins.onChanged = { ticker++ }
        externalPlugins.startAll()
        externalPluginsStarted = true
        refreshPluginMarket(silent = true)
        if (config.settings.checkUpdatesOnLaunch) checkForUpdates(silent = true)
        refreshMcpServers()
        refreshGateway()
        // 内核状态变化（插件启停/重载/配置更新/服务上下线）时刷新界面
        pluginManager.onChanged = {
            ticker++
            if (settingsOpen && rootPages().none { it.id == "settings" }) {
                settingsOpen = false
            }
            // 插件重载后工具注册表会重建，若 MCP 工具丢失则自动重新连接
            if (workspaceMode && config.mcpServers.any { it.enabled } &&
                mcpRegisteredTools.isNotEmpty() && pluginManager.toolRegistry?.let { reg ->
                    mcpRegisteredTools.any { reg.get(it) == null }
                } == true
            ) {
                mcpRegisteredTools = emptyList()
                refreshMcpServers()
            }
        }
    }
}
