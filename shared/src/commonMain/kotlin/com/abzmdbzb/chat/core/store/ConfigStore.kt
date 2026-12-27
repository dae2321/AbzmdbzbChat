package com.abzmdbzb.chat.core.store

import com.abzmdbzb.chat.core.model.GatewayConfig
import kotlinx.serialization.json.Json

private val storeJson = Json {
    ignoreUnknownKeys = true
    prettyPrint = true
    encodeDefaults = true
}

class ConfigStore(private val dir: String = platformDataDir()) {
    private val path = "$dir/gateway_config.json"

    fun load(): GatewayConfig {
        val text = readTextFile(path) ?: return GatewayConfig()
        return runCatching { storeJson.decodeFromString<GatewayConfig>(text) }
            .getOrElse { GatewayConfig() }
    }

    fun save(config: GatewayConfig) {
        runCatching { writeTextFile(path, storeJson.encodeToString(config)) }
    }
}
