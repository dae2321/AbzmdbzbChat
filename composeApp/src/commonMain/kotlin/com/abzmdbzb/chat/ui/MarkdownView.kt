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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.abzmdbzb.chat.ui.theme.AppColors
import com.abzmdbzb.chat.ui.theme.LocalDarkTheme
import com.abzmdbzb.chat.ui.theme.appMonoFont
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.sin

@Composable
fun ReasoningPanel(reasoning: String, thinking: Boolean) {
    val colors = MaterialTheme.colorScheme
    var expanded by remember { mutableStateOf(thinking) }
    LaunchedEffect(thinking, reasoning.length > 0) {
        if (thinking && reasoning.isNotBlank()) expanded = true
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
                "${reasoning.length} 字",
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
fun MarkdownContent(text: String, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val blocks = remember(text) { parseMarkdownBlocks(text) }
    // 行内代码不再铺底色、不再染成亮蓝：与正文保持同一明度，只靠等宽字形区分。
    val inlineCodeBg = Color.Transparent
    val inlineCodeFg = colors.onSurface.copy(alpha = 0.92f)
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
                        modifier = Modifier.padding(end = 8.dp),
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
            }
        }
    }
}

@Composable
private fun CodeBlockView(lang: String, code: String) {
    val colors = MaterialTheme.colorScheme
    val dark = LocalDarkTheme.current
    val bg = if (dark) Color(0xFF15130F) else Color(0xFFF1EEE7)
    val fg = if (dark) Color(0xFFE4DFD4) else Color(0xFF28251F)
    val dim = colors.onSurfaceVariant
    val shape = RoundedCornerShape(8.dp)
    Column(Modifier.fillMaxWidth().clip(shape).background(bg).border(1.dp, colors.outlineVariant, shape)) {
        Row(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(lang.ifBlank { "code" }, fontSize = 10.5.sp, color = dim, fontFamily = appMonoFont(),
                modifier = Modifier.weight(1f))
            CopyChip(text = code, compact = true)
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(colors.outlineVariant.copy(alpha = 0.7f)))
        Box(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
            Text(
                code, fontSize = 12.5.sp, lineHeight = 20.sp, fontFamily = appMonoFont(),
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