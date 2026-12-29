package com.abzmdbzb.chat.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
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
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.abzmdbzb.chat.core.store.nowMillis
import com.abzmdbzb.chat.ui.theme.AppColors
import com.abzmdbzb.chat.ui.theme.LocalDarkTheme
import com.abzmdbzb.chat.ui.theme.appMonoFont
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.sin

@Composable
fun ReasoningPanel(reasoning: String, thinking: Boolean, startedAtMs: Long = 0L) {
    val colors = MaterialTheme.colorScheme
    var expanded by remember { mutableStateOf(thinking) }
    LaunchedEffect(thinking, reasoning.length > 0) {
        if (thinking && reasoning.isNotBlank()) expanded = true
    }
    var elapsedSec by remember(reasoning.hashCode()) { mutableStateOf(0L) }
    LaunchedEffect(thinking, startedAtMs) {
        if (thinking && startedAtMs > 0L) {
            while (true) {
                elapsedSec = ((nowMillis() - startedAtMs).coerceAtLeast(0L)) / 1000L
                delay(1000)
            }
        }
    }
    val arrow by animateFloatAsState(if (expanded) 180f else 0f, spring(dampingRatio = 0.82f, stiffness = 520f), label = "reasoning_arrow")
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.clip(RoundedCornerShape(6.dp)).clickable { expanded = !expanded }
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                if (thinking) "正在思考" else "思考过程",
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium,
                color = if (thinking) colors.onSurface else colors.onSurfaceVariant,
            )
            Spacer(Modifier.width(6.dp))
            Text(
                if (thinking && elapsedSec > 0L) "${reasoning.length} 字 · ${elapsedSec}s" else "${reasoning.length} 字",
                fontSize = 10.5.sp,
                fontFamily = appMonoFont(),
                color = colors.onSurfaceVariant.copy(alpha = 0.7f),
            )
            Spacer(Modifier.width(4.dp))
            Icon(AppIcons.Expand, null, Modifier.size(14.dp).rotate(arrow), tint = colors.onSurfaceVariant.copy(alpha = 0.75f))
        }
        AnimatedVisibility(visible = expanded) {
            SelectionContainer {
                Text(
                    reasoning,
                    fontSize = 12.5.sp,
                    lineHeight = 20.sp,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().padding(start = 2.dp, top = 4.dp, bottom = 6.dp),
                )
            }
        }
    }
}

@Composable
fun TypingDots(alpha: Float = 1f, label: String = "生成中") {
    val colors = MaterialTheme.colorScheme
    val transition = rememberInfiniteTransition(label = "typing")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1100, easing = LinearEasing)),
        label = "dots",
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
        repeat(3) { i ->
            val v = sin(((phase + i * 0.18f) * 2f * PI)).toFloat().coerceIn(0f, 1f)
            Box(
                Modifier.padding(horizontal = 2.5.dp).size(5.dp)
                    .graphicsLayer {
                        translationY = -3f * v * density
                        this.alpha = (0.25f + 0.6f * v) * alpha
                    }
                    .clip(CircleShape).background(colors.onSurfaceVariant),
            )
        }
        Spacer(Modifier.width(8.dp))
        if (label.isNotEmpty()) Text(label, fontSize = 11.5.sp, color = colors.onSurfaceVariant.copy(alpha = 0.8f * alpha))
    }
}

