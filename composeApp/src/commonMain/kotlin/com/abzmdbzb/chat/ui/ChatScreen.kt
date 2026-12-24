@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.foundation.ExperimentalFoundationApi::class,
)

package com.abzmdbzb.chat.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.abzmdbzb.chat.AppController
import com.abzmdbzb.chat.PendingToolApproval
import com.abzmdbzb.chat.core.catalog.ModelValidator
import com.abzmdbzb.chat.core.store.isDesktopPlatform
import com.abzmdbzb.chat.core.store.nowMillis
import com.abzmdbzb.chat.core.model.DEFAULT_WORKSPACE_ID
import com.abzmdbzb.chat.core.model.WorkspaceConfig
import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.Conversation
import com.abzmdbzb.chat.model.Role
import com.abzmdbzb.chat.ui.theme.AppColors
import com.abzmdbzb.chat.ui.theme.LocalDarkTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.sin

@Composable
fun ChatScreen(controller: AppController) {
    if (isDesktopPlatform) {
        DesktopChatScreen(controller)
        return
    }
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val conv = controller.activeConversation()
    val generating = controller.generatingMessageId != null

    PlatformBackHandler(enabled = drawerState.isOpen) {
        scope.launch { drawerState.close() }
    }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        ModalNavigationDrawer(
            drawerState = drawerState,
            drawerContent = {
                ConversationDrawer(controller) {
                    scope.launch { drawerState.close() }
                }
            },
        ) {
            Column(
                Modifier.fillMaxSize().statusBarsPadding().imePadding(),
            ) {
                ChatTopBar(controller, conv, onMenu = { scope.launch { drawerState.open() } })
                MessageList(controller, conv, Modifier.weight(1f))
                ChatBottomBar(controller, generating)
            }
        }

        NoticePill(
            notice = controller.notice,
            onDismiss = { controller.notice = null },
            modifier = Modifier.align(Alignment.BottomCenter).padding(horizontal = 24.dp, vertical = 112.dp),
        )
    }

    val approval = controller.pendingApproval
    if (approval != null) {
        ToolApprovalDialog(approval) { allow -> controller.resolveApproval(allow) }
    }
}

@Composable
private fun ToolApprovalDialog(approval: PendingToolApproval, onDecision: (Boolean) -> Unit) {
    val colors = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = { onDecision(false) },
        containerColor = colors.surface,
        title = {
            Text("允许 Agent 执行操作？", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = colors.onSurface)
        },
        text = {
            Column {
                Text("工具：${approval.toolName}", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
                Spacer(Modifier.height(3.dp))
                Text(approval.description, fontSize = 11.5.sp, lineHeight = 16.sp, color = colors.onSurfaceVariant)
                Spacer(Modifier.height(10.dp))
                Box(
                    Modifier.fillMaxWidth().heightIn(max = 200.dp).clip(RoundedCornerShape(12.dp))
                        .background(colors.surfaceContainerHigh)
                        .border(1.dp, colors.outline.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                        .verticalScroll(rememberScrollState())
                        .padding(10.dp),
                ) {
                    SelectionContainer {
                        Text(
                            approval.args.ifBlank { "{}" },
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            color = colors.onSurface,
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "确认内容符合你的意图再允许；拒绝后 Agent 会换其他方式或向你说明。",
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    color = colors.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            Button(onClick = { onDecision(true) }, shape = RoundedCornerShape(50)) { Text("允许执行") }
        },
        dismissButton = {
            TextButton(onClick = { onDecision(false) }) { Text("拒绝") }
        },
    )
}

@Composable
private fun ChatTopBar(controller: AppController, conv: Conversation, onMenu: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onMenu) {
            Icon(AppIcons.Menu, contentDescription = "会话列表", tint = colors.onSurface)
        }
        Text(
            conv.title.ifBlank { "新对话" },
            modifier = Modifier.weight(1f).padding(horizontal = 6.dp),
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
            color = colors.onSurface,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        IconButton(onClick = { controller.newConversation() }) {
            Icon(AppIcons.NewChat, contentDescription = "新对话", tint = colors.onSurface)
        }
    }
}

@Composable
private fun MessageList(controller: AppController, conv: Conversation, modifier: Modifier = Modifier) {
    val listState = rememberLazyListState()
    val last = conv.messages.lastOrNull()
    LaunchedEffect(conv.id, conv.messages.size, last?.content?.length, last?.reasoning?.length) {
        if (conv.messages.isNotEmpty()) {
            listState.scrollToItem(conv.messages.lastIndex)
        }
    }
    if (conv.messages.isEmpty()) {
        EmptyState(modifier)
    } else {
        LazyColumn(
            state = listState,
            modifier = modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            itemsIndexed(conv.messages, key = { _, m -> m.id }) { index, msg ->
                MessageItem(
                    message = msg,
                    isGenerating = controller.generatingMessageId == msg.id,
                    isLast = index == conv.messages.lastIndex,
                    onRetry = { controller.retryLast() },
                )
            }
            item { Spacer(Modifier.height(4.dp)) }
        }
    }
}

/** 首页空状态：与 DeepSeek 安卓版一致 —— 居中 Logo + 问候语，不放多余卡片。 */
@Composable
private fun EmptyState(modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { shown = true }
    val logoScale by animateFloatAsState(
        targetValue = if (shown) 1f else 0.86f,
        animationSpec = spring(dampingRatio = 0.65f, stiffness = 260f),
        label = "logoScale",
    )
    val contentAlpha by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = tween(420, delayMillis = 90),
        label = "contentAlpha",
    )
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            BrandLogo(
                modifier = Modifier.graphicsLayer {
                    scaleX = logoScale
                    scaleY = logoScale
                    alpha = logoScale.coerceIn(0f, 1f)
                },
                size = 76.dp,
            )
            Spacer(Modifier.height(18.dp))
            Text(
                "嗨！我是 Abzmdbzb AI",
                fontSize = 22.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurface,
                textAlign = TextAlign.Center,
                modifier = Modifier.graphicsLayer { alpha = contentAlpha },
            )
            Spacer(Modifier.height(10.dp))
            Text(
                "我可以帮你答疑、写作、写代码，\n请把你的任务交给我吧~",
                fontSize = 13.sp,
                lineHeight = 21.sp,
                color = colors.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.graphicsLayer { alpha = contentAlpha },
            )
        }
    }
}

@Composable
private fun MessageItem(
    message: ChatMessage,
    isGenerating: Boolean,
    isLast: Boolean,
    onRetry: () -> Unit,
    wide: Boolean = false,
) {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { visible = true }
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(220)) +
            slideInVertically(spring(dampingRatio = 0.85f, stiffness = 360f)) { it / 8 },
    ) {
        when (message.role) {
            Role.USER -> UserBubble(message.content, if (wide) 520.dp else 300.dp)
            Role.TOOL -> ToolResultCard(message)
            else -> AssistantMessage(message, isGenerating, isLast, onRetry)
        }
    }
}

