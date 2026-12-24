package com.abzmdbzb.chat.core.plugin

import org.mozilla.javascript.Context
import org.mozilla.javascript.Function
import org.mozilla.javascript.Scriptable

private class RhinoJsEngine : JsEngine {
    private val cx: Context = Context.enter()
    private val scope: Scriptable

    init {
        cx.optimizationLevel = -1
        cx.languageVersion = Context.VERSION_ES6
        scope = cx.initStandardObjects()
    }

    override fun eval(code: String, bindings: Map<String, Any?>): String? = synchronized(this) {
        for ((k, v) in bindings) {
            scope.put(k, scope, if (v == null) null else Context.javaToJS(v, scope))
        }
        val result = cx.evaluateString(scope, code, "plugin.js", 1, null)
        if (result == null || result == Context.getUndefinedValue() || result == org.mozilla.javascript.Undefined.instance) null
        else Context.toString(result)
    }

    override fun callString(functionName: String, args: List<String?>): String? = synchronized(this) {
        val fn = scope.get(functionName, scope) as? Function ?: return null
        val jsArgs = args.map { if (it == null) null else Context.javaToJS(it, scope) }.toTypedArray()
        val result = fn.call(cx, scope, scope, jsArgs)
        if (result == null || result == Context.getUndefinedValue() || result == org.mozilla.javascript.Undefined.instance) null
        else Context.toString(result)
    }

    override fun close() {
        synchronized(this) {
            runCatching { Context.exit() }
        }
    }
}

actual fun createJsEngine(): JsEngine = RhinoJsEngine()