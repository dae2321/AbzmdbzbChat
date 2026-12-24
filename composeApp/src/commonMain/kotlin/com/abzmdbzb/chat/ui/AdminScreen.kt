@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.abzmdbzb.chat.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.abzmdbzb.chat.AppController
import com.abzmdbzb.chat.core.agent.InstructionsLoader
import com.abzmdbzb.chat.core.model.AgentAccessMode
import com.abzmdbzb.chat.core.model.ProtocolType
import com.abzmdbzb.chat.core.model.ProviderConfig
import com.abzmdbzb.chat.core.scheduler.AlgorithmInfo
import com.abzmdbzb.chat.core.scheduler.BucketSnapshot
import com.abzmdbzb.chat.core.scheduler.DispatchLogEntry
import com.abzmdbzb.chat.core.scheduler.KeyRef
import com.abzmdbzb.chat.core.scheduler.SchedulerOverview
import com.abzmdbzb.chat.core.scheduler.asScore
import com.abzmdbzb.chat.core.store.defaultWorkspaceDir
import com.abzmdbzb.chat.core.store.isDesktopPlatform
import com.abzmdbzb.chat.core.store.nowMillis
import com.abzmdbzb.chat.ui.theme.AppColors
import kotlinx.coroutines.delay

@Composable
fun AdminScreen(controller: AppController) {
    PlatformBackHandler(enabled = true) { controller.adminOpen = false }

    LaunchedEffect(Unit) {
        while (true) {
            val refs = controller.engine.allKeyRefs(controller.config)
            controller.engine.scheduler.tick(refs)
            controller.tick()
            delay(1500)
        }
    }

    val colors = MaterialTheme.colorScheme
    val refs = controller.engine.allKeyRefs(controller.config)
    val tick = controller.ticker
    val now = nowMillis()
    val overview = remember(tick, controller.config) { controller.engine.scheduler.overview(refs, now) }
    val buckets = remember(tick, controller.config) { controller.engine.scheduler.snapshotBuckets(refs, now) }
    val logs = remember(tick) { controller.engine.scheduler.recentLogs(120) }

    val baseTabs = listOf(
        "overview" to "总览",
        "providers" to "渠道",
        "keys" to "密钥池",
        "algorithms" to "算法",
        "logs" to "日志",
        "settings" to "设置",
    )
    val pluginTabs = controller.adminTabs()
    val allTabs = baseTabs + pluginTabs.mapIndexed { i, t -> "plugin:$i" to t.title }

    if (isDesktopPlatform) {
        DesktopAdminScreen(controller, refs, overview, buckets, logs, allTabs)
        return
    }

    var tab by remember { mutableStateOf("overview") }
    Box(Modifier.fillMaxSize().background(colors.background)) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { controller.adminOpen = false }) {
                    Icon(AppIcons.Back, contentDescription = "返回", tint = colors.onSurface)
                }
                Column(Modifier.weight(1f)) {
                    Text("网关后台", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = colors.onSurface)
                    Text(
                        "内置调度 · 16 算法 · ${refs.size} 个密钥",
                        fontSize = 11.sp,
                        color = colors.onSurfaceVariant,
                    )
                }
                IconButton(onClick = {
                    controller.engine.scheduler.tick(refs)
                    controller.tick()
                }) {
                    Icon(AppIcons.Refresh, contentDescription = "刷新", tint = colors.onSurface)
                }
            }
            val safeTab = if (allTabs.any { it.first == tab }) tab else allTabs.first().first
            val selectedIndex = allTabs.indexOfFirst { it.first == safeTab }.coerceAtLeast(0)
            ScrollableTabRow(
                selectedTabIndex = selectedIndex,
                edgePadding = 12.dp,
                containerColor = Color.Transparent,
                contentColor = colors.primary,
                divider = {},
            ) {
                allTabs.forEach { (id, title) ->
                    Tab(
                        selected = safeTab == id,
                        onClick = { tab = id },
                        text = {
                            Text(
                                title,
                                fontSize = 13.sp,
                                fontWeight = if (safeTab == id) FontWeight.SemiBold else FontWeight.Normal,
                            )
                        },
                        selectedContentColor = colors.primary,
                        unselectedContentColor = colors.onSurfaceVariant,
                    )
                }
            }
            Box(Modifier.weight(1f)) {
                AdminTabContent(safeTab, pluginTabs, controller, overview, buckets, logs)
            }
        }
    }
}

