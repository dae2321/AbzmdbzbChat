package com.abzmdbzb.chat.server

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.abzmdbzb.chat.core.remote.RemoteAmdUsage
import com.abzmdbzb.chat.ui.StudioButton
import com.abzmdbzb.chat.ui.StudioDivider
import com.abzmdbzb.chat.ui.StudioNotice
import com.abzmdbzb.chat.ui.StudioPanel
import com.abzmdbzb.chat.ui.theme.AppColors
import com.abzmdbzb.chat.ui.theme.appMonoFont
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

private fun fmtUsd(v: Double): String = when {
    v >= 100 -> String.format(Locale.US, "$%.2f", v)
    v >= 1 -> String.format(Locale.US, "$%.3f", v)
    else -> String.format(Locale.US, "$%.4f", v)
}

/** 将 ISO 时间（如 2026-12-28T16:00:00.000Z）按指定时区（默认 Asia/Shanghai）格式化为本地可读时间。 */
internal fun formatResetTime(iso: String, timezone: String = ""): String {
    if (iso.isBlank()) return "—"
    return runCatching {
        val parser = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val date = parser.parse(iso) ?: return@runCatching iso
        val tz = runCatching { TimeZone.getTimeZone(timezone.ifBlank { "Asia/Shanghai" }) }.getOrDefault(TimeZone.getTimeZone("Asia/Shanghai"))
        val out = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).apply { timeZone = tz }
        val label = if (timezone.contains("Shanghai", true)) "北京时间" else timezone
        "${out.format(date)}（$label）"
    }.getOrDefault(iso)
}

/**
 * AMD Radeon 每日额度汇总面板（数据来自官方 GET /usage 接口）：
 * 展示每日所有 Key 的额度总额 / 已用 / 剩余，以及下一次重置时间与逐 Key 明细。
 */
@Composable
fun AmdUsagePanel(
    usage: RemoteAmdUsage?,
    refreshing: Boolean = false,
    onRefresh: (() -> Unit)? = null,
    showKeys: Boolean = true,
) {
    val colors = MaterialTheme.colorScheme
    StudioPanel(
        title = "AMD Radeon 每日额度",
        subtitle = "数据来源：AMD 官方 /usage 接口 · 每日 00:00（北京时间）重置",
        trailing = if (onRefresh != null) {
            {
                StudioButton(
                    text = if (refreshing) "刷新中…" else "立即刷新",
                    onClick = onRefresh,
                    enabled = !refreshing,
                    compact = true,
                )
            }
        } else null,
        contentPadding = PaddingValues(20.dp),
    ) {
        val u = usage
        if (u == null) {
            Text("正在读取 AMD 额度…", fontSize = 12.sp, color = colors.onSurfaceVariant)
            return@StudioPanel
        }
        if (!u.enabled) {
            Text("尚未配置启用的 AMD Radeon 渠道，无法查询每日额度。", fontSize = 12.5.sp, color = colors.onSurfaceVariant)
            return@StudioPanel
        }
        if (u.error.isNotBlank()) {
            StudioNotice("部分 Key 查询失败：${u.error}", ok = false)
            Spacer(Modifier.height(8.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.weight(1f)) {
                Text("每日余额总额（剩余 / 上限）", fontSize = 11.5.sp, color = colors.onSurfaceVariant)
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        fmtUsd(u.totalDailyRemainingUsd),
                        fontSize = 24.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (u.totalDailyRemainingUsd > 0.000001) AppColors.Emerald else AppColors.Rose,
                        fontFamily = appMonoFont(),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "/ ${fmtUsd(u.totalDailyLimitUsd)}  ·  已用 ${fmtUsd(u.totalDailyUsedUsd)}",
                        fontSize = 12.sp,
                        color = colors.onSurfaceVariant,
                        fontFamily = appMonoFont(),
                        modifier = Modifier.padding(bottom = 3.dp),
                    )
                }
            }
            Column(horizontalAlignment = Alignment.End) {
                Text("下一次重置时间", fontSize = 11.5.sp, color = colors.onSurfaceVariant)
                Spacer(Modifier.height(4.dp))
                Text(
                    formatResetTime(u.nextResetAt, u.resetTimezone),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = colors.onSurface,
                    fontFamily = appMonoFont(),
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        StudioDivider()
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
            UsageInline("Key 数量", "${u.okCount}/${u.keyCount} 正常")
            UsageInline("今日已用尽", "${u.exhaustedCount} 个")
            UsageInline("上次刷新", if (u.lastUpdatedAt > 0) SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(u.lastUpdatedAt)) else "—")
        }
        if (showKeys && u.keys.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            StudioDivider()
            Spacer(Modifier.height(6.dp))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                u.keys.forEach { k ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "${k.label.ifBlank { k.keyId.take(8) }}  ·  ${k.maskedKey}",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = colors.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (!k.ok) {
                                Text(k.error.take(100), fontSize = 10.5.sp, color = colors.error, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            } else {
                                Text(
                                    "今日请求 ${k.todayRequests} · RPM 上限 ${k.rpmLimit} · 重置 ${formatResetTime(k.resetAt, k.resetTimezone)}",
                                    fontSize = 10.5.sp,
                                    color = colors.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                        if (k.ok) {
                            Text(
                                "${fmtUsd(k.dailyRemainingUsd)} / ${fmtUsd(k.dailyLimitUsd)}",
                                fontSize = 11.5.sp,
                                color = if (k.dailyRemainingUsd > 0.000001) colors.onSurface else AppColors.Rose,
                                fontFamily = appMonoFont(),
                            )
                        } else {
                            Text("查询失败", fontSize = 11.5.sp, color = AppColors.Rose)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun UsageInline(label: String, value: String) {
    val colors = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 11.5.sp, color = colors.onSurfaceVariant)
        Spacer(Modifier.width(6.dp))
        Text(value, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = colors.onSurface, fontFamily = appMonoFont())
    }
}
