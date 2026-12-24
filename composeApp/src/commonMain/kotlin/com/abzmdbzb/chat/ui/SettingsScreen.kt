@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.abzmdbzb.chat.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.abzmdbzb.chat.AppController
import com.abzmdbzb.chat.core.store.isDesktopPlatform

/**
 * 独立设置页（对齐 Codex 的信息架构）：通用 / MCP / Skill / 插件。
 * MCP、Skill 与插件不再混在「网关后台」里；网关后台只负责渠道、密钥池、算法调度与日志。
 */
@Composable
fun SettingsScreen(controller: AppController) {
    PlatformBackHandler(enabled = true) { controller.settingsOpen = false }
    val tabs = listOf(
        "general" to "通用",
        "mcp" to "MCP",
        "skills" to "Skill",
        "plugins" to "插件",
    )
    if (isDesktopPlatform) {
        DesktopSettingsScreen(controller, tabs)
        return
    }
    val colors = MaterialTheme.colorScheme
    val safeTab = if (tabs.any { it.first == controller.settingsTab }) controller.settingsTab else tabs.first().first
    Box(Modifier.fillMaxSize().background(colors.background)) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { controller.settingsOpen = false }) {
                    Icon(AppIcons.Back, contentDescription = "返回", tint = colors.onSurface)
                }
                Column(Modifier.weight(1f)) {
                    Text("设置", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = colors.onSurface)
                    Text("通用 · MCP · Skill · 插件", fontSize = 11.sp, color = colors.onSurfaceVariant)
                }
            }
            ScrollableTabRow(
                selectedTabIndex = tabs.indexOfFirst { it.first == safeTab }.coerceAtLeast(0),
                edgePadding = 12.dp,
                containerColor = Color.Transparent,
                contentColor = colors.primary,
                divider = {},
            ) {
                tabs.forEach { (id, title) ->
                    Tab(
                        selected = safeTab == id,
                        onClick = { controller.settingsTab = id },
                        text = {
                            Text(
                                title,
                                fontSize = 13.sp,
                                fontWeight = if (safeTab == id) FontWeight.SemiBold else FontWeight.Normal,
                            )
                        },
                        selectedContentColor = colors.primary,
                        unselectedContentColor = colors.onSurfaceVariant,
                    )
                }
            }
            Box(Modifier.weight(1f)) {
                SettingsTabContent(safeTab, controller)
            }
        }
    }
}

@Composable
private fun DesktopSettingsScreen(controller: AppController, tabs: List<Pair<String, String>>) {
    val colors = MaterialTheme.colorScheme
    val safeTab = if (tabs.any { it.first == controller.settingsTab }) controller.settingsTab else tabs.first().first
    Row(Modifier.fillMaxSize().background(colors.background)) {
        Column(
            Modifier.width(232.dp).fillMaxHeight().background(colors.surfaceContainerLow)
                .padding(horizontal = 12.dp),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { controller.settingsOpen = false }, modifier = Modifier.size(34.dp)) {
                    Icon(AppIcons.Back, contentDescription = "返回对话", tint = colors.onSurface)
                }
                Spacer(Modifier.width(4.dp))
                Text("设置", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = colors.onSurface)
            }
            Text(
                "通用 · MCP · Skill · 插件",
                fontSize = 10.5.sp,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(start = 6.dp, bottom = 12.dp),
            )
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                tabs.forEach { (id, title) ->
                    val active = safeTab == id
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                            .background(if (active) colors.primaryContainer.copy(alpha = 0.75f) else Color.Transparent)
                            .clickable { controller.settingsTab = id }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier.size(5.dp).clip(CircleShape)
                                .background(if (active) colors.primary else colors.outline),
                        )
                        Spacer(Modifier.width(9.dp))
                        Text(
                            title,
                            fontSize = 13.sp,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (active) colors.primary else colors.onSurface,
                        )
                    }
                }
            }
        }
        Box(Modifier.width(1.dp).fillMaxHeight().background(colors.outlineVariant))
        Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.TopCenter) {
            Box(Modifier.widthIn(max = 1040.dp).fillMaxSize()) {
                SettingsTabContent(safeTab, controller)
            }
        }
    }
}

@Composable
private fun SettingsTabContent(tabId: String, controller: AppController) {
    when (tabId) {
        "general" -> GeneralSettingsTab(controller)
        "mcp" -> McpTab(controller)
        "skills" -> SkillsTab(controller)
        "plugins" -> PluginsTab(controller)
    }
}