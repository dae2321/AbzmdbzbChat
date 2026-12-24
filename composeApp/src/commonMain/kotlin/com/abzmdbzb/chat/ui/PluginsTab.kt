package com.abzmdbzb.chat.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.abzmdbzb.chat.APP_VERSION_NAME
import com.abzmdbzb.chat.AppController
import com.abzmdbzb.chat.PLUGIN_MARKET_REPO
import com.abzmdbzb.chat.core.kernel.FiberState
import com.abzmdbzb.chat.core.plugin.ExternalPluginInfo
import com.abzmdbzb.chat.core.plugin.PluginInfo
import com.abzmdbzb.chat.core.plugin.PluginMarketEntry
import com.abzmdbzb.chat.core.store.openExternalUrl
import com.abzmdbzb.chat.ui.theme.AppColors
import com.abzmdbzb.chat.ui.theme.appMonoFont
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

private val prettyJson = Json { prettyPrint = true; encodeDefaults = true }

private fun pluginTitle(id: String): String = when (id) {
    "core.storage" -> "存储服务"
    "core.http" -> "HTTP 传输层"
    "core.scheduler" -> "16 算法密钥调度"
    "core.models" -> "多协议适配器"
    "core.gateway" -> "内置网关引擎"
    "core.tools" -> "工具注册表"
    "tools.builtin" -> "内置工具（文件 / 终端 / 浏览器）"
    "ui.pages" -> "页面注册表"
    "ui.chat" -> "对话页面"
    "ui.admin" -> "网关后台页面"
    "ui.admin.plugins" -> "设置与扩展页面"
    else -> id
}

private fun stateLabel(state: FiberState?): String = when (state) {
    FiberState.ACTIVE -> "运行中"
    FiberState.INACTIVE -> "未激活 · 缺少依赖"
    FiberState.LOADING -> "加载中"
    FiberState.ERROR -> "启动失败"
    FiberState.UNLOADING -> "卸载中"
    FiberState.DISPOSED -> "已销毁"
    null -> "未挂载"
}

private fun stateColor(state: FiberState?): Color = when (state) {
    FiberState.ACTIVE -> AppColors.Emerald
    FiberState.INACTIVE -> AppColors.Amber
    FiberState.ERROR -> AppColors.Rose
    else -> AppColors.Sky
}

