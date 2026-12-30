package com.abzmdbzb.chat.core.store

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** 右侧窄图标栏面板的显示与排序配置；key 为 DesktopSidePanel.name。 */
@Serializable
data class SidebarPanelPrefs(
    val order: List<String> = emptyList(),
    val hidden: List<String> = emptyList(),
)

/** 规范化面板顺序：剔除未知项与重复项，把缺失的默认项按原顺序补齐到末尾。 */
fun normalizeSidebarOrder(raw: List<String>, defaultKeys: List<String>): List<String> {
    val valid = defaultKeys.toSet()
    val result = LinkedHashSet<String>()
    for (key in raw) if (key in valid) result.add(key)
    for (key in defaultKeys) result.add(key)
    return result.toList()
}

/** 按偏移量移动列表元素；越界偏移会被收敛到首尾。 */
fun moveSidebarKey(order: List<String>, key: String, offset: Int): List<String> {
    val from = order.indexOf(key)
    if (from < 0) return order
    val to = (from + offset).coerceIn(0, order.lastIndex)
    if (to == from) return order
    val mutable = order.toMutableList()
    mutable.removeAt(from)
    mutable.add(to, key)
    return mutable
}

class SidebarPanelStore(private val filePath: String? = null) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private fun path(): String = filePath ?: (platformDataDir() + "/sidebar_panels.json")

    fun load(): SidebarPanelPrefs {
        val p = path()
        if (!fileExists(p)) return SidebarPanelPrefs()
        return runCatching {
            val text = readTextFile(p)
            if (text.isNullOrBlank()) SidebarPanelPrefs() else json.decodeFromString(SidebarPanelPrefs.serializer(), text)
        }.getOrDefault(SidebarPanelPrefs())
    }

    fun save(prefs: SidebarPanelPrefs) {
        runCatching { writeTextFile(path(), json.encodeToString(SidebarPanelPrefs.serializer(), prefs)) }
    }
}
