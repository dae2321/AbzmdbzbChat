package com.abzmdbzb.chat.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.abzmdbzb.chat.ui.theme.appMonoFont
import com.abzmdbzb.chat.ui.theme.appSansFont
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal object ProjectFilesPanel : DesktopExplorer {
    @Composable
    override fun Panel(directory: String, initial: ProjectFileMode, focusId: Int, onClose: () -> Unit) {
        val colors = MaterialTheme.colorScheme
        val focus = remember { FocusRequester() }
        var mode by remember(focusId) { mutableStateOf(initial) }
        var query by remember(focusId) { mutableStateOf("") }
        var selected by remember(focusId) { mutableStateOf<ProjectEntry?>(null) }
        var open by remember(directory) { mutableStateOf(emptySet<String>()) }
        var refresh by remember { mutableStateOf(0) }
        val list = key(directory, mode, query, focusId) { rememberLazyListState() }
        var hits by remember { mutableStateOf(ProjectMatches(emptyList())) }
        var cursor by remember { mutableStateOf(0) }
        var busy by remember { mutableStateOf(true) }
        var issue by remember { mutableStateOf<String?>(null) }
        var preview by remember { mutableStateOf<ProjectText?>(null) }
        fun choose(entry: ProjectEntry) {
            if (!entry.directory) {
                selected = entry
            } else if (mode == ProjectFileMode.TREE) {
                open = if (entry.path in open) open - entry.path else open + entry.path
            } else {
                val parts = entry.path.split('/')
                open = open + parts.indices.map { parts.take(it + 1).joinToString("/") }
                mode = ProjectFileMode.TREE
                query = ""
            }
        }
        LaunchedEffect(mode, selected, focusId) {
            if (selected == null && mode != ProjectFileMode.TREE) {
                withFrameNanos { }
                focus.requestFocus()
            }
        }
        LaunchedEffect(directory, mode, query, focusId) { cursor = 0 }
        LaunchedEffect(directory, query, mode, open, refresh, selected, focusId) {
            busy = true
            issue = null
            preview = null
            hits = ProjectMatches(emptyList())
            val entry = selected
            val request = query
            val folders = open
            val filter = mode
            try {
                if (entry != null) {
                    preview = withContext(Dispatchers.IO) { ProjectFiles(directory).read(entry.path) }
                } else if (filter == ProjectFileMode.TREE || request.isNotBlank()) {
                    if (filter != ProjectFileMode.TREE) delay(160)
                    hits = withContext(Dispatchers.IO) {
                        val project = ProjectFiles(directory)
                        if (filter != ProjectFileMode.TREE) project.search(request, filter == ProjectFileMode.CONTENT) { ensureActive() }
                        else {
                            val rows = mutableListOf<ProjectEntry>()
                            var partial = false
                            fun expand(path: String) {
                                ensureActive()
                                val children = project.children(path)
                                partial = partial || children.limited
                                for (child in children.entries) {
                                    if (rows.size >= 4000) { partial = true; return }
                                    rows += child
                                    if (child.directory && child.path in folders && child.path.count { it == '/' } < 48) expand(child.path)
                                }
                            }
                            expand("")
                            ProjectMatches(rows, partial)
                        }
                    }
                    cursor = cursor.coerceAtMost(hits.entries.lastIndex.coerceAtLeast(0))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                issue = e.message ?: "无法读取项目文件"
            } finally {
                busy = false
            }
        }

        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (selected == null) Icon(AppIcons.Folder, null, Modifier.size(17.dp), tint = colors.primary)
                else StudioIconButton(AppIcons.Back, "返回文件列表", { selected = null }, size = 28.dp)
                Text(selected?.path ?: "项目文件", maxLines = 1, overflow = TextOverflow.Ellipsis,
                    fontWeight = FontWeight.SemiBold, color = colors.onSurface, modifier = Modifier.weight(1f),
                    fontSize = if (selected == null) 14.sp else 12.5.sp)
                StudioIconButton(AppIcons.Refresh, "刷新文件", { refresh++ }, size = 28.dp)
                StudioIconButton(AppIcons.Close, "关闭文件面板", onClose, size = 28.dp)
            }
            StudioDivider()
            if (selected == null) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf(ProjectFileMode.TREE to "目录", ProjectFileMode.NAMES to "文件名",
                        ProjectFileMode.CONTENT to "内容").forEach { (type, label) ->
                        WorkspaceAction(if (type == ProjectFileMode.TREE) AppIcons.Folder else if (type == ProjectFileMode.NAMES)
                            AppIcons.File else AppIcons.Search, label, mode == type) { mode = type }
                    }
                }
                if (mode != ProjectFileMode.TREE) {
                    val hint = if (mode == ProjectFileMode.NAMES) "输入文件名或路径" else "搜索项目中的代码和文本"
                    Row(Modifier.fillMaxWidth().padding(horizontal = 13.dp).padding(bottom = 11.dp)
                        .clip(RoundedCornerShape(8.dp)).background(colors.surfaceContainerLow)
                        .border(1.dp, colors.outlineVariant, RoundedCornerShape(8.dp)).padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Icon(AppIcons.Search, null, Modifier.size(15.dp), tint = colors.onSurfaceVariant)
                        BasicTextField(query, { query = it.take(256) }, singleLine = true,
                            textStyle = TextStyle(fontFamily = appSansFont(), fontSize = 13.sp, color = colors.onSurface),
                            cursorBrush = SolidColor(colors.primary), modifier = Modifier.weight(1f).focusRequester(focus)
                                .onPreviewKeyEvent { e ->
                                    if (e.type != KeyEventType.KeyDown || busy || hits.entries.isEmpty()) return@onPreviewKeyEvent false
                                    when (e.key) {
                                        Key.DirectionDown -> cursor = (cursor + 1).coerceAtMost(hits.entries.lastIndex)
                                        Key.DirectionUp -> cursor = (cursor - 1).coerceAtLeast(0)
                                        Key.Enter -> hits.entries.getOrNull(cursor)?.let(::choose)
                                        else -> return@onPreviewKeyEvent false
                                    }
                                    true
                                }.padding(horizontal = 9.dp, vertical = 10.dp),
                            decorationBox = { inner ->
                                Box {
                                    if (query.isEmpty()) Text(hint, fontSize = 13.sp, color = colors.onSurfaceVariant)
                                    inner()
                                }
                            })
                        if (query.isNotEmpty()) StudioIconButton(AppIcons.Close, "清除搜索", { query = "" }, size = 24.dp)
                    }
                }
            }
            val current = preview
            val empty = when {
                issue != null -> issue
                busy -> "正在读取…"
                selected != null -> null
                mode != ProjectFileMode.TREE && query.isBlank() -> "输入关键词查找，按 ↑ ↓ 选择，Enter 打开"
                hits.entries.isEmpty() -> if (mode == ProjectFileMode.TREE) "项目中没有可预览的文件" else "没有匹配结果"
                else -> null
            }
            when {
                empty != null -> Box(Modifier.fillMaxWidth().weight(1f).padding(22.dp), contentAlignment = Alignment.Center) {
                    Text(empty, fontSize = 13.sp, color = if (issue != null) colors.error else colors.onSurfaceVariant)
                }
                selected != null && current != null && current.path == selected?.path -> key(current, refresh) {
                    ProjectPreview(current, selected?.line ?: 0, Modifier.weight(1f))
                }
                else -> {
                    Box(Modifier.fillMaxWidth().weight(1f)) {
                        LaunchedEffect(cursor, hits) {
                            if (mode != ProjectFileMode.TREE && cursor in hits.entries.indices &&
                                list.layoutInfo.visibleItemsInfo.none { it.index == cursor }) list.requestScrollToItem(cursor)
                        }
                        LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(horizontal = 9.dp)) {
                            itemsIndexed(hits.entries, key = { _, item -> item.path + ":" + item.line }) { index, entry ->
                                ProjectRow(entry, entry.path in open, mode, index == cursor && mode != ProjectFileMode.TREE) {
                                    cursor = index
                                    choose(entry)
                                }
                            }
                        }
                        VerticalScrollbar(rememberScrollbarAdapter(list), Modifier.align(Alignment.CenterEnd).fillMaxHeight())
                    }
                    StudioDivider()
                    Text(when {
                        hits.limited -> "结果已截断，请缩小搜索范围"
                        mode == ProjectFileMode.TREE -> "跳过构建目录、链接和常见凭据文件"
                        mode == ProjectFileMode.CONTENT -> "${hits.entries.size} 处匹配 · 搜索 1 MB 以内的 UTF-8 文本"
                        else -> "${hits.entries.size} 项匹配"
                    }, Modifier.padding(horizontal = 15.dp, vertical = 9.dp), color = colors.onSurfaceVariant, fontSize = 11.sp)
                }
            }
        }
    }
}

