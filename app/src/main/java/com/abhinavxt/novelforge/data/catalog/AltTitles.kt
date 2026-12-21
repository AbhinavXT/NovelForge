package com.abhinavxt.novelforge.data.catalog

import com.abhinavxt.novelforge.data.normalizeTitle
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

/**
 * Alternative titles for one book, from AniList and, when AniList has no exact match, MangaUpdates.
 *
 * PRIVACY CONTRACT: [lookup] sends the single [title] to a public catalog. Callers must invoke it only from an
 * explicit user tap ("Try other titles", "Find elsewhere"), never automatically on typing or on opening a screen.
 * It throws [CatalogDisabled] with the Settings toggle off, without making a request.
 */
class AltTitles(
    private val aniList: AniListClient,
    private val mangaUpdates: MangaUpdatesClient,
    private val cache: CatalogCache,
    private val enabled: () -> Boolean,
) {
    private val gson = Gson()

    /** Up to [MAX] other titles, Latin script first, none equal to [title]; empty when no catalog matches exactly. */
    suspend fun lookup(title: String, comic: Boolean): List<String> {
        if (!enabled()) throw CatalogDisabled()
        val key = "alt|${if (comic) "MANGA" else "NOVEL"}|${normalizeTitle(title)}"
        cache.get(key, CatalogCache.ALT_TTL_MS)?.let { json ->
            val cached = try { gson.fromJson<List<String>>(json, LIST) } catch (_: com.google.gson.JsonParseException) { null }
            if (cached != null) return cached
            cache.remove(key)
        }
        val found = aniList.findTitles(title, comic)?.titles ?: mangaUpdates.findTitles(title, comic).orEmpty()
        val result = rank(found, title)
        if (!enabled()) throw CatalogDisabled()
        cache.put(key, gson.toJson(result))
        return result
    }

    companion object {
        const val MAX = 4
        private val LIST = object : TypeToken<List<String>>() {}.type

        fun rank(titles: List<String>, query: String): List<String> {
            val q = normalizeTitle(query)
            return titles.map { it.trim() }
                .filter { it.isNotEmpty() && normalizeTitle(it) != q }
                .distinctBy { normalizeTitle(it).ifEmpty { it } }
                .sortedBy { if (isLatin(it)) 0 else 1 }
                .take(MAX)
        }

        private fun isLatin(s: String): Boolean = s.filter { it.isLetter() }.let { l -> l.isNotEmpty() && l.all { it.code <= 0x024F } }
    }
}