/** 桌面后台：左侧纵向导航 + 右侧宽幅内容区，与手机端 Tab 横向滚动布局区分。 */
@Composable
private fun DesktopAdminScreen(
    controller: AppController,
    refs: List<KeyRef>,
    overview: SchedulerOverview,
    buckets: List<BucketSnapshot>,
    logs: List<DispatchLogEntry>,
    baseTabs: List<Pair<String, String>>,
) {
    val colors = MaterialTheme.colorScheme
    var tab by remember { mutableStateOf("overview") }
    val pluginTabs = controller.adminTabs()
    // 桌面端追加 Agent 能力页：MCP 与 Skill
    val allTabs = baseTabs + listOf("mcp" to "MCP", "skills" to "Skill") +
        pluginTabs.mapIndexed { i, t -> "plugin:$i" to t.title }
    val safeTab = if (allTabs.any { it.first == tab }) tab else allTabs.first().first
    Row(Modifier.fillMaxSize().background(colors.background)) {
        Column(
            Modifier.width(232.dp).fillMaxHeight().background(colors.surfaceContainerLow)
                .padding(horizontal = 12.dp),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { controller.adminOpen = false }, modifier = Modifier.size(34.dp)) {
                    Icon(AppIcons.Back, contentDescription = "返回对话", tint = colors.onSurface)
                }
                Spacer(Modifier.width(4.dp))
                Text("网关后台", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = colors.onSurface)
            }
            Text(
                "内置调度 · 16 算法 · ${refs.size} 个密钥",
                fontSize = 10.5.sp,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(start = 6.dp, bottom = 12.dp),
            )
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                allTabs.forEach { (id, title) ->
                    val active = safeTab == id
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                            .background(if (active) colors.primaryContainer.copy(alpha = 0.75f) else Color.Transparent)
                            .clickable { tab = id }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier.size(5.dp).clip(CircleShape)
                                .background(if (active) colors.primary else colors.outline),
                        )
                        Spacer(Modifier.width(9.dp))
                        Text(
                            title,
                            fontSize = 13.sp,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (active) colors.primary else colors.onSurface,
                        )
                    }
                }
            }
            Row(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable {
                        controller.engine.scheduler.tick(refs)
                        controller.tick()
                    }
                    .padding(horizontal = 10.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(AppIcons.Refresh, null, Modifier.size(17.dp), tint = colors.onSurfaceVariant)
                Spacer(Modifier.width(9.dp))
                Text("刷新数据", fontSize = 12.5.sp, color = colors.onSurfaceVariant)
            }
            Spacer(Modifier.height(8.dp))
        }
        Box(Modifier.width(1.dp).fillMaxHeight().background(colors.outlineVariant))
        Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.TopCenter) {
            Box(Modifier.widthIn(max = 1040.dp).fillMaxSize()) {
                AdminTabContent(safeTab, pluginTabs, controller, overview, buckets, logs)
            }
        }
    }
}

@Composable
private fun AdminTabContent(
    tabId: String,
    pluginTabs: List<AdminTabEntry>,
    controller: AppController,
    overview: SchedulerOverview,
    buckets: List<BucketSnapshot>,
    logs: List<DispatchLogEntry>,
) {
    when (tabId) {
        "overview" -> OverviewTab(controller, overview, buckets)
        "providers" -> ProvidersTab(controller)
        "keys" -> KeyPoolTab(controller, buckets, controller.engine.allKeyRefs(controller.config))
        "algorithms" -> AlgorithmsTab(overview.algorithms)
        "logs" -> LogsTab(logs)
        "settings" -> SettingsTab(controller)
        "mcp" -> McpTab(controller)
        "skills" -> SkillsTab(controller)
        else -> if (tabId.startsWith("plugin:")) {
            val index = tabId.removePrefix("plugin:").toIntOrNull() ?: -1
            pluginTabs.getOrNull(index)?.content?.invoke(controller)
        }
    }
}

