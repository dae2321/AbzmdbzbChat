@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.abzmdbzb.chat.server

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import com.abzmdbzb.chat.ui.UpstreamBackupDialog
import com.abzmdbzb.chat.ui.UpstreamImportDialog
import com.abzmdbzb.chat.ui.copyText
import kotlinx.coroutines.delay

private object SP {
    val Bg = Color(0xFF0B0D12)
    val Sidebar = Color(0xFF0E1118)
    val Panel = Color(0xFF121621)
    val PanelHi = Color(0xFF171C29)
    val Stroke = Color(0xFF222A3A)
    val StrokeHi = Color(0xFF2E3950)
    val Text = Color(0xFFF1F4FA)
    val Dim = Color(0xFF8E99AE)
    val Faint = Color(0xFF5D687D)
    val Accent = Color(0xFF5B8CFF)
    val AccentSoft = Color(0xFF1B2A4D)
    val Emerald = Color(0xFF3DD68C)
    val Amber = Color(0xFFF0B95B)
    val Rose = Color(0xFFF07178)
    val Cyan = Color(0xFF5ED3E8)
    val Violet = Color(0xFFA78BFA)
}

@Composable
fun GatewayServerScreen(controller: ServerController) {
    var tab by remember { mutableStateOf("overview") }
    val tick = controller.ticker
    val refs = remember(tick, controller.config) { controller.engine.allKeyRefs(controller.config) }
    val now = remember(tick) { nowMillis() }
    val overview = remember(tick, controller.config, now) { controller.engine.scheduler.overview(refs, now) }
    val buckets = remember(tick, controller.config, now) { controller.engine.scheduler.snapshotBuckets(refs, now) }
    val logs = remember(tick) { controller.engine.scheduler.recentLogs(120) }

    LaunchedEffect(Unit) {
        while (true) {
            delay(2000)
            runCatching { controller.engine.scheduler.tick(controller.engine.allKeyRefs(controller.config)) }
            controller.tick()
        }
    }

    Row(Modifier.fillMaxSize().background(SP.Bg)) {
        ServerNav(controller, tab, refs.size, onSelect = { tab = it })
        Box(Modifier.width(1.dp).fillMaxHeight().background(SP.Stroke))
        Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 1120.dp).fillMaxSize()) {
                ServerHeader(controller, tab)
                Box(Modifier.weight(1f)) {
                    when (tab) {
                        "overview" -> ServerOverview(controller, overview, buckets)
                        "providers" -> ServerProviders(controller)
                        "keys" -> ServerKeys(controller, buckets, refs)
                        "algorithms" -> ServerAlgorithms(overview.algorithms)
                        "logs" -> ServerLogs(logs)
                        "service" -> ServerServiceTab(controller, overview)
                        else -> ServerOverview(controller, overview, buckets)
                    }
                }
            }
        }
    }
}

