package com.abzmdbzb.chat.core.kernel

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class KernelTest {

    private fun plugin(
        name: String,
        inject: List<String> = emptyList(),
        provides: List<String> = emptyList(),
        schema: ConfigSchema = ConfigSchema.any,
        body: (Context, JsonObject) -> Unit = { _, _ -> },
    ) = FunctionPlugin(name, inject, provides, schema, body)

    @Test
    fun injectWaitsForServiceAndCascadesUnloadAndReactivate() {
        val kernel = Kernel()
        var providerValue = 0
        val provider = plugin("provider", provides = listOf("svc")) { ctx, _ ->
            providerValue++
            ctx.provide("svc", "value-$providerValue")
        }
        var consumerCalls = 0
        var seenValue: Any? = null
        val consumer = plugin("consumer", inject = listOf("svc")) { ctx, _ ->
            consumerCalls++
            seenValue = ctx.get("svc")
        }

        // 先加载消费者：依赖未满足 → INACTIVE
        val fConsumer = kernel.load(consumer)
        assertEquals(FiberState.INACTIVE, fConsumer.state)

        // 再加载提供者：服务出现后消费者自动激活（与行顺序无关）
        val fProvider = kernel.load(provider)
        assertEquals(FiberState.ACTIVE, fProvider.state)
        assertEquals(FiberState.ACTIVE, fConsumer.state)
        assertEquals(1, consumerCalls)
        assertEquals("value-1", seenValue)

        // 提供者卸载 → 消费者级联卸载为 INACTIVE
        fProvider.dispose()
        assertEquals(FiberState.INACTIVE, fConsumer.state)
        assertEquals(listOf("consumer"), kernel.fiberSnapshot().map { it.id.substringBefore("#") })

        // 重新加载提供者 → 消费者自动重新激活
        val fProvider2 = kernel.load(provider)
        assertEquals(FiberState.ACTIVE, fProvider2.state)
        assertEquals(FiberState.ACTIVE, fConsumer.state)
        assertEquals(2, consumerCalls)
        assertEquals("value-2", seenValue)
    }

    @Test
    fun effectsRunInReverseOrderOnDispose() {
        val kernel = Kernel()
        val order = ArrayList<String>()
        val p = plugin("p") { ctx, _ ->
            ctx.onDispose("a") { order.add("a") }
            ctx.onDispose("b") { order.add("b") }
            ctx.effect("c") {
                order.add("setup")
                val disposer: () -> Unit = { order.add("c") }
                disposer
            }
        }
        val f = kernel.load(p)
        assertEquals(FiberState.ACTIVE, f.state)
        assertEquals(listOf("setup"), order)
        assertEquals(3, f.effectLabels().size)
        f.dispose()
        assertEquals(listOf("setup", "c", "b", "a"), order)
        assertEquals(FiberState.DISPOSED, f.state)
    }

    @Test
    fun provideIsRemovedWhenOwnerDisposedAndDuplicateRejected() {
        val kernel = Kernel()
        val p = plugin("p", provides = listOf("svc")) { ctx, _ -> ctx.provide("svc", "x") }
        val f = kernel.load(p)
        assertEquals("x", kernel.root.get("svc"))
        assertFailsWith<IllegalStateException> {
            kernel.root.provide("svc", "dup")
        }
        f.dispose()
        assertNull(kernel.root.get("svc"))
    }

    @Test
    fun configSchemaAppliesDefaultsAndRejectsInvalid() {
        val schema = ConfigSchema(
            mapOf(
                "name" to ConfigField.Str(default = "abc", nonEmpty = true),
                "retries" to ConfigField.IntNum(default = 3, min = 0, max = 10),
                "enabled" to ConfigField.Bool(required = true),
                "mode" to ConfigField.Enum(listOf("fast", "slow"), default = "fast"),
            )
        )
        val ok = schema.validate(buildJsonObject { put("enabled", true) })
        assertEquals("abc", (ok["name"] as JsonPrimitive).content)
        assertEquals(3, (ok["retries"] as JsonPrimitive).content.toInt())
        assertEquals("fast", (ok["mode"] as JsonPrimitive).content)

        val err = assertFailsWith<ConfigValidationException> {
            schema.validate(buildJsonObject { put("enabled", true); put("retries", 99) })
        }
        assertTrue(err.message!!.contains("不能大于 10"))

        assertFailsWith<ConfigValidationException> {
            schema.validate(buildJsonObject { put("retries", 1) })
        }
    }

    @Test
    fun invalidConfigPutsFiberInErrorAndUpdateRecovers() {
        val kernel = Kernel()
        val schema = ConfigSchema(mapOf("n" to ConfigField.IntNum(min = 1, required = true)))
        val p = plugin("p", schema = schema) { _, _ -> }
        val bad = kernel.load(p, buildJsonObject { })
        assertEquals(FiberState.ERROR, bad.state)
        assertTrue(bad.error is ConfigValidationException)

        bad.update(buildJsonObject { put("n", 5) })
        assertEquals(FiberState.ACTIVE, bad.state)
        assertNull(bad.error)

        // 无效更新不改变插件状态与旧配置
        assertFailsWith<ConfigValidationException> { bad.update(buildJsonObject { put("n", 0) }) }
        assertEquals(FiberState.ACTIVE, bad.state)
    }

    @Test
    fun pluginApplyExceptionSetsErrorStateAndRestartWorks() {
        val kernel = Kernel()
        var fail = true
        val p = plugin("p") { _, _ -> if (fail) error("boom") }
        val f = kernel.load(p)
        assertEquals(FiberState.ERROR, f.state)
        assertEquals("boom", f.error?.message)
        fail = false
        f.restart()
        assertEquals(FiberState.ACTIVE, f.state)
        assertNull(f.error)
    }

    @Test
    fun eventsEmitOnceBailSerialAndWaterfall() = runBlocking {
        val kernel = Kernel()
        val ctx = kernel.root
        val log = ArrayList<String>()
        val h = ctx.on("evt") { args -> log.add("on:${args[0]}"); null }
        ctx.once("evt") { args -> log.add("once:${args[0]}"); null }
        ctx.emit("evt", 1)
        ctx.emit("evt", 2)
        assertEquals(listOf("on:1", "once:1", "on:2"), log)
        h.dispose()

        ctx.on("find") { args -> if (args[0] == "hit") "FOUND" else null }
        assertEquals("FOUND", ctx.bail("find", "hit"))
        assertNull(ctx.bail("find", "miss"))

        val serialOrder = ArrayList<String>()
        ctx.on("chain") { _ -> serialOrder.add("1"); null }
        ctx.on("chain") { _ -> serialOrder.add("2"); "done" }
        ctx.on("chain") { _ -> serialOrder.add("3"); "never" }
        assertEquals("done", ctx.serial("chain"))
        assertEquals(listOf("1", "2"), serialOrder)

        ctx.onWaterfall("wrap") { payload, next ->
            val inner = next("$payload-l1")
            "[$inner]"
        }
        ctx.onWaterfall("wrap") { payload, next -> next("$payload-l2") }
        val result = ctx.waterfall("wrap", "p") { p -> "$p-end" }
        assertEquals("[p-l1-l2-end]", result)
    }

    @Test
    fun listenersAreRemovedWhenPluginDisposed() {
        val kernel = Kernel()
        val hits = ArrayList<String>()
        val p = plugin("listener") { ctx, _ ->
            ctx.on("ping") { hits.add("pong"); null }
        }
        val f = kernel.load(p)
        kernel.root.emit("ping")
        assertEquals(1, hits.size)
        f.dispose()
        kernel.root.emit("ping")
        assertEquals(1, hits.size)
    }

    @Test
    fun childrenPluginsAreDisposedWithParent() {
        val kernel = Kernel()
        val child = plugin("child", provides = listOf("childSvc")) { ctx, _ -> ctx.provide("childSvc", "c") }
        val parent = plugin("parent") { ctx, _ ->
            ctx.plugin(child)
        }
        val f = kernel.load(parent)
        assertEquals(FiberState.ACTIVE, f.state)
        assertNotNull(kernel.root.get("childSvc"))
        f.dispose()
        assertNull(kernel.root.get("childSvc"))
        assertEquals(emptyList(), kernel.fiberSnapshot())
    }

    @Test
    fun isolateCreatesSeparateServiceScope() {
        val kernel = Kernel()
        val scope = kernel.root.isolate("svc", "scopeA")
        val handle = scope.provide("svc", "isolated-value")
        assertEquals("isolated-value", scope.get("svc"))
        assertNull(kernel.root.get("svc"))
        handle.dispose()
        assertNull(scope.get("svc"))
    }

    @Test
    fun updatingProviderConfigRestartsDependents() {
        val kernel = Kernel()
        var consumerBuilds = 0
        lateinit var consumerFiber: Fiber
        val consumer = plugin("consumer", inject = listOf("svc")) { ctx, _ ->
            consumerBuilds++
            ctx.get("svc")
        }
        val schema = ConfigSchema(mapOf("v" to ConfigField.Str(default = "1")))
        val provider = plugin("provider", provides = listOf("svc"), schema = schema) { ctx, cfg ->
            ctx.provide("svc", (cfg["v"] as JsonPrimitive).content)
        }
        kernel.load(provider)
        consumerFiber = kernel.load(consumer)
        assertEquals(1, consumerBuilds)
        assertEquals("1", kernel.root.get("svc"))

        val pf = kernel.fiberSnapshot().first { it.name == "provider" }
        pf.update(buildJsonObject { put("v", "2") })
        assertEquals("2", kernel.root.get("svc"))
        assertTrue(consumerBuilds >= 1)
        assertEquals(FiberState.ACTIVE, consumerFiber.state)
        assertEquals(FiberState.ACTIVE, pf.state)
    }
}