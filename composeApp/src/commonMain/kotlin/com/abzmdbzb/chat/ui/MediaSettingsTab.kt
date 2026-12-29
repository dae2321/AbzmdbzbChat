package com.abzmdbzb.chat.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.abzmdbzb.chat.AppController
import com.abzmdbzb.chat.GatewayConnectionState
import com.abzmdbzb.chat.core.remote.RemoteMediaModel
import com.abzmdbzb.chat.ui.theme.appMonoFont

/**
 * 设置页「媒体生成」：为 generate_image / generate_video 指定默认模型。
 * 画面比例、画质/清晰度和视频时长由模型在调用工具时按需求自行设置；默认模型不可用时自动回退到网关默认模型。
 */
@Composable
fun MediaSettingsTab(controller: AppController) {
    val colors = MaterialTheme.colorScheme
    val online = controller.gatewayState == GatewayConnectionState.ONLINE
    val refreshing = controller.gatewayRefreshing

    LaunchedEffect(online, controller.config.settings.gatewayUrl) {
        if (online) controller.refreshMediaModels()
    }

    StudioPageHeader(
        title = "媒体生成",
        subtitle = "为对话中的图片、视频生成指定默认模型；画面比例、画质/清晰度和视频时长由模型根据需求自行设置。",
        action = {
            StudioButton(
                text = if (refreshing) "刷新中…" else "刷新模型",
                onClick = { controller.refreshMediaModels() },
                enabled = !refreshing,
                compact = true,
                leadingIcon = AppIcons.Refresh,
            )
        },
    )

    if (!online && controller.mediaModels.isEmpty()) {
        SettingsCard("生成模型目录", "模型目录由网关统一提供，连接后可在这里选择默认图片和视频模型。") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "当前未连接网关，暂时无法读取可用的图片和视频模型。",
                    fontSize = 12.5.sp, color = colors.onSurfaceVariant, modifier = Modifier.weight(1f),
                )
                StudioButton("刷新连接", onClick = controller::refreshGateway, compact = true)
            }
        }
        return
    }

    MediaModelSection(controller, kind = "image")
    MediaModelSection(controller, kind = "video")
}

@Composable
private fun MediaModelSection(controller: AppController, kind: String) {
    val colors = MaterialTheme.colorScheme
    val image = kind == "image"
    val settings = controller.config.settings
    val stored = if (image) settings.imageModel else settings.videoModel
    val models = controller.availableMediaModels(kind)
    val gatewayDefault = if (image) controller.defaultImageModel else controller.defaultVideoModel
    val effective = controller.effectiveMediaModel(kind)
    val kindLabel = if (image) "图片" else "视频"
    val available = models.any { it.id == stored }
    val icon = if (image) AppIcons.Image else AppIcons.Video

    SettingsCard(
        title = if (image) "图片生成" else "视频生成",
        subtitle = if (image) {
            "调用 generate_image 时默认使用的模型；比例和画质由模型按需求自行设置。"
        } else {
            "调用 generate_video 时默认使用的模型；比例、清晰度和时长由模型按需求自行设置。"
        },
        trailing = if (stored.isNotBlank()) {
            {
                StudioButton(
                    text = "恢复网关默认",
                    onClick = { controller.useGatewayDefaultMediaModel(kind) },
                    compact = true,
                )
            }
        } else null,
    ) {
        if (models.isEmpty()) {
            Text(
                "网关暂未提供${kindLabel}生成模型，请确认服务端已配置生成渠道后刷新。",
                fontSize = 12.5.sp, lineHeight = 19.sp, color = colors.onSurfaceVariant,
            )
            return@SettingsCard
        }
        if (stored.isNotBlank() && !available) {
            StudioNotice(
                "已指定模型「$stored」当前不在网关目录中，将自动改用${effective?.id?.let { "「$it」" } ?: "网关默认模型"}。",
                ok = false,
            )
            Spacer(Modifier.height(10.dp))
        }
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            MediaModelRow(
                icon = icon,
                title = "跟随网关默认",
                subtitle = (models.firstOrNull { it.id == gatewayDefault } ?: models.firstOrNull())
                    ?.let { "服务端默认：${it.id}" }
                    ?: "使用服务端默认模型",
                selected = stored.isBlank(),
                badge = null,
                onClick = { controller.useGatewayDefaultMediaModel(kind) },
            )
            models.forEach { model ->
                MediaModelRow(
                    icon = icon,
                    title = model.id,
                    subtitle = mediaModelBrief(model),
                    selected = stored == model.id,
                    badge = if (model.id == gatewayDefault) "网关默认" else null,
                    onClick = { controller.chooseMediaModel(model.id) },
                )
            }
        }
    }
}

private fun mediaModelBrief(model: RemoteMediaModel): String = buildList {
    if (model.provider.isNotBlank()) add(model.provider)
    if (model.sizes.isNotEmpty()) {
        add((if (model.kind == "video") "清晰度 " else "画质 ") + model.sizes.joinToString(" / "))
    }
    if (model.aspectRatios.isNotEmpty()) add("比例 " + model.aspectRatios.joinToString(" / "))
    if (model.kind == "video") {
        val min = model.minSeconds.takeIf { it > 0 } ?: 4
        val max = model.maxSeconds.takeIf { it > 0 } ?: 12
        add("${min}–${max} 秒")
    }
}.joinToString("  ·  ")

@Composable
private fun MediaModelRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    selected: Boolean,
    badge: String?,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp))
            .background(if (selected) colors.primaryContainer.copy(alpha = 0.55f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            icon, null, Modifier.size(17.dp),
            tint = if (selected) colors.primary else colors.onSurfaceVariant,
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                Text(
                    title,
                    fontSize = 13.sp,
                    fontFamily = if (title == "跟随网关默认") null else appMonoFont(),
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (selected) colors.primary else colors.onSurface,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (badge != null) StudioBadge(badge, color = colors.onSurfaceVariant)
            }
            if (subtitle.isNotBlank()) {
                Text(
                    subtitle, fontSize = 11.sp, lineHeight = 16.sp, color = colors.onSurfaceVariant,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (selected) {
            Spacer(Modifier.width(8.dp))
            Icon(AppIcons.Check, "已选择", Modifier.size(15.dp), tint = colors.primary)
        }
    }
}

