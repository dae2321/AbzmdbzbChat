package com.abzmdbzb.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.abzmdbzb.chat.core.catalog.ModelCatalog
import com.abzmdbzb.chat.core.catalog.ModelValidator
import com.abzmdbzb.chat.core.agent.AgentRuntime
import com.abzmdbzb.chat.core.agent.AgentSession
import com.abzmdbzb.chat.core.agent.InstructionsLoader
import com.abzmdbzb.chat.core.engine.ChatBackend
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
import com.abzmdbzb.chat.core.model.workspaceNameFromPath
import com.abzmdbzb.chat.core.model.McpServerConfig
import com.abzmdbzb.chat.core.model.McpServerStatus
import com.abzmdbzb.chat.core.model.McpSyncResult
import com.abzmdbzb.chat.core.model.ProviderConfig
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
import com.abzmdbzb.chat.core.plugin.PluginManager
import com.abzmdbzb.chat.core.plugin.builtinCorePlugins
import com.abzmdbzb.chat.core.store.ConfigStore
import com.abzmdbzb.chat.core.store.ConversationStore
import com.abzmdbzb.chat.core.store.defaultWorkspaceDir
import com.abzmdbzb.chat.core.store.isDesktopPlatform
import com.abzmdbzb.chat.core.store.nowMillis
import com.abzmdbzb.chat.core.tools.AgentWorkspace
import com.abzmdbzb.chat.core.tools.ToolDef
import com.abzmdbzb.chat.core.tools.previewFileChange
import com.abzmdbzb.chat.core.tools.restoreFileChange
import com.abzmdbzb.chat.model.ApprovalDecision
import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.Conversation
import com.abzmdbzb.chat.model.ConversationStoreData
import com.abzmdbzb.chat.model.FileChange
import com.abzmdbzb.chat.model.PlanStep
import com.abzmdbzb.chat.model.Role
import com.abzmdbzb.chat.model.ToolCallItem
import com.abzmdbzb.chat.model.UsageInfo
import com.abzmdbzb.chat.ui.AdminTabEntry
import com.abzmdbzb.chat.ui.PageRegistry
import com.abzmdbzb.chat.ui.PastedAttachment
import com.abzmdbzb.chat.ui.RootPage
import com.abzmdbzb.chat.ui.buildAttachmentContext
import com.abzmdbzb.chat.ui.builtinUiPlugins
import com.abzmdbzb.chat.ui.toChatAttachment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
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

enum class GatewayConnectionState { CHECKING, ONLINE, OFFLINE }

