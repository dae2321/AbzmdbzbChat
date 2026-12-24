package com.abzmdbzb.chat.ui

import androidx.compose.foundation.background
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.abzmdbzb.chat.AppController
import com.abzmdbzb.chat.core.agent.InstructionsLoader
import com.abzmdbzb.chat.core.store.readTextFile
import com.abzmdbzb.chat.core.store.writeTextFile
import com.abzmdbzb.chat.ui.theme.AppColors
import com.abzmdbzb.chat.ui.theme.appMonoFont

/** 设置页「指令」分区：全局 AGENTS.md 编辑 + 当前工作区项目指令查看。 */
@Composable
fun InstructionsTab(controller: AppController) {
    val colors = MaterialTheme.colorScheme
    val workspace = controller.effectiveWorkspaceDir()
    val globalPath = InstructionsLoader.globalPath()
    var globalText by remember { mutableStateOf(readTextFile(globalPath).orEmpty()) }
    var savedHint by remember { mutableStateOf<String?>(null) }
    var saveOk by remember { mutableStateOf<Boolean?>(null) }
    val project = remember(workspace, controller.ticker) {
        InstructionsLoader.load(workspace, includeGlobal = false)
    }

    StudioPageHeader(
        title = "指令",
        subtitle = "每次对话自动注入全局指令与当前工作区项目指令（AGENTS.md / CLAUDE.md），目录越近优先级越高。",
    )

    StudioPanel(
        modifier = Modifier.padding(bottom = 14.dp),
        title = "全局指令",
        subtitle = globalPath,
        trailing = {
            StudioButton(
                "保存指令",
                primary = true,
                compact = true,
                onClick = {
                    val result = runCatching { writeTextFile(globalPath, globalText) }
                    saveOk = result.isSuccess
                    savedHint = if (result.isSuccess) "已保存全局指令" else "保存失败：${result.exceptionOrNull()?.message ?: "未知错误"}"
                    if (result.isSuccess) controller.tick()
                },
            )
        },
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 20.dp, vertical = 16.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            StudioTextField(
                value = globalText,
                onValueChange = { globalText = it; savedHint = null },
                placeholder = "例如：回答先给结论；不确定的信息明确标注；代码改动说明影响范围。",
                singleLine = false, minLines = 8, maxLines = 16,
            )
            savedHint?.let { StudioNotice(it, ok = saveOk) }
        }
    }

    StudioPanel(
        title = "当前工作区的项目指令",
        subtitle = workspace,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 20.dp, vertical = 16.dp),
    ) {
        if (project.files.isEmpty()) {
            Box(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                    .background(colors.surfaceContainerLow).padding(16.dp),
            ) {
                Text(
                    "当前工作区没有找到 AGENTS.md / CLAUDE.md。在工作区目录创建其中之一即可自动生效。",
                    fontSize = 12.5.sp, color = colors.onSurfaceVariant, lineHeight = 20.sp,
                )
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                project.files.forEach { file ->
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(file.path, fontSize = 11.sp, color = colors.primary, fontFamily = appMonoFont(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Box(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp))
                                .background(colors.surfaceContainerLow).padding(12.dp),
                        ) {
                            Text(
                                file.content.take(600) + if (file.content.length > 600) "\n…（共 ${file.content.length} 字）" else "",
                                fontSize = 12.sp, color = colors.onSurfaceVariant, lineHeight = 19.sp, fontFamily = appMonoFont(),
                            )
                        }
                    }
                }
            }
        }
    }
}