@Composable
private fun OverviewTab(
    controller: AppController,
    overview: SchedulerOverview,
    buckets: List<BucketSnapshot>,
) {
    val colors = MaterialTheme.colorScheme
    val models = controller.availableModels()
    val successRate = if (overview.totalRequests == 0) "—" else {
        (overview.totalSuccess.toDouble() / overview.totalRequests * 100.0).asScore() + "%"
    }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (overview.degradedMode) {
            item {
                InfoBanner("全局降级模式：健康密钥不足，自愈引擎已接管保护", AppColors.Amber)
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MetricCard(
                    "总请求", "${overview.totalRequests}",
                    "成功 ${overview.totalSuccess} / 失败 ${overview.totalFailures}",
                    Modifier.weight(1f), AppColors.Sky,
                )
                MetricCard(
                    "成功率", successRate,
                    "重试 ${overview.totalRetries} 次",
                    Modifier.weight(1f), AppColors.Emerald,
                )
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MetricCard(
                    "健康密钥", "${overview.healthyKeys}/${overview.totalKeys}",
                    "活跃桶 ${overview.activeBuckets}",
                    Modifier.weight(1f), AppColors.Violet,
                )
                MetricCard(
                    "流式续传", "${overview.totalResumes}",
                    "冷却 ${overview.totalCooldownsTriggered} · 隔离 ${overview.totalIsolationsTriggered}",
                    Modifier.weight(1f), AppColors.Cyan,
                )
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MetricCard(
                    "自愈动作", "${overview.totalHealActions}",
                    if (overview.degradedMode) "降级模式中" else "运行正常",
                    Modifier.weight(1f), AppColors.Amber,
                )
                MetricCard(
                    "可用模型", "${models.size}",
                    "启用渠道 ${controller.config.providers.count { it.enabled }}/${controller.config.providers.size}",
                    Modifier.weight(1f), AppColors.Indigo,
                )
            }
        }
        item {
            Text(
                "密钥桶实时状态",
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurface,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        if (buckets.isEmpty()) {
            item {
                EmptyCard("还没有请求记录。配置渠道后到对话页发一条消息，这里会实时显示每个密钥的 RPM、健康分、冷却与预热状态。")
            }
        } else {
            items(
                buckets.sortedBy { it.healthScore }.take(6),
                key = { it.providerId + "|" + it.keyId + "|" + it.model },
            ) { b -> BucketCard(controller, b) }
        }
        item { Spacer(Modifier.height(10.dp)) }
    }
}

@Composable
private fun MetricCard(
    title: String,
    value: String,
    sub: String,
    modifier: Modifier = Modifier,
    accent: Color,
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier.clip(shape)
            .background(colors.surfaceContainerHigh.copy(alpha = 0.72f))
            .border(1.dp, colors.outline.copy(alpha = 0.7f), shape)
            .padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(accent))
            Spacer(Modifier.width(6.dp))
            Text(title, fontSize = 11.5.sp, color = colors.onSurfaceVariant)
        }
        Spacer(Modifier.height(7.dp))
        Text(value, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = colors.onSurface)
        Spacer(Modifier.height(2.dp))
        Text(
            sub,
            fontSize = 10.5.sp,
            color = colors.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun InfoBanner(text: String, color: Color) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(color.copy(alpha = 0.14f))
            .border(1.dp, color.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(AppIcons.Bolt, null, Modifier.size(15.dp), tint = color)
        Spacer(Modifier.width(8.dp))
        Text(text, fontSize = 12.5.sp, color = colors.onSurface)
    }
}

@Composable
private fun EmptyCard(text: String) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(18.dp)
    Text(
        text,
        fontSize = 12.5.sp,
        lineHeight = 19.sp,
        color = colors.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().clip(shape)
            .background(colors.surfaceContainerHigh.copy(alpha = 0.5f))
            .border(1.dp, colors.outline.copy(alpha = 0.6f), shape)
            .padding(16.dp),
    )
}

