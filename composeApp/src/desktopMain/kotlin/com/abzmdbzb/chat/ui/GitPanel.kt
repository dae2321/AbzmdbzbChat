package com.abzmdbzb.chat.ui

import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.abzmdbzb.chat.core.git.GitArea
import com.abzmdbzb.chat.core.git.GitEntry
import com.abzmdbzb.chat.core.git.GitPatch
import com.abzmdbzb.chat.core.git.GitSnapshot
import com.abzmdbzb.chat.core.git.GitWorkspace
import com.abzmdbzb.chat.ui.theme.AppColors
import com.abzmdbzb.chat.ui.theme.LocalDarkTheme
import com.abzmdbzb.chat.ui.theme.appMonoFont
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

internal class GitLines(text: String) {
    data class Line(val kind: Char, val text: String, val old: Int? = null, val new: Int? = null)
    val lines = mutableListOf<Line>()
    var added = 0
        private set
    var removed = 0
        private set
    var clipped = false
        private set

    init {
        var old = 0
        var new = 0
        var inHunk = false
        val header = Regex("""^@@ -(\d+)(?:,\d+)? \+(\d+)(?:,\d+)? @@""")
        for (raw in text.lineSequence()) {
            if (lines.size >= 4000) {
                clipped = true
                break
            }
            if (raw.isEmpty()) continue
            val line = if (raw.length <= 3000) raw else {
                clipped = true
                raw.take(3000) + "…"
            }
            if (line.startsWith("diff --")) {
                inHunk = false
                continue
            }
            val hunk = header.find(line)
            if (hunk != null) {
                old = hunk.groupValues[1].toInt()
                new = hunk.groupValues[2].toInt()
                inHunk = true
                lines += Line('@', line)
            } else if (!inHunk) {
                if (!line.startsWith("index ") && !line.startsWith("--- ") && !line.startsWith("+++ ")) {
                    lines += Line('!', line)
                }
            } else when (line.first()) {
                '+' -> { added++; lines += Line('+', line.drop(1), new = new++) }
                '-' -> { removed++; lines += Line('-', line.drop(1), old = old++) }
                ' ' -> lines += Line(' ', line.drop(1), old++, new++)
                else -> lines += Line('!', line)
            }
        }
    }
}

internal fun reviewComment(path: String, line: GitLines.Line, staged: Boolean, input: String): String {
    val comment = input.trim()
    require(comment.isNotEmpty()) { "请填写批注" }
    val anchor = when {
        line.new != null -> "新行 " + line.new
        line.old != null -> "旧行 " + line.old
        else -> throw IllegalArgumentException("请选择代码行")
    }
    val area = if (staged) "已暂存" else "未暂存"
    return "审阅 $path · $area · $anchor\n> ${line.kind}${line.text}\n$comment"
}

private class ReviewState(directory: String, val scope: CoroutineScope) {
    val repo by lazy { GitWorkspace(File(directory)) }
    var data by mutableStateOf<GitSnapshot?>(null)
    var selection by mutableStateOf<GitEntry?>(null)
    var query by mutableStateOf("")
    var message by mutableStateOf("")
    var confirmation by mutableStateOf(false)
    var loading by mutableStateOf(false)
    var revision by mutableIntStateOf(0)
    var error by mutableStateOf<String?>(null)
    var result by mutableStateOf<String?>(null)

    fun refresh(committing: Boolean = false, selectAfter: GitEntry? = null, change: (() -> String)? = null) {
        if (loading) return
        loading = true
        error = null
        result = null
        scope.launch {
            try {
                if (change != null) {
                    try {
                        result = withContext(Dispatchers.IO) { change() }
                        if (committing) message = ""
                        if (selectAfter != null) selection = selectAfter
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        error = e.message ?: "Git 操作失败，请检查仓库状态。"
                    }
                }
                val snapshot = withContext(Dispatchers.IO) { repo.status() }
                data = snapshot
                revision++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                data = null
                error = e.message ?: "无法读取 Git 工作区。"
            } finally {
                loading = false
            }
        }
    }

