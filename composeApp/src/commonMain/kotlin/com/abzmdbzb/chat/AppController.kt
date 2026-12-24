package com.abzmdbzb.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.abzmdbzb.chat.core.catalog.ModelCatalog
import com.abzmdbzb.chat.core.catalog.ModelValidator
import com.abzmdbzb.chat.core.chat.ContextWindow
import com.abzmdbzb.chat.core.chat.MobileChatPolicy
import com.abzmdbzb.chat.core.agent.AgentRuntime
import com.abzmdbzb.chat.core.model.AgentModelPolicy
import com.abzmdbzb.chat.core.agent.AgentSession
import com.abzmdbzb.chat.core.agent.InstructionsLoader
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
import com.abzmdbzb.chat.core.model.parseDirectModelKey
import com.abzmdbzb.chat.core.model.resolveContextWindowTokens
import com.abzmdbzb.chat.core.model.workspaceNameFromPath
import com.abzmdbzb.chat.core.model.McpServerConfig
import com.abzmdbzb.chat.core.model.McpServerStatus
import com.abzmdbzb.chat.core.model.McpSyncResult
import com.abzmdbzb.chat.core.model.ModelGenerationSettings
import com.abzmdbzb.chat.core.model.ProviderConfig
import com.abzmdbzb.chat.core.model.generationFor
import com.abzmdbzb.chat.core.model.migrateLegacyGatewayUrl
import com.abzmdbzb.chat.core.model.withGenerationFor
import com.abzmdbzb.chat.core.remote.RemoteAutoRouteInfo
import com.abzmdbzb.chat.core.remote.RemoteAutoRouteSaveRequest
import com.abzmdbzb.chat.core.remote.RemoteImageRequest
import com.abzmdbzb.chat.core.remote.RemoteMediaModel
import com.abzmdbzb.chat.core.remote.RemoteMediaModelsResponse
import com.abzmdbzb.chat.core.remote.RemoteModelReasoning
import com.abzmdbzb.chat.core.remote.RemoteVideoRequest
import com.abzmdbzb.chat.core.skill.SkillCatalog
import com.abzmdbzb.chat.core.model.UpstreamBackupCodec
import com.abzmdbzb.chat.core.model.UpstreamImportMode
import com.abzmdbzb.chat.core.model.UpstreamImportSummary
import com.abzmdbzb.chat.core.model.newId
import com.abzmdbzb.chat.core.remote.DirectApiBackend
import com.abzmdbzb.chat.core.remote.RemoteHealth
import com.abzmdbzb.chat.core.remote.RemoteGatewayClient
import com.abzmdbzb.chat.core.remote.RemoteModelInfo
import com.abzmdbzb.chat.core.net.createHttpTransport
import com.abzmdbzb.chat.core.plugin.BuiltinPluginSkill
import com.abzmdbzb.chat.core.plugin.ExternalPluginHostBridge
import com.abzmdbzb.chat.core.plugin.ExternalPluginInfo
import com.abzmdbzb.chat.core.plugin.ExternalPluginManager
import com.abzmdbzb.chat.core.plugin.PluginManager
import com.abzmdbzb.chat.core.plugin.PluginMarketEntry
import com.abzmdbzb.chat.core.plugin.PluginMarketIndex
import com.abzmdbzb.chat.core.plugin.PluginMarketplace
import com.abzmdbzb.chat.core.plugin.builtinCorePlugins
import com.abzmdbzb.chat.core.net.HttpRequest
import com.abzmdbzb.chat.core.update.AppUpdateInfo
import com.abzmdbzb.chat.core.update.AppUpdateManager
import com.abzmdbzb.chat.core.store.openDownloadedUpdate
import com.abzmdbzb.chat.core.store.openExternalUrl
import com.abzmdbzb.chat.core.store.platformDataDir
import com.abzmdbzb.chat.core.store.platformName
import com.abzmdbzb.chat.core.search.BingWebSearchClient
import com.abzmdbzb.chat.core.store.ConfigStore
import com.abzmdbzb.chat.core.store.ConversationStore
import com.abzmdbzb.chat.core.store.currentDateTimeText
import com.abzmdbzb.chat.core.store.defaultWorkspaceDir
import com.abzmdbzb.chat.core.store.isDesktopPlatform
import com.abzmdbzb.chat.core.store.nowMillis
import com.abzmdbzb.chat.core.tools.AgentWorkspace
import com.abzmdbzb.chat.core.tools.ToolDef
import com.abzmdbzb.chat.core.tools.previewFileChange
import com.abzmdbzb.chat.core.tools.restoreFileChange
import com.abzmdbzb.chat.model.ApprovalDecision
import com.abzmdbzb.chat.model.ChatMedia
import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.Conversation
import com.abzmdbzb.chat.model.ConversationStoreData
import com.abzmdbzb.chat.model.FileChange
import com.abzmdbzb.chat.model.PlanStep
import com.abzmdbzb.chat.model.Role
import com.abzmdbzb.chat.model.ToolCallItem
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.io.encoding.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** 等待用户确认的工具调用（写文件 / 执行命令）。 */
data class PendingToolApproval(
    val id: String,
    val toolName: String,
    val description: String,
    val args: String,
    val diffPreview: FileChange? = null,
    val deferred: CompletableDeferred<ApprovalDecision>,
)

/** 正在执行的工具（界面用于显示实时进度）。 */
data class ActiveToolRun(
    val callId: String,
    val toolName: String,
    val args: String,
    val startedAt: Long,
)

private data class RemoteGatewaySnapshot(
    val health: RemoteHealth,
    val models: List<RemoteModelInfo>,
    val media: RemoteMediaModelsResponse?,
)

