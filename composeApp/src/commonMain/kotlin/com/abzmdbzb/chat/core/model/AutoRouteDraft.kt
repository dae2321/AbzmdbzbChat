package com.abzmdbzb.chat.core.model

import com.abzmdbzb.chat.core.remote.RemoteAutoRouteInfo
import com.abzmdbzb.chat.core.remote.RemoteAutoRouteSaveRequest

/**
 * Auto 路由的简化编辑模型：
 * - [main] 主力模型，有序；对应 auto_route.json 的 flagship_models，并位于 preference 最前面；
 * - [fallback] 兜底模型，有序；对应 fallback_models 与 preference 的其余部分；
 * - [specifiedModelFallback] 指定模型失败时是否自动回退到 Auto 池。
 *
 * 竞速参数等硬核配置不在这里暴露，保存时原样沿用服务端当前值。
 */
data class AutoRouteDraft(
    val main: List<String> = emptyList(),
    val fallback: List<String> = emptyList(),
    val specifiedModelFallback: Boolean = false,
)

private fun List<String>.cleanIds(): List<String> =
    map { it.trim() }.filter { it.isNotEmpty() }.distinct()

/**
 * 从服务端 auto_route.json 还原成简化草稿。
 * 只保留 [configuredIds] 里当前已配置的模型；[configuredIds] 为空（模型列表还没加载）时保留原条目。
 */
fun RemoteAutoRouteInfo.toAutoRouteDraft(configuredIds: Set<String> = emptySet()): AutoRouteDraft {
    val pref = preference.cleanIds()
    val flagship = flagshipModels.cleanIds()
    // flagship_models 为空时服务端把 preference 全部视为主力池，这里保持同样的语义
    val rawMain = flagship.ifEmpty { pref }
    val rawFallback = fallbackModels.cleanIds()
    val extras = pref.filterNot { it in rawMain || it in rawFallback }
    val mergedFallback = (rawFallback + extras).distinct()
    val main = if (configuredIds.isEmpty()) rawMain else rawMain.filter { it in configuredIds }
    val fallback = if (configuredIds.isEmpty()) {
        mergedFallback.filterNot { it in main }
    } else {
        mergedFallback.filter { it in configuredIds && it !in main }
    }
    return AutoRouteDraft(main = main, fallback = fallback, specifiedModelFallback = specifiedModelFallback)
}

/** 把简化草稿转成网关保存请求：隐藏的竞速参数与 fallbackRace 原样保留。 */
fun AutoRouteDraft.toSaveRequest(info: RemoteAutoRouteInfo): RemoteAutoRouteSaveRequest {
    val mainIds = main.cleanIds()
    val fallbackIds = fallback.cleanIds().filterNot { it in mainIds }
    return RemoteAutoRouteSaveRequest(
        preference = (mainIds + fallbackIds).distinct(),
        flagshipModels = mainIds,
        fallbackModels = fallbackIds,
        fallbackRace = info.fallbackRace,
        specifiedModelFallback = specifiedModelFallback,
        raceValues = info.raceFields.filter { !it.isBool }.associate { it.key to it.numberText },
        raceBools = info.raceFields.filter { it.isBool }.associate { it.key to it.boolValue },
    )
}

/** 在有序列表里移动模型；越界或原地移动返回原列表。 */
fun List<String>.moveModel(from: Int, to: Int): List<String> {
    if (from !in indices || to !in indices || from == to) return this
    val next = toMutableList()
    val item = next.removeAt(from)
    next.add(to, item)
    return next
}