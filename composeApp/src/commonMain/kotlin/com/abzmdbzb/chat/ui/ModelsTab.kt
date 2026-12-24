@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.abzmdbzb.chat.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.window.Dialog
import com.abzmdbzb.chat.AppController
import com.abzmdbzb.chat.GatewayConnectionState
import com.abzmdbzb.chat.core.model.DirectProviderConfig
import com.abzmdbzb.chat.core.model.ProtocolType
import com.abzmdbzb.chat.core.model.directModelKey

/**
 * 设置页「模型」分区：内置的 Abzmdbzb 网关 + 客户端直连的第三方模型服务。
 * 第三方 API 由客户端直接请求，不经过网关调度。
 */
@Composable
fun ModelsTab(controller: AppController) {
    val colors = MaterialTheme.colorScheme
    val settings = controller.config.settings
    val directProviders = controller.config.directProviders
    var adding by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<DirectProviderConfig?>(null) }
    var deleting by remember { mutableStateOf<DirectProviderConfig?>(null) }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("模型", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = colors.onSurface)
        Text(
            "默认使用内置的 Abzmdbzb 网关下发模型。也可以直接添加 WorkBuddy、DSH 或任意第三方 API（OpenAI 兼容 / Anthropic / Gemini / Ollama），客户端会直接请求该 API，不经过网关调度。",
            fontSize = 12.5.sp, color = colors.onSurfaceVariant, lineHeight = 19.sp,
        )

        // 内置 Abzmdbzb 网关
        val online = controller.gatewayState == GatewayConnectionState.ONLINE
        val checking = controller.gatewayState == GatewayConnectionState.CHECKING || controller.gatewayRefreshing
        val statusColor = when {
            checking -> colors.onSurfaceVariant
            online -> Color(0xFF2FA36B)
            else -> colors.error
        }
        ModelCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                BoxDot(statusColor)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("Abzmdbzb 网关（内置）", fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
                    Spacer(Modifier.height(2.dp))
                    Text(
                        when {
                            checking -> "正在连接网关…"
                            online -> "在线 · ${controller.remoteModels.size} 个模型 · ${settings.gatewayUrl.removePrefix("http://").removePrefix("https://")}"
                            else -> "未连接 · ${settings.gatewayUrl.removePrefix("http://").removePrefix("https://")}"
                        },
                        fontSize = 11.sp, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                OutlinedButton(
                    onClick = { controller.settingsTab = "connection" },
                    shape = RoundedCornerShape(50),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.onSurface),
                ) { Text("连接设置", fontSize = 11.5.sp) }
            }
        }

        // 第三方直连 API
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("第三方模型服务", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
                Text("每个服务单独填写协议、Base URL、API Key 与模型 ID", fontSize = 11.sp, color = colors.onSurfaceVariant)
            }
            OutlinedButton(
                onClick = { adding = true },
                shape = RoundedCornerShape(50),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.primary),
            ) { Text("添加 API", fontSize = 12.sp) }
        }

        if (directProviders.isEmpty()) {
            ModelCard {
                Text(
                    "还没有第三方 API。点击「添加 API」，选择服务使用的协议并填入地址、密钥和模型 ID 即可；添加后可在输入框底部的模型选择器中切换。",
                    fontSize = 12.sp, color = colors.onSurfaceVariant, lineHeight = 18.sp,
                )
            }
        } else {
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

    if (adding || editing != null) {
        DirectProviderEditorDialog(
            initial = editing,
            controller = controller,
            onDismiss = { adding = false; editing = null },
            onSave = { saved ->
                controller.saveDirectProvider(saved)
                controller.notice = "已保存模型服务「${saved.name.ifBlank { "第三方服务" }}」"
                adding = false
                editing = null
            },
        )
    }

    deleting?.let { provider ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("删除模型服务", fontSize = 17.sp, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "确认删除「${provider.name.ifBlank { "第三方服务" }}」？它的 API Key 与模型列表会一并从本机配置中移除。",
                    fontSize = 13.sp, lineHeight = 20.sp,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    controller.deleteDirectProvider(provider.id)
                    deleting = null
                    controller.notice = "已删除模型服务「${provider.name.ifBlank { "第三方服务" }}」"
                }) { Text("删除", color = colors.error) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消") } },
        )
    }
}

@Composable
private fun BoxDot(color: Color) {
    androidx.compose.foundation.layout.Box(
        Modifier.size(8.dp).clip(RoundedCornerShape(50)).background(color),
    )
}

