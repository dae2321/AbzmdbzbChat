package com.abzmdbzb.chat.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.abzmdbzb.chat.AppController
import com.abzmdbzb.chat.core.kernel.FiberState
import com.abzmdbzb.chat.core.plugin.PluginInfo
import com.abzmdbzb.chat.ui.theme.AppColors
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
    "tools.builtin" -> "内置工具（时间 / 计算器 / 桌面文件·终端·网页）"
    "ui.pages" -> "页面注册表"
    "ui.chat" -> "对话页面"
    "ui.admin" -> "网关后台页面"
    "ui.admin.plugins" -> "设置与扩展页面（MCP / Skill / 插件）"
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
    // 读取 ticker 触发重组（内核状态变化时由 AppController 递增）
    val tick = controller.ticker
    val infos = remember(tick) { manager.infos() }
    val services = remember(tick) { manager.serviceNames() }
    val tools = remember(tick) { manager.toolRegistry?.list()?.map { it.name } ?: emptyList() }
    val active = infos.count { it.row.enabled && it.state == FiberState.ACTIVE }
    val errors = infos.count { it.row.enabled && it.state == FiberState.ERROR }
    val inactive = infos.count { it.row.enabled && it.state == FiberState.INACTIVE }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = colors.surfaceContainerHigh,
                border = BorderStroke(1.dp, colors.outline),
            ) {
                Column(Modifier.fillMaxWidth().padding(14.dp)) {
                    Text("Cordis 微内核 · 一切皆插件", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = colors.onSurface)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "内核只负责插件加载/卸载与依赖：服务提供方卸载时，依赖它的插件会级联失活；重新启用后自动恢复。存储、HTTP、协议、调度、网关、工具、页面都是这里的插件行。",
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        color = colors.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MiniStat("运行中", active, AppColors.Emerald)
                        Spacer(Modifier.width(8.dp))
                        MiniStat("缺依赖", inactive, AppColors.Amber)
                        Spacer(Modifier.width(8.dp))
                        MiniStat("错误", errors, AppColors.Rose)
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "已提供服务：${if (services.isEmpty()) "—" else services.joinToString(" · ")}",
                        fontSize = 11.sp,
                        color = colors.onSurfaceVariant,
                    )
                    Text(
                        "已注册工具：${if (tools.isEmpty()) "—" else tools.joinToString(" · ")}",
                        fontSize = 11.sp,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
        }
        items(infos, key = { it.row.id }) { info ->
            PluginCard(controller, info)
        }
        item {
            Text(
                "关闭插件会立即卸载它及其依赖方；再次打开会自动重新加载。修改配置以 JSON 输入，保存前会走 ConfigSchema 校验。",
                fontSize = 11.sp,
                lineHeight = 16.sp,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun MiniStat(label: String, count: Int, color: Color) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.background(colors.surface, RoundedCornerShape(50)).padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        androidx.compose.foundation.layout.Box(
            Modifier.background(color, androidx.compose.foundation.shape.CircleShape).padding(3.dp)
        )
        Spacer(Modifier.width(5.dp))
        Text("$label $count", fontSize = 11.5.sp, color = colors.onSurface)
    }
}

@Composable
private fun PluginCard(controller: AppController, info: PluginInfo) {
    val colors = MaterialTheme.colorScheme
    val manager = controller.pluginManager
    var showConfig by remember { mutableStateOf(false) }
    val row = info.row

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.outline),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(pluginTitle(row.plugin), fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
                    Spacer(Modifier.height(2.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            row.id,
                            fontSize = 10.5.sp,
                            fontFamily = FontFamily.Monospace,
                            color = colors.onSurfaceVariant,
                        )
                        Spacer(Modifier.width(8.dp))
                        val color = if (row.enabled) stateColor(info.state) else colors.onSurfaceVariant
                        Row(
                            Modifier.background(color.copy(alpha = 0.14f), RoundedCornerShape(50))
                                .padding(horizontal = 7.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            androidx.compose.foundation.layout.Box(
                                Modifier.background(color, androidx.compose.foundation.shape.CircleShape).padding(2.5.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                if (!row.enabled) "已停用" else stateLabel(info.state),
                                fontSize = 10.sp,
                                color = color,
                            )
                        }
                    }
                }
                Switch(
                    checked = row.enabled,
                    onCheckedChange = { enabled ->
                        controller.pluginManager.setEnabled(row.id, enabled)
                        controller.notice = if (enabled) "已启用 ${pluginTitle(row.plugin)}" else "已停用 ${pluginTitle(row.plugin)}"
                        controller.tick()
                    },
                )
            }
            if (info.inject.isNotEmpty() || info.provides.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                if (info.inject.isNotEmpty()) {
                    Text("依赖：${info.inject.joinToString(" · ")}", fontSize = 11.sp, color = colors.onSurfaceVariant)
                }
                if (info.provides.isNotEmpty()) {
                    Text("提供：${info.provides.joinToString(" · ")}", fontSize = 11.sp, color = colors.onSurfaceVariant)
                }
                if (info.effectCount > 0) {
                    Text("已登记资源：${info.effectCount} 项", fontSize = 11.sp, color = colors.onSurfaceVariant)
                }
            }
            if (info.error != null) {
                Spacer(Modifier.height(8.dp))
                Text(
                    info.error,
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                    color = colors.onErrorContainer,
                    modifier = Modifier.fillMaxWidth()
                        .background(colors.errorContainer, RoundedCornerShape(8.dp))
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                )
            }
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = {
                    val result = manager.restart(row.id)
                    controller.notice = result.fold(
                        onSuccess = { "已重载 ${pluginTitle(row.plugin)}" },
                        onFailure = { "重载失败：${it.message}" },
                    )
                    controller.tick()
                }) {
                    Icon(AppIcons.Refresh, null, Modifier.width(15.dp), tint = colors.primary)
                    Spacer(Modifier.width(4.dp))
                    Text("重载", fontSize = 12.5.sp)
                }
                TextButton(onClick = { showConfig = true }) {
                    Icon(AppIcons.Tune, null, Modifier.width(15.dp), tint = colors.primary)
                    Spacer(Modifier.width(4.dp))
                    Text("配置", fontSize = 12.5.sp)
                }
            }
        }
    }

    if (showConfig) {
        ConfigDialog(controller, info) { showConfig = false }
    }
}

