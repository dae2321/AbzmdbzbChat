package com.abzmdbzb.chat.core.plugin

import com.abzmdbzb.chat.core.net.HttpRequest
import com.abzmdbzb.chat.core.net.HttpTransport
import com.abzmdbzb.chat.core.store.sha256Hex
import kotlinx.serialization.json.Json

private val marketJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

class PluginMarketplace(private val transport: HttpTransport) {
    suspend fun fetchIndex(indexUrl: String): Result<PluginMarketIndex> = runCatching {
        val url = indexUrl.trim().ifBlank { com.abzmdbzb.chat.DEFAULT_PLUGIN_MARKET_URL }
        val res = transport.execute(
            HttpRequest(
                url = url,
                method = "GET",
                headers = mapOf(
                    "Accept" to "application/json",
                    "User-Agent" to "AbzmdbzbAI/${com.abzmdbzb.chat.APP_VERSION_NAME}",
                ),
            )
        )
        if (!res.isSuccessful) error("插件市场返回 HTTP ${res.code}")
        marketJson.decodeFromString(PluginMarketIndex.serializer(), res.body)
    }

    suspend fun downloadPackage(entry: PluginMarketEntry): Result<String> = runCatching {
        val res = transport.execute(
            HttpRequest(
                url = entry.packageUrl,
                method = "GET",
                headers = mapOf(
                    "Accept" to "application/json, text/plain, */*",
                    "User-Agent" to "AbzmdbzbAI/${com.abzmdbzb.chat.APP_VERSION_NAME}",
                ),
            )
        )
        if (!res.isSuccessful) error("下载插件包失败：HTTP ${res.code}")
        val expected = entry.sha256.trim().lowercase()
        if (expected.isNotEmpty()) {
            val actual = sha256Hex(res.body.toByteArray(Charsets.UTF_8)).lowercase()
            if (actual != expected) error("插件包校验失败：SHA-256 不匹配（可能被篡改）")
        }
        res.body
    }
}