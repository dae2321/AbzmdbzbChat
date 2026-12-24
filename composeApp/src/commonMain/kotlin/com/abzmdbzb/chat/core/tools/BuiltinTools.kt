package com.abzmdbzb.chat.core.tools

import com.abzmdbzb.chat.core.store.nowMillis
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** 内置工具：current_time / calculator，由 `tools.builtin` 插件注册到 `tools` 服务。 */
object BuiltinTools {
    val currentTime = ToolDef(
        name = "current_time",
        description = "获取当前本地时间的时间戳（毫秒）",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {}
        },
        handler = { _ -> "当前时间戳(ms): ${nowMillis()}" },
    )

    val calculator = ToolDef(
        name = "calculator",
        description = "计算四则运算表达式，支持 + - * / 与括号",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("expression") {
                    put("type", "string")
                    put("description", "例如 (12+3)*4/5")
                }
            }
            put("required", kotlinx.serialization.json.buildJsonArray { add(JsonPrimitive("expression")) })
        },
        handler = { args ->
            val expr = (args["expression"] as? JsonPrimitive)?.content
                ?: throw IllegalArgumentException("缺少参数 expression")
            val value = Calculator.eval(expr)
            val formatted = if (value == value.toLong().toDouble()) value.toLong().toString() else value.toString()
            "$expr = $formatted"
        },
    )

    val updatePlan = ToolDef(
        name = "update_plan",
        description = "更新当前任务的执行计划（任务清单）。适合需要 3 步以上、读改文件或运行命令的复杂任务：先列出步骤，执行中把当前步骤标记为 in_progress，完成后标记为 completed；同一时间只应有一个步骤处于 in_progress。简单问答不要调用。",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("steps") {
                    put("type", "array")
                    put("description", "完整的最新计划步骤列表（不是增量）")
                    putJsonObject("items") {
                        put("type", "object")
                        putJsonObject("properties") {
                            putJsonObject("title") {
                                put("type", "string")
                                put("description", "简短步骤描述，例如「定位登录接口并阅读相关代码」")
                            }
                            putJsonObject("status") {
                                put("type", "string")
                                put("enum", kotlinx.serialization.json.buildJsonArray {
                                    add(JsonPrimitive("pending"))
                                    add(JsonPrimitive("in_progress"))
                                    add(JsonPrimitive("completed"))
                                })
                            }
                        }
                        put("required", kotlinx.serialization.json.buildJsonArray {
                            add(JsonPrimitive("title"))
                            add(JsonPrimitive("status"))
                        })
                    }
                }
            }
            put("required", kotlinx.serialization.json.buildJsonArray { add(JsonPrimitive("steps")) })
        },
        handler = { _ -> "计划已更新" },
    )

    val all: List<ToolDef> = listOf(currentTime, calculator, updatePlan)
}

/** 极简安全四则运算求值器（递归下降，不使用脚本引擎）。 */
object Calculator {
    fun eval(expression: String): Double {
        val p = Parser(expression)
        val v = p.parseExpr()
        p.skipWs()
        if (p.pos < expression.length) throw IllegalArgumentException("表达式无法解析: ${expression.substring(p.pos)}")
        if (v.isNaN() || v.isInfinite()) throw IllegalArgumentException("计算结果无效")
        return v
    }

    private class Parser(val s: String) {
        var pos = 0

        fun skipWs() {
            while (pos < s.length && s[pos].isWhitespace()) pos++
        }

        private fun peek(): Char? {
            skipWs()
            return if (pos < s.length) s[pos] else null
        }

        fun parseExpr(): Double {
            var v = parseTerm()
            while (true) {
                when (peek()) {
                    '+' -> { pos++; v += parseTerm() }
                    '-' -> { pos++; v -= parseTerm() }
                    else -> return v
                }
            }
        }

        private fun parseTerm(): Double {
            var v = parseFactor()
            while (true) {
                when (peek()) {
                    '*' -> { pos++; v *= parseFactor() }
                    '/' -> {
                        pos++
                        val d = parseFactor()
                        if (d == 0.0) throw IllegalArgumentException("除数不能为 0")
                        v /= d
                    }
                    else -> return v
                }
            }
        }

        private fun parseFactor(): Double {
            when (peek()) {
                '+' -> { pos++; return parseFactor() }
                '-' -> { pos++; return -parseFactor() }
                '(' -> {
                    pos++
                    val v = parseExpr()
                    if (peek() != ')') throw IllegalArgumentException("缺少右括号")
                    pos++
                    return v
                }
            }
            val start = pos
            while (pos < s.length && (s[pos].isDigit() || s[pos] == '.')) pos++
            if (pos == start) throw IllegalArgumentException("表达式在第 ${start + 1} 个字符处不是数字")
            return s.substring(start, pos).toDoubleOrNull()
                ?: throw IllegalArgumentException("数字格式错误: ${s.substring(start, pos)}")
        }
    }
}