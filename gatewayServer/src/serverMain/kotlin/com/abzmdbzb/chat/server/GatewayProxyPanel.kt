package com.abzmdbzb.chat.server

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.abzmdbzb.chat.core.remote.RemoteProxyActionRequest
import com.abzmdbzb.chat.core.remote.RemoteProxyActionResponse
import com.abzmdbzb.chat.core.remote.RemoteProxyConfigRequest
import com.abzmdbzb.chat.core.remote.RemoteProxyStatus
import com.abzmdbzb.chat.ui.StudioButton
import com.abzmdbzb.chat.ui.StudioNotice
import com.abzmdbzb.chat.ui.StudioPanel
import com.abzmdbzb.chat.ui.StudioSegmentedRow
import com.abzmdbzb.chat.ui.StudioTextField
import com.abzmdbzb.chat.ui.StudioToggleRow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 内置代理与按模型节点选择管理面板（同时用于 --manage 管理窗口与完整服务端窗口）。
 * 数据通过 HTTP /api/proxy 与网关服务端同步。
 */
@Composable
fun GatewayProxyPanel(
    loadStatus: suspend () -> Result<RemoteProxyStatus>,
    saveConfig: suspend (RemoteProxyConfigRequest) -> Result<RemoteProxyStatus>,
    runAction: suspend (RemoteProxyActionRequest) -> Result<RemoteProxyActionResponse>,
) {
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<RemoteProxyStatus?>(null) }
    var busy by remember { mutableStateOf(false) }
    var urlInput by remember { mutableStateOf("") }
    var showUrl by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var noticeOk by remember { mutableStateOf<Boolean?>(null) }

    fun refreshSilent() {
        if (busy) return
        scope.launch {
            loadStatus().getOrNull()?.let { status = it }
        }
    }

    LaunchedEffect(Unit) {
        loadStatus().getOrNull()?.let { status = it }
        while (true) {
            delay(6_000)
            if (!busy) loadStatus().getOrNull()?.let { s ->
                status = s
                if (notice == null && s.lastError.isNotBlank()) {
                    notice = s.lastError
                    noticeOk = false
                }
            }
        }
    }

    fun doAction(req: RemoteProxyActionRequest, label: String) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                val res = runAction(req)
                val r = res.getOrNull()
                if (res.isSuccess && r != null) {
                    r.status?.let { status = it }
                    notice = r.message.ifBlank { "$label 已执行" }
                    noticeOk = true
                } else {
                    notice = "$label 失败：${res.exceptionOrNull()?.message ?: "服务未连接"}"
                    noticeOk = false
                }
            } finally {
                busy = false
            }
        }
    }

    StudioPanel(
        title = "内置代理内核与订阅",
        subtitle = "独立本地 mihomo 进程 · 仅监听本机地址 · 不影响系统现有 Clash 代理",
        contentPadding = androidx.compose.foundation.layout.PaddingValues(20.dp),
    ) {
        notice?.let {
            StudioNotice(it, ok = noticeOk)
            Spacer(Modifier.height(10.dp))
        }
        val st = status
        StudioToggleRow(
            title = "启用内置代理与按模型择优",
            subtitle = "NIM 直连优先、直连不可用时自动选节点；AMD 强制直连优先；Agnes 保持现有渠道代理不变",
            checked = st?.enabled ?: false,
            onCheckedChange = { checked ->
                doAction(RemoteProxyActionRequest(if (checked) "enable" else "disable"), "切换内置代理")
            },
        )
        Spacer(Modifier.height(12.dp))
        Text(
            statusLine(st),
            fontSize = 12.sp,
            color = colors.onSurfaceVariant,
            lineHeight = 18.sp,
        )
        if (!st?.balancedNode.isNullOrBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                "综合最均衡节点：${st?.balancedNode}" + if ((st?.balancedNodeLatencyMs ?: -1) > 0) "（约 ${st?.balancedNodeLatencyMs}ms）" else "",
                fontSize = 12.sp,
                color = colors.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            StudioTextField(
                urlInput,
                { urlInput = it },
                label = "订阅链接（填入新链接后点保存覆盖；留空保持原订阅）",
                placeholder = st?.subscriptionMasked?.takeIf { it.isNotBlank() } ?: "粘贴 mihomo / Clash 订阅地址",
                singleLine = true,
                mono = true,
                modifier = Modifier.weight(1f),
                visualTransformation = if (showUrl) VisualTransformation.None else PasswordVisualTransformation(),
            )
            Spacer(Modifier.width(8.dp))
            StudioButton(if (showUrl) "隐藏" else "显示", onClick = { showUrl = !showUrl }, compact = true)
        }
        Spacer(Modifier.height(10.dp))
        Text("节点分配模式", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
        Spacer(Modifier.height(6.dp))
        StudioSegmentedRow(
            items = listOf("per_model" to "按模型独立节点（推荐）", "balanced_single" to "共用最均衡单节点"),
            selectedKey = st?.policyMode ?: "per_model",
            onSelect = { key -> doAction(RemoteProxyActionRequest(action = "set_policy", mode = key), "切换分配模式") },
        )
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StudioButton(
                "保存订阅配置",
                onClick = {
                    busy = true
                    scope.launch {
                        try {
                            val req = RemoteProxyConfigRequest(subscriptionUrl = urlInput.takeIf { it.isNotBlank() })
                            val res = saveConfig(req)
                            res.getOrNull()?.let { status = it }
                            notice = if (res.isSuccess) "订阅配置已保存" else "保存失败：${res.exceptionOrNull()?.message}"
                            noticeOk = res.isSuccess
                            if (res.isSuccess) urlInput = ""
                        } finally {
                            busy = false
                        }
                    }
                },
                primary = true,
                compact = true,
                enabled = !busy,
            )
            StudioButton("立即自动择优", onClick = { doAction(RemoteProxyActionRequest("optimize_now"), "自动择优") }, compact = true, enabled = !busy)
            StudioButton("更新订阅", onClick = { doAction(RemoteProxyActionRequest("refresh_subscription"), "更新订阅") }, compact = true, enabled = !busy)
            StudioButton("同步官方文档", onClick = { doAction(RemoteProxyActionRequest("sync_docs"), "官方文档同步") }, compact = true, enabled = !busy)
        }
        if (busy || !st?.runningTask.isNullOrBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(if (busy) "正在提交请求…" else "后台任务：${st?.runningTask}", fontSize = 12.sp, color = colors.primary)
        }
    }

    Spacer(Modifier.height(16.dp))

    StudioPanel(
        title = "各模型出口与节点选择",
        subtitle = "NIM 自动直连或绑定专属节点（不同模型可同时使用不同节点）；AMD 默认直连；切换不影响已进行中的流式回答",
        contentPadding = androidx.compose.foundation.layout.PaddingValues(20.dp),
    ) {
        val st = status
        val rows = st?.assignments.orEmpty().filter { !it.modelId.startsWith("amd/") }
        if (rows.isEmpty()) {
            Text("暂无模型分配记录（开启内置代理后将自动检测）", fontSize = 12.sp, color = colors.onSurfaceVariant)
        } else {
            for (r in rows) {
                ModelRouteRow(
                    modelId = r.modelId,
                    modeLabel = when (r.mode) {
                        "direct" -> if (st?.overrides?.get(r.modelId) == "direct") "手动直连" else "直连"
                        "manual" -> "手动节点"
                        else -> "自动节点"
                    },
                    nodeName = r.nodeName,
                    latencyMs = r.latencyMs,
                    healthy = r.healthy,
                    note = r.note,
                    nodes = st?.nodes.orEmpty(),
                    enabled = !busy,
                    onDirect = { doAction(RemoteProxyActionRequest(action = "set_model", model = r.modelId, mode = "direct"), "直连设置") },
                    onAuto = { doAction(RemoteProxyActionRequest(action = "set_model", model = r.modelId, mode = "auto"), "恢复自动择优") },
                    onPickNode = { n -> doAction(RemoteProxyActionRequest(action = "set_model", model = r.modelId, mode = "node", node = n), "节点切换") },
                )
                Spacer(Modifier.height(10.dp))
            }
        }
    }
}

