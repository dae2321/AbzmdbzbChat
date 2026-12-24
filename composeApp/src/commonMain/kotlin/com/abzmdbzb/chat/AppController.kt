package com.abzmdbzb.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.abzmdbzb.chat.core.catalog.ModelCatalog
import com.abzmdbzb.chat.core.catalog.ModelValidator
import com.abzmdbzb.chat.core.agent.AgentRuntime
import com.abzmdbzb.chat.core.agent.AgentSession
import com.abzmdbzb.chat.core.engine.GatewayEngine
import com.abzmdbzb.chat.core.model.AppSettings
import com.abzmdbzb.chat.core.model.GatewayConfig
import com.abzmdbzb.chat.core.model.ProviderConfig
import com.abzmdbzb.chat.core.model.UpstreamBackupCodec
import com.abzmdbzb.chat.core.model.UpstreamImportMode
import com.abzmdbzb.chat.core.model.UpstreamImportSummary
import com.abzmdbzb.chat.core.model.newId
import com.abzmdbzb.chat.core.net.createHttpTransport
import com.abzmdbzb.chat.core.plugin.PluginManager
import com.abzmdbzb.chat.core.plugin.builtinCorePlugins
import com.abzmdbzb.chat.core.store.ConfigStore
import com.abzmdbzb.chat.core.store.ConversationStore
import com.abzmdbzb.chat.core.store.defaultWorkspaceDir
import com.abzmdbzb.chat.core.store.nowMillis
import com.abzmdbzb.chat.core.tools.AgentWorkspace
import com.abzmdbzb.chat.core.tools.ToolDef
import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.Conversation
import com.abzmdbzb.chat.model.ConversationStoreData
import com.abzmdbzb.chat.model.Role
import com.abzmdbzb.chat.model.ToolCallItem
import com.abzmdbzb.chat.model.UsageInfo
import com.abzmdbzb.chat.ui.AdminTabEntry
import com.abzmdbzb.chat.ui.PageRegistry
import com.abzmdbzb.chat.ui.RootPage
import com.abzmdbzb.chat.ui.builtinUiPlugins
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject

/** 等待用户确认的工具调用（写文件 / 执行命令）。 */
data class PendingToolApproval(
    val id: String,
    val toolName: String,
    val description: String,
    val args: String,
    val deferred: CompletableDeferred<Boolean>,
)

/**
 * 全局状态控制器：配置、会话、生成任务。所有状态写操作都在 Compose 主线程协程里执行。
 * 底层能力全部来自 Cordis 微内核插件（PluginManager），这里只通过服务名软读取。
 */
class AppController(private val scope: CoroutineScope) {
    val pluginManager = PluginManager(builtinCorePlugins() + builtinUiPlugins())

    private val fallbackConfigStore by lazy { ConfigStore() }
    private val fallbackConversationStore by lazy { ConversationStore() }
    private val fallbackCatalog = ModelCatalog()
    private val fallbackEngine by lazy { GatewayEngine(createHttpTransport()) }

    private val configStore get() = pluginManager.storage?.configStore ?: fallbackConfigStore
    private val conversationStore get() = pluginManager.storage?.conversationStore ?: fallbackConversationStore
    val catalog: ModelCatalog get() = pluginManager.storage?.catalog ?: fallbackCatalog

    /** 当前生效的网关引擎；core.gateway 插件未启用时退回空引擎（仅用于后台展示，聊天会提示启用） */
    val engine: GatewayEngine get() = pluginManager.engineService?.engine ?: fallbackEngine

    var config by mutableStateOf(configStore.load())
        private set
    var store by mutableStateOf(initStore())
        private set
    var selectedModel by mutableStateOf(config.defaultModel)
        private set
    var adminOpen by mutableStateOf(false)
    var generatingConversationId by mutableStateOf<String?>(null)
        private set
    var generatingMessageId by mutableStateOf<String?>(null)
        private set
    var notice by mutableStateOf<String?>(null)
    var ticker by mutableStateOf(0)
        private set
    var pendingApproval by mutableStateOf<PendingToolApproval?>(null)
        private set
    private var chatJob: Job? = null

