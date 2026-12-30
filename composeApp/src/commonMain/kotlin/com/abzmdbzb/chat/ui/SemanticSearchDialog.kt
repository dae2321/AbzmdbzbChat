package com.abzmdbzb.chat.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.abzmdbzb.chat.AppController
import com.abzmdbzb.chat.SemanticSearchHit
import com.abzmdbzb.chat.ui.theme.appMonoFont
import com.abzmdbzb.chat.ui.theme.appSansFont
import kotlinx.coroutines.delay

/**
 * 语义搜索历史对话：用网关嵌入模型按意思匹配，同时混合关键词结果。
 * 在桌面和移动端共用，点击结果直接跳转到对应对话。
 */
@Composable
fun SemanticSearchDialog(controller: AppController, onDismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val focusRequester = remember { FocusRequester() }
    var query by remember { mutableStateOf("") }
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        shown = true
        if (!controller.workspaceMode) runCatching { focusRequester.requestFocus() }
    }
    LaunchedEffect(query) {
        if (query.isNotBlank()) delay(320)
        controller.searchSemantic(query)
    }
    val alpha by animateFloatAsState(if (shown) 1f else 0f, tween(160), label = "searchAlpha")
    val scale by animateFloatAsState(
        if (shown) 1f else 0.965f,
        spring(dampingRatio = 0.86f, stiffness = 540f),
        label = "searchScale",
    )
    val slide by animateFloatAsState(
        if (shown) 0f else 10f,
        spring(dampingRatio = 0.86f, stiffness = 540f),
        label = "searchSlide",
    )
    val results = if (query.trim() == controller.semanticSearchQuery.trim()) controller.semanticSearchResults else emptyList()
    var selected by remember(query) { mutableStateOf(0) }
    val list = rememberLazyListState()
    LaunchedEffect(selected, results) {
        if (selected > results.lastIndex) selected = 0
        if (selected in results.indices && list.layoutInfo.visibleItemsInfo.none { it.index == selected }) {
            list.requestScrollToItem(selected)
        }
    }
    val searching = controller.semanticSearching
    val indexedCount = controller.memoryIndexCount

    fun closeAndClear() {
        controller.searchSemantic("")
        onDismiss()
    }

    Dialog(onDismissRequest = ::closeAndClear, properties = DialogProperties(usePlatformDefaultWidth = !controller.workspaceMode)) {
        if (controller.workspaceMode) LaunchedEffect(focusRequester) { focusRequester.requestFocus() }
        BoxWithConstraints(Modifier.fillMaxSize().padding(20.dp), contentAlignment = Alignment.Center) {
            Column(
                Modifier.widthIn(max = 670.dp).fillMaxWidth().heightIn(max = maxHeight)
                    .graphicsLayer {
                        this.alpha = alpha
                        scaleX = scale
                        scaleY = scale
                        translationY = slide.dp.toPx()
                    }
                    .shadow(14.dp, RoundedCornerShape(12.dp), ambientColor = Color(0x40000000), spotColor = Color(0x66000000))
                    .clip(RoundedCornerShape(12.dp))
                    .background(studioDialogSurface())
                    .border(1.dp, colors.outline.copy(alpha = 0.85f), RoundedCornerShape(12.dp)),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(AppIcons.Search, null, Modifier.size(20.dp), tint = colors.primary)
                    Spacer(Modifier.width(12.dp))
                    BasicTextField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier.weight(1f).focusRequester(focusRequester).onPreviewKeyEvent { e ->
                            if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            when (e.key) {
                                Key.Escape -> { closeAndClear(); true }
                                Key.DirectionDown -> { if (results.isNotEmpty()) selected = (selected + 1).coerceAtMost(results.lastIndex); true }
                                Key.DirectionUp -> { selected = (selected - 1).coerceAtLeast(0); true }
                                Key.Enter -> {
                                    results.getOrNull(selected)?.let { controller.selectConversation(it.conversationId); closeAndClear() }
                                    true
                                }
                                else -> false
                            }
                        },
                        singleLine = true,
                        textStyle = TextStyle(fontSize = 15.sp, color = colors.onSurface, fontFamily = appSansFont()),
                        cursorBrush = SolidColor(colors.primary),
                        decorationBox = { inner ->
                            Box {
                                if (query.isEmpty()) {
                                    Text("搜索对话标题或内容…", fontSize = 14.sp, color = colors.onSurfaceVariant)
                                }
                                inner()
                            }
                        },
                    )
                    Spacer(Modifier.width(8.dp))
                    Kbd("Esc")
                }
                StudioDivider()

                when {
                    query.isBlank() -> {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 24.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("按意思搜索所有历史对话", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
                            Text(
                                if (indexedCount > 0) "换一种说法也能找到之前聊过的内容，本地已索引 $indexedCount 条片段。"
                                else "输入问题后会先建立本地索引；也可以先用关键词查找。",
                                fontSize = 12.sp, lineHeight = 18.sp, color = colors.onSurfaceVariant,
                            )
                        }
                    }
                    searching && results.isEmpty() -> {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 24.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            TypingDots(alpha = 0.8f)
                            Text(if (indexedCount > 0) "正在按语义检索…" else "正在检索历史对话…", fontSize = 12.5.sp, color = colors.onSurfaceVariant)
                        }
                    }
                    results.isEmpty() -> {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 24.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("没有找到相关对话", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
                            Text("可以换一个说法或更具体的描述再试。", fontSize = 12.sp, color = colors.onSurfaceVariant)
                        }
                    }
                    else -> {
                        LazyColumn(
                            state = list,
                            modifier = Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 410.dp).touchDragScroll(list).padding(horizontal = 8.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            itemsIndexed(results, key = { _, item -> item.conversationId + ":" + item.messageId.ifBlank { "title" } }) { index, hit ->
                                SearchResultRow(controller, hit, controller.workspaceMode && index == selected) {
                                    closeAndClear()
                                }
                            }
                        }
                    }
                }

                StudioDivider()
                Row(
                    Modifier.fillMaxWidth().background(colors.surfaceContainerLow).padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        when {
                            controller.semanticSearchFallback -> "语义检索暂不可用，已显示关键词结果"
                            controller.memoryIndexing -> "正在后台建立语义索引…"
                            else -> "本地语义索引 $indexedCount 条片段"
                        },
                        fontSize = 11.sp, color = colors.onSurfaceVariant, modifier = Modifier.weight(1f),
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    if (searching && results.isNotEmpty()) {
                        Text("更新中…", fontSize = 10.5.sp, color = colors.onSurfaceVariant.copy(alpha = 0.8f), fontFamily = appMonoFont())
                    } else {
                        Text(if (controller.workspaceMode) "↑ ↓ 选择  ·  Enter 打开" else "本地存储", fontSize = 10.5.sp, color = colors.onSurfaceVariant.copy(alpha = 0.7f), fontFamily = appMonoFont())
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchResultRow(controller: AppController, hit: SemanticSearchHit, selected: Boolean, onDismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
            .background(if (selected) colors.primaryContainer else Color.Transparent)
            .clickable {
                controller.selectConversation(hit.conversationId)
                onDismiss()
            }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    hit.conversationTitle.ifBlank { "新对话" },
                    fontSize = 13.sp, fontWeight = FontWeight.Medium, color = colors.onSurface,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
                )
                Text(
                    when {
                        hit.keywordMatch -> "关键词"
                        hit.role == "user" -> "我的提问 · 语义"
                        else -> "回复 · 语义"
                    },
                    fontSize = 10.sp, color = colors.onSurfaceVariant.copy(alpha = 0.85f),
                )
                Text(relativeTime(hit.createdAt), fontSize = 10.sp, color = colors.onSurfaceVariant.copy(alpha = 0.75f))
            }
            Spacer(Modifier.height(4.dp))
            Text(
                hit.text.replace(Regex("\\s+"), " ").trim(),
                fontSize = 12.sp, lineHeight = 18.sp, color = colors.onSurfaceVariant,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
