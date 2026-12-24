package com.abzmdbzb.chat.core.kernel

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/**
 * 参考 DeepSeek Harness（dsh）的 Cordis 微内核，做成 Kotlin 版精简实现：
 *
 * - 微内核只负责「插件的加载 / 卸载 / 依赖」：Context、Service、Fiber、effect、事件总线、配置校验；
 * - 所有 Agent 能力（存储、协议、调度、网关引擎、工具、页面）都是插件，通过 provide / inject 协作；
 * - 服务提供方卸载 → 依赖方级联卸载为 INACTIVE；新提供方出现后自动重新激活；
 * - apply 内创建的资源用 ctx.onDispose / ctx.effect 登记，卸载时逆序回收；
 * - 插件状态机：INACTIVE / LOADING / ACTIVE / ERROR / UNLOADING / DISPOSED。
 *
 * 约定：内核所有状态变更都发生在同一个线程（App 主线程或单测线程），不做内部加锁。
 */

class ConfigValidationException(message: String) : Exception(message)

// ---------------------------------------------------------------------------
// 配置校验（简化版 Schemastery）
// ---------------------------------------------------------------------------

sealed class ConfigField {
    data class Str(
        val default: String? = null,
        val required: Boolean = false,
        val nonEmpty: Boolean = false,
    ) : ConfigField()

    data class IntNum(
        val default: Int? = null,
        val min: Int? = null,
        val max: Int? = null,
        val required: Boolean = false,
    ) : ConfigField()

    data class Bool(val default: Boolean? = null, val required: Boolean = false) : ConfigField()

    data class Enum(val values: List<String>, val default: String? = null) : ConfigField()

    data class Obj(val schema: ConfigSchema, val default: JsonObject? = null) : ConfigField()

    /** 原样透传任意 JSON 值 */
    data object AnyVal : ConfigField()
}

class ConfigSchema(
    private val fields: Map<String, ConfigField> = emptyMap(),
    private val allowUnknown: Boolean = true,
) {
    fun validate(input: JsonObject): JsonObject {
        val errors = ArrayList<String>()
        val out = LinkedHashMap<String, JsonElement>()
        for ((key, field) in fields) {
            val el = input[key]
            val present = el != null && el !is JsonNull
            when (field) {
                is ConfigField.Str -> {
                    val v = if (!present) null else {
                        val p = el as? JsonPrimitive
                        if (p != null && p.isString) p.content else {
                            errors += "配置项 $key 必须是字符串"
                            null
                        }
                    }
                    val resolved = v ?: field.default
                    when {
                        resolved == null && field.required -> errors += "缺少必填配置项 $key"
                        resolved != null && field.nonEmpty && resolved.isBlank() ->
                            errors += "配置项 $key 不能为空"
                        resolved != null -> out[key] = JsonPrimitive(resolved)
                    }
                }

                is ConfigField.IntNum -> {
                    val v = if (!present) null else {
                        val p = el as? JsonPrimitive
                        val n = p?.takeIf { !it.isString }?.intOrNull
                        if (n == null) {
                            errors += "配置项 $key 必须是整数"
                            null
                        } else n
                    }
                    val resolved = v ?: field.default
                    when {
                        resolved == null && field.required -> errors += "缺少必填配置项 $key"
                        resolved != null && field.min != null && resolved < field.min ->
                            errors += "配置项 $key 不能小于 ${field.min}"
                        resolved != null && field.max != null && resolved > field.max ->
                            errors += "配置项 $key 不能大于 ${field.max}"
                        resolved != null -> out[key] = JsonPrimitive(resolved)
                    }
                }

                is ConfigField.Bool -> {
                    val v = if (!present) null else {
                        val p = el as? JsonPrimitive
                        val b = p?.takeIf { !it.isString }?.booleanOrNull
                        if (b == null) {
                            errors += "配置项 $key 必须是布尔值"
                            null
                        } else b
                    }
                    val resolved = v ?: field.default
                    when {
                        resolved == null && field.required -> errors += "缺少必填配置项 $key"
                        resolved != null -> out[key] = JsonPrimitive(resolved)
                    }
                }

                is ConfigField.Enum -> {
                    val v = if (!present) null else {
                        val p = el as? JsonPrimitive
                        val s = p?.takeIf { it.isString }?.content
                        if (s == null || s !in field.values) {
                            errors += "配置项 $key 必须是 ${field.values.joinToString("/")} 之一"
                            null
                        } else s
                    }
                    val resolved = v ?: field.default
                    if (resolved != null) out[key] = JsonPrimitive(resolved)
                    else if (!present) errors += "缺少必填配置项 $key"
                }

                is ConfigField.Obj -> {
                    val v = when {
                        !present -> field.default
                        el is JsonObject -> el
                        else -> {
                            errors += "配置项 $key 必须是对象"
                            null
                        }
                    }
                    if (v != null) {
                        try {
                            out[key] = field.schema.validate(v)
                        } catch (e: ConfigValidationException) {
                            errors += "$key: ${e.message}"
                        }
                    } else if (field.default == null) {
                        errors += "缺少必填配置项 $key"
                    }
                }

                ConfigField.AnyVal -> if (present) out[key] = el!!
            }
        }
        if (allowUnknown) {
            for (k in input.keys) {
                if (k !in fields) out[k] = input[k]!!
            }
        }
        if (errors.isNotEmpty()) throw ConfigValidationException(errors.joinToString("；"))
        return buildJsonObject {
            for ((k, v) in out) put(k, v)
        }
    }

    companion object {
        val any = ConfigSchema()
    }
}