@Composable
private fun ServerNav(controller: ServerController, tab: String, keyCount: Int, onSelect: (String) -> Unit) {
    val items = listOf(
        Triple("overview", "总览", AppIcons.Spark),
        Triple("providers", "上游渠道", AppIcons.Bolt),
        Triple("keys", "密钥池", AppIcons.Folder),
        Triple("algorithms", "调度算法", AppIcons.Tune),
        Triple("logs", "运行日志", AppIcons.Chat),
        Triple("service", "服务设置", AppIcons.Settings),
    )
    Column(Modifier.width(224.dp).fillMaxHeight().background(SP.Sidebar).padding(horizontal = 14.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(top = 22.dp, bottom = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(34.dp).clip(RoundedCornerShape(10.dp)).background(SP.AccentSoft),
                contentAlignment = Alignment.Center,
            ) {
                Icon(AppIcons.Bolt, null, Modifier.size(19.dp), tint = SP.Accent)
            }
            Spacer(Modifier.width(10.dp))
            Column {
                Text("Abzmdbzb", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = SP.Text)
                Text("GATEWAY / ARM64", fontSize = 9.5.sp, letterSpacing = 1.6.sp, color = SP.Faint)
            }
        }
        // 运行状态卡片
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(SP.Panel)
                .border(1.dp, SP.Stroke, RoundedCornerShape(14.dp)).padding(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(8.dp).clip(CircleShape)
                        .background(if (controller.serverRunning) SP.Emerald else SP.Rose),
                )
                Spacer(Modifier.width(7.dp))
                Text(
                    if (controller.serverRunning) "服务运行中" else "服务未启动",
                    fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = SP.Text,
                )
            }
            Spacer(Modifier.height(5.dp))
            Text(
                "${controller.serverSettings.host}:${controller.serverSettings.port} · $keyCount 密钥",
                fontSize = 10.5.sp, color = SP.Dim, fontFamily = FontFamily.Monospace,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(20.dp))
        Text("CONTROL", fontSize = 9.5.sp, letterSpacing = 1.5.sp, color = SP.Faint, modifier = Modifier.padding(start = 8.dp, bottom = 8.dp))
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            items.forEach { (id, title, icon) ->
                val active = tab == id
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(11.dp))
                        .background(if (active) SP.AccentSoft else Color.Transparent)
                        .clickable { onSelect(id) }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(icon, null, Modifier.size(17.dp), tint = if (active) SP.Accent else SP.Dim)
                    Spacer(Modifier.width(10.dp))
                    Text(
                        title, fontSize = 13.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (active) SP.Text else SP.Dim,
                    )
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(bottom = 14.dp).clip(RoundedCornerShape(10.dp))
                .clickable {
                    runCatching { controller.engine.scheduler.tick(controller.engine.allKeyRefs(controller.config)) }
                    controller.tick()
                }.padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(AppIcons.Refresh, null, Modifier.size(15.dp), tint = SP.Dim)
            Spacer(Modifier.width(8.dp))
            Text("刷新状态", fontSize = 12.sp, color = SP.Dim)
        }
    }
}

@Composable
private fun ServerHeader(controller: ServerController, tab: String) {
    val titles = mapOf(
        "overview" to ("网关总览" to "远程 API、调度健康与实时密钥桶状态"),
        "providers" to ("上游渠道" to "管理 OpenAI 兼容 / Anthropic / Gemini / Ollama 上游与密钥"),
        "keys" to ("密钥池" to "查看每个密钥的健康分、RPM、冷却与隔离状态"),
        "algorithms" to ("调度算法" to "16 种密钥选择算法参与综合权重评分"),
        "logs" to ("运行日志" to "最近的调度、重试、续传与自愈记录"),
        "service" to ("服务设置" to "监听地址、访问令牌与网关默认参数"),
    )
    val (title, subtitle) = titles[tab] ?: ("网关总览" to "")
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 28.dp, vertical = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = SP.Text)
            Spacer(Modifier.height(3.dp))
            Text(subtitle, fontSize = 12.sp, color = SP.Dim)
        }
        Row(
            Modifier.clip(RoundedCornerShape(50)).background(SP.Panel).border(1.dp, SP.Stroke, RoundedCornerShape(50))
                .padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(if (controller.serverRunning) SP.Emerald else SP.Rose))
            Spacer(Modifier.width(7.dp))
            Text(
                if (controller.serverRunning) "API 在线" else "API 异常",
                fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = SP.Text,
            )
        }
    }
}

@Composable
private fun serverCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Box(
        modifier.clip(shape).background(SP.Panel).border(1.dp, SP.Stroke, shape),
    ) { content() }
}

