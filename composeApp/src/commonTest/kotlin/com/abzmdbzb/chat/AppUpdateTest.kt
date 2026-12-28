package com.abzmdbzb.chat

import com.abzmdbzb.chat.core.update.AppUpdateManager
import com.abzmdbzb.chat.core.update.UpdateAsset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AppUpdateTest {
    @Test
    fun versionCompareHandlesVPrefixAndParts() {
        assertTrue(compareAppVersions("1.3.0", "1.2.2") > 0)
        assertTrue(compareAppVersions("v1.4", "1.3.9") > 0)
        assertEquals(0, compareAppVersions("1.3.0", "1.3"))
        assertTrue(compareAppVersions("1.3.0", "1.3.1") < 0)
    }

    @Test
    fun parsesNewerReleaseAndSelectsPlatformAsset() {
        val body = """
            {
              "tag_name": "v1.4.0",
              "name": "Abzmdbzb AI 1.4.0",
              "body": "新增功能",
              "html_url": "https://github.com/dae2321/AbzmdbzbChat/releases/tag/v1.4.0",
              "published_at": "2026-12-30T00:00:00Z",
              "draft": false,
              "prerelease": false,
              "assets": [
                {"name": "AbzmdbzbAI-1.4.0-android-debug.apk", "browser_download_url": "https://example.com/a.apk", "size": 100},
                {"name": "AbzmdbzbAI-1.4.0-windows-x64.zip", "browser_download_url": "https://example.com/a.zip", "size": 200}
              ]
            }
        """.trimIndent()
        val info = AppUpdateManager.parseLatestRelease(body, "1.3.0")
        assertNotNull(info)
        assertEquals("1.4.0", info.version)
        assertEquals(
            "https://example.com/a.apk",
            AppUpdateManager.pickAsset(info.assets, "android")?.downloadUrl,
        )
        assertEquals(
            "https://example.com/a.zip",
            AppUpdateManager.pickAsset(info.assets, "windows")?.downloadUrl,
        )
        assertNull(AppUpdateManager.pickAsset(emptyList(), "macos"))
    }

    @Test
    fun windowsInstalledAndPortablePickMatchingPackage() {
        val assets = listOf(
            UpdateAsset("YunRuan-1.7.0-windows-x64.zip", "https://example.com/a.zip", 300),
            UpdateAsset("YunRuan-1.7.0-windows-x64-setup.exe", "https://example.com/a-setup.exe", 400),
            UpdateAsset("YunRuan-1.7.0-windows-x64.msi", "https://example.com/a.msi", 350),
        )
        // 安装版必须继续下载安装包，不能下载成 ZIP 便捷版
        assertEquals("https://example.com/a-setup.exe", AppUpdateManager.pickAsset(assets, "windows", installed = true)?.downloadUrl)
        assertEquals("https://example.com/a.msi", AppUpdateManager.pickAsset(assets.filter { !it.name.endsWith(".exe") }, "windows", installed = true)?.downloadUrl)
        // 免安装版优先下载 ZIP 便捷版
        assertEquals("https://example.com/a.zip", AppUpdateManager.pickAsset(assets, "windows", installed = false)?.downloadUrl)
    }

    @Test
    fun ignoresCurrentAndPrerelease() {
        val current = """{"tag_name":"v1.3.0","draft":false,"prerelease":false,"assets":[]}"""
        assertNull(AppUpdateManager.parseLatestRelease(current, "1.3.0"))
        val pre = """{"tag_name":"v9.0.0","draft":false,"prerelease":true,"assets":[]}"""
        assertNull(AppUpdateManager.parseLatestRelease(pre, "1.3.0"))
        val draft = """{"tag_name":"v9.0.0","draft":true,"prerelease":false,"assets":[]}"""
        assertNull(AppUpdateManager.parseLatestRelease(draft, "1.3.0"))
    }
}