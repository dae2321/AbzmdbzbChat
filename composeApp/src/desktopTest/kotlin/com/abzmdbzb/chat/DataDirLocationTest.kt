package com.abzmdbzb.chat

import com.abzmdbzb.chat.core.store.defaultWorkspaceDir
import com.abzmdbzb.chat.core.store.platformDataDir
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DataDirLocationTest {
    @Test
    fun platformDataDirFollowsInstallDirAndMigratesLegacyConfig() {
        val root = Files.createTempDirectory("yunruan-datadir-test").toFile()
        val oldHome = System.getProperty("user.home")
        val oldDataDir = System.getProperty("abzmdbzb.dataDir")
        val oldAppPath = System.getProperty("jpackage.app-path")
        try {
            val home = File(root, "home").apply { mkdirs() }
            val installDir = File(root, "app").apply { mkdirs() }
            val launcher = File(installDir, "YunRuan.exe").apply { writeText("") }
            val legacy = File(home, ".abzmdbzb-chat").apply { mkdirs() }
            File(legacy, "gateway_config.json").writeText("{\"settings\":{}}")
            File(legacy, "conversations.v2.json").writeText("{}")
            File(legacy, "updates").apply { mkdirs() }
            File(legacy, "updates/old.zip").writeText("cache")

            System.setProperty("user.home", home.absolutePath)
            System.clearProperty("abzmdbzb.dataDir")
            System.setProperty("jpackage.app-path", launcher.absolutePath)

            val dataDir = File(platformDataDir())
            assertEquals(File(installDir, "data").canonicalPath, dataDir.canonicalPath)
            assertTrue(File(dataDir, "gateway_config.json").isFile, "旧配置应迁移到安装目录 data")
            assertTrue(File(dataDir, "conversations.v2.json").isFile, "旧会话应迁移到安装目录 data")
            assertFalse(File(dataDir, "updates/old.zip").exists(), "更新缓存不应迁移")
            assertEquals(File(dataDir, "workspace").canonicalPath, File(defaultWorkspaceDir()).canonicalPath)
        } finally {
            restore("user.home", oldHome)
            restore("abzmdbzb.dataDir", oldDataDir)
            restore("jpackage.app-path", oldAppPath)
            root.deleteRecursively()
        }
    }

    private fun restore(key: String, value: String?) {
        if (value == null) System.clearProperty(key) else System.setProperty(key, value)
    }
}
