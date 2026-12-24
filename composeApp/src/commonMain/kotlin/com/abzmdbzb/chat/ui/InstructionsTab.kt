package com.abzmdbzb.chat.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.abzmdbzb.chat.AppController
import com.abzmdbzb.chat.core.agent.InstructionsLoader
import com.abzmdbzb.chat.core.store.readTextFile
import com.abzmdbzb.chat.core.store.writeTextFile

/** 设置页「指令」分区：全局 AGENTS.md 编辑 + 当前工作区项目指令查看。 */
@Composable
fun InstructionsTab(controller: AppController) {
    val colors = MaterialTheme.colorScheme
    val workspace = controller.effectiveWorkspaceDir()
    val globalPath = InstructionsLoader.globalPath()
    var globalText by remember { mutableStateOf(readTextFile(globalPath).orEmpty()) }
    var savedHint by remember { mutableStateOf<String?>(null) }
    val project = remember(workspace, controller.ticker) {
        InstructionsLoader.load(workspace, includeGlobal = false)
    }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("指令", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = colors.onSurface)
        Text(
            "每次对话都会把全局指令和当前工作区的项目指令注入系统提示词。项目指令支持 AGENTS.md / CLAUDE.md，越靠近工作目录的指令优先级越高。",
            fontSize = 12.5.sp, color = colors.onSurfaceVariant, lineHeight = 19.sp,
        )

        // 全局指令
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(colors.surfaceContainerLow)
                .border(1.dp, colors.outlineVariant, RoundedCornerShape(14.dp)).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("全局指令", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
            Text(
                globalPath, fontSize = 10.5.sp, color = colors.onSurfaceVariant.copy(alpha = 0.75f),
                fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            OutlinedTextField(
                value = globalText,
                onValueChange = { globalText = it; savedHint = null },
                modifier = Modifier.fillMaxWidth(),
                minLines = 8,
                maxLines = 16,
                placeholder = { Text("例如：回答先给结论；不确定的信息请明确标注；代码改动要说明影响范围。", fontSize = 12.sp) },
                shape = RoundedCornerShape(12.dp),
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    onClick = {
                        val result = runCatching { writeTextFile(globalPath, globalText) }
                        savedHint = if (result.isSuccess) "已保存全局指令" else "保存失败：${result.exceptionOrNull()?.message ?: "未知错误"}"
                        if (result.isSuccess) controller.tick()
                    },
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = colors.primary, contentColor = Color.White),
                ) { Text("保存指令", fontSize = 12.5.sp) }
                savedHint?.let { Text(it, fontSize = 11.5.sp, color = colors.onSurfaceVariant) }
            }
        }

        // 项目指令
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(colors.surfaceContainerLow)
                .border(1.dp, colors.outlineVariant, RoundedCornerShape(14.dp)).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("当前工作区的项目指令", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
            Text(
                workspace, fontSize = 10.5.sp, color = colors.onSurfaceVariant.copy(alpha = 0.75f),
                fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (project.files.isEmpty()) {
                Text(
                    "当前工作区没有找到 AGENTS.md / CLAUDE.md。在工作区目录创建其中之一即可自动生效。",
                    fontSize = 12.sp, color = colors.onSurfaceVariant, lineHeight = 18.sp,
                )
            } else {
                project.files.forEachIndexed { index, file ->
                    if (index > 0) {
                        Box(Modifier.fillMaxWidth().height(1.dp).background(colors.outlineVariant.copy(alpha = 0.7f)))
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            file.path, fontSize = 10.5.sp, color = colors.onSurfaceVariant.copy(alpha = 0.8f),
                            fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            file.content.take(600) + if (file.content.length > 600) "\n…（共 ${file.content.length} 字）" else "",
                            fontSize = 11.5.sp, color = colors.onSurfaceVariant, lineHeight = 18.sp,
                        )
                    }
                }
                if (project.truncated) {
                    Text("项目指令过长，超出部分已截断。", fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
                }
            }
        }
        Spacer(Modifier.height(4.dp))
    }
}