@Composable
private fun MetricTile(title: String, value: String, sub: String, accent: Color, modifier: Modifier = Modifier) {
    serverCard(modifier) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(6.dp).clip(CircleShape).background(accent))
                Spacer(Modifier.width(7.dp))
                Text(title, fontSize = 11.5.sp, color = SP.Dim)
            }
            Spacer(Modifier.height(9.dp))
            Text(value, fontSize = 25.sp, fontWeight = FontWeight.Bold, color = SP.Text)
            Spacer(Modifier.height(3.dp))
            Text(sub, fontSize = 10.5.sp, color = SP.Faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun ServerOverview(controller: ServerController, overview: SchedulerOverview, buckets: List<BucketSnapshot>) {
    val successRate = if (overview.totalRequests == 0) "—" else
        (overview.totalSuccess.toDouble() / overview.totalRequests * 100.0).asScore() + "%"
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 28.dp, end = 28.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            serverCard(Modifier.fillMaxWidth()) {
                val shownHost = controller.lanAddresses().firstOrNull() ?: "127.0.0.1"
                Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("远程 API 入口", fontSize = 11.5.sp, color = SP.Dim)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "http://$shownHost:${controller.serverSettings.port}",
                            fontSize = 19.sp, fontWeight = FontWeight.Bold, color = SP.Text,
                            fontFamily = FontFamily.Monospace,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            if (controller.serverSettings.accessToken.isBlank()) "未设置访问令牌（局域网内可直接连接）"
                            else "已启用 Bearer Token 鉴权",
                            fontSize = 11.sp, color = if (controller.serverSettings.accessToken.isBlank()) SP.Amber else SP.Emerald,
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            copyText("http://$shownHost:${controller.serverSettings.port}")
                            controller.notice = "已复制网关地址，可直接填入客户端「设置 → 连接网关」"
                        },
                        shape = RoundedCornerShape(50),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = SP.Text),
                    ) { Text("复制地址", fontSize = 12.sp) }
                }
            }
        }
        controller.notice?.let { msg ->
            item {
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                        .background(SP.AccentSoft.copy(alpha = 0.65f)).padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(msg, fontSize = 12.sp, color = SP.Text, modifier = Modifier.weight(1f))
                    TextButton(onClick = { controller.notice = null }) { Text("知道了", fontSize = 12.sp, color = SP.Accent) }
                }
            }
        }
        if (overview.degradedMode) {
            item {
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                        .background(SP.Amber.copy(alpha = 0.12f)).border(1.dp, SP.Amber.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(AppIcons.Bolt, null, Modifier.size(15.dp), tint = SP.Amber)
                    Spacer(Modifier.width(8.dp))
                    Text("全局降级模式：健康密钥不足，自愈引擎已接管保护", fontSize = 12.sp, color = SP.Text)
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                MetricTile("总请求", "${overview.totalRequests}", "成功 ${overview.totalSuccess} / 失败 ${overview.totalFailures}", SP.Accent, Modifier.weight(1f))
                MetricTile("成功率", successRate, "重试 ${overview.totalRetries} 次", SP.Emerald, Modifier.weight(1f))
                MetricTile("健康密钥", "${overview.healthyKeys}/${overview.totalKeys}", "活跃桶 ${overview.activeBuckets}", SP.Violet, Modifier.weight(1f))
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                MetricTile("流式续传", "${overview.totalResumes}", "冷却 ${overview.totalCooldownsTriggered} · 隔离 ${overview.totalIsolationsTriggered}", SP.Cyan, Modifier.weight(1f))
                MetricTile("自愈动作", "${overview.totalHealActions}", if (overview.degradedMode) "降级模式中" else "运行正常", SP.Amber, Modifier.weight(1f))
                MetricTile("可用模型", "${controller.availableModels().size}", "启用渠道 ${controller.config.providers.count { it.enabled }}/${controller.config.providers.size}", SP.Accent, Modifier.weight(1f))
            }
        }
        item {
            Text("密钥桶实时状态", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = SP.Text,
                modifier = Modifier.padding(top = 8.dp, bottom = 2.dp))
        }
        if (buckets.isEmpty()) {
            item {
                serverCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(18.dp)) {
                        Text("还没有请求记录", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = SP.Text)
                        Spacer(Modifier.height(5.dp))
                        Text(
                            "先在 Windows / Android 客户端「设置 → 连接网关」填入上方地址并发起对话；配置渠道与密钥后，这里会实时展示每个密钥的健康状态。",
                            fontSize = 12.sp, color = SP.Dim, lineHeight = 19.sp,
                        )
                    }
                }
            }
        } else {
            items(buckets.sortedBy { it.healthScore }.take(6), key = { it.providerId + "|" + it.keyId + "|" + it.model }) { b ->
                BucketRow(b)
            }
        }
    }
}