// ---------------------------------------------------------------------------
// 插件定义
// ---------------------------------------------------------------------------

interface Plugin {
    val name: String
    /** 依赖的服务名；全部可用前插件保持 INACTIVE，服务注销时自动卸载 */
    val inject: List<String> get() = emptyList()
    /** 声明本插件提供的服务名（仅用于诊断展示，实际以 ctx.provide 为准） */
    val provides: List<String> get() = emptyList()
    val schema: ConfigSchema get() = ConfigSchema.any
    fun apply(ctx: Context, config: JsonObject)
}

class FunctionPlugin(
    override val name: String,
    override val inject: List<String> = emptyList(),
    override val provides: List<String> = emptyList(),
    override val schema: ConfigSchema = ConfigSchema.any,
    private val body: (Context, JsonObject) -> Unit,
) : Plugin {
    override fun apply(ctx: Context, config: JsonObject) = body(ctx, config)
}

enum class FiberState { INACTIVE, LOADING, ACTIVE, ERROR, UNLOADING, DISPOSED }

class EffectHandle internal constructor(
    val label: String,
    private val owner: Fiber,
    private val block: () -> Unit,
) {
    internal var disposed = false
        private set

    fun dispose() {
        if (disposed) return
        disposed = true
        owner.effects.remove(this)
        try {
            block()
        } catch (t: Throwable) {
            owner.kernel.reportError("effect[$label] 清理失败", t)
        }
    }
}

/** 一个插件实例的运行期记录（对应 Cordis 的 Fiber）。 */
class Fiber internal constructor(
    val id: String,
    val plugin: Plugin,
    internal val parent: Fiber?,
    internal var config: JsonObject,
    internal val kernel: Kernel,
) {
    var state: FiberState = FiberState.INACTIVE
        internal set

    var error: Throwable? = null
        internal set

    internal var activeCtx: Context? = null
    internal val effects = ArrayList<EffectHandle>()
    internal val children = ArrayList<Fiber>()

    val name: String get() = plugin.name

    internal fun addEffect(label: String, block: () -> Unit): EffectHandle {
        if (state == FiberState.DISPOSED || state == FiberState.UNLOADING) {
            throw IllegalStateException("插件 $id 正在卸载或已销毁，不能再登记资源")
        }
        val h = EffectHandle(label, this, block)
        effects.add(h)
        return h
    }

    internal fun disposeEffects() {
        val kids = children.toList()
        children.clear()
        for (k in kids.asReversed()) kernel.disposeFiberInternal(k)
        val list = effects.toList().asReversed()
        for (e in list) e.dispose()
    }

    /** 诊断：当前登记的资源标签（逆序即卸载顺序） */
    fun effectLabels(): List<String> = effects.map { it.label }

    fun dispose() {
        kernel.disposeFiber(this)
    }

    fun restart() {
        kernel.updateConfig(this, config)
    }

    fun update(newConfig: JsonObject) {
        kernel.updateConfig(this, newConfig)
    }
}

// ---------------------------------------------------------------------------
// 上下文
// ---------------------------------------------------------------------------

