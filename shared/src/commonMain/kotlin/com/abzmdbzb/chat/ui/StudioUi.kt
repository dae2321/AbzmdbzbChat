package com.abzmdbzb.chat.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.layout.fillMaxSize
import com.abzmdbzb.chat.ui.theme.LocalDesktopClient
import com.abzmdbzb.chat.ui.theme.AppColors
import com.abzmdbzb.chat.ui.theme.appMonoFont

/** 统一视觉层级：背景 < 面板/弹窗表面 < 控件悬停/激活表面。 */
object StudioTokens {
    val RadiusPanel = 14.dp
    val RadiusControl = 9.dp
    val RadiusDialog = 16.dp
}

@Composable
fun studioIsDark(): Boolean = MaterialTheme.colorScheme.background.luminance() < 0.5f

@Composable
fun studioCardSurface(): Color = MaterialTheme.colorScheme.surfaceContainer

@Composable
fun studioDialogSurface(): Color = MaterialTheme.colorScheme.surfaceContainer

@Composable
fun studioElevatedHover(): Color = MaterialTheme.colorScheme.surfaceContainerHigh

/** OpenChamber 官方主题用户气泡色（openchamber-dark #2d1c12 / openchamber-light #f3e9e3）。 */
@Composable
fun studioUserBubbleColor(): Color =
    if (MaterialTheme.colorScheme.background.luminance() < 0.5f) Color(0xFF2D1C12) else Color(0xFFF3E9E3)

@Composable
fun studioFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedContainerColor = studioCardSurface(),
    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    focusedBorderColor = MaterialTheme.colorScheme.primary,
    unfocusedBorderColor = MaterialTheme.colorScheme.outline,
    focusedLabelColor = MaterialTheme.colorScheme.primary,
    unfocusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
    cursorColor = MaterialTheme.colorScheme.primary,
    focusedPlaceholderColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
    unfocusedPlaceholderColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.62f),
)

@Composable
fun StudioSwitch(checked: Boolean, onCheckedChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier.scale(0.86f),
        colors = SwitchDefaults.colors(
            checkedThumbColor = Color(0xFFFDFCFA),
            checkedTrackColor = colors.primary,
            checkedBorderColor = Color.Transparent,
            uncheckedThumbColor = colors.onSurfaceVariant,
            uncheckedTrackColor = colors.surfaceContainerHighest,
            uncheckedBorderColor = Color.Transparent,
        ),
    )
}

@Composable
fun StudioButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    danger: Boolean = false,
    enabled: Boolean = true,
    compact: Boolean = false,
    leadingIcon: ImageVector? = null,
) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val hovered by interaction.collectIsHoveredAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.965f else 1f,
        animationSpec = spring(stiffness = 700f, dampingRatio = Spring.DampingRatioMediumBouncy),
        label = "studioBtnScale",
    )
    val desktopNeutral = com.abzmdbzb.chat.core.store.isDesktopPlatform
    val primaryBg = if (LocalDesktopClient.current) colors.primary else if (desktopNeutral) colors.onSurface else AppColors.Accent
    val bgTarget = when {
        !enabled -> if (primary || danger) colors.onSurface.copy(alpha = 0.08f) else Color.Transparent
        primary -> when {
            pressed -> primaryBg.copy(alpha = 0.78f)
            hovered -> primaryBg.copy(alpha = 0.86f)
            else -> primaryBg
        }
        // 危险操作在暗色主题下用实心红底：浅底红字对比度不足，容易被忽略
        danger && studioIsDark() -> when {
            pressed -> colors.error.copy(alpha = 0.82f)
            hovered -> colors.error.copy(alpha = 0.92f)
            else -> colors.error
        }
        danger && hovered -> colors.error.copy(alpha = 0.14f)
        danger -> colors.error.copy(alpha = 0.08f)
        hovered -> studioElevatedHover()
        else -> Color.Transparent
    }
    val bg by animateColorAsState(bgTarget, tween(140), label = "studioBtnBg")
    val contentColor = when {
        primary -> when {
            !enabled -> colors.onSurfaceVariant.copy(alpha = 0.6f)
            LocalDesktopClient.current -> colors.onPrimary
            desktopNeutral -> colors.surface
            else -> Color.White
        }
        danger && studioIsDark() && enabled -> Color.White
        danger -> colors.error
        else -> if (enabled) colors.onSurface else colors.onSurfaceVariant.copy(alpha = 0.6f)
    }
    val shape = RoundedCornerShape(if (LocalDesktopClient.current) 8.dp else StudioTokens.RadiusControl)
    Row(
        modifier = modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(shape)
            .background(bg)
            .border(1.dp, if (primary || !enabled) Color.Transparent else colors.outlineVariant.copy(alpha = if (hovered) 1f else 0.85f), shape)
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, onClick = onClick)
            .height(if (compact) 32.dp else 36.dp)
            .padding(horizontal = if (compact) 11.dp else 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (leadingIcon != null) {
            Icon(leadingIcon, null, Modifier.size(if (compact) 14.dp else 15.dp), tint = contentColor)
            Spacer(Modifier.width(6.dp))
        }
        Text(
            text,
            fontSize = if (compact) 12.sp else 12.5.sp,
            fontWeight = FontWeight.Medium,
            color = contentColor,
            maxLines = 1,
            letterSpacing = (-0.1).sp,
        )
    }
}

