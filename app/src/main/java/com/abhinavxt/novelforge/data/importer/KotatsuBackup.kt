package com.abhinavxt.novelforge.data.importer

import com.google.gson.JsonObject

/**
 * Kotatsu backup: zip of JSON arrays (`favourites`, `categories`, `history`; names with or without `.json`).
 * Chapter ids are hashes, so chapters stay empty and progress is the approximate `percent` of the history row.
 */
object KotatsuBackup {
    fun parse(bytes: ByteArray): ForeignBackup = decode(readZipEntries(bytes))

    private class History(val percent: Float?, val updatedAt: Long?)
    private class Acc(val manga: JsonObject, val cats: LinkedHashSet<String>, var added: Long?)

    internal fun decode(files: Map<String, ByteArray>): ForeignBackup {
        fun entry(name: String): ByteArray? =
            files.entries.firstOrNull { it.key.substringAfterLast('/').removeSuffix(".json") == name }?.value

        val favBytes = entry("favourites") ?: throw ImportFormatException(NOT_A_BACKUP_MESSAGE)
        val categoryNames = LinkedHashMap<Long, String>()
        entry("categories")?.let { b ->
            parseJson(b, "categories").asArrOrEmpty().forEach { e ->
                val o = e.asObjOrNull() ?: return@forEach
                val id = o.long("category_id") ?: o.long("id") ?: return@forEach
                o.str("title")?.let { categoryNames[id] = it }
            }
        }
        val history = HashMap<Long, History>()
        entry("history")?.let { b ->
            parseJson(b, "history").asArrOrEmpty().forEach { e ->
                val o = e.asObjOrNull() ?: return@forEach
                val id = o.long("manga_id") ?: return@forEach
                val p = o.float("percent")?.takeIf { it in 0f..1f }
                val prev = history[id]
                val at = o.long("updated_at")
                if (prev == null || (at ?: 0) >= (prev.updatedAt ?: 0)) history[id] = History(p, at)
            }
        }

        val acc = LinkedHashMap<Long, Acc>()
        parseJson(favBytes, "favourites").asArrOrEmpty().forEach { e ->
            val o = e.asObjOrNull() ?: return@forEach
            val m = o.get("manga").asObjOrNull() ?: return@forEach
            val id = o.long("manga_id") ?: m.long("id") ?: return@forEach
            val a = acc.getOrPut(id) { Acc(m, LinkedHashSet(), null) }
            o.long("category_id")?.let { categoryNames[it] }?.let { a.cats += it }
            o.long("created_at")?.let { c -> a.added = minOf(a.added ?: c, c) }
        }

        val entries = acc.mapNotNull { (id, a) ->
            val m = a.manga
            val title = m.str("title") ?: return@mapNotNull null
            val url = m.str("url") ?: m.str("public_url") ?: return@mapNotNull null
            val pub = m.str("public_url")
            ForeignEntry(
                title = title, author = m.str("author"), cover = m.str("cover_url"), description = null,
                sourceName = m.str("source"), sourceHost = pub?.let { hostOf(it) }, pluginIdHint = null,
                url = url, categories = a.cats.toList(), chapters = emptyList(),
                progressPercent = history[id]?.percent, lastReadAt = history[id]?.updatedAt?.takeIf { it > 0 },
                addedAt = a.added?.takeIf { it > 0 }, isComic = true
            )
        }
        val skipped = history.keys.count { it !in acc }
        return ForeignBackup(ForeignApp.KOTATSU, entries, categoryNames.values.toList(), skipped)
    }
}
