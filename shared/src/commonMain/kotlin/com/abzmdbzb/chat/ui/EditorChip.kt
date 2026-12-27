package com.abzmdbzb.chat.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.abzmdbzb.chat.ui.theme.appMonoFont

/** 通用选项标签：克制方角块，替代胶囊墙。 */
@Composable
fun EditorChip(label: String, selected: Boolean = false, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val bg by animateColorAsState(if (selected) colors.primaryContainer.copy(alpha = 0.85f) else colors.surfaceContainerLow, tween(140))
    val borderColor by animateColorAsState(if (selected) colors.primary.copy(alpha = 0.7f) else colors.outline.copy(alpha = 0.7f), tween(140))
    Box(
        Modifier.clip(RoundedCornerShape(7.dp))
            .background(bg)
            .border(1.dp, borderColor, RoundedCornerShape(7.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
    ) {
        Text(
            label,
            fontSize = 11.5.sp,
            color = if (selected) colors.primary else colors.onSurface,
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
            fontFamily = appMonoFont(),
        )
    }
}
