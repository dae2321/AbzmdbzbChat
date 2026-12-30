package com.abzmdbzb.chat.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.background
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import com.abzmdbzb.chat.core.model.ModelMetaFormat
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.abzmdbzb.chat.AppController
import com.abzmdbzb.chat.GatewayConnectionState
import com.abzmdbzb.chat.core.model.DirectProviderConfig
import com.abzmdbzb.chat.core.model.ProtocolType
import com.abzmdbzb.chat.core.model.directModelKey
import com.abzmdbzb.chat.ui.theme.AppColors
import com.abzmdbzb.chat.ui.theme.appMonoFont

/**
 * 设置页「模型」分区：内置 YunRun 网关 + 客户端直连第三方模型服务。
 */
@Composable
fun ModelsTab(controller: AppController) {
    val colors = MaterialTheme.colorScheme
    val settings = controller.config.settings
    val directProviders = controller.config.directProviders
    var adding by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<DirectProviderConfig?>(null) }
    var deleting by remember { mutableStateOf<DirectProviderConfig?>(null) }

    StudioPageHeader(
        title = "模型服务",
        subtitle = "内置模型由服务器调度。手动选择第三方模型后，对话直接发给该服务商。",
        action = {
            StudioButton("添加服务", onClick = { adding = true }, primary = true, leadingIcon = AppIcons.Add)
        },
    )

    var source by remember { mutableStateOf(if (controller.selectedModel.isNotEmpty() &&
        controller.config.directProviders.any { p -> p.models.any { directModelKey(p.id, it) == controller.selectedModel } }) 1 else 0) }
    if (controller.workspaceMode) {
        Row(Modifier.fillMaxWidth().padding(bottom = 9.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            listOf("内置模型" to controller.remoteModels.size, "第三方直连" to directProviders.size).forEachIndexed { index, (name, count) ->
                val active = source == index
                Column(Modifier.clickable { source = index }) {
                    Text("$name  $count", fontSize = 13.5.sp, color = if (active) colors.primary else colors.onSurfaceVariant,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        modifier = Modifier.padding(vertical = 9.dp))
                    Box(Modifier.height(2.dp).width(28.dp).background(if (active) colors.primary else Color.Transparent))
                }
            }
            Spacer(Modifier.weight(1f))
            Text("网关状态", fontSize = 12.sp, color = colors.primary,
                modifier = Modifier.clickable { controller.settingsTab = "connection" }.padding(6.dp))
        }
    }

    val online = controller.gatewayState == GatewayConnectionState.ONLINE
    val checking = controller.gatewayState == GatewayConnectionState.CHECKING || controller.gatewayRefreshing
    val statusColor = when {
        checking -> AppColors.Amber
        online -> AppColors.Emerald
        else -> AppColors.Rose
    }
    if (!controller.workspaceMode) StudioPanel(
        modifier = Modifier.padding(bottom = 20.dp),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 20.dp, vertical = 18.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(40.dp).clip(RoundedCornerShape(11.dp))
                    .background(colors.primaryContainer.copy(alpha = 0.6f)),
                contentAlignment = Alignment.Center,
            ) {
                BrandLogo(size = 24.dp)
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("内置模型", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface, maxLines = 1)
                    StudioBadge(if (online) "在线" else if (checking) "连接中" else "离线", color = statusColor)
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    "YunRun" + if (online) " · ${controller.remoteModels.size} 个可用模型" else if (checking) " · 正在连接" else "",
                    fontSize = 11.5.sp, color = colors.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            StudioButton("网关状态", onClick = { controller.settingsTab = "connection" }, compact = true)
        }
        if (controller.serviceDefaultModel.isNotBlank()) ServiceDefaultRow(controller)
    }

    if (controller.workspaceMode && source == 0) {
        BuiltInCatalog(controller)
    } else {
        if (!controller.workspaceMode) Row(
            Modifier.fillMaxWidth().padding(bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("第三方直连服务", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
            Spacer(Modifier.width(8.dp))
            Text("${directProviders.size}", fontSize = 11.5.sp, color = colors.onSurfaceVariant, fontFamily = appMonoFont())
        }

        if (directProviders.isEmpty()) {
            StudioPanel {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("尚未添加第三方 API", fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "支持 OpenAI 兼容、Anthropic、Gemini 与 Ollama；保存后可在输入框底部的模型选择器中切换。",
                            fontSize = 12.sp, lineHeight = 19.sp, color = colors.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    StudioButton("添加第一个服务", onClick = { adding = true }, compact = true, leadingIcon = AppIcons.Add)
                }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                directProviders.forEach { provider ->
                    DirectProviderCard(
                        provider = provider,
                        selectedModel = controller.selectedModel,
                        onToggle = { controller.saveDirectProvider(provider.copy(enabled = it)) },
                        onEdit = { editing = provider },
                        onDelete = { deleting = provider },
                        onSelectModel = { controller.chooseModel(it) },
                    )
                }
            }
        }
    }

    if (adding || editing != null) {
        DirectProviderEditorDialog(
            initial = editing,
            controller = controller,
            onDismiss = { adding = false; editing = null },
            onSave = { saved ->
                controller.saveDirectProvider(saved)
                source = 1
                controller.notice = "已保存模型服务「${saved.name.ifBlank { "第三方服务" }}」"
                adding = false
                editing = null
            },
        )
    }

    deleting?.let { provider ->
        StudioConfirmDialog(
            title = "删除模型服务「${provider.name.ifBlank { "第三方服务" }}」？",
            message = "它的 API Key 与模型列表会从本机配置中移除，历史会话不受影响。",
            onConfirm = {
                controller.deleteDirectProvider(provider.id)
                controller.notice = "已删除模型服务「${provider.name.ifBlank { "第三方服务" }}」"
            },
            onDismiss = { deleting = null },
        )
    }
}

@Composable
private fun BuiltInCatalog(controller: AppController) {
    val colors = MaterialTheme.colorScheme
    val all = controller.remoteModels
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("全部") }
    val matches = remember(all, query, filter) {
        val needle = query.trim()
        all.filter { row ->
            val named = row.id.contains(needle, true) || row.provider.contains(needle, true) || row.aliases.any { it.contains(needle, true) }
            named && when (filter) {
                "工具" -> row.tools == true
                "图片" -> row.vision == true
                "思考" -> row.reasoning?.supported == true
                else -> true
            }
        }
    }
    if (controller.serviceDefaultModel.isNotBlank()) ServiceDefaultRow(controller)
    if (controller.activeChatModel != controller.selectedModel) {
        Text("当前智能体指定了 " + controller.modelLabel(controller.activeChatModel) + "，这里修改的是本机默认模型。",
            fontSize = 12.sp, lineHeight = 18.sp, color = colors.tertiary, modifier = Modifier.padding(vertical = 8.dp))
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        SettingsSearchBox(query, { query = it }, Modifier.weight(1f), hint = "搜索模型、别名或渠道")
        Spacer(Modifier.width(12.dp))
        listOf("全部", "工具", "图片", "思考").forEach { option ->
            val selected = filter == option
            Text(option, color = if (selected) colors.primary else colors.onSurfaceVariant, fontSize = 12.5.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                modifier = Modifier.clip(RoundedCornerShape(7.dp))
                    .background(if (selected) colors.primaryContainer else Color.Transparent)
                    .clickable { filter = option }.padding(horizontal = 11.dp, vertical = 8.dp))
        }
        StudioIconButton(AppIcons.Refresh, "刷新内置模型", { controller.refreshGateway() }, size = 30.dp)
    }
    if (matches.isEmpty()) {
        val reason = when {
            controller.gatewayRefreshing -> "正在读取服务端模型目录…"
            controller.gatewayState != GatewayConnectionState.ONLINE -> "连接网关后可查看内置模型，仍可使用已配置的第三方服务。"
            all.isEmpty() -> "服务端暂未提供对话模型。"
            else -> "没有匹配的模型，试试切换能力筛选或更换关键词。"
        }
        Text(reason, modifier = Modifier.padding(vertical = 16.dp), fontSize = 13.sp, color = colors.onSurfaceVariant)
        return
    }
    val small = Modifier.width(84.dp)
    Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text("模型  ·  ${matches.size}", Modifier.weight(1f), fontSize = 12.sp, color = colors.onSurfaceVariant)
        Text("上下文", small, fontSize = 12.sp, color = colors.onSurfaceVariant)
        Text("最大输出", small, fontSize = 12.sp, color = colors.onSurfaceVariant)
        Spacer(Modifier.width(58.dp))
    }
    StudioDivider()
    matches.forEach { model ->
        val interaction = remember(model.id) { MutableInteractionSource() }
        val hovered by interaction.collectIsHoveredAsState()
        val selected = controller.config.defaultModel == model.id
        val bg = when {
            selected -> colors.primaryContainer
            hovered -> colors.surfaceContainerLow
            else -> Color.Transparent
        }
        val capabilities = buildList {
            if (model.id == "auto") add("按候选模型适配")
            else {
                if (model.provider.isNotBlank()) add(model.provider)
                if (model.tools == true) add("工具")
                if (model.vision == true) add("图片")
                if (model.reasoning?.supported == true) add("思考")
            }
        }
        Row(Modifier.fillMaxWidth().hoverable(interaction).background(bg).clickable {
            controller.chooseModel(model.id)
        }.padding(horizontal = 10.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(model.id, fontSize = 13.sp, fontFamily = appMonoFont(), color = colors.onSurface,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 2, lineHeight = 18.sp, overflow = TextOverflow.Ellipsis)
                if (capabilities.isNotEmpty()) Text(capabilities.joinToString("  ·  "),
                    fontSize = 11.5.sp, color = colors.onSurfaceVariant)
            }
            listOf(model.contextLength, model.maxOutputTokens).forEach { n ->
                val limit = if (model.id == "auto") "动态" else if (n == null || n <= 0) "未提供" else ModelMetaFormat.tokens(n)
                Text(limit, small, fontSize = 12.sp, color = colors.onSurfaceVariant, fontFamily = appMonoFont())
            }
            Box(Modifier.width(58.dp), contentAlignment = Alignment.CenterEnd) {
                if (selected) Icon(AppIcons.Check, "已选择", Modifier.size(17.dp), tint = colors.primary)
                else Text("选用", fontSize = 12.sp, color = if (hovered) colors.primary else colors.onSurfaceVariant)
            }
        }
        StudioDivider()
    }
}