@Composable
fun PluginsTab(controller: AppController) {
    val colors = MaterialTheme.colorScheme
    val manager = controller.pluginManager
    val tick = controller.ticker
    val infos = remember(tick) { manager.infos() }
    val services = remember(tick) { manager.serviceNames() }
    val tools = remember(tick) { manager.toolRegistry?.list()?.map { it.name } ?: emptyList() }
    val active = infos.count { it.row.enabled && it.state == FiberState.ACTIVE }
    val errors = infos.count { it.row.enabled && it.state == FiberState.ERROR }
    val inactive = infos.count { it.row.enabled && it.state == FiberState.INACTIVE }
    val external = remember(tick) { controller.externalPluginInfos() }
    val market = controller.pluginMarket

    var installEntry by remember { mutableStateOf<PluginMarketEntry?>(null) }
    var uninstallTarget by remember { mutableStateOf<ExternalPluginInfo?>(null) }
    var configTarget by remember { mutableStateOf<ExternalPluginInfo?>(null) }
    var pluginUrl by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        if (controller.pluginMarket == null && !controller.pluginMarketLoading) {
            controller.refreshPluginMarket()
        }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        StudioPageHeader(
            title = "插件与市场",
            subtitle = "外部插件拥有完整宿主权限：可修改设置、主题、系统提示词、文件、网络与命令；同一个 .abzplugin 包同时支持 Android 与桌面端。",
        )

        controller.pluginMarketError?.let { StudioNotice(it, ok = false) }
        controller.pluginMarketMessage?.let { StudioNotice(it, ok = true) }

        // ---- 插件市场 ----
        StudioPanel(
            title = "插件市场",
            subtitle = "GitHub · $PLUGIN_MARKET_REPO · 客户端 v$APP_VERSION_NAME",
            trailing = {
                StudioButton(
                    if (controller.pluginMarketLoading) "加载中…" else "刷新",
                    compact = true,
                    leadingIcon = AppIcons.Refresh,
                    enabled = !controller.pluginMarketLoading,
                    onClick = { controller.refreshPluginMarket() },
                )
            },
        ) {
            when {
                controller.pluginMarketLoading && market == null -> {
                    Text("正在读取 GitHub 插件市场…", fontSize = 12.sp, color = colors.onSurfaceVariant)
                }
                market == null -> {
                    Text(
                        "暂无市场数据。检查网络或点击右上角刷新。",
                        fontSize = 12.sp, color = colors.onSurfaceVariant,
                    )
                }
                market.plugins.isEmpty() -> {
                    Text("市场里还没有插件。", fontSize = 12.sp, color = colors.onSurfaceVariant)
                }
                else -> {
                    Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
                        market.plugins.forEachIndexed { index, entry ->
                            val installed = external.firstOrNull { it.manifest.id == entry.id }
                            val hasUpdate = installed != null &&
                                com.abzmdbzb.chat.compareAppVersions(entry.version, installed.manifest.version) > 0
                            val busy = controller.pluginBusyId == entry.id
                            MarketEntryRow(
                                entry = entry,
                                installedVersion = installed?.let { it.manifest.version },
                                hasUpdate = hasUpdate,
                                busy = busy,
                                anyBusy = controller.pluginBusyId != null,
                                onInstall = { installEntry = entry },
                            )
                            if (index != market.plugins.lastIndex) StudioDivider()
                        }
                    }
                }
            }
        }

        // ---- 已安装扩展 ----
        StudioPanel(
            title = "已安装扩展",
            subtitle = "启停后立即热加载；插件私有数据保存在应用数据目录，可在配置中查看或修改 JSON",
        ) {
            if (external.isEmpty()) {
                Text(
                    "还没有安装外部插件。从上方插件市场安装，或在下方粘贴 .abzplugin 链接 / 配置内容。",
                    fontSize = 12.sp, lineHeight = 18.sp, color = colors.onSurfaceVariant,
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
                    external.forEachIndexed { index, info ->
                        ExternalPluginRow(
                            controller = controller,
                            info = info,
                            hasUpdate = controller.pluginHasUpdate(info),
                            anyBusy = controller.pluginBusyId != null,
                            onToggle = { controller.setExternalPluginEnabled(info.manifest.id, it) },
                            onReload = { controller.reloadExternalPlugin(info.manifest.id) },
                            onConfig = { configTarget = info },
                            onUninstall = { uninstallTarget = info },
                        )
                        if (index != external.lastIndex) StudioDivider()
                    }
                }
            }
        }

        // ---- 从链接安装 ----
        StudioPanel(
            title = "从链接安装",
            subtitle = "粘贴 .abzplugin（UTF-8 JSON）的 raw 链接，适合移动端直接安装或测试自己发布的插件",
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                StudioTextField(
                    value = pluginUrl,
                    onValueChange = { pluginUrl = it },
                    label = ".abzplugin 链接",
                    placeholder = "https://raw.githubusercontent.com/.../packages/example.abzplugin",
                    mono = true,
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    StudioButton(
                        if (controller.pluginBusyId == "__url__") "正在安装…" else "下载并安装",
                        primary = true,
                        compact = true,
                        enabled = pluginUrl.isNotBlank() && controller.pluginBusyId == null,
                        onClick = { controller.installPluginFromUrl(pluginUrl) },
                    )
                    Text("安装前会再确认完全权限", fontSize = 11.5.sp, color = colors.onSurfaceVariant)
                }
            }
        }

        // ---- 插件制作 ----
        StudioPanel(
            title = "插件制作",
            subtitle = "已自动安装技能 abzmdbzb-plugin-creator（写入 skills 目录）；插件使用全球一致的 JS 宿主 API",
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "一个 .abzplugin 就是 JSON：{ manifest, files }。入口 index.js 可使用 abz.on / abz.action / abz.app / abz.config / abz.storage / abz.fs / abz.http / abz.exec。",
                    fontSize = 12.sp, lineHeight = 19.sp, color = colors.onSurface,
                )
                Text(
                    "权限模型为完全信任（permissions: [\"*\"]）：脚本可以读写客户端配置、主题、提示词、本地文件、网络与系统命令。只在确认来源可信时安装。",
                    fontSize = 11.5.sp, lineHeight = 18.sp, color = colors.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StudioButton("打开插件市场仓库", compact = true, leadingIcon = AppIcons.Globe, onClick = {
                        openExternalUrl("https://github.com/$PLUGIN_MARKET_REPO")
                    })
                    StudioButton("查看插件制作 Skill", compact = true, onClick = {
                        openExternalUrl("https://github.com/$PLUGIN_MARKET_REPO/blob/main/skills/abzmdbzb-plugin-creator/SKILL.md")
                    })
                }
            }
        }

        // ---- 内置微内核 ----
        Text(
            "内置微内核（Cordis 风格）",
            fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
        )

        StudioPanel {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                KernelStat("运行中", active, AppColors.Emerald, Modifier.weight(1f))
                Box(Modifier.width(1.dp).height(30.dp).background(colors.outlineVariant))
                KernelStat("缺依赖", inactive, AppColors.Amber, Modifier.weight(1f))
                Box(Modifier.width(1.dp).height(30.dp).background(colors.outlineVariant))
                KernelStat("启动错误", errors, AppColors.Rose, Modifier.weight(1f))
            }
            Spacer(Modifier.height(14.dp))
            StudioDivider()
            Spacer(Modifier.height(10.dp))
            Text("已提供内核服务", fontSize = 11.sp, color = colors.onSurfaceVariant)
            Spacer(Modifier.height(3.dp))
            Text(
                if (services.isEmpty()) "—" else services.joinToString("  ·  "),
                fontSize = 11.5.sp, color = colors.onSurface, fontFamily = appMonoFont(), lineHeight = 18.sp,
            )
            if (tools.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text("已注册工具 ${tools.size} 个", fontSize = 11.sp, color = colors.onSurfaceVariant)
            }
        }

        StudioPanel(contentPadding = PaddingValues(0.dp)) {
            infos.forEachIndexed { index, info ->
                PluginRow(controller, info)
                if (index != infos.lastIndex) StudioDivider(indent = 20.dp)
            }
        }

        Text(
            "外部插件在独立 JS 引擎中运行并与宿主共享进程；关闭或卸载插件会立即停止其脚本并移除后续 hook 调用。",
            fontSize = 11.5.sp, lineHeight = 18.sp, color = colors.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }

    installEntry?.let { entry ->
        FullPermissionDialog(
            entry = entry,
            onDismiss = { installEntry = null },
            onConfirm = {
                installEntry = null
                controller.installMarketplacePlugin(entry)
            },
        )
    }
    uninstallTarget?.let { info ->
        StudioDialog(
            title = "卸载 ${info.manifest.name}",
            subtitle = "将删除插件文件与插件私有数据，配置中的 hook 会立即失效。",
            onDismiss = { uninstallTarget = null },
            width = 460.dp,
            icon = AppIcons.Delete,
            headerTint = AppColors.Rose,
            footer = {
                StudioButton("取消", compact = true, onClick = { uninstallTarget = null })
                StudioButton("确认卸载", compact = true, danger = true, onClick = {
                    val id = info.manifest.id
                    uninstallTarget = null
                    controller.uninstallExternalPlugin(id)
                })
            },
        ) {
            Text("插件 ID：${info.manifest.id}", fontSize = 12.sp, color = colors.onSurfaceVariant, fontFamily = appMonoFont())
        }
    }
    configTarget?.let { info ->
        ExternalPluginConfigDialog(controller, info) { configTarget = null }
    }
}

