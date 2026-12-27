package com.abzmdbzb.chat.ui

import com.abzmdbzb.chat.core.catalog.ModelCatalog
import com.abzmdbzb.chat.core.engine.GatewayEngine
import com.abzmdbzb.chat.core.model.GatewayConfig
import com.abzmdbzb.chat.core.model.UpstreamImportMode
import com.abzmdbzb.chat.core.model.UpstreamImportSummary

/** 渠道编辑器宿主（仅服务端网关控制器实现）。 */
interface ProviderEditorHost {
    val engine: GatewayEngine
    val catalog: ModelCatalog
    fun tick()
}

/** 上游配置备份 / 导入宿主（仅服务端网关控制器实现）。 */
interface UpstreamConfigHost {
    val config: GatewayConfig
    fun exportUpstreamBackup(): String
    fun importUpstreamBackup(text: String, mode: UpstreamImportMode): Result<UpstreamImportSummary>
}