@Composable
internal fun ServiceDefaultRow(controller: AppController, onSelect: () -> Unit = {}) {
    val colors = MaterialTheme.colorScheme
    val following = controller.config.defaultModel.isBlank()
    Row(
        Modifier.fillMaxWidth().clickable {
            controller.chooseModel("")
            onSelect()
        }.padding(horizontal = 6.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("跟随服务端", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
            Text(controller.serviceDefaultModel, fontSize = 12.sp, color = colors.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (following) Icon(AppIcons.Check, "已选择", Modifier.size(17.dp), tint = colors.primary)
        else Text("使用默认模型", fontSize = 12.sp, color = colors.primary)
    }
}

@Composable
private fun DirectProviderCard(
    provider: DirectProviderConfig,
    selectedModel: String,
    onToggle: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onSelectModel: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val providerName = provider.name.ifBlank { "第三方服务" }
    val shortProto = when (provider.protocol) {
        ProtocolType.OPENAI -> "OpenAI"
        ProtocolType.ANTHROPIC -> "Anthropic"
        ProtocolType.GEMINI -> "Gemini"
        ProtocolType.OLLAMA -> "Ollama"
    }
    StudioPanel(contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 20.dp, vertical = 16.dp)) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(36.dp).clip(RoundedCornerShape(10.dp))
                        .background(colors.surfaceContainerHigh),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        shortProto.take(2).uppercase(),
                        fontSize = 11.sp, fontWeight = FontWeight.Bold, color = colors.primary, fontFamily = appMonoFont(),
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            providerName, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        StudioBadge(shortProto, mono = true, color = colors.onSurfaceVariant)
                    }
                    Spacer(Modifier.height(3.dp))
                    Text(
                        provider.baseUrl,
                        fontSize = 11.sp, color = colors.onSurfaceVariant, fontFamily = appMonoFont(),
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(10.dp))
                StudioSwitch(checked = provider.enabled, onCheckedChange = onToggle)
            }

            if (provider.models.isNotEmpty()) {
                Spacer(Modifier.height(14.dp))
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    provider.models.forEach { modelId ->
                        val key = directModelKey(provider.id, modelId)
                        EditorChip(label = modelId, selected = selectedModel == key) {
                            if (provider.enabled) onSelectModel(key)
                        }
                    }
                }
            } else {
                Spacer(Modifier.height(10.dp))
                Text("尚未添加模型 ID，点击「编辑」填写或拉取模型列表。", fontSize = 12.sp, color = AppColors.Amber)
            }

            Spacer(Modifier.height(12.dp))
            StudioDivider()
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                val keyOk = provider.protocol == ProtocolType.OLLAMA || provider.apiKey.isNotBlank()
                Icon(
                    AppIcons.Model,
                    null,
                    Modifier.size(13.dp),
                    tint = if (keyOk) AppColors.Emerald else AppColors.Amber,
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    buildString {
                        append("${provider.models.size} 个模型")
                        if (provider.protocol != ProtocolType.OLLAMA) {
                            append(if (provider.apiKey.isNotBlank()) " · Key 已配置" else " · 未填 API Key")
                        }
                    },
                    fontSize = 11.5.sp, color = colors.onSurfaceVariant, modifier = Modifier.weight(1f),
                )
                StudioButton("编辑与拉取", onClick = onEdit, compact = true)
                Spacer(Modifier.width(6.dp))
                StudioIconButton(AppIcons.Delete, "删除", onClick = onDelete, size = 30.dp, tint = colors.error)
            }
        }
    }
}

