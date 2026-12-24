package com.abzmdbzb.chat.ui

import androidx.compose.runtime.Composable
import com.abzmdbzb.chat.AppController

/** 根页面插件条目：由 ui.* 插件注册，App() 按 id 渲染 */
data class RootPage(
    val id: String,
    val title: String,
    val order: Int = 0,
    val content: @Composable (AppController) -> Unit,
)

/** 管理后台 Tab 插件条目：插件可向后台追加自己的 Tab */
data class AdminTabEntry(
    val id: String,
    val title: String,
    val order: Int = 100,
    val content: @Composable (AppController) -> Unit,
)

/** 页面注册表服务（服务名 `ui.pages`）。页面本身也是插件，可卸载、可替换、可新增。 */
class PageRegistry {
    private val roots = ArrayList<RootPage>()
    private val tabs = ArrayList<AdminTabEntry>()

    val rootPages: List<RootPage> get() = roots.toList()
    val adminTabs: List<AdminTabEntry> get() = tabs.toList()

    fun registerRoot(page: RootPage): () -> Unit {
        if (roots.any { it.id == page.id }) throw IllegalStateException("页面 ${page.id} 已注册")
        roots.add(page)
        roots.sortBy { it.order }
        return { roots.removeAll { it.id == page.id } }
    }

    fun registerAdminTab(tab: AdminTabEntry): () -> Unit {
        if (tabs.any { it.id == tab.id }) throw IllegalStateException("后台 Tab ${tab.id} 已注册")
        tabs.add(tab)
        tabs.sortBy { it.order }
        return { tabs.removeAll { it.id == tab.id } }
    }
}