    fun toggle(state: GitSnapshot, patch: GitPatch) {
        val target = if (patch.entry.area == GitArea.INDEX) GitArea.WORKTREE else GitArea.INDEX
        refresh(selectAfter = patch.entry.copy(area = target)) {
            repo.toggle(state, patch)
            (if (patch.entry.area == GitArea.INDEX) "已取消暂存 " else "已暂存 ") + patch.entry.path
        }
    }

    fun submit(state: GitSnapshot) {
        if (loading || !confirmation || message.isBlank()) return
        val note = message
        confirmation = false
        refresh(committing = true) {
            val revision = repo.commit(state, note)
            "已提交 " + state.staged.size + " 个文件 · " + revision
        }
    }
}

internal object GitPanel : DesktopGitView {
    override val icon = ImageVector.Builder("Git", 24.dp, 24.dp, 24f, 24f).apply {
        addPath(
            pathData = addPathNodes(
                "M6 3 v13 M6 16 c0 -6 12 -1 12 -9 M3.5 18.5 a2.5 2.5 0 1 0 5 0 a2.5 2.5 0 1 0 -5 0 " +
                    "M15.5 5 a2.5 2.5 0 1 0 5 0 a2.5 2.5 0 1 0 -5 0"
            ),
            stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round,
        )
    }.build()

    override suspend fun summary(directory: String): WorkspaceGitSummary? = withContext(Dispatchers.IO) {
        runCatching {
            val ws = GitWorkspace(File(directory))
            val snap = ws.status()
            val (added, removed) = ws.numStat(snap.root)
            WorkspaceGitSummary(
                repoName = snap.root.name,
                branch = snap.branchLabel,
                changedFiles = snap.items.map { it.path }.distinct().size,
                additions = added,
                deletions = removed,
            )
        }.getOrNull()
    }

