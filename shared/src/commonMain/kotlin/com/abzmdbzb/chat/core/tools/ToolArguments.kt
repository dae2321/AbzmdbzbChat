package com.abzmdbzb.chat.core.tools

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

internal fun validateToolArguments(value: JsonElement, schema: JsonObject, field: String = "参数"): String? {
    val type = (schema["type"] as? JsonPrimitive)?.content
    val primitive = value as? JsonPrimitive
    val number = primitive?.takeUnless { it.isString }?.doubleOrNull?.takeIf { it.isFinite() }
    val valid = when (type) {
        "string" -> primitive?.isString == true
        "integer" -> number != null && primitive?.longOrNull != null
        "number" -> number != null
        "boolean" -> primitive != null && !primitive.isString && primitive.booleanOrNull != null
        "object" -> value is JsonObject
        "array" -> value is JsonArray
        "null" -> value is JsonNull
        else -> true
    }
    if (!valid) return "$field 类型错误，需要 $type"
    val choices = schema["enum"] as? JsonArray
    if (choices != null && value !in choices) return "$field 取值无效，允许 $choices"
    if (number != null) {
        val min = (schema["minimum"] as? JsonPrimitive)?.doubleOrNull
        val max = (schema["maximum"] as? JsonPrimitive)?.doubleOrNull
        if (min != null && number < min) return "$field 不能小于 $min"
        if (max != null && number > max) return "$field 不能超过 $max"
    }
    if (value is JsonObject) {
        val properties = schema["properties"] as? JsonObject
        (schema["required"] as? JsonArray)?.forEach { key ->
            val name = (key as? JsonPrimitive)?.content ?: return@forEach
            if (name !in value) return "$field 缺少必填项 $name"
        }
        for ((key, child) in value) {
            val rule = properties?.get(key) as? JsonObject
            if (rule != null) validateToolArguments(child, rule, "$field.$key")?.let { return it }
            else if (schema["additionalProperties"] == JsonPrimitive(false)) return "$field 不允许 $key"
        }
    }
    if (value is JsonArray) {
        val itemSchema = schema["items"] as? JsonObject ?: return null
        value.forEachIndexed { i, item ->
            validateToolArguments(item, itemSchema, "$field[$i]")?.let { return it }
        }
    }
    return null
}
