package com.abzmdbzb.chat.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.abzmdbzb.chat.APP_GITHUB_REPO
import com.abzmdbzb.chat.APP_VERSION_NAME
import com.abzmdbzb.chat.AppController
import com.abzmdbzb.chat.ui.theme.AppColors

/** 聊天页顶部的新版本提示条：启动时检测到新版本后出现，可下载/打开安装包或暂时关闭。 */
@Composable
fun UpdateBanner(controller: AppController) {
    val info = controller.updateInfo ?: return
    if (controller.updateDismissed) return
    val colors = MaterialTheme.colorScheme
    val downloaded = controller.updateDownloadedPath
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(colors.primary.copy(alpha = 0.08f))
            .border(1.dp, colors.primary.copy(alpha = 0.24f), RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StudioBadge("更新", color = colors.primary)
            Text(
                "发现新版本 v${info.version}",
                fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface,
                modifier = Modifier.weight(1f),
            )
            StudioButton("忽略", compact = true, onClick = { controller.dismissUpdateBanner() })
        }
        if (info.notes.isNotBlank()) {
            Text(
                info.notes.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().take(120),
                fontSize = 11.5.sp, lineHeight = 17.sp, color = colors.onSurfaceVariant,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (downloaded != null) {
                StudioButton(
                    if (controller.updateRestarting) "正在重启更新…" else "重启更新软件",
                    compact = true, primary = true,
                    enabled = !controller.updateRestarting,
                    onClick = { controller.restartToApplyUpdate() },
                )
                StudioButton("打开安装包", compact = true, onClick = { controller.openDownloadedUpdateNow() })
            } else {
                StudioButton(
                    if (controller.updateDownloading) "下载中…" else "下载更新",
                    compact = true, primary = true, enabled = !controller.updateDownloading,
                    onClick = { controller.downloadUpdate() },
                )
            }
            StudioButton("发布页", compact = true, onClick = { controller.openUpdatePage() })
            controller.updateMessage?.takeIf { downloaded == null }?.let {
                Text(it, fontSize = 10.5.sp, color = colors.onSurfaceVariant, modifier = Modifier.weight(1f))
            }
        }
        controller.updateMessage?.takeIf { downloaded != null }?.let {
            Text(it, fontSize = 10.5.sp, color = colors.onSurfaceVariant, lineHeight = 16.sp)
        }
        controller.updateError?.let {
            Text(it, fontSize = 11.sp, color = AppColors.Rose, lineHeight = 16.sp)
        }
    }
}

/** 通用设置里的应用更新卡片。 */
@Composable
fun ClientUpdateCard(controller: AppController) {
    val colors = MaterialTheme.colorScheme
    val settings = controller.config.settings
    val info = controller.updateInfo
    StudioPanel(
        modifier = Modifier.padding(bottom = 14.dp),
        title = "应用更新",
        subtitle = "启动客户端时自动从 GitHub Releases 检查新版本；当前版本 v$APP_VERSION_NAME",
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            StudioToggleRow(
                title = "启动时自动检查更新",
                subtitle = "发现新版本后在对话页顶部显示更新提示，不会打断对话",
                checked = settings.checkUpdatesOnLaunch,
                onCheckedChange = { controller.updateSettings(settings.copy(checkUpdatesOnLaunch = it)) },
            )
            StudioDivider()
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    when {
                        controller.updateChecking -> "正在检查更新…"
                        info != null -> "发现新版本 v${info.version}：${info.title}"
                        controller.updateMessage != null -> controller.updateMessage.orEmpty()
                        else -> "当前版本 v$APP_VERSION_NAME"
                    },
                    fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = colors.onSurface,
                )
                if (info?.notes?.isNotBlank() == true) {
                    Text(info!!.notes.trim().take(400), fontSize = 11.5.sp, lineHeight = 18.sp, color = colors.onSurfaceVariant)
                }
                controller.updateMessage?.takeIf { info != null && !controller.updateChecking }?.let {
                    Text(it, fontSize = 11.sp, color = colors.onSurfaceVariant, lineHeight = 17.sp)
                }
            }
            controller.updateError?.let { StudioNotice(it, ok = false) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                StudioButton(
                    if (controller.updateChecking) "检查中…" else "检查更新",
                    compact = true,
                    leadingIcon = AppIcons.Refresh,
                    enabled = !controller.updateChecking && !controller.updateDownloading,
                    onClick = { controller.checkForUpdates() },
                )
                if (controller.updateDownloadedPath != null) {
                    StudioButton(
                        if (controller.updateRestarting) "正在重启更新…" else "重启更新软件",
                        compact = true, primary = true,
                        enabled = !controller.updateRestarting,
                        onClick = { controller.restartToApplyUpdate() },
                    )
                    StudioButton("打开安装包", compact = true, onClick = { controller.openDownloadedUpdateNow() })
                } else if (info != null) {
                    StudioButton(
                        if (controller.updateDownloading) "下载中…" else "下载更新",
                        compact = true, primary = true, enabled = !controller.updateDownloading,
                        onClick = { controller.downloadUpdate() },
                    )
                }
                StudioButton("GitHub 发布页", compact = true, onClick = { controller.openUpdatePage() })
            }
            Text(
                "更新源：github.com/$APP_GITHUB_REPO · Windows 安装版下载安装包、免安装版下载 ZIP 便捷版，下载后点「重启更新软件」自动安装并重启；Android 下载 APK 后拉起安装器",
                fontSize = 10.5.sp, lineHeight = 16.sp, color = colors.onSurfaceVariant,
            )
        }
    }
}