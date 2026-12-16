package com.abhinavxt.novelforge.data.catalog

import com.abhinavxt.novelforge.data.normalizeTitle
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.Calendar

/** An AniList media record reduced to what alternative-title matching needs. */
data class AniListMatch(val format: String?, val titles: List<String>)

/**
 * Anonymous AniList GraphQL client. Every call checks [enabled] first and throws [CatalogDisabled] when the
 * Settings toggle is off, before any request exists. Variables carry only sort/format/country/date or one title.
 */
class AniListClient(
    private val transport: CatalogTransport,
    private val enabled: () -> Boolean,
) {
    suspend fun chart(type: ChartType, kind: ChartKind, today: Calendar): List<CatalogEntry> {
        if (!enabled()) throw CatalogDisabled()
        return parseChart(transport.send(request(chartBody(type, kind, today))))
    }

    /** The best-matching AniList record whose title or synonym equals [title] once normalized, else null. */
    suspend fun findTitles(title: String, comic: Boolean): AniListMatch? {
        if (!enabled()) throw CatalogDisabled()
        return parseAltMatch(transport.send(request(altBody(title))), title, comic)
    }

    private fun request(body: String) = Request.Builder()
        .url("https://${CatalogHttp.ANILIST_HOST}/")
        .post(body.toRequestBody("application/json".toMediaType()))
        .build()

    companion object {
        const val CHART_QUERY = "query Chart(\$page:Int,\$sort:[MediaSort],\$format:MediaFormat,\$country:CountryCode,\$after:FuzzyDateInt){" +
            "Page(page:\$page,perPage:30){media(type:MANGA,format:\$format,countryOfOrigin:\$country,sort:\$sort," +
            "startDate_greater:\$after,isAdult:false){id siteUrl format status chapters countryOfOrigin genres synonyms " +
            "title{romaji english native} coverImage{large}}}}"
        const val ALT_QUERY = "query Alt(\$search:String){Page(perPage:5){media(type:MANGA,search:\$search,isAdult:false)" +
            "{id format countryOfOrigin synonyms title{romaji english native}}}}"

        fun chartBody(type: ChartType, kind: ChartKind, today: Calendar): String {
            val vars = JsonObject()
            vars.addProperty("page", 1)
            vars.add("sort", JsonArray().apply { add(if (kind == ChartKind.TRENDING) "TRENDING_DESC" else "POPULARITY_DESC") })
            when (type) {
                ChartType.MANGA -> { vars.addProperty("format", "MANGA"); vars.addProperty("country", "JP") }
                ChartType.MANHWA -> { vars.addProperty("format", "MANGA"); vars.addProperty("country", "KR") }
                ChartType.MANHUA -> { vars.addProperty("format", "MANGA"); vars.addProperty("country", "CN") }
                ChartType.LIGHT_NOVEL -> vars.addProperty("format", "NOVEL")
            }
            if (kind == ChartKind.SEASONAL) vars.addProperty("after", seasonStartAfter(today))
            return JsonObject().apply { addProperty("query", CHART_QUERY); add("variables", vars) }.toString()
        }

        fun altBody(title: String): String {
            val vars = JsonObject().apply { addProperty("search", title) }
            return JsonObject().apply { addProperty("query", ALT_QUERY); add("variables", vars) }.toString()
        }

        /** FuzzyDateInt (YYYYMMDD) of the day before this calendar quarter began; `startDate_greater` is exclusive. */
        fun seasonStartAfter(today: Calendar): Int {
            val c = Calendar.getInstance().apply {
                clear()
                set(today.get(Calendar.YEAR), today.get(Calendar.MONTH) / 3 * 3, 1)
                add(Calendar.DAY_OF_MONTH, -1)
            }
            return c.get(Calendar.YEAR) * 10000 + (c.get(Calendar.MONTH) + 1) * 100 + c.get(Calendar.DAY_OF_MONTH)
        }

        fun parseChart(json: String): List<CatalogEntry> = media(json).mapNotNull { m ->
            val id = m.str("id") ?: return@mapNotNull null
            val titles = titlesOf(m)
            val title = titles.firstOrNull() ?: return@mapNotNull null
            CatalogEntry(
                provider = CatalogProvider.ANILIST,
                id = id,
                title = title,
                altTitles = titles.drop(1).take(6),
                coverUrl = m.obj("coverImage")?.str("large"),
                format = formatLabel(m.str("format"), m.str("countryOfOrigin")),
                status = statusLabel(m.str("status")),
                chapters = m.get("chapters")?.takeIf { it.isJsonPrimitive }?.asInt,
                genres = m.get("genres")?.takeIf { it.isJsonArray }?.asJsonArray?.mapNotNull { it.asStringOrNull() }.orEmpty(),
                siteUrl = m.str("siteUrl"),
            )
        }

        fun parseAltMatch(json: String, query: String, comic: Boolean): AniListMatch? {
            val q = normalizeTitle(query)
            if (q.isEmpty()) return null
            return media(json).firstNotNullOfOrNull { m ->
                val format = m.str("format")
                if ((format == "NOVEL") == comic) return@firstNotNullOfOrNull null
                val titles = titlesOf(m)
                if (titles.none { normalizeTitle(it) == q }) null else AniListMatch(format, titles)
            }
        }

        private fun media(json: String): List<JsonObject> {
            val arr = JsonParser.parseString(json).asJsonObject.obj("data")?.obj("Page")?.get("media")
            return arr?.takeIf { it.isJsonArray }?.asJsonArray?.mapNotNull { it.takeIf { e -> e.isJsonObject }?.asJsonObject }.orEmpty()
        }

        /** english, romaji, native, then synonyms; blanks and normalized duplicates removed. */
        private fun titlesOf(m: JsonObject): List<String> {
            val t = m.obj("title")
            val all = listOfNotNull(t?.str("english"), t?.str("romaji"), t?.str("native")) +
                (m.get("synonyms")?.takeIf { it.isJsonArray }?.asJsonArray?.mapNotNull { it.asStringOrNull() }.orEmpty())
            return all.map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { normalizeTitle(it).ifEmpty { it } }
        }

        private fun formatLabel(format: String?, country: String?): String? = when (format) {
            "NOVEL" -> "Light novel"
            "ONE_SHOT" -> "One shot"
            "MANGA" -> when (country) { "KR" -> "Manhwa"; "CN" -> "Manhua"; else -> "Manga" }
            else -> null
        }

        private fun statusLabel(s: String?): String? = when (s) {
            "RELEASING" -> "Ongoing"
            "FINISHED" -> "Completed"
            "HIATUS" -> "Hiatus"
            "CANCELLED" -> "Cancelled"
            "NOT_YET_RELEASED" -> "Not yet released"
            else -> null
        }

        private fun JsonElement.asStringOrNull(): String? = if (isJsonPrimitive) asString else null
        private fun JsonObject.obj(k: String): JsonObject? = get(k)?.takeIf { it.isJsonObject }?.asJsonObject
        private fun JsonObject.str(k: String): String? = get(k)?.takeIf { it.isJsonPrimitive }?.asString
    }
}
