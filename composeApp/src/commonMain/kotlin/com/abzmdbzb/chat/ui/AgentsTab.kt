package com.abzmdbzb.chat.ui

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.abzmdbzb.chat.core.model.AgentConfig
import com.abzmdbzb.chat.core.model.newId

/** 设置页「智能体」分区：管理可复用角色设定（系统提示词 + 绑定模型）。 */
@Composable
fun AgentsTab(controller: AppController) {
    val colors = MaterialTheme.colorScheme
    val agents = controller.agents()
    val activeId = controller.activeAgent().id
    var editingId by remember { mutableStateOf<String?>(null) }
    var name by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var prompt by remember { mutableStateOf("") }
    var model by remember { mutableStateOf("") }
    var confirmDelete by remember { mutableStateOf<AgentConfig?>(null) }
    val newSentinel = "__new__"

    fun openEditor(agent: AgentConfig?) {
        editingId = agent?.id ?: newSentinel
        name = agent?.name.orEmpty()
        description = agent?.description.orEmpty()
        prompt = agent?.systemPrompt.orEmpty()
        model = agent?.model.orEmpty()
    }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("智能体", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = colors.onSurface)
        Text(
            "每个智能体可绑定独立的系统提示词与模型；在对话页顶栏随时切换，当前选中的智能体会作为新对话默认值。",
            fontSize = 12.5.sp, color = colors.onSurfaceVariant, lineHeight = 19.sp,
        )

        if (editingId != null) {
            val isNew = editingId == newSentinel
            val shape = RoundedCornerShape(14.dp)
            Column(
                Modifier.fillMaxWidth().clip(shape).background(colors.surfaceContainerLow)
                    .border(1.dp, colors.outlineVariant, shape).padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(if (isNew) "新建智能体" else "编辑智能体", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
                OutlinedTextField(
                    value = name, onValueChange = { name = it }, modifier = Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("名称", fontSize = 12.sp) }, shape = RoundedCornerShape(12.dp),
                )
                OutlinedTextField(
                    value = description, onValueChange = { description = it }, modifier = Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("一句话描述（显示在切换列表中）", fontSize = 12.sp) }, shape = RoundedCornerShape(12.dp),
                )
                OutlinedTextField(
                    value = prompt, onValueChange = { prompt = it }, modifier = Modifier.fillMaxWidth(),
                    minLines = 4, maxLines = 10, label = { Text("系统提示词", fontSize = 12.sp) },
                    placeholder = { Text("例如：回答前先给出结论，再列出依据。", fontSize = 12.sp) },
                    shape = RoundedCornerShape(12.dp),
                )
                OutlinedTextField(
                    value = model, onValueChange = { model = it }, modifier = Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("绑定模型（留空跟随当前模型）", fontSize = 12.sp) },
                    placeholder = { Text("模型 ID", fontSize = 12.sp) }, shape = RoundedCornerShape(12.dp),
                )
                val modelOptions = controller.availableModelOptions()
                if (modelOptions.isNotEmpty()) {
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        modelOptions.forEach { m ->
                            val selected = model.trim() == m.key
                            Text(
                                if (m.isDirect) "${m.provider} · ${m.name}" else m.name, fontSize = 11.sp,
                                color = if (selected) colors.primary else colors.onSurfaceVariant,
                                modifier = Modifier.clip(RoundedCornerShape(8.dp))
                                    .background(if (selected) colors.primaryContainer.copy(alpha = 0.6f) else colors.surfaceContainerHigh)
                                    .clickable { model = m.key }
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                            )
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = {
                            val id = if (isNew) newId("agent") else editingId!!
                            if (controller.upsertAgent(AgentConfig(id = id, name = name, description = description, systemPrompt = prompt, model = model))) {
                                controller.notice = "已保存智能体「${name.trim()}」"
                                editingId = null
                            } else {
                                controller.notice = "智能体名称不能为空"
                            }
                        },
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = colors.primary, contentColor = Color.White),
                    ) { Text("保存智能体", fontSize = 12.5.sp) }
                    OutlinedButton(
                        onClick = { editingId = null },
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.onSurface),
                    ) { Text("取消", fontSize = 12.5.sp) }
                }
            }
        } else {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(colors.surfaceContainerLow)
                    .border(1.dp, colors.outlineVariant, RoundedCornerShape(14.dp)),
            ) {
                agents.forEachIndexed { index, agent ->
                    val active = agent.id == activeId
                    Column(Modifier.fillMaxWidth().clickable { openEditor(agent) }.padding(horizontal = 18.dp, vertical = 13.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                agent.name, fontSize = 13.5.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                color = colors.onSurface, modifier = Modifier.weight(1f),
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            if (active) {
                                Text("当前", fontSize = 10.5.sp, color = colors.primary, fontWeight = FontWeight.Medium)
                            }
                        }
                        if (agent.description.isNotBlank()) {
                            Spacer(Modifier.height(3.dp))
                            Text(agent.description, fontSize = 11.5.sp, color = colors.onSurfaceVariant, lineHeight = 17.sp,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        if (agent.model.isNotBlank()) {
                            Spacer(Modifier.height(4.dp))
                            Text("模型 · ${controller.modelLabel(agent.model)}", fontSize = 10.5.sp, color = colors.onSurfaceVariant.copy(alpha = 0.75f),
                                fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (!active) {
                                Text(
                                    "设为当前", fontSize = 11.5.sp, color = colors.primary,
                                    modifier = Modifier.clickable {
                                        controller.selectAgentForActiveConversation(agent.id)
                                        controller.notice = "当前智能体已切换为「${agent.name}」"
                                    },
                                )
                            }
                            Text(
                                "编辑", fontSize = 11.5.sp, color = colors.onSurfaceVariant,
                                modifier = Modifier.clickable { openEditor(agent) },
                            )
                            if (agents.size > 1) {
                                Text(
                                    "删除", fontSize = 11.5.sp, color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.clickable { confirmDelete = agent },
                                )
                            }
                        }
                    }
                    if (index != agents.lastIndex) {
                        Box(Modifier.fillMaxWidth().padding(horizontal = 18.dp).height(1.dp).background(colors.outlineVariant.copy(alpha = 0.7f)))
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
                OutlinedButton(
                    onClick = { openEditor(null) },
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.onSurface),
                ) { Text("新建智能体", fontSize = 12.5.sp) }
            }
        }
    }

    confirmDelete?.let { agent ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("删除智能体「${agent.name}」？", fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
            text = { Text("绑定该智能体的会话会自动改用其他可用智能体。", fontSize = 12.5.sp, lineHeight = 19.sp) },
            confirmButton = {
                TextButton(onClick = {
                    controller.deleteAgent(agent.id)
                    confirmDelete = null
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("取消") } },
        )
    }
}