/** 生成过程中用户发送的消息，会按顺序排队，当前轮结束后自动发出。 */
data class QueuedOutgoingMessage(
    val id: String = newId("queued"),
    val conversationId: String,
    val text: String,
    val attachments: List<PastedAttachment> = emptyList(),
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

enum class GatewayConnectionState { CHECKING, ONLINE, OFFLINE }

/** 跨对话记忆注入的最低余弦相似度；低于该值视为不相关，避免把无关历史塞进上下文。 */
private const val MEMORY_RECALL_MIN_SCORE = 0.42f
    private const val QUERY_INSTRUCTION_PREFIX =
        "Instruct: Given a web search query, retrieve relevant passages that answer the query\nQuery: "

/** 输入框底部模型选择器中可选的一项：内置网关模型或第三方直连模型。 */
data class ModelOption(
    val key: String,
    val name: String,
    val provider: String,
    val group: String,
    val isDirect: Boolean,
    val contextLength: Int? = null,
    val maxOutputTokens: Int? = null,
    val reasoning: RemoteModelReasoning? = null,
)

/**
 * 全局状态控制器：配置、会话、生成任务。所有状态写操作都在 Compose 主线程协程里执行。
 * 底层能力来自 Cordis 微内核插件；对话统一通过远程网关 API 完成（不再内置网关引擎）。
 */
class AppController(private val scope: CoroutineScope) {
    val pluginManager = PluginManager(builtinCorePlugins(includeGateway = false) + builtinUiPlugins())

    private val fallbackConfigStore by lazy { ConfigStore() }
    private val fallbackConversationStore by lazy { ConversationStore() }
    private val fallbackCatalog = ModelCatalog()
    private val remoteGateway = RemoteGatewayClient(createHttpTransport())
    private val directApiBackend = DirectApiBackend(createHttpTransport())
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
    private var updateJob: Job? = null

    private val configStore get() = pluginManager.storage?.configStore ?: fallbackConfigStore
    private val conversationStore get() = pluginManager.storage?.conversationStore ?: fallbackConversationStore
    val catalog: ModelCatalog get() = pluginManager.storage?.catalog ?: fallbackCatalog

    var gatewayState by mutableStateOf(GatewayConnectionState.CHECKING)
        private set
    var gatewayHealth by mutableStateOf<RemoteHealth?>(null)
        private set
    var gatewayError by mutableStateOf<String?>(null)
        private set
    var remoteModels by mutableStateOf<List<RemoteModelInfo>>(emptyList())
        private set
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
    var store by mutableStateOf(initStore())
        private set
    var selectedModel by mutableStateOf(config.defaultModel)
        private set
    var settingsOpen by mutableStateOf(false)
    var settingsTab by mutableStateOf("connection")
    var generatingConversationId by mutableStateOf<String?>(null)
        private set
    var generatingMessageId by mutableStateOf<String?>(null)
        private set
    var notice by mutableStateOf<String?>(null)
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
    private var activeAgentSession: ChatAgentSession? = null
    private var chatJob: Job? = null
    private var activeVideoTaskId: String? = null

    fun queuedMessagesFor(conversationId: String): List<QueuedOutgoingMessage> =
        queuedMessages.filter { it.conversationId == conversationId }

    fun removeQueuedMessage(id: String) {
        queuedMessages = queuedMessages.filterNot { it.id == id }
    }

    fun clearQueuedMessages(conversationId: String) {
        queuedMessages = queuedMessages.filterNot { it.conversationId == conversationId }
    }

    // 本地语义记忆与搜索（使用网关嵌入模型，本地保存向量索引）
    private val semanticIndexStore by lazy { SemanticIndexStore() }
    private var memoryEntries: List<MemoryEntry> = emptyList()
    private var memoryLoaded = false
    private var memoryIndexJob: Job? = null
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
    private val mcpRuntime: McpRuntime = createMcpRuntime()
    private var mcpRegisteredTools: List<String> = emptyList()
    private var mcpRefreshJob: Job? = null
    private var mcpGeneration = 0
    var mcpStatuses by mutableStateOf<Map<String, McpServerStatus>>(emptyMap())
        private set
    var mcpSyncing by mutableStateOf(false)
        private set

    private fun loadConfig(): GatewayConfig {
        val loaded = configStore.load()
        val settings = ensureAgents(ensureWorkspaces(loaded.settings.migrateLegacyGatewayUrl(), defaultWorkspaceDir()))
        if (settings == loaded.settings) return loaded
        val updated = loaded.copy(settings = settings)
        configStore.save(updated)
        return updated
    }

    private fun initStore(): ConversationStoreData {
        val loaded = conversationStore.load()
        if (loaded.conversations.isNotEmpty()) return loaded
        val c = Conversation(model = config.defaultModel, workspaceId = activeWorkspaceId())
        val data = ConversationStoreData(conversations = listOf(c), activeId = c.id)
        conversationStore.save(data)
        return data
    }

    // ------------------------------------------------------------------
    // 配置 / 模型
    // ------------------------------------------------------------------

    fun updateConfig(newConfig: GatewayConfig) {
        val oldSettings = config.settings
        val mcpChanged = config.mcpServers != newConfig.mcpServers
        config = newConfig
        configStore.save(newConfig)
        syncWorkspace(newConfig)
        if (selectedModel.isBlank() && newConfig.defaultModel.isNotBlank()) {
            selectedModel = newConfig.defaultModel
        }
        ticker++
        if (mcpChanged) refreshMcpServers()
        if (externalPluginsStarted && oldSettings != newConfig.settings && !externalPlugins.isMutatingHost()) {
            externalPlugins.dispatch("settings:changed", externalPluginBridge.currentConfigJson())
        }
    }

    private fun syncWorkspace(cfg: GatewayConfig) {
        AgentWorkspace.root = cfg.settings.workspaceDir.trim().ifBlank { defaultWorkspaceDir() }
        AgentWorkspace.extraSkillsDir = cfg.settings.skillsDir.trim()
    }

    fun effectiveWorkspaceDir(): String = AgentWorkspace.root.ifBlank { defaultWorkspaceDir() }

    fun resolveApproval(decision: ApprovalDecision) {
        val pending = pendingApproval ?: return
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
    fun rollbackMessageChanges(convId: String, msgId: String) {
        val conv = store.conversations.firstOrNull { it.id == convId } ?: return
        val msg = conv.messages.firstOrNull { it.id == msgId } ?: return
        if (msg.fileChanges.none { !it.undone }) return
        val workspace = workspaceFor(conv).path.ifBlank { effectiveWorkspaceDir() }
        val failures = mutableListOf<String>()
        val undonePaths = mutableListOf<String>()
        val updatedChanges = msg.fileChanges.map { change ->
            if (change.undone) change
            else restoreFileChange(change, workspace).fold(
                onSuccess = { undonePaths.add(change.path); change.copy(undone = true) },
                onFailure = { e -> failures.add(e.message ?: "撤销 ${change.path} 失败"); change },
            )
        }
        updateMessage(convId, msgId, persist = true) { it.copy(fileChanges = updatedChanges) }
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
        if (config.settings.activeAgentId != agent.id) {
            updateSettings(config.settings.copy(activeAgentId = agent.id))
        }
        val conv = activeConversation()
        if (conv.agentId != agent.id) {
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

    private fun syncActiveWorkspaceWithConversation(conv: Conversation) {
        val ws = workspaceFor(conv)
        if (config.settings.activeWorkspaceId != ws.id || config.settings.workspaceDir != ws.path) {
            updateSettings(config.settings.copy(activeWorkspaceId = ws.id, workspaceDir = ws.path))
        }
    }

    /** 选择工作区：切换 Agent 工作目录，并切到该工作区最近的会话（没有则新建一个）。 */
    fun selectWorkspace(id: String) {
        val ws = workspaces().firstOrNull { it.id == id } ?: return
        if (generatingMessageId != null) stopGeneration()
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
    fun createWorkspace(path: String): WorkspaceConfig? {
        val raw = path.trim()
        if (raw.isEmpty()) return null
        fun normalize(p: String): String = p.trim().trimEnd('/', '\\').lowercase()
        val existing = workspaces().firstOrNull { normalize(it.path) == normalize(raw) }
        if (existing != null) {
            selectWorkspace(existing.id)
            return existing
        }
        val baseName = workspaceNameFromPath(raw)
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

    fun chooseModel(model: String) {
        selectedModel = model
        if (config.defaultModel != model) {
            config = config.copy(defaultModel = model)
            configStore.save(config)
        }
        ticker++
    }

    /** 全部可选模型：内置 Abzmdbzb 网关（远程下发）+ 客户端直连的第三方 API 模型。 */
    fun availableModelOptions(): List<ModelOption> {
        val list = ArrayList<ModelOption>()
        remoteModels.forEach { m ->
            list += ModelOption(
                key = m.id,
                name = m.id,
                provider = m.provider.ifBlank { "远程网关" },
                group = "Abzmdbzb 网关（内置）",
                isDirect = false,
                contextLength = m.contextLength,
                maxOutputTokens = m.maxOutputTokens,
                reasoning = m.reasoning,
            )
        }
        config.directProviders.filter { it.enabled }.forEach { p ->
            val providerName = p.name.trim().ifBlank { "第三方服务" }
            p.models.asSequence().map { it.trim() }.filter { it.isNotEmpty() }.distinct().forEach { modelId ->
                list += ModelOption(
                    key = directModelKey(p.id, modelId),
                    name = modelId,
                    provider = providerName,
                    group = providerName,
                    isDirect = true,
                )
            }
        }
        return list
    }

    /** 模型在界面上的显示名：直连模型显示「服务名 / 模型 ID」，网关模型原样显示。 */
    fun modelLabel(key: String): String {
        if (key.isBlank()) return "未选择模型"
        val pair = parseDirectModelKey(key) ?: return key
        val provider = config.directProviders.firstOrNull { it.id == pair.first }
        val name = provider?.name?.trim().orEmpty().ifBlank { "第三方服务" }
        return "$name / ${pair.second}"
    }

    /** 当前选中模型的逐模型元数据；直连模型 / 未知模型返回 null。 */
    fun modelInfo(key: String = selectedModel): RemoteModelInfo? =
        remoteModels.firstOrNull { it.id == key }

    /** 当前模型已生效的生成参数（未单独配置时返回全局兜底值）。 */
    fun currentGeneration(): ModelGenerationSettings =
        config.settings.generationFor(selectedModel.trim())

    /** 只更新当前模型的生成参数，不影响其他模型。 */
    fun updateCurrentModelGeneration(transform: (ModelGenerationSettings) -> ModelGenerationSettings) {
        val key = selectedModel.trim()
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
            res.onSuccess { applyMediaCatalog(it) }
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

    fun chooseMediaModel(modelId: String) {
        val model = mediaModels.firstOrNull { it.id == modelId } ?: return
        val settings = config.settings
        val next = if (model.kind == "image") {
            settings.copy(
                imageModel = model.id,
                imageAspectRatio = settings.imageAspectRatio.takeIf { it in model.aspectRatios }
                    ?: model.defaultAspectRatio.ifBlank { model.aspectRatios.firstOrNull().orEmpty() },
                imageSize = settings.imageSize.takeIf { it in model.sizes }
                    ?: model.defaultSize.ifBlank { model.sizes.firstOrNull().orEmpty() },
            )
        } else {
            settings.copy(
                videoModel = model.id,
                videoAspectRatio = settings.videoAspectRatio.takeIf { it in model.aspectRatios }
                    ?: model.defaultAspectRatio.ifBlank { model.aspectRatios.firstOrNull().orEmpty() },
                videoSize = settings.videoSize.takeIf { it in model.sizes }
                    ?: model.defaultSize.ifBlank { model.sizes.firstOrNull().orEmpty() },
                videoSeconds = clampSeconds(settings.videoSeconds, model),
            )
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
        val isNew = idx < 0
        if (isNew) list.add(normalized) else list[idx] = normalized
        updateConfig(config.copy(directProviders = list))
        val selectedPair = parseDirectModelKey(selectedModel)
        if (selectedPair != null && selectedPair.first == normalized.id) {
            val stillValid = normalized.enabled && selectedPair.second in normalized.models
            if (!stillValid) chooseFallbackModel()
        }
        // 新添加第三方 API 且有模型时，自动切换到它的第一个模型，避免保存后仍走旧模型
        if (isNew && normalized.enabled && normalized.models.isNotEmpty()) {
            chooseModel(directModelKey(normalized.id, normalized.models.first()))
        } else if (selectedModel.isBlank() && normalized.enabled && normalized.models.isNotEmpty()) {
            chooseModel(directModelKey(normalized.id, normalized.models.first()))
        }
        tick()
    }

    fun deleteDirectProvider(id: String) {
        val wasSelected = parseDirectModelKey(selectedModel)?.first == id
        updateConfig(config.copy(directProviders = config.directProviders.filterNot { it.id == id }))
        if (wasSelected) chooseFallbackModel()
        tick()
    }

    private fun chooseFallbackModel() {
        val options = availableModelOptions()
        val preferred = config.defaultModel.takeIf { it != selectedModel && options.any { o -> o.key == it } }
        val next = preferred ?: options.firstOrNull()?.key ?: ""
        selectedModel = next
        if (config.defaultModel != next) {
            config = config.copy(defaultModel = next)
            configStore.save(config)
        }
        tick()
    }

    /** 远程网关健康检查 + 拉取模型列表；网络请求在后台线程执行，不阻塞界面。 */
    fun refreshGateway() {
        gatewayRefreshJob?.cancel()
        val settings = config.settings
        val url = settings.gatewayUrl
        val token = settings.gatewayToken
        gatewayRefreshing = true
        gatewayState = GatewayConnectionState.CHECKING
        gatewayError = null
        gatewayRefreshJob = scope.launch {
            try {
                val result = withContext(Dispatchers.Default) {
                    val h = remoteGateway.health(url, token)
                    if (h.isFailure) return@withContext Result.failure<RemoteGatewaySnapshot>(h.exceptionOrNull() ?: IllegalStateException("连接失败"))
                    val m = remoteGateway.listModels(url, token)
                    if (m.isFailure) return@withContext Result.failure<RemoteGatewaySnapshot>(m.exceptionOrNull() ?: IllegalStateException("获取模型失败"))
                    val media = remoteGateway.mediaModels(url, token).getOrNull()
                    Result.success(RemoteGatewaySnapshot(h.getOrThrow(), m.getOrThrow().models, media))
                }
                result.onSuccess { snapshot ->
                    val health = snapshot.health
                    val models = snapshot.models
                    gatewayHealth = health
                    remoteModels = models
                    if (snapshot.media != null) {
                        applyMediaCatalog(snapshot.media)
                    } else {
                        mediaModels = emptyList()
                        defaultImageModel = ""
                        defaultVideoModel = ""
                    }
                    gatewayState = GatewayConnectionState.ONLINE
                    gatewayError = null
                    val ids = models.map { it.id }
                    val selectedDirectValid = parseDirectModelKey(selectedModel)?.let { (pid, mid) ->
                        config.directProviders.any { it.enabled && it.id == pid && mid in it.models }
                    } == true
                    if (ids.isNotEmpty() && !selectedDirectValid && (selectedModel.isBlank() || selectedModel !in ids)) {
                        val next = config.defaultModel.takeIf { it in ids } ?: ids.first()
                        selectedModel = next
                    }
                    maybeIndexRecentConversations()
                }.onFailure { t ->
                    gatewayState = GatewayConnectionState.OFFLINE
                    gatewayError = t.message ?: "连接失败"
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                gatewayState = GatewayConnectionState.OFFLINE
                gatewayError = t.message ?: "连接失败"
            } finally {
                gatewayRefreshing = false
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
        updateSettings(config.settings.copy(gatewayUrl = cleanUrl, gatewayToken = token.trim()))
        refreshGateway()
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

    fun saveProvider(provider: ProviderConfig) {
        val list = config.providers.toMutableList()
        val idx = list.indexOfFirst { it.id == provider.id }
        if (idx >= 0) list[idx] = provider else list.add(provider)
        updateConfig(config.copy(providers = list))
    }

    fun deleteProvider(id: String) {
        updateConfig(config.copy(providers = config.providers.filterNot { it.id == id }))
        catalog.clearProvider(id)
    }

    /** 生成上游配置备份 JSON（仅渠道、密钥池、模型列表与默认模型）。 */
    fun exportUpstreamBackup(): String = UpstreamBackupCodec.encode(config, nowMillis())

    /** 解析并导入上游配置备份，支持合并或覆盖；失败时配置保持不变。 */
    fun importUpstreamBackup(text: String, mode: UpstreamImportMode): Result<UpstreamImportSummary> {
        val backup = UpstreamBackupCodec.decode(text).getOrElse { return Result.failure(it) }
        return try {
            val result = UpstreamBackupCodec.apply(config, backup, mode)
            updateConfig(result.config)
            // 备份中涉及的渠道模型缓存已过时，清掉缓存并以配置里的模型列表为准
            result.summary.providerIds.forEach { catalog.clearProvider(it) }
            val validModels = result.config.providers.filter { it.enabled }.flatMap { it.models }.distinct()
            if (selectedModel !in validModels) {
                selectedModel = result.config.defaultModel.takeIf { it in validModels }
                    ?: validModels.firstOrNull()
                    ?: ""
            }
            tick()
            val s = result.summary
            notice = when (mode) {
                UpstreamImportMode.MERGE -> "已合并导入 ${s.total} 个上游（新增 ${s.added}，更新 ${s.updated}），共 ${s.keyCount} 个密钥"
                UpstreamImportMode.REPLACE -> "已覆盖导入 ${s.total} 个上游，共 ${s.keyCount} 个密钥"
            }
            Result.success(s)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun tick() {
        ticker++
    }

    // ------------------------------------------------------------------
    // 会话管理
    // ------------------------------------------------------------------

    fun activeConversation(): Conversation =
        store.conversations.firstOrNull { it.id == store.activeId }
            ?: store.conversations.firstOrNull()
            ?: Conversation(model = selectedModel, workspaceId = activeWorkspaceId())

    fun newConversation(workspaceId: String = activeWorkspaceId()) {
        if (generatingMessageId != null) stopGeneration()
        notice = null
        val targetWorkspaceId = workspaces().firstOrNull { it.id == workspaceId }?.id ?: activeWorkspaceId()
        val agent = activeAgent()
        val c = Conversation(
            model = agent.model.ifBlank { selectedModel },
            workspaceId = targetWorkspaceId,
            agentId = agent.id,
        )
        store = store.copy(conversations = listOf(c) + store.conversations, activeId = c.id)
        conversationStore.save(store)
    }

    /** 归档 / 取消归档会话；归档当前会话后自动切到同工作区的下一个未归档会话。 */
    fun archiveConversation(id: String, archived: Boolean = true) {
        val conv = store.conversations.firstOrNull { it.id == id } ?: return
        if (conv.archived == archived) return
        if (archived && generatingConversationId == id && generatingMessageId != null) stopGeneration()
        val updated = conv.copy(archived = archived, updatedAt = nowMillis())
        var nextActive = store.activeId
        var list = store.conversations.map { if (it.id == id) updated else it }
        if (archived && store.activeId == id) {
            val wsId = workspaceFor(conv).id
            val next = list.firstOrNull { !it.archived && workspaceFor(it).id == wsId }
                ?: list.firstOrNull { !it.archived }
                ?: Conversation(model = selectedModel, workspaceId = wsId, agentId = activeAgent().id)
            if (list.none { it.id == next.id }) list = listOf(next) + list
            nextActive = next.id
        } else if (!archived && store.activeId == id) {
            nextActive = id
        }
        store = store.copy(conversations = list, activeId = nextActive)
        conversationStore.save(store)
        if (archived && store.activeId != id) syncActiveWorkspaceWithConversation(activeConversation())
    }

    fun selectConversation(id: String) {
        val conv = store.conversations.firstOrNull { it.id == id } ?: return
        if (id == store.activeId) return
        if (generatingMessageId != null) stopGeneration()
        notice = null
        syncActiveWorkspaceWithConversation(conv)
        store = store.copy(activeId = id)
        conversationStore.save(store)
    }

    fun deleteConversation(id: String) {
        val activeDeleted = store.activeId == id
        if (activeDeleted && generatingMessageId != null) stopGeneration()
        val deleted = store.conversations.firstOrNull { it.id == id }
        val fallbackWorkspaceId = deleted?.let { workspaceFor(it).id } ?: activeWorkspaceId()
        val remaining = store.conversations.filterNot { it.id == id }.let {
            if (it.isEmpty()) {
                listOf(Conversation(model = selectedModel, workspaceId = fallbackWorkspaceId, agentId = activeAgent().id))
            } else {
                it
            }
        }
        val nextActive = if (activeDeleted) {
            remaining.firstOrNull { !it.archived && workspaceFor(it).id == fallbackWorkspaceId }?.id
                ?: remaining.firstOrNull { !it.archived }?.id
                ?: remaining.first().id
        } else store.activeId
        store = store.copy(conversations = remaining,
            activeId = nextActive,
        )
        conversationStore.save(store)
        ensureMemoryLoaded()
        updateConversationMemory(id, emptyList())
        if (activeDeleted) syncActiveWorkspaceWithConversation(activeConversation())
    }

    fun renameConversation(id: String, title: String) {
        val newTitle = title.trim().ifBlank { "新对话" }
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

    private suspend fun embedTexts(inputs: List<String>): Result<List<FloatArray>> {
        if (inputs.isEmpty()) return Result.success(emptyList())
        if (gatewayState == GatewayConnectionState.OFFLINE) {
            return Result.failure(IllegalStateException("网关未连接"))
        }
        val settings = config.settings
        val res = withContext(Dispatchers.Default) {
            remoteGateway.embed(
                baseUrl = settings.gatewayUrl,
                token = settings.gatewayToken,
                inputs = inputs,
                dimensions = SemanticIndex.DEFAULT_DIMENSIONS,
            )
        }
        return res.mapCatching { result -> result.vectors.map { it.toFloatArray() } }
    }

    /** 查询向量短期缓存：跨对话记忆与长附件检索共用同一次嵌入请求。 */
    private suspend fun embedQuery(text: String): FloatArray? {
        val key = text.trim()
        if (key.isEmpty()) return null
        queryEmbeddingCache[key]?.let { return it }
        val vec = embedTexts(listOf(QUERY_INSTRUCTION_PREFIX + key)).getOrNull()?.firstOrNull() ?: return null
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
        if (longTexts.isEmpty() || gatewayState != GatewayConnectionState.ONLINE) return ""
        val q = query.trim().ifBlank { longTexts.first().textContent.take(40) }
        val queryVec = embedQuery(q) ?: return ""
        val sections = ArrayList<String>()
        for (item in longTexts) {
            val chunks = SemanticIndex.chunkText(item.textContent, maxChars = 1800, overlap = 120, maxChunks = 30)
            if (chunks.size <= 1) continue
            val fingerprints = chunks.map { SemanticIndex.fingerprint(it) }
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
        if (convIds.isEmpty()) return
        ensureMemoryLoaded()
        pendingMemoryIndexConvIds.addAll(convIds)
        if (memoryIndexJob?.isActive == true) return
        memoryIndexJob = scope.launch { drainMemoryIndexQueue() }
    }

    private fun scheduleMemoryIndex(convId: String) = scheduleMemoryIndex(listOf(convId))

    private fun maybeIndexRecentConversations() {
        if (initialMemoryScanStarted || gatewayState != GatewayConnectionState.ONLINE) return
        initialMemoryScanStarted = true
        val recent = store.conversations.sortedByDescending { it.updatedAt }.take(20)
        scheduleMemoryIndex(recent.map { it.id })
    }

    /** 重建本地语义索引：按最近更新时间重新索引最多 40 个对话；内容未变的消息会复用已有向量。 */
    fun rebuildSemanticIndex() {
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
                    val fp = SemanticIndex.fingerprint(embedInput)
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
        if (gatewayState != GatewayConnectionState.ONLINE) return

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
        if (q.length < 2 || gatewayState == GatewayConnectionState.OFFLINE) return ""
        ensureMemoryLoaded()
        val candidates = memoryEntries.filter { it.conversationId != currentConvId && it.vector.isNotBlank() }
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
                            entries = memoryEntries,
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
        if (persist) conversationStore.save(store)
    }

    /** 使用免费 Bing RSS 检索，返回可注入系统提示词的上下文；失败时提示但不阻断对话。 */
    private suspend fun buildWebSearchContext(query: String): String {
        val q = MobileChatPolicy.extractSearchQuery(query)
        if (q.isEmpty()) return ""
        return try {
            val results = webSearchClient.search(q, maxResults = 5)
            MobileChatPolicy.formatSearchContext(q, results)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            notice = "联网搜索暂时不可用，已直接回答：${t.message?.take(90) ?: "网络异常"}"
            MobileChatPolicy.formatSearchContext(q, emptyList())
        }
    }

    private fun appendSystemPrompt(cfg: GatewayConfig, extra: String): GatewayConfig {
        if (extra.isBlank()) return cfg
        val merged = listOf(cfg.settings.systemPrompt.trim(), extra.trim())
            .filter { it.isNotEmpty() }.joinToString("\n\n")
        return cfg.copy(settings = cfg.settings.copy(systemPrompt = merged))
    }

    fun sendMessage(
        raw: String,
        pastedAttachments: List<PastedAttachment> = emptyList(),
        targetConversationId: String? = null,
        activate: Boolean = true,
    ) {
        val text = raw.trim()
        val attachments = pastedAttachments.map { it.toChatAttachment() }
        if (text.isEmpty() && attachments.isEmpty()) return
        val desktopUi = isDesktopPlatform
        val baseCfg = config
        val conv = if (targetConversationId != null) {
            store.conversations.firstOrNull { it.id == targetConversationId } ?: return
        } else activeConversation()
        // 生成中不丢弃输入：进入该对话的排队列表，当前轮结束后自动顺序发送
        if (generatingConversationId != null) {
            if (queuedMessages.size >= 20) {
                notice = "排队消息已达上限（20 条），请等待当前回复完成"
                return
            }
            queuedMessages = queuedMessages + QueuedOutgoingMessage(
                conversationId = conv.id,
                text = text,
                attachments = pastedAttachments,
            )
            return
        }
        val agent = agentForConversation(conv)
        // 桌面端：智能体提示词优先，其后追加用户自定义系统提示词；
        // 移动端为豆包式纯对话：明确声明无 Agent/工具能力，避免旧会话历史诱导模型自称具备本地工具。
        var mergedPrompt = if (desktopUi) {
            listOf(agent.systemPrompt.trim(), baseCfg.settings.systemPrompt.trim())
                .filter { it.isNotEmpty() }.joinToString("\n\n")
        } else {
            listOf(
                MobileChatPolicy.buildPrompt(currentDateTimeText()),
                baseCfg.settings.systemPrompt.trim(),
            ).filter { it.isNotEmpty() }.joinToString("\n\n")
        }
        var modelKey = if (desktopUi) agent.model.trim().ifBlank { selectedModel.trim() } else selectedModel.trim()
        // 外部插件可完整改写发送前的系统提示词与模型选择
        runCatching {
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
            notice = if (availableModelOptions().isEmpty()) {
                "暂无可用模型：请先在「设置 → 模型」连接网关，或添加第三方 API"
            } else {
                "请先选择模型"
            }
            return
        }
        val directPair = parseDirectModelKey(modelKey)
        val backend: ChatBackend
        val displayModel: String
        var resolvedGatewayModel: String? = null
        if (directPair != null) {
            val provider = baseCfg.directProviders.firstOrNull { it.id == directPair.first && it.enabled }
            if (provider == null) {
                notice = "所选第三方模型服务已删除或停用，请重新选择模型"
                return
            }
            val providerName = provider.name.trim().ifBlank { "第三方服务" }
            if (provider.models.isNotEmpty() && directPair.second !in provider.models) {
                notice = "模型 ${directPair.second} 已不在「$providerName」的模型列表中，请重新选择"
                return
            }
            if (provider.baseUrl.isBlank() || (provider.protocol != ProtocolType.OLLAMA && provider.apiKey.isBlank())) {
                notice = "「$providerName」配置不完整：请到「设置 → 模型」填写 Base URL 与 API Key"
                return
            }
            backend = directApiBackend
            displayModel = "$providerName / ${directPair.second}"
        } else {
            if (gatewayState == GatewayConnectionState.OFFLINE) {
                notice = "未连接网关：${gatewayError ?: "请到「设置 → 连接网关」配置服务端地址，或在「设置 → 模型」添加第三方 API"}"
                return
            }
            val available = availableModelOptions().map { it.key }
            val aliasMap = remoteModels.associate { it.id to it.aliases }
            val validation = ModelValidator.validate(modelKey, available, aliasMap)
            if (!validation.valid) {
                notice = validation.message
                return
            }
            val resolved = validation.exactId ?: modelKey
            resolvedGatewayModel = resolved
            backend = remoteGateway
            displayModel = resolved
        }
        val model = resolvedGatewayModel ?: modelKey
        val modelMeta = modelInfo(model)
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

        val attachmentContext = buildAttachmentContext(pastedAttachments)
        val userMsg = ChatMessage(
            role = Role.USER,
            content = text,
            attachments = attachments,
            attachmentContext = attachmentContext,
        )
        val isFirstUser = conv.messages.none { it.role == Role.USER }
        val titleSource = text.ifBlank { attachments.firstOrNull()?.name ?: "新对话" }
        val title = if (isFirstUser) titleSource.replace("\n", " ").take(24) else conv.title
        val toolRegistry = pluginManager.toolRegistry
        val accessMode = cfg.settings.agentAccessMode
        // 移动端定位为豆包式纯对话客户端：不提供 Agent 工具循环、MCP/Skill、工作区与本地命令能力
        val allAgentTools = if (desktopUi && cfg.settings.agentEnabled) toolRegistry?.list().orEmpty() else emptyList()
        // 只读权限模式：只向模型提供只读工具
        val agentTools = if (accessMode == AgentAccessMode.READ_ONLY) allAgentTools.filter { it.readOnly } else allAgentTools
        val useAgent = desktopUi && agentTools.isNotEmpty()

        // 供模型使用的历史：去掉空白占位助手消息，并补全上次中断遗留的未完成工具调用，保证历史完整
        val history = ContextWindow.trimToTokenBudget(
            sanitizeHistoryForModel(
                (conv.messages + userMsg).filterNot {
                    it.role == Role.ASSISTANT && it.content.isBlank() && it.reasoning.isBlank() && it.toolCalls.isEmpty()
                }
            ),
            initialInputTokens,
        )

        if (useAgent) {
            val updated = conv.copy(messages = conv.messages + userMsg, updatedAt = nowMillis(), model = model, title = title, agentId = agent.id)
            store = store.copy(
                conversations = store.conversations.map { if (it.id == conv.id) updated else it },
                activeId = if (activate) conv.id else store.activeId,
            )
            conversationStore.save(store)
            generatingConversationId = updated.id
            chatJob = scope.launch {
                val session = ChatAgentSession(updated.id)
                activeAgentSession = session
                guidanceAvailable = true
                try {
                    val searchContext = if (cfg.settings.webSearchEnabled) buildWebSearchContext(text) else ""
                    val memoryContext = buildMemoryContext(text, updated.id)
                    val attachmentExtra = buildSemanticAttachmentContext(text, pastedAttachments)
                    // 搜索/记忆/附件只作为「参考资料」传给 Agent，不混入系统提示词，避免被当成指令或挤压核心规则
                    val referenceContext = listOf(memoryContext, attachmentExtra, searchContext)
                        .filter { it.isNotBlank() }
                        .joinToString("\n\n")
                    // Agent 专用解码与思考策略：默认低温、自动思考档位取中等；用户显式配置不覆盖
                    val agentSettings = AgentModelPolicy.applyForAgent(cfg.settings, model, modelMeta)
                    val runCfg = cfg.copy(settings = agentSettings)
                    val runtime = AgentRuntime(backend, toolRegistry!!, contextTokens = effectiveContextTokens)
                    val skills = if (isDesktopPlatform) {
                        SkillCatalog.discover(effectiveWorkspaceDir(), cfg.settings.skillsDir)
                    } else emptyList()
                    val run = runtime.run(
                        runCfg, model, history, agentTools, session, skills, accessMode, displayModel,
                        maxOutputTokens = modelMetaMaxOutput,
                        referenceContext = referenceContext,
                    )
                    if (!run.success && run.error != null) notice = run.error
                } catch (ce: CancellationException) {
                    finalizeStopped(updated.id)
                } catch (t: Throwable) {
                    notice = t.message ?: "Agent 运行出错"
                    finalizeStopped(updated.id)
                } finally {
                    pendingApproval = null
                    activeTools = emptyList()
                    if (activeAgentSession === session) {
                        activeAgentSession = null
                        guidanceAvailable = false
                    }
                    generatingMessageId = null
                    generatingConversationId = null
                    conversationStore.save(store)
                    scheduleMemoryIndex(updated.id)
                    dispatchNextQueuedMessage()
                }
            }
            return
        }

        val assistantMsg = ChatMessage(role = Role.ASSISTANT, content = "", model = displayModel)
        // 移动端纯对话不延续旧的 Agent/工具调用上下文：丢掉 TOOL 与旧版 Agent 自称、伪工具标签回复
        val plainHistory = if (desktopUi) {
            conv.messages
        } else {
            MobileChatPolicy.cleanHistory(conv.messages)
        }
        val placeholderHistory = ContextWindow.trimToTokenBudget(
            (plainHistory + userMsg).filterNot {
                it.role == Role.ASSISTANT && it.content.isBlank() && it.reasoning.isBlank() && it.toolCalls.isEmpty()
            },
            initialInputTokens,
        )
        val updated = conv.copy(
            title = title,
            messages = conv.messages + userMsg + assistantMsg,
            updatedAt = nowMillis(),
            model = model,
            agentId = if (desktopUi) agent.id else conv.agentId,
        )
        store = store.copy(
            conversations = store.conversations.map { if (it.id == conv.id) updated else it },
            activeId = if (activate) conv.id else store.activeId,
        )
        conversationStore.save(store)
        generatingConversationId = updated.id
        generatingMessageId = assistantMsg.id

        chatJob = scope.launch {
            try {
                val searchContext = if (cfg.settings.webSearchEnabled) buildWebSearchContext(text) else ""
                val memoryContext = buildMemoryContext(text, updated.id)
                val attachmentExtra = buildSemanticAttachmentContext(text, pastedAttachments)
                val runCfg = appendSystemPrompt(
                    cfg,
                    listOf(memoryContext, attachmentExtra, searchContext).filter { it.isNotBlank() }.joinToString("\n\n"),
                )
                val result = backend.chat(
                    config = runCfg,
                    model = model,
                    messages = placeholderHistory,
                    systemPrompt = runCfg.settings.systemPrompt,
                    maxOutputTokens = modelMetaMaxOutput,
                    onDelta = { delta ->
                        updateMessage(updated.id, assistantMsg.id, persist = false) { m ->
                            m.copy(
                                content = m.content + delta.content,
                                reasoning = m.reasoning + delta.reasoning,
                                usage = delta.usage ?: m.usage,
                            )
                        }
                    },
                )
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
                        model = result.model.ifBlank { m.model },
                        error = if (result.success) null else result.error,
                    )
                }
            } catch (ce: CancellationException) {
                updateMessage(updated.id, assistantMsg.id, persist = true) { m ->
                    m.copy(error = if (m.content.isBlank()) "已停止生成" else null)
                }
            } catch (t: Throwable) {
                updateMessage(updated.id, assistantMsg.id, persist = true) { m ->
                    m.copy(error = t.message ?: "未知错误")
                }
            } finally {
                if (generatingMessageId == assistantMsg.id) {
                    generatingMessageId = null
                    generatingConversationId = null
                }
                scheduleMemoryIndex(updated.id)
                dispatchNextQueuedMessage()
            }
        }
    }

    /** 用户在当前回复生成过程中发送补充/纠正指令：桌面端 Agent 会在下一步模型调用前立即生效。 */
    // ------------------------------------------------------------------
    // 图片 / 视频生成
    // ------------------------------------------------------------------

    fun generateMedia(
        raw: String,
        mode: String,
        aspectRatio: String = "",
        size: String = "",
        seconds: Int = 0,
        targetConversationId: String? = null,
        activate: Boolean = true,
    ) {
        val text = raw.trim()
        if (text.isEmpty()) return
        val kind = if (mode == "video") "video" else if (mode == "image") "image" else return
        val conv = if (targetConversationId != null) {
            store.conversations.firstOrNull { it.id == targetConversationId } ?: return
        } else activeConversation()
        if (generatingConversationId != null) {
            if (queuedMessages.size >= 20) {
                notice = "排队消息已达上限（20 条），请等待当前回复完成"
                return
            }
            queuedMessages = queuedMessages + QueuedOutgoingMessage(
                conversationId = conv.id,
                text = text,
                mediaMode = kind,
                mediaAspectRatio = aspectRatio,
                mediaSize = size,
                mediaSeconds = seconds,
            )
            notice = "已加入排队，将在当前生成完成后开始"
            return
        }
        if (gatewayState == GatewayConnectionState.OFFLINE) {
            notice = "未连接网关：${gatewayError ?: "请到「设置 → 连接网关」检查服务端"}，暂时无法生成${if (kind == "image") "图片" else "视频"}"
            return
        }
        val model = effectiveMediaModel(kind)
        if (model == null) {
            notice = if (kind == "image") {
                "网关暂未提供图片生成模型，请确认服务端已升级并配置 Agnes AI 渠道"
            } else {
                "网关暂未提供视频生成模型，请确认服务端已升级并配置 Agnes AI 渠道"
            }
            refreshMediaModels()
            return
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
            model = model.id,
        )
        store = store.copy(
            conversations = store.conversations.map { if (it.id == conv.id) updated else it },
            activeId = if (activate) conv.id else store.activeId,
        )
        conversationStore.save(store)
        val convId = updated.id
        val msgId = assistantMsg.id
        generatingConversationId = convId
        generatingMessageId = msgId
        activeVideoTaskId = null
        notice = null
        chatJob = scope.launch {
            try {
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
                    updateMessage(convId, msgId, persist = false) {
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
                if (generatingConversationId == convId) generatingConversationId = null
                conversationStore.save(store)
                scheduleMemoryIndex(convId)
                dispatchNextQueuedMessage()
            }
        }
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
            val decoded = runCatching { Base64.Default.decode(media.base64) }.getOrNull()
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

    fun sendGuidance(raw: String, pastedAttachments: List<PastedAttachment> = emptyList()) {
        val text = raw.trim()
        if (text.isEmpty() && pastedAttachments.isEmpty()) return
        val conv = activeConversation()
        val session = activeAgentSession
        if (session == null || session.convId != conv.id || generatingConversationId != conv.id) {
            // 非 Agent 运行中（或已结束）不支持中途引导，退回普通发送/排队
            sendMessage(raw, pastedAttachments)
            return
        }
        val msg = ChatMessage(
            role = Role.USER,
            content = text,
            attachments = pastedAttachments.map { it.toChatAttachment() },
            attachmentContext = buildAttachmentContext(pastedAttachments),
            guidance = true,
        )
        appendMessage(conv.id, msg, persist = true)
        session.enqueueGuidance(msg)
        notice = "引导已发送，将在当前任务的下一次模型调用前生效"
    }

    /** 当前轮结束后自动取出下一条排队消息继续发送（优先当前打开的对话）。 */
    private fun dispatchNextQueuedMessage() {
        if (generatingConversationId != null) return
        val activeId = store.activeId
        val next = queuedMessages.firstOrNull { it.conversationId == activeId } ?: queuedMessages.firstOrNull() ?: return
        queuedMessages = queuedMessages.filterNot { it.id == next.id }
        if (next.mediaMode.isNotBlank()) {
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
    }

    fun stopGeneration() {
        val pending = pendingApproval
        pendingApproval = null
        activeTools = emptyList()
        pending?.deferred?.complete(ApprovalDecision.REJECT)
        activeAgentSession?.clearGuidance()
        activeAgentSession = null
        guidanceAvailable = false
        val convId = generatingConversationId
        if (convId != null && queuedMessages.any { it.conversationId == convId }) {
            queuedMessages = queuedMessages.filterNot { it.conversationId == convId }
            notice = "已停止生成并清空该对话的排队消息"
        }
        chatJob?.cancel()
    }

    /** 上下文消息窗口：只保留最近 limit 条消息，并从第一条用户消息开始，避免截断出孤立的助手/工具消息。 */
    private fun trimContextMessages(messages: List<ChatMessage>, limit: Int): List<ChatMessage> =
        com.abzmdbzb.chat.core.chat.ContextWindow.trim(messages, limit)

    /** 补全被中断的工具调用：助手声明了 tool_calls 但缺少对应 tool 结果时，补一条“未执行”结果，避免下一轮请求被协议拒绝。 */
    private fun sanitizeHistoryForModel(messages: List<ChatMessage>): List<ChatMessage> {
        val out = ArrayList<ChatMessage>(messages.size)
        var i = 0
        while (i < messages.size) {
            val m = messages[i]
            out.add(m)
            if (m.role == Role.ASSISTANT && m.toolCalls.isNotEmpty()) {
                val following = mutableListOf<ChatMessage>()
                var j = i + 1
                while (j < messages.size && messages[j].role == Role.TOOL) {
                    following.add(messages[j])
                    j++
                }
                out.addAll(following)
                val answered = following.map { it.toolCallId }.toSet()
                for (c in m.toolCalls) {
                    if (c.id !in answered) {
                        out.add(
                            ChatMessage(
                                role = Role.TOOL,
                                content = "上次运行在此工具执行前中断，该工具未执行。",
                                toolCallId = c.id,
                                toolName = c.name,
                                toolArgs = "{}",
                                toolOk = false,
                            )
                        )
                    }
                }
                i = j
            } else {
                i++
            }
        }
        return out
    }

    /** 停止/出错后收尾：给未执行的工具调用补一条结果消息，保证后续对话的历史完整。 */
    private fun finalizeStopped(convId: String) {
        val conv = store.conversations.firstOrNull { it.id == convId } ?: return
        val msgs = conv.messages.toMutableList()
        val lastAssistantIdx = msgs.indexOfLast { it.role == Role.ASSISTANT }
        if (lastAssistantIdx >= 0) {
            val assistant = msgs[lastAssistantIdx]
            if (assistant.toolCalls.isNotEmpty()) {
                val answered = msgs.drop(lastAssistantIdx + 1).filter { it.role == Role.TOOL }.map { it.toolCallId }.toSet()
                for (c in assistant.toolCalls) {
                    if (c.id !in answered) {
                        msgs.add(
                            ChatMessage(
                                role = Role.TOOL,
                                content = "用户已停止生成，未执行该工具。",
                                toolCallId = c.id,
                                toolName = c.name,
                                toolArgs = "{}",
                                toolOk = false,
                            )
                        )
                    }
                }
            } else if (assistant.content.isBlank() && assistant.reasoning.isBlank() && assistant.error == null) {
                msgs[lastAssistantIdx] = assistant.copy(error = "已停止生成")
            }
        }
        val newConv = conv.copy(messages = msgs, updatedAt = nowMillis())
        store = store.copy(conversations = store.conversations.map { if (it.id == convId) newConv else it })
        conversationStore.save(store)
    }

    private fun appendMessage(convId: String, msg: ChatMessage, persist: Boolean) {
        val conv = store.conversations.firstOrNull { it.id == convId } ?: return
        val newConv = conv.copy(messages = conv.messages + msg, updatedAt = nowMillis())
        store = store.copy(conversations = store.conversations.map { if (it.id == convId) newConv else it })
        if (persist) conversationStore.save(store)
    }

    /** Agent 会话回调：把每一步助手输出、工具调用、工具结果、计划与改动记录落到当前会话里并驱动 UI。 */
    private inner class ChatAgentSession(val convId: String) : AgentSession {
        private val guidanceQueue = ArrayDeque<ChatMessage>()

        fun enqueueGuidance(message: ChatMessage) {
            synchronized(guidanceQueue) { guidanceQueue.add(message) }
        }

        fun clearGuidance() {
            synchronized(guidanceQueue) { guidanceQueue.clear() }
        }

        override suspend fun takeGuidanceMessages(): List<ChatMessage> = synchronized(guidanceQueue) {
            val out = guidanceQueue.toList()
            guidanceQueue.clear()
            out
        }
        override suspend fun onAssistantStart(model: String): String {
            val msg = ChatMessage(role = Role.ASSISTANT, content = "", model = model)
            appendMessage(convId, msg, persist = false)
            generatingMessageId = msg.id
            return msg.id
        }

        override suspend fun onAssistantDelta(messageId: String, content: String, reasoning: String, usage: UsageInfo?) {
            updateMessage(convId, messageId, persist = false) { m ->
                m.copy(content = content, reasoning = reasoning, usage = usage ?: m.usage)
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
            updateMessage(convId, messageId, persist = true) { m ->
                m.copy(
                    content = content,
                    reasoning = reasoning,
                    toolCalls = toolCalls,
                    usage = usage ?: m.usage,
                    error = error,
                )
            }
        }

        override suspend fun onToolStart(call: ToolCallItem, argsJson: String) {
            activeTools = activeTools.filterNot { it.callId == call.id } + ActiveToolRun(
                callId = call.id,
                toolName = call.name,
                args = argsJson,
                startedAt = nowMillis(),
            )
        }

        override suspend fun onToolResult(
            call: ToolCallItem,
            argsJson: String,
            result: String,
            ok: Boolean,
            durationMs: Long,
            fileChanges: List<FileChange>,
        ): ChatMessage {
            activeTools = activeTools.filterNot { it.callId == call.id }
            val toolMsg = ChatMessage(
                role = Role.TOOL,
                content = result,
                toolCallId = call.id,
                toolName = call.name,
                toolArgs = argsJson,
                toolOk = ok,
                model = modelLabel(selectedModel),
                fileChanges = fileChanges,
                toolDurationMs = durationMs,
            )
            appendMessage(convId, toolMsg, persist = true)
            return toolMsg
        }

        override suspend fun onPlanUpdate(steps: List<PlanStep>) {
            val conv = store.conversations.firstOrNull { it.id == convId } ?: return
            val updated = conv.copy(plan = steps, updatedAt = nowMillis())
            store = store.copy(conversations = store.conversations.map { if (it.id == convId) updated else it })
            conversationStore.save(store)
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

        override suspend fun requestApprovalDecision(tool: ToolDef, args: JsonObject): ApprovalDecision {
            // 始终允许 / 本对话已允许的工具直接放行
            if (tool.name in config.settings.alwaysAllowTools) return ApprovalDecision.ALLOW_ONCE
            val currentConv = store.conversations.firstOrNull { it.id == convId }
            if (currentConv?.approvedTools?.contains(tool.name) == true) return ApprovalDecision.ALLOW_ONCE
            val workspace = currentConv?.let { workspaceFor(it).path }.orEmpty().ifBlank { effectiveWorkspaceDir() }
            val preview = previewFileChange(tool.name, args, workspace)
            val approval = PendingToolApproval(
                id = newId("appr"),
                toolName = tool.name,
                description = tool.description,
                args = args.toString(),
                diffPreview = preview,
                deferred = CompletableDeferred(),
            )
            pendingApproval = approval
            val decision = try {
                approval.deferred.await()
            } finally {
                if (pendingApproval?.id == approval.id) pendingApproval = null
            }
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

    fun retryLast() {
        if (generatingConversationId != null) return
        val conv = activeConversation()
        val lastUserIdx = conv.messages.indexOfLast { it.role == Role.USER }
        if (lastUserIdx < 0) return
        val lastUser = conv.messages[lastUserIdx]
        val userText = lastUser.content
        val kept = conv.messages.take(lastUserIdx)
        val trimmedConv = conv.copy(messages = kept, plan = emptyList(), updatedAt = nowMillis())
        store = store.copy(conversations = store.conversations.map { if (it.id == conv.id) trimmedConv else it })
        if (lastUser.mediaMode.isNotBlank()) {
            generateMedia(
                raw = userText,
                mode = lastUser.mediaMode,
                aspectRatio = lastUser.mediaAspectRatio,
                size = lastUser.mediaSize,
                seconds = lastUser.mediaSeconds,
            )
        } else {
            sendMessage(userText)
        }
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

    /** 重新连接所有启用的 MCP Server，并把它们的工具注册/注销到 ToolRegistry。 */
    private fun refreshMcpServers() {
        if (!isDesktopPlatform) return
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
        if (!isDesktopPlatform) {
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
        gatewayRefreshJob?.cancel()
        chatJob?.cancel()
        mcpRefreshJob?.cancel()
        pluginMarketJob?.cancel()
        updateJob?.cancel()
        runCatching { externalPlugins.shutdown() }
        mcpGeneration++
        runCatching { mcpRuntime.shutdown() }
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
                appUpdateManager.download(info, destDir, platformName())
            }
            result.onSuccess { path ->
                updateDownloadedPath = path
                updateMessage = "已下载 v${info.version}：$path"
                openDownloadedUpdate(path).onFailure { t ->
                    updateError = "已下载，但无法打开安装器：${t.message ?: "请手动安装"}"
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
        BuiltinPluginSkill.ensureInstalled()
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
            if (isDesktopPlatform && config.mcpServers.any { it.enabled } &&
                mcpRegisteredTools.isNotEmpty() && pluginManager.toolRegistry?.let { reg ->
                    mcpRegisteredTools.any { reg.get(it) == null }
                } == true
            ) {
                mcpRegisteredTools = emptyList()
                refreshMcpServers()
            }
        }
        if (selectedModel.isBlank()) {
            val first = availableModels().firstOrNull()?.first
            if (first != null) {
                selectedModel = first
                config = config.copy(defaultModel = first)
                configStore.save(config)
            }
        }
    }
}