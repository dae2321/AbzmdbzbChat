package com.abzmdbzb.chat

import com.abzmdbzb.chat.core.model.DIRECT_MODEL_PREFIX
import com.abzmdbzb.chat.core.model.GatewayConfig
import com.abzmdbzb.chat.core.model.directModelKey
import com.abzmdbzb.chat.core.model.parseDirectModelKey
import com.abzmdbzb.chat.core.remote.RemoteModelReasoning
import com.abzmdbzb.chat.core.remote.RemoteModelsResponse

/** 输入框底部模型选择器中可选的一项：远程网关模型或第三方直连模型。 */
data class ModelOption(
    val key: String,
    val name: String,
    val provider: String,
    val group: String,
    val isDirect: Boolean,
    val contextLength: Int? = null,
    val maxOutputTokens: Int? = null,
    val reasoning: RemoteModelReasoning? = null,
    val tools: Boolean? = null,
    val vision: Boolean? = null,
)

internal class ClientModelCatalog(response: RemoteModelsResponse = RemoteModelsResponse()) {
    // 客户端不提供 auto 虚拟模型：模型由用户手动选择，避免默认落到自动路由。
    val models = response.models
        .filter { it.id.isNotBlank() && !it.id.startsWith(DIRECT_MODEL_PREFIX) && it.id != "auto" }
        .distinctBy { it.id }
    val defaultModel = response.defaultModel.takeIf { key -> key != "auto" && models.any { it.id == key } }
        ?: models.firstOrNull()?.id.orEmpty()
    val serviceDefaults = response.serviceDefaults

    fun selection(config: GatewayConfig): String {
        val key = config.defaultModel
        val direct = parseDirectModelKey(key)
        if (direct != null && config.directProviders.any {
                it.enabled && it.id == direct.first && (it.models.isEmpty() || direct.second in it.models)
            }) return key
        return models.firstOrNull { it.id == key }?.id
            ?: models.singleOrNull { key.isNotBlank() && key in it.aliases }?.id ?: defaultModel
    }

    fun options(config: GatewayConfig): List<ModelOption> {
        val list = ArrayList<ModelOption>()
        models.forEach { m ->
            list += ModelOption(
                key = m.id,
                name = m.id,
                provider = m.provider.ifBlank { "内置模型" },
                group = "YunRuan 内置模型",
                isDirect = false,
                contextLength = m.contextLength,
                maxOutputTokens = m.maxOutputTokens,
                reasoning = m.reasoning,
                tools = m.tools,
                vision = m.vision,
            )
        }
        config.directProviders.filter { it.enabled }.forEach { p ->
            val providerName = p.name.trim().ifBlank { "第三方服务" }
            p.models.asSequence().map { it.trim() }.filter { it.isNotEmpty() }.distinct().forEach { modelId ->
                list += ModelOption(
                    key = directModelKey(p.id, modelId),
                    name = modelId,
                    provider = providerName,
                    group = "第三方直连 · $providerName",
                    isDirect = true,
                )
            }
        }
        return list
    }
}