    private fun initStore(): ConversationStoreData {
        val loaded = conversationStore.load()
        if (loaded.conversations.isNotEmpty()) return loaded
        val c = Conversation(model = config.defaultModel)
        val data = ConversationStoreData(conversations = listOf(c), activeId = c.id)
        conversationStore.save(data)
        return data
    }

    // ------------------------------------------------------------------
    // 配置 / 模型
    // ------------------------------------------------------------------

    fun updateConfig(newConfig: GatewayConfig) {
        config = newConfig
        configStore.save(newConfig)
        syncWorkspace(newConfig)
        if (selectedModel.isBlank() && newConfig.defaultModel.isNotBlank()) {
            selectedModel = newConfig.defaultModel
        }
        ticker++
    }

    private fun syncWorkspace(cfg: GatewayConfig) {
        AgentWorkspace.root = cfg.settings.workspaceDir.trim().ifBlank { defaultWorkspaceDir() }
    }

    fun effectiveWorkspaceDir(): String = AgentWorkspace.root.ifBlank { defaultWorkspaceDir() }

    fun resolveApproval(allow: Boolean) {
        val pending = pendingApproval ?: return
        pendingApproval = null
        pending.deferred.complete(allow)
    }

    fun updateSettings(settings: AppSettings) {
        updateConfig(config.copy(settings = settings))
    }

    fun chooseModel(model: String) {
        selectedModel = model
        if (config.defaultModel != model) {
            config = config.copy(defaultModel = model)
            configStore.save(config)
        }
    }

