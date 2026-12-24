@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.abzmdbzb.chat.server

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.abzmdbzb.chat.core.model.ProviderConfig
import com.abzmdbzb.chat.core.scheduler.AlgorithmInfo
import com.abzmdbzb.chat.core.scheduler.BucketSnapshot
import com.abzmdbzb.chat.core.scheduler.DispatchLogEntry
import com.abzmdbzb.chat.core.scheduler.KeyRef
import com.abzmdbzb.chat.core.scheduler.SchedulerOverview
import com.abzmdbzb.chat.core.scheduler.asScore
import com.abzmdbzb.chat.core.store.nowMillis
import com.abzmdbzb.chat.ui.AppIcons
import com.abzmdbzb.chat.ui.BrandLogo
import com.abzmdbzb.chat.ui.ProviderEditorDialog
import com.abzmdbzb.chat.ui.StatusDot
import com.abzmdbzb.chat.ui.StudioBadge
import com.abzmdbzb.chat.ui.StudioButton
import com.abzmdbzb.chat.ui.StudioDivider
import com.abzmdbzb.chat.ui.StudioIconButton
import com.abzmdbzb.chat.ui.StudioNotice
import com.abzmdbzb.chat.ui.StudioPageHeader
import com.abzmdbzb.chat.ui.StudioPanel
import com.abzmdbzb.chat.ui.StudioSegmentedRow
import com.abzmdbzb.chat.ui.StudioTextField
import com.abzmdbzb.chat.ui.StudioToggleRow
import com.abzmdbzb.chat.ui.UpstreamBackupDialog
import com.abzmdbzb.chat.ui.UpstreamImportDialog
import com.abzmdbzb.chat.ui.copyText
import com.abzmdbzb.chat.ui.theme.AppColors
import com.abzmdbzb.chat.ui.theme.appMonoFont
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun GatewayServerScreen(
    controller: ServerController,
    darkTheme: Boolean = true,
    onToggleTheme: (() -> Unit)? = null,
) {
    val initialTab = remember {
        val allowed = setOf("overview", "providers", "keys", "models", "autoroute", "algorithms", "logs", "service")
        System.getenv("ABZ_START_TAB")?.trim()?.lowercase()?.takeIf { it in allowed } ?: "overview"
    }
    var tab by remember { mutableStateOf(initialTab) }
    val colors = MaterialTheme.colorScheme

    LaunchedEffect(Unit) {
        while (true) {
            delay(2000)
            runCatching { controller.engine.scheduler.tick(controller.engine.allKeyRefs(controller.config)) }
            controller.tick()
        }
    }

    Row(Modifier.fillMaxSize().background(colors.background)) {
        ServerNav(controller, tab, onSelect = { tab = it })
        Box(Modifier.width(1.dp).fillMaxHeight().background(colors.outlineVariant))
        Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 1180.dp).fillMaxSize()) {
                ServerHeader(controller, tab, darkTheme, onToggleTheme)
                controller.notice?.let { msg ->
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 28.dp).padding(bottom = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        StudioNotice(msg, modifier = Modifier.weight(1f))
                        Spacer(Modifier.width(4.dp))
                        StudioIconButton(AppIcons.Close, "关闭提示", { controller.notice = null }, size = 28.dp)
                    }
                }
                Box(Modifier.weight(1f)) {
                    when (tab) {
                        "overview" -> ServerOverviewTab(controller)
                        "providers" -> ServerProvidersTab(controller)
                        "keys" -> ServerKeysTab(controller)
                        "models" -> ServerModelStatusTab(controller)
                        "autoroute" -> ServerAutoRouteTab(controller)
                        "algorithms" -> ServerAlgorithmsTab(controller)
                        "logs" -> ServerLogsTab(controller)
                        "service" -> ServerServiceTab(controller)
                        else -> ServerOverviewTab(controller)
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 侧栏 / 顶栏
// ---------------------------------------------------------------------------

private data class NavEntry(val id: String, val label: String, val icon: ImageVector)

private val NAV_GROUPS: List<Pair<String?, List<NavEntry>>> = listOf(
    null to listOf(
        NavEntry("overview", "总览", AppIcons.Spark),
        NavEntry("providers", "上游渠道", AppIcons.Bolt),
        NavEntry("keys", "密钥池", AppIcons.Folder),
    ),
    "模型" to listOf(
        NavEntry("models", "模型状态", AppIcons.Model),
        NavEntry("autoroute", "Auto 路由", AppIcons.Auto),
    ),
    "调度与系统" to listOf(
        NavEntry("algorithms", "调度算法", AppIcons.Tune),
        NavEntry("logs", "运行日志", AppIcons.Terminal),
        NavEntry("service", "服务设置", AppIcons.Settings),
    ),
)

@Composable
private fun ServerNav(controller: ServerController, tab: String, onSelect: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val tick = controller.ticker
    val keyCount = remember(tick, controller.config) { controller.engine.allKeyRefs(controller.config).size }

    Column(Modifier.width(228.dp).fillMaxHeight().background(colors.surfaceContainerLowest).padding(horizontal = 14.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(top = 22.dp, bottom = 18.dp, start = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BrandLogo(size = 30.dp)
            Spacer(Modifier.width(10.dp))
            Column {
                Text("Abzmdbzb", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface, letterSpacing = (-0.2).sp)
                Text("GATEWAY · ARM64", fontSize = 9.5.sp, letterSpacing = 1.4.sp, color = colors.onSurfaceVariant.copy(alpha = 0.75f))
            }
        }
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                .background(colors.surfaceContainerLow)
                .border(1.dp, colors.outlineVariant, RoundedCornerShape(12.dp))
                .padding(horizontal = 12.dp, vertical = 11.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(if (controller.serverRunning) AppColors.Emerald else AppColors.Rose, size = 6.dp)
                Spacer(Modifier.width(6.dp))
                Text(
                    if (controller.serverRunning) "服务运行中" else "服务未启动",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface,
                )
            }
            Spacer(Modifier.height(5.dp))
            Text(
                "${controller.serverSettings.host}:${controller.serverSettings.port} · $keyCount 密钥",
                fontSize = 10.5.sp,
                color = colors.onSurfaceVariant,
                fontFamily = appMonoFont(),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(18.dp))
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            NAV_GROUPS.forEach { (group, entries) ->
                if (group != null) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        group,
                        fontSize = 10.5.sp,
                        color = colors.onSurfaceVariant.copy(alpha = 0.72f),
                        modifier = Modifier.padding(start = 10.dp, bottom = 4.dp),
                    )
                }
                entries.forEach { entry -> ServerNavItem(entry, tab == entry.id) { onSelect(entry.id) } }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(bottom = 14.dp).clip(RoundedCornerShape(9.dp))
                .clickable {
                    runCatching { controller.engine.scheduler.tick(controller.engine.allKeyRefs(controller.config)) }
                    controller.tick()
                }.padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(AppIcons.Refresh, null, Modifier.size(14.dp), tint = colors.onSurfaceVariant)
            Spacer(Modifier.width(8.dp))
            Text("刷新状态", fontSize = 12.sp, color = colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun ServerNavItem(entry: NavEntry, selected: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val bg by animateColorAsState(
        when {
            selected -> colors.primaryContainer
            hovered -> colors.surfaceContainerHigh
            else -> Color.Transparent
        },
        tween(140),
        label = "navBg",
    )
    val fg by animateColorAsState(
        when {
            selected -> colors.primary
            hovered -> colors.onSurface
            else -> colors.onSurfaceVariant
        },
        tween(140),
        label = "navFg",
    )
    Row(
        Modifier.fillMaxWidth().padding(vertical = 1.dp).clip(RoundedCornerShape(9.dp)).background(bg)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(entry.icon, null, Modifier.size(16.dp), tint = fg)
        Spacer(Modifier.width(10.dp))
        Text(
            entry.label,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) colors.onSurface else colors.onSurfaceVariant,
        )
    }
}

@Composable
private fun ServerHeader(controller: ServerController, tab: String, darkTheme: Boolean, onToggleTheme: (() -> Unit)?) {
    val titles = mapOf(
        "overview" to ("网关总览" to "远程 API、调度健康与实时密钥桶状态"),
        "providers" to ("上游渠道" to "管理 OpenAI 兼容 / Anthropic / Gemini / Ollama 上游与密钥"),
        "keys" to ("密钥池" to "查看每个密钥的健康分、RPM、冷却与隔离状态"),
        "models" to ("模型状态" to "来自旧网关数据库的模型快照、能力标注与历史请求统计"),
        "autoroute" to ("Auto 路由" to "编辑 auto_route.json 的偏好顺序、兜底列表与竞速参数"),
        "algorithms" to ("调度算法" to "16 种密钥选择算法参与综合权重评分"),
        "logs" to ("运行日志" to "最近的调度、重试、续传与自愈记录"),
        "service" to ("服务设置" to "监听地址、访问令牌与网关默认参数"),
    )
    val colors = MaterialTheme.colorScheme
    val (title, subtitle) = titles[tab] ?: ("网关总览" to "")
    StudioPageHeader(
        title = title,
        subtitle = subtitle,
        modifier = Modifier.padding(start = 28.dp, end = 28.dp, top = 22.dp),
        action = {
            Row(
                Modifier.clip(RoundedCornerShape(8.dp))
                    .background(colors.surfaceContainerLow)
                    .border(1.dp, colors.outlineVariant, RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StatusDot(if (controller.serverRunning) AppColors.Emerald else AppColors.Rose, size = 5.dp)
                Spacer(Modifier.width(5.dp))
                Text(
                    if (controller.serverRunning) "API 在线" else "API 异常",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = colors.onSurface,
                )
            }
            if (onToggleTheme != null) {
                StudioIconButton(
                    icon = if (darkTheme) AppIcons.Sun else AppIcons.Moon,
                    contentDescription = "切换深浅主题",
                    onClick = onToggleTheme,
                )
            }
        },
    )
}

// ---------------------------------------------------------------------------
// 通用小组件
// ---------------------------------------------------------------------------

@Composable
private fun MetricCell(label: String, value: String, sub: String, accent: Color, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Column(modifier.padding(vertical = 2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StatusDot(accent, size = 5.dp)
            Spacer(Modifier.width(5.dp))
            Text(label, fontSize = 11.5.sp, color = colors.onSurfaceVariant)
        }
        Spacer(Modifier.height(8.dp))
        Text(value, fontSize = 24.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface, letterSpacing = (-0.4).sp)
        Spacer(Modifier.height(3.dp))
        Text(sub, fontSize = 10.5.sp, color = colors.onSurfaceVariant.copy(alpha = 0.82f), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun VDivider() {
    Box(Modifier.width(1.dp).height(56.dp).background(MaterialTheme.colorScheme.outlineVariant))
}

@Composable
private fun ItemPanel(content: @Composable () -> Unit) {
    StudioPanel(contentPadding = PaddingValues(0.dp)) { content() }
}

private fun providerDisplayName(id: String): String = when (id) {
    "nvidia" -> "NVIDIA NIM"
    "agnes" -> "Agnes AI"
    "amd" -> "AMD Radeon"
    else -> id
}

private fun formatContext(tokens: Int?): String {
    if (tokens == null || tokens <= 0) return "—"
    return when {
        tokens >= 1_048_576 -> "${(tokens / 1_048_576.0).let { if (it == it.toInt().toDouble()) it.toInt().toString() else "%.1f".format(it) }}M"
        tokens >= 1024 -> "${tokens / 1024}K"
        else -> "$tokens"
    }
}

// ---------------------------------------------------------------------------
// 总览
// ---------------------------------------------------------------------------

@Composable
private fun ServerOverviewTab(controller: ServerController) {
    val tick = controller.ticker
    val refs = remember(tick, controller.config) { controller.engine.allKeyRefs(controller.config) }
    val now = remember(tick) { nowMillis() }
    val overview = remember(tick, controller.config, now) { controller.engine.scheduler.overview(refs, now) }
    val buckets = remember(tick, controller.config, now) { controller.engine.scheduler.snapshotBuckets(refs, now) }
    val colors = MaterialTheme.colorScheme
    val successRate = if (overview.totalRequests == 0) "—" else
        (overview.totalSuccess.toDouble() / overview.totalRequests * 100.0).asScore() + "%"
    val shownHost = remember { controller.lanAddresses().firstOrNull() ?: "127.0.0.1" }
    val apiUrl = "http://$shownHost:${controller.serverSettings.port}"

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 28.dp, end = 28.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            StudioPanel(contentPadding = PaddingValues(20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("远程 API 入口", fontSize = 11.5.sp, color = colors.onSurfaceVariant)
                        Spacer(Modifier.height(5.dp))
                        Text(apiUrl, fontSize = 19.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface, fontFamily = appMonoFont(), letterSpacing = (-0.2).sp)
                        Spacer(Modifier.height(6.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            StatusDot(if (controller.serverSettings.accessToken.isBlank()) AppColors.Amber else AppColors.Emerald, size = 5.dp)
                            Spacer(Modifier.width(5.dp))
                            Text(
                                if (controller.serverSettings.accessToken.isBlank()) "未设置访问令牌（局域网内可直接连接）" else "已启用 Bearer Token 鉴权",
                                fontSize = 11.sp,
                                color = colors.onSurfaceVariant,
                            )
                        }
                    }
                    StudioButton(
                        text = "复制地址",
                        onClick = {
                            copyText(apiUrl)
                            controller.notice = "已复制网关地址，可直接填入客户端「设置 → 连接网关」"
                        },
                        leadingIcon = AppIcons.Copy,
                    )
                }
            }
        }
        if (overview.degradedMode) {
            item { StudioNotice("全局降级模式：健康密钥不足，自愈引擎已接管保护", ok = false) }
        }
        item {
            StudioPanel(title = "运行指标", trailing = { Text("每 2 秒自动刷新", fontSize = 11.sp, color = colors.onSurfaceVariant) }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    MetricCell("总请求", "${overview.totalRequests}", "成功 ${overview.totalSuccess} / 失败 ${overview.totalFailures}", AppColors.Accent, Modifier.weight(1f))
                    VDivider()
                    MetricCell("成功率", successRate, "重试 ${overview.totalRetries} 次", AppColors.Emerald, Modifier.weight(1f).padding(start = 18.dp))
                    VDivider()
                    MetricCell("健康密钥", "${overview.healthyKeys}/${overview.totalKeys}", "活跃桶 ${overview.activeBuckets}", AppColors.Accent, Modifier.weight(1f).padding(start = 18.dp))
                    VDivider()
                    MetricCell("可用模型", "${controller.availableModels().size}", "启用渠道 ${controller.config.providers.count { it.enabled }}/${controller.config.providers.size}", AppColors.Amber, Modifier.weight(1f).padding(start = 18.dp))
                }
                Spacer(Modifier.height(14.dp))
                StudioDivider()
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(22.dp), verticalAlignment = Alignment.CenterVertically) {
                    InlineStat("流式续传", "${overview.totalResumes}")
                    InlineStat("自愈动作", "${overview.totalHealActions}")
                    InlineStat("冷却触发", "${overview.totalCooldownsTriggered}")
                    InlineStat("隔离触发", "${overview.totalIsolationsTriggered}")
                }
            }
        }
        item {
            StudioPanel(
                title = "密钥桶实时状态",
                subtitle = if (buckets.isEmpty()) null else "按健康分升序 · 展示最需要关注的 6 个",
            ) {
                if (buckets.isEmpty()) {
                    Text(
                        "还没有请求记录。使用 Windows / Android 客户端连接上方地址并发起对话后，这里会实时展示每个密钥桶的健康分、RPM 与冷却状态。",
                        fontSize = 12.5.sp,
                        lineHeight = 20.sp,
                        color = colors.onSurfaceVariant,
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        buckets.sortedBy { it.healthScore }.take(6).forEachIndexed { idx, b ->
                            if (idx > 0) StudioDivider()
                            BucketRow(b)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InlineStat(label: String, value: String) {
    val colors = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 11.5.sp, color = colors.onSurfaceVariant)
        Spacer(Modifier.width(6.dp))
        Text(value, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface, fontFamily = appMonoFont())
    }
}

@Composable
private fun BucketRow(b: BucketSnapshot) {
    val colors = MaterialTheme.colorScheme
    val healthColor = when {
        b.isolationRemainingMs > 0 -> AppColors.Rose
        b.cooldownRemainingMs > 0 -> AppColors.Amber
        b.healthScore >= 80 -> AppColors.Emerald
        else -> AppColors.Accent
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        StatusDot(healthColor, size = 6.dp)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                "${b.providerName} · ${b.keyLabel.ifBlank { "密钥" }}",
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = colors.onSurface,
            )
            Spacer(Modifier.height(2.dp))
            Text(b.model, fontSize = 10.5.sp, color = colors.onSurfaceVariant, fontFamily = appMonoFont(), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Column(horizontalAlignment = Alignment.End) {
            Text("${b.healthScore.asScore()} 分 · ${b.rpm}/${b.threshold} RPM", fontSize = 11.5.sp, color = colors.onSurface, fontFamily = appMonoFont())
            Spacer(Modifier.height(2.dp))
            Text(
                when {
                    b.isolationRemainingMs > 0 -> "隔离中 ${b.isolationRemainingMs / 1000}s"
                    b.cooldownRemainingMs > 0 -> "冷却中 ${b.cooldownRemainingMs / 1000}s"
                    b.healAction != null -> "自愈：${b.healAction}"
                    else -> "成功率 ${b.successRate.asScore()}% · TTFB ${b.avgTtfb.asScore()}s"
                },
                fontSize = 10.5.sp,
                color = healthColor,
            )
        }
    }
}

// ---------------------------------------------------------------------------
// 上游渠道
// ---------------------------------------------------------------------------

@Composable
private fun ServerProvidersTab(controller: ServerController) {
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    var showEditor by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<ProviderConfig?>(null) }
    var showBackup by remember { mutableStateOf(false) }
    var showImport by remember { mutableStateOf(false) }
    var syncing by remember { mutableStateOf(false) }
    val legacyAvailable = remember { controller.legacy.info.available }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 28.dp, end = 28.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "${controller.config.providers.size} 个上游渠道 · ${controller.config.providers.sumOf { it.keys.size }} 个密钥",
                fontSize = 12.sp,
                color = colors.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            StudioButton("备份", { showBackup = true }, compact = true)
            Spacer(Modifier.width(8.dp))
            StudioButton("导入", { showImport = true }, compact = true)
            Spacer(Modifier.width(8.dp))
            if (legacyAvailable) {
                StudioButton(
                    text = if (syncing) "正在同步…" else "同步旧网关",
                    onClick = {
                        if (syncing) return@StudioButton
                        syncing = true
                        scope.launch {
                            withContext(Dispatchers.IO) { controller.syncLegacyProviders() }
                            syncing = false
                        }
                    },
                    enabled = !syncing,
                    compact = true,
                    leadingIcon = AppIcons.Refresh,
                )
                Spacer(Modifier.width(8.dp))
            }
            StudioButton("添加渠道", { editing = null; showEditor = true }, primary = true, compact = true, leadingIcon = AppIcons.Add)
        }
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 28.dp, end = 28.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (controller.config.providers.isEmpty()) {
                item {
                    StudioPanel {
                        Column {
                            Text("还没有配置上游渠道", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "添加 OpenAI 兼容 / Anthropic / Gemini / Ollama 渠道并填入 API Key；服务端负责选 key、协议转换、重试与流式续传，客户端无需任何密钥配置。" +
                                    if (legacyAvailable) "也可以点上方「同步旧网关」从旧网关数据库导入现有密钥与模型。" else "",
                                fontSize = 12.5.sp,
                                lineHeight = 20.sp,
                                color = colors.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            items(controller.config.providers, key = { it.id }) { p ->
                ItemPanel {
                    Row(Modifier.padding(horizontal = 18.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(34.dp).clip(RoundedCornerShape(9.dp)).background(colors.surfaceContainerHigh),
                            contentAlignment = Alignment.Center,
                        ) { Icon(AppIcons.Bolt, null, Modifier.size(16.dp), tint = colors.primary) }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    p.name.ifBlank { "未命名渠道" },
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                Spacer(Modifier.width(8.dp))
                                StudioBadge(p.protocol.name, mono = true, color = colors.primary)
                                if (!p.enabled) {
                                    Spacer(Modifier.width(6.dp))
                                    StudioBadge("已停用", color = AppColors.Amber)
                                }
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(p.baseUrl, fontSize = 11.sp, color = colors.onSurfaceVariant, fontFamily = appMonoFont(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(3.dp))
                            val models = controller.engine.providerModels(p, controller.catalog)
                            Text(
                                "${p.keys.count { it.enabled && it.apiKey.isNotBlank() }} 个启用密钥 · ${models.size} 个模型",
                                fontSize = 11.sp,
                                color = colors.onSurfaceVariant.copy(alpha = 0.82f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        StudioButton("编辑", { editing = p; showEditor = true }, compact = true)
                        Spacer(Modifier.width(6.dp))
                        StudioButton(if (p.enabled) "停用" else "启用", { controller.saveProvider(p.copy(enabled = !p.enabled)) }, compact = true)
                        Spacer(Modifier.width(6.dp))
                        StudioButton("删除", { controller.deleteProvider(p.id) }, danger = true, compact = true)
                    }
                }
            }
        }
    }

    if (showEditor) {
        ProviderEditorDialog(initial = editing, controller = controller, onDismiss = { showEditor = false }) { saved ->
            controller.saveProvider(saved)
            showEditor = false
            controller.notice = "已保存渠道「${saved.name}」"
        }
    }
    if (showBackup) UpstreamBackupDialog(controller) { showBackup = false }
    if (showImport) UpstreamImportDialog(controller) { showImport = false }
}

// ---------------------------------------------------------------------------
// 密钥池
// ---------------------------------------------------------------------------

@Composable
private fun ServerKeysTab(controller: ServerController) {
    val colors = MaterialTheme.colorScheme
    val tick = controller.ticker
    val refs = remember(tick, controller.config) { controller.engine.allKeyRefs(controller.config) }
    val now = remember(tick) { nowMillis() }
    val buckets = remember(tick, controller.config, now) { controller.engine.scheduler.snapshotBuckets(refs, now) }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 28.dp, end = 28.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                if (refs.isEmpty()) "密钥池为空" else "共 ${refs.size} 个启用密钥 · ${buckets.size} 个活跃桶",
                fontSize = 12.sp,
                color = colors.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
        }
        if (refs.isEmpty()) {
            Box(Modifier.padding(horizontal = 28.dp)) {
                StudioPanel {
                    Text(
                        "密钥池为空：请先在上游渠道中添加并启用至少一个 API Key，或在「模型状态」页从旧网关数据库同步密钥。",
                        fontSize = 12.5.sp,
                        lineHeight = 20.sp,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
        } else {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 28.dp, end = 28.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(refs, key = { it.providerId + "|" + it.keyId }) { ref ->
                    val bucket = buckets.filter { it.providerId == ref.providerId && it.keyId == ref.keyId }.maxByOrNull { it.totalRequests }
                    val deactivated = controller.engine.scheduler.autoDeactivatedReason(ref.keyId)
                    val dotColor = when {
                        deactivated != null -> AppColors.Amber
                        bucket == null -> AppColors.Emerald
                        bucket.isolationRemainingMs > 0 || bucket.cooldownRemainingMs > 0 -> AppColors.Amber
                        bucket.healthScore >= 80 -> AppColors.Emerald
                        else -> AppColors.Accent
                    }
                    ItemPanel {
                        Row(Modifier.padding(horizontal = 16.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                            StatusDot(dotColor, size = 6.dp)
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "${ref.providerName} · ${ref.label.ifBlank { "密钥" }}",
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = colors.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    "${ref.apiKey.take(6)}••••${ref.apiKey.takeLast(4)} · 权重 ${(ref.weight * 100).toInt() / 100.0} · 阈值 ${ref.switchThreshold.takeIf { it > 0 } ?: 38} RPM",
                                    fontSize = 10.5.sp,
                                    color = colors.onSurfaceVariant,
                                    fontFamily = appMonoFont(),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (bucket != null) {
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        "健康 ${bucket.healthScore.asScore()} · 成功 ${bucket.totalSuccess}/${bucket.totalRequests} · 连续429 ${bucket.consecutive429} · 连续5xx ${bucket.consecutive5xx}",
                                        fontSize = 10.5.sp,
                                        color = colors.onSurfaceVariant.copy(alpha = 0.82f),
                                    )
                                }
                            }
                            if (deactivated != null) {
                                Text("已自动停用：$deactivated", fontSize = 11.sp, color = AppColors.Amber)
                                Spacer(Modifier.width(8.dp))
                                StudioButton("重新启用", {
                                    controller.engine.scheduler.activateKey(ref.keyId)
                                    controller.tick()
                                }, compact = true)
                            } else if (bucket != null && (bucket.isolationRemainingMs > 0 || bucket.cooldownRemainingMs > 0)) {
                                StudioButton("解除冻结", {
                                    controller.engine.scheduler.unfreezeBucket(bucket.providerId, bucket.keyId, bucket.model)
                                    controller.tick()
                                }, compact = true)
                            }
                        }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 模型状态（旧网关 PostgreSQL）
// ---------------------------------------------------------------------------

@Composable
private fun ServerModelStatusTab(controller: ServerController) {
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val bridge = remember { controller.legacy }
    val info = remember { bridge.info }
    var snapshot by remember { mutableStateOf(LegacySnapshot()) }
    var loading by remember { mutableStateOf(false) }
    var refreshKey by remember { mutableStateOf(0) }
    var filter by remember { mutableStateOf("all") }
    var syncing by remember { mutableStateOf(false) }

    LaunchedEffect(refreshKey) {
        if (!info.available) return@LaunchedEffect
        loading = true
        snapshot = withContext(Dispatchers.IO) { bridge.loadSnapshot() }
        loading = false
    }
    LaunchedEffect(Unit) {
        if (!info.available) return@LaunchedEffect
        while (true) {
            delay(30_000)
            refreshKey++
        }
    }

    val models = remember(snapshot, filter) {
        snapshot.models
            .filter { filter == "all" || it.provider == filter }
            .sortedWith(compareBy<LegacyModelStatus>({ if (it.active) 0 else 1 }, { if (it.status == "overloaded") 1 else 0 }, { -it.requests }, { it.modelId }))
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 28.dp, end = 28.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                when {
                    !info.available -> "旧网关数据源不可用"
                    snapshot.error != null -> snapshot.error ?: "读取失败"
                    loading && snapshot.loadedAt == 0L -> "正在读取旧网关数据库…"
                    else -> "${info.pgDatabase}@${info.pgHost}:${info.pgPort} · ${snapshot.models.size} 模型 · ${snapshot.providers.sumOf { it.totalKeys }} 密钥"
                },
                fontSize = 12.sp,
                color = if (snapshot.error != null || !info.available) colors.error else colors.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            StudioButton("刷新", { refreshKey++ }, compact = true, leadingIcon = AppIcons.Refresh, enabled = info.available && !loading)
            Spacer(Modifier.width(8.dp))
            StudioButton(
                text = if (syncing) "正在同步…" else if (controller.config.providers.any { it.id.startsWith("legacy-") }) "重新同步密钥" else "同步密钥到网关",
                onClick = {
                    if (syncing) return@StudioButton
                    syncing = true
                    scope.launch {
                        withContext(Dispatchers.IO) { controller.syncLegacyProviders() }
                        syncing = false
                    }
                },
                primary = true,
                compact = true,
                enabled = info.available && !syncing,
                leadingIcon = AppIcons.Bolt,
            )
        }
        if (!info.available) {
            Box(Modifier.padding(horizontal = 28.dp)) {
                StudioPanel {
                    Column {
                        Text("没有找到旧网关数据源", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            info.error ?: "请在运行旧版 Abzmdbzb_Api 网关的服务器上使用本程序，或设置环境变量 ABZ_LEGACY_DIR 指向旧网关目录（含 .env 与 auto_route.json）。",
                            fontSize = 12.5.sp,
                            lineHeight = 20.sp,
                            color = colors.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(info.legacyDir.ifBlank { "—" }, fontSize = 11.sp, color = colors.onSurfaceVariant, fontFamily = appMonoFont())
                    }
                }
            }
            return@Column
        }
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 28.dp, end = 28.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (snapshot.error != null) {
                item { StudioNotice("读取旧网关数据库失败：${snapshot.error}", ok = false) }
            }
            if (snapshot.providers.isNotEmpty()) {
                item {
                    StudioPanel(
                        title = "上游密钥池",
                        subtitle = "来自旧库 upstream_keys / key_usage_stats，仅同步到新网关加密存储并写入本机配置",
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            snapshot.providers.forEachIndexed { idx, p ->
                                if (idx > 0) VDivider()
                                Column(Modifier.weight(1f).then(if (idx > 0) Modifier.padding(start = 18.dp) else Modifier)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        StatusDot(if (p.activeKeys > 0) AppColors.Emerald else AppColors.Rose, size = 5.dp)
                                        Spacer(Modifier.width(5.dp))
                                        Text(providerDisplayName(p.provider), fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
                                    }
                                    Spacer(Modifier.height(6.dp))
                                    Text(
                                        "${p.activeKeys}/${p.totalKeys} 启用",
                                        fontSize = 18.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.onSurface,
                                        letterSpacing = (-0.2).sp,
                                    )
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        "累计请求 ${p.requests} · 429 ${p.count429}",
                                        fontSize = 10.5.sp,
                                        color = colors.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            if (snapshot.models.isNotEmpty()) {
                item {
                    val segItems = listOf("all" to "全部") + snapshot.providers.map { it.provider to providerDisplayName(it.provider) }
                    StudioSegmentedRow(
                        items = segItems,
                        selectedKey = filter.takeIf { key -> segItems.any { it.first == key } } ?: "all",
                        onSelect = { filter = it },
                    )
                }
            }
            if (snapshot.models.isEmpty() && snapshot.error == null && !loading) {
                item {
                    StudioPanel {
                        Text("旧库 model_snapshots 中没有模型记录。", fontSize = 12.5.sp, color = colors.onSurfaceVariant)
                    }
                }
            }
            items(models, key = { it.modelId }) { m ->
                LegacyModelRow(m)
            }
        }
    }
}

@Composable
private fun LegacyModelRow(m: LegacyModelStatus) {
    val colors = MaterialTheme.colorScheme
    val statusColor = when (m.status) {
        "active" -> AppColors.Emerald
        "overloaded" -> AppColors.Amber
        "removed" -> AppColors.Rose
        else -> AppColors.Accent
    }
    val statusLabel = when (m.status) {
        "active" -> "正常"
        "overloaded" -> "过载"
        "removed" -> "已下线"
        else -> m.status
    }
    val caps = buildList {
        if (m.tools) add("工具")
        if (m.vision) add("视觉")
        if (m.video) add("视频")
        if (m.audio) add("音频")
        if (m.reasoning) add("推理")
        if (m.streaming) add("流式")
    }
    ItemPanel {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            StatusDot(statusColor, size = 6.dp)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        m.modelId,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (m.active) colors.onSurface else colors.onSurfaceVariant,
                        fontFamily = appMonoFont(),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Spacer(Modifier.width(8.dp))
                    StudioBadge(statusLabel, color = statusColor)
                    Spacer(Modifier.width(6.dp))
                    StudioBadge(providerDisplayName(m.provider), color = colors.primary)
                }
                Spacer(Modifier.height(5.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (caps.isEmpty()) {
                        Text("无能力标注", fontSize = 10.5.sp, color = colors.onSurfaceVariant.copy(alpha = 0.7f))
                    } else {
                        caps.forEach { cap -> StudioBadge(cap, color = colors.onSurfaceVariant) }
                    }
                }
                Spacer(Modifier.height(5.dp))
                Text(
                    buildString {
                        append("上下文 ${formatContext(m.contextLength)}")
                        if (m.lastSeenAt.isNotBlank()) append(" · 最近探测 ${m.lastSeenAt.take(16)}")
                        if (m.consecutiveMisses > 0) append(" · 连续缺失 ${m.consecutiveMisses} 次")
                    },
                    fontSize = 10.5.sp,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(horizontalAlignment = Alignment.End) {
                Text("请求 ${m.requests}", fontSize = 11.5.sp, color = colors.onSurface, fontFamily = appMonoFont())
                Spacer(Modifier.height(3.dp))
                Text("429 ${m.count429} · 5xx ${m.count5xx}", fontSize = 10.5.sp, color = if (m.count429 > 0 || m.count5xx > 0) AppColors.Amber else colors.onSurfaceVariant)
                Spacer(Modifier.height(3.dp))
                Text(
                    if (m.avgLatencyMs > 0) "平均 ${"%.1f".format(m.avgLatencyMs / 1000.0)}s" else "平均 —",
                    fontSize = 10.5.sp,
                    color = colors.onSurfaceVariant,
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Auto 路由（auto_route.json）
// ---------------------------------------------------------------------------

private val RACE_LABELS = mapOf(
    "keys" to "并发竞速份数",
    "hedge_seconds" to "对冲延迟（秒）",
    "bottom_seconds" to "兜底竞速时长（秒）",
    "bottom_min_seconds" to "兜底最短时长（秒）",
    "min_main_candidates" to "主池最少候选",
    "amd_main_slots" to "AMD 主位数量",
    "strength_grace_seconds" to "强度宽限（秒）",
    "strength_grace_max_seconds" to "强度最大宽限（秒）",
    "slow_winner_grace_seconds" to "慢胜者宽限（秒）",
    "weak_fast_margin" to "弱快优势阈值",
    "stronger_slow_tolerance" to "更强慢速容忍",
    "quality_grace" to "质量宽限",
    "quality_grace_factor" to "质量宽限系数",
    "quality_grace_slack" to "质量宽限余量",
    "quality_grace_cap_seconds" to "质量宽限上限（秒）",
    "quality_grace_gain_ratio" to "质量宽限增益比",
    "quality_wait_ceiling_seconds" to "质量等待上限（秒）",
    "fallback_takeover_grace_seconds" to "兜底接管宽限（秒）",
)

@Composable
private fun ServerAutoRouteTab(controller: ServerController) {
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val bridge = remember { controller.legacy }
    var file by remember { mutableStateOf<AutoRouteFile?>(null) }
    var loading by remember { mutableStateOf(true) }
    var saving by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var messageOk by remember { mutableStateOf<Boolean?>(null) }

    var preferenceText by remember { mutableStateOf("") }
    var flagshipText by remember { mutableStateOf("") }
    var fallbackText by remember { mutableStateOf("") }
    var fallbackRace by remember { mutableStateOf(false) }
    var specifiedFallback by remember { mutableStateOf(false) }
    val raceNumbers = remember { mutableStateMapOf<String, String>() }
    val raceBools = remember { mutableStateMapOf<String, Boolean>() }

    fun applyFile(f: AutoRouteFile) {
        file = f
        val d = f.data ?: return
        preferenceText = d.preference.joinToString("\n")
        flagshipText = d.flagshipModels.joinToString("\n")
        fallbackText = d.fallbackModels.joinToString("\n")
        fallbackRace = d.fallbackRace
        specifiedFallback = d.specifiedModelFallback
        raceNumbers.clear()
        raceBools.clear()
        d.raceFields.forEach { rf ->
            if (rf.isBool) raceBools[rf.key] = rf.boolValue else raceNumbers[rf.key] = rf.numberText
        }
    }

    fun reload() {
        scope.launch {
            loading = true
            val f = withContext(Dispatchers.IO) { bridge.loadAutoRoute() }
            applyFile(f)
            loading = false
        }
    }

    LaunchedEffect(Unit) { reload() }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 28.dp, end = 28.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                file?.path?.takeIf { it.isNotBlank() } ?: "未找到 auto_route.json",
                fontSize = 12.sp,
                color = colors.onSurfaceVariant,
                fontFamily = appMonoFont(),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            StudioButton("重新读取", { reload() }, compact = true, leadingIcon = AppIcons.Refresh, enabled = !saving)
            Spacer(Modifier.width(8.dp))
            StudioButton(
                text = if (saving) "正在保存…" else "保存配置",
                onClick = {
                    val current = file
                    val data = current?.data
                    if (current == null || data == null) {
                        message = "没有可保存的 auto_route.json"
                        messageOk = false
                        return@StudioButton
                    }
                    saving = true
                    message = null
                    scope.launch {
                        val res = withContext(Dispatchers.IO) {
                            bridge.saveAutoRoute(
                                originalRaw = data.raw,
                                preference = parseModelLines(preferenceText),
                                flagshipModels = parseModelLines(flagshipText),
                                fallbackModels = parseModelLines(fallbackText),
                                fallbackRace = fallbackRace,
                                specifiedModelFallback = specifiedFallback,
                                raceValues = raceNumbers.toMap(),
                                raceBools = raceBools.toMap(),
                            )
                        }
                        res.fold(
                            onSuccess = { mtime ->
                                message = "已保存（${formatClock(mtime)}）；旧网关运行时会自动热加载，原文件已备份为 auto_route.json.bak"
                                messageOk = true
                                withContext(Dispatchers.IO) { bridge.loadAutoRoute() }.let { applyFile(it) }
                            },
                            onFailure = {
                                message = it.message ?: "保存失败"
                                messageOk = false
                            },
                        )
                        saving = false
                    }
                },
                primary = true,
                compact = true,
                leadingIcon = AppIcons.Check,
                enabled = !saving && file?.data != null,
            )
        }
        message?.let { msg ->
            Box(Modifier.padding(horizontal = 28.dp).padding(bottom = 10.dp)) {
                StudioNotice(msg, ok = messageOk, modifier = Modifier.clickable { message = null })
            }
        }
        when {
            loading && file == null -> {
                Box(Modifier.padding(horizontal = 28.dp)) {
                    StudioPanel { Text("正在读取 auto_route.json…", fontSize = 12.5.sp, color = colors.onSurfaceVariant) }
                }
            }
            file?.exists != true || file?.data == null -> {
                Box(Modifier.padding(horizontal = 28.dp)) {
                    StudioPanel {
                        Column {
                            Text("无法读取 auto_route.json", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
                            Spacer(Modifier.height(6.dp))
                            Text(
                                file?.error ?: "旧网关目录中不存在 auto_route.json",
                                fontSize = 12.5.sp,
                                lineHeight = 20.sp,
                                color = colors.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            else -> {
                val data = file!!.data!!
                LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 28.dp, end = 28.dp, bottom = 28.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    item {
                        StudioPanel(contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(28.dp), verticalAlignment = Alignment.CenterVertically) {
                                StudioToggleRow(
                                    title = "兜底列表参与竞速",
                                    subtitle = "fallback_race · 让兜底列表一起竞速",
                                    checked = fallbackRace,
                                    onCheckedChange = { fallbackRace = it },
                                    modifier = Modifier.weight(1f),
                                )
                                StudioToggleRow(
                                    title = "指定模型回退",
                                    subtitle = "specified_model_fallback · 回退到 auto 池",
                                    checked = specifiedFallback,
                                    onCheckedChange = { specifiedFallback = it },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                    item {
                        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            ModelListEditor(
                                title = "偏好顺序",
                                subtitle = "preference · 每行一个模型，靠前优先",
                                value = preferenceText,
                                onValueChange = { preferenceText = it },
                                modifier = Modifier.weight(1f).fillMaxHeight(),
                            )
                            ModelListEditor(
                                title = "主力白名单",
                                subtitle = "flagship_models · 每行一个模型",
                                value = flagshipText,
                                onValueChange = { flagshipText = it },
                                modifier = Modifier.weight(1f).fillMaxHeight(),
                            )
                            ModelListEditor(
                                title = "兜底列表",
                                subtitle = "fallback_models · 每行一个模型",
                                value = fallbackText,
                                onValueChange = { fallbackText = it },
                                modifier = Modifier.weight(1f).fillMaxHeight(),
                            )
                        }
                    }
                    if (data.raceFields.isNotEmpty()) {
                        item {
                            StudioPanel(
                                title = "竞速参数",
                                subtitle = "race · 布尔项用开关，数字项直接改值；其余未编辑字段与说明键会原样保留",
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    data.raceFields.chunked(2).forEach { pair ->
                                        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.Bottom) {
                                            pair.forEach { field ->
                                                Column(Modifier.weight(1f)) {
                                                    Text(
                                                        "${RACE_LABELS[field.key] ?: field.key}  ·  ${field.key}",
                                                        fontSize = 10.5.sp,
                                                        color = colors.onSurfaceVariant,
                                                        fontFamily = appMonoFont(),
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                    Spacer(Modifier.height(4.dp))
                                                    if (field.isBool) {
                                                        Row(Modifier.fillMaxWidth().height(44.dp), verticalAlignment = Alignment.CenterVertically) {
                                                            StudioToggleRow(
                                                                title = if (raceBools[field.key] == true) "开启" else "关闭",
                                                                checked = raceBools[field.key] == true,
                                                                onCheckedChange = { raceBools[field.key] = it },
                                                            )
                                                        }
                                                    } else {
                                                        StudioTextField(
                                                            value = raceNumbers[field.key].orEmpty(),
                                                            onValueChange = { raceNumbers[field.key] = it },
                                                            singleLine = true,
                                                            mono = true,
                                                            placeholder = "—",
                                                        )
                                                    }
                                                }
                                            }
                                            if (pair.size == 1) Spacer(Modifier.weight(1f))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ModelListEditor(
    title: String,
    subtitle: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    StudioPanel(modifier = modifier, title = title, subtitle = subtitle) {
        StudioTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = false,
            minLines = 6,
            maxLines = 12,
            mono = true,
            placeholder = "每行一个模型 ID",
        )
    }
}

private fun parseModelLines(text: String): List<String> =
    text.lines().map { it.trim() }.filter { it.isNotEmpty() }

// ---------------------------------------------------------------------------
// 调度算法 / 运行日志
// ---------------------------------------------------------------------------

@Composable
private fun ServerAlgorithmsTab(controller: ServerController) {
    val colors = MaterialTheme.colorScheme
    val tick = controller.ticker
    val refs = remember(tick, controller.config) { controller.engine.allKeyRefs(controller.config) }
    val now = remember(tick) { nowMillis() }
    val overview = remember(tick, controller.config, now) { controller.engine.scheduler.overview(refs, now) }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 28.dp, end = 28.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(overview.algorithms, key = { it.index }) { a -> AlgorithmRow(a) }
    }
}

@Composable
private fun AlgorithmRow(a: AlgorithmInfo) {
    val colors = MaterialTheme.colorScheme
    ItemPanel {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(32.dp).clip(RoundedCornerShape(8.dp)).background(colors.surfaceContainerHigh),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "%02d".format(a.index),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.primary,
                    fontFamily = appMonoFont(),
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(a.name, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
                    Spacer(Modifier.width(8.dp))
                    StudioBadge(a.category, color = colors.primary)
                }
                Spacer(Modifier.height(4.dp))
                Text(a.description, fontSize = 11.5.sp, color = colors.onSurfaceVariant, lineHeight = 18.sp)
            }
            Spacer(Modifier.width(14.dp))
            Text(a.metric, fontSize = 10.5.sp, color = colors.onSurfaceVariant, fontFamily = appMonoFont(), maxLines = 2)
        }
    }
}

@Composable
private fun ServerLogsTab(controller: ServerController) {
    val colors = MaterialTheme.colorScheme
    val tick = controller.ticker
    val logs = remember(tick) { controller.engine.scheduler.recentLogs(120) }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 28.dp, end = 28.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (logs.isEmpty()) {
            item {
                StudioPanel {
                    Text(
                        "暂无调度日志。客户端发起对话后会在此显示每次选 key、重试、续传与自愈记录。",
                        fontSize = 12.5.sp,
                        lineHeight = 20.sp,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
        }
        items(logs) { log ->
            val color = when (log.level.uppercase()) {
                "ERROR", "ERR" -> AppColors.Rose
                "WARN", "WARNING" -> AppColors.Amber
                else -> AppColors.Emerald
            }
            ItemPanel {
                Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    StudioBadge(log.level.uppercase(), color = color, mono = true, modifier = Modifier.width(50.dp))
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(log.message, fontSize = 12.sp, color = colors.onSurface, lineHeight = 18.sp)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "${log.model}${if (log.keyLabel.isNotBlank()) " · ${log.keyLabel}" else ""}",
                            fontSize = 10.5.sp,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Text(formatClock(log.time), fontSize = 10.5.sp, color = colors.onSurfaceVariant, fontFamily = appMonoFont())
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 服务设置
// ---------------------------------------------------------------------------

@Composable
private fun ServerServiceTab(controller: ServerController) {
    val colors = MaterialTheme.colorScheme
    val tick = controller.ticker
    val refs = remember(tick, controller.config) { controller.engine.allKeyRefs(controller.config) }
    val now = remember(tick) { nowMillis() }
    val overview = remember(tick, controller.config, now) { controller.engine.scheduler.overview(refs, now) }

    var host by remember(controller.serverSettings) { mutableStateOf(controller.serverSettings.host) }
    var port by remember(controller.serverSettings) { mutableStateOf(controller.serverSettings.port.toString()) }
    var token by remember(controller.serverSettings) { mutableStateOf(controller.serverSettings.accessToken) }
    var serverMsg by remember { mutableStateOf<String?>(null) }
    var serverMsgOk by remember { mutableStateOf<Boolean?>(null) }

    var maxRetries by remember(controller.config.settings) { mutableStateOf(controller.config.settings.maxRetries.toString()) }
    var streamResume by remember(controller.config.settings) { mutableStateOf(controller.config.settings.streamResumeEnabled) }
    var systemPrompt by remember(controller.config.settings) { mutableStateOf(controller.config.settings.systemPrompt) }
    var paramMsg by remember { mutableStateOf<String?>(null) }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 28.dp, end = 28.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            StudioPanel(
                title = "HTTP 服务监听",
                subtitle = "修改后会立即重启服务；Ubuntu 防火墙需放行该端口供局域网客户端访问",
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    StudioTextField(host, { host = it }, label = "监听地址", singleLine = true, modifier = Modifier.weight(1f), mono = true)
                    StudioTextField(port, { port = it.filter(Char::isDigit) }, label = "端口", singleLine = true, modifier = Modifier.width(140.dp), mono = true)
                }
                Spacer(Modifier.height(10.dp))
                StudioTextField(token, { token = it }, label = "访问令牌（留空则无需鉴权）", singleLine = true, mono = true)
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StudioButton(
                        "保存并重启服务",
                        onClick = {
                            val p = port.toIntOrNull() ?: 8787
                            controller.updateServerSettings(host, p, token)
                            serverMsgOk = controller.serverRunning
                            serverMsg = if (controller.serverRunning) {
                                "服务已重启：${controller.serverSettings.host}:${controller.serverSettings.port}"
                            } else {
                                "启动失败：${controller.serverError ?: "未知错误"}"
                            }
                        },
                        primary = true,
                    )
                    Spacer(Modifier.width(12.dp))
                    val status = controller.serverError
                    Text(
                        if (status != null) "监听失败：$status" else (serverMsg ?: "当前状态：${if (controller.serverRunning) "运行中" else "未启动"}"),
                        fontSize = 11.5.sp,
                        color = if (status != null || serverMsgOk == false) colors.error else colors.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(16.dp))
                StudioDivider()
                Spacer(Modifier.height(14.dp))
                Text("客户端连接地址", fontSize = 11.5.sp, color = colors.onSurfaceVariant)
                Spacer(Modifier.height(8.dp))
                val entries = (controller.lanAddresses().map { it to "局域网" } + ("127.0.0.1" to "本机")).distinctBy { it.first }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    entries.forEach { (ip, tag) ->
                        val url = "http://$ip:${controller.serverSettings.port}"
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp))
                                .background(colors.surfaceContainerLow)
                                .border(1.dp, colors.outlineVariant, RoundedCornerShape(9.dp))
                                .clickable { copyText(url); controller.notice = "已复制 $url" }
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            StudioBadge(tag, color = colors.primary)
                            Spacer(Modifier.width(10.dp))
                            Text(url, fontSize = 12.sp, color = colors.onSurface, fontFamily = appMonoFont(), modifier = Modifier.weight(1f))
                            Text("复制", fontSize = 11.sp, color = colors.onSurfaceVariant)
                        }
                    }
                }
            }
        }
        item { ServerAutomationPanel(controller) }
        item { ServerSmtpPanel(controller) }
        item {
            StudioPanel(title = "网关默认参数") {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    StudioTextField(
                        maxRetries,
                        { maxRetries = it.filter(Char::isDigit) },
                        label = "失败最大重试次数",
                        singleLine = true,
                        mono = true,
                        modifier = Modifier.width(180.dp),
                    )
                    StudioToggleRow(
                        title = "流式断线自动续传",
                        subtitle = "上游中途断开时从已生成位置继续请求，减少重复 token 消耗",
                        checked = streamResume,
                        onCheckedChange = { streamResume = it },
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.height(10.dp))
                StudioTextField(
                    systemPrompt,
                    { systemPrompt = it },
                    label = "服务端默认系统提示词（客户端可覆盖）",
                    singleLine = false,
                    minLines = 2,
                    maxLines = 5,
                )
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StudioButton(
                        "保存参数",
                        onClick = {
                            controller.updateSettings(
                                controller.config.settings.copy(
                                    maxRetries = (maxRetries.toIntOrNull() ?: 3).coerceIn(0, 12),
                                    streamResumeEnabled = streamResume,
                                    systemPrompt = systemPrompt,
                                ),
                            )
                            paramMsg = "已保存网关默认参数"
                        },
                        primary = true,
                    )
                    Spacer(Modifier.width(10.dp))
                    StudioButton(
                        "重置调度状态",
                        onClick = {
                            controller.engine.scheduler.resetAllState()
                            controller.engine.resumeRegistry.clear()
                            controller.tick()
                            paramMsg = "已重置全部调度状态与续传缓存"
                        },
                    )
                    Spacer(Modifier.width(14.dp))
                    paramMsg?.let { msg ->
                        Text(msg, fontSize = 11.5.sp, color = AppColors.Emerald)
                        Spacer(Modifier.width(14.dp))
                    }
                    Text(
                        "累计请求 ${overview.totalRequests} · 算法 ${overview.algorithms.size} 种",
                        fontSize = 11.sp,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun ServerAutomationPanel(controller: ServerController) {
    val colors = MaterialTheme.colorScheme
    val settings = controller.serverSettings
    val tick = controller.ticker
    val scope = rememberCoroutineScope()

    var discoveryEnabled by remember(settings) { mutableStateOf(settings.discoveryEnabled) }
    var discoveryIntervalSec by remember(settings) { mutableStateOf(settings.discoveryIntervalSec.toString()) }
    var probeEnabled by remember(settings) { mutableStateOf(settings.probeEnabled) }
    var probeIntervalSec by remember(settings) { mutableStateOf(settings.probeIntervalSec.toString()) }
    var probeMissThreshold by remember(settings) { mutableStateOf(settings.probeMissThreshold.toString()) }
    var probeConcurrency by remember(settings) { mutableStateOf(settings.probeConcurrency.toString()) }
    var probeTimeoutSec by remember(settings) { mutableStateOf(settings.probeTimeoutSec.toString()) }
    var autoRouteEnabled by remember(settings) { mutableStateOf(settings.autoRouteEnabled) }
    var autoRaceCandidates by remember(settings) { mutableStateOf(settings.autoRaceCandidates.toString()) }
    var autoRaceTimeoutSec by remember(settings) { mutableStateOf(settings.autoRaceTimeoutSec.toString()) }
    var saveMsg by remember { mutableStateOf<String?>(null) }
    var taskResult by remember { mutableStateOf<String?>(null) }
    var taskRunning by remember { mutableStateOf(false) }

    val st = controller.automation.status
    val plan = remember(tick, controller.config, settings) { controller.autoRouter.loadPlan(controller.config) }
    val capability = remember(tick, controller.config, settings) { controller.automation.modelsSnapshot() }
    val removedNames = capability.filter { !it.active }.map { it.modelId }
    val notifications = controller.automation.notifications

    fun save() {
        controller.updateServerSettings(
            controller.serverSettings.copy(
                discoveryEnabled = discoveryEnabled,
                discoveryIntervalSec = discoveryIntervalSec.toIntOrNull() ?: settings.discoveryIntervalSec,
                probeEnabled = probeEnabled,
                probeIntervalSec = probeIntervalSec.toIntOrNull() ?: settings.probeIntervalSec,
                probeMissThreshold = probeMissThreshold.toIntOrNull() ?: settings.probeMissThreshold,
                probeConcurrency = probeConcurrency.toIntOrNull() ?: settings.probeConcurrency,
                probeTimeoutSec = probeTimeoutSec.toIntOrNull() ?: settings.probeTimeoutSec,
                autoRouteEnabled = autoRouteEnabled,
                autoRaceCandidates = autoRaceCandidates.toIntOrNull() ?: settings.autoRaceCandidates,
                autoRaceTimeoutSec = autoRaceTimeoutSec.toIntOrNull() ?: settings.autoRaceTimeoutSec,
            )
        )
        saveMsg = "已保存自动巡检与 Auto 路由设置"
    }

    fun runTask(task: String, label: String) {
        if (taskRunning) return
        taskRunning = true
        taskResult = null
        scope.launch {
            val res = runCatching { withContext(Dispatchers.IO) { controller.runAutomationTask(task) } }
            taskResult = res.getOrElse { "执行失败：${it.message ?: it::class.simpleName}" }
            taskRunning = false
        }
    }

    StudioPanel(
        title = "模型自动巡检与 Auto 路由",
        subtitle = "后台定时拉取上游模型与参数、探针判定上下线、能力自学习，并驱动 auto 虚拟模型竞速与兜底",
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.CenterVertically) {
            StudioToggleRow(
                title = "自动发现新模型",
                subtitle = "定时拉取上游 /models，新增对话模型自动入库并通知",
                checked = discoveryEnabled,
                onCheckedChange = { discoveryEnabled = it },
                modifier = Modifier.weight(1f),
            )
            StudioToggleRow(
                title = "自动探针巡检",
                subtitle = "连续判定模型不存在达阈值后下线，恢复后自动回归",
                checked = probeEnabled,
                onCheckedChange = { probeEnabled = it },
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            StudioTextField(
                discoveryIntervalSec,
                { discoveryIntervalSec = it.filter(Char::isDigit) },
                label = "发现间隔（秒）",
                singleLine = true,
                mono = true,
                modifier = Modifier.width(158.dp),
            )
            StudioTextField(
                probeIntervalSec,
                { probeIntervalSec = it.filter(Char::isDigit) },
                label = "探针间隔（秒）",
                singleLine = true,
                mono = true,
                modifier = Modifier.width(158.dp),
            )
            StudioTextField(
                probeMissThreshold,
                { probeMissThreshold = it.filter(Char::isDigit) },
                label = "下线阈值（次）",
                singleLine = true,
                mono = true,
                modifier = Modifier.width(150.dp),
            )
            StudioTextField(
                probeConcurrency,
                { probeConcurrency = it.filter(Char::isDigit) },
                label = "探针并发",
                singleLine = true,
                mono = true,
                modifier = Modifier.width(120.dp),
            )
            StudioTextField(
                probeTimeoutSec,
                { probeTimeoutSec = it.filter(Char::isDigit) },
                label = "超时（秒）",
                singleLine = true,
                mono = true,
                modifier = Modifier.width(118.dp),
            )
        }
        Spacer(Modifier.height(14.dp))
        StudioDivider()
        Spacer(Modifier.height(12.dp))
        StudioToggleRow(
            title = "启用 Auto 智能路由（模型 ID：auto）",
            subtitle = "按 auto_route.json 的偏好/旗舰模型并发竞速，首个输出内容的候选胜出并取消其余请求；失败自动走兜底",
            checked = autoRouteEnabled,
            onCheckedChange = { autoRouteEnabled = it },
        )
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            StudioTextField(
                autoRaceCandidates,
                { autoRaceCandidates = it.filter(Char::isDigit) },
                label = "竞速候选数（1-6）",
                singleLine = true,
                mono = true,
                modifier = Modifier.width(172.dp),
            )
            StudioTextField(
                autoRaceTimeoutSec,
                { autoRaceTimeoutSec = it.filter(Char::isDigit) },
                label = "竞速超时（秒）",
                singleLine = true,
                mono = true,
                modifier = Modifier.width(160.dp),
            )
            Column(Modifier.weight(1f)) {
                Text(
                    "当前主路由：${plan.main.joinToString("  →  ").ifEmpty { "无可用模型" }}",
                    fontSize = 12.sp,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    "兜底顺序：${plan.fallback.joinToString(" → ").ifEmpty { "无" }} · 配置来源：${plan.source} · 指定模型兜底：${if (plan.specifiedFallback) "开" else "关"} · AMD 并发槽位：${if (plan.amdMainSlots <= 0) "关闭" else plan.amdMainSlots.toString()} · 强度让赛：${plan.raceTuning.strengthGraceSec}s（上限 ${plan.raceTuning.strengthGraceMaxSec}s） · 质量宽限：${if (plan.raceTuning.qualityGrace) "开" else "关"}" + (if (plan.bottomSeconds > 0) " · 兜底期限：${plan.bottomSeconds.toInt()}s" else ""),
                    fontSize = 11.sp,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StudioButton(
                "保存自动巡检与 Auto 设置",
                onClick = {
                    save()
                    runCatching { controller.tick() }
                },
                primary = true,
            )
            StudioButton("立即发现", onClick = { runTask("discovery", "发现") }, enabled = !taskRunning)
            StudioButton("立即探针", onClick = { runTask("probe", "探针") }, enabled = !taskRunning)
            if (taskRunning) {
                Text("正在执行模型维护任务，请稍候…", fontSize = 11.5.sp, color = colors.primary)
            } else {
                saveMsg?.let { Text(it, fontSize = 11.5.sp, color = AppColors.Emerald) }
            }
        }
        Spacer(Modifier.height(14.dp))
        StudioDivider()
        Spacer(Modifier.height(12.dp))
        Text(
            "运行状态：${when (st.runningTask) { "discovery" -> "正在发现模型"; "probe" -> "正在探针巡检"; else -> "空闲" }} · 活跃模型 ${st.activeModels} · 已下线 ${st.removedModels} · 能力学习 ${st.learnedModels} · 通知 ${st.totalNotifications}",
            fontSize = 12.sp,
            color = colors.onSurface,
        )
        Spacer(Modifier.height(5.dp))
        Text(
            "上下文已识别 ${capability.count { it.contextLength != null }} 个 · 视觉 ${capability.count { it.vision == true }} 个 · 工具 ${capability.count { it.tools == true }} 个 · 推理 ${capability.count { it.reasoning == true }} 个" +
                if (removedNames.isNotEmpty()) " · 已下线：${removedNames.take(6).joinToString("、")}${if (removedNames.size > 6) "…" else ""}" else "",
            fontSize = 11.5.sp,
            color = colors.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(7.dp))
        Text(
            "上次发现：${if (st.lastDiscoveryAt <= 0) "—" else formatTime(st.lastDiscoveryAt)}（下次 ${if (st.nextDiscoveryAt <= 0) "未启用" else formatTime(st.nextDiscoveryAt)}）",
            fontSize = 11.5.sp,
            color = colors.onSurfaceVariant,
        )
        st.lastDiscoveryResult?.takeIf { it.isNotBlank() }?.let { r ->
            Spacer(Modifier.height(3.dp))
            Text("发现结果：$r", fontSize = 11.5.sp, color = colors.onSurface, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.height(5.dp))
        Text(
            "上次探针：${if (st.lastProbeAt <= 0) "—" else formatTime(st.lastProbeAt)}（下次 ${if (st.nextProbeAt <= 0) "未启用" else formatTime(st.nextProbeAt)}）",
            fontSize = 11.5.sp,
            color = colors.onSurfaceVariant,
        )
        st.lastProbeResult?.takeIf { it.isNotBlank() }?.let { r ->
            Spacer(Modifier.height(3.dp))
            Text("探针结果：$r", fontSize = 11.5.sp, color = colors.onSurface, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        st.lastError?.takeIf { it.isNotBlank() }?.let { err ->
            Spacer(Modifier.height(4.dp))
            Text("最近错误：$err", fontSize = 11.5.sp, color = colors.error, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        taskResult?.let { r ->
            Spacer(Modifier.height(8.dp))
            StudioNotice(r, ok = !r.startsWith("执行失败"))
        }
        Spacer(Modifier.height(12.dp))
        StudioDivider()
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("最近通知", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
            Spacer(Modifier.width(8.dp))
            Text("${notifications.size} 条", fontSize = 11.sp, color = colors.onSurfaceVariant)
        }
        Spacer(Modifier.height(6.dp))
        if (notifications.isEmpty()) {
            Text("暂无通知。新模型上线、模型下线/恢复、能力自学习触发后会记录在这里。", fontSize = 11.5.sp, color = colors.onSurfaceVariant)
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                notifications.take(6).forEach { n ->
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp))
                            .background(colors.surfaceContainerLow)
                            .border(1.dp, colors.outlineVariant, RoundedCornerShape(9.dp))
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        StudioBadge(
                            if (n.level == "WARN") "警告" else "通知",
                            color = if (n.level == "WARN") colors.tertiary else colors.primary,
                        )
                        Spacer(Modifier.width(9.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                n.title + when {
                                    n.emailed -> " · 已邮件"
                                    n.emailError != null -> " · 邮件失败"
                                    else -> ""
                                },
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = colors.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(n.message, fontSize = 11.sp, color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(formatClock(n.time), fontSize = 10.5.sp, color = colors.onSurfaceVariant, fontFamily = appMonoFont())
                    }
                }
            }
        }
    }
}

@Composable
private fun ServerSmtpPanel(controller: ServerController) {
    val colors = MaterialTheme.colorScheme
    val settings = controller.serverSettings
    val scope = rememberCoroutineScope()

    var smtpHost by remember(settings) { mutableStateOf(settings.smtpHost) }
    var smtpPort by remember(settings) { mutableStateOf(settings.smtpPort.toString()) }
    var smtpUser by remember(settings) { mutableStateOf(settings.smtpUser) }
    var smtpPassword by remember(settings) { mutableStateOf(settings.smtpPassword) }
    var smtpFrom by remember(settings) { mutableStateOf(settings.smtpFrom) }
    var notifyEmail by remember(settings) { mutableStateOf(settings.notifyEmail) }
    var security by remember(settings) { mutableStateOf(settings.smtpSecurity) }
    var notifyNewModel by remember(settings) { mutableStateOf(settings.notifyNewModel) }
    var notifyRemovedModel by remember(settings) { mutableStateOf(settings.notifyRemovedModel) }
    var notifyRecoveredModel by remember(settings) { mutableStateOf(settings.notifyRecoveredModel) }
    var saveMsg by remember { mutableStateOf<String?>(null) }
    var testMsg by remember { mutableStateOf<String?>(null) }
    var testOk by remember { mutableStateOf<Boolean?>(null) }
    var testing by remember { mutableStateOf(false) }

    fun buildNext(): ServerHttpSettings = controller.serverSettings.copy(
        smtpHost = smtpHost,
        smtpPort = smtpPort.toIntOrNull() ?: settings.smtpPort,
        smtpUser = smtpUser,
        smtpPassword = smtpPassword,
        smtpFrom = smtpFrom,
        notifyEmail = notifyEmail,
        smtpSecurity = security,
        notifyNewModel = notifyNewModel,
        notifyRemovedModel = notifyRemovedModel,
        notifyRecoveredModel = notifyRecoveredModel,
    )

    StudioPanel(
        title = "邮件通知 (SMTP)",
        subtitle = "新模型、模型下线/恢复与能力学习通知除站内记录外，可按开关异步发送到邮箱；纯 JDK 实现，不依赖第三方服务",
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StudioTextField(smtpHost, { smtpHost = it }, label = "SMTP 服务器", singleLine = true, mono = true, modifier = Modifier.weight(1f))
            StudioTextField(smtpPort, { smtpPort = it.filter(Char::isDigit) }, label = "端口", singleLine = true, mono = true, modifier = Modifier.width(120.dp))
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StudioTextField(smtpUser, { smtpUser = it }, label = "SMTP 用户名（留空则不认证）", singleLine = true, mono = true, modifier = Modifier.weight(1f))
            StudioTextField(
                smtpPassword,
                { smtpPassword = it },
                label = "SMTP 密码 / 授权码",
                singleLine = true,
                mono = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StudioTextField(smtpFrom, { smtpFrom = it }, label = "发件人（留空使用用户名）", singleLine = true, mono = true, modifier = Modifier.weight(1f))
            StudioTextField(notifyEmail, { notifyEmail = it }, label = "收件邮箱（多个用逗号分隔）", singleLine = true, mono = true, modifier = Modifier.weight(1f))
        }
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("加密方式", fontSize = 11.5.sp, color = colors.onSurfaceVariant)
            Box(Modifier.width(340.dp)) {
                StudioSegmentedRow(
                    items = listOf("starttls" to "STARTTLS", "ssl" to "SSL/TLS", "none" to "不加密"),
                    selectedKey = security,
                    onSelect = { security = it },
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            StudioToggleRow(
                title = "新模型通知",
                checked = notifyNewModel,
                onCheckedChange = { notifyNewModel = it },
                modifier = Modifier.weight(1f),
            )
            StudioToggleRow(
                title = "下线通知",
                checked = notifyRemovedModel,
                onCheckedChange = { notifyRemovedModel = it },
                modifier = Modifier.weight(1f),
            )
            StudioToggleRow(
                title = "恢复通知",
                checked = notifyRecoveredModel,
                onCheckedChange = { notifyRecoveredModel = it },
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StudioButton(
                "保存邮件设置",
                onClick = {
                    controller.updateServerSettings(buildNext())
                    saveMsg = "已保存邮件通知设置"
                    testMsg = null
                },
                primary = true,
            )
            StudioButton(
                "发送测试邮件",
                onClick = {
                    if (!testing) {
                        testing = true
                        testMsg = null
                        controller.updateServerSettings(buildNext())
                        scope.launch {
                            val res = runCatching {
                                withContext(Dispatchers.IO) { controller.automation.sendTestEmail() }
                            }.getOrElse { Result.failure(it) }
                            if (res.isSuccess) {
                                testOk = true
                                testMsg = "测试邮件已发送至 ${notifyEmail.trim()}"
                            } else {
                                testOk = false
                                testMsg = "测试邮件发送失败：${res.exceptionOrNull()?.message ?: "未知错误"}"
                            }
                            testing = false
                        }
                    }
                },
                enabled = !testing,
            )
            if (testing) {
                Text("正在发送测试邮件…", fontSize = 11.5.sp, color = colors.primary)
            } else {
                saveMsg?.let { Text(it, fontSize = 11.5.sp, color = AppColors.Emerald) }
            }
        }
        if (testMsg != null) {
            Spacer(Modifier.height(10.dp))
            StudioNotice(testMsg.orEmpty(), ok = testOk)
        }
    }
}

private fun formatClock(ms: Long): String =
    java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault())
        .format(java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss"))