class Context internal constructor(
    internal val kernel: Kernel,
    internal val owner: Fiber?,
    internal val isolateTags: Map<String, String> = emptyMap(),
) {
    /** 软读取服务；未提供返回 null（对应 ctx.get） */
    fun get(name: String): Any? = kernel.lookupService(name, isolateTags)

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> require(name: String): T =
        (get(name) ?: throw IllegalStateException("服务 $name 未提供"))
            as? T ?: throw IllegalStateException("服务 $name 类型不匹配")

    inline fun <reified T : Any> getAs(name: String): T? = get(name) as? T

    /** 提供服务，随当前插件卸载自动注销（返回值可提前手动注销） */
    fun provide(name: String, value: Any): EffectHandle {
        val o = owner ?: error("Context 没有所属 Fiber")
        return kernel.provideService(name, value, o, isolateTags)
    }

    /** 登记需要在插件卸载时逆序执行的清理逻辑 */
    fun onDispose(label: String = "dispose", block: () -> Unit): EffectHandle {
        val o = owner ?: error("Context 没有所属 Fiber")
        return o.addEffect(label, block)
    }

    /**
     * 登记 effect：立即执行 [setup] 并拿到它返回的 disposer（对应 ctx.effect）。
     * 插件卸载时会自动调用该 disposer（可空）。
     */
    fun effect(label: String = "effect", setup: () -> (() -> Unit)?): EffectHandle {
        val disposer = setup()
        return onDispose(label) { disposer?.invoke() }
    }

    fun plugin(plugin: Plugin, config: JsonObject = buildJsonObject {}): Fiber =
        kernel.load(plugin, config, this)

    fun extend(): Context = Context(kernel, owner, isolateTags)

    fun isolate(name: String, label: String? = null): Context {
        val tag = label ?: "scope-${kernel.nextScopeId()}"
        return Context(kernel, owner, isolateTags + (name to tag))
    }

    /** 事件监听；监听随当前插件卸载自动注销 */
    fun on(event: String, listener: (List<Any?>) -> Any?): EffectHandle {
        val o = owner
        val id = kernel.addListener(event, once = false, owner = o, fn = listener)
        val block = { kernel.removeListener(event, id) }
        return if (o != null) o.addEffect("on:$event", block) else {
            val root = kernel.rootFiber
            root.addEffect("on:$event", block)
        }
    }

    fun once(event: String, listener: (List<Any?>) -> Any?): EffectHandle {
        val o = owner
        val id = kernel.addListener(event, once = true, owner = o, fn = listener)
        val block = { kernel.removeListener(event, id) }
        return if (o != null) o.addEffect("once:$event", block) else {
            val root = kernel.rootFiber
            root.addEffect("once:$event", block)
        }
    }

    fun onWaterfall(event: String, listener: suspend (payload: Any?, next: suspend (Any?) -> Any?) -> Any?): EffectHandle {
        val id = kernel.addWaterfallListener(event, owner, listener)
        val block = { kernel.removeWaterfallListener(event, id) }
        val o = owner ?: kernel.rootFiber
        return o.addEffect("waterfall:$event", block)
    }

    /** 同步并发通知，不等待返回（对应 ctx.emit） */
    fun emit(event: String, vararg args: Any?) {
        kernel.emit(event, args)
    }

    suspend fun parallel(event: String, vararg args: Any?): List<Any?> =
        kernel.parallel(event, args)

    suspend fun serial(event: String, vararg args: Any?): Any? =
        kernel.serial(event, args)

    fun bail(event: String, vararg args: Any?): Any? =
        kernel.bail(event, args)

    suspend fun waterfall(event: String, payload: Any?, next: suspend (Any?) -> Any?): Any? =
        kernel.waterfall(event, payload, next)
}

// ---------------------------------------------------------------------------
// 内核
// ---------------------------------------------------------------------------

class Kernel {
    internal class ServiceRecord(val name: String, val value: Any, val owner: Fiber?)
    private class Listener(val id: Long, val fn: (List<Any?>) -> Any?, val once: Boolean)
    private class WaterfallEntry(
        val id: Long,
        val fn: suspend (Any?, suspend (Any?) -> Any?) -> Any?,
    )

    internal lateinit var rootFiber: Fiber
    val root: Context

    private val fibers = LinkedHashMap<String, Fiber>()
    private val services = HashMap<String, ServiceRecord>()
    private val listeners = HashMap<String, MutableList<Listener>>()
    private val waterfallListeners = HashMap<String, MutableList<WaterfallEntry>>()
    private var listenerSeq = 0L
    private var fiberSeq = 0L
    private var scopeSeq = 0L

    private var pumping = false
    private var dirty = false
    private var mutationDepth = 0

    /** 每次状态变化递增，供 UI 观察 */
    var revision: Long = 0L
        private set

