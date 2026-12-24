package com.abzmdbzb.chat.core.plugin

import com.abzmdbzb.chat.core.model.AppSettings
import com.abzmdbzb.chat.core.model.GatewayConfig
import com.abzmdbzb.chat.core.store.deleteDirectoryRecursively
import com.abzmdbzb.chat.core.store.deleteFile
import com.abzmdbzb.chat.core.store.fileExists
import com.abzmdbzb.chat.core.store.httpRequestSync
import com.abzmdbzb.chat.core.store.listDirectory
import com.abzmdbzb.chat.core.store.nowMillis
import com.abzmdbzb.chat.core.store.openExternalUrl
import com.abzmdbzb.chat.core.store.platformDataDir
import com.abzmdbzb.chat.core.store.readTextFile
import com.abzmdbzb.chat.core.store.runShellCommand
import com.abzmdbzb.chat.core.store.writeTextFile
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

@Serializable
data class ExternalPluginManifest(
    val id: String,
    val name: String,
    val version: String = "1.0.0",
    val description: String = "",
    val author: String = "",
    val entry: String = "index.js",
    /** 完全权限模型：默认 ["*"]，表示可以读写配置、文件、网络与系统命令。 */
    val permissions: List<String> = listOf("*"),
    /** 空表示全平台；可选 android / desktop / windows / linux / macos。 */
    val platforms: List<String> = emptyList(),
    val homepage: String = "",
    val minAppVersion: String = "1.0.0",
)

/** .abzplugin 包就是单个 UTF-8 JSON 文件：{manifest, files}。 */
@Serializable
data class ExternalPluginPackage(
    val manifest: ExternalPluginManifest,
    val files: Map<String, String> = emptyMap(),
)

@Serializable
data class PluginMarketEntry(
    val id: String,
    val name: String,
    val version: String,
    val description: String = "",
    val author: String = "",
    val packageUrl: String,
    val sha256: String = "",
    val homepage: String = "",
    val tags: List<String> = emptyList(),
    val platforms: List<String> = emptyList(),
    val permissions: List<String> = listOf("*"),
)

@Serializable
data class PluginMarketIndex(
    val schema: Int = 1,
    val updatedAt: String = "",
    val plugins: List<PluginMarketEntry> = emptyList(),
)

@Serializable
data class InstalledExternalPlugin(
    val manifest: ExternalPluginManifest,
    val enabled: Boolean = true,
    val config: JsonObject = buildJsonObject {},
    val source: String = "marketplace",
    val packageUrl: String = "",
    val installedAt: Long = 0L,
)

data class ExternalPluginAction(
    val id: String,
    val label: String,
)

data class ExternalPluginInfo(
    val manifest: ExternalPluginManifest,
    val enabled: Boolean,
    val running: Boolean,
    val error: String?,
    val actions: List<ExternalPluginAction>,
    val source: String,
    val packageUrl: String,
    val config: JsonObject,
    val installedAt: Long,
    val lastLog: String?,
)

/** 插件可以操作宿主的最小桥接接口，由 AppController 实现。 */
interface ExternalPluginHostBridge {
    val platform: String
    val appVersion: String
    fun currentConfigJson(): String
    fun applyConfigJson(json: String): Boolean
    fun notify(message: String)
    fun openSettings(tab: String)
    fun requestCheckUpdate()
    fun requestInstallUpdate()
}

private val externalJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    prettyPrint = true
}

/**
 * Kotlin 侧暴露给 Rhino 的宿主对象（__host）。
 * 所有方法都使用 String/Boolean，避免 JS 与 Kotlin 集合类型转换问题。
 */
