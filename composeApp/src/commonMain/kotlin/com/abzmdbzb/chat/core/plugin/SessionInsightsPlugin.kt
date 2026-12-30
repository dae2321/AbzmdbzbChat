package com.abzmdbzb.chat.core.plugin

import com.abzmdbzb.chat.core.kernel.FunctionPlugin
import com.abzmdbzb.chat.core.kernel.Plugin

const val SESSION_INSIGHTS_PLUGIN_ID = "session.insights"
const val SESSION_INSIGHTS_SERVICE = "ui.sessionInsights"

/** 会话洞察服务标记：原生统计界面由 Compose 直接渲染，插件负责提供开关与生命周期挂载点。 */
class SessionInsightsService

fun sessionInsightsPlugin(): Plugin = FunctionPlugin(
    name = SESSION_INSIGHTS_PLUGIN_ID,
    provides = listOf(SESSION_INSIGHTS_SERVICE),
) { ctx, _ ->
    ctx.provide(SESSION_INSIGHTS_SERVICE, SessionInsightsService())
}