@Composable
private fun MarketEntryRow(
    entry: PluginMarketEntry,
    installedVersion: String?,
    hasUpdate: Boolean,
    busy: Boolean,
    anyBusy: Boolean,
    onInstall: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(entry.name.ifBlank { entry.id }, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
                    StudioBadge("v${entry.version}", color = AppColors.Sky, mono = true)
                    if (hasUpdate) StudioBadge("可更新", color = AppColors.Amber)
                    else if (installedVersion != null) StudioBadge("已安装", color = AppColors.Emerald)
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    listOf(entry.author.takeIf { it.isNotBlank() }?.let { "by $it" }, entry.id).filterNotNull().joinToString(" · "),
                    fontSize = 11.sp, fontFamily = appMonoFont(), color = colors.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            StudioButton(
                when {
                    busy -> "安装中…"
                    hasUpdate -> "更新"
                    installedVersion != null -> "重装"
                    else -> "安装"
                },
                compact = true,
                primary = hasUpdate || installedVersion == null,
                enabled = !anyBusy,
                onClick = onInstall,
            )
        }
        if (entry.description.isNotBlank()) {
            Spacer(Modifier.height(5.dp))
            Text(entry.description, fontSize = 12.sp, lineHeight = 18.sp, color = colors.onSurfaceVariant)
        }
        Spacer(Modifier.height(5.dp))
        Text(
            "完全权限 · 支持 ${if (entry.platforms.isEmpty()) "Android / 桌面端" else entry.platforms.joinToString(" / ")}" +
                if (entry.tags.isNotEmpty()) " · ${entry.tags.joinToString(" · ")}" else "",
            fontSize = 10.5.sp, color = colors.onSurfaceVariant,
        )
    }
}

