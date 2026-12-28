package com.abzmdbzb.chat.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.abzmdbzb.chat.model.FileChange
import com.abzmdbzb.chat.ui.theme.AppColors
import com.abzmdbzb.chat.ui.theme.LocalDarkTheme

/** 文件改动统计：+新增 -删除。 */
@Composable
fun ChangeStats(change: FileChange, modifier: Modifier = Modifier) {
    Row(modifier) {
        if (change.added > 0) {
            Text("+${change.added}", fontSize = 10.5.sp, color = AppColors.Emerald, fontFamily = FontFamily.Monospace)
            Spacer(Modifier.width(5.dp))
        }
        if (change.removed > 0) {
            Text("-${change.removed}", fontSize = 10.5.sp, color = AppColors.Rose, fontFamily = FontFamily.Monospace)
        }
        if (change.added == 0 && change.removed == 0) {
            Text("无内容变化", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** 行级 diff 展示：等宽字体、新增/删除行浅色底，长内容在框内滚动。 */
@Composable
fun DiffBlock(change: FileChange, modifier: Modifier = Modifier, maxHeight: Dp = 280.dp) {
    val colors = MaterialTheme.colorScheme
    val dark = LocalDarkTheme.current
    val lines = remember(change.diff) { change.diff.lines() }
    val scroll = rememberScrollState()
    Column(
        modifier.clip(RoundedCornerShape(10.dp))
            .background(colors.surfaceContainerLow)
            .border(1.dp, colors.outlineVariant, RoundedCornerShape(10.dp))
            .heightIn(max = maxHeight)
            .verticalScroll(scroll).touchDragScroll(scroll)
            .padding(vertical = 6.dp),
    ) {
        lines.forEach { line ->
            val isAdd = line.startsWith("+") && !line.startsWith("+++")
            val isDel = line.startsWith("-") && !line.startsWith("---")
            val isHeader = line.startsWith("@@") || line.startsWith("+++") || line.startsWith("---")
            val bg: Color = when {
                isAdd -> AppColors.Emerald.copy(alpha = if (dark) 0.16f else 0.10f)
                isDel -> AppColors.Rose.copy(alpha = if (dark) 0.18f else 0.10f)
                else -> Color.Transparent
            }
            val fg: Color = when {
                isAdd -> if (dark) Color(0xFF86D6AA) else Color(0xFF1F7A4D)
                isDel -> if (dark) Color(0xFFF0A29D) else Color(0xFFA33A34)
                isHeader -> colors.primary.copy(alpha = 0.85f)
                else -> colors.onSurfaceVariant
            }
            Text(
                line.ifEmpty { " " },
                fontSize = 11.5.sp,
                lineHeight = 17.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = if (isHeader) FontWeight.Medium else FontWeight.Normal,
                color = fg,
                modifier = Modifier.fillMaxWidth().background(bg).padding(horizontal = 10.dp),
            )
        }
    }
}