@Composable
fun StudioIconButton(
    icon: ImageVector,
    contentDescription: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    tint: Color? = null,
    size: Dp = 32.dp,
) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val hovered by interaction.collectIsHoveredAsState()
    val scale by animateFloatAsState(if (pressed) 0.9f else 1f, spring(stiffness = 700f), label = "iconBtnScale")
    val desktopNeutral = com.abzmdbzb.chat.core.store.isDesktopPlatform
    val bg by animateColorAsState(
        when {
            active -> if (desktopNeutral) colors.surfaceContainerHigh else colors.primaryContainer
            hovered -> studioElevatedHover()
            else -> Color.Transparent
        },
        tween(140),
        label = "iconBtnBg",
    )
    val iconTint = tint ?: when {
        active -> if (desktopNeutral) colors.onSurface else colors.primary
        hovered -> colors.onSurface
        else -> colors.onSurfaceVariant
    }
    Box(
        modifier = modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .size(size)
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription, Modifier.size(size * 0.52f), tint = iconTint)
    }
}

/** 带柔和光晕的状态点，可选缓慢呼吸（用于连接中 / 运行中）。 */
@Composable
fun StatusDot(color: Color, modifier: Modifier = Modifier, size: Dp = 7.dp) {
    Box(
        modifier = modifier.size(size * 1.8f),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(size * 1.8f).clip(CircleShape).background(color.copy(alpha = 0.16f)))
        Box(Modifier.size(size).clip(CircleShape).background(color))
    }
}

/** 方角小标签，替代满屏胶囊。 */
@Composable
fun StudioBadge(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
    mono: Boolean = false,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(color.copy(alpha = 0.11f))
            .padding(horizontal = 7.dp, vertical = 3.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            fontSize = 10.5.sp,
            lineHeight = 13.sp,
            color = color,
            fontWeight = FontWeight.Medium,
            fontFamily = if (mono) appMonoFont() else FontFamily.Default,
            maxLines = 1,
        )
    }
}

/** 键盘快捷键键帽。 */
@Composable
fun Kbd(text: String, modifier: Modifier = Modifier, translucent: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(5.dp))
            .background(if (translucent) Color.White.copy(alpha = 0.16f) else colors.surfaceContainerHigh)
            .border(1.dp, if (translucent) Color.White.copy(alpha = 0.18f) else colors.outline.copy(alpha = 0.75f), RoundedCornerShape(5.dp))
            .padding(horizontal = 6.dp, vertical = 1.5.dp),
    ) {
        Text(text, fontSize = 10.sp, lineHeight = 13.sp, color = if (translucent) Color.White.copy(alpha = 0.86f) else colors.onSurfaceVariant, fontFamily = appMonoFont())
    }
}

@Composable
fun StudioDivider(modifier: Modifier = Modifier, indent: Dp = 0.dp) {
    Box(
        modifier.fillMaxWidth().padding(start = indent).height(1.dp)
            .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.85f)),
    )
}

