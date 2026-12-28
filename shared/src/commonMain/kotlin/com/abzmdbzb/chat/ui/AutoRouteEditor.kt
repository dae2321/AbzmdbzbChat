package com.abzmdbzb.chat.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.abzmdbzb.chat.core.model.AutoRouteDraft
import com.abzmdbzb.chat.core.model.ModelMetaFormat
import com.abzmdbzb.chat.core.model.moveModel
import com.abzmdbzb.chat.core.model.toAutoRouteDraft
import com.abzmdbzb.chat.core.model.toSaveRequest
import com.abzmdbzb.chat.core.remote.RemoteModelInfo
import com.abzmdbzb.chat.core.remote.RemoteAutoRouteInfo
import com.abzmdbzb.chat.core.remote.RemoteAutoRouteSaveRequest

private const val AUTO_ROUTE_MAX_MAIN = 6
private const val AUTO_ROUTE_MAX_FALLBACK = 8

private enum class AutoRouteBucket { MAIN, FALLBACK }

@Composable
fun AutoRouteEditor(
    info: RemoteAutoRouteInfo?,
    models: List<RemoteModelInfo>,
    saving: Boolean,
    loading: Boolean,
    message: String?,
    messageOk: Boolean?,
    clearMessage: () -> Unit,
    loadRoute: () -> Unit,
    saveRoute: (RemoteAutoRouteSaveRequest) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val configuredModels = models.filter { it.id.isNotBlank() && it.id != "auto" }
    val configuredIds = configuredModels.map { it.id }.toSet()
    val modelById = configuredModels.associateBy { it.id }

    var mainModels by remember { mutableStateOf<List<String>>(emptyList()) }
    var fallbackModels by remember { mutableStateOf<List<String>>(emptyList()) }
    var specifiedFallback by remember { mutableStateOf(false) }
    var pickerTarget by remember { mutableStateOf<AutoRouteBucket?>(null) }
    var hydratedKey by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(info?.exists, info?.mtimeMs, configuredIds) {
        val current = info
        if (current == null || !current.exists) return@LaunchedEffect
        val key = buildString {
            append(current.mtimeMs).append(':')
            append(current.preference.hashCode()).append(':')
            append(current.flagshipModels.hashCode()).append(':')
            append(current.fallbackModels.hashCode()).append(':')
            append(configuredIds.sorted().joinToString(","))
        }
        if (hydratedKey == key) return@LaunchedEffect
        hydratedKey = key
        val draft = current.toAutoRouteDraft(configuredIds)
        mainModels = draft.main
        fallbackModels = draft.fallback
        specifiedFallback = draft.specifiedModelFallback
    }

    // 服务端不再内置默认路由表：auto_route.json 尚不存在时也允许在客户端手动配置并首次保存创建
    val canSave = info != null && mainModels.isNotEmpty() && !saving && !loading

    StudioPageHeader(
        title = "Auto 路由",
        subtitle = "从已配置的模型里选出主力与兜底，Auto 会按顺序优先尝试；其余参数保持默认即可。",
        action = {
            StudioButton(
                text = if (saving) "正在保存…" else "保存配置",
                onClick = {
                    val current = info
                    if (current != null) {
                        clearMessage()
                        saveRoute(
                            AutoRouteDraft(
                                main = mainModels,
                                fallback = fallbackModels,
                                specifiedModelFallback = specifiedFallback,
                            ).toSaveRequest(current)
                        )
                    }
                },
                primary = true,
                compact = true,
                leadingIcon = AppIcons.Check,
                enabled = canSave,
            )
        },
    )

    message?.let { msg ->
        StudioNotice(
            text = msg,
            ok = messageOk,
            modifier = Modifier.padding(bottom = 12.dp).clickable { clearMessage() },
        )
    }

    if (info == null) {
        if (loading) {
            StudioPanel {
                Text("正在读取 Auto 路由配置…", fontSize = 12.5.sp, color = colors.onSurfaceVariant)
            }
        } else {
            StudioPanel {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("未能读取 Auto 路由配置", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
                    Text(
                        message ?: "远程网关暂时不可用，请确认网关在线后重试。",
                        fontSize = 12.5.sp, lineHeight = 20.sp, color = colors.onSurfaceVariant,
                    )
                    StudioButton("重新读取", onClick = { clearMessage(); loadRoute() }, compact = true, leadingIcon = AppIcons.Refresh)
                }
            }
        }
    } else if (info.error != null && !info.exists) {
        StudioPanel(modifier = Modifier.padding(bottom = 14.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("无法读取 Auto 路由配置", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
                Text(
                    info.error ?: "网关尚未生成 auto_route.json",
                    fontSize = 12.5.sp, lineHeight = 20.sp, color = colors.onSurfaceVariant,
                )
                StudioButton("重新读取", onClick = { loadRoute() }, compact = true, leadingIcon = AppIcons.Refresh, enabled = !loading)
            }
        }
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (!info.exists) {
                StudioNotice("网关尚未配置 Auto 路由。请在下方选择主力与兜底模型后点击「保存配置」，保存后 auto 可用。")
            } else if (!info.autoRouteEnabled) {
                StudioNotice("Auto 路由当前未开启，保存的配置会在网关开启后生效。")
            }
            if (configuredModels.isEmpty()) {
                StudioNotice(
                    "未读取到可用模型。请确认上游渠道已配置并刷新模型列表。",
                    ok = false,
                )
            }

            val mainFull = mainModels.size >= AUTO_ROUTE_MAX_MAIN
            val fallbackFull = fallbackModels.size >= AUTO_ROUTE_MAX_FALLBACK

            AutoRouteBucketPanel(
                title = "主力模型",
                subtitle = "优先使用；排在前面的更优先，Auto 会在这几个模型里择优并自动切换",
                models = mainModels,
                modelById = modelById,
                emptyText = if (configuredModels.isEmpty()) "等待已配置的模型列表…" else "还没有主力模型，点右上角「添加」选择。",
                addEnabled = configuredModels.isNotEmpty() && !mainFull && !saving,
                onAdd = { pickerTarget = if (pickerTarget == AutoRouteBucket.MAIN) null else AutoRouteBucket.MAIN },
                onMove = { from, to -> mainModels = mainModels.moveModel(from, to) },
                onRemove = { index -> mainModels = mainModels.filterIndexed { i, _ -> i != index } },
                footerNote = if (mainFull) "主力模型最多 $AUTO_ROUTE_MAX_MAIN 个，其余可以放进兜底模型。" else null,
            )
            if (pickerTarget == AutoRouteBucket.MAIN) {
                key(AutoRouteBucket.MAIN) {
                    AutoRouteModelPickerPanel(
                        title = "添加到主力模型",
                        models = configuredModels,
                        selectedInTarget = mainModels.toSet(),
                        otherSelected = fallbackModels.toSet(),
                        otherBucketName = "兜底",
                        targetFull = mainFull,
                        onClose = { pickerTarget = null },
                        onPick = { id ->
                            if (id !in mainModels && mainModels.size < AUTO_ROUTE_MAX_MAIN) {
                                fallbackModels = fallbackModels.filterNot { it == id }
                                mainModels = mainModels + id
                            }
                        },
                    )
                }
            }

            AutoRouteBucketPanel(
                title = "兜底模型",
                subtitle = "主力模型全部不可用时按顺序兜底，可留空",
                models = fallbackModels,
                modelById = modelById,
                emptyText = "没有兜底模型（可留空）。",
                addEnabled = configuredModels.isNotEmpty() && !fallbackFull && !saving,
                onAdd = { pickerTarget = if (pickerTarget == AutoRouteBucket.FALLBACK) null else AutoRouteBucket.FALLBACK },
                onMove = { from, to -> fallbackModels = fallbackModels.moveModel(from, to) },
                onRemove = { index -> fallbackModels = fallbackModels.filterIndexed { i, _ -> i != index } },
                footerNote = if (fallbackFull) "兜底模型最多 $AUTO_ROUTE_MAX_FALLBACK 个。" else null,
            )
            if (pickerTarget == AutoRouteBucket.FALLBACK) {
                key(AutoRouteBucket.FALLBACK) {
                    AutoRouteModelPickerPanel(
                        title = "添加到兜底模型",
                        models = configuredModels,
                        selectedInTarget = fallbackModels.toSet(),
                        otherSelected = mainModels.toSet(),
                        otherBucketName = "主力",
                        targetFull = fallbackFull,
                        onClose = { pickerTarget = null },
                        onPick = { id ->
                            if (id !in fallbackModels && fallbackModels.size < AUTO_ROUTE_MAX_FALLBACK) {
                                mainModels = mainModels.filterNot { it == id }
                                fallbackModels = fallbackModels + id
                            }
                        },
                    )
                }
            }

            StudioPanel(
                title = "切换行为",
                subtitle = "保持默认即可，不需要额外配置",
                trailing = {
                    StudioButton(
                        "重新读取",
                        onClick = { clearMessage(); loadRoute() },
                        compact = true,
                        leadingIcon = AppIcons.Refresh,
                        enabled = !saving && !loading,
                    )
                },
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    StudioToggleRow(
                        title = "指定模型失败时自动切换",
                        subtitle = "手动选择的模型调用失败时，自动改用上面的主力与兜底模型",
                        checked = specifiedFallback,
                        onCheckedChange = { specifiedFallback = it },
                    )
                    StudioDivider()
                    Text(
                        "并发竞速、超时、配额等高级参数沿用网关当前默认值，无需在这里配置。",
                        fontSize = 11.5.sp, lineHeight = 17.sp, color = colors.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun AutoRouteBucketPanel(
    title: String,
    subtitle: String,
    models: List<String>,
    modelById: Map<String, RemoteModelInfo>,
    emptyText: String,
    addEnabled: Boolean,
    onAdd: () -> Unit,
    onMove: (Int, Int) -> Unit,
    onRemove: (Int) -> Unit,
    footerNote: String? = null,
) {
    val colors = MaterialTheme.colorScheme
    StudioPanel(
        title = title,
        subtitle = subtitle,
        trailing = {
            StudioButton(
                "添加",
                onClick = onAdd,
                compact = true,
                leadingIcon = AppIcons.Add,
                enabled = addEnabled,
            )
        },
    ) {
        if (models.isEmpty()) {
            Text(
                emptyText,
                fontSize = 12.5.sp, lineHeight = 19.sp, color = colors.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 4.dp),
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                models.forEachIndexed { index, id ->
                    key(id) {
                        AutoRouteModelRow(
                            index = index,
                            modelId = id,
                            provider = modelById[id]?.provider.orEmpty(),
                            canMoveUp = index > 0,
                            canMoveDown = index < models.lastIndex,
                            onMoveUp = { onMove(index, index - 1) },
                            onMoveDown = { onMove(index, index + 1) },
                            onRemove = { onRemove(index) },
                        )
                    }
                }
            }
        }
        if (footerNote != null) {
            Spacer(Modifier.height(9.dp))
            Text(footerNote, fontSize = 11.5.sp, lineHeight = 17.sp, color = colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun AutoRouteModelRow(
    index: Int,
    modelId: String,
    provider: String,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onRemove: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(colors.surfaceContainerLow)
            .border(1.dp, colors.outlineVariant.copy(alpha = 0.7f), RoundedCornerShape(10.dp))
            .padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(22.dp).clip(RoundedCornerShape(6.dp)).background(colors.primaryContainer.copy(alpha = 0.62f)),
            contentAlignment = Alignment.Center,
        ) {
            Text("${index + 1}", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = colors.primary)
        }
        Spacer(Modifier.width(9.dp))
        Column(Modifier.weight(1f)) {
            Text(
                modelId,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (provider.isNotBlank()) {
                Text(
                    provider,
                    fontSize = 10.5.sp,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            AutoRouteRowIcon(
                icon = AppIcons.Expand,
                description = "上移",
                enabled = canMoveUp,
                rotation = 180f,
                onClick = onMoveUp,
            )
            AutoRouteRowIcon(
                icon = AppIcons.Expand,
                description = "下移",
                enabled = canMoveDown,
                rotation = 0f,
                onClick = onMoveDown,
            )
            AutoRouteRowIcon(
                icon = AppIcons.Close,
                description = "移除",
                enabled = true,
                rotation = 0f,
                tint = colors.onSurfaceVariant,
                onClick = onRemove,
            )
        }
    }
}

@Composable
private fun AutoRouteRowIcon(
    icon: ImageVector,
    description: String,
    enabled: Boolean,
    rotation: Float,
    onClick: () -> Unit,
    tint: Color? = null,
) {
    val colors = MaterialTheme.colorScheme
    val iconTint = (tint ?: colors.onSurfaceVariant).copy(alpha = if (enabled) 1f else 0.3f)
    Box(
        Modifier.size(28.dp)
            .clip(RoundedCornerShape(7.dp))
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon,
            contentDescription = description,
            modifier = Modifier.size(14.dp).rotate(rotation),
            tint = iconTint,
        )
    }
}

@Composable
private fun AutoRouteModelPickerPanel(
    title: String,
    models: List<RemoteModelInfo>,
    selectedInTarget: Set<String>,
    otherSelected: Set<String>,
    otherBucketName: String,
    targetFull: Boolean,
    onClose: () -> Unit,
    onPick: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var keyword by remember { mutableStateOf("") }
    val filtered = models.filter { m ->
        keyword.isBlank() ||
            m.id.contains(keyword, ignoreCase = true) ||
            m.provider.contains(keyword, ignoreCase = true)
    }

    StudioPanel(
        title = title,
        subtitle = "点击模型即可加入，可连续添加多个；带「已添加」的不会重复加入",
        trailing = {
            StudioButton("完成", onClick = onClose, compact = true, leadingIcon = AppIcons.Check)
        },
    ) {
        StudioTextField(
            value = keyword,
            onValueChange = { keyword = it },
            placeholder = "搜索模型名称、服务商…",
            leadingIcon = { Icon(AppIcons.Search, null, Modifier.size(16.dp)) },
            trailingIcon = {
                if (keyword.isNotEmpty()) {
                    StudioIconButton(AppIcons.Close, "清空", onClick = { keyword = "" }, size = 28.dp)
                }
            },
        )
        Spacer(Modifier.height(10.dp))
        when {
            models.isEmpty() -> StudioNotice("还没有已配置的模型，请先到「模型服务」刷新网关模型。", ok = false)
            filtered.isEmpty() -> StudioNotice("没有匹配「$keyword」的模型")
            else -> Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                filtered.forEach { model ->
                    val selected = model.id in selectedInTarget
                    val inOther = !selected && model.id in otherSelected
                    val canPick = !selected && !targetFull
                    val interaction = remember(model.id) { MutableInteractionSource() }
                    val hovered by interaction.collectIsHoveredAsState()
                    val bg by animateColorAsState(
                        if (canPick && hovered) studioElevatedHover() else Color.Transparent,
                        tween(130), label = "autoRoutePickBg",
                    )
                    Row(
                        Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(9.dp))
                            .background(bg)
                            .hoverable(interaction)
                            .clickable(
                                enabled = canPick,
                                interactionSource = interaction,
                                indication = null,
                            ) { onPick(model.id) }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                model.id,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                color = if (selected) colors.onSurfaceVariant else colors.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val brief = ModelMetaFormat.modelBrief(model.contextLength, model.maxOutputTokens, model.reasoning)
                            Text(
                                (listOf(model.provider.ifBlank { "远程网关" }) + listOfNotNull(brief.takeIf { it.isNotBlank() }))
                                    .joinToString(" · "),
                                fontSize = 10.5.sp,
                                color = colors.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        when {
                            selected -> StudioBadge("已添加", color = colors.primary)
                            targetFull -> StudioBadge("已达上限", color = colors.onSurfaceVariant)
                            inOther -> StudioBadge("从${otherBucketName}移入", color = colors.onSurfaceVariant)
                            else -> Icon(AppIcons.Add, "添加", Modifier.size(16.dp), tint = colors.primary)
                        }
                    }
                }
            }
        }
    }
}