@Composable
private fun ExternalPluginRow(
    controller: AppController,
    info: ExternalPluginInfo,
    hasUpdate: Boolean,
    anyBusy: Boolean,
    onToggle: (Boolean) -> Unit,
    onReload: () -> Unit,
    onConfig: () -> Unit,
    onUninstall: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val m = info.manifest
    val statusColor = when {
        info.error != null -> AppColors.Rose
        info.running -> AppColors.Emerald
        else -> colors.onSurfaceVariant
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(m.name, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
                    StudioBadge("v${m.version}", color = AppColors.Sky, mono = true)
                    StudioBadge(
                        if (info.error != null) "出错" else if (info.running) "运行中" else "已停用",
                        color = statusColor,
                    )
                    if (hasUpdate) StudioBadge("可更新", color = AppColors.Amber)
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    listOf(m.author.takeIf { it.isNotBlank() }?.let { "by $it" }, m.id).filterNotNull().joinToString(" · "),
                    fontSize = 11.sp, fontFamily = appMonoFont(), color = colors.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            StudioSwitch(checked = info.enabled, onCheckedChange = onToggle)
        }
        if (m.description.isNotBlank()) {
            Spacer(Modifier.height(5.dp))
            Text(m.description, fontSize = 12.sp, lineHeight = 18.sp, color = colors.onSurfaceVariant)
        }
        info.error?.let {
            Spacer(Modifier.height(7.dp))
            StudioNotice(it, ok = false)
        }
        info.lastLog?.takeIf { it.isNotBlank() }?.let {
            Spacer(Modifier.height(6.dp))
            Text("日志：$it", fontSize = 10.5.sp, lineHeight = 16.sp, color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (info.actions.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                info.actions.forEach { action ->
                    StudioButton(action.label, compact = true, enabled = info.running, onClick = {
                        controller.invokeExternalPluginAction(info.manifest.id, action.id)
                    })
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("完全权限", fontSize = 10.5.sp, color = AppColors.Amber)
            Spacer(Modifier.weight(1f))
            StudioButton("重载", compact = true, leadingIcon = AppIcons.Refresh, enabled = !anyBusy, onClick = onReload)
            StudioButton("配置", compact = true, enabled = !anyBusy, onClick = onConfig)
            StudioButton("卸载", compact = true, danger = true, enabled = !anyBusy, onClick = onUninstall)
        }
        // 可点击的动作在此行下方按插件执行（通过 LaunchedEffect 不适用；改用回传）
    }
}

// 插件动作按钮在 ExternalPluginRow 中直接通过 controller 触发。

@Composable
private fun FullPermissionDialog(entry: PluginMarketEntry, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    StudioDialog(
        title = "安装 ${entry.name.ifBlank { entry.id }} v${entry.version}",
        subtitle = "该插件以完全信任模式运行，可修改客户端任何设置、文件与系统命令。",
        onDismiss = onDismiss,
        width = 500.dp,
        icon = AppIcons.Shield,
        headerTint = AppColors.Amber,
        footer = {
            StudioButton("取消", compact = true, onClick = onDismiss)
            StudioButton("信任并安装", primary = true, compact = true, onClick = onConfirm)
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(entry.description.ifBlank { "（无描述）" }, fontSize = 12.5.sp, lineHeight = 19.sp, color = colors.onSurface)
            StudioNotice("权限：完全宿主权限 · 可写设置 / 读写文件 / 发网络请求 / 执行命令", ok = false)
            Text(
                "作者：${entry.author.ifBlank { "未知" }} · 插件 ID：${entry.id}",
                fontSize = 11.sp, fontFamily = appMonoFont(), color = colors.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ExternalPluginConfigDialog(controller: AppController, info: ExternalPluginInfo, onDismiss: () -> Unit) {
    var text by remember(info.manifest.id) { mutableStateOf(prettyJson.encodeToString(JsonObject.serializer(), info.config)) }
    var error by remember { mutableStateOf<String?>(null) }
    StudioDialog(
        title = "${info.manifest.name} 配置",
        subtitle = "插件配置是 JSON 对象；保存后会重新加载插件使配置生效",
        onDismiss = onDismiss,
        width = 560.dp,
        icon = AppIcons.Tune,
        footer = {
            StudioButton("取消", compact = true, onClick = onDismiss)
            StudioButton("保存并重载", primary = true, compact = true, onClick = {
                controller.updateExternalPluginConfig(info.manifest.id, text).fold(
                    onSuccess = { onDismiss() },
                    onFailure = { error = it.message ?: "保存失败" },
                )
            })
        },
    ) {
        StudioTextField(
            value = text,
            onValueChange = { text = it; error = null },
            label = "插件配置 JSON",
            minLines = 6, maxLines = 14, singleLine = false, mono = true,
            isError = error != null,
        )
        error?.let { StudioNotice(it, ok = false) }
    }
}

@Composable
private fun KernelStat(label: String, count: Int, color: Color, modifier: Modifier = Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(count.toString(), fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = color)
        Spacer(Modifier.height(3.dp))
        Text(label, fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun PluginRow(controller: AppController, info: PluginInfo) {
    val colors = MaterialTheme.colorScheme
    val manager = controller.pluginManager
    var showConfig by remember { mutableStateOf(false) }
    val row = info.row
    val statusColor = if (row.enabled) stateColor(info.state) else colors.onSurfaceVariant

    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(pluginTitle(row.plugin), fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
                    StudioBadge(if (row.enabled) stateLabel(info.state) else "已停用", color = statusColor)
                }
                Spacer(Modifier.height(3.dp))
                Text(row.id, fontSize = 11.sp, fontFamily = appMonoFont(), color = colors.onSurfaceVariant)
            }
            StudioSwitch(
                checked = row.enabled,
                onCheckedChange = { enabled ->
                    manager.setEnabled(row.id, enabled)
                    controller.notice = if (enabled) "已启用 ${pluginTitle(row.plugin)}" else "已停用 ${pluginTitle(row.plugin)}"
                    controller.tick()
                },
            )
        }
        if (info.inject.isNotEmpty() || info.provides.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            if (info.inject.isNotEmpty()) {
                Text("依赖：${info.inject.joinToString(" · ")}", fontSize = 11.sp, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (info.provides.isNotEmpty()) {
                Text("提供：${info.provides.joinToString(" · ")}", fontSize = 11.sp, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        info.error?.let {
            Spacer(Modifier.height(8.dp))
            StudioNotice(it, ok = false)
        }
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Spacer(Modifier.weight(1f))
            StudioButton("重载", compact = true, leadingIcon = AppIcons.Refresh, onClick = {
                val result = manager.restart(row.id)
                controller.notice = result.fold(
                    onSuccess = { "已重载 ${pluginTitle(row.plugin)}" },
                    onFailure = { "重载失败：${it.message}" },
                )
                controller.tick()
            })
            StudioButton("配置", compact = true, onClick = { showConfig = true })
        }
    }

    if (showConfig) ConfigDialog(controller, info) { showConfig = false }
}

@Composable
private fun ConfigDialog(controller: AppController, info: PluginInfo, onDismiss: () -> Unit) {
    val manager = controller.pluginManager
    var text by remember { mutableStateOf(prettyJson.encodeToString(JsonObject.serializer(), info.row.config)) }
    var error by remember { mutableStateOf<String?>(null) }

    StudioDialog(
        title = "${pluginTitle(info.row.plugin)} 配置",
        subtitle = "JSON 对象 · 保存时执行 schema 校验并热重载插件",
        onDismiss = onDismiss,
        width = 580.dp,
        icon = AppIcons.Tune,
        footer = {
            StudioButton("取消", onClick = onDismiss, compact = true)
            StudioButton("保存并重启", primary = true, compact = true, onClick = {
                val parsed = try {
                    Json.parseToJsonElement(text) as? JsonObject
                } catch (_: Throwable) {
                    null
                }
                if (parsed == null) {
                    error = "请输入合法的 JSON 对象"
                } else {
                    val result = manager.updateConfig(info.row.id, parsed)
                    result.fold(
                        onSuccess = {
                            controller.notice = "已保存配置并热重载 ${pluginTitle(info.row.plugin)}"
                            controller.tick()
                            onDismiss()
                        },
                        onFailure = { error = it.message ?: "配置校验失败" },
                    )
                }
            })
        },
    ) {
        StudioTextField(
            value = text,
            onValueChange = { text = it; error = null },
            label = "插件配置 JSON",
            minLines = 6, maxLines = 14, singleLine = false,
            mono = true,
            isError = error != null,
        )
        error?.let { StudioNotice(it, ok = false) }
    }
}