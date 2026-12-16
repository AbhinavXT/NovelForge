package com.abhinavxt.novelforge.ui.viewmodel

import com.abhinavxt.novelforge.data.Tags
import com.abhinavxt.novelforge.data.discovery.BookStatus
import com.abhinavxt.novelforge.data.discovery.bookStatusOf
import com.abhinavxt.novelforge.data.model.NovelPreview
import com.google.gson.Gson

/**
 * Filters for Search all sources. A value the source did not give is "unknown": it is kept only
 * when [showUnknown], and then listed apart, never silently dropped.
 */
data class CrossFilters(
    val completedOnly: Boolean = false,
    val minChapters: Int? = null,
    /** Genres a result must carry (all of them); compared by [Tags.key]. */
    val include: Set<String> = emptySet(),
    /** Genres that remove a result, but only when its genres are known. */
    val exclude: Set<String> = emptySet(),
    val showUnknown: Boolean = true,
) {
    val active: Boolean
        get() = completedOnly || (minChapters ?: 0) > 0 || include.isNotEmpty() || exclude.isNotEmpty()
}

/** Status, chapter count and genres fetched from a book's page by "Check details". */
data class CheckedDetails(val status: String?, val chapterCount: Int?, val genres: List<String>)

enum class FilterVerdict { PASS, UNKNOWN, FAIL }

/** Applies [details] (keyed by novel id) over what the search result lacked. */
fun NovelPreview.withDetails(details: Map<String, CheckedDetails>): NovelPreview {
    val d = details[id] ?: return this
    return copy(
        status = status ?: d.status,
        chapterCount = chapterCount ?: d.chapterCount,
        genres = genres.ifEmpty { d.genres },
    )
}

/** True when a filter is on and this result lacks a value that filter needs. */
fun NovelPreview.hasUnknownForFilters(f: CrossFilters): Boolean =
    (f.completedOnly && bookStatusOf(status) == null) ||
        ((f.minChapters ?: 0) > 0 && chapterCount == null) ||
        (f.include.isNotEmpty() && genres.isEmpty())

fun verdictOf(p: NovelPreview, f: CrossFilters): FilterVerdict {
    var unknown = false
    if (f.completedOnly) {
        val s = bookStatusOf(p.status)
        if (s == null) unknown = true else if (s != BookStatus.COMPLETED) return FilterVerdict.FAIL
    }
    val min = f.minChapters ?: 0
    if (min > 0) {
        val c = p.chapterCount
        if (c == null) unknown = true else if (c < min) return FilterVerdict.FAIL
    }
    if (p.genres.isNotEmpty()) {
        val keys = p.genres.map(Tags::key).toSet()
        if (f.exclude.any { Tags.key(it) in keys }) return FilterVerdict.FAIL
        if (f.include.any { Tags.key(it) !in keys }) return FilterVerdict.FAIL
    } else if (f.include.isNotEmpty()) {
        unknown = true
    }
    return if (unknown) FilterVerdict.UNKNOWN else FilterVerdict.PASS
}

/** [shown] pass every active filter; [unknown] could not be checked (empty when showUnknown is off); [hidden] failed. */
data class FilteredGroups(val shown: List<TitleGroup>, val unknown: List<TitleGroup>, val hidden: Int)

/**
 * Splits [groups] by [filters], keeping input order within each part. A group passes when any of
 * its entries passes, is unknown when none passes but one is unknown; entries that fail are
 * dropped from a kept group.
 */
fun applyFilters(
    groups: List<TitleGroup>,
    filters: CrossFilters,
    details: Map<String, CheckedDetails> = emptyMap(),
): FilteredGroups {
    if (!filters.active) return FilteredGroups(groups, emptyList(), 0)
    val shown = ArrayList<TitleGroup>()
    val unknown = ArrayList<TitleGroup>()
    var hidden = 0
    for (g in groups) {
        val scored = g.entries.map { it to verdictOf(it.preview.withDetails(details), filters) }
        val kept = scored.filter { it.second != FilterVerdict.FAIL }.map { it.first }
        when {
            kept.isEmpty() -> hidden++
            scored.any { it.second == FilterVerdict.PASS } -> shown += g.copy(entries = kept)
            filters.showUnknown -> unknown += g.copy(entries = kept)
            else -> hidden++
        }
    }
    return FilteredGroups(shown, unknown, hidden)
}

/** Per-source view: the same rules on one source's results. Unknown ones are kept when showUnknown. */
fun filterPreviews(
    novels: List<NovelPreview>,
    filters: CrossFilters,
    details: Map<String, CheckedDetails> = emptyMap(),
): List<NovelPreview> {
    if (!filters.active) return novels
    return novels.filter {
        when (verdictOf(it.withDetails(details), filters)) {
            FilterVerdict.PASS -> true
            FilterVerdict.UNKNOWN -> filters.showUnknown
            FilterVerdict.FAIL -> false
        }
    }
}

/** Entries of [groups] that a filter needs a value for and that have not been checked yet, capped at [limit]; [failed] ones last. */
fun entriesToCheck(
    groups: List<TitleGroup>,
    filters: CrossFilters,
    details: Map<String, CheckedDetails>,
    limit: Int = CHECK_DETAILS_CAP,
    failed: Set<String> = emptySet(),
): List<GroupEntry> = groups.asSequence().flatMap { it.entries.asSequence() }
    .filter { it.preview.id !in details && it.preview.withDetails(details).hasUnknownForFilters(filters) }
    .distinctBy { it.preview.id }
    .toList()
    // Books not tried yet come before the ones that failed once, so a tap never loops on the same failures.
    .sortedBy { it.preview.id in failed }
    .take(limit)

const val CHECK_DETAILS_CAP = 20

/** Genres seen across [groups], by key, first spelling wins, for the filter sheet's chips. */
fun genresSeen(groups: List<TitleGroup>, details: Map<String, CheckedDetails> = emptyMap()): List<String> =
    Tags.distinct(groups.flatMap { g -> g.entries.flatMap { it.preview.withDetails(details).genres } })

private val gson = Gson()

fun encodeCrossFilters(f: CrossFilters): String = gson.toJson(f)

/** Tolerates empty or corrupt text (and null fields from older JSON): returns defaults. */
fun decodeCrossFilters(json: String?): CrossFilters {
    if (json.isNullOrBlank()) return CrossFilters()
    return try {
        val raw = gson.fromJson(json, CrossFilters::class.java) ?: return CrossFilters()
        @Suppress("USELESS_ELVIS")
        CrossFilters(
            raw.completedOnly, raw.minChapters,
            (raw.include as Set<String>?).orEmpty(), (raw.exclude as Set<String>?).orEmpty(), raw.showUnknown,
        )
    } catch (e: Exception) {
        CrossFilters()
    }
}
