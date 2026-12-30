package com.abzmdbzb.chat.core.plugin

import com.abzmdbzb.chat.core.kernel.ConfigValidationException
import com.abzmdbzb.chat.core.kernel.ConfigSchema
import com.abzmdbzb.chat.core.kernel.FiberState
import com.abzmdbzb.chat.core.kernel.FunctionPlugin
import com.abzmdbzb.chat.core.store.deleteFile
import com.abzmdbzb.chat.core.store.nowMillis
import com.abzmdbzb.chat.core.store.platformDataDir
import com.abzmdbzb.chat.core.tools.Calculator
import com.abzmdbzb.chat.core.tools.ToolRegistry
import com.abzmdbzb.chat.ui.PageRegistry
import com.abzmdbzb.chat.ui.builtinUiPlugins
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class PluginManagerTest {
    private fun tempStore(): Pair<PluginRowStore, String> {
        val path = platformDataDir() + "/test_plugins_${nowMillis()}.json"
        deleteFile(path)
        return PluginRowStore(path) to path
    }

    @Test
    fun bootLoadsAllBuiltinPluginsInAnyOrder() {
        val (store, path) = tempStore()
        try {
            val manager = PluginManager(builtinCorePlugins() + builtinUiPlugins(), store)
            val infos = manager.infos()
            assertTrue(infos.isNotEmpty())
            for (info in infos) {
                assertEquals(FiberState.ACTIVE, info.state, "插件 ${info.row.id} 应处于 ACTIVE，实际 ${info.state} / ${info.error}")
            }
            val services = manager.serviceNames()
            for (expected in listOf("storage", "tools", "ui.pages")) {
                assertTrue(expected in services, "缺少服务 $expected")
            }
            val tools = manager.toolRegistry!!.list().map { it.name }
            val expectedTools = com.abzmdbzb.chat.core.tools.BuiltinTools.all.map { it.name } +
                com.abzmdbzb.chat.core.tools.platformToolDefs { "" }.map { it.name }
            assertEquals(expectedTools, tools)

            val pages = (manager.kernel.root.get("ui.pages") as PageRegistry).rootPages.map { it.id }
            assertEquals(listOf("chat", "settings"), pages)
            val adminTabs = (manager.kernel.root.get("ui.pages") as PageRegistry).adminTabs.map { it.id }
            assertEquals(emptyList(), adminTabs)
        } finally {
            deleteFile(path)
        }
    }

    @Test
    fun clientCorePluginsExcludeBuiltinGateway() {
        val (store, path) = tempStore()
        try {
            val removed = setOf("core.scheduler", "core.gateway", "core.http", "core.models")
            store.save(removed.map { PluginRow(it, it) } + PluginRow("tools.builtin", "tools.builtin", enabled = false))
            val manager = PluginManager(builtinCorePlugins() + builtinUiPlugins(), store)
            assertTrue(removed.none { it in manager.registry })
            assertTrue(removed.none { manager.stateOf(it) != null })
            assertTrue(manager.serviceNames().none { it in setOf("scheduler", "engine", "http", "models") })
            assertTrue(store.load().none { it.plugin in removed })
            assertFalse(store.load().single { it.plugin == "tools.builtin" }.enabled)
            val pages = (manager.kernel.root.get("ui.pages") as PageRegistry).rootPages.map { it.id }
            assertEquals(listOf("chat", "settings"), pages)
            assertEquals(FiberState.ACTIVE, manager.stateOf("core.tools"))
        } finally {
            deleteFile(path)
        }
    }

    @Test
    fun disableRegistryCascadesToToolsAndEnableRestores() {
        val (store, path) = tempStore()
        try {
            val manager = PluginManager(builtinCorePlugins() + builtinUiPlugins(), store)
            manager.setEnabled("core.tools", false)
            assertFalse(manager.rows.first { it.id == "core.tools" }.enabled)
            assertEquals(null, manager.stateOf("core.tools"))
            assertEquals(FiberState.INACTIVE, manager.stateOf("tools.builtin"))
            assertTrue("tools" !in manager.serviceNames())

            manager.setEnabled("core.tools", true)
            assertEquals(FiberState.ACTIVE, manager.stateOf("core.tools"))
            assertEquals(FiberState.ACTIVE, manager.stateOf("tools.builtin"))
            assertTrue("tools" in manager.serviceNames())
            assertNotNull(manager.toolRegistry?.get("calculator"))
        } finally {
            deleteFile(path)
        }
    }

    @Test
    fun disableToolsPluginRemovesToolsAndKeepsRegistry() {
        val (store, path) = tempStore()
        try {
            val manager = PluginManager(builtinCorePlugins() + builtinUiPlugins(), store)
            val expectedCount = com.abzmdbzb.chat.core.tools.BuiltinTools.all.size +
                com.abzmdbzb.chat.core.tools.platformToolDefs { "" }.size
            assertEquals(expectedCount, manager.toolRegistry!!.list().size)
            manager.setEnabled("tools.builtin", false)
            assertEquals(0, manager.toolRegistry!!.list().size)
            assertEquals(FiberState.ACTIVE, manager.stateOf("core.tools"))
            manager.setEnabled("tools.builtin", true)
            assertEquals(expectedCount, manager.toolRegistry!!.list().size)
        } finally {
            deleteFile(path)
        }
    }

    @Test
    fun persistedRowsSurviveRestartAndNewPluginsAreAppended() {
        val (store, path) = tempStore()
        try {
            val manager = PluginManager(builtinCorePlugins(), store)
            manager.setEnabled("tools.builtin", false)

            val manager2 = PluginManager(builtinCorePlugins(), store)
            val row = manager2.rows.first { it.id == "tools.builtin" }
            assertFalse(manager2.rows.first { it.id == "tools.builtin" }.enabled)
            assertEquals(null, manager2.stateOf("tools.builtin"))
            // 新插件自动追加默认启用
            val manager3 = PluginManager(builtinCorePlugins() + builtinUiPlugins(), store)
            assertTrue(manager3.rows.any { it.id == "ui.chat" && it.enabled })
        } finally {
            deleteFile(path)
        }
    }

    @Test
    fun configValidationRejectsBadUpdateAndKeepsRowUnchanged() {
        val (store, path) = tempStore()
        try {
            val schema = ConfigSchema(
                mapOf("limit" to com.abzmdbzb.chat.core.kernel.ConfigField.IntNum(min = 1, max = 5, default = 3))
            )
            var observed = 0
            val plugin = FunctionPlugin("cfg.test", schema = schema, provides = listOf("cfg")) { ctx, cfg ->
                observed = (cfg["limit"] as kotlinx.serialization.json.JsonPrimitive).content.toInt()
                ctx.provide("cfg", observed)
            }
            val manager = PluginManager(listOf(plugin), store)
            assertEquals(3, observed)

            val bad = manager.updateConfig("cfg.test", buildJsonObject { put("limit", 99) })
            assertTrue(bad.isFailure)
            assertTrue(bad.exceptionOrNull() is ConfigValidationException)
            assertEquals(3, observed)
            assertEquals(3, (manager.kernel.root.get("cfg") as Int))

            val good = manager.updateConfig("cfg.test", buildJsonObject { put("limit", 4) })
            assertTrue(good.isSuccess)
            assertEquals(4, observed)
            assertEquals(4, (manager.kernel.root.get("cfg") as Int))
        } finally {
            deleteFile(path)
        }
    }

    @Test
    fun calculatorEvaluatesExpressionsSafely() {
        assertEquals(7.0, Calculator.eval("1+2*3"))
        assertEquals(9.0, Calculator.eval("(1+2)*3"))
        assertEquals(-2.5, Calculator.eval("5 / -2"))
        assertEquals(14.0, Calculator.eval("2 * (3 + 4)"))
        assertTrue(runCatching { Calculator.eval("1/0") }.isFailure)
        assertTrue(runCatching { Calculator.eval("1+") }.isFailure)
        assertTrue(runCatching { Calculator.eval("2+abc") }.isFailure)
    }

    @Test
    fun builtinToolsExecuteThroughRegistry() {
        val registry = ToolRegistry()
        for (t in com.abzmdbzb.chat.core.tools.BuiltinTools.all) registry.register(t)
        assertNotNull(registry.get("calculator"))
        val ok = registry.execute("calculator", buildJsonObject { put("expression", "(6+4)*5") }).getOrThrow()
        assertEquals("(6+4)*5 = 50", ok)
        val time = registry.execute("current_time", buildJsonObject {}).getOrThrow()
        assertTrue(time.contains("当前时间戳"))
        assertTrue(registry.execute("calculator", buildJsonObject {}).isFailure)
        assertTrue(registry.execute("unknown", buildJsonObject {}).isFailure)
    }

    @Test
    fun desktopHostPluginRegistersAndUnregistersService() {
        val path = java.io.File(java.io.File(System.getProperty("java.io.tmpdir")), "abz-host-plugin-${System.nanoTime()}.json").absolutePath
        val store = PluginRowStore(path)
        val service = com.abzmdbzb.chat.core.plugin.DesktopHostService(
            platform = "windows", appVersion = "1.8.1", windowTitle = { "YunRuan" },
        )
        val manager = PluginManager(emptyList(), store)
        assertNull(manager.kernel.root.get(com.abzmdbzb.chat.core.plugin.DESKTOP_HOST_SERVICE))
        manager.register(com.abzmdbzb.chat.core.plugin.desktopHostPlugin(service))
        assertSame(service, manager.kernel.root.get(com.abzmdbzb.chat.core.plugin.DESKTOP_HOST_SERVICE))
        manager.setEnabled("ui.desktop.host", false)
        assertNull(manager.kernel.root.get(com.abzmdbzb.chat.core.plugin.DESKTOP_HOST_SERVICE))
        deleteFile(path)
    }
}