@Composable
fun StudioPanel(
    modifier: Modifier = Modifier,
    title: String? = null,
    subtitle: String? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(20.dp),
    showHeaderDivider: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val desktop = LocalDesktopClient.current
    Column(
        modifier = if (desktop) modifier.fillMaxWidth().background(colors.background) else modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(StudioTokens.RadiusPanel))
            .background(studioCardSurface())
            .border(1.dp, colors.outline.copy(alpha = 0.72f), RoundedCornerShape(StudioTokens.RadiusPanel)),
    ) {
        if (desktop) StudioDivider()
        if (title != null || trailing != null) {
            Row(
                Modifier.fillMaxWidth().padding(start = contentPadding.calculateLeftPadding(androidx.compose.ui.unit.LayoutDirection.Ltr), end = contentPadding.calculateRightPadding(androidx.compose.ui.unit.LayoutDirection.Ltr), top = 17.dp, bottom = if (showHeaderDivider) 15.dp else 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    if (title != null) {
                        Text(title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface, letterSpacing = (-0.1).sp)
                    }
                    if (subtitle != null) {
                        Spacer(Modifier.height(3.dp))
                        Text(subtitle, fontSize = 12.sp, lineHeight = 18.sp, color = colors.onSurfaceVariant)
                    }
                }
                if (trailing != null) {
                    Spacer(Modifier.width(12.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, content = trailing)
                }
            }
            if (showHeaderDivider) StudioDivider(indent = 20.dp)
        }
        val hasHeader = title != null || trailing != null
        val bodyPadding = if (hasHeader) {
            val dir = androidx.compose.ui.unit.LayoutDirection.Ltr
            PaddingValues(
                start = contentPadding.calculateLeftPadding(dir),
                end = contentPadding.calculateRightPadding(dir),
                top = if (showHeaderDivider) contentPadding.calculateTopPadding() else 2.dp,
                bottom = contentPadding.calculateBottomPadding(),
            )
        } else contentPadding
        Column(Modifier.fillMaxWidth().padding(bodyPadding), content = content)
    }
}

@Composable
fun StudioPageHeader(
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    action: (@Composable RowScope.() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    Row(modifier.fillMaxWidth().padding(bottom = 18.dp), verticalAlignment = Alignment.Bottom) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface, letterSpacing = (-0.3).sp)
            Spacer(Modifier.height(6.dp))
            Text(subtitle, fontSize = 12.5.sp, lineHeight = 20.sp, color = colors.onSurfaceVariant)
        }
        if (action != null) {
            Spacer(Modifier.width(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, content = action)
        }
    }
}

@Composable
fun StudioTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    placeholder: String? = null,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = 8,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    trailingIcon: (@Composable () -> Unit)? = null,
    leadingIcon: (@Composable () -> Unit)? = null,
    isError: Boolean = false,
    mono: Boolean = false,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
) {
    val baseStyle = MaterialTheme.typography.bodyMedium
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth(),
        singleLine = singleLine,
        minLines = minLines,
        maxLines = maxLines,
        isError = isError,
        shape = RoundedCornerShape(10.dp),
        textStyle = baseStyle.copy(
            fontSize = 13.sp,
            lineHeight = 20.sp,
            color = MaterialTheme.colorScheme.onSurface,
            fontFamily = if (mono) appMonoFont() else com.abzmdbzb.chat.ui.theme.appSansFont(),
        ),
        label = label?.let { { Text(it, fontSize = 11.5.sp) } },
        placeholder = placeholder?.let { { Text(it, fontSize = 12.5.sp) } },
        leadingIcon = leadingIcon,
        trailingIcon = trailingIcon,
        visualTransformation = visualTransformation,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        colors = studioFieldColors(),
    )
}

@Composable
fun StudioToggleRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
            if (subtitle != null) {
                Spacer(Modifier.height(2.dp))
                Text(subtitle, fontSize = 11.5.sp, lineHeight = 17.sp, color = colors.onSurfaceVariant)
            }
        }
        Spacer(Modifier.width(12.dp))
        StudioSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