/** 输入框底部模型选择器中可选的一项：内置网关模型或第三方直连模型。 */
data class ModelOption(
    val key: String,
    val name: String,
    val provider: String,
    val group: String,
    val isDirect: Boolean,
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
    var gatewayRefreshing by mutableStateOf(false)
        private set
    private var gatewayRefreshJob: Job? = null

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
    private var chatJob: Job? = null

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
        val settings = ensureAgents(ensureWorkspaces(loaded.settings, defaultWorkspaceDir()))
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
        val mcpChanged = config.mcpServers != newConfig.mcpServers
        config = newConfig
        configStore.save(newConfig)
        syncWorkspace(newConfig)
        if (selectedModel.isBlank() && newConfig.defaultModel.isNotBlank()) {
            selectedModel = newConfig.defaultModel
        }
        ticker++
        if (mcpChanged) refreshMcpServers()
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

    fun availableModels(): List<Pair<String, String>> =
        availableModelOptions().map { it.key to it.group }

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
                    if (h.isFailure) return@withContext Result.failure<Pair<RemoteHealth, List<RemoteModelInfo>>>(h.exceptionOrNull() ?: IllegalStateException("连接失败"))
                    val m = remoteGateway.listModels(url, token)
                    if (m.isFailure) return@withContext Result.failure<Pair<RemoteHealth, List<RemoteModelInfo>>>(m.exceptionOrNull() ?: IllegalStateException("获取模型失败"))
                    Result.success(h.getOrThrow() to m.getOrThrow().models)
                }
                result.onSuccess { (health, models) ->
                    gatewayHealth = health
                    remoteModels = models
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
        store = store.copy(
            conversations = remaining,
            activeId = nextActive,
        )
        conversationStore.save(store)
        if (activeDeleted) syncActiveWorkspaceWithConversation(activeConversation())
    }

    fun renameConversation(id: String, title: String) {
        val newTitle = title.trim().ifBlank { "新对话" }
        store = store.copy(conversations = store.conversations.map {
            if (it.id == id) it.copy(title = newTitle, updatedAt = nowMillis()) else it
        })
        conversationStore.save(store)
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

    fun sendMessage(raw: String, pastedAttachments: List<PastedAttachment> = emptyList()) {
        val text = raw.trim()
        val attachments = pastedAttachments.map { it.toChatAttachment() }
        if ((text.isEmpty() && attachments.isEmpty()) || generatingMessageId != null) return
        val baseCfg = config
        val conv = activeConversation()
        val agent = agentForConversation(conv)
        // 智能体提示词优先，其后追加用户自定义系统提示词
        val mergedPrompt = listOf(agent.systemPrompt.trim(), baseCfg.settings.systemPrompt.trim())
            .filter { it.isNotEmpty() }.joinToString("\n\n")
        val cfg = baseCfg.copy(settings = baseCfg.settings.copy(systemPrompt = mergedPrompt))
        val modelKey = agent.model.trim().ifBlank { selectedModel.trim() }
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
            val validation = ModelValidator.validate(modelKey, available)
            if (!validation.valid) {
                notice = validation.message
                return
            }
            backend = remoteGateway
            displayModel = modelKey
        }
        val model = modelKey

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
        val allAgentTools = if (cfg.settings.agentEnabled) toolRegistry?.list().orEmpty() else emptyList()
        // 只读权限模式：只向模型提供只读工具
        val agentTools = if (accessMode == AgentAccessMode.READ_ONLY) allAgentTools.filter { it.readOnly } else allAgentTools
        val useAgent = agentTools.isNotEmpty()

        // 供模型使用的历史：去掉空白占位助手消息，并补全上次中断遗留的未完成工具调用，保证历史完整
        val history = sanitizeHistoryForModel(
            (conv.messages + userMsg).filterNot {
                it.role == Role.ASSISTANT && it.content.isBlank() && it.reasoning.isBlank() && it.toolCalls.isEmpty()
            }
        )

        if (useAgent) {
            val updated = conv.copy(messages = conv.messages + userMsg, updatedAt = nowMillis(), model = model, title = title, agentId = agent.id)
            store = store.copy(
                conversations = store.conversations.map { if (it.id == conv.id) updated else it },
                activeId = conv.id,
            )
            conversationStore.save(store)
            generatingConversationId = updated.id
            chatJob = scope.launch {
                val session = ChatAgentSession(updated.id)
                try {
                    val runtime = AgentRuntime(backend, toolRegistry!!)
                    val skills = if (isDesktopPlatform) {
                        SkillCatalog.discover(effectiveWorkspaceDir(), cfg.settings.skillsDir)
                    } else emptyList()
                    val run = runtime.run(cfg, model, history, agentTools, session, skills, accessMode, displayModel)
                    if (!run.success && run.error != null) notice = run.error
                } catch (ce: CancellationException) {
                    finalizeStopped(updated.id)
                } catch (t: Throwable) {
                    notice = t.message ?: "Agent 运行出错"
                    finalizeStopped(updated.id)
                } finally {
                    pendingApproval = null
                    activeTools = emptyList()
                    generatingMessageId = null
                    generatingConversationId = null
                    conversationStore.save(store)
                }
            }
            return
        }

        val assistantMsg = ChatMessage(role = Role.ASSISTANT, content = "", model = displayModel)
        val placeholderHistory = (conv.messages + userMsg).filterNot {
            it.role == Role.ASSISTANT && it.content.isBlank() && it.reasoning.isBlank() && it.toolCalls.isEmpty()
        }
        val updated = conv.copy(
            title = title,
            messages = conv.messages + userMsg + assistantMsg,
            updatedAt = nowMillis(),
            model = model,
            agentId = agent.id,
        )
        store = store.copy(
            conversations = store.conversations.map { if (it.id == conv.id) updated else it },
            activeId = conv.id,
        )
        conversationStore.save(store)
        generatingConversationId = updated.id
        generatingMessageId = assistantMsg.id

        chatJob = scope.launch {
            try {
                val result = backend.chat(
                    config = cfg,
                    model = model,
                    messages = placeholderHistory,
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
                    m.copy(
                        content = result.content.ifEmpty { m.content },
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
            }
        }
    }

    fun stopGeneration() {
        val pending = pendingApproval
        pendingApproval = null
        activeTools = emptyList()
        pending?.deferred?.complete(ApprovalDecision.REJECT)
        chatJob?.cancel()
    }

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
    private inner class ChatAgentSession(private val convId: String) : AgentSession {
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
        if (generatingMessageId != null) return
        val conv = activeConversation()
        val lastUserIdx = conv.messages.indexOfLast { it.role == Role.USER }
        if (lastUserIdx < 0) return
        val userText = conv.messages[lastUserIdx].content
        val kept = conv.messages.take(lastUserIdx)
        val trimmedConv = conv.copy(messages = kept, plan = emptyList(), updatedAt = nowMillis())
        store = store.copy(conversations = store.conversations.map { if (it.id == conv.id) trimmedConv else it })
        sendMessage(userText)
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

    init {
        syncActiveWorkspaceWithConversation(activeConversation())
        syncWorkspace(config)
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