@Composable
private fun ConfigDialog(controller: AppController, info: PluginInfo, onDismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val manager = controller.pluginManager
    var text by remember {
        mutableStateOf(prettyJson.encodeToString(JsonObject.serializer(), info.row.config))
    }
    var error by remember { mutableStateOf<String?>(null) }
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = colors.surface,
            border = BorderStroke(1.dp, colors.outline),
            shadowElevation = 10.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(18.dp)) {
                Text("${pluginTitle(info.row.plugin)} 配置", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = colors.onSurface)
                Spacer(Modifier.height(4.dp))
                Text(
                    "JSON 对象；保存时会校验 schema 并热重载插件",
                    fontSize = 11.5.sp,
                    color = colors.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it; error = null },
                    modifier = Modifier.fillMaxWidth(),
                    textStyle = androidx.compose.ui.text.TextStyle(fontSize = 12.5.sp, fontFamily = FontFamily.Monospace),
                    minLines = 5,
                    maxLines = 10,
                    shape = RoundedCornerShape(12.dp),
                    isError = error != null,
                )
                if (error != null) {
                    Spacer(Modifier.height(6.dp))
                    Text(error!!, fontSize = 11.5.sp, color = colors.error)
                }
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) { Text("取消") }
                    Spacer(Modifier.width(6.dp))
                    Button(
                        onClick = {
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
                        },
                        shape = RoundedCornerShape(12.dp),
                    ) { Text("保存并重启") }
                }
            }
        }
    }
}