/** 分段选择器（设置、权限、主题等）。 */
@Composable
fun StudioSegmentedRow(
    items: List<Pair<String, String>>,
    selectedKey: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    icons: Map<String, ImageVector> = emptyMap(),
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(11.dp))
            .background(colors.surfaceContainerLow)
            .border(1.dp, colors.outlineVariant, RoundedCornerShape(11.dp))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        items.forEach { (key, label) ->
            val selected = selectedKey == key
            val bg by animateColorAsState(if (selected) studioCardSurface() else Color.Transparent, tween(160), label = "segBg")
            val fg by animateColorAsState(if (selected) colors.onSurface else colors.onSurfaceVariant, tween(160), label = "segFg")
            Row(
                Modifier.weight(1f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(bg)
                    .then(
                        if (selected) Modifier.border(1.dp, colors.outline.copy(alpha = 0.65f), RoundedCornerShape(8.dp))
                        else Modifier
                    )
                    .clickable { onSelect(key) }
                    .padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                icons[key]?.let {
                    Icon(it, null, Modifier.size(14.dp), tint = if (selected) colors.primary else fg)
                    Spacer(Modifier.width(6.dp))
                }
                Text(label, fontSize = 12.5.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal, color = fg)
            }
        }
    }
}

@Composable
fun StudioNotice(text: String, ok: Boolean? = null, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val accent = when (ok) {
        true -> AppColors.Emerald
        false -> colors.error
        null -> colors.primary
    }
    Row(
        modifier = modifier.fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(accent.copy(alpha = if (ok == false) 0.08f else 0.07f))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusDot(accent, size = 6.dp)
        Spacer(Modifier.width(8.dp))
        Text(text, fontSize = 12.sp, lineHeight = 18.sp, color = if (ok == false) colors.error else colors.onSurface, modifier = Modifier.weight(1f))
    }
}