@Composable
private fun DirectProviderEditorDialog(
    initial: DirectProviderConfig?,
    controller: AppController,
    onDismiss: () -> Unit,
    onSave: (DirectProviderConfig) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val base = remember { initial ?: DirectProviderConfig() }
    var name by remember { mutableStateOf(base.name) }
    var protocol by remember { mutableStateOf(base.protocol) }
    var baseUrl by remember { mutableStateOf(base.baseUrl) }
    var apiKey by remember { mutableStateOf(base.apiKey) }
    var anthropicVersion by remember { mutableStateOf(base.anthropicVersion) }
    var modelsText by remember { mutableStateOf(base.models.joinToString("\n")) }
    var enabled by remember { mutableStateOf(base.enabled) }
    var showKey by remember { mutableStateOf(false) }
    var fetching by remember { mutableStateOf(false) }
    var fetchOk by remember { mutableStateOf<Boolean?>(null) }
    var fetchMsg by remember { mutableStateOf<String?>(null) }

    fun draft(): DirectProviderConfig = DirectProviderConfig(
        id = base.id,
        name = name.trim().ifBlank { "第三方服务" },
        protocol = protocol,
        baseUrl = baseUrl.trim().trimEnd('/'),
        apiKey = apiKey.trim(),
        models = modelsText.lines().map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
        anthropicVersion = anthropicVersion.trim().ifBlank { "2023-06-01" },
        enabled = enabled,
    )

    val canSubmit = baseUrl.isNotBlank() && (protocol == ProtocolType.OLLAMA || apiKey.isNotBlank())

    StudioDialog(
        title = if (initial == null) "添加模型服务" else "编辑模型服务",
        subtitle = "直连第三方 API，密钥与模型列表仅保存在本机。",
        onDismiss = onDismiss,
        width = 580.dp,
        icon = AppIcons.Model,
        footer = {
            StudioButton(
                text = if (fetching) "连接中…" else if (fetchOk == true) "重新拉取模型" else "拉取模型 / 测试连接",
                enabled = !fetching && canSubmit,
                compact = true,
                leadingIcon = AppIcons.Refresh,
                onClick = {
                    fetching = true
                    fetchOk = null
                    fetchMsg = null
                    controller.fetchDirectModels(draft()) { res ->
                        fetching = false
                        res.onSuccess { models ->
                            modelsText = models.joinToString("\n")
                            fetchOk = true
                            fetchMsg = "连接成功，获取到 ${models.size} 个模型，已填入模型列表"
                        }.onFailure { t ->
                            fetchOk = false
                            fetchMsg = t.message ?: "连接失败"
                        }
                    }
                },
            )
            Spacer(Modifier.weight(1f))
            StudioButton("取消", onClick = onDismiss, compact = true)
            StudioButton("保存服务", onClick = { onSave(draft()) }, primary = true, enabled = canSubmit, compact = true)
        },
    ) {
        StudioTextField(name, { name = it }, label = "服务名称", placeholder = "WorkBuddy / DSH / 自定义服务")

        Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Text("API 协议", fontSize = 12.sp, color = colors.onSurfaceVariant)
            StudioSegmentedRow(
                items = listOf(
                    ProtocolType.OPENAI.name to "OpenAI 兼容",
                    ProtocolType.ANTHROPIC.name to "Anthropic",
                    ProtocolType.GEMINI.name to "Gemini",
                    ProtocolType.OLLAMA.name to "Ollama",
                ),
                selectedKey = protocol.name,
                onSelect = { key ->
                    protocol = ProtocolType.valueOf(key)
                    fetchOk = null
                    fetchMsg = null
                },
            )
        }

        StudioTextField(baseUrl, { baseUrl = it; fetchMsg = null }, label = "Base URL", placeholder = when (protocol) {
            ProtocolType.OPENAI -> "https://api.example.com/v1"
            ProtocolType.ANTHROPIC -> "https://api.anthropic.com"
            ProtocolType.GEMINI -> "https://generativelanguage.googleapis.com/v1beta"
            ProtocolType.OLLAMA -> "http://127.0.0.1:11434"
        }, mono = true)

        StudioTextField(
            apiKey,
            { apiKey = it; fetchMsg = null },
            label = if (protocol == ProtocolType.OLLAMA) "API Key（Ollama 可留空）" else "API Key",
            placeholder = "sk-...",
            visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                Text(
                    if (showKey) "隐藏" else "显示",
                    fontSize = 11.5.sp, color = colors.primary,
                    modifier = Modifier.clickable { showKey = !showKey }.padding(horizontal = 6.dp),
                )
            },
            mono = true,
        )

        AnimatedVisibility(visible = protocol == ProtocolType.ANTHROPIC, enter = fadeIn(tween(160))) {
            StudioTextField(anthropicVersion, { anthropicVersion = it }, label = "anthropic-version", mono = true)
        }

        fetchMsg?.let { StudioNotice(it, ok = fetchOk) }

        Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
            StudioTextField(
                modelsText, { modelsText = it },
                label = "模型 ID（每行一个，也可用左下角「拉取模型」自动获取）",
                placeholder = "例如：deepseek-chat\ngpt-4o-mini",
                singleLine = false, minLines = 3, maxLines = 6,
                mono = true,
            )
        }

        StudioPanel(contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp, vertical = 10.dp)) {
            StudioToggleRow("启用该服务", null, enabled, { enabled = it })
        }
    }
}
