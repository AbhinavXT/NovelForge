package com.abhinavxt.novelforge.data.catalog

import java.io.IOException

enum class CatalogProvider(val label: String) { ANILIST("AniList"), MANGAUPDATES("MangaUpdates") }

/** What a chart lists. [comic] drives the search type when an entry is looked up on the user's sources. */
enum class ChartType(val label: String, val comic: Boolean) {
    MANGA("Manga", true),
    MANHWA("Manhwa", true),
    MANHUA("Manhua", true),
    LIGHT_NOVEL("Light novels", false),
}

/** Which ordering a chart uses. Not every provider offers every kind, see [CatalogProvider.kinds]. */
enum class ChartKind(val label: String) {
    TRENDING("Trending"),
    TOP("Top"),
    /** "Started this season": AniList seasons exist only for anime, so for print this is the current quarter. */
    SEASONAL("New this season"),
    WEEK("This week"),
    MONTH("This month"),
}

val CatalogProvider.kinds: List<ChartKind>
    get() = when (this) {
        CatalogProvider.ANILIST -> listOf(ChartKind.TRENDING, ChartKind.TOP, ChartKind.SEASONAL)
        CatalogProvider.MANGAUPDATES -> listOf(ChartKind.WEEK, ChartKind.MONTH)
    }

data class CatalogEntry(
    val provider: CatalogProvider,
    val id: String,
    val title: String,
    /** Every other title this catalog lists for the entry (already in the response, no extra request). */
    val altTitles: List<String> = emptyList(),
    val coverUrl: String? = null,
    val format: String? = null,
    val status: String? = null,
    val chapters: Int? = null,
    val genres: List<String> = emptyList(),
    val siteUrl: String? = null,
)

/** Thrown by every public catalog call while the Settings toggle is off. No request has been made. */
class CatalogDisabled : IOException("Public catalogs are turned off in Settings")

/** HTTP 429 from a catalog; [retryAfterSeconds] comes from Retry-After when present. */
class CatalogBusy(val retryAfterSeconds: Int?) : IOException("Busy, try again in ${retryAfterSeconds ?: 60} seconds")

class CatalogHttpError(val code: Int) : IOException("Catalog answered HTTP $code")