@Composable
private fun ProvidersTab(controller: AppController) {
    val colors = MaterialTheme.colorScheme
    var showEditor by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<ProviderConfig?>(null) }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("上游渠道", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
                    Text(
                        "支持 OpenAI 兼容 / Anthropic / Gemini / Ollama 四种协议",
                        fontSize = 11.sp,
                        color = colors.onSurfaceVariant,
                    )
                }
                Button(
                    onClick = {
                        editing = null
                        showEditor = true
                    },
                    shape = RoundedCornerShape(50),
                ) {
                    Icon(AppIcons.Add, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("添加渠道")
                }
            }
        }
        if (controller.config.providers.isEmpty()) {
            item {
                EmptyCard(
                    "还没有渠道。点「添加渠道」可从 NVIDIA NIM / OpenAI 兼容 / Anthropic / Gemini / Ollama 预设开始，" +
                        "填入 API Key 后一键拉取模型。"
                )
            }
        }
        items(controller.config.providers, key = { it.id }) { p ->
            ProviderCard(
                provider = p,
                cachedModels = controller.catalog.modelsFor(p.id),
                onEdit = {
                    editing = p
                    showEditor = true
                },
                onToggle = { controller.saveProvider(p.copy(enabled = !p.enabled)) },
                onDelete = { controller.deleteProvider(p.id) },
            )
        }
        item { Spacer(Modifier.height(12.dp)) }
    }

    if (showEditor) {
        ProviderEditorDialog(
            initial = editing,
            controller = controller,
            onDismiss = { showEditor = false },
            onSave = {
                controller.saveProvider(it)
                showEditor = false
                controller.tick()
            },
        )
    }
}

@Composable
private fun ProviderCard(
    provider: ProviderConfig,
    cachedModels: List<String>,
    onEdit: () -> Unit,
    onToggle: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(18.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape)
            .background(colors.surfaceContainerHigh.copy(alpha = 0.7f))
            .border(1.dp, colors.outline.copy(alpha = 0.7f), shape)
            .padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    provider.name.ifBlank { "未命名渠道" },
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface,
                )
                Text(
                    provider.baseUrl.ifBlank { "（未填写 Base URL）" },
                    fontSize = 11.sp,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Switch(checked = provider.enabled, onCheckedChange = { onToggle() })
        }
        Spacer(Modifier.height(8.dp))
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StateChip(provider.protocol.label, AppColors.Sky)
            StateChip("密钥 ${provider.keys.count { it.enabled }}/${provider.keys.size}", AppColors.Violet)
            StateChip("模型 ${(provider.models + cachedModels).distinct().size}", AppColors.Emerald)
            StateChip("用量 ${provider.models.size} 手填 / ${cachedModels.size} 缓存", AppColors.Cyan)
        }
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onEdit, contentPadding = PaddingValues(horizontal = 4.dp)) {
                Icon(AppIcons.Edit, null, Modifier.size(14.dp), tint = colors.primary)
                Spacer(Modifier.width(4.dp))
                Text("编辑", fontSize = 12.sp)
            }
            TextButton(onClick = onDelete, contentPadding = PaddingValues(horizontal = 4.dp)) {
                Icon(AppIcons.Delete, null, Modifier.size(14.dp), tint = colors.error)
                Spacer(Modifier.width(4.dp))
                Text("删除", fontSize = 12.sp, color = colors.error)
            }
        }
    }
}