@Composable
private fun BucketRow(b: BucketSnapshot) {
    val healthColor = when {
        b.isolationRemainingMs > 0 -> SP.Rose
        b.cooldownRemainingMs > 0 -> SP.Amber
        b.healthScore >= 80 -> SP.Emerald
        else -> SP.Cyan
    }
    serverCard(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(healthColor))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("${b.providerName} · ${b.keyLabel.ifBlank { "密钥" }}", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = SP.Text)
                Text(b.model, fontSize = 11.sp, color = SP.Dim, fontFamily = FontFamily.Monospace)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text("${b.healthScore.asScore()} 分 · ${b.rpm}/${b.threshold} RPM", fontSize = 11.5.sp, color = SP.Text)
                Spacer(Modifier.height(2.dp))
                Text(
                    when {
                        b.isolationRemainingMs > 0 -> "隔离中 ${b.isolationRemainingMs / 1000}s"
                        b.cooldownRemainingMs > 0 -> "冷却中 ${b.cooldownRemainingMs / 1000}s"
                        b.healAction != null -> "自愈：${b.healAction}"
                        else -> "成功率 ${(b.successRate * 100).toInt()}% · TTFB ${b.avgTtfb.asScore()}s"
                    },
                    fontSize = 10.5.sp, color = healthColor,
                )
            }
        }
    }
}