    fun availableModels(): List<Pair<String, String>> {
        val result = ArrayList<Pair<String, String>>()
        for (p in config.providers.filter { it.enabled }) {
            for (m in engine.providerModels(p, catalog)) {
                if (result.none { it.first == m }) result.add(m to p.name)
            }
        }
        return result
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
            ?: Conversation(model = selectedModel)

    fun newConversation() {
        if (generatingMessageId != null) stopGeneration()
        val c = Conversation(model = selectedModel)
        store = store.copy(conversations = listOf(c) + store.conversations, activeId = c.id)
        conversationStore.save(store)
    }

    fun selectConversation(id: String) {
        if (id == store.activeId) return
        if (generatingMessageId != null) stopGeneration()
        store = store.copy(activeId = id)
        conversationStore.save(store)
    }

    fun deleteConversation(id: String) {
        if (store.activeId == id && generatingMessageId != null) stopGeneration()
        val remaining = store.conversations.filterNot { it.id == id }.let {
            if (it.isEmpty()) listOf(Conversation(model = selectedModel)) else it
        }
        store = store.copy(
            conversations = remaining,
            activeId = if (store.activeId == id) remaining.first().id else store.activeId,
        )
        conversationStore.save(store)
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

    fun sendMessage(raw: String) {
        val text = raw.trim()
        if (text.isEmpty() || generatingMessageId != null) return
        val engineService = pluginManager.engineService
        if (engineService == null) {
            notice = "「core.gateway」插件未启用，请到网关后台 → 插件启用"
            return
        }
        val cfg = config
        val model = selectedModel.trim()
        val usableKeys = cfg.providers.filter { it.enabled }
            .sumOf { p -> p.keys.count { it.enabled && it.apiKey.isNotBlank() } }
        if (usableKeys == 0) {
            notice = "请先到「网关后台」添加渠道和 API Key"
            return
        }
        if (model.isEmpty()) {
            notice = "请先选择模型"
            return
        }
        val available = availableModels().map { it.first }
        val validation = ModelValidator.validate(model, available)
        if (!validation.valid) {
            notice = validation.message
            return
        }

        val conv = activeConversation()
        val userMsg = ChatMessage(role = Role.USER, content = text)
        val isFirstUser = conv.messages.none { it.role == Role.USER }
        val title = if (isFirstUser) text.replace("\n", " ").take(24) else conv.title
        val toolRegistry = pluginManager.toolRegistry
        val agentTools = if (cfg.settings.agentEnabled) toolRegistry?.list().orEmpty() else emptyList()
        val useAgent = agentTools.isNotEmpty()

        // 供模型使用的历史：去掉空白占位助手消息，保留之前的工具调用与工具结果
        val history = (conv.messages + userMsg).filterNot {
            it.role == Role.ASSISTANT && it.content.isBlank() && it.reasoning.isBlank() && it.toolCalls.isEmpty()
        }

        if (useAgent) {
            val updated = conv.copy(messages = conv.messages + userMsg, updatedAt = nowMillis(), model = model, title = title)
            store = store.copy(
                conversations = store.conversations.map { if (it.id == conv.id) updated else it },
                activeId = conv.id,
            )
            conversationStore.save(store)
            generatingConversationId = updated.id
            chatJob = scope.launch {
                val session = ChatAgentSession(updated.id)
                try {
                    val runtime = AgentRuntime(engineService.engine, toolRegistry!!)
                    val run = runtime.run(cfg, model, history, agentTools, session)
                    if (!run.success && run.error != null) notice = run.error
                } catch (ce: CancellationException) {
                    finalizeStopped(updated.id)
                } catch (t: Throwable) {
                    notice = t.message ?: "Agent 运行出错"
                    finalizeStopped(updated.id)
                } finally {
                    pendingApproval = null
                    generatingMessageId = null
                    generatingConversationId = null
                    conversationStore.save(store)
                }
            }
            return
        }

        val assistantMsg = ChatMessage(role = Role.ASSISTANT, content = "", model = model)
        val placeholderHistory = (conv.messages + userMsg).filterNot {
            it.role == Role.ASSISTANT && it.content.isBlank() && it.reasoning.isBlank() && it.toolCalls.isEmpty()
        }
        val updated = conv.copy(
            title = title,
            messages = conv.messages + userMsg + assistantMsg,
            updatedAt = nowMillis(),
            model = model,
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
                val result = engineService.engine.chat(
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
        pending?.deferred?.cancel()
        chatJob?.cancel()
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

    /** Agent 会话回调：把每一步助手输出、工具调用、工具结果落到当前会话里并驱动 UI。 */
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

        override suspend fun onToolResult(
            call: ToolCallItem,
            argsJson: String,
            result: String,
            ok: Boolean,
            durationMs: Long,
        ): ChatMessage {
            val toolMsg = ChatMessage(
                role = Role.TOOL,
                content = result,
                toolCallId = call.id,
                toolName = call.name,
                toolArgs = argsJson,
                toolOk = ok,
                model = selectedModel,
            )
            appendMessage(convId, toolMsg, persist = true)
            return toolMsg
        }

        override suspend fun requestApproval(tool: ToolDef, args: JsonObject): Boolean {
            val approval = PendingToolApproval(
                id = newId("appr"),
                toolName = tool.name,
                description = tool.description,
                args = args.toString(),
                deferred = CompletableDeferred(),
            )
            pendingApproval = approval
            return try {
                approval.deferred.await()
            } finally {
                if (pendingApproval?.id == approval.id) pendingApproval = null
            }
        }
    }

    fun retryLast() {
        if (generatingMessageId != null) return
        val conv = activeConversation()
        val lastUserIdx = conv.messages.indexOfLast { it.role == Role.USER }
        if (lastUserIdx < 0) return
        val userText = conv.messages[lastUserIdx].content
        val kept = conv.messages.take(lastUserIdx)
        val trimmedConv = conv.copy(messages = kept, updatedAt = nowMillis())
        store = store.copy(conversations = store.conversations.map { if (it.id == conv.id) trimmedConv else it })
        sendMessage(userText)
    }

    // ------------------------------------------------------------------
    // 插件 / 页面注册表
    // ------------------------------------------------------------------

    fun rootPages(): List<RootPage> =
        (pluginManager.kernel.root.get("ui.pages") as? PageRegistry)?.rootPages ?: emptyList()

    fun adminTabs(): List<AdminTabEntry> =
        (pluginManager.kernel.root.get("ui.pages") as? PageRegistry)?.adminTabs ?: emptyList()

    init {
        syncWorkspace(config)
        // 内核状态变化（插件启停/重载/配置更新/服务上下线）时刷新界面
        pluginManager.onChanged = {
            ticker++
            if (adminOpen && rootPages().none { it.id == "admin" }) {
                adminOpen = false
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