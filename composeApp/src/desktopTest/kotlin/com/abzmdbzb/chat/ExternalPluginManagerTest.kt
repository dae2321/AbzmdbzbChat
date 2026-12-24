package com.abzmdbzb.chat

import com.abzmdbzb.chat.core.model.GatewayConfig
import com.abzmdbzb.chat.core.plugin.ExternalPluginHostBridge
import com.abzmdbzb.chat.core.plugin.ExternalPluginManager
import com.abzmdbzb.chat.core.plugin.ExternalPluginManifest
import com.abzmdbzb.chat.core.plugin.ExternalPluginPackage
import kotlinx.serialization.json.Json
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ExternalPluginManagerTest {
    private class FakeBridge : ExternalPluginHostBridge {
        var config = GatewayConfig()
        var notified: String? = null
        var openedTab: String? = null
        override val platform: String = "windows"
        override val appVersion: String = APP_VERSION_NAME
        override fun currentConfigJson(): String = Json.encodeToString(GatewayConfig.serializer(), config)
        override fun applyConfigJson(json: String): Boolean {
            config = Json.decodeFromString(GatewayConfig.serializer(), json)
            return true
        }
        override fun notify(message: String) { notified = message }
        override fun openSettings(tab: String) { openedTab = tab }
        override fun requestCheckUpdate() {}
        override fun requestInstallUpdate() {}
    }

    @Test
    fun jsPluginCanHookChatModifyThemeUseStorageAndRunActions() {
        val root = File(System.getProperty("java.io.tmpdir"), "abzmdbzb-plugin-test-${System.nanoTime()}").apply { mkdirs() }
        try {
            val bridge = FakeBridge()
            val manager = ExternalPluginManager(
                bridge = bridge,
                storePath = File(root, "external_plugins.json").absolutePath,
                rootDir = File(root, "plugins").absolutePath,
            )
            val code = """
                abz.log("loaded");
                abz.on("chat:beforeSend", function (p) {
                    p.systemPrompt = (p.systemPrompt || "") + "|hooked";
                    return p;
                });
                abz.action("go", "执行动作", function () {
                    abz.app.setTheme("light");
                    abz.storage.set("count", 3);
                    abz.config.set({ concise: true });
                    abz.fs.write(abz.app.dataDir() + "/note.txt", "written by plugin");
                    abz.notify("插件动作执行");
                });
            """.trimIndent()
            val pkg = ExternalPluginPackage(
                manifest = ExternalPluginManifest(
                    id = "com.test.plugin",
                    name = "测试插件",
                    version = "1.0.0",
                    entry = "index.js",
                    author = "tester",
                ),
                files = mapOf("index.js" to code),
            )
            val installed = manager.installPackage(pkg, source = "test")
            assertTrue(installed.isSuccess, installed.exceptionOrNull()?.message)
            val info = manager.infos().single()
            assertTrue(info.running, info.error ?: "")
            assertEquals("执行动作", info.actions.single().label)

            val out = manager.dispatch("chat:beforeSend", """{"systemPrompt":"base","userText":"hi"}""")
            assertTrue(out.contains("base|hooked"), out)

            val actionResult = manager.invokeAction("com.test.plugin", "go")
            assertTrue(actionResult.isSuccess, actionResult.exceptionOrNull()?.message)
            assertEquals("light", bridge.config.settings.themeMode)
            assertEquals("插件动作执行", bridge.notified)
            assertEquals("3", manager.storageGet("com.test.plugin", "count"))
            assertTrue(File(root, "plugins/data/com.test.plugin/note.txt").readText().contains("written by plugin"))
            assertTrue(manager.recordOf("com.test.plugin")?.config?.get("concise").toString().contains("true"))
            val afterReload = manager.infos().single()
            assertTrue(afterReload.running && afterReload.error == null, afterReload.error ?: "")

            manager.setEnabled("com.test.plugin", false)
            val afterDisable = manager.dispatch("chat:beforeSend", """{"systemPrompt":"base"}""")
            assertEquals("""{"systemPrompt":"base"}""", afterDisable)

            assertTrue(manager.uninstall("com.test.plugin"))
            assertTrue(manager.infos().isEmpty())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun invalidPackageIsRejected() {
        val root = File(System.getProperty("java.io.tmpdir"), "abzmdbzb-plugin-test-${System.nanoTime()}").apply { mkdirs() }
        try {
            val manager = ExternalPluginManager(
                bridge = FakeBridge(),
                storePath = File(root, "external_plugins.json").absolutePath,
                rootDir = File(root, "plugins").absolutePath,
            )
            val bad = manager.installPackageJson("{ not json }")
            assertTrue(bad.isFailure)

            val traversal = manager.installPackage(
                ExternalPluginPackage(
                    manifest = ExternalPluginManifest(id = "com.test.bad", name = "bad", entry = "../evil.js"),
                    files = mapOf("../evil.js" to "x"),
                )
            )
            assertTrue(traversal.isFailure)
            assertNotNull(traversal.exceptionOrNull())
        } finally {
            root.deleteRecursively()
        }
    }
}