@Composable
fun MarkdownContent(text: String, modifier: Modifier = Modifier, cacheKey: String = "__default__") {
    val colors = MaterialTheme.colorScheme
    // 流式增量解析：只重算最后一个未闭合块，前面已封闭块复用
    val blocks = remember(text, cacheKey) { parseMarkdownBlocksStreaming(text, cacheKey = cacheKey) }
    val inlineCodeBg = colors.surfaceContainerHigh
    val inlineCodeFg = colors.onSurface
    val link = colors.primary
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(9.dp)) {
        for (block in blocks) {
            when (block) {
                is MdBlock.Paragraph -> Text(
                    buildInlineMarkdown(block.text, inlineCodeBg, inlineCodeFg, link),
                    fontSize = 15.sp,
                    lineHeight = 25.sp,
                    color = colors.onSurface,
                )
                is MdBlock.Heading -> Text(
                    buildInlineMarkdown(block.text, inlineCodeBg, inlineCodeFg, link),
                    fontSize = when (block.level) {
                        1 -> 20.sp
                        2 -> 17.sp
                        3 -> 15.5.sp
                        else -> 15.sp
                    },
                    fontWeight = FontWeight.SemiBold,
                    lineHeight = 26.sp,
                    color = colors.onSurface,
                )
                is MdBlock.CodeBlock -> CodeBlockView(block.lang, block.code)
                is MdBlock.BulletItem -> Row(Modifier.fillMaxWidth()) {
                    Text(
                        block.marker, fontSize = if (block.ordered) 13.5.sp else 14.sp, lineHeight = 24.sp,
                        color = colors.onSurfaceVariant.copy(alpha = 0.65f),
                        fontFamily = if (block.ordered) appMonoFont() else null,
                        modifier = Modifier.width(if (block.ordered) 22.dp else 14.dp),
                    )
                    Text(
                        buildInlineMarkdown(block.text, inlineCodeBg, inlineCodeFg, link),
                        fontSize = 14.5.sp, lineHeight = 24.sp, color = colors.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                }
                is MdBlock.Quote -> Row(
                    Modifier.fillMaxWidth().padding(vertical = 2.dp).clip(RoundedCornerShape(2.dp)),
                ) {
                    Box(Modifier.width(2.dp).height(18.dp).clip(RoundedCornerShape(1.dp)).background(colors.outline))
                    Spacer(Modifier.width(12.dp))
                    Text(
                        buildInlineMarkdown(block.text, inlineCodeBg, inlineCodeFg, link),
                        fontSize = 13.5.sp, lineHeight = 21.sp, color = colors.onSurfaceVariant,
                    )
                }
                is MdBlock.Divider -> Box(
                    Modifier.fillMaxWidth().padding(vertical = 4.dp).height(1.dp).background(colors.outlineVariant),
                )
                is MdBlock.Table -> MarkdownTableView(block, inlineCodeBg, inlineCodeFg, link)
            }
        }
    }
}