@Composable
private fun ModelCard(content: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(colors.surfaceContainerLow)
            .border(1.dp, colors.outlineVariant, shape).padding(16.dp),
    ) { content() }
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
    val shape = RoundedCornerShape(14.dp)
    val providerName = provider.name.ifBlank { "第三方服务" }
    Column(
        Modifier.fillMaxWidth().clip(shape).background(colors.surfaceContainerLow)
            .border(1.dp, colors.outlineVariant, shape).padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    providerName, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    "${provider.protocol.label} · ${provider.baseUrl}",
                    fontSize = 11.sp, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(10.dp))
            Switch(checked = provider.enabled, onCheckedChange = onToggle)
        }
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                buildString {
                    append("${provider.models.size} 个模型")
                    if (provider.protocol != ProtocolType.OLLAMA) {
                        append(if (provider.apiKey.isNotBlank()) " · Key 已配置" else " · 未填 API Key")
                    }
                },
                fontSize = 11.sp, color = colors.onSurfaceVariant, modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onEdit) { Text("编辑", fontSize = 12.sp) }
            TextButton(onClick = onDelete) { Text("删除", fontSize = 12.sp, color = colors.error) }
        }
        if (provider.models.isEmpty()) {
            Text(
                "尚未添加模型 ID，点击「编辑」填写或拉取模型列表。",
                fontSize = 11.5.sp, color = colors.onSurfaceVariant, lineHeight = 17.sp,
            )
        } else {
            Spacer(Modifier.height(2.dp))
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

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = colors.surface,
            tonalElevation = 6.dp,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        ) {
            Column(Modifier.padding(18.dp)) {
                Text(
                    if (initial == null) "添加模型服务" else "编辑模型服务",
                    fontSize = 18.sp, fontWeight = FontWeight.Bold, color = colors.onSurface,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "直接填写第三方 API 的连接信息；客户端只把请求发给这个 API。",
                    fontSize = 11.5.sp, color = colors.onSurfaceVariant, lineHeight = 17.sp,
                )
                Spacer(Modifier.height(12.dp))
                Column(
                    Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("名称", fontSize = 12.sp) },
                        placeholder = { Text("WorkBuddy / DSH / 自定义服务", fontSize = 12.sp) },
                        shape = RoundedCornerShape(12.dp),
                    )

                    Text("协议", fontSize = 12.sp, color = colors.onSurfaceVariant)
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        ProtocolType.entries.forEach { pt ->
                            EditorChip(pt.label, selected = protocol == pt) { protocol = pt }
                        }
                    }

                    OutlinedTextField(
                        value = baseUrl,
                        onValueChange = { baseUrl = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("Base URL", fontSize = 12.sp) },
                        placeholder = { Text("https://api.example.com/v1", fontSize = 12.sp) },
                        shape = RoundedCornerShape(12.dp),
                    )

                    OutlinedTextField(
                        value = apiKey,
                        onValueChange = { apiKey = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text(if (protocol == ProtocolType.OLLAMA) "API Key（Ollama 可留空）" else "API Key", fontSize = 12.sp) },
                        visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            TextButton(onClick = { showKey = !showKey }) {
                                Text(if (showKey) "隐藏" else "显示", fontSize = 11.sp)
                            }
                        },
                        shape = RoundedCornerShape(12.dp),
                    )

                    if (protocol == ProtocolType.ANTHROPIC) {
                        OutlinedTextField(
                            value = anthropicVersion,
                            onValueChange = { anthropicVersion = it },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            label = { Text("anthropic-version", fontSize = 12.sp) },
                            shape = RoundedCornerShape(12.dp),
                        )
                    }

                    OutlinedTextField(
                        value = modelsText,
                        onValueChange = { modelsText = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("模型 ID（每行一个）", fontSize = 12.sp) },
                        placeholder = { Text("例如：gpt-4o-mini", fontSize = 12.sp) },
                        minLines = 3,
                        maxLines = 6,
                        shape = RoundedCornerShape(12.dp),
                    )

                    fetchMsg?.let { msg ->
                        Text(
                            msg,
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                            color = if (fetchOk == true) Color(0xFF2FA36B) else colors.error,
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton(
                            onClick = {
                                fetching = true
                                fetchOk = null
                                fetchMsg = null
                                controller.fetchDirectModels(draft()) { res ->
                                    fetching = false
                                    res.onSuccess { models ->
                                        modelsText = models.joinToString("\n")
                                        fetchOk = true
                                        fetchMsg = "连接成功，获取到 ${models.size} 个模型，已填入上面的列表"
                                    }.onFailure { t ->
                                        fetchOk = false
                                        fetchMsg = t.message ?: "连接失败"
                                    }
                                }
                            },
                            enabled = !fetching && baseUrl.isNotBlank() && (protocol == ProtocolType.OLLAMA || apiKey.isNotBlank()),
                            shape = RoundedCornerShape(50),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.onSurface),
                        ) { Text(if (fetching) "连接中…" else "拉取模型 / 测试连接", fontSize = 12.sp) }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "启用该服务",
                        fontSize = 12.5.sp, color = colors.onSurface, modifier = Modifier.weight(1f),
                    )
                    Switch(checked = enabled, onCheckedChange = { enabled = it })
                }
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) { Text("取消") }
                    Spacer(Modifier.width(6.dp))
                    Button(
                        onClick = { onSave(draft()) },
                        enabled = baseUrl.isNotBlank() && (protocol == ProtocolType.OLLAMA || apiKey.isNotBlank()),
                        shape = RoundedCornerShape(50),
                        colors = ButtonDefaults.buttonColors(containerColor = colors.primary, contentColor = Color.White),
                    ) { Text("保存", fontSize = 12.5.sp) }
                }
            }
        }
    }
}