package com.supermetroid.editor.rebirth

import kotlinx.serialization.json.*

/** One thing of a Rebirth room: what it is, and its settings, some of which name other things ([RebirthThing] or a list of them). */
internal class RebirthThing(val name: String, val settings: LinkedHashMap<String, Any?>, var onlyWhen: JsonObject? = null) {
    /** The versions of the room, by their number, it is in. */
    val versions = sortedSetOf<Int>()
    val kind get() = settings["kind"] as? String ?: settings["definition"] as String
    val at get() = settings["at"] as? List<*>
}

internal fun kindOf(kind: String, vararg settings: Pair<String, Any?>) = linkedMapOf<String, Any?>("kind" to kind).apply { putAll(settings) }
internal fun definitionOf(definition: String, at: List<Int>, vararg settings: Pair<String, Any?>) =
    linkedMapOf<String, Any?>("definition" to definition, "at" to at).apply { putAll(settings) }

internal fun json(value: Any?, names: (RebirthThing) -> String): JsonElement = when (value) {
    null -> JsonNull
    is JsonElement -> value
    is String -> JsonPrimitive(value)
    is Boolean -> JsonPrimitive(value)
    // A whole number is written as one, as the game's own files write it.
    is Double -> if (value == Math.rint(value)) JsonPrimitive(value.toLong()) else JsonPrimitive(value)
    is Number -> JsonPrimitive(value)
    is RebirthThing -> JsonPrimitive(names(value))
    is List<*> -> JsonArray(value.map { json(it, names) })
    is Map<*, *> -> JsonObject(value.entries.associate { it.key as String to json(it.value, names) })
    else -> error("Nothing is written for a ${value::class}.")
}

internal object Conditions {
    fun ask(question: String, about: String) = buildJsonObject { put(question, about) }
    fun fact(name: String) = ask("fact_recorded", name)
    fun of(kind: String, parts: List<JsonObject>) = buildJsonObject { put(kind, JsonArray(parts)) }
    fun all(parts: List<JsonObject>) = parts.singleOrNull() ?: of("all", parts)
    val never = of("any", emptyList())
}

internal fun Int.signed16() = if (this > 0x7FFF) this - 0x10000 else this
internal fun camel(name: String) = name.split('_').joinToString("") { it.replaceFirstChar(Char::uppercase) }
