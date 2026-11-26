package com.pocketbotwin.core.testing

import kotlinx.serialization.json.*

/** Minimal validator for the explicitly used schema subset; rejects unsupported assertion keywords. */
object FixtureSchemaValidator {
    private val supported = setOf("\$schema", "\$id", "title", "description", "type", "properties", "required", "additionalProperties", "const", "enum", "minimum", "maximum", "minLength", "maxLength", "items", "minItems", "maxItems")
    fun validate(schema: JsonObject, value: JsonElement, path: String = "$"): List<String> {
        val errors = mutableListOf<String>()
        (schema.keys - supported).forEach { errors += "$path: unsupported schema keyword $it" }
        schema["const"]?.let { if (it != value) errors += "$path: unexpected constant" }
        schema["enum"]?.jsonArray?.let { if (value !in it) errors += "$path: unknown enum" }
        val expected = schema["type"]?.let { if (it is JsonArray) it.map { type -> type.jsonPrimitive.content } else listOf(it.jsonPrimitive.content) }
        if (expected != null && expected.none { matches(it, value) }) { errors += "$path: incorrect type"; return errors }
        if (value is JsonObject) {
            val properties = schema["properties"]?.jsonObject.orEmpty()
            schema["required"]?.jsonArray?.map { it.jsonPrimitive.content }?.filter { it !in value }?.forEach { errors += "$path.$it: required" }
            value.forEach { (key, child) ->
                val childSchema = properties[key]
                if (childSchema is JsonObject) errors += validate(childSchema, child, "$path.$key")
                else if (schema["additionalProperties"]?.jsonPrimitive?.booleanOrNull == false) errors += "$path.$key: additional property"
            }
        }
        if (value is JsonArray) {
            val min = schema["minItems"]?.jsonPrimitive?.intOrNull
            val max = schema["maxItems"]?.jsonPrimitive?.intOrNull
            if (min != null && value.size < min || max != null && value.size > max) errors += "$path: array bound"
            (schema["items"] as? JsonObject)?.let { itemSchema -> value.forEachIndexed { index, item -> errors += validate(itemSchema, item, "$path[$index]") } }
        }
        if (value is JsonPrimitive && value.isString) {
            val length = value.content.codePointCount(0, value.content.length)
            val min = schema["minLength"]?.jsonPrimitive?.intOrNull
            val max = schema["maxLength"]?.jsonPrimitive?.intOrNull
            if (min != null && length < min || max != null && length > max) errors += "$path: string bound"
        }
        if (value is JsonPrimitive && !value.isString) {
            val number = value.doubleOrNull
            val min = schema["minimum"]?.jsonPrimitive?.doubleOrNull
            val max = schema["maximum"]?.jsonPrimitive?.doubleOrNull
            if (number != null && (min != null && number < min || max != null && number > max)) errors += "$path: numeric bound"
        }
        return errors
    }
    private fun matches(type: String, value: JsonElement): Boolean = when (type) {
        "object" -> value is JsonObject
        "array" -> value is JsonArray
        "string" -> value is JsonPrimitive && value.isString
        "integer" -> value is JsonPrimitive && !value.isString && value.longOrNull != null
        "number" -> value is JsonPrimitive && !value.isString && value.doubleOrNull != null
        "boolean" -> value is JsonPrimitive && !value.isString && value.booleanOrNull != null
        "null" -> value is JsonNull
        else -> false
    }
}