private fun statusLine(st: RemoteProxyStatus?): String {
    if (st == null) return "状态加载中…"
    val core = if (st.running) "内核运行中" else "内核未运行"
    val sub = if (st.hasSubscription) "已配置订阅（${st.subscriptionMasked}）" else "未配置订阅"
    val ts = if (st.lastOptimizeAt > 0) "，最近择优完成于 ${java.text.SimpleDateFormat("HH:mm:ss").format(java.util.Date(st.lastOptimizeAt))}" else ""
    return "$core · $sub · 可用节点 ${st.nodeCount} 个$ts"
}

@Composable
private fun ModelRouteRow(
    modelId: String,
    modeLabel: String,
    nodeName: String,
    latencyMs: Long,
    healthy: Boolean,
    note: String,
    nodes: List<String>,
    enabled: Boolean,
    onDirect: () -> Unit,
    onAuto: () -> Unit,
    onPickNode: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var menuOpen by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(modelId, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    "$modeLabel · " + (if (latencyMs > 0) "${latencyMs}ms · " else "") + (if (healthy) "" else "异常 · ") + note,
                    fontSize = 11.sp,
                    color = if (healthy) colors.onSurfaceVariant else colors.error,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            StudioButton("直连", onClick = onDirect, compact = true, enabled = enabled)
            Spacer(Modifier.width(6.dp))
            StudioButton("自动", onClick = onAuto, compact = true, enabled = enabled)
            Spacer(Modifier.width(6.dp))
            Box {
                StudioButton("选节点", onClick = { menuOpen = true }, compact = true, enabled = enabled && nodes.isNotEmpty())
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    nodes.forEach { n ->
                        DropdownMenuItem(
                            text = { Text(n, fontSize = 12.sp) },
                            onClick = {
                                menuOpen = false
                                onPickNode(n)
                            },
                        )
                    }
                }
            }
        }
    }
}