@Composable
private fun KeyPoolTab(
    controller: AppController,
    buckets: List<BucketSnapshot>,
    refs: List<KeyRef>,
) {
    val colors = MaterialTheme.colorScheme
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("密钥池状态", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
                    Text(
                        "${buckets.size} 个活跃桶 · 每 1.5 秒刷新",
                        fontSize = 11.sp,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
        }
        if (refs.isEmpty()) {
            item { EmptyCard("尚未启用任何密钥：请先到「渠道」添加渠道和 API Key。") }
        }
        items(
            buckets.sortedBy { it.healthScore },
            key = { it.providerId + "|" + it.keyId + "|" + it.model },
        ) { b -> BucketCard(controller, b) }
        if (refs.isNotEmpty() && buckets.isEmpty()) {
            item {
                EmptyCard("密钥已就绪（${refs.size} 把），尚未发起请求。发一条消息后这里会显示每个桶的实时调度数据。")
            }
        }
        if (refs.isNotEmpty()) {
            item {
                Text(
                    "全部已启用密钥",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
            items(refs, key = { it.providerId + "|" + it.keyId }) { ref ->
                val deactivated = controller.engine.scheduler.autoDeactivatedReason(ref.keyId)
                val shape = RoundedCornerShape(14.dp)
                Row(
                    Modifier.fillMaxWidth().clip(shape)
                        .background(colors.surfaceContainerHigh.copy(alpha = 0.5f))
                        .border(1.dp, colors.outline.copy(alpha = 0.6f), shape)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(ref.label, fontSize = 13.sp, color = colors.onSurface, fontWeight = FontWeight.Medium)
                        Text(
                            "${ref.providerName.ifBlank { ref.providerId }} · 权重 ${ref.weight} · 阈值 ${if (ref.switchThreshold > 0) "${ref.switchThreshold} RPM" else "默认"} · ${ref.modelType}",
                            fontSize = 10.5.sp,
                            color = colors.onSurfaceVariant,
                        )
                        if (deactivated != null) {
                            Text(deactivated, fontSize = 10.5.sp, color = colors.error)
                        }
                    }
                    if (deactivated != null) {
                        TextButton(onClick = {
                            controller.engine.scheduler.activateKey(ref.keyId)
                            controller.tick()
                        }) { Text("重新启用", fontSize = 12.sp) }
                    }
                }
            }
        }
        item { Spacer(Modifier.height(12.dp)) }
    }
}

@Composable
private fun BucketCard(controller: AppController, b: BucketSnapshot) {
    val colors = MaterialTheme.colorScheme
    val healthColor = when {
        b.healthScore >= 80 -> AppColors.Emerald
        b.healthScore >= 50 -> AppColors.Amber
        else -> AppColors.Rose
    }
    val shape = RoundedCornerShape(18.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape)
            .background(colors.surfaceContainerHigh.copy(alpha = 0.7f))
            .border(1.dp, colors.outline.copy(alpha = 0.7f), shape)
            .padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    "${b.keyLabel} · ${b.model}",
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    b.providerName.ifBlank { b.providerId },
                    fontSize = 11.sp,
                    color = colors.onSurfaceVariant,
                )
            }
            Text("健康 ${b.healthScore.asScore()}", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = healthColor)
        }
        Spacer(Modifier.height(8.dp))
        // 健康度进度条（自绘，避免不同 Material3 版本 API 差异）
        Box(
            Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(50))
                .background(colors.outline.copy(alpha = 0.45f)),
        ) {
            Box(
                Modifier.fillMaxWidth((b.healthScore / 100.0).toFloat().coerceIn(0f, 1f))
                    .height(6.dp).clip(RoundedCornerShape(50)).background(healthColor),
            )
        }
        Spacer(Modifier.height(9.dp))
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            StateChip("RPM ${b.rpm}/${b.threshold}", if (b.softBusy) AppColors.Amber else AppColors.Sky)
            StateChip("成功率 ${b.successRate.asScore()}%", AppColors.Emerald)
            StateChip("在途 ${b.inflight}", AppColors.Indigo)
            StateChip("预热 ${b.warmupProgress}/30", AppColors.Cyan)
            if (b.p95Rt > 0) StateChip("P95 ${b.p95Rt.asScore()}s", AppColors.Violet)
            if (b.cooldownRemainingMs > 0) StateChip("冷却 ${fmtRemain(b.cooldownRemainingMs)}", AppColors.Amber)
            if (b.isolationRemainingMs > 0) StateChip("隔离 ${fmtRemain(b.isolationRemainingMs)}", AppColors.Rose)
            if (b.predictedBusy) StateChip("预判繁忙", AppColors.Amber)
            if (b.molting) StateChip("脱壳中", AppColors.Violet)
            if (b.healAction != null) StateChip("自愈·${b.healAction}", AppColors.Rose)
            if (b.autoDeactivated) StateChip("自动停用", AppColors.Rose)
        }
        if (b.totalRequests > 0) {
            Spacer(Modifier.height(8.dp))
            Text(
                "请求 ${b.totalRequests} · 成功 ${b.totalSuccess} · 失败 ${b.totalFailures} · 429×${b.consecutive429} · 5xx×${b.consecutive5xx} · 403×${b.consecutive403} · 404×${b.consecutive404}",
                fontSize = 10.5.sp,
                color = colors.onSurfaceVariant,
            )
        }
        if (b.cooldownRemainingMs > 0 || b.isolationRemainingMs > 0 || b.autoDeactivated || b.healAction != null) {
            Spacer(Modifier.height(2.dp))
            TextButton(
                onClick = {
                    controller.engine.scheduler.unfreezeBucket(b.providerId, b.keyId, b.model)
                    controller.tick()
                },
                contentPadding = PaddingValues(horizontal = 2.dp, vertical = 2.dp),
            ) {
                Text("手动解冻 / 恢复", fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun StateChip(text: String, color: Color) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier.clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.14f))
            .border(1.dp, color.copy(alpha = 0.35f), RoundedCornerShape(50))
            .padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        Text(text, fontSize = 10.5.sp, color = colors.onSurface, maxLines = 1)
    }
}