@Composable
private fun ToolResultCard(message: ChatMessage) {
    val colors = MaterialTheme.colorScheme
    var expanded by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(14.dp)
    val denied = !message.toolOk && message.content.startsWith("用户拒绝")
    val statusText = when {
        message.toolOk -> "完成"
        denied -> "已拒绝"
        else -> "失败"
    }
    val statusColor = when {
        message.toolOk -> colors.primary
        denied -> colors.onSurfaceVariant
        else -> colors.error
    }
    Column(
        Modifier.fillMaxWidth().clip(shape)
            .background(colors.surfaceContainerHigh.copy(alpha = 0.55f))
            .border(1.dp, colors.outline.copy(alpha = 0.6f), shape)
            .clickable { expanded = !expanded }
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.clip(RoundedCornerShape(6.dp)).background(colors.primary.copy(alpha = 0.12f))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Text("工具", fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = colors.primary)
            }
            Spacer(Modifier.width(7.dp))
            Text(
                message.toolName.ifBlank { "tool" },
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurface,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(statusText, fontSize = 11.sp, color = statusColor)
        }
        if (message.toolArgs.isNotBlank() && message.toolArgs != "{}") {
            Spacer(Modifier.height(4.dp))
            Text(
                "参数 ${message.toolArgs}",
                fontFamily = FontFamily.Monospace,
                fontSize = 10.5.sp,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            message.content.ifBlank { "(无输出)" },
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            lineHeight = 15.sp,
            color = colors.onSurface,
            maxLines = if (expanded) Int.MAX_VALUE else 6,
            overflow = TextOverflow.Ellipsis,
        )
        if (message.content.length > 260 || message.content.lines().size > 6) {
            Spacer(Modifier.height(4.dp))
            Text(if (expanded) "点击收起" else "点击展开全部", fontSize = 10.5.sp, color = colors.primary)
        }
    }
}

@Composable
private fun UserBubble(text: String, maxWidth: androidx.compose.ui.unit.Dp = 300.dp) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        Box(
            Modifier
                .widthIn(max = maxWidth)
                .clip(shape)
                .background(colors.primaryContainer)
                .padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            Text(
                text,
                fontSize = 15.sp,
                lineHeight = 22.sp,
                color = colors.onSurface,
            )
        }
    }
}

@Composable
private fun AssistantMessage(
    message: ChatMessage,
    isGenerating: Boolean,
    isLast: Boolean,
    onRetry: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth()) {
        // 头部标识：软件 Logo + 名称 + 模型名
        Row(verticalAlignment = Alignment.CenterVertically) {
            BrandLogo(Modifier, 24.dp)
            Spacer(Modifier.width(8.dp))
            Text(
                "Abzmdbzb AI",
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurface,
            )
            if (message.model.isNotBlank()) {
                Spacer(Modifier.width(8.dp))
                Box(
                    Modifier.clip(RoundedCornerShape(6.dp))
                        .background(colors.surfaceContainerHigh)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text(
                        message.model,
                        fontSize = 10.sp,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 150.dp),
                    )
                }
            }
        }
        Spacer(Modifier.height(10.dp))

        // 思考过程折叠面板
        if (message.reasoning.isNotBlank()) {
            ReasoningPanel(message.reasoning, isGenerating && message.content.isBlank())
            Spacer(Modifier.height(8.dp))
        }

        // 本轮发起的工具调用
        if (message.toolCalls.isNotEmpty()) {
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                message.toolCalls.forEach { call ->
                    Box(
                        Modifier.clip(RoundedCornerShape(50)).background(colors.primary.copy(alpha = 0.10f))
                            .padding(horizontal = 9.dp, vertical = 4.dp),
                    ) {
                        Text(
                            "调用 ${call.name}",
                            fontSize = 11.sp,
                            color = colors.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 180.dp),
                        )
                    }
                }
            }
            if (message.content.isNotBlank()) Spacer(Modifier.height(8.dp))
        }

        // 正文
        if (message.content.isNotBlank()) {
            MarkdownContent(message.content)
            if (isGenerating) {
                Spacer(Modifier.height(8.dp))
                TypingDots(alpha = 0.9f)
            }
        } else if (isGenerating) {
            TypingDots(alpha = 1f)
        }

        // 错误提示
        if (!message.error.isNullOrBlank()) {
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.errorContainer)
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    message.error,
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp,
                    color = colors.onErrorContainer,
                    modifier = Modifier.weight(1f),
                )
                if (isLast && !isGenerating) {
                    TextButton(onClick = onRetry) { Text("重试", fontSize = 12.sp) }
                }
            }
        }

        // 底部信息与操作
        if (!isGenerating && (message.content.isNotBlank() || message.reasoning.isNotBlank())) {
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                val usage = message.usage
                if (usage != null && usage.totalTokens > 0) {
                    Text(
                        "tokens ${usage.totalTokens}（输入 ${usage.promptTokens} / 输出 ${usage.completionTokens}）",
                        fontSize = 10.5.sp,
                        color = colors.onSurfaceVariant.copy(alpha = 0.8f),
                    )
                    Spacer(Modifier.width(8.dp))
                }
                CopyChip(text = message.content.ifBlank { message.reasoning })
            }
        }
    }
}

@Composable
private fun ReasoningPanel(reasoning: String, thinking: Boolean) {
    val colors = MaterialTheme.colorScheme
    var expanded by remember { mutableStateOf(false) }
    val arrow by animateFloatAsState(if (expanded) 180f else 0f, spring(dampingRatio = 0.75f, stiffness = 400f), label = "arrow")
    val shape = RoundedCornerShape(12.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape)
            .background(colors.surfaceContainerHigh)
            .border(1.dp, colors.outline, shape),
    ) {
        Row(
            Modifier.fillMaxWidth().clickable { expanded = !expanded }
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(AppIcons.Bolt, null, Modifier.size(14.dp), tint = colors.primary)
            Spacer(Modifier.width(6.dp))
            Text(
                if (thinking) "正在思考… ${reasoning.length} 字" else "思考过程 · ${reasoning.length} 字",
                fontSize = 12.sp,
                color = colors.onSurfaceVariant,
            )
            Spacer(Modifier.weight(1f))
            Icon(
                AppIcons.Expand,
                null,
                Modifier.size(17.dp).rotate(arrow),
                tint = colors.onSurfaceVariant,
            )
        }
        AnimatedVisibility(visible = expanded) {
            Text(
                reasoning,
                fontSize = 12.5.sp,
                lineHeight = 19.sp,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 11.dp),
            )
        }
    }
}