@Composable
private fun ServerProviders(controller: ServerController) {
    var showEditor by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<ProviderConfig?>(null) }
    var showBackup by remember { mutableStateOf(false) }
    var showImport by remember { mutableStateOf(false) }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 28.dp, end = 28.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${controller.config.providers.size} 个上游渠道", fontSize = 12.sp, color = SP.Dim, modifier = Modifier.weight(1f))
                OutlinedButton(onClick = { showBackup = true }, shape = RoundedCornerShape(50), colors = ButtonDefaults.outlinedButtonColors(contentColor = SP.Text)) {
                    Text("备份", fontSize = 12.sp)
                }
                Spacer(Modifier.width(8.dp))
                OutlinedButton(onClick = { showImport = true }, shape = RoundedCornerShape(50), colors = ButtonDefaults.outlinedButtonColors(contentColor = SP.Text)) {
                    Text("导入", fontSize = 12.sp)
                }
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = { editing = null; showEditor = true },
                    shape = RoundedCornerShape(50),
                    colors = ButtonDefaults.buttonColors(containerColor = SP.Accent, contentColor = Color.White),
                ) {
                    Icon(AppIcons.Add, null, Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("添加渠道", fontSize = 12.sp)
                }
            }
        }
        if (controller.config.providers.isEmpty()) {
            item {
                serverCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(22.dp)) {
                        Text("还没有配置上游渠道", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = SP.Text)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "添加 OpenAI 兼容 / Anthropic / Gemini / Ollama 渠道并填入 API Key；服务端负责选 key、协议转换、重试与流式续传，客户端无需任何密钥配置。",
                            fontSize = 12.sp, color = SP.Dim, lineHeight = 19.sp,
                        )
                    }
                }
            }
        }
        items(controller.config.providers, key = { it.id }) { p ->
            serverCard(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(38.dp).clip(RoundedCornerShape(11.dp)).background(SP.AccentSoft),
                        contentAlignment = Alignment.Center,
                    ) { Icon(AppIcons.Bolt, null, Modifier.size(18.dp), tint = SP.Accent) }
                    Spacer(Modifier.width(13.dp))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(p.name.ifBlank { "未命名渠道" }, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = SP.Text)
                            Spacer(Modifier.width(8.dp))
                            Text(p.protocol.name, fontSize = 10.sp, color = SP.Accent,
                                modifier = Modifier.clip(RoundedCornerShape(50)).background(SP.AccentSoft).padding(horizontal = 7.dp, vertical = 2.dp))
                            if (!p.enabled) {
                                Spacer(Modifier.width(6.dp))
                                Text("已停用", fontSize = 10.sp, color = SP.Amber,
                                    modifier = Modifier.clip(RoundedCornerShape(50)).background(SP.Amber.copy(alpha = 0.14f)).padding(horizontal = 7.dp, vertical = 2.dp))
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(p.baseUrl, fontSize = 11.sp, color = SP.Dim, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.height(3.dp))
                        val models = controller.engine.providerModels(p, controller.catalog)
                        Text("${p.keys.count { it.enabled && it.apiKey.isNotBlank() }} 个启用密钥 · ${models.size} 个模型",
                            fontSize = 11.sp, color = SP.Faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    TextButton(onClick = { editing = p; showEditor = true }) { Text("编辑", fontSize = 12.sp, color = SP.Accent) }
                    TextButton(onClick = { controller.saveProvider(p.copy(enabled = !p.enabled)) }) {
                        Text(if (p.enabled) "停用" else "启用", fontSize = 12.sp, color = SP.Dim)
                    }
                    TextButton(onClick = { controller.deleteProvider(p.id) }) { Text("删除", fontSize = 12.sp, color = SP.Rose) }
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

@Composable
private fun ServerKeys(controller: ServerController, buckets: List<BucketSnapshot>, refs: List<KeyRef>) {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 28.dp, end = 28.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (refs.isEmpty()) {
            item {
                serverCard(Modifier.fillMaxWidth()) {
                    Text("密钥池为空：请先在上游渠道中添加并启用至少一个 API Key。",
                        fontSize = 12.5.sp, color = SP.Dim, modifier = Modifier.padding(20.dp))
                }
            }
        }
        items(refs, key = { it.providerId + "|" + it.keyId }) { ref ->
            val bucket = buckets.filter { it.providerId == ref.providerId && it.keyId == ref.keyId }.maxByOrNull { it.totalRequests }
            val deactivated = controller.engine.scheduler.autoDeactivatedReason(ref.keyId)
            serverCard(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(SP.PanelHi),
                        contentAlignment = Alignment.Center,
                    ) { Text(ref.label.take(1).ifBlank { "K" }, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = SP.Accent) }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("${ref.providerName} · ${ref.label.ifBlank { "密钥" }}", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = SP.Text)
                        Spacer(Modifier.height(3.dp))
                        Text("${ref.apiKey.take(6)}••••${ref.apiKey.takeLast(4)} · 权重 ${(ref.weight * 100).toInt() / 100.0} · 阈值 ${ref.switchThreshold.takeIf { it > 0 } ?: 38} RPM",
                            fontSize = 11.sp, color = SP.Dim, fontFamily = FontFamily.Monospace)
                        if (bucket != null) {
                            Spacer(Modifier.height(4.dp))
                            Text("健康 ${bucket.healthScore.asScore()} · 成功 ${bucket.totalSuccess}/${bucket.totalRequests} · 连续429 ${bucket.consecutive429} · 连续5xx ${bucket.consecutive5xx}",
                                fontSize = 10.5.sp, color = SP.Faint)
                        }
                    }
                    if (deactivated != null) {
                        Text("已自动停用：$deactivated", fontSize = 11.sp, color = SP.Amber)
                        Spacer(Modifier.width(8.dp))
                        TextButton(onClick = { controller.engine.scheduler.activateKey(ref.keyId); controller.tick() }) {
                            Text("重新启用", fontSize = 12.sp, color = SP.Accent)
                        }
                    } else if (bucket != null && (bucket.isolationRemainingMs > 0 || bucket.cooldownRemainingMs > 0)) {
                        TextButton(onClick = {
                            controller.engine.scheduler.unfreezeBucket(bucket.providerId, bucket.keyId, bucket.model)
                            controller.tick()
                        }) { Text("解除冻结", fontSize = 12.sp, color = SP.Accent) }
                    }
                }
            }
        }
    }
}

