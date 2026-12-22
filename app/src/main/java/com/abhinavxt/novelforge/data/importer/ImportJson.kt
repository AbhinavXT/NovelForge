package com.abhinavxt.novelforge.data.importer

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser

internal fun parseJson(bytes: ByteArray, what: String): JsonElement = try {
    JsonParser.parseString(String(bytes, Charsets.UTF_8).removePrefix("\uFEFF"))
} catch (e: Exception) {
    throw ImportFormatException("The backup file is damaged ($what)", e)
}

internal fun JsonElement?.asObjOrNull(): JsonObject? = if (this != null && isJsonObject) asJsonObject else null
internal fun JsonElement?.asArrOrEmpty(): JsonArray = if (this != null && isJsonArray) asJsonArray else JsonArray()

private fun JsonObject.prim(k: String): JsonElement? = get(k)?.takeIf { it.isJsonPrimitive }

internal fun JsonObject.str(k: String): String? = prim(k)?.asString?.takeIf { it.isNotBlank() }
internal fun JsonObject.long(k: String): Long? = prim(k)?.let { runCatching { it.asLong }.getOrNull() }
internal fun JsonObject.float(k: String): Float? = prim(k)?.let { runCatching { it.asFloat }.getOrNull() }
internal fun JsonObject.bool(k: String): Boolean? = prim(k)?.let {
    val p = it.asJsonPrimitive
    when {
        p.isBoolean -> p.asBoolean
        p.isNumber -> p.asInt != 0
        else -> when (p.asString.lowercase()) { "true", "1" -> true; "false", "0" -> false; else -> null }
    }
}