@Composable
private fun TypingDots(alpha: Float = 1f) {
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
                Modifier.padding(horizontal = 2.5.dp)
                    .size(6.dp)
                    .graphicsLayer {
                        translationY = -3.5f * v * density
                        this.alpha = (0.35f + 0.65f * v) * alpha
                    }
                    .clip(CircleShape)
                    .background(colors.primary),
            )
        }
        Spacer(Modifier.width(5.dp))
        Text(
            "生成中",
            fontSize = 11.5.sp,
            color = colors.onSurfaceVariant.copy(alpha = 0.85f * alpha),
        )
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
                    lineHeight = 23.sp,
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
                    Text(
                        block.marker,
                        fontSize = 14.sp,
                        lineHeight = 22.sp,
                        color = colors.primary,
                        modifier = Modifier.padding(end = 6.dp),
                    )
                    Text(
                        buildInlineMarkdown(block.text, codeBg, link, link),
                        fontSize = 14.5.sp,
                        lineHeight = 22.sp,
                        color = colors.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                }
                is MdBlock.Quote -> Row(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.surfaceContainerHigh)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                ) {
                    Box(
                        Modifier.width(3.dp).height(18.dp).clip(RoundedCornerShape(2.dp))
                            .background(colors.primary),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        buildInlineMarkdown(block.text, codeBg, link, link),
                        fontSize = 13.5.sp,
                        lineHeight = 20.sp,
                        color = colors.onSurfaceVariant,
                    )
                }
                is MdBlock.Divider -> Box(
                    Modifier.fillMaxWidth().padding(vertical = 4.dp).height(1.dp)
                        .background(colors.outline),
                )
            }
        }
    }
}

@Composable
private fun CodeBlockView(lang: String, code: String) {
    val dark = LocalDarkTheme.current
    val bg = if (dark) Color(0xFF17181B) else Color(0xFFF7F8FA)
    val fg = if (dark) Color(0xFFE8E8EA) else Color(0xFF24262B)
    val header = if (dark) Color(0xFF212226) else Color(0xFFEFF1F4)
    val dim = if (dark) Color(0xFF9A9CA3) else Color(0xFF8A8F99)
    val shape = RoundedCornerShape(12.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(bg).border(1.dp, MaterialTheme.colorScheme.outline, shape),
    ) {
        Row(
            Modifier.fillMaxWidth().background(header).padding(start = 12.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                lang.ifBlank { "code" },
                fontSize = 11.sp,
                color = dim,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.weight(1f),
            )
            CopyChip(text = code, compact = true)
        }
        Box(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
            Text(
                code,
                fontSize = 12.5.sp,
                lineHeight = 18.5.sp,
                fontFamily = FontFamily.Monospace,
                color = fg,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            )
        }
    }
}

@Composable
private fun CopyChip(text: String, compact: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1500)
            copied = false
        }
    }
    Row(
        Modifier.clip(RoundedCornerShape(50))
            .clickable(enabled = text.isNotBlank()) {
                copyText(text)
                copied = true
            }
            .padding(horizontal = if (compact) 6.dp else 4.dp, vertical = if (compact) 3.dp else 2.dp),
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
            Text(
                if (copied) "已复制" else "复制",
                fontSize = 11.sp,
                color = if (copied) AppColors.Emerald else colors.onSurfaceVariant,
            )
        }
    }
}

/**
 * 底部输入区：对齐 DeepSeek 安卓版 ——
 * 浅灰圆角输入胶囊「给 Abzmdbzb 发送消息」，下一行左侧模型选择胶囊，右侧蓝色圆形发送/停止按钮。
 */
