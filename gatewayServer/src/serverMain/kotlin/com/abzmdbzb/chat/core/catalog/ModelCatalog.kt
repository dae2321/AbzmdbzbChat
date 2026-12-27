package com.abzmdbzb.chat.core.catalog

import com.abzmdbzb.chat.core.store.platformDataDir
import com.abzmdbzb.chat.core.store.readTextFile
import com.abzmdbzb.chat.core.store.writeTextFile
import kotlinx.serialization.json.Json

class ModelCatalog(
    dir: String = platformDataDir(),
) {
    private val path = "$dir/models_cache.json"
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
    private val cache: MutableMap<String, List<String>> = load()

    private fun load(): MutableMap<String, List<String>> {
        val text = readTextFile(path) ?: return LinkedHashMap()
        return runCatching {
            json.decodeFromString<Map<String, List<String>>>(text).toMutableMap()
        }.getOrElse { LinkedHashMap() }
    }

    private fun persist() {
        runCatching { writeTextFile(path, json.encodeToString(cache.toMap())) }
    }

    fun modelsFor(providerId: String): List<String> = cache[providerId] ?: emptyList()

    fun allCached(): Map<String, List<String>> = cache.toMap()

    fun saveModels(providerId: String, models: List<String>) {
        cache[providerId] = models.distinct()
        persist()
    }

    fun clearProvider(providerId: String) {
        cache.remove(providerId)
        persist()
    }
}
