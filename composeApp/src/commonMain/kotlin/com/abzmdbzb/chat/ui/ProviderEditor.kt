@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.abzmdbzb.chat.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.abzmdbzb.chat.AppController
import com.abzmdbzb.chat.core.engine.KeyTestResult
import com.abzmdbzb.chat.core.model.KeyConfig
import com.abzmdbzb.chat.core.model.PROVIDER_PRESETS
import com.abzmdbzb.chat.core.model.ProviderConfig
import com.abzmdbzb.chat.core.model.ProtocolType
import com.abzmdbzb.chat.core.model.newId
import com.abzmdbzb.chat.ui.theme.AppColors
import kotlinx.coroutines.launch

@Composable
fun ProviderEditorDialog(
    initial: ProviderConfig?,
    controller: AppController,
    onDismiss: () -> Unit,
    onSave: (ProviderConfig) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val base = remember { initial ?: ProviderConfig() }

    var name by remember { mutableStateOf(base.name) }
    var protocol by remember { mutableStateOf(base.protocol) }
    var baseUrl by remember { mutableStateOf(base.baseUrl) }
    var anthropicVersion by remember { mutableStateOf(base.anthropicVersion) }
    var modelsText by remember { mutableStateOf(base.models.joinToString("\n")) }
    val keys = remember { mutableStateListOf<KeyConfig>().apply { addAll(base.keys) } }

    var showKeyEditor by remember { mutableStateOf(false) }
    var editingKey by remember { mutableStateOf<KeyConfig?>(null) }
    var editingKeyIndex by remember { mutableStateOf(-1) }
    val testResults = remember { mutableStateMapOf<String, KeyTestResult>() }
    val testing = remember { mutableStateMapOf<String, Boolean>() }
    var fetching by remember { mutableStateOf(false) }
    var fetchMsg by remember { mutableStateOf<String?>(null) }

    fun draftProvider(): ProviderConfig = ProviderConfig(
        id = base.id,
        name = name.trim().ifBlank { "未命名渠道" },
        protocol = protocol,
        baseUrl = baseUrl.trim(),
        keys = keys.toList(),
        models = modelsText.lines().map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
        enabled = base.enabled,
        anthropicVersion = anthropicVersion.trim().ifBlank { "2023-06-01" },
    )

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = colors.surface,
            tonalElevation = 6.dp,
            modifier = Modifier.fillMaxWidth().fillMaxHeight(0.92f),
        ) {
            Column(Modifier.padding(18.dp)) {
                Text(
                    if (initial == null) "添加渠道" else "编辑渠道",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = colors.onSurface,
                )
                Spacer(Modifier.height(8.dp))
                Column(
                    Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    // 快速预设
                    Text("快速预设", fontSize = 12.sp, color = colors.onSurfaceVariant)
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        PROVIDER_PRESETS.forEach { p ->
                            EditorChip(p.name) {
                                name = p.name
                                protocol = p.protocol
                                baseUrl = p.baseUrl
                            }
                        }
                    }

                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("渠道名称", fontSize = 12.sp) },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                    )

                    Text("协议", fontSize = 12.sp, color = colors.onSurfaceVariant)
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        ProtocolType.values().forEach { pt ->
                            EditorChip(pt.label, selected = protocol == pt) { protocol = pt }
                        }
                    }

                    OutlinedTextField(
                        value = baseUrl,
                        onValueChange = { baseUrl = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Base URL", fontSize = 12.sp) },
                        placeholder = { Text("https://…/v1", fontSize = 12.sp) },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                    )

                    if (protocol == ProtocolType.ANTHROPIC) {
                        OutlinedTextField(
                            value = anthropicVersion,
                            onValueChange = { anthropicVersion = it },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("anthropic-version", fontSize = 12.sp) },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                        )
                    }

                    OutlinedTextField(
                        value = modelsText,
                        onValueChange = { modelsText = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("模型列表（每行一个精确模型 ID，可留空）", fontSize = 12.sp) },
                        minLines = 2,
                        maxLines = 5,
                        shape = RoundedCornerShape(14.dp),
                    )

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Button(
                            onClick = {
                                val key = keys.firstOrNull { it.enabled && it.apiKey.isNotBlank() }
                                if (baseUrl.isBlank()) {
                                    fetchMsg = "请先填写 Base URL"
                                } else if (key == null) {
                                    fetchMsg = "请先添加一把已启用的 API Key"
                                } else {
                                    fetching = true
                                    fetchMsg = null
                                    scope.launch {
                                        val res = controller.engine.fetchModels(draftProvider(), key, controller.catalog)
                                        fetching = false
                                        fetchMsg = res.fold(
                                            { "成功：${it.size} 个模型已缓存" },
                                            { "失败：${it.message}" },
                                        )
                                        if (res.isSuccess) controller.tick()
                                    }
                                }
                            },
                            enabled = !fetching,
                            shape = RoundedCornerShape(50),
                        ) {
                            Text(if (fetching) "拉取中…" else "拉取模型列表", fontSize = 12.5.sp)
                        }
                        if (fetchMsg != null) {
                            Spacer(Modifier.width(8.dp))
                            Text(
                                fetchMsg ?: "",
                                fontSize = 11.sp,
                                lineHeight = 15.sp,
                                color = colors.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }

                    // API Key 列表
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "API Key（${keys.size}）",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = {
                            editingKey = null
                            editingKeyIndex = -1
                            showKeyEditor = true
                        }) { Text("+ 添加密钥", fontSize = 12.sp) }
                    }
                    if (keys.isEmpty()) {
                        Text(
                            "还没有密钥。每把 Key 在调度器里是独立桶，可填多把实现池化轮询与故障转移。",
                            fontSize = 11.5.sp,
                            lineHeight = 16.sp,
                            color = colors.onSurfaceVariant,
                        )
                    }
                    keys.forEachIndexed { idx, k ->
                        val testingNow = testing[k.id] == true
                        val result = testResults[k.id]
                        Column(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                                .background(colors.surfaceContainerHigh.copy(alpha = 0.6f))
                                .padding(10.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        k.label.ifBlank { "Key-${k.id.takeLast(4)}" },
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = colors.onSurface,
                                    )
                                    Text(
                                        "${maskKey(k.apiKey)} · 权重 ${k.weight} · 阈值 ${if (k.switchThreshold > 0) "${k.switchThreshold} RPM" else "默认"} · ${k.modelType}",
                                        fontSize = 10.5.sp,
                                        color = colors.onSurfaceVariant,
                                    )
                                }
                                Switch(checked = k.enabled, onCheckedChange = { keys[idx] = k.copy(enabled = it) })
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                TextButton(
                                    onClick = {
                                        testing[k.id] = true
                                        scope.launch {
                                            val r = controller.engine.testKey(draftProvider(), k)
                                            testing[k.id] = false
                                            testResults[k.id] = r
                                        }
                                    },
                                    enabled = !testingNow && baseUrl.isNotBlank() && k.apiKey.isNotBlank(),
                                ) { Text(if (testingNow) "测试中…" else "测试", fontSize = 12.sp) }
                                TextButton(onClick = {
                                    editingKey = k
                                    editingKeyIndex = idx
                                    showKeyEditor = true
                                }) { Text("编辑", fontSize = 12.sp) }
                                TextButton(onClick = { keys.removeAt(idx) }) {
                                    Text("删除", fontSize = 12.sp, color = colors.error)
                                }
                                if (result != null) {
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        (if (result.success) "✓ " else "✕ ") + result.message,
                                        fontSize = 10.5.sp,
                                        lineHeight = 14.sp,
                                        color = if (result.success) AppColors.Emerald else colors.error,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) { Text("取消") }
                    Spacer(Modifier.width(6.dp))
                    Button(
                        onClick = { onSave(draftProvider()) },
                        enabled = baseUrl.isNotBlank(),
                    ) { Text("保存渠道") }
                }
            }
        }
    }

    if (showKeyEditor) {
        KeyEditorDialog(
            initial = editingKey,
            onDismiss = { showKeyEditor = false },
            onSave = { k ->
                if (editingKeyIndex in keys.indices) keys[editingKeyIndex] = k else keys.add(k)
                showKeyEditor = false
            },
        )
    }
}

