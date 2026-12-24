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
    val arrow by animateFloatAsState(if (expanded) 180f else 0f, spring(dampingRatio = 0.75f, stiffness = 400f), label = "reasoning_arrow")
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape)
            .background(colors.surfaceContainerHigh.copy(alpha = 0.7f))
            .border(1.dp, colors.outlineVariant, shape),
    ) {
        Row(
            Modifier.fillMaxWidth().clickable { expanded = !expanded }
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(AppIcons.Bolt, null, Modifier.size(14.dp), tint = colors.primary)
            Spacer(Modifier.width(6.dp))
            Text(
                if (thinking) "正在思考… ${reasoning.length} 字" else "已深度思考 · ${reasoning.length} 字",
                fontSize = 12.sp,
                fontWeight = if (thinking) FontWeight.Medium else FontWeight.Normal,
                color = if (thinking) colors.primary else colors.onSurfaceVariant,
            )
            Spacer(Modifier.weight(1f))
            Icon(AppIcons.Expand, null, Modifier.size(16.dp).rotate(arrow), tint = colors.onSurfaceVariant)
        }
        AnimatedVisibility(visible = expanded) {
            SelectionContainer {
                Text(
                    reasoning,
                    fontSize = 12.5.sp,
                    lineHeight = 19.sp,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 11.dp),
                )
            }
        }
    }
}

@Composable
fun TypingDots(alpha: Float = 1f) {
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
                Modifier.padding(horizontal = 2.5.dp).size(6.dp)
                    .graphicsLayer {
                        translationY = -3.5f * v * density
                        this.alpha = (0.35f + 0.65f * v) * alpha
                    }
                    .clip(CircleShape).background(colors.primary),
            )
        }
        Spacer(Modifier.width(6.dp))
        Text("生成中", fontSize = 11.5.sp, color = colors.onSurfaceVariant.copy(alpha = 0.85f * alpha))
    }
}

@Composable
fun MarkdownContent(text: String, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val blocks = remember(text) { parseMarkdownBlocks(text) }
    val codeBg = colors.surfaceContainerHigh
    val link = colors.primary
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (block in blocks) {
            when (block) {
                is MdBlock.Paragraph -> Text(
                    buildInlineMarkdown(block.text, codeBg, link, link),
                    fontSize = 15.sp,
                    lineHeight = 24.sp,
                    color = colors.onSurface,
                )
                is MdBlock.Heading -> Text(
                    buildInlineMarkdown(block.text, codeBg, link, link),
                    fontSize = when (block.level) {
                        1 -> 19.sp
                        2 -> 17.sp
                        3 -> 16.sp
                        else -> 15.sp
                    },
                    fontWeight = FontWeight.Bold,
                    lineHeight = 25.sp,
                    color = colors.onSurface,
                )
                is MdBlock.CodeBlock -> CodeBlockView(block.lang, block.code)
                is MdBlock.BulletItem -> Row(Modifier.fillMaxWidth()) {
                    Text(block.marker, fontSize = 14.sp, lineHeight = 23.sp, color = colors.primary,
                        modifier = Modifier.padding(end = 6.dp))
                    Text(
                        buildInlineMarkdown(block.text, codeBg, link, link),
                        fontSize = 14.5.sp, lineHeight = 23.sp, color = colors.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                }
                is MdBlock.Quote -> Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                        .background(colors.surfaceContainerHigh.copy(alpha = 0.7f))
                        .padding(horizontal = 11.dp, vertical = 9.dp),
                ) {
                    Box(Modifier.width(3.dp).height(18.dp).clip(RoundedCornerShape(2.dp)).background(colors.primary))
                    Spacer(Modifier.width(9.dp))
                    Text(
                        buildInlineMarkdown(block.text, codeBg, link, link),
                        fontSize = 13.5.sp, lineHeight = 20.sp, color = colors.onSurfaceVariant,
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
    val dark = LocalDarkTheme.current
    val bg = if (dark) Color(0xFF0D1016) else Color(0xFFF7F8FB)
    val fg = if (dark) Color(0xFFE6EAF2) else Color(0xFF232733)
    val header = if (dark) Color(0xFF141925) else Color(0xFFEEF1F6)
    val dim = if (dark) Color(0xFF8E99AE) else Color(0xFF6B7280)
    val shape = RoundedCornerShape(14.dp)
    Column(Modifier.fillMaxWidth().clip(shape).background(bg).border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)) {
        Row(
            Modifier.fillMaxWidth().background(header).padding(start = 12.dp, end = 6.dp, top = 5.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(lang.ifBlank { "code" }, fontSize = 10.5.sp, color = dim, fontFamily = FontFamily.Monospace,
                modifier = Modifier.weight(1f))
            CopyChip(text = code, compact = true)
        }
        Box(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
            Text(
                code, fontSize = 12.5.sp, lineHeight = 19.sp, fontFamily = FontFamily.Monospace,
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
        Modifier.clip(RoundedCornerShape(50)).clickable(enabled = text.isNotBlank()) {
            copyText(text)
            copied = true
        }.padding(horizontal = if (compact) 6.dp else 4.dp, vertical = if (compact) 3.dp else 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            if (copied) AppIcons.Check else AppIcons.Copy,
            contentDescription = "复制",
            modifier = Modifier.size(14.dp),
            tint = if (copied) AppColors.Emerald else colors.onSurfaceVariant,
        )
        if (!compact) {
            Spacer(Modifier.width(4.dp))
            Text(if (copied) "已复制" else "复制", fontSize = 11.sp,
                color = if (copied) AppColors.Emerald else colors.onSurfaceVariant)
        }
    }
}