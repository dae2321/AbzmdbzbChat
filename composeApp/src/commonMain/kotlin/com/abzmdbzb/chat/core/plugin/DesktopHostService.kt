package com.abzmdbzb.chat.core.plugin

import com.abzmdbzb.chat.core.kernel.FunctionPlugin
import com.abzmdbzb.chat.core.kernel.Plugin

/** Cordis 服务名：桌面壳提供的受控能力（对齐 DSH Desktop「桌面能力即插件」）。 */
const val DESKTOP_HOST_SERVICE = "ui.desktopHost"

/**
 * 桌面壳暴露给插件的受控服务：仅包含只读元信息与安全窗口状态切换，
 * 不开放任意 shell、文件系统或网络监听能力，避免第三方插件越权。
 */
data class DesktopHostService(
    val platform: String = "",
    val appVersion: String = "",
    val windowTitle: () -> String = { "" },
    val minimizeWindow: () -> Unit = {},
    val restoreWindow: () -> Unit = {},
    val activeWorkspaceDir: () -> String = { "" },
)

/** 桌面能力插件：由桌面入口注入真实窗口实现，可在插件设置中启停。 */
fun desktopHostPlugin(service: DesktopHostService): Plugin =
    FunctionPlugin(
        name = "ui.desktop.host",
        provides = listOf(DESKTOP_HOST_SERVICE),
    ) { ctx, _ ->
        ctx.provide(DESKTOP_HOST_SERVICE, service)
    }
