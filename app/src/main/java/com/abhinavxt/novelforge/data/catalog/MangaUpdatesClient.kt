package com.abhinavxt.novelforge.data.catalog

import com.abhinavxt.novelforge.data.normalizeTitle
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** Anonymous MangaUpdates client; gated by [enabled] exactly like [AniListClient]. */
class MangaUpdatesClient(
    private val transport: CatalogTransport,
    private val enabled: () -> Boolean,
) {
    suspend fun chart(type: ChartType, kind: ChartKind): List<CatalogEntry> {
        if (!enabled()) throw CatalogDisabled()
        return parseChart(transport.send(post("series/search", chartBody(type, kind))))
    }

    /** Search by [title], take the exact normalized match of the right kind, then read its associated titles. */
    suspend fun findTitles(title: String, comic: Boolean): List<String>? {
        if (!enabled()) throw CatalogDisabled()
        val id = pickSeriesId(transport.send(post("series/search", searchBody(title))), title, comic) ?: return null
        if (!enabled()) throw CatalogDisabled()
        val req = Request.Builder().url("$BASE/series/$id").get().build()
        return parseAssociated(transport.send(req))
    }

    private fun post(path: String, body: String) = Request.Builder()
        .url("$BASE/$path")
        .post(body.toRequestBody("application/json".toMediaType()))
        .build()

    companion object {
        private const val BASE = "https://${CatalogHttp.MANGAUPDATES_HOST}/v1"

        fun chartBody(type: ChartType, kind: ChartKind): String = JsonObject().apply {
            add("type", JsonArray().apply {
                add(when (type) {
                    ChartType.MANGA -> "Manga"
                    ChartType.MANHWA -> "Manhwa"
                    ChartType.MANHUA -> "Manhua"
                    ChartType.LIGHT_NOVEL -> "Novel"
                })
            })
            addProperty("orderby", if (kind == ChartKind.MONTH) "month1_pos" else "week_pos")
            addProperty("perpage", 30)
            addProperty("page", 1)
            add("exclude_genre", JsonArray().apply { add("Hentai"); add("Adult"); add("Smut") })
        }.toString()

        fun searchBody(title: String): String = JsonObject().apply {
            addProperty("search", title)
            addProperty("perpage", 5)
        }.toString()

        fun parseChart(json: String): List<CatalogEntry> = results(json).mapNotNull { r ->
            val rec = r.get("record")?.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
            val id = rec.str("series_id") ?: return@mapNotNull null
            val title = rec.str("title")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            CatalogEntry(
                provider = CatalogProvider.MANGAUPDATES,
                id = id,
                title = title,
                coverUrl = rec.get("image")?.takeIf { it.isJsonObject }?.asJsonObject
                    ?.get("url")?.takeIf { it.isJsonObject }?.asJsonObject?.str("original"),
                format = rec.str("type"),
                genres = rec.get("genres")?.takeIf { it.isJsonArray }?.asJsonArray
                    ?.mapNotNull { g -> g.takeIf { it.isJsonObject }?.asJsonObject?.str("genre") }.orEmpty(),
                siteUrl = rec.str("url"),
            )
        }

        /** series_id of the first hit whose title or hit_title normalizes equal to [query] and whose type fits. */
        fun pickSeriesId(json: String, query: String, comic: Boolean): String? {
            val q = normalizeTitle(query)
            if (q.isEmpty()) return null
            return results(json).firstNotNullOfOrNull { r ->
                val rec = r.get("record")?.takeIf { it.isJsonObject }?.asJsonObject ?: return@firstNotNullOfOrNull null
                if ((rec.str("type") == "Novel") == comic) return@firstNotNullOfOrNull null
                val names = listOfNotNull(rec.str("title"), r.str("hit_title"))
                if (names.none { normalizeTitle(it) == q }) null else rec.str("series_id")
            }
        }

        fun parseAssociated(json: String): List<String> {
            val o = JsonParser.parseString(json).asJsonObject
            val title = o.str("title")
            val assoc = o.get("associated")?.takeIf { it.isJsonArray }?.asJsonArray
                ?.mapNotNull { a -> a.takeIf { it.isJsonObject }?.asJsonObject?.str("title") }.orEmpty()
            return (listOfNotNull(title) + assoc).map { it.trim() }.filter { it.isNotEmpty() }
        }

        private fun results(json: String): List<JsonObject> =
            JsonParser.parseString(json).asJsonObject.get("results")?.takeIf { it.isJsonArray }?.asJsonArray
                ?.mapNotNull { it.takeIf { e -> e.isJsonObject }?.asJsonObject }.orEmpty()

        private fun JsonObject.str(k: String): String? = get(k)?.takeIf { it.isJsonPrimitive }?.asString
    }
}