class KotlinPluginHost(
    private val manager: ExternalPluginManager,
    private val pluginId: String,
) {
    fun log(message: String) = manager.appendLog(pluginId, message)
    fun notify(message: String) = manager.bridge.notify(message)
    fun appVersion(): String = manager.bridge.appVersion
    fun platform(): String = manager.bridge.platform
    fun dataDir(): String = manager.pluginDataDir(pluginId)

    fun registerAction(id: String, label: String) = manager.registerAction(pluginId, id, label)

    fun getConfig(): String = manager.pluginConfigJson(pluginId)
    fun setConfig(json: String): Boolean = manager.updatePluginConfigJson(pluginId, json)

    fun getAppConfig(): String = manager.bridge.currentConfigJson()
    fun setAppConfig(json: String): Boolean = manager.applyHostConfig(json)
    fun getSetting(key: String): String = manager.getSettingValueJson(key)
    fun patchSetting(key: String, valueJson: String): Boolean = manager.patchSettingValue(key, valueJson)

    fun setTheme(mode: String): Boolean {
        if (mode !in setOf("dark", "light", "system")) return false
        return patchSetting("themeMode", JsonPrimitive(mode).toString())
    }

    fun openSettings(tab: String) = manager.bridge.openSettings(tab)
    fun openUrl(url: String): Boolean = openExternalUrl(url)
    fun checkUpdate() = manager.bridge.requestCheckUpdate()
    fun installUpdate() = manager.bridge.requestInstallUpdate()

    fun storageGet(key: String): String? = manager.storageGet(pluginId, key)
    fun storageSet(key: String, value: String) = manager.storageSet(pluginId, key, value)
    fun storageRemove(key: String) = manager.storageRemove(pluginId, key)

    fun httpRequest(method: String, url: String, headersJson: String, body: String?): String =
        httpRequestSync(method, url, headersJson, body)

    fun exec(command: String): String = runShellCommand(command)

    fun readFile(path: String): String? = readTextFile(path)
    fun writeFile(path: String, content: String): Boolean = runCatching { writeTextFile(path, content) }.isSuccess
    fun deleteFile(path: String): Boolean = runCatching { com.abzmdbzb.chat.core.store.deleteFile(path) }.getOrDefault(false)
    fun listDir(path: String): String {
        val rows = listDirectory(path).map { entry ->
            buildJsonObject {
                put("name", entry.name)
                put("path", entry.path)
                put("isDirectory", entry.isDirectory)
            }
        }
        return externalJson.encodeToString(
            kotlinx.serialization.builtins.ListSerializer(JsonObject.serializer()), rows,
        )
    }
}