    var onChange: (() -> Unit)? = null
    var logHandler: ((String) -> Unit)? = null

    init {
        rootFiber = Fiber("root", FunctionPlugin("root") { _, _ -> }, null, buildJsonObject {}, this)
        rootFiber.state = FiberState.ACTIVE
        root = Context(this, rootFiber)
    }

    internal fun nextScopeId(): Long = ++scopeSeq

    internal fun reportError(message: String, t: Throwable? = null) {
        logHandler?.invoke(if (t != null) "$message: ${t.message}" else message)
    }

    private fun info(msg: String) {
        logHandler?.invoke(msg)
    }

    // ---------------------------- 服务 ----------------------------

    internal fun lookupService(name: String, isolateTags: Map<String, String>): Any? {
        val tag = isolateTags[name]
        val key = if (tag != null) "$name@$tag" else name
        return services[key]?.value
    }

    internal fun provideService(
        name: String,
        value: Any,
        owner: Fiber,
        isolateTags: Map<String, String>,
    ): EffectHandle {
        val tag = isolateTags[name]
        val key = if (tag != null) "$name@$tag" else name
        val existing = services[key]
        if (existing != null) {
            throw IllegalStateException("服务 $name 已被插件「${existing.owner?.id ?: "root"}」提供，不能重复注册")
        }
        val record = ServiceRecord(name, value, owner)
        services[key] = record
        info("provide $name ← ${owner.id}")
        return owner.addEffect("provide:$name") {
            mutate {
                if (services[key] === record) {
                    services.remove(key)
                    info("unprovide $name ← ${owner.id}")
                }
            }
        }
    }

    fun serviceNames(): List<String> = services.values.map { it.name }.distinct().sorted()

    // ---------------------------- 插件加载 ----------------------------

    fun load(
        plugin: Plugin,
        config: JsonObject = buildJsonObject {},
        parentCtx: Context = root,
        fiberId: String? = null,
    ): Fiber {
        val id = fiberId ?: "${plugin.name}#${++fiberSeq}"
        val parentFiber = parentCtx.owner
        val fiber = Fiber(id, plugin, parentFiber, config, this)
        fibers[id] = fiber
        if (parentFiber != null && parentFiber !== rootFiber) parentFiber.children.add(fiber)
        try {
            fiber.config = plugin.schema.validate(config)
        } catch (e: ConfigValidationException) {
            fiber.state = FiberState.ERROR
            fiber.error = e
            info("load $id 配置校验失败: ${e.message}")
            bumpAndNotify()
            return fiber
        }
        fiber.state = FiberState.INACTIVE
        mutate { }
        return fiber
    }

    private fun depsSatisfied(f: Fiber): Boolean = f.plugin.inject.all { dep ->
        lookupService(dep, f.isolateTagsOrEmpty()) != null
    }

    private fun Fiber.isolateTagsOrEmpty(): Map<String, String> =
        activeCtx?.isolateTags ?: emptyMap()

    private fun activate(f: Fiber) {
        val ctx = Context(this, f, f.isolateTagsOrEmpty())
        f.activeCtx = ctx
        f.error = null
        f.state = FiberState.LOADING
        try {
            f.plugin.apply(ctx, f.config)
            if (f.state == FiberState.LOADING) {
                f.state = FiberState.ACTIVE
                info("activate ${f.id}")
            }
        } catch (t: Throwable) {
            f.error = t
            f.state = FiberState.ERROR
            info("error ${f.id}: ${t.message}")
            f.disposeEffects()
            f.activeCtx = null
        }
    }

    private fun unloadToInactive(f: Fiber) {
        if (f.state == FiberState.INACTIVE || f.state == FiberState.DISPOSED) return
        f.state = FiberState.UNLOADING
        f.disposeEffects()
        f.activeCtx = null
        f.error = null
        f.state = FiberState.INACTIVE
        info("deactivate ${f.id}")
    }

    internal fun disposeFiberInternal(f: Fiber) {
        if (f.state == FiberState.DISPOSED) return
        if (f.state != FiberState.INACTIVE) {
            f.state = FiberState.UNLOADING
            f.disposeEffects()
            f.activeCtx = null
        }
        f.state = FiberState.DISPOSED
        fibers.remove(f.id)
        f.parent?.children?.remove(f)
        info("dispose ${f.id}")
        dirty = true
    }

    fun disposeFiber(f: Fiber) {
        mutate { disposeFiberInternal(f) }
    }