@Composable
private fun ProjectRow(
    item: ProjectEntry, expanded: Boolean, mode: ProjectFileMode, selected: Boolean, onOpen: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val hover by interaction.collectIsHoveredAsState()
    val tree = mode == ProjectFileMode.TREE
    val indent = if (tree) (item.path.count { it == '/' } * 15).coerceAtMost(135) else 0
    val shade = if (selected) colors.primaryContainer else if (hover) colors.surfaceContainerLow else Color.Transparent
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).background(shade).hoverable(interaction)
        .clickable(interactionSource = interaction, indication = null, onClick = onOpen)
        .padding(start = (6 + indent).dp, end = 10.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (tree) {
            if (item.directory) Icon(AppIcons.ChevronRight, null, Modifier.size(14.dp).rotate(if (expanded) 90f else 0f),
                tint = colors.onSurfaceVariant) else Spacer(Modifier.width(14.dp))
        }
        Icon(if (item.directory) AppIcons.Folder else AppIcons.File, null, Modifier.padding(start = 4.dp).size(15.dp),
            tint = if (item.directory) colors.primary else colors.onSurfaceVariant)
        Column(Modifier.weight(1f).padding(start = 9.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text((if (tree) item.path.substringAfterLast('/') else item.path) +
                (if (item.line > 0) "  ·  L${item.line}" else ""), fontSize = 12.5.sp, maxLines = 1,
                fontWeight = if (item.directory) FontWeight.Medium else FontWeight.Normal,
                color = colors.onSurface, overflow = TextOverflow.Ellipsis)
            if (item.snippet.isNotEmpty()) Text(item.snippet, maxLines = 1, overflow = TextOverflow.Ellipsis,
                fontFamily = appMonoFont(), fontSize = 11.5.sp, color = colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun ProjectPreview(file: ProjectText, at: Int, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val quote = LocalQuote.current
    val initial = at.coerceIn(1, file.lines.size)
    val list = rememberLazyListState(initialFirstVisibleItemIndex = (initial - 4).coerceAtLeast(0))
    var start by remember { mutableStateOf(initial.toString()) }
    var end by remember { mutableStateOf(initial.toString()) }
    var anchor by remember { mutableStateOf<Int?>(null) }
    var issue by remember { mutableStateOf<String?>(null) }
    val first = start.toIntOrNull() ?: 0
    val last = end.toIntOrNull() ?: 0
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("行", fontSize = 12.sp, color = colors.onSurfaceVariant)
            LineNumber(start) { start = it; anchor = null; issue = null }
            Text("至", fontSize = 12.sp, color = colors.onSurfaceVariant)
            LineNumber(end) { end = it; anchor = null; issue = null }
            Spacer(Modifier.weight(1f))
            StudioButton("引用到对话", onClick = {
                val reference = runCatching { file.reference(first, last) }.getOrElse {
                    issue = it.message
                    return@StudioButton
                }
                issue = null
                quote?.invoke(reference)
            }, compact = true, primary = true, enabled = quote != null)
        }
        Text(issue ?: "${file.lines.size} 行 · 点击起始行和结束行选择片段",
            Modifier.padding(horizontal = 15.dp).padding(bottom = 10.dp), fontSize = 11.5.sp,
            color = if (issue != null) colors.error else colors.onSurfaceVariant)
        StudioDivider()
        Box(Modifier.fillMaxWidth().weight(1f)) {
            val horizontal = rememberScrollState()
            BoxWithConstraints(Modifier.fillMaxSize().padding(bottom = 10.dp)) {
                val width = maxWidth
                LazyColumn(Modifier.fillMaxSize().horizontalScroll(horizontal), state = list, contentPadding = PaddingValues(vertical = 8.dp)) {
                    itemsIndexed(file.lines) { index, value ->
                        val n = index + 1
                        val selected = n in first..last
                        Row(Modifier.widthIn(min = width).background(if (selected) colors.primaryContainer else Color.Transparent)
                            .clickable {
                                val a = anchor
                                start = minOf(a ?: n, n).toString()
                                end = maxOf(a ?: n, n).toString()
                                anchor = if (a == null) n else null
                                issue = null
                            }.padding(vertical = 2.dp, horizontal = 8.dp)) {
                            Text(n.toString(), modifier = Modifier.width(43.dp), textAlign = TextAlign.End,
                                color = if (selected) colors.primary else colors.onSurfaceVariant, fontSize = 11.sp,
                                fontFamily = appMonoFont(), lineHeight = 19.sp)
                            Text(value.ifEmpty { " " }, Modifier.padding(start = 15.dp, end = 24.dp),
                                fontSize = 12.5.sp, lineHeight = 19.sp, fontFamily = appMonoFont(),
                                softWrap = false, color = colors.onSurface)
                        }
                    }
                }
            }
            VerticalScrollbar(rememberScrollbarAdapter(list), Modifier.align(Alignment.CenterEnd).fillMaxHeight())
            HorizontalScrollbar(rememberScrollbarAdapter(horizontal), Modifier.align(Alignment.BottomStart).fillMaxWidth())
        }
    }
}

@Composable
private fun LineNumber(value: String, onChange: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    BasicTextField(value, { if (it.length <= 5 && it.all(Char::isDigit)) onChange(it) },
        modifier = Modifier.width(56.dp).border(1.dp, colors.outlineVariant, RoundedCornerShape(6.dp))
            .padding(vertical = 6.dp, horizontal = 6.dp),
        textStyle = TextStyle(fontFamily = appMonoFont(), fontSize = 12.sp, textAlign = TextAlign.Center, color = colors.onSurface),
        cursorBrush = SolidColor(colors.primary), singleLine = true)
}