@Composable
private fun MarkdownTableView(
    table: MdBlock.Table,
    inlineCodeBg: Color,
    inlineCodeFg: Color,
    linkColor: Color,
) {
    val colors = MaterialTheme.colorScheme
    val cols = table.headers.size.coerceAtLeast(1)
    val minTableWidth = (cols * 132).dp
    // BoxWithConstraints 必须放在 horizontalScroll 外层：横向滚动会给子项无限宽约束，
    // 若在其内部读取 maxWidth 会得到 Dp.Infinity，导致 tableWidth 无穷大、表格被量成巨大空白区域。
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val tableWidth = minTableWidth.coerceAtLeast(maxWidth)
        val tableScroll = rememberScrollState()
        Box(Modifier.fillMaxWidth().horizontalScroll(tableScroll).touchDragScrollHorizontal(tableScroll)) {
            Column(
                Modifier.width(tableWidth).clip(RoundedCornerShape(8.dp))
                    .background(colors.surface)
                    .border(1.dp, colors.outlineVariant, RoundedCornerShape(8.dp)),
            ) {
                Row(Modifier.fillMaxWidth().background(colors.surfaceContainerLow)) {
                    table.headers.forEachIndexed { idx, h ->
                        Text(
                            text = buildInlineMarkdown(h, inlineCodeBg, inlineCodeFg, linkColor),
                            fontSize = 13.5.sp,
                            lineHeight = 20.sp,
                            fontWeight = FontWeight.SemiBold,
                            textAlign = table.alignments.getOrElse(idx) { TextAlign.Start },
                            color = colors.onSurface,
                            modifier = Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 9.dp),
                        )
                    }
                }
                table.rows.forEachIndexed { rIdx, row ->
                    Box(Modifier.fillMaxWidth().height(1.dp).background(colors.outlineVariant.copy(alpha = 0.75f)))
                    Row(Modifier.fillMaxWidth()) {
                        row.forEachIndexed { idx, cell ->
                            Text(
                                text = buildInlineMarkdown(cell, inlineCodeBg, inlineCodeFg, linkColor),
                                fontSize = 13.5.sp,
                                lineHeight = 20.sp,
                                textAlign = table.alignments.getOrElse(idx) { TextAlign.Start },
                                color = colors.onSurface,
                                modifier = Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 8.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

private val CODE_KEYWORDS = setOf(
    "fun", "val", "var", "class", "object", "interface", "if", "else", "when", "for", "while", "return", "import", "package",
    "public", "private", "internal", "protected", "static", "final", "void", "int", "long", "boolean", "def", "async", "await",
    "function", "const", "let", "export", "from", "as", "new", "try", "catch", "throw", "true", "false", "null", "None", "True", "False",
    "struct", "enum", "impl", "pub", "fn", "use", "mod", "type", "extends", "implements", "override", "suspend",
)
private val CODE_TOKEN = Regex("""(\"[^"\n]*\"|'[^'\n]*'|`[^`\n]*`|//[^\n]*|#[^\n]*|[A-Za-z_][A-Za-z0-9_]*)""")

private fun highlightCode(code: String, fg: Color, keywordColor: Color, stringColor: Color, commentColor: Color) = buildAnnotatedString {
    var pos = 0
    for (m in CODE_TOKEN.findAll(code)) {
        if (m.range.first > pos) append(code.substring(pos, m.range.first))
        val tok = m.value
        val color = when {
            tok.startsWith("//") || tok.startsWith("#") -> commentColor
            tok.startsWith("\"") || tok.startsWith("'") || tok.startsWith("`") -> stringColor
            tok in CODE_KEYWORDS -> keywordColor
            else -> null
        }
        if (color != null) withStyle(SpanStyle(color = color)) { append(tok) } else append(tok)
        pos = m.range.last + 1
    }
    if (pos < code.length) append(code.substring(pos))
}

@Composable
private fun CodeBlockView(lang: String, code: String) {
    val colors = MaterialTheme.colorScheme
    val dark = LocalDarkTheme.current
    val desktop = LocalWorkspaceView.current != null
    val bg = if (desktop) colors.surfaceContainerLow else if (dark) Color(0xFF15130F) else Color(0xFFF1EEE7)
    val fg = if (desktop) colors.onSurface else if (dark) Color(0xFFE4DFD4) else Color(0xFF28251F)
    val kw = if (dark) Color(0xFF90B0CC) else Color(0xFF2F5175)
    val str = if (dark) Color(0xFF8FC7A2) else Color(0xFF2D6A4F)
    val cmt = if (desktop) colors.onSurfaceVariant else if (dark) Color(0xFF8B857A) else Color(0xFF857E73)
    val plainLang = lang.lowercase() !in setOf("text", "txt", "plaintext", "log", "output", "diff")
    val highlighted = remember(code, dark, lang, desktop) {
        if (plainLang && code.length < 40_000) highlightCode(code, fg, kw, str, cmt)
        else androidx.compose.ui.text.AnnotatedString(code)
    }
    val shape = RoundedCornerShape(8.dp)
    Column(Modifier.fillMaxWidth().clip(shape).background(bg).border(1.dp, colors.outlineVariant, shape)) {
        Row(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(lang.ifBlank { "code" }, fontSize = 10.5.sp, color = colors.onSurfaceVariant, fontFamily = appMonoFont(),
                modifier = Modifier.weight(1f))
            CopyChip(text = code, compact = true)
        }
        if (!desktop) Box(Modifier.fillMaxWidth().height(1.dp).background(colors.outlineVariant.copy(alpha = 0.7f)))
        val codeScroll = rememberScrollState()
        Box(Modifier.fillMaxWidth().horizontalScroll(codeScroll).touchDragScrollHorizontal(codeScroll)) {
            Text(
                highlighted, fontSize = if (desktop) 13.sp else 12.5.sp, lineHeight = 20.sp, fontFamily = appMonoFont(),
                color = fg, modifier = Modifier.padding(horizontal = 12.dp, vertical = 11.dp),
            )
        }
    }
}

@Composable
fun CopyChip(text: String, compact: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1500)
            copied = false
        }
    }
    Row(
        Modifier.clip(RoundedCornerShape(5.dp)).clickable(enabled = text.isNotBlank()) {
            copyText(text)
            copied = true
        }.padding(horizontal = if (compact) 6.dp else 4.dp, vertical = if (compact) 3.dp else 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            if (copied) AppIcons.Check else AppIcons.Copy,
            contentDescription = "复制",
            modifier = Modifier.size(13.dp),
            tint = if (copied) colors.onSurface else colors.onSurfaceVariant.copy(alpha = 0.8f),
        )
        if (!compact) {
            Spacer(Modifier.width(4.dp))
            Text(if (copied) "已复制" else "复制", fontSize = 11.sp,
                color = if (copied) colors.onSurface else colors.onSurfaceVariant)
        }
    }
}