/** 统一弹窗骨架：弹性入场、柔和多层阴影、图标徽标头、毛玻璃-free 分层底栏。 */
@Composable
fun StudioDialog(
    title: String,
    subtitle: String? = null,
    onDismiss: () -> Unit,
    width: Dp = 520.dp,
    icon: ImageVector? = null,
    headerTint: Color = MaterialTheme.colorScheme.primary,
    contentScrollable: Boolean = true,
    /** 紧凑模式：去掉标题下与正文下的分隔线，正文与按钮更贴近，用于轻量确认框。 */
    compact: Boolean = false,
    modifier: Modifier = Modifier,
    footer: @Composable RowScope.() -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    if (LocalDesktopClient.current) {
        Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            var shown by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) { shown = true }
            val alpha by animateFloatAsState(if (shown) 1f else 0f, tween(160), label = "dlgDesktopAlpha")
            val scale by animateFloatAsState(
                if (shown) 1f else 0.965f,
                spring(dampingRatio = 0.86f, stiffness = 540f),
                label = "dlgDesktopScale",
            )
            val slide by animateFloatAsState(
                if (shown) 0f else 10f,
                spring(dampingRatio = 0.86f, stiffness = 540f),
                label = "dlgDesktopSlide",
            )
            val outline = RoundedCornerShape(13.dp)
            Box(Modifier.fillMaxSize().padding(horizontal = 22.dp, vertical = 20.dp), contentAlignment = Alignment.Center) {
                Column(
                    modifier.widthIn(max = width).fillMaxWidth()
                        .graphicsLayer {
                            this.alpha = alpha
                            scaleX = scale
                            scaleY = scale
                            translationY = slide.dp.toPx()
                        }
                        .shadow(
                            20.dp,
                            outline,
                            ambientColor = Color(0x40000000),
                            spotColor = if (studioIsDark()) Color(0x9E000000) else Color(0x32000000),
                        )
                        .clip(outline).background(colors.surface.copy(alpha = 0.97f)).border(1.dp, colors.outlineVariant.copy(alpha = 0.8f), outline)
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 14.dp, bottom = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (icon != null) {
                            Icon(icon, null, Modifier.size(19.dp), tint = headerTint)
                            Spacer(Modifier.width(11.dp))
                        }
                        Column(Modifier.weight(1f)) {
                            Text(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (!subtitle.isNullOrBlank()) {
                                Spacer(Modifier.height(3.dp))
                                Text(subtitle, fontSize = 12.sp, lineHeight = 18.sp, color = colors.onSurfaceVariant,
                                    maxLines = 3, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        StudioIconButton(AppIcons.Close, "关闭", onClick = onDismiss, size = 31.dp)
                    }
                    if (!compact) StudioDivider()
                    val body = Modifier.fillMaxWidth().weight(1f, fill = false)
                    val bodyScroll = rememberScrollState()
                    Column(modifier = (if (contentScrollable) body.verticalScroll(bodyScroll).touchDragScroll(bodyScroll) else body)
                        .padding(horizontal = 20.dp, vertical = if (compact) 14.dp else 18.dp),
                        verticalArrangement = Arrangement.spacedBy(13.dp), content = content)
                    if (!compact) StudioDivider()
                    Row(
                        Modifier.fillMaxWidth()
                            .background(if (compact) Color.Transparent else colors.surfaceContainerLow)
                            .padding(horizontal = 20.dp, vertical = if (compact) 4.dp else 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically, content = footer)
                }
            }
        }
        return
    }
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { shown = true }
    val alpha by animateFloatAsState(if (shown) 1f else 0f, tween(170), label = "dlgAlpha")
    val scale by animateFloatAsState(
        if (shown) 1f else 0.955f,
        spring(dampingRatio = 0.84f, stiffness = 520f),
        label = "dlgScale",
    )
    val slide by animateFloatAsState(
        if (shown) 0f else 18f,
        spring(dampingRatio = 0.86f, stiffness = 520f),
        label = "dlgSlide",
    )
    val shape = RoundedCornerShape(StudioTokens.RadiusDialog)

    Dialog(onDismissRequest = onDismiss) {
        Box(Modifier.padding(26.dp)) {
            Column(
                modifier
                    .widthIn(max = width)
                    .fillMaxWidth()
                    .graphicsLayer {
                        this.alpha = alpha
                        scaleX = scale
                        scaleY = scale
                        translationY = slide.dp.toPx()
                    }
                    .shadow(
                        elevation = 30.dp,
                        shape = shape,
                        ambientColor = Color(0x4A000000),
                        spotColor = if (studioIsDark()) Color(0x99000000) else Color(0x2E000000),
                    )
                    .clip(shape)
                    .background(studioDialogSurface())
                    .border(1.dp, colors.outline.copy(alpha = 0.8f), shape),
            ) {
                // 顶部
                Row(
                    Modifier.fillMaxWidth().padding(start = 22.dp, end = 14.dp, top = 20.dp, bottom = 17.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (icon != null) {
                        Box(
                            Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(headerTint.copy(alpha = 0.12f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(icon, null, Modifier.size(19.dp), tint = headerTint)
                        }
                        Spacer(Modifier.width(12.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        Text(title, fontSize = 16.5.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface, letterSpacing = (-0.2).sp)
                        if (subtitle != null) {
                            Spacer(Modifier.height(3.dp))
                            Text(subtitle, fontSize = 12.sp, lineHeight = 17.sp, color = colors.onSurfaceVariant)
                        }
                    }
                    StudioIconButton(AppIcons.Close, "关闭", onClick = onDismiss, size = 32.dp)
                }
                if (!compact) StudioDivider()

                // 内容
                val dialogScroll = rememberScrollState()
                val contentModifier = Modifier.fillMaxWidth().weight(1f, fill = false).let { m ->
                    if (contentScrollable) m.verticalScroll(dialogScroll).touchDragScroll(dialogScroll) else m
                }
                Column(
                    modifier = contentModifier.padding(horizontal = 22.dp, vertical = if (compact) 14.dp else 18.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    content = content,
                )

                // 底部操作栏
                if (!compact) StudioDivider()
                Box(
                    Modifier.fillMaxWidth()
                        .background(if (compact) Color.Transparent else colors.surfaceContainerLow)
                        .padding(horizontal = 22.dp, vertical = if (compact) 4.dp else 13.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically,
                        content = footer,
                    )
                }
            }
        }
    }
}

@Composable
fun StudioConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String = "删除",
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    StudioDialog(
        title = title,
        subtitle = "此操作执行后立即生效",
        onDismiss = onDismiss,
        width = 440.dp,
        icon = AppIcons.Delete,
        headerTint = colors.error,
        contentScrollable = false,
        footer = {
            StudioButton("取消", onClick = onDismiss)
            StudioButton(confirmLabel, onClick = { onDismiss(); onConfirm() }, danger = true)
        },
    ) {
        Text(
            message,
            fontSize = 13.sp,
            color = colors.onSurface,
            lineHeight = 21.sp,
        )
    }
}