@Composable
private fun ChatBottomBar(controller: AppController, generating: Boolean) {
    val colors = MaterialTheme.colorScheme
    var text by remember { mutableStateOf("") }
    var showPicker by remember { mutableStateOf(false) }
    val btnInteraction = remember { MutableInteractionSource() }
    val textInteraction = remember { MutableInteractionSource() }
    val pressed by btnInteraction.collectIsPressedAsState()
    val focused by textInteraction.collectIsFocusedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.90f else 1f,
        animationSpec = spring(dampingRatio = 0.55f, stiffness = 600f),
        label = "btnScale",
    )
    val borderColor by animateColorAsState(
        targetValue = if (focused) colors.primary.copy(alpha = 0.45f) else Color.Transparent,
        animationSpec = tween(180),
        label = "inputBorder",
    )
    val generatingPulse by rememberInfiniteTransition(label = "pulse").animateFloat(
        initialValue = 0.86f,
        targetValue = 1.16f,
        animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Reverse),
        label = "pulseScale",
    )

    Column(
        Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        // 输入胶囊
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(24.dp),
            color = colors.surfaceContainerHigh,
            border = BorderStroke(1.dp, borderColor),
        ) {
            BasicTextField(
                value = text,
                onValueChange = { if (it.length <= 12000) text = it },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 13.dp),
                textStyle = TextStyle(color = colors.onSurface, fontSize = 15.sp, lineHeight = 22.sp),
                cursorBrush = SolidColor(colors.primary),
                maxLines = 6,
                interactionSource = textInteraction,
                decorationBox = { inner ->
                    Box {
                        if (text.isEmpty()) {
                            Text(
                                "给 Abzmdbzb 发送消息",
                                color = colors.onSurfaceVariant,
                                fontSize = 15.sp,
                            )
                        }
                        inner()
                    }
                },
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            // 模型选择胶囊（对应 DeepSeek 的「深度思考 / 联网搜索」胶囊位置）
            Surface(
                shape = RoundedCornerShape(50),
                color = colors.surfaceContainerHigh,
                onClick = { showPicker = true },
                modifier = Modifier.widthIn(max = 230.dp),
            ) {
                Row(
                    Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(6.dp).clip(CircleShape).background(colors.primary))
                    Spacer(Modifier.width(6.dp))
                    val label = controller.selectedModel.ifBlank { "选择模型" }
                    Text(
                        if (label.length > 20) label.take(19) + "…" else label,
                        fontSize = 12.5.sp,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Icon(AppIcons.Expand, null, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
                }
            }
            Spacer(Modifier.weight(1f))
            // 发送 / 停止按钮
            val canAct = generating || text.isNotBlank()
            Box(Modifier.size(42.dp), contentAlignment = Alignment.Center) {
                if (generating) {
                    Box(
                        Modifier.size(40.dp).graphicsLayer {
                            scaleX = generatingPulse
                            scaleY = generatingPulse
                        }.clip(CircleShape).border(1.5.dp, colors.primary.copy(alpha = 0.35f), CircleShape),
                    )
                }
                Box(
                    Modifier.size(38.dp)
                        .graphicsLayer { scaleX = scale; scaleY = scale }
                        .clip(CircleShape)
                        .background(if (canAct) colors.primary else colors.surfaceContainerHigh)
                        .clickable(
                            enabled = canAct,
                            interactionSource = btnInteraction,
                            indication = null,
                        ) {
                            if (generating) {
                                controller.stopGeneration()
                            } else {
                                val t = text.trim()
                                text = ""
                                controller.sendMessage(t)
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    val tint = if (canAct) colors.onPrimary else colors.onSurfaceVariant
                    if (generating) {
                        Icon(AppIcons.Stop, "停止生成", Modifier.size(14.dp), tint = tint)
                    } else {
                        Icon(AppIcons.ArrowUp, "发送", Modifier.size(20.dp), tint = tint)
                    }
                }
            }
        }
    }
    if (showPicker) {
        ModelPickerDialog(controller) { showPicker = false }
    }
}

@Composable
private fun ConversationDrawer(controller: AppController, close: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    var themeMenu by remember { mutableStateOf(false) }
    val themeMode = controller.config.settings.themeMode
    val themeIcon = when (themeMode) {
        "dark" -> AppIcons.Moon
        "light" -> AppIcons.Sun
        else -> AppIcons.Auto
    }
    ModalDrawerSheet(
        drawerContainerColor = colors.surface,
        drawerContentColor = colors.onSurface,
        modifier = Modifier.width(304.dp),
    ) {
        Column(Modifier.fillMaxSize().statusBarsPadding().padding(horizontal = 12.dp)) {
            Row(
                Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 8.dp, start = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("对话", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = colors.onSurface)
                    Text(
                        "${controller.store.conversations.size} 个会话",
                        fontSize = 11.5.sp,
                        color = colors.onSurfaceVariant,
                    )
                }
                // 外观切换：深色 / 浅色 / 跟随系统
                Box {
                    IconButton(onClick = { themeMenu = true }) {
                        Icon(themeIcon, contentDescription = "外观", tint = colors.onSurface)
                    }
                    DropdownMenu(
                        expanded = themeMenu,
                        onDismissRequest = { themeMenu = false },
                        containerColor = colors.surfaceContainerHigh,
                    ) {
                        listOf(
                            Triple("system", "跟随系统", AppIcons.Auto),
                            Triple("light", "浅色", AppIcons.Sun),
                            Triple("dark", "深色", AppIcons.Moon),
                        ).forEach { (value, label, icon) ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        label,
                                        fontSize = 13.5.sp,
                                        fontWeight = if (themeMode == value) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (themeMode == value) colors.primary else colors.onSurface,
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        icon,
                                        null,
                                        Modifier.size(18.dp),
                                        tint = if (themeMode == value) colors.primary else colors.onSurfaceVariant,
                                    )
                                },
                                trailingIcon = if (themeMode == value) {
                                    { Icon(AppIcons.Check, null, Modifier.size(16.dp), tint = colors.primary) }
                                } else {
                                    null
                                },
                                onClick = {
                                    controller.updateSettings(
                                        controller.config.settings.copy(themeMode = value)
                                    )
                                    themeMenu = false
                                },
                            )
                        }
                    }
                }
            }
            // 新对话入口
            Row(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable {
                        controller.newConversation()
                        close()
                    }
                    .padding(horizontal = 10.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(AppIcons.NewChat, null, Modifier.size(19.dp), tint = colors.onSurface)
                Spacer(Modifier.width(10.dp))
                Text("新对话", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
            }
            Spacer(Modifier.height(4.dp))
            Box(Modifier.fillMaxWidth().height(1.dp).background(colors.outlineVariant))
            LazyColumn(
                Modifier.weight(1f).padding(top = 6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
                contentPadding = PaddingValues(vertical = 2.dp),
            ) {
                items(controller.store.conversations, key = { it.id }) { c ->
                    val active = c.id == controller.store.activeId
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                            .background(if (active) colors.surfaceContainerHigh else Color.Transparent)
                            .clickable {
                                controller.selectConversation(c.id)
                                close()
                            }
                            .padding(start = 10.dp, end = 2.dp, top = 9.dp, bottom = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                c.title,
                                fontSize = 13.5.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                color = colors.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(1.dp))
                            Text(
                                "${c.messages.size} 条 · ${relativeTime(c.updatedAt)}",
                                fontSize = 10.5.sp,
                                color = colors.onSurfaceVariant,
                            )
                        }
                        IconButton(
                            onClick = { controller.deleteConversation(c.id) },
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(AppIcons.Delete, "删除会话", Modifier.size(15.dp), tint = colors.onSurfaceVariant)
                        }
                    }
                }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(colors.outlineVariant))
            // 设置入口（通用 / MCP / Skill / 插件）
            Row(
                Modifier.fillMaxWidth()
                    .padding(top = 10.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable {
                        controller.adminOpen = false
                        controller.settingsOpen = true
                        close()
                    }
                    .padding(horizontal = 12.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(AppIcons.Settings, null, Modifier.size(19.dp), tint = colors.primary)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("设置", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
                    Text("通用 · MCP · Skill · 插件", fontSize = 11.sp, color = colors.onSurfaceVariant)
                }
                Icon(AppIcons.Expand, null, Modifier.size(18.dp).rotate(-90f), tint = colors.onSurfaceVariant)
            }
            // 网关后台入口
            Row(
                Modifier.fillMaxWidth()
                    .padding(vertical = 8.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.surfaceContainerHigh)
                    .clickable {
                        controller.settingsOpen = false
                        controller.adminOpen = true
                        close()
                    }
                    .padding(horizontal = 12.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(AppIcons.Tune, null, Modifier.size(19.dp), tint = colors.primary)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("网关后台", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
                    Text(
                        "渠道 · 密钥池 · 16 算法调度",
                        fontSize = 11.sp,
                        color = colors.onSurfaceVariant,
                    )
                }
                Icon(AppIcons.Expand, null, Modifier.size(18.dp).rotate(-90f), tint = colors.onSurfaceVariant)
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

/** Windows / Linux / macOS 桌面布局：左侧会话侧栏 + 右侧宽幅对话区，不再复用手机的单栏抽屉布局。 */
@Composable
private fun DesktopChatScreen(controller: AppController) {
    val colors = MaterialTheme.colorScheme
    val conv = controller.activeConversation()
    val generating = controller.generatingMessageId != null
    Row(Modifier.fillMaxSize().background(colors.background)) {
        DesktopSidebar(controller, Modifier.width(272.dp).fillMaxHeight())
        Box(Modifier.weight(1f).fillMaxHeight()) {
            Column(Modifier.fillMaxSize()) {
                DesktopTopBar(controller, conv)
                DesktopMessageList(controller, conv, Modifier.weight(1f))
                DesktopComposer(controller, generating)
            }
            NoticePill(
                notice = controller.notice,
                onDismiss = { controller.notice = null },
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 128.dp),
            )
        }
    }
    val approval = controller.pendingApproval
    if (approval != null) {
        ToolApprovalDialog(approval) { allow -> controller.resolveApproval(allow) }
    }
}

@Composable
private fun DesktopSidebar(controller: AppController, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    var themeMenu by remember { mutableStateOf(false) }
    var renamingWorkspace by remember { mutableStateOf<WorkspaceConfig?>(null) }
    var deletingWorkspace by remember { mutableStateOf<WorkspaceConfig?>(null) }
    var movingConversation by remember { mutableStateOf<Conversation?>(null) }
    val themeMode = controller.config.settings.themeMode
    val themeLabel = when (themeMode) {
        "dark" -> "深色"
        "light" -> "浅色"
        else -> "跟随系统"
    }
    val themeIcon = when (themeMode) {
        "dark" -> AppIcons.Moon
        "light" -> AppIcons.Sun
        else -> AppIcons.Auto
    }
    Column(modifier.background(colors.surfaceContainerLow).padding(horizontal = 12.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(start = 6.dp, top = 18.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BrandLogo(Modifier, 30.dp)
            Spacer(Modifier.width(9.dp))
            Column(Modifier.weight(1f)) {
                Text("Abzmdbzb AI", fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
                Text("桌面端 · 多模型 Agent", fontSize = 10.5.sp, color = colors.onSurfaceVariant)
            }
        }
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                .background(colors.primaryContainer.copy(alpha = 0.7f))
                .clickable { controller.newConversation() }
                .padding(horizontal = 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(AppIcons.NewChat, null, Modifier.size(18.dp), tint = colors.primary)
            Spacer(Modifier.width(8.dp))
            Text("新对话", fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = colors.primary)
        }
        Spacer(Modifier.height(14.dp))
        val workspaceGroups = controller.workspaces().map { it to controller.conversationsInWorkspace(it.id) }
        val activeWorkspaceId = controller.activeWorkspaceId()
        Row(
            Modifier.fillMaxWidth().padding(start = 8.dp, end = 2.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("工作区", fontSize = 11.sp, color = colors.onSurfaceVariant, modifier = Modifier.weight(1f))
            IconButton(
                onClick = { createWorkspaceFromPicker(controller) },
                modifier = Modifier.size(28.dp),
            ) {
                Icon(AppIcons.Add, "新建工作区", Modifier.size(16.dp), tint = colors.onSurfaceVariant)
            }
        }
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            workspaceGroups.forEachIndexed { index, (ws, convs) ->
                val activeWs = ws.id == activeWorkspaceId
                item(key = "workspace-${ws.id}") {
                    Row(
                        Modifier.fillMaxWidth()
                            .padding(top = if (index == 0) 0.dp else 6.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (activeWs) colors.primary.copy(alpha = 0.08f) else Color.Transparent)
                            .clickable { controller.selectWorkspace(ws.id) }
                            .padding(horizontal = 8.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            AppIcons.Folder,
                            null,
                            Modifier.size(16.dp),
                            tint = if (activeWs) colors.primary else colors.onSurfaceVariant,
                        )
                        Spacer(Modifier.width(7.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                ws.name,
                                fontSize = 12.5.sp,
                                fontWeight = if (activeWs) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (activeWs) colors.primary else colors.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                ws.path,
                                fontSize = 10.sp,
                                color = colors.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (activeWs) {
                            Icon(AppIcons.Check, "当前工作区", Modifier.size(14.dp), tint = colors.primary)
                        } else {
                            Text("${convs.size}", fontSize = 10.5.sp, color = colors.onSurfaceVariant)
                        }
                        Spacer(Modifier.width(2.dp))
                        var wsMenu by remember(ws.id) { mutableStateOf(false) }
                        Box {
                            IconButton(
                                onClick = { wsMenu = true },
                                modifier = Modifier.size(26.dp),
                            ) {
                                Icon(AppIcons.More, "工作区操作", Modifier.size(15.dp), tint = colors.onSurfaceVariant)
                            }
                            DropdownMenu(
                                expanded = wsMenu,
                                onDismissRequest = { wsMenu = false },
                                containerColor = colors.surfaceContainerHigh,
                            ) {
                                DropdownMenuItem(
                                    text = { Text("重命名工作区", fontSize = 13.sp, color = colors.onSurface) },
                                    onClick = {
                                        wsMenu = false
                                        renamingWorkspace = ws
                                    },
                                )
                                if (ws.id != DEFAULT_WORKSPACE_ID) {
                                    DropdownMenuItem(
                                        text = { Text("删除工作区", fontSize = 13.sp, color = colors.error) },
                                        onClick = {
                                            wsMenu = false
                                            deletingWorkspace = ws
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
                if (convs.isEmpty()) {
                    item(key = "empty-${ws.id}") {
                        Text(
                            "暂无会话",
                            fontSize = 11.sp,
                            color = colors.onSurfaceVariant.copy(alpha = 0.7f),
                            modifier = Modifier.padding(start = 30.dp, top = 2.dp, bottom = 4.dp),
                        )
                    }
                } else {
                    items(convs, key = { "conv-${it.id}" }) { c ->
                        val active = c.id == controller.store.activeId
                        Row(
                            Modifier.fillMaxWidth().padding(start = 14.dp).clip(RoundedCornerShape(10.dp))
                                .background(if (active) colors.surfaceContainerHigh else Color.Transparent)
                                .clickable { controller.selectConversation(c.id) }
                                .padding(start = 10.dp, end = 2.dp, top = 8.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    c.title,
                                    fontSize = 13.sp,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                    color = colors.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(Modifier.height(1.dp))
                                Text(
                                    "${c.messages.size} 条 · ${relativeTime(c.updatedAt)}",
                                    fontSize = 10.5.sp,
                                    color = colors.onSurfaceVariant,
                                )
                            }
                            var convMenu by remember(c.id) { mutableStateOf(false) }
                            Box {
                                IconButton(
                                    onClick = { convMenu = true },
                                    modifier = Modifier.size(30.dp),
                                ) {
                                    Icon(AppIcons.More, "会话操作", Modifier.size(16.dp), tint = colors.onSurfaceVariant)
                                }
                                DropdownMenu(
                                    expanded = convMenu,
                                    onDismissRequest = { convMenu = false },
                                    containerColor = colors.surfaceContainerHigh,
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("移动到工作区…", fontSize = 13.sp, color = colors.onSurface) },
                                        onClick = {
                                            convMenu = false
                                            movingConversation = c
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("删除会话", fontSize = 13.sp, color = colors.error) },
                                        onClick = {
                                            convMenu = false
                                            controller.deleteConversation(c.id)
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        Box(Modifier.fillMaxWidth().padding(vertical = 8.dp).height(1.dp).background(colors.outlineVariant))
        Row(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .clickable {
                    controller.adminOpen = false
                    controller.settingsOpen = true
                }
                .padding(horizontal = 10.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(AppIcons.Settings, null, Modifier.size(18.dp), tint = colors.primary)
            Spacer(Modifier.width(9.dp))
            Column(Modifier.weight(1f)) {
                Text("设置", fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
                Text("通用 · MCP · Skill · 插件", fontSize = 10.5.sp, color = colors.onSurfaceVariant)
            }
            Icon(
                AppIcons.Expand,
                null,
                Modifier.size(17.dp).rotate(-90f),
                tint = colors.onSurfaceVariant,
            )
        }
        Row(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .clickable {
                    controller.settingsOpen = false
                    controller.adminOpen = true
                }
                .padding(horizontal = 10.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(AppIcons.Tune, null, Modifier.size(18.dp), tint = colors.primary)
            Spacer(Modifier.width(9.dp))
            Column(Modifier.weight(1f)) {
                Text("网关后台", fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
                Text("渠道 · 密钥池 · 16 算法调度", fontSize = 10.5.sp, color = colors.onSurfaceVariant)
            }
            Icon(
                AppIcons.Expand,
                null,
                Modifier.size(17.dp).rotate(-90f),
                tint = colors.onSurfaceVariant,
            )
        }
        Box(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                        .clickable { themeMenu = true }
                        .padding(horizontal = 10.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(themeIcon, null, Modifier.size(17.dp), tint = colors.onSurfaceVariant)
                    Spacer(Modifier.width(9.dp))
                    Text("外观：$themeLabel", fontSize = 12.5.sp, color = colors.onSurfaceVariant)
                }
                DropdownMenu(
                    expanded = themeMenu,
                    onDismissRequest = { themeMenu = false },
                    containerColor = colors.surfaceContainerHigh,
                ) {
                    listOf(
                        Triple("system", "跟随系统", AppIcons.Auto),
                        Triple("light", "浅色", AppIcons.Sun),
                        Triple("dark", "深色", AppIcons.Moon),
                    ).forEach { (value, label, icon) ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    label,
                                    fontSize = 13.5.sp,
                                    fontWeight = if (themeMode == value) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (themeMode == value) colors.primary else colors.onSurface,
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    icon,
                                    null,
                                    Modifier.size(18.dp),
                                    tint = if (themeMode == value) colors.primary else colors.onSurfaceVariant,
                                )
                            },
                            trailingIcon = if (themeMode == value) {
                                { Icon(AppIcons.Check, null, Modifier.size(16.dp), tint = colors.primary) }
                            } else {
                                null
                            },
                            onClick = {
                                controller.updateSettings(controller.config.settings.copy(themeMode = value))
                                themeMenu = false
                            },
                        )
                    }
                }
            }
        }
    renamingWorkspace?.let { WorkspaceRenameDialog(controller, it) { renamingWorkspace = null } }
    deletingWorkspace?.let { WorkspaceDeleteDialog(controller, it) { deletingWorkspace = null } }
    movingConversation?.let { MoveConversationDialog(controller, it) { movingConversation = null } }
}

private fun createWorkspaceFromPicker(controller: AppController) {
    when (val res = pickDirectoryDialog("选择工作区文件夹")) {
        is PickDirectoryResult.Picked -> {
            val ws = controller.createWorkspace(res.path)
            if (ws != null) controller.notice = "已切换到工作区：${ws.name}"
        }
        is PickDirectoryResult.Failed -> controller.notice = "创建工作区失败：${res.message}"
        else -> Unit
    }
}

@Composable
private fun WorkspaceRenameDialog(controller: AppController, workspace: WorkspaceConfig, onDismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    var name by remember(workspace.id) { mutableStateOf(workspace.name) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surfaceContainerHigh,
        title = {
            Text(
                "重命名工作区",
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurface,
            )
        },
        text = {
            Column {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text("工作区名称", fontSize = 12.sp) },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    workspace.path,
                    fontSize = 11.sp,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { if (controller.renameWorkspace(workspace.id, name)) onDismiss() },
                enabled = name.isNotBlank(),
            ) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun WorkspaceDeleteDialog(controller: AppController, workspace: WorkspaceConfig, onDismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surfaceContainerHigh,
        title = {
            Text(
                "删除工作区",
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurface,
            )
        },
        text = {
            Text(
                "删除工作区「${workspace.name}」？其中的会话会移到默认工作区，不会删除本地文件夹和会话记录。",
                fontSize = 13.sp,
                lineHeight = 19.sp,
                color = colors.onSurfaceVariant,
            )
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val id = workspace.id
                    val movedCount = controller.conversationsInWorkspace(id).size
                    if (controller.deleteWorkspace(id)) {
                        controller.notice = if (movedCount > 0) {
                            "已删除工作区：${workspace.name}（$movedCount 个会话已移到默认工作区）"
                        } else {
                            "已删除工作区：${workspace.name}"
                        }
                        onDismiss()
                    }
                },
            ) { Text("删除", color = colors.error) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun MoveConversationDialog(controller: AppController, conversation: Conversation, onDismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val workspaces = controller.workspaces()
    val currentId = controller.workspaceFor(conversation).id
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surfaceContainerHigh,
        title = {
            Text(
                "移动到工作区",
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurface,
            )
        },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                workspaces.forEach { ws ->
                    val current = ws.id == currentId
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                            .background(if (current) colors.primary.copy(alpha = 0.08f) else Color.Transparent)
                            .clickable(enabled = !current) {
                                if (controller.moveConversationToWorkspace(conversation.id, ws.id)) {
                                    controller.notice = "已移动到工作区：${ws.name}"
                                }
                                onDismiss()
                            }
                            .padding(horizontal = 10.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            AppIcons.Folder,
                            null,
                            Modifier.size(16.dp),
                            tint = if (current) colors.primary else colors.onSurfaceVariant,
                        )
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                ws.name,
                                fontSize = 13.sp,
                                fontWeight = if (current) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (current) colors.primary else colors.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                ws.path,
                                fontSize = 10.sp,
                                color = colors.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (current) {
                            Icon(AppIcons.Check, "当前工作区", Modifier.size(15.dp), tint = colors.primary)
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun DesktopTopBar(controller: AppController, conv: Conversation) {
    val colors = MaterialTheme.colorScheme
    var showPicker by remember { mutableStateOf(false) }
    var workspaceMenu by remember { mutableStateOf(false) }
    Column {
        Row(
            Modifier.fillMaxWidth().height(58.dp).padding(horizontal = 24.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                conv.title.ifBlank { "新对话" },
                modifier = Modifier.weight(1f),
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val workspace = controller.workspaceFor(conv)
            Box {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = colors.surfaceContainerHigh,
                    onClick = { workspaceMenu = true },
                ) {
                    Row(
                        Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(AppIcons.Folder, null, Modifier.size(13.dp), tint = colors.onSurfaceVariant)
                        Spacer(Modifier.width(5.dp))
                        Text(
                            workspace.name,
                            fontSize = 11.sp,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 140.dp),
                        )
                        Spacer(Modifier.width(3.dp))
                        Icon(AppIcons.Expand, null, Modifier.size(13.dp), tint = colors.onSurfaceVariant)
                    }
                }
                DropdownMenu(
                    expanded = workspaceMenu,
                    onDismissRequest = { workspaceMenu = false },
                    containerColor = colors.surfaceContainerHigh,
                ) {
                    controller.workspaces().forEach { ws ->
                        val selected = ws.id == workspace.id
                        DropdownMenuItem(
                            text = {
                                Column(Modifier.widthIn(max = 210.dp)) {
                                    Text(
                                        ws.name,
                                        fontSize = 13.sp,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (selected) colors.primary else colors.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        ws.path,
                                        fontSize = 10.sp,
                                        color = colors.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            },
                            leadingIcon = {
                                Icon(
                                    AppIcons.Folder,
                                    null,
                                    Modifier.size(16.dp),
                                    tint = if (selected) colors.primary else colors.onSurfaceVariant,
                                )
                            },
                            trailingIcon = if (selected) {
                                { Icon(AppIcons.Check, null, Modifier.size(15.dp), tint = colors.primary) }
                            } else {
                                null
                            },
                            onClick = {
                                workspaceMenu = false
                                controller.selectWorkspace(ws.id)
                            },
                        )
                    }
                    Box(
                        Modifier.padding(horizontal = 12.dp, vertical = 4.dp).fillMaxWidth()
                            .height(1.dp).background(colors.outlineVariant),
                    )
                    DropdownMenuItem(
                        text = { Text("新建工作区…", fontSize = 13.sp, color = colors.onSurface) },
                        leadingIcon = {
                            Icon(AppIcons.Add, null, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
                        },
                        onClick = {
                            workspaceMenu = false
                            createWorkspaceFromPicker(controller)
                        },
                    )
                }
            }
            Spacer(Modifier.width(10.dp))
            if (controller.config.settings.agentEnabled) {
                Row(
                    Modifier.clip(RoundedCornerShape(50)).background(colors.primary.copy(alpha = 0.10f))
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(6.dp).clip(CircleShape).background(colors.primary))
                    Spacer(Modifier.width(5.dp))
                    Text("Agent 已开启", fontSize = 11.sp, color = colors.primary)
                }
                Spacer(Modifier.width(12.dp))
            }
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = colors.surfaceContainerHigh,
                onClick = { showPicker = true },
                modifier = Modifier.widthIn(max = 260.dp),
            ) {
                Row(
                    Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(6.dp).clip(CircleShape).background(colors.primary))
                    Spacer(Modifier.width(7.dp))
                    val label = controller.selectedModel.ifBlank { "选择模型" }
                    Text(
                        if (label.length > 26) label.take(25) + "…" else label,
                        fontSize = 12.5.sp,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Icon(AppIcons.Expand, null, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(colors.outlineVariant))
    }
    if (showPicker) {
        ModelPickerDialog(controller) { showPicker = false }
    }
}

@Composable
private fun DesktopMessageList(controller: AppController, conv: Conversation, modifier: Modifier = Modifier) {
    val listState = rememberLazyListState()
    val last = conv.messages.lastOrNull()
    LaunchedEffect(conv.id, conv.messages.size, last?.content?.length, last?.reasoning?.length) {
        if (conv.messages.isNotEmpty()) {
            listState.scrollToItem(conv.messages.lastIndex)
        }
    }
    if (conv.messages.isEmpty()) {
        EmptyState(modifier)
    } else {
        LazyColumn(
            state = listState,
            modifier = modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 32.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(22.dp),
        ) {
            itemsIndexed(conv.messages, key = { _, m -> m.id }) { index, msg ->
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                    Box(Modifier.widthIn(max = 840.dp).fillMaxWidth()) {
                        MessageItem(
                            message = msg,
                            isGenerating = controller.generatingMessageId == msg.id,
                            isLast = index == conv.messages.lastIndex,
                            onRetry = { controller.retryLast() },
                            wide = true,
                        )
                    }
                }
            }
            item { Spacer(Modifier.height(4.dp)) }
        }
    }
}

@Composable
private fun DesktopComposer(controller: AppController, generating: Boolean) {
    val colors = MaterialTheme.colorScheme
    var text by remember { mutableStateOf("") }
    var showPicker by remember { mutableStateOf(false) }
    val btnInteraction = remember { MutableInteractionSource() }
    val textInteraction = remember { MutableInteractionSource() }
    val pressed by btnInteraction.collectIsPressedAsState()
    val focused by textInteraction.collectIsFocusedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.90f else 1f,
        animationSpec = spring(dampingRatio = 0.55f, stiffness = 600f),
        label = "desktopBtnScale",
    )
    val borderColor by animateColorAsState(
        targetValue = if (focused) colors.primary.copy(alpha = 0.45f) else Color.Transparent,
        animationSpec = tween(180),
        label = "desktopInputBorder",
    )
    val generatingPulse by rememberInfiniteTransition(label = "desktopPulse").animateFloat(
        initialValue = 0.86f,
        targetValue = 1.16f,
        animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Reverse),
        label = "desktopPulseScale",
    )

    fun submit() {
        if (generating) return
        val t = text.trim()
        if (t.isEmpty()) return
        text = ""
        controller.sendMessage(t)
    }

    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Column(
            Modifier.widthIn(max = 840.dp).fillMaxWidth().padding(horizontal = 32.dp, vertical = 14.dp),
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                color = colors.surfaceContainerHigh,
                border = BorderStroke(1.dp, borderColor),
            ) {
                BasicTextField(
                    value = text,
                    onValueChange = { if (it.length <= 12000) text = it },
                    modifier = Modifier.fillMaxWidth()
                        .onPreviewKeyEvent { event ->
                            if (event.key == Key.Enter && event.type == KeyEventType.KeyDown && !event.isShiftPressed) {
                                submit()
                                true
                            } else {
                                false
                            }
                        }
                        .padding(horizontal = 16.dp, vertical = 13.dp),
                    textStyle = TextStyle(color = colors.onSurface, fontSize = 15.sp, lineHeight = 22.sp),
                    cursorBrush = SolidColor(colors.primary),
                    maxLines = 8,
                    interactionSource = textInteraction,
                    decorationBox = { inner ->
                        Box {
                            if (text.isEmpty()) {
                                Text("给 Abzmdbzb 发送消息", color = colors.onSurfaceVariant, fontSize = 15.sp)
                            }
                            inner()
                        }
                    },
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = colors.surfaceContainerHigh,
                    onClick = { showPicker = true },
                    modifier = Modifier.widthIn(max = 260.dp),
                ) {
                    Row(
                        Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(6.dp).clip(CircleShape).background(colors.primary))
                        Spacer(Modifier.width(6.dp))
                        val label = controller.selectedModel.ifBlank { "选择模型" }
                        Text(
                            if (label.length > 22) label.take(21) + "…" else label,
                            fontSize = 12.5.sp,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Icon(AppIcons.Expand, null, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
                    }
                }
                Spacer(Modifier.weight(1f))
                Text(
                    "Enter 发送 · Shift+Enter 换行",
                    fontSize = 11.sp,
                    color = colors.onSurfaceVariant.copy(alpha = 0.75f),
                )
                Spacer(Modifier.width(12.dp))
                Box(Modifier.size(42.dp), contentAlignment = Alignment.Center) {
                    if (generating) {
                        Box(
                            Modifier.size(40.dp).graphicsLayer {
                                scaleX = generatingPulse
                                scaleY = generatingPulse
                            }.clip(CircleShape).border(1.5.dp, colors.primary.copy(alpha = 0.35f), CircleShape),
                        )
                    }
                    val canAct = generating || text.isNotBlank()
                    Box(
                        Modifier.size(38.dp)
                            .graphicsLayer { scaleX = scale; scaleY = scale }
                            .clip(CircleShape)
                            .background(if (canAct) colors.primary else colors.surfaceContainerHigh)
                            .clickable(
                                enabled = canAct,
                                interactionSource = btnInteraction,
                                indication = null,
                            ) {
                                if (generating) controller.stopGeneration() else submit()
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        val tint = if (canAct) colors.onPrimary else colors.onSurfaceVariant
                        if (generating) {
                            Icon(AppIcons.Stop, "停止生成", Modifier.size(14.dp), tint = tint)
                        } else {
                            Icon(AppIcons.ArrowUp, "发送", Modifier.size(20.dp), tint = tint)
                        }
                    }
                }
            }
        }
    }
    if (showPicker) {
        ModelPickerDialog(controller) { showPicker = false }
    }
}

@Composable
private fun ModelPickerDialog(controller: AppController, onDismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val models = controller.availableModels()
    val allIds = models.map { it.first }
    var query by remember { mutableStateOf("") }
    var manual by remember { mutableStateOf(controller.selectedModel) }
    val filtered = models.filter {
        query.isBlank() || it.first.contains(query, true) || it.second.contains(query, true)
    }
    val validation = remember(manual, models) { ModelValidator.validate(manual, allIds) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = colors.surface,
            border = BorderStroke(1.dp, colors.outline),
            shadowElevation = 10.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(18.dp)) {
                Text("选择模型", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = colors.onSurface)
                Spacer(Modifier.height(4.dp))
                Text(
                    "列表来自渠道配置与「拉取模型」缓存，均为精确标准 ID",
                    fontSize = 11.5.sp,
                    color = colors.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("搜索模型 / 渠道", fontSize = 13.sp) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                )
                Spacer(Modifier.height(8.dp))
                if (models.isEmpty()) {
                    Text(
                        "暂无模型列表：请先到「网关后台 → 渠道」添加渠道并点「拉取模型」，或在下方手动填写模型 ID。",
                        fontSize = 12.5.sp,
                        lineHeight = 18.sp,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 6.dp),
                    )
                } else {
                    LazyColumn(
                        Modifier.fillMaxWidth().heightIn(max = 220.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        items(filtered, key = { it.first + "|" + it.second }) { (id, prov) ->
                            val selected = id == controller.selectedModel
                            Row(
                                Modifier.fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (selected) colors.primaryContainer else Color.Transparent)
                                    .clickable {
                                        controller.chooseModel(id)
                                        onDismiss()
                                    }
                                    .padding(horizontal = 10.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        id,
                                        fontSize = 13.5.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = colors.onSurface,
                                    )
                                    Text(prov, fontSize = 10.5.sp, color = colors.onSurfaceVariant)
                                }
                                if (selected) {
                                    Icon(AppIcons.Check, null, Modifier.size(16.dp), tint = colors.primary)
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = manual,
                    onValueChange = { manual = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("手动输入精确模型 ID", fontSize = 12.sp) },
                    singleLine = true,
                    isError = manual.isNotBlank() && allIds.isNotEmpty() && !validation.valid,
                    shape = RoundedCornerShape(12.dp),
                )
                if (manual.isNotBlank() && allIds.isNotEmpty() && !validation.valid) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        validation.message,
                        fontSize = 11.5.sp,
                        lineHeight = 16.sp,
                        color = colors.error,
                    )
                    if (validation.suggestions.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        Row(
                            Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            validation.suggestions.forEach { s ->
                                Box(
                                    Modifier.clip(RoundedCornerShape(50))
                                        .background(colors.primaryContainer)
                                        .clickable { manual = s }
                                        .padding(horizontal = 10.dp, vertical = 5.dp),
                                ) {
                                    Text(s, fontSize = 11.5.sp, color = colors.primary, fontFamily = FontFamily.Monospace)
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) { Text("取消") }
                    Spacer(Modifier.width(6.dp))
                    Button(
                        onClick = {
                            controller.chooseModel(manual.trim())
                            onDismiss()
                        },
                        enabled = manual.isNotBlank() && (allIds.isEmpty() || validation.valid),
                        shape = RoundedCornerShape(12.dp),
                    ) { Text("使用此模型") }
                }
            }
        }
    }
}

@Composable
private fun NoticePill(notice: String?, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    if (notice == null) return
    LaunchedEffect(notice) {
        delay(3600)
        if (notice.isNotEmpty()) onDismiss()
    }
    val colors = MaterialTheme.colorScheme
    Box(modifier) {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = colors.surfaceContainerHighest,
            border = BorderStroke(1.dp, colors.outline),
            shadowElevation = 6.dp,
        ) {
            Row(
                Modifier.clickable { onDismiss() }.padding(horizontal = 15.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(6.dp).clip(CircleShape).background(colors.primary))
                Spacer(Modifier.width(8.dp))
                Text(
                    notice,
                    fontSize = 12.5.sp,
                    lineHeight = 17.sp,
                    color = colors.onSurface,
                )
            }
        }
    }
}

fun relativeTime(ms: Long): String {
    val diff = nowMillis() - ms
    return when {
        diff < 60_000 -> "刚刚"
        diff < 3_600_000 -> "${diff / 60_000} 分钟前"
        diff < 86_400_000 -> "${diff / 3_600_000} 小时前"
        else -> "${diff / 86_400_000} 天前"
    }
}