    @Composable
    override fun Panel(directory: String, onClose: () -> Unit) {
        val scope = rememberCoroutineScope()
        val review = remember(directory) { ReviewState(directory, scope) }
        val colors = MaterialTheme.colorScheme
        LaunchedEffect(review) { review.refresh() }
        val data = review.data
        var expandedTrees by remember(directory) { mutableStateOf(false) }
        var trees by remember(directory) { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
        var treeStatus by remember(directory) { mutableStateOf("") }
        LaunchedEffect(expandedTrees, data, review.loading) {
            if (expandedTrees && data != null && !review.loading) {
                treeStatus = "读取中…"
                trees = emptyList()
                try {
                    trees = withContext(Dispatchers.IO) { GitWorkspace(data.root).worktrees() }
                    treeStatus = "${trees.size} 个"
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    treeStatus = e.message ?: "无法读取工作树"
                }
            }
        }
        Column(Modifier.fillMaxSize().background(colors.surface)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                Icon(icon, "Git", Modifier.size(20.dp), tint = colors.primary)
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("项目改动", color = colors.onSurface, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        if (data != null) {
                            Spacer(Modifier.width(12.dp))
                            Text(data.branchLabel, fontSize = 12.sp, color = colors.primary, fontFamily = appMonoFont(),
                                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                            if (data.head == null) Text("  首次提交", fontSize = 11.sp, color = colors.onSurfaceVariant)
                        }
                    }
                    SelectionContainer {
                        Text(data?.root?.path ?: directory, fontSize = 11.sp, fontFamily = appMonoFont(), color = colors.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                StudioIconButton(AppIcons.Refresh, "刷新 Git 改动", { review.refresh() })
                StudioIconButton(AppIcons.Close, "关闭 Git", onClose)
            }
            Box(Modifier.fillMaxWidth().height(2.dp)) {
                if (review.loading) LinearProgressIndicator(Modifier.fillMaxSize()) else StudioDivider()
            }
            if (data == null) {
                CenterMessage(review.error ?: "正在读取仓库…", Modifier.weight(1f), review.error != null)
            } else {
                Text(if (expandedTrees) "收起工作树 · $treeStatus" else "查看工作树",
                    color = colors.primary, fontSize = 12.sp, modifier = Modifier.fillMaxWidth()
                        .clickable { expandedTrees = !expandedTrees }.padding(horizontal = 16.dp, vertical = 7.dp))
                if (expandedTrees && trees.isNotEmpty()) {
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 145.dp)) {
                        items(trees.size) { index ->
                            val (path, label) = trees[index]
                            val active = File(path).absoluteFile.normalize() == data.root
                            SelectionContainer {
                                Column(Modifier.padding(horizontal = 16.dp, vertical = 5.dp)) {
                                    Text(if (active) "当前 · $label" else label,
                                        fontSize = 12.sp, color = if (active) colors.primary else colors.onSurface)
                                    Text(path, fontFamily = appMonoFont(), fontSize = 11.sp, color = colors.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
                if (data.root != File(directory).absoluteFile.normalize()) {
                    Text("当前项目位于仓库子目录，清单包含上方仓库内的所有改动。", fontSize = 12.sp,
                        color = colors.onSurfaceVariant, modifier = Modifier.fillMaxWidth().background(colors.surfaceContainerLow)
                            .padding(horizontal = 16.dp, vertical = 8.dp))
                }
                review.result?.let { Feedback(it, false) { review.result = null } }
                review.error?.let { Feedback(it, true) { review.error = null } }
                if (data.items.isEmpty()) {
                    CenterMessage("工作区没有改动", Modifier.weight(1f))
                } else {
                    val query = review.query.trim()
                    val visible = remember(data.items, query) {
                        data.items.filter { query.isEmpty() || it.path.contains(query, true) ||
                            it.previousPath?.contains(query, true) == true }
                    }
                    val selected = review.selection
                    val entry = visible.firstOrNull { it.path == selected?.path && it.area == selected.area }
                        ?: visible.firstOrNull { it.area == GitArea.CONFLICT }
                        ?: visible.firstOrNull { it.area == GitArea.WORKTREE }
                        ?: visible.firstOrNull()
                    BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                        val narrow = maxWidth < 640.dp
                        val listWidth = (maxWidth * 0.32f).coerceIn(222.dp, 320.dp)
                        val detail: @Composable () -> Unit = {
                            if (entry == null) CenterMessage("没有匹配的文件", Modifier.fillMaxSize())
                            else key(entry, review.revision) { FilePatch(review, data, entry) }
                        }
                        if (narrow) {
                            Column {
                                FilesList(review, visible, entry, Modifier.fillMaxWidth().height((this@BoxWithConstraints.maxHeight * .38f).coerceAtMost(260.dp)))
                                StudioDivider()
                                Box(Modifier.weight(1f)) { detail() }
                            }
                        } else {
                            Row {
                                FilesList(review, visible, entry, Modifier.width(listWidth).fillMaxHeight())
                                Box(Modifier.width(1.dp).fillMaxHeight().background(colors.outlineVariant))
                                Box(Modifier.weight(1f).fillMaxHeight()) { detail() }
                            }
                        }
                    }
                }
                StudioDivider()
                Row(Modifier.fillMaxWidth().background(colors.surfaceContainerLow).padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    val blocked = data.commitBlocked
                    val summary = if (data.items.isEmpty()) data.head?.let { "HEAD  " + it.take(10) } ?: "还没有提交"
                        else blocked ?: ("已暂存 " + data.staged.size + " 个文件，提交仅包含暂存版本")
                    Text(summary, color = colors.onSurfaceVariant, fontSize = 12.sp, lineHeight = 17.sp, modifier = Modifier.weight(1f))
                    StudioButton("本地提交…", onClick = { review.confirmation = true }, compact = true, primary = true,
                        enabled = blocked == null && !review.loading)
                }
                if (review.confirmation) CommitDialog(review, data)
            }
        }
    }
}

@Composable
private fun CenterMessage(message: String, modifier: Modifier, error: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Box(modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
        SelectionContainer {
            Text(message, color = if (error) colors.error else colors.onSurfaceVariant,
                textAlign = TextAlign.Center, fontSize = 13.sp, lineHeight = 20.sp)
        }
    }
}

@Composable
private fun Feedback(text: String, error: Boolean, close: () -> Unit) {
    val tint = if (error) MaterialTheme.colorScheme.error else if (LocalDarkTheme.current) Color(0xFF86D6AA) else AppColors.Emerald
    Row(Modifier.fillMaxWidth().background(tint.copy(alpha = .08f)).padding(start = 16.dp, end = 9.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        SelectionContainer(Modifier.weight(1f)) {
            Text(text, color = tint, fontSize = 12.sp, lineHeight = 17.sp, maxLines = 5, overflow = TextOverflow.Ellipsis)
        }
        StudioIconButton(AppIcons.Close, "关闭操作结果", close, size = 25.dp)
    }
}

@Composable
private fun FilesList(review: ReviewState, files: List<GitEntry>, selected: GitEntry?, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val list = rememberLazyListState()
    val groups = remember(files) { files.groupBy { it.area } }
    LaunchedEffect(review.query, review.revision) {
        val visible = list.layoutInfo.visibleItemsInfo
        if (selected == null || review.selection == null) {
            list.scrollToItem(0)
        } else {
            var offset = 0
            for (area in listOf(GitArea.CONFLICT, GitArea.WORKTREE, GitArea.INDEX)) {
                val group = groups[area] ?: continue
                if (area == selected.area) {
                    val index = offset + 1 + group.indexOf(selected)
                    if (visible.none { it.index == index }) list.scrollToItem((index - 1).coerceAtLeast(0))
                    break
                }
                offset += group.size + 1
            }
        }
    }
    Column(modifier.background(colors.surfaceContainerLowest)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 11.dp)
            .clip(RoundedCornerShape(6.dp)).background(colors.surfaceContainerHigh).padding(horizontal = 9.dp)
            .height(32.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(AppIcons.Search, null, Modifier.size(14.dp), tint = colors.onSurfaceVariant)
            Spacer(Modifier.width(7.dp))
            BasicTextField(
                value = review.query, onValueChange = { review.query = it }, singleLine = true,
                modifier = Modifier.weight(1f), textStyle = TextStyle(color = colors.onSurface, fontSize = 12.sp),
                cursorBrush = SolidColor(colors.primary), decorationBox = { field ->
                    if (review.query.isEmpty()) Text("筛选文件或路径", fontSize = 12.sp, color = colors.onSurfaceVariant)
                    field()
                },
            )
            if (review.query.isNotEmpty()) StudioIconButton(AppIcons.Close, "清空筛选", { review.query = "" }, size = 22.dp)
        }
        Box(Modifier.fillMaxWidth().weight(1f)) {
            LazyColumn(Modifier.fillMaxSize().padding(start = 7.dp, end = 9.dp), state = list) {
                for (area in listOf(GitArea.CONFLICT, GitArea.WORKTREE, GitArea.INDEX)) {
                    val entries = groups[area] ?: continue
                    val label = when (area) {
                        GitArea.CONFLICT -> "冲突"
                        GitArea.WORKTREE -> "未暂存"
                        GitArea.INDEX -> "已暂存"
                    }
                    item(key = area.name) {
                        Row(Modifier.fillMaxWidth().padding(start = 7.dp, end = 9.dp, top = 9.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(label, color = colors.onSurfaceVariant, fontWeight = FontWeight.SemiBold,
                                fontSize = 12.sp, modifier = Modifier.weight(1f))
                            Text(entries.size.toString(), color = colors.onSurfaceVariant, fontFamily = appMonoFont(), fontSize = 11.sp)
                        }
                    }
                    items(entries, key = { it.area.name + "/" + it.path }) { entry ->
                        GitFileRow(entry, selected == entry, enabled = !review.loading) { review.selection = entry }
                    }
                }
                item { Spacer(Modifier.height(10.dp)) }
            }
            VerticalScrollbar(rememberScrollbarAdapter(list), Modifier.align(Alignment.CenterEnd).fillMaxHeight())
        }
    }
}

@Composable
private fun GitFileRow(file: GitEntry, active: Boolean, enabled: Boolean, onSelect: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val bg = when {
        active -> colors.primary.copy(alpha = if (LocalDarkTheme.current) .17f else .11f)
        hovered -> colors.surfaceContainerHigh
        else -> Color.Transparent
    }
    val folder = file.path.substringBeforeLast('/', "")
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(5.dp)).background(bg).hoverable(interaction)
        .clickable(enabled = enabled, interactionSource = interaction, indication = null, onClick = onSelect)
        .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(if (file.area == GitArea.INDEX) AppIcons.Check else AppIcons.File, null, Modifier.size(15.dp),
            tint = if (active) colors.primary else colors.onSurfaceVariant)
        Column(Modifier.weight(1f)) {
            Text(file.path.substringAfterLast('/').ifEmpty { file.path }, fontSize = 12.5.sp,
                color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal)
            if (folder.isNotEmpty() || file.previousPath != null) {
                Text(file.previousPath?.let { "原路径  $it" } ?: folder, fontSize = 11.sp,
                    color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        val tint = when (file.code) {
            "A", "?" -> if (LocalDarkTheme.current) Color(0xFF86D6AA) else AppColors.Emerald
            "D" -> colors.error
            else -> if (file.area == GitArea.CONFLICT) colors.error else colors.primary
        }
        Text(file.label, fontSize = 11.sp, color = tint)
    }
}

@Composable
private fun FilePatch(review: ReviewState, data: GitSnapshot, entry: GitEntry) {
    var patch by remember { mutableStateOf<GitPatch?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    val colors = MaterialTheme.colorScheme
    LaunchedEffect(Unit) {
        try {
            patch = withContext(Dispatchers.IO) { review.repo.preview(data, entry) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            problem = e.message ?: "差异读取失败，请刷新。"
        }
    }
    val current = patch
    val lines = remember(current) { current?.let { GitLines(it.text) } }
    val indexed = entry.area == GitArea.INDEX
    val comparing = when {
        entry.area == GitArea.CONFLICT -> "合并冲突"
        indexed && data.head == null -> "首次提交   →   暂存区"
        indexed -> "HEAD   →   暂存区"
        entry.code == "?" -> "新文件   →   工作区"
        else -> "暂存区   →   工作区"
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                SelectionContainer {
                    Text(entry.path, fontFamily = appMonoFont(), fontSize = 12.sp, lineHeight = 17.sp,
                        color = colors.onSurface, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(comparing, fontSize = 11.sp, color = colors.onSurfaceVariant)
                    if (current != null && lines != null && !current.binary && !lines.clipped && !current.truncated &&
                        lines.added + lines.removed > 0) {
                        Text("+" + lines.added, fontFamily = appMonoFont(), fontSize = 11.sp,
                            color = if (LocalDarkTheme.current) Color(0xFF86D6AA) else AppColors.Emerald)
                        Text("−" + lines.removed, fontFamily = appMonoFont(), fontSize = 11.sp, color = colors.error)
                    }
                }
            }
            if (entry.area != GitArea.CONFLICT && !entry.submodule) {
                StudioButton(if (indexed) "取消暂存" else "暂存文件",
                    onClick = { if (current != null) review.toggle(data, current) },
                    enabled = current != null && current.blocked == null && !review.loading, compact = true,
                    leadingIcon = if (indexed) AppIcons.Back else AppIcons.Add)
            }
        }
        StudioDivider()
        if (current == null || lines == null) {
            CenterMessage(problem ?: "正在读取差异…", Modifier.weight(1f), problem != null)
        } else {
            val note = current.blocked ?: when {
                current.truncated || lines.clipped -> "只显示部分差异。暂存与取消暂存将作用于整个文件。"
                current.binary -> "二进制文件不显示文本差异，操作将作用于整个文件。"
                indexed && data.items.any { it.area == GitArea.WORKTREE && it.path == entry.path } ->
                    "该文件还有未暂存的编辑，本次提交会保留这些编辑。"
                else -> null
            }
            if (note != null) Text(note, fontSize = 12.sp, lineHeight = 18.sp, color = colors.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().background(colors.surfaceContainerLow).padding(horizontal = 16.dp, vertical = 10.dp))
            if (current.binary) {
                CenterMessage("二进制文件", Modifier.weight(1f))
            } else if (lines.lines.isNotEmpty()) {
                val quote = LocalQuote.current
                var selected by remember(entry, patch) { mutableStateOf<GitLines.Line?>(null) }
                if (quote != null && lines.lines.any { it.old != null || it.new != null }) {
                    Text("点击行号添加批注", fontSize = 11.5.sp, color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                }
                DiffLines(lines, Modifier.fillMaxWidth().weight(1f), if (quote == null) null else { row -> selected = row })
                if (quote != null) selected?.let { row ->
                    val path = if (row.new == null) entry.previousPath ?: entry.path else entry.path
                    ReviewNote(path, row, indexed, { selected = null }, quote)
                }
            }
        }
    }
}

@Composable
private fun ReviewNote(path: String, line: GitLines.Line, staged: Boolean, onDismiss: () -> Unit, onQuote: (String) -> Unit) {
    var note by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    val location = line.new?.let { "新行 $it" } ?: "旧行 ${line.old}"
    val area = if (staged) "已暂存" else "未暂存"
    val colors = MaterialTheme.colorScheme
    StudioDialog(title = "添加批注", subtitle = "$path  ·  $area  ·  $location", icon = AppIcons.Chat,
        width = 548.dp, onDismiss = onDismiss,
        footer = {
            StudioButton("取消", onClick = onDismiss)
            StudioButton("加入对话草稿", primary = true, enabled = note.isNotBlank(), onClick = {
                onQuote(reviewComment(path, line, staged, note))
                onDismiss()
            })
        }) {
        SelectionContainer {
            Text("${line.kind} ${line.text}", fontFamily = appMonoFont(), color = colors.onSurface, fontSize = 12.sp,
                lineHeight = 18.sp, maxLines = 4, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().background(colors.surfaceContainerLow, RoundedCornerShape(6.dp)).padding(12.dp))
        }
        StudioTextField(note, { note = it }, Modifier.focusRequester(focus), singleLine = false,
            minLines = 3, maxLines = 6, placeholder = "这行代码需要怎样修改？")
        LaunchedEffect(Unit) { focus.requestFocus() }
    }
}

@Composable
private fun DiffLines(lines: GitLines, modifier: Modifier, onNote: ((GitLines.Line) -> Unit)?) {
    val list = rememberLazyListState()
    val colors = MaterialTheme.colorScheme
    val dark = LocalDarkTheme.current
    val add = if (dark) Color(0xFF86D6AA) else Color(0xFF1F7A4D)
    val remove = if (dark) Color(0xFFF0A29D) else Color(0xFFA33A34)
    val mono = appMonoFont()
    val gutter = remember(lines) { ((lines.lines.maxOfOrNull { maxOf(it.old ?: 0, it.new ?: 0) } ?: 0).toString().length * 7 + 9).coerceAtLeast(29).dp }
    Box(modifier) {
        SelectionContainer {
            LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(bottom = 16.dp)) {
                items(lines.lines) { row ->
                    val color = when (row.kind) {
                        '+' -> add
                        '-' -> remove
                        '@' -> colors.primary
                        '!' -> colors.onSurfaceVariant
                        else -> colors.onSurface
                    }
                    val background = when (row.kind) {
                        '+', '-' -> color.copy(alpha = if (dark) .13f else .09f)
                        '@' -> colors.primary.copy(alpha = .09f)
                        else -> Color.Transparent
                    }
                    Row(Modifier.fillMaxWidth().background(background).padding(start = 5.dp, end = 11.dp,
                        top = if (row.kind == '@') 5.dp else 1.dp, bottom = if (row.kind == '@') 5.dp else 1.dp)) {
                        if (row.kind == '@' || row.kind == '!') {
                            Spacer(Modifier.width(11.dp))
                        } else {
                            val source = remember { MutableInteractionSource() }
                            val hover by source.collectIsHoveredAsState()
                            Row(Modifier.clip(RoundedCornerShape(3.dp)).hoverable(source)
                                .background(if (hover && onNote != null) colors.primaryContainer else Color.Transparent)
                                .clickable(enabled = onNote != null, onClickLabel = "添加批注") { onNote?.invoke(row) }) {
                                for (number in listOf(row.old, row.new)) {
                                    Text(number?.toString().orEmpty(), modifier = Modifier.width(gutter).padding(end = 6.dp),
                                        fontFamily = mono, fontSize = 10.5.sp, lineHeight = 18.sp,
                                        color = if (hover) colors.primary else colors.onSurfaceVariant,
                                        textAlign = TextAlign.End, maxLines = 1)
                                }
                            }
                            Text(row.kind.toString(), modifier = Modifier.width(17.dp), fontFamily = mono, fontSize = 12.sp,
                                lineHeight = 18.sp, color = color, textAlign = TextAlign.Center)
                        }
                        Text(row.text.ifEmpty { " " }, fontFamily = mono, fontSize = 12.sp, lineHeight = 18.sp,
                            color = color, modifier = Modifier.weight(1f))
                    }
                }
            }
        }
        VerticalScrollbar(rememberScrollbarAdapter(list), Modifier.align(Alignment.CenterEnd).fillMaxHeight())
    }
}

@Composable
private fun CommitDialog(review: ReviewState, data: GitSnapshot) {
    val colors = MaterialTheme.colorScheme
    val count = data.staged.size
    val pending = remember(data) { data.items.filter { it.area == GitArea.WORKTREE }.map { it.path }.toSet() }
    val list = rememberLazyListState()
    StudioDialog(
        title = "确认本地提交",
        subtitle = data.root.path,
        icon = GitPanel.icon,
        width = 570.dp,
        onDismiss = { review.confirmation = false },
        footer = {
            StudioButton("取消", onClick = { review.confirmation = false })
            StudioButton("确认提交", primary = true,
                enabled = review.message.isNotBlank() && data.commitBlocked == null && !review.loading,
                onClick = { review.submit(data) })
        },
    ) {
        Text("提交到 " + data.branchLabel + "  ·  已暂存 " + count + " 个文件",
            fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
        if (data.detached) Text("当前没有检出分支，切换前请为新提交保留引用。", color = colors.error, fontSize = 12.sp)
        Box(Modifier.fillMaxWidth().heightIn(max = minOf(156, count * 34 + 12).dp).background(colors.surfaceContainerLow)) {
            LazyColumn(Modifier.fillMaxWidth(), state = list, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) {
                items(data.staged) { entry ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(entry.label, color = colors.onSurfaceVariant, fontSize = 12.sp, modifier = Modifier.width(44.dp))
                        Text((entry.previousPath?.let { it + " → " } ?: "") + entry.path, fontSize = 12.sp,
                            lineHeight = 17.sp, fontFamily = appMonoFont(), color = colors.onSurface, modifier = Modifier.weight(1f))
                        if (entry.path in pending) Text("另有未暂存改动", color = colors.primary, fontSize = 11.sp)
                    }
                }
            }
            VerticalScrollbar(rememberScrollbarAdapter(list), Modifier.align(Alignment.CenterEnd).matchParentSize().wrapContentWidth(Alignment.End))
        }
        StudioTextField(value = review.message, onValueChange = { review.message = it }, label = "提交说明",
            placeholder = "简要说明这次改动", singleLine = false, minLines = 3, maxLines = 6, modifier = Modifier.fillMaxWidth())
        Text("仅提交清单中的暂存版本，未暂存的编辑保留在磁盘上。Git 将使用仓库的签名和钩子设置，应用不会推送。",
            fontSize = 12.sp, lineHeight = 18.sp, color = colors.onSurfaceVariant)
    }
}
