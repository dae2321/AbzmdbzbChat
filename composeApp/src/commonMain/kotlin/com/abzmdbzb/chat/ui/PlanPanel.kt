package com.abzmdbzb.chat.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.abzmdbzb.chat.model.PlanStep
import com.abzmdbzb.chat.model.PlanStepStatus

/** 对话内的执行计划清单：显示进度、当前步骤与已完成状态，可折叠。 */
@Composable
fun PlanPanel(plan: List<PlanStep>, modifier: Modifier = Modifier) {
    if (plan.isEmpty()) return
    val colors = MaterialTheme.colorScheme
    var expanded by remember { mutableStateOf(true) }
    val done = plan.count { it.status == PlanStepStatus.COMPLETED }
    val allDone = done == plan.size
    val chevron by animateFloatAsState(
        if (expanded) 180f else 0f,
        spring(dampingRatio = 0.82f, stiffness = 520f),
        label = "plan_chevron",
    )
    val headerText by animateColorAsState(
        if (allDone) colors.primary else colors.onSurface,
        label = "plan_header_color",
    )
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .background(colors.surfaceContainerLow)
            .border(1.dp, colors.outlineVariant.copy(alpha = 0.85f), RoundedCornerShape(12.dp)),
    ) {
        Row(
            Modifier.fillMaxWidth().clickable { expanded = !expanded }
                .padding(horizontal = 13.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("执行计划", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = headerText)
            Spacer(Modifier.width(7.dp))
            Text(
                if (allDone) "全部完成 · $done/${plan.size}" else "进行中 · $done/${plan.size}",
                fontSize = 11.sp, color = colors.onSurfaceVariant,
            )
            Spacer(Modifier.weight(1f))
            Icon(AppIcons.Expand, null, Modifier.size(15.dp).rotate(chevron), tint = colors.onSurfaceVariant.copy(alpha = 0.8f))
        }
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            Column(Modifier.fillMaxWidth().padding(start = 13.dp, end = 13.dp, bottom = 10.dp, top = 1.dp)) {
                plan.forEach { step ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(14.dp), contentAlignment = Alignment.Center) {
                            when (step.status) {
                                PlanStepStatus.COMPLETED ->
                                    Icon(AppIcons.Check, null, Modifier.size(13.dp), tint = colors.primary)
                                PlanStepStatus.IN_PROGRESS ->
                                    Box(Modifier.width(2.dp).height(11.dp).clip(RoundedCornerShape(1.dp)).background(colors.primary))
                                PlanStepStatus.PENDING ->
                                    Box(Modifier.size(6.dp).border(1.dp, colors.outline, CircleShape))
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(
                            step.title,
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                            color = when (step.status) {
                                PlanStepStatus.COMPLETED -> colors.onSurfaceVariant
                                PlanStepStatus.IN_PROGRESS -> colors.onSurface
                                PlanStepStatus.PENDING -> colors.onSurfaceVariant.copy(alpha = 0.8f)
                            },
                            fontWeight = if (step.status == PlanStepStatus.IN_PROGRESS) FontWeight.Medium else FontWeight.Normal,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}