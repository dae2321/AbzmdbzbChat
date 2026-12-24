package com.abzmdbzb.chat.core.store

import com.abzmdbzb.chat.core.model.GatewayConfig
import com.abzmdbzb.chat.model.ConversationStoreData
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

class ConversationStore(private val dir: String = platformDataDir()) {
    private val path = "$dir/conversations.json"

    fun load(): ConversationStoreData {
        val text = readTextFile(path) ?: return ConversationStoreData()
        return runCatching { storeJson.decodeFromString<ConversationStoreData>(text) }
            .getOrElse { ConversationStoreData() }
    }

    fun save(data: ConversationStoreData) {
        runCatching { writeTextFile(path, storeJson.encodeToString(data)) }
    }
}