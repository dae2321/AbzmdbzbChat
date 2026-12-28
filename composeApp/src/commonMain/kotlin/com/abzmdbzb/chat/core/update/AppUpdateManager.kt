package com.abzmdbzb.chat.core.update

import com.abzmdbzb.chat.APP_GITHUB_REPO
import com.abzmdbzb.chat.APP_VERSION_NAME
import com.abzmdbzb.chat.compareAppVersions
import com.abzmdbzb.chat.core.net.HttpRequest
import com.abzmdbzb.chat.core.net.HttpTransport
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class UpdateAsset(
    @SerialName("name") val name: String = "",
    @SerialName("browser_download_url") val downloadUrl: String = "",
    @SerialName("size") val size: Long = 0L,
)

@Serializable
data class GitHubRelease(
    @SerialName("tag_name") val tagName: String = "",
    @SerialName("name") val name: String = "",
    @SerialName("body") val body: String = "",
    @SerialName("html_url") val htmlUrl: String = "",
    @SerialName("published_at") val publishedAt: String = "",
    @SerialName("draft") val draft: Boolean = false,
    @SerialName("prerelease") val prerelease: Boolean = false,
    @SerialName("assets") val assets: List<UpdateAsset> = emptyList(),
)

data class AppUpdateInfo(
    val version: String,
    val title: String,
    val notes: String,
    val htmlUrl: String,
    val publishedAt: String,
    val assets: List<UpdateAsset>,
)

private val updateJson = Json { ignoreUnknownKeys = true; isLenient = true }

class AppUpdateManager(private val transport: HttpTransport) {
    suspend fun checkLatest(): Result<AppUpdateInfo?> = runCatching {
        val res = transport.execute(
            HttpRequest(
                url = "https://api.github.com/repos/$APP_GITHUB_REPO/releases/latest",
                method = "GET",
                headers = mapOf(
                    "Accept" to "application/vnd.github+json",
                    "User-Agent" to "YunRuan/$APP_VERSION_NAME",
                    "X-GitHub-Api-Version" to "2022-11-28",
                ),
            )
        )
        if (!res.isSuccessful) {
            if (res.code == 404) return@runCatching null
            error("检查更新失败：HTTP ${res.code}")
        }
        parseLatestRelease(res.body, APP_VERSION_NAME)
    }

    suspend fun download(info: AppUpdateInfo, destDir: String, platform: String, installed: Boolean = false): Result<String> = runCatching {
        val asset = pickAsset(info.assets, platform, installed) ?: error("该版本没有适用于当前平台的安装包")
        val safeName = asset.name.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "update.bin" }
        val path = destDir.trimEnd('/', '\\') + "/" + safeName
        transport.download(
            HttpRequest(
                url = asset.downloadUrl,
                method = "GET",
                headers = mapOf("User-Agent" to "YunRuan/$APP_VERSION_NAME"),
                readTimeoutMs = 600_000,
            ),
            path,
        )
        path
    }

    companion object {
        internal fun parseLatestRelease(body: String, currentVersion: String): AppUpdateInfo? {
            val rel = updateJson.decodeFromString(GitHubRelease.serializer(), body)
            if (rel.draft || rel.prerelease) return null
            val version = rel.tagName.trim().removePrefix("v").removePrefix("V")
            if (version.isBlank() || compareAppVersions(version, currentVersion) <= 0) return null
            return AppUpdateInfo(
                version = version,
                title = rel.name.ifBlank { "v$version" },
                notes = rel.body.trim(),
                htmlUrl = rel.htmlUrl,
                publishedAt = rel.publishedAt,
                assets = rel.assets,
            )
        }

        /**
         * 选择下载资产：Windows 安装版（安装包安装）优先下载安装包，免安装版优先下载 ZIP 便捷版，
         * 避免安装版用户被更新成免安装版。
         */
        fun pickAsset(assets: List<UpdateAsset>, platform: String, installed: Boolean = false): UpdateAsset? {
            val p = platform.lowercase()
            val ordered = when {
                p == "android" -> listOf(".apk")
                p == "windows" -> if (installed) listOf(".exe", ".msi", ".zip") else listOf(".zip", ".exe", ".msi")
                p == "macos" -> listOf(".dmg", ".zip")
                else -> listOf(".tar.gz", ".zip")
            }
            for (ext in ordered) {
                assets.firstOrNull { it.name.endsWith(ext, ignoreCase = true) && it.downloadUrl.isNotBlank() }?.let { return it }
            }
            return null
        }
    }
}