private fun fmtRemain(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(1)
    return if (s < 60) "${s}s" else "${s / 60}m${s % 60}s"
}

@Composable
private fun AlgorithmsTab(algorithms: List<AlgorithmInfo>) {
    val colors = MaterialTheme.colorScheme
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Text(
                "16 算法互锁调度（SurgeScheduler Kotlin 移植）",
                fontSize = 13.sp,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 4.dp),
            )
        }
        items(algorithms, key = { it.index }) { algo ->
            val shape = RoundedCornerShape(16.dp)
            Row(
                Modifier.fillMaxWidth().clip(shape)
                    .background(colors.surfaceContainerHigh.copy(alpha = 0.65f))
                    .border(1.dp, colors.outline.copy(alpha = 0.65f), shape)
                    .padding(12.dp),
            ) {
                Box(
                    Modifier.size(28.dp).clip(CircleShape)
                        .background(colors.primary.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        algo.index.toString().padStart(2, '0'),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = colors.primary,
                        fontFamily = FontFamily.Monospace,
                    )
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            algo.name,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.onSurface,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Spacer(Modifier.width(6.dp))
                        StateChip(algo.category, AppColors.Sky)
                    }
                    Spacer(Modifier.height(3.dp))
                    Text(algo.description, fontSize = 11.5.sp, lineHeight = 16.5.sp, color = colors.onSurfaceVariant)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        algo.metric,
                        fontSize = 10.5.sp,
                        color = colors.primary.copy(alpha = 0.85f),
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }
        item { Spacer(Modifier.height(12.dp)) }
    }
}

@Composable
private fun LogsTab(logs: List<DispatchLogEntry>) {
    val colors = MaterialTheme.colorScheme
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        item {
            Text(
                "最近 ${logs.size} 条调度日志",
                fontSize = 13.sp,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 2.dp),
            )
        }
        if (logs.isEmpty()) {
            item { EmptyCard("暂无日志。发起对话后，选 key、冷却、重试、续传、自愈动作都会记录在这里。") }
        }
        items(logs, key = { it.time.toString() + "|" + it.message.hashCode() }) { log ->
            val levelColor = when (log.level) {
                "ERROR" -> AppColors.Rose
                "WARN" -> AppColors.Amber
                else -> AppColors.Sky
            }
            val shape = RoundedCornerShape(12.dp)
            Column(
                Modifier.fillMaxWidth().clip(shape)
                    .background(colors.surfaceContainerHigh.copy(alpha = 0.5f))
                    .border(1.dp, colors.outline.copy(alpha = 0.55f), shape)
                    .padding(horizontal = 11.dp, vertical = 8.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        log.level,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = levelColor,
                        fontFamily = FontFamily.Monospace,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        relativeTime(log.time),
                        fontSize = 10.sp,
                        color = colors.onSurfaceVariant,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        log.keyLabel,
                        fontSize = 10.5.sp,
                        color = colors.onSurfaceVariant,
                        fontFamily = FontFamily.Monospace,
                    )
                }
                Spacer(Modifier.height(2.dp))
                Text(log.message, fontSize = 11.5.sp, lineHeight = 16.sp, color = colors.onSurface)
            }
        }
        item { Spacer(Modifier.height(12.dp)) }
    }
}

