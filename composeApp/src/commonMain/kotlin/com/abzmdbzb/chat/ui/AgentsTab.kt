package com.abzmdbzb.chat.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.abzmdbzb.chat.AppController
import com.abzmdbzb.chat.core.model.AgentConfig
import com.abzmdbzb.chat.core.model.newId

/** 设置页「智能体」分区：分组列表 + 弹窗编辑。 */
@Composable
fun AgentsTab(controller: AppController) {
    val colors = MaterialTheme.colorScheme
    val agents = controller.agents()
    val activeId = controller.activeAgent().id
    var editing by remember { mutableStateOf<AgentConfig?>(null) }
    var creating by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf<AgentConfig?>(null) }

    StudioPageHeader(
        title = "智能体",
        subtitle = "每个智能体可绑定独立的系统提示词与模型；在输入框底部切换，当前选中的智能体作为新对话默认值。",
        action = {
            StudioButton("新建智能体", onClick = { creating = true }, primary = true, leadingIcon = AppIcons.Add)
        },
    )

    StudioPanel(contentPadding = PaddingValues(0.dp)) {
        agents.forEachIndexed { index, agent ->
            val active = agent.id == activeId
            Column(
                Modifier.fillMaxWidth()
                    .clickable { editing = agent }
                    .padding(horizontal = 20.dp, vertical = 15.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(34.dp).clip(RoundedCornerShape(10.dp))
                            .background(if (active) colors.primaryContainer else colors.surfaceContainerHigh),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            agent.name.take(1).uppercase(),
                            fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                            color = if (active) colors.primary else colors.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(agent.name, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
                            if (active) StudioBadge("当前使用")
                        }
                        if (agent.description.isNotBlank()) {
                            Spacer(Modifier.height(3.dp))
                            Text(agent.description, fontSize = 12.sp, color = colors.onSurfaceVariant, lineHeight = 18.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        if (agent.model.isNotBlank()) {
                            Spacer(Modifier.height(3.dp))
                            Text(controller.modelLabel(agent.model), fontSize = 11.sp, color = colors.onSurfaceVariant.copy(alpha = 0.85f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    if (!active) {
                        StudioButton("设为当前", compact = true, onClick = {
                            controller.selectAgentForActiveConversation(agent.id)
                            controller.notice = "当前智能体已切换为「${agent.name}」"
                        })
                        Spacer(Modifier.width(8.dp))
                    }
                    StudioButton("编辑", compact = true, onClick = { editing = agent })
                    if (agents.size > 1 && !agent.isBuiltinProtected()) {
                        Spacer(Modifier.width(4.dp))
                        StudioIconButton(AppIcons.Delete, "删除智能体", onClick = { confirmDelete = agent }, size = 30.dp, tint = colors.error)
                    }
                }
            }
            if (index != agents.lastIndex) StudioDivider(indent = 66.dp)
        }
    }

    if (creating || editing != null) {
        val base = editing
        AgentEditorDialog(
            initial = base,
            controller = controller,
            onDismiss = { creating = false; editing = null },
        )
    }

    confirmDelete?.let { agent ->
        StudioConfirmDialog(
            title = "删除智能体「${agent.name}」？",
            message = "绑定该智能体的会话会自动改用其他可用智能体。",
            onConfirm = { controller.deleteAgent(agent.id) },
            onDismiss = { confirmDelete = null },
        )
    }
}

private fun AgentConfig.isBuiltinProtected(): Boolean = id.startsWith("agent_default") || id == "agent_builtin"

@Composable
private fun AgentEditorDialog(initial: AgentConfig?, controller: AppController, onDismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    var name by remember { mutableStateOf(initial?.name.orEmpty()) }
    var description by remember { mutableStateOf(initial?.description.orEmpty()) }
    var prompt by remember { mutableStateOf(initial?.systemPrompt.orEmpty()) }
    var model by remember { mutableStateOf(initial?.model.orEmpty()) }
    val modelOptions = controller.availableModelOptions()

    StudioDialog(
        title = if (initial == null) "新建智能体" else "编辑智能体",
        subtitle = "提示词与模型绑定保存在本机，可绑定第三方直连模型。",
        onDismiss = onDismiss,
        width = 600.dp,
        icon = AppIcons.Chat,
        footer = {
            StudioButton("取消", onClick = onDismiss, compact = true)
            StudioButton(
                text = "保存智能体",
                primary = true,
                compact = true,
                enabled = name.isNotBlank(),
                onClick = {
                    val id = initial?.id ?: newId("agent")
                    if (controller.upsertAgent(AgentConfig(id = id, name = name, description = description, systemPrompt = prompt, model = model))) {
                        controller.notice = "已保存智能体「${name.trim()}」"
                        onDismiss()
                    } else {
                        controller.notice = "智能体名称不能为空"
                    }
                },
            )
        },
    ) {
        StudioTextField(name, { name = it }, label = "名称", placeholder = "例如：代码审查员")
        StudioTextField(description, { description = it }, label = "一句话描述（显示在切换列表中）", placeholder = "负责代码质量与潜在风险检查")
        StudioTextField(
            prompt, { prompt = it },
            label = "系统提示词",
            placeholder = "例如：回答前先给出结论，再列出依据；修改代码前说明影响范围。",
            singleLine = false, minLines = 4, maxLines = 10,
        )
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            StudioTextField(model, { model = it }, label = "绑定模型（留空跟随当前模型）", placeholder = "模型 ID 或内部键", mono = true)
            if (modelOptions.isNotEmpty()) {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    modelOptions.take(14).forEach { m ->
                        EditorChip(
                            label = if (m.isDirect) "${m.provider}/${m.name}" else m.name,
                            selected = model.trim() == m.key,
                        ) { model = if (model.trim() == m.key) "" else m.key }
                    }
                }
            }
        }
    }
}