@Composable
private fun ServerAlgorithms(algorithms: List<AlgorithmInfo>) {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 28.dp, end = 28.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(algorithms, key = { it.index }) { a ->
            serverCard(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(34.dp).clip(RoundedCornerShape(10.dp)).background(SP.AccentSoft),
                        contentAlignment = Alignment.Center,
                    ) { Text("%02d".format(a.index + 1), fontSize = 11.sp, fontWeight = FontWeight.Bold, color = SP.Accent, fontFamily = FontFamily.Monospace) }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(a.name, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = SP.Text)
                            Spacer(Modifier.width(8.dp))
                            Text(a.category, fontSize = 10.sp, color = SP.Violet,
                                modifier = Modifier.clip(RoundedCornerShape(50)).background(SP.Violet.copy(alpha = 0.14f)).padding(horizontal = 7.dp, vertical = 2.dp))
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(a.description, fontSize = 11.5.sp, color = SP.Dim, lineHeight = 17.sp)
                    }
                    Spacer(Modifier.width(14.dp))
                    Text(a.metric, fontSize = 10.5.sp, color = SP.Faint, fontFamily = FontFamily.Monospace)
                }
            }
        }
    }
}

@Composable
private fun ServerLogs(logs: List<DispatchLogEntry>) {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 28.dp, end = 28.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (logs.isEmpty()) {
            item {
                serverCard(Modifier.fillMaxWidth()) {
                    Text("暂无调度日志。客户端发起对话后会在此显示每次选 key、重试、续传与自愈记录。",
                        fontSize = 12.5.sp, color = SP.Dim, modifier = Modifier.padding(20.dp))
                }
            }
        }
        items(logs) { log ->
            val color = when (log.level.uppercase()) {
                "ERROR", "ERR" -> SP.Rose
                "WARN", "WARNING" -> SP.Amber
                else -> SP.Emerald
            }
            serverCard(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(log.level.uppercase(), fontSize = 9.5.sp, fontWeight = FontWeight.Bold, color = color,
                        modifier = Modifier.width(46.dp))
                    Column(Modifier.weight(1f)) {
                        Text(log.message, fontSize = 12.sp, color = SP.Text)
                        Text("${log.model}${if (log.keyLabel.isNotBlank()) " · ${log.keyLabel}" else ""}", fontSize = 10.5.sp, color = SP.Faint)
                    }
                    Text(formatClock(log.time), fontSize = 10.5.sp, color = SP.Faint, fontFamily = FontFamily.Monospace)
                }
            }
        }
    }
}