@Composable
private fun SettingsTab(controller: AppController) {
    val colors = MaterialTheme.colorScheme
    val settings = controller.config.settings
    var prompt by remember(settings.systemPrompt) { mutableStateOf(settings.systemPrompt) }
    var showBackup by remember { mutableStateOf(false) }
    var showImport by remember { mutableStateOf(false) }
    var workspace by remember(settings.workspaceDir) { mutableStateOf(settings.workspaceDir) }
    var workspaceMsg by remember(controller.activeWorkspaceId()) { mutableStateOf<String?>(null) }
    val instructionFiles = remember(settings.workspaceDir, controller.ticker) {
        InstructionsLoader.load(controller.effectiveWorkspaceDir()).files
    }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            SettingCard("外观") {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("dark" to "深色", "light" to "浅色", "system" to "跟随系统").forEach { (value, label) ->
                        EditorChip(label, selected = settings.themeMode == value) {
                            controller.updateSettings(settings.copy(themeMode = value))
                        }
                    }
                }
            }
        }
        item {
            SettingCard("Agent 模式") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("工具调用（多步 Agent）", fontSize = 13.5.sp, color = colors.onSurface)
                        Text(
                            "模型可自主调用工具多步完成任务。桌面端提供文件读写、修改、终端命令、网页抓取、内置浏览器、电脑操控（截屏 / 鼠标 / 键盘 / 窗口 / 启动应用）与 MCP / Skill 工具；" +
                                "哪些操作需要弹窗确认由下方「权限模式」决定。",
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            color = colors.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Switch(
                        checked = settings.agentEnabled,
                        onCheckedChange = { controller.updateSettings(settings.copy(agentEnabled = it)) },
                    )
                }
                Spacer(Modifier.height(10.dp))
                Text("权限模式", fontSize = 12.sp, color = colors.onSurfaceVariant)
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AgentAccessMode.values().forEach { mode ->
                        EditorChip(mode.label, selected = settings.agentAccessMode == mode) {
                            controller.updateSettings(settings.copy(agentAccessMode = mode))
                        }
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    settings.agentAccessMode.description,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    color = colors.onSurfaceVariant,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "对齐 Codex 的三档权限：只读模式仅向模型提供只读工具；询问模式对写文件、改文件、执行命令、电脑操控（鼠标 / 键盘 / 窗口 / 打开应用）、浏览器点击输入与未标注只读的 MCP 工具逐次确认；自动模式全部放行。",
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    color = colors.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                Text("项目指令（AGENTS.md / CLAUDE.md）", fontSize = 12.sp, color = colors.onSurfaceVariant)
                Spacer(Modifier.height(4.dp))
                Text(
                    "自动读取全局 ${InstructionsLoader.globalPath()}，以及工作目录所在 Git 仓库从根到工作目录每一层的 AGENTS.override.md > AGENTS.md > CLAUDE.md，并注入 Agent 系统提示词。",
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    color = colors.onSurfaceVariant,
                )
                Spacer(Modifier.height(4.dp))
                if (instructionFiles.isEmpty()) {
                    Text("当前未发现项目指令文件。", fontSize = 11.sp, color = colors.onSurfaceVariant)
                } else {
                    instructionFiles.forEach { f ->
                        Text(
                            "· ${f.path}",
                            fontSize = 10.5.sp,
                            lineHeight = 15.sp,
                            color = colors.primary,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text("当前工作区目录（${controller.activeWorkspace().name}）", fontSize = 12.sp, color = colors.onSurfaceVariant)
                Spacer(Modifier.height(4.dp))
                OutlinedTextField(
                    value = workspace,
                    onValueChange = {
                        workspace = it
                        workspaceMsg = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text(defaultWorkspaceDir(), fontSize = 12.sp) },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "工具的相对路径基于此目录；留空恢复默认目录：${defaultWorkspaceDir()}",
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    color = colors.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(
                        onClick = {
                            controller.updateActiveWorkspacePath(workspace)
                            workspaceMsg = "已保存，当前工作目录：${controller.effectiveWorkspaceDir()}"
                        },
                        shape = RoundedCornerShape(50),
                    ) { Text("保存工作目录") }
                    if (workspaceMsg != null) {
                        Spacer(Modifier.width(8.dp))
                        Text(workspaceMsg!!, fontSize = 11.sp, color = colors.primary, modifier = Modifier.weight(1f))
                    }
                }
            }
        }
        item {
            SettingCard("流式续传") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("断流自动续写", fontSize = 13.5.sp, color = colors.onSurface)
                        Text(
                            "流式输出中断且已收到部分内容时，自动带续写指令从断点继续，最多 2 次",
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            color = colors.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Switch(
                        checked = settings.streamResumeEnabled,
                        onCheckedChange = { controller.updateSettings(settings.copy(streamResumeEnabled = it)) },
                    )
                }
            }
        }
        item {
            SettingCard("失败重试") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("最多尝试次数：${settings.maxRetries + 1} 次", fontSize = 13.5.sp, color = colors.onSurface)
                        Text(
                            "每次失败后自动换一把未冷却的 key（同一轮对话内不重复同一桶）",
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            color = colors.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = {
                        if (settings.maxRetries > 0) controller.updateSettings(settings.copy(maxRetries = settings.maxRetries - 1))
                    }) { Text("−", fontSize = 18.sp) }
                    Text("${settings.maxRetries + 1}", fontSize = 14.sp, color = colors.onSurface, fontWeight = FontWeight.SemiBold)
                    TextButton(onClick = {
                        if (settings.maxRetries < 10) controller.updateSettings(settings.copy(maxRetries = settings.maxRetries + 1))
                    }) { Text("+", fontSize = 16.sp) }
                }
            }
        }
        item {
            SettingCard("系统提示词") {
                OutlinedTextField(
                    value = prompt,
                    onValueChange = { prompt = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("例如：你是一个简洁、直接的中文助手。", fontSize = 12.5.sp) },
                    minLines = 3,
                    maxLines = 6,
                    shape = RoundedCornerShape(14.dp),
                )
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = {
                        controller.updateSettings(settings.copy(systemPrompt = prompt))
                        controller.notice = "系统提示词已保存"
                    },
                    shape = RoundedCornerShape(50),
                ) { Text("保存") }
            }
        }
        item {
            SettingCard("上游配置备份与导入") {
                Text(
                    "备份全部上游渠道（名称、协议、Base URL、模型列表、密钥池）为 JSON，可复制到剪贴板或保存为文件；" +
                        "导入支持合并或覆盖。备份包含明文 API Key，请妥善保管。",
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    color = colors.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { showBackup = true }, shape = RoundedCornerShape(50)) {
                        Text("备份上游")
                    }
                    Button(onClick = { showImport = true }, shape = RoundedCornerShape(50)) {
                        Text("导入上游")
                    }
                }
            }
        }
        item {
            SettingCard("调度状态") {
                Text(
                    "清空所有桶的冷却 / 隔离 / 健康度 / 统计与调度日志（渠道与密钥配置不受影响）",
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    color = colors.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = {
                        controller.engine.scheduler.resetAllState()
                        controller.engine.resumeRegistry.clear()
                        controller.tick()
                        controller.notice = "调度状态已重置"
                    },
                    shape = RoundedCornerShape(50),
                ) { Text("重置调度状态") }
            }
        }
        item { Spacer(Modifier.height(12.dp)) }
    }

    if (showBackup) {
        UpstreamBackupDialog(controller) { showBackup = false }
    }
    if (showImport) {
        UpstreamImportDialog(controller) { showImport = false }
    }
}

@Composable
private fun SettingCard(title: String, content: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(18.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape)
            .background(colors.surfaceContainerHigh.copy(alpha = 0.7f))
            .border(1.dp, colors.outline.copy(alpha = 0.7f), shape)
            .padding(14.dp),
    ) {
        Text(title, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
        Spacer(Modifier.height(8.dp))
        content()
    }
}

@Composable
fun EditorChip(label: String, selected: Boolean = false, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier.clip(RoundedCornerShape(50))
            .background(if (selected) colors.primary.copy(alpha = 0.18f) else colors.surfaceContainerHigh.copy(alpha = 0.6f))
            .border(1.dp, if (selected) colors.primary.copy(alpha = 0.7f) else colors.outline.copy(alpha = 0.7f), RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Text(
            label,
            fontSize = 12.sp,
            color = if (selected) colors.primary else colors.onSurface,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        )
    }
}