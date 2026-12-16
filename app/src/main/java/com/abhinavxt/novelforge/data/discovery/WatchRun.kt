package com.abhinavxt.novelforge.data.discovery

import com.abhinavxt.novelforge.data.database.SavedSearchSeenEntity
import com.abhinavxt.novelforge.data.model.NovelPreview
import com.abhinavxt.novelforge.ui.viewmodel.FilterVerdict
import com.abhinavxt.novelforge.ui.viewmodel.decodeCrossFilters
import com.abhinavxt.novelforge.ui.viewmodel.verdictOf

/** One book a watch found, with the content type of the source it came from. */
data class WatchHit(
    val novelId: String,
    val sourceId: String,
    val title: String,
    val author: String,
    val coverUrl: String?,
    val contentType: String,
    /** What the source said at list time; null / empty when it did not (used by a saved search's filters). */
    val status: String? = null,
    val chapterCount: Int? = null,
    val genres: List<String> = emptyList()
) {
    val key: String get() = titleKey(contentType, title)
}

/**
 * Applies the filters saved with a search ([filtersJson], as written by `encodeCrossFilters`) to [hits] before new-match
 * detection. A hit that fails a filter is dropped; one the source gave too little about is kept only when the saved
 * filters say to show unknown ones. No or unreadable filters keep every hit.
 */
fun applySavedFilters(filtersJson: String?, hits: List<WatchHit>): List<WatchHit> {
    val f = decodeCrossFilters(filtersJson)
    if (!f.active) return hits
    return hits.filter {
        when (verdictOf(NovelPreview(it.novelId, it.title, it.author, it.coverUrl, "", it.sourceId, it.status, it.chapterCount, it.genres), f)) {
            FilterVerdict.PASS -> true
            FilterVerdict.UNKNOWN -> f.showUnknown
            FilterVerdict.FAIL -> false
        }
    }
}

/** [store] goes into the seen-set; [newHits] is what the user is told about (empty on a watch's first run). */
data class WatchOutcome(val store: List<SavedSearchSeenEntity>, val newHits: List<SavedSearchSeenEntity>)

/** Source ids stored in [com.abhinavxt.novelforge.data.database.SavedSearchEntity.seededSources]. */
fun parseSeeded(raw: String?): Set<String> = raw.orEmpty().split('\n').filter { it.isNotBlank() }.toSet()

/**
 * New-match detection, seeded per source: a hit from a source not in [seeded] is stored silently (firstSeenAt 0, so it
 * never counts as new). Hits from seeded sources are reported when their key is neither in [seen] nor in [owned]
 * (library, merge members, Not interested); owned hits are not stored.
 */
fun evaluateWatch(searchId: Long, seeded: Set<String>, hits: List<WatchHit>, seen: Set<String>, owned: Set<String>, now: Long): WatchOutcome {
    // Seeded sources first, so a book any seeded source reports as new is not swallowed by an unseeded copy.
    val distinct = hits.sortedBy { if (it.sourceId in seeded) 0 else 1 }.distinctBy { it.key }
    fun row(h: WatchHit, at: Long) =
        SavedSearchSeenEntity(searchId, h.key, h.novelId, h.sourceId, h.title, h.author, h.coverUrl, at)
    val silent = distinct.filter { it.sourceId !in seeded }
    val fresh = distinct.filter { it.sourceId in seeded && it.key !in seen && it.key !in owned }.map { row(it, now) }
    return WatchOutcome(silent.map { row(it, 0L) } + fresh, fresh)
}

/** Title and body of the one notification of a run; [perWatch] pairs a watch's label with its new count (zero counts ignored). */
fun watchNotificationText(perWatch: List<Pair<String, Int>>): Pair<String, String>? {
    val hit = perWatch.filter { it.second > 0 }
    if (hit.isEmpty()) return null
    val total = hit.sumOf { it.second }
    val title = if (hit.size == 1) "$total new ${if (total == 1) "match" else "matches"} for '${hit[0].first}'"
    else "$total new across ${hit.size} saved searches"
    return title to hit.joinToString("\n") { "${it.first}: ${it.second}" }
}