class ExternalPluginManager(
    val bridge: ExternalPluginHostBridge,
    private val storePath: String = platformDataDir().trimEnd('/', '\\') + "/external_plugins.json",
    private val rootDir: String = platformDataDir().trimEnd('/', '\\') + "/plugins",
) {
    private class RunningPlugin(
        val engine: JsEngine,
        var actions: List<ExternalPluginAction> = emptyList(),
    )

    private var records: List<InstalledExternalPlugin> = emptyList()
    private val running = LinkedHashMap<String, RunningPlugin>()
    private val errors = HashMap<String, String>()
    private val logs = LinkedHashMap<String, String>()
    private val actionRegistrations = ArrayList<ExternalPluginAction>()
    private var activePluginId: String? = null
    private var hookDepth = 0
    private var hostMutationDepth = 0
    private val executingPlugins = HashSet<String>()
    private val pendingReload = HashSet<String>()

    var onChanged: (() -> Unit)? = null

    internal fun isMutatingHost(): Boolean = hostMutationDepth > 0

    init {
        load()
    }

    private fun load() {
        records = try {
            if (!fileExists(storePath)) emptyList()
            else externalJson.decodeFromString(ListSerializer(InstalledExternalPlugin.serializer()), readTextFile(storePath).orEmpty())
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun save() {
        runCatching {
            writeTextFile(storePath, externalJson.encodeToString(ListSerializer(InstalledExternalPlugin.serializer()), records))
        }
    }

    fun startAll() {
        for (record in records) {
            if (record.enabled) startPlugin(record)
        }
        dispatch("app:ready", buildJsonObject {
            put("version", bridge.appVersion)
            put("platform", bridge.platform)
        }.toString())
        onChanged?.invoke()
    }

    fun shutdown() {
        for (id in running.keys.toList()) stopPlugin(id)
    }

    fun infos(): List<ExternalPluginInfo> = records.map { record ->
        val r = running[record.manifest.id]
        ExternalPluginInfo(
            manifest = record.manifest,
            enabled = record.enabled,
            running = r != null && errors[record.manifest.id] == null,
            error = errors[record.manifest.id],
            actions = r?.actions ?: emptyList(),
            source = record.source,
            packageUrl = record.packageUrl,
            config = record.config,
            installedAt = record.installedAt,
            lastLog = logs[record.manifest.id],
        )
    }

    fun installedIds(): Set<String> = records.map { it.manifest.id }.toSet()

    fun recordOf(id: String): InstalledExternalPlugin? = records.firstOrNull { it.manifest.id == id }

    internal fun appendLog(pluginId: String, message: String) {
        logs[pluginId] = message.take(600)
    }

    internal fun registerAction(pluginId: String, id: String, label: String) {
        if (activePluginId != pluginId) return
        if (actionRegistrations.none { it.id == id }) {
            actionRegistrations.add(ExternalPluginAction(id = id, label = label.ifBlank { id }))
        }
    }

    private fun safeId(id: String): String = id.replace(Regex("[^A-Za-z0-9._-]"), "_")
    private fun pluginDir(id: String): String = rootDir.trimEnd('/', '\\') + "/installed/" + safeId(id)
    private fun dataDir(id: String): String = rootDir.trimEnd('/', '\\') + "/data/" + safeId(id)
    internal fun pluginDataDir(id: String): String = dataDir(id)

    private fun startPlugin(record: InstalledExternalPlugin) {
        val id = record.manifest.id
        stopPlugin(id)
        errors.remove(id)
        try {
            val entryPath = entryFile(record.manifest)
            if (!fileExists(entryPath)) error("插件入口文件不存在：${record.manifest.entry}")
            val code = readTextFile(entryPath)?.takeIf { it.isNotBlank() } ?: error("插件入口文件为空")
            val engine = createJsEngine()
            val host = KotlinPluginHost(this, id)
            actionRegistrations.clear()
            activePluginId = id
            try {
                engine.eval(PLUGIN_JS_PRELUDE)
                engine.eval(code, mapOf("__host" to host))
            } finally {
                activePluginId = null
            }
            running[id] = RunningPlugin(engine, actionRegistrations.toList())
        } catch (t: Throwable) {
            errors[id] = t.message ?: t::class.simpleName ?: "插件启动失败"
        }
    }

    private fun stopPlugin(id: String) {
        running.remove(id)?.engine?.let { runCatching { it.close() } }
    }

    private fun entryFile(manifest: ExternalPluginManifest): String {
        val rel = manifest.entry.replace('\\', '/').trimStart('/')
        return pluginDir(manifest.id).trimEnd('/', '\\') + "/" + rel
    }

    internal fun pluginConfigJson(id: String): String =
        recordOf(id)?.config?.toString() ?: "{}"

    internal fun updatePluginConfigJson(id: String, json: String): Boolean {
        val obj = runCatching { externalJson.parseToJsonElement(json) as? JsonObject }.getOrNull() ?: return false
        return updatePluginConfig(id, obj).isSuccess
    }

    fun updatePluginConfig(id: String, config: JsonObject): Result<Unit> {
        val record = recordOf(id) ?: return Result.failure(IllegalArgumentException("插件不存在"))
        records = records.map { if (it.manifest.id == id) it.copy(config = config) else it }
        save()
        if (record.enabled && id !in executingPlugins) startPlugin(record.copy(config = config))
        if (record.enabled && id in executingPlugins) pendingReload.add(id)
        onChanged?.invoke()
        return if (errors[id] == null) Result.success(Unit)
        else Result.failure(IllegalStateException(errors[id] ?: "插件启动失败"))
    }

    fun setEnabled(id: String, enabled: Boolean) {
        val record = recordOf(id) ?: return
        if (record.enabled == enabled) return
        records = records.map { if (it.manifest.id == id) it.copy(enabled = enabled) else it }
        save()
        if (enabled) startPlugin(record.copy(enabled = true)) else {
            stopPlugin(id)
            errors.remove(id)
        }
        onChanged?.invoke()
    }

    fun reload(id: String) {
        val record = recordOf(id) ?: return
        if (record.enabled) startPlugin(record)
        onChanged?.invoke()
    }

    fun uninstall(id: String): Boolean {
        val record = recordOf(id) ?: return false
        stopPlugin(id)
        deleteDirectoryRecursively(pluginDir(id))
        deleteDirectoryRecursively(dataDir(id))
        records = records.filterNot { it.manifest.id == id }
        errors.remove(id)
        logs.remove(id)
        save()
        onChanged?.invoke()
        return true
    }

    fun installPackageJson(text: String, source: String = "marketplace", packageUrl: String = ""): Result<ExternalPluginManifest> {
        val pkg = runCatching {
            externalJson.decodeFromString(ExternalPluginPackage.serializer(), text)
        }.getOrElse { return Result.failure(IllegalArgumentException("插件包不是合法的 .abzplugin JSON：${it.message}")) }
        return installPackage(pkg, source, packageUrl)
    }

    fun installPackage(pkg: ExternalPluginPackage, source: String = "marketplace", packageUrl: String = ""): Result<ExternalPluginManifest> {
        val manifest = pkg.manifest
        if (!isValidPluginId(manifest.id)) return Result.failure(IllegalArgumentException("插件 ID 只能包含字母、数字、点、下划线和短横线"))
        if (manifest.name.isBlank()) return Result.failure(IllegalArgumentException("插件缺少名称"))
        if (!supportsCurrentPlatform(manifest)) {
            return Result.failure(IllegalArgumentException("该插件不支持当前平台 ${bridge.platform}"))
        }
        val entry = manifest.entry.replace('\\', '/')
        if (entry.isBlank() || entry.startsWith("/") || entry.contains("..")) {
            return Result.failure(IllegalArgumentException("插件入口路径不合法"))
        }
        if (pkg.files[entry].isNullOrBlank()) return Result.failure(IllegalArgumentException("插件包缺少入口文件 $entry"))
        for (key in pkg.files.keys) {
            val k = key.replace('\\', '/')
            if (k.startsWith("/") || k.contains("..")) return Result.failure(IllegalArgumentException("插件包包含不合法路径：$key"))
        }
        val existing = recordOf(manifest.id)
        stopPlugin(manifest.id)
        val dir = pluginDir(manifest.id)
        deleteDirectoryRecursively(dir)
        writeTextFile("$dir/manifest.json", externalJson.encodeToString(ExternalPluginManifest.serializer(), manifest))
        for ((path, content) in pkg.files) {
            writeTextFile("$dir/${path.replace('\\', '/').trimStart('/')}", content)
        }
        writeTextFile("$dir/package.json", externalJson.encodeToString(ExternalPluginPackage.serializer(), pkg))
        val record = InstalledExternalPlugin(
            manifest = manifest,
            enabled = existing?.enabled ?: true,
            config = existing?.config ?: buildJsonObject {},
            source = source,
            packageUrl = packageUrl,
            installedAt = existing?.installedAt ?: nowMillis(),
        )
        records = records.filterNot { it.manifest.id == manifest.id } + record
        save()
        if (record.enabled) startPlugin(record)
        onChanged?.invoke()
        val err = errors[manifest.id]
        return if (err == null) Result.success(manifest) else Result.failure(IllegalStateException(err))
    }

    private fun isValidPluginId(id: String): Boolean = id.length in 2..80 && Regex("[A-Za-z0-9][A-Za-z0-9._-]*").matches(id)

    fun supportsCurrentPlatform(manifest: ExternalPluginManifest): Boolean {
        if (manifest.platforms.isEmpty()) return true
        val p = bridge.platform.lowercase()
        return manifest.platforms.any {
            val x = it.lowercase()
            x == p || (x == "desktop" && p != "android") || (x == "windows" && p == "windows") ||
                (x == "linux" && p == "linux") || (x == "macos" && p == "macos")
        }
    }

    fun invokeAction(pluginId: String, actionId: String): Result<String> {
        val r = running[pluginId] ?: return Result.failure(IllegalStateException("插件未运行"))
        executingPlugins.add(pluginId)
        try {
            return runCatching { r.engine.callString("__abz_action", listOf(actionId, "{}")) ?: "" }
                .onFailure { errors[pluginId] = it.message ?: "动作执行失败" }
        } finally {
            executingPlugins.remove(pluginId)
            if (pendingReload.remove(pluginId)) {
                recordOf(pluginId)?.takeIf { it.enabled }?.let { startPlugin(it) }
                onChanged?.invoke()
            }
        }
    }

    /** 触发所有启用插件的 hook；返回更新后的 payload JSON。事件回调可同步修改宿主设置。 */
    fun dispatch(event: String, payloadJson: String): String {
        if (hookDepth > 2) return payloadJson
        hookDepth++
        var current = payloadJson
        try {
            for ((id, r) in running.toList()) {
                executingPlugins.add(id)
                try {
                    val out = r.engine.callString("__abz_dispatch", listOf(event, current))
                    if (!out.isNullOrBlank()) current = out
                } catch (t: Throwable) {
                    appendLog(id, "hook $event 失败：${t.message}")
                } finally {
                    executingPlugins.remove(id)
                }
            }
            if (pendingReload.isNotEmpty()) {
                val ids = pendingReload.toList()
                pendingReload.clear()
                for (id in ids) {
                    recordOf(id)?.takeIf { it.enabled }?.let { startPlugin(it) }
                }
            }
        } finally {
            hookDepth--
        }
        return current
    }

    internal fun applyHostConfig(json: String): Boolean {
        hostMutationDepth++
        return try {
            bridge.applyConfigJson(json)
        } finally {
            hostMutationDepth--
        }
    }

    // ---- 供 KotlinPluginHost 读取/修改宿主设置 ----

    internal fun getSettingValueJson(key: String): String {
        return try {
            val cfg = externalJson.parseToJsonElement(bridge.currentConfigJson()) as? JsonObject ?: return "null"
            val settings = cfg["settings"] as? JsonObject ?: return "null"
            settings[key]?.toString() ?: "null"
        } catch (_: Throwable) {
            "null"
        }
    }

    internal fun patchSettingValue(key: String, valueJson: String): Boolean {
        return try {
            val cfgObj = externalJson.parseToJsonElement(bridge.currentConfigJson()) as? JsonObject ?: return false
            val value = externalJson.parseToJsonElement(valueJson)
            val settingsObj = (cfgObj["settings"] as? JsonObject) ?: buildJsonObject {}
            val updatedSettings = JsonObject(settingsObj.toMutableMap().apply { put(key, value) })
            val updatedConfig = JsonObject(cfgObj.toMutableMap().apply { put("settings", updatedSettings) })
            // 校验能否解码为 AppSettings / GatewayConfig，防止插件写坏配置
            val parsed = externalJson.decodeFromJsonElement(GatewayConfig.serializer(), updatedConfig)
            externalJson.decodeFromJsonElement(AppSettings.serializer(), updatedSettings)
            applyHostConfig(externalJson.encodeToString(GatewayConfig.serializer(), parsed))
        } catch (_: Throwable) {
            false
        }
    }

    // ---- 插件私有存储（JSON 文件） ----

    private fun storageFile(pluginId: String, key: String): String {
        val safeKey = key.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80)
        return dataDir(pluginId).trimEnd('/', '\\') + "/storage_$safeKey.json"
    }

    internal fun storageGet(pluginId: String, key: String): String? = readTextFile(storageFile(pluginId, key))

    internal fun storageSet(pluginId: String, key: String, value: String) {
        writeTextFile(storageFile(pluginId, key), value)
    }

    internal fun storageRemove(pluginId: String, key: String) {
        deleteFile(storageFile(pluginId, key))
    }
}