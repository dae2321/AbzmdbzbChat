package com.abzmdbzb.chat.core.plugin

import com.abzmdbzb.chat.core.kernel.ConfigValidationException
import com.abzmdbzb.chat.core.kernel.Fiber
import com.abzmdbzb.chat.core.kernel.FiberState
import com.abzmdbzb.chat.core.kernel.Kernel
import com.abzmdbzb.chat.core.kernel.Plugin
import com.abzmdbzb.chat.core.store.platformDataDir
import com.abzmdbzb.chat.core.store.readTextFile
import com.abzmdbzb.chat.core.store.writeTextFile
import com.abzmdbzb.chat.core.tools.ToolRegistry
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject

/** 插件配置行（对应 dsh 的 cordis.patch.yml 里的一行插件） */
@Serializable
data class PluginRow(
    val id: String,
    val plugin: String,
    val enabled: Boolean = true,
    val config: JsonObject = buildJsonObject {},
)

data class PluginInfo(
    val row: PluginRow,
    val state: FiberState?,
    val error: String?,
    val inject: List<String>,
    val provides: List<String>,
    val effectCount: Int,
)

private val pluginJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    prettyPrint = true
}

class PluginRowStore(private val filePath: String? = null) {
    private fun path(): String = filePath ?: (platformDataDir() + "/plugins.json")

    fun load(): List<PluginRow> {
        val p = path()
        if (!com.abzmdbzb.chat.core.store.fileExists(p)) return emptyList()
        return try {
            val text = readTextFile(p)
            if (text.isNullOrBlank()) emptyList()
            else pluginJson.decodeFromString(ListSerializer(PluginRow.serializer()), text)
        } catch (t: Throwable) {
            emptyList()
        }
    }

    fun save(rows: List<PluginRow>) {
        try {
            writeTextFile(path(), pluginJson.encodeToString(ListSerializer(PluginRow.serializer()), rows))
        } catch (_: Throwable) {
        }
    }
}

/**
 * 插件宿主：读取/保存 plugins.json，把每个启用的插件行挂载到 [Kernel]。
 * 行顺序不承载加载语义 —— 激活由 inject 的服务可用性驱动（与 Cordis 一致）。
 */
class PluginManager(
    plugins: List<Plugin>,
    private val store: PluginRowStore = PluginRowStore(),
) {
    private val mutableRegistry = LinkedHashMap<String, Plugin>(plugins.associateBy { it.name })
    val registry: Map<String, Plugin> get() = mutableRegistry
    val kernel = Kernel()
    private val fibers = HashMap<String, Fiber>()

    var rows: List<PluginRow> = emptyList()
        private set

    var onChanged: (() -> Unit)? = null

    init {
        val merged = ArrayList<PluginRow>()
        for (r in store.load()) {
            if (registry.containsKey(r.plugin) && merged.none { it.id == r.id }) merged.add(r)
        }
        for (p in plugins) {
            if (merged.none { it.plugin == p.name }) {
                merged.add(PluginRow(id = p.name, plugin = p.name))
            }
        }
        rows = merged
        store.save(rows)
        kernel.onChange = { onChanged?.invoke() }
        for (row in rows) {
            if (row.enabled) startRow(row)
        }
    }

    private fun startRow(row: PluginRow) {
        val plugin = registry[row.plugin] ?: return
        fibers[row.id] = kernel.load(plugin, row.config, parentCtx = kernel.root, fiberId = row.id)
    }

    fun infos(): List<PluginInfo> = rows.map { row ->
        val plugin = registry[row.plugin]
        val fiber = fibers[row.id]
        PluginInfo(
            row = row,
            state = fiber?.state,
            error = fiber?.error?.let { it.message ?: it::class.simpleName ?: "启动失败" },
            inject = plugin?.inject ?: emptyList(),
            provides = plugin?.provides ?: emptyList(),
            effectCount = fiber?.effectLabels()?.size ?: 0,
        )
    }

    /** 注册运行时插件（例如桌面壳注入的服务），已存在同名插件时忽略。 */
    fun register(plugin: Plugin) {
        if (mutableRegistry.containsKey(plugin.name)) return
        mutableRegistry[plugin.name] = plugin
        val row = PluginRow(id = plugin.name, plugin = plugin.name)
        rows = rows + row
        store.save(rows)
        startRow(row)
        onChanged?.invoke()
    }

    fun setEnabled(rowId: String, enabled: Boolean) {
        val row = rows.firstOrNull { it.id == rowId } ?: return
        if (row.enabled == enabled) return
        rows = rows.map { if (it.id == rowId) it.copy(enabled = enabled) else it }
        store.save(rows)
        if (enabled) {
            startRow(row.copy(enabled = true))
        } else {
            fibers.remove(rowId)?.let { kernel.disposeFiber(it) }
        }
        onChanged?.invoke()
    }

    /** 用当前配置重启插件；配置校验失败返回 failure，插件保持原状态 */
    fun restart(rowId: String): Result<Unit> {
        val row = rows.firstOrNull { it.id == rowId } ?: return Result.failure(IllegalArgumentException("未知插件行 $rowId"))
        val fiber = fibers[rowId] ?: return Result.success(Unit)
        return try {
            kernel.updateConfig(fiber, row.config)
            Result.success(Unit)
        } catch (e: ConfigValidationException) {
            Result.failure(e)
        }
    }

    /** 更新配置并热重载（校验不通过不改动） */
    fun updateConfig(rowId: String, newConfig: JsonObject): Result<Unit> {
        val row = rows.firstOrNull { it.id == rowId } ?: return Result.failure(IllegalArgumentException("未知插件行 $rowId"))
        val plugin = registry[row.plugin] ?: return Result.failure(IllegalArgumentException("插件 ${row.plugin} 不存在"))
        return try {
            plugin.schema.validate(newConfig)
            val fiber = fibers[rowId]
            if (fiber != null) kernel.updateConfig(fiber, newConfig)
            rows = rows.map { if (it.id == rowId) it.copy(config = newConfig) else it }
            store.save(rows)
            onChanged?.invoke()
            Result.success(Unit)
        } catch (e: ConfigValidationException) {
            Result.failure(e)
        }
    }

    fun stateOf(rowId: String): FiberState? = fibers[rowId]?.state

    fun errorOf(rowId: String): String? = fibers[rowId]?.error?.let { it.message ?: it::class.simpleName }

    fun serviceNames(): List<String> = kernel.serviceNames()

    // 常用服务的类型化读取（软依赖：未启用时为 null）
    val storage: StorageService? get() = kernel.root.get("storage") as? StorageService
    val toolRegistry: ToolRegistry? get() = kernel.root.get("tools") as? ToolRegistry
}