    fun updateConfig(f: Fiber, newConfig: JsonObject) {
        if (f.state == FiberState.DISPOSED) throw IllegalStateException("插件 ${f.id} 已销毁")
        val validated = f.plugin.schema.validate(newConfig) // 失败直接抛 ConfigValidationException，旧配置保持不变
        mutate {
            f.config = validated
            if (f.state == FiberState.ACTIVE || f.state == FiberState.ERROR || f.state == FiberState.LOADING) {
                unloadToInactive(f)
            } else {
                f.error = null
            }
            dirty = true
        }
    }

    private fun mutate(block: () -> Unit) {
        mutationDepth++
        try {
            block()
        } finally {
            mutationDepth--
            if (mutationDepth == 0) pumpLocked()
        }
    }

    private fun bumpAndNotify() {
        revision++
        onChange?.invoke()
    }

    private fun pumpLocked() {
        if (pumping) {
            dirty = true
            return
        }
        pumping = true
        try {
            var changed = true
            var guard = 0
            dirty = false
            while ((changed || dirty) && guard++ < 2000) {
                dirty = false
                changed = false
                for (f in fibers.values.toList()) {
                    when (f.state) {
                        FiberState.ACTIVE -> if (!depsSatisfied(f)) {
                            unloadToInactive(f)
                            changed = true
                        }

                        FiberState.INACTIVE -> if (depsSatisfied(f)) {
                            activate(f)
                            changed = true
                        }

                        else -> {}
                    }
                }
            }
        } finally {
            pumping = false
        }
        bumpAndNotify()
    }

    // ---------------------------- 事件总线 ----------------------------

    internal fun addListener(event: String, once: Boolean, owner: Fiber?, fn: (List<Any?>) -> Any?): Long {
        val id = ++listenerSeq
        listeners.getOrPut(event) { ArrayList() }.add(Listener(id, fn, once))
        return id
    }

    internal fun removeListener(event: String, id: Long) {
        listeners[event]?.removeAll { it.id == id }
    }

    internal fun addWaterfallListener(
        event: String,
        owner: Fiber?,
        fn: suspend (Any?, suspend (Any?) -> Any?) -> Any?,
    ): Long {
        val id = ++listenerSeq
        waterfallListeners.getOrPut(event) { ArrayList() }.add(WaterfallEntry(id, fn))
        return id
    }

    internal fun removeWaterfallListener(event: String, id: Long) {
        waterfallListeners[event]?.removeAll { it.id == id }
    }

    private fun snapshot(event: String): List<Listener> = listeners[event]?.toList() ?: emptyList()

    internal fun emit(event: String, args: Array<out Any?>) {
        for (l in snapshot(event)) {
            if (l.once) removeListener(event, l.id)
            try {
                l.fn(args.toList())
            } catch (t: Throwable) {
                reportError("监听 $event 异常", t)
            }
        }
    }

    internal fun bail(event: String, args: Array<out Any?>): Any? {
        for (l in snapshot(event)) {
            if (l.once) removeListener(event, l.id)
            val r = l.fn(args.toList())
            if (r != null && r != false) return r
        }
        return null
    }

    internal suspend fun parallel(event: String, args: Array<out Any?>): List<Any?> = coroutineScope {
        val list = snapshot(event)
        for (l in list) if (l.once) removeListener(event, l.id)
        list.map { l -> async { l.fn(args.toList()) } }.awaitAll()
    }

    internal suspend fun serial(event: String, args: Array<out Any?>): Any? {
        for (l in snapshot(event)) {
            if (l.once) removeListener(event, l.id)
            val r = l.fn(args.toList())
            if (r != null && r != false) return r
        }
        return null
    }

    internal suspend fun waterfall(
        event: String,
        payload: Any?,
        next: suspend (Any?) -> Any?,
    ): Any? {
        val entries = waterfallListeners[event]?.toList() ?: emptyList()
        var current: suspend (Any?) -> Any? = next
        for (e in entries.asReversed()) {
            val prev = current
            current = { input -> e.fn(input, prev) }
        }
        return current(payload)
    }

    // ---------------------------- 诊断 ----------------------------

    fun fiberState(id: String): FiberState? = fibers[id]?.state

    fun fiberError(id: String): Throwable? = fibers[id]?.error

    fun fiberSnapshot(): List<Fiber> = fibers.values.toList()

    fun shutdown() {
        mutate {
            for (f in fibers.values.toList().asReversed()) disposeFiberInternal(f)
        }
    }
}