@Composable
private fun ServerServiceTab(controller: ServerController, overview: SchedulerOverview) {
    var host by remember(controller.serverSettings) { mutableStateOf(controller.serverSettings.host) }
    var port by remember(controller.serverSettings) { mutableStateOf(controller.serverSettings.port.toString()) }
    var token by remember(controller.serverSettings) { mutableStateOf(controller.serverSettings.accessToken) }
    var maxRetries by remember(controller.config.settings) { mutableStateOf(controller.config.settings.maxRetries.toString()) }
    var streamResume by remember(controller.config.settings) { mutableStateOf(controller.config.settings.streamResumeEnabled) }
    var systemPrompt by remember(controller.config.settings) { mutableStateOf(controller.config.settings.systemPrompt) }
    var testMsg by remember { mutableStateOf<String?>(null) }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 28.dp, end = 28.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            serverCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(20.dp)) {
                    Text("HTTP 服务监听", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = SP.Text)
                    Spacer(Modifier.height(4.dp))
                    Text("修改后会立即重启服务；Ubuntu 防火墙需放行该端口供局域网客户端访问。", fontSize = 11.5.sp, color = SP.Dim)
                    Spacer(Modifier.height(14.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedTextField(host, { host = it }, label = { Text("监听地址") }, singleLine = true,
                            modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp))
                        OutlinedTextField(port, { port = it.filter(Char::isDigit) }, label = { Text("端口") }, singleLine = true,
                            modifier = Modifier.width(140.dp), shape = RoundedCornerShape(12.dp))
                    }
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(token, { token = it }, label = { Text("访问令牌（留空则无需鉴权）") }, singleLine = true,
                        modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp))
                    Spacer(Modifier.height(12.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Button(
                            onClick = {
                                val p = port.toIntOrNull() ?: 8787
                                controller.updateServerSettings(host, p, token)
                                testMsg = if (controller.serverRunning) "服务已重启：${controller.serverSettings.host}:${controller.serverSettings.port}" else "启动失败：${controller.serverError ?: "未知错误"}"
                            },
                            shape = RoundedCornerShape(50),
                            colors = ButtonDefaults.buttonColors(containerColor = SP.Accent, contentColor = Color.White),
                        ) { Text("保存并重启服务", fontSize = 12.5.sp) }
                        Spacer(Modifier.width(12.dp))
                        val status = controller.serverError
                        Text(
                            if (status != null) "监听失败：$status" else (testMsg ?: "当前状态：${if (controller.serverRunning) "运行中" else "未启动"}"),
                            fontSize = 11.5.sp, color = if (status != null) SP.Rose else SP.Dim,
                        )
                    }
                    Spacer(Modifier.height(14.dp))
                    Text("客户端连接地址", fontSize = 11.sp, color = SP.Faint)
                    Spacer(Modifier.height(6.dp))
                    val entries = (controller.lanAddresses().map { it to "局域网" } + ("127.0.0.1" to "本机")).distinctBy { it.first }
                    entries.forEach { (ip, tag) ->
                        val url = "http://$ip:${controller.serverSettings.port}"
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(9.dp))
                                .background(SP.PanelHi).clickable { copyText(url); controller.notice = "已复制 $url" }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(tag, fontSize = 10.sp, color = SP.Accent, modifier = Modifier.width(48.dp))
                            Text(url, fontSize = 12.sp, color = SP.Text, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f))
                            Text("复制", fontSize = 11.sp, color = SP.Dim)
                        }
                    }
                }
            }
        }
        item {
            serverCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(20.dp)) {
                    Text("网关默认参数", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = SP.Text)
                    Spacer(Modifier.height(12.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedTextField(maxRetries, { maxRetries = it.filter(Char::isDigit) }, label = { Text("失败最大重试次数") },
                            singleLine = true, modifier = Modifier.width(180.dp), shape = RoundedCornerShape(12.dp))
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Switch(checked = streamResume, onCheckedChange = { streamResume = it })
                                Spacer(Modifier.width(8.dp))
                                Text("流式断线自动续传", fontSize = 12.sp, color = SP.Text)
                            }
                            Text("上游中途断开时从已生成位置继续请求，减少重复 token 消耗", fontSize = 10.5.sp, color = SP.Faint)
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(systemPrompt, { systemPrompt = it }, label = { Text("服务端默认系统提示词（客户端可覆盖）") },
                        modifier = Modifier.fillMaxWidth(), minLines = 2, maxLines = 5, shape = RoundedCornerShape(12.dp))
                    Spacer(Modifier.height(12.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Button(
                            onClick = {
                                controller.updateSettings(controller.config.settings.copy(
                                    maxRetries = (maxRetries.toIntOrNull() ?: 3).coerceIn(0, 12),
                                    streamResumeEnabled = streamResume,
                                    systemPrompt = systemPrompt,
                                ))
                                testMsg = "已保存网关默认参数"
                            },
                            shape = RoundedCornerShape(50),
                            colors = ButtonDefaults.buttonColors(containerColor = SP.Accent, contentColor = Color.White),
                        ) { Text("保存参数", fontSize = 12.5.sp) }
                        Spacer(Modifier.width(12.dp))
                        OutlinedButton(
                            onClick = {
                                controller.engine.scheduler.resetAllState()
                                controller.engine.resumeRegistry.clear()
                                controller.tick()
                                testMsg = "已重置全部调度状态与续传缓存"
                            },
                            shape = RoundedCornerShape(50),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = SP.Text),
                        ) { Text("重置调度状态", fontSize = 12.sp) }
                        Spacer(Modifier.width(12.dp))
                        Text("累计请求 ${overview.totalRequests} · 算法 ${overview.algorithms.size} 种", fontSize = 11.sp, color = SP.Faint)
                    }
                }
            }
        }
    }
}

private fun formatClock(ms: Long): String =
    java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault())
        .format(java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss"))