@Composable
private fun KeyEditorDialog(
    initial: KeyConfig?,
    onDismiss: () -> Unit,
    onSave: (KeyConfig) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var label by remember { mutableStateOf(initial?.label ?: "") }
    var apiKey by remember { mutableStateOf(initial?.apiKey ?: "") }
    var weight by remember { mutableStateOf((initial?.weight ?: 1.0f).toString()) }
    var threshold by remember { mutableStateOf((initial?.switchThreshold ?: 0).toString()) }
    var modelType by remember { mutableStateOf(initial?.modelType ?: "any") }
    var enabled by remember { mutableStateOf(initial?.enabled ?: true) }
    val weightVal = weight.toFloatOrNull()
    val thresholdVal = threshold.toIntOrNull()

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = colors.surface,
            tonalElevation = 6.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    if (initial == null) "添加 API Key" else "编辑 API Key",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = colors.onSurface,
                )
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("备注名（可选）", fontSize = 12.sp) },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                )
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("API Key", fontSize = 12.sp) },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = weight,
                        onValueChange = { weight = it },
                        modifier = Modifier.weight(1f),
                        label = { Text("权重", fontSize = 11.sp) },
                        singleLine = true,
                        isError = weightVal == null || weightVal <= 0f,
                        shape = RoundedCornerShape(14.dp),
                    )
                    OutlinedTextField(
                        value = threshold,
                        onValueChange = { threshold = it },
                        modifier = Modifier.weight(1f),
                        label = { Text("RPM 阈值(0=默认)", fontSize = 10.sp) },
                        singleLine = true,
                        isError = thresholdVal == null || thresholdVal < 0,
                        shape = RoundedCornerShape(14.dp),
                    )
                }
                Text("模型类型", fontSize = 12.sp, color = colors.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("any" to "通用", "chat" to "对话", "image" to "图像", "video" to "视频").forEach { (v, l) ->
                        EditorChip(l, selected = modelType == v) { modelType = v }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "启用这把 Key",
                        fontSize = 13.sp,
                        color = colors.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    Switch(checked = enabled, onCheckedChange = { enabled = it })
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) { Text("取消") }
                    Spacer(Modifier.width(6.dp))
                    Button(
                        onClick = {
                            onSave(
                                KeyConfig(
                                    id = initial?.id ?: newId("key"),
                                    label = label.trim(),
                                    apiKey = apiKey.trim(),
                                    weight = weightVal ?: 1f,
                                    switchThreshold = thresholdVal ?: 0,
                                    modelType = modelType,
                                    enabled = enabled,
                                )
                            )
                        },
                        enabled = apiKey.isNotBlank() && weightVal != null && weightVal > 0f &&
                            thresholdVal != null && thresholdVal >= 0,
                    ) { Text("保存 Key") }
                }
            }
        }
    }
}

private fun maskKey(key: String): String {
    val k = key.trim()
    if (k.isEmpty()) return "（空）"
    return if (k.length <= 10) "••••••" else "${k.take(5)}••••${k.takeLast(4)}"
}