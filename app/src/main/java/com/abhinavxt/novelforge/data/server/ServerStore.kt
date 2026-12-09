package com.abhinavxt.novelforge.data.server

import android.content.Context
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/** Persists server configs (never secrets) as a JSON list in the `servers` preferences file. */
class ServerStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("servers", Context.MODE_PRIVATE)

    fun load(): List<ServerConfig> = decode(prefs.getString(KEY, null))

    fun save(list: List<ServerConfig>) {
        prefs.edit().putString(KEY, encode(list)).apply()
    }

    companion object {
        private const val KEY = "list"

        fun encode(list: List<ServerConfig>): String = JsonArray().apply {
            list.forEach { c ->
                add(JsonObject().apply {
                    addProperty("id", c.id)
                    addProperty("kind", c.kind.name)
                    addProperty("name", c.name)
                    addProperty("baseUrl", c.baseUrl)
                    addProperty("username", c.username)
                })
            }
        }.toString()

        fun decode(json: String?): List<ServerConfig> {
            if (json.isNullOrBlank()) return emptyList()
            return try {
                JsonParser.parseString(json).asJsonArray.mapNotNull { e ->
                    val o = e.asJsonObject
                    val kind = ServerKind.values().firstOrNull { it.name == o.get("kind")?.asString } ?: return@mapNotNull null
                    ServerConfig(
                        id = o.get("id").asString,
                        kind = kind,
                        name = o.get("name").asString,
                        baseUrl = o.get("baseUrl").asString,
                        username = o.get("username")?.asString ?: "",
                    )
                }
            } catch (e: Exception) {
                emptyList()
            }
        }
    }
}
