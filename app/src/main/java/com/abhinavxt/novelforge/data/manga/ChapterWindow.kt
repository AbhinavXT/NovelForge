package com.abhinavxt.novelforge.data.manga

import com.abhinavxt.novelforge.data.model.Chapter

/** Pages of the last loaded chapter left before the next chapter is appended to the strip. */
const val PREFETCH_LAST_PAGES = 5

/** Most chapters held at once: previous, current, next. */
const val MAX_WINDOW_CHAPTERS = 3

/** Where a window chapter is in loading. */
sealed interface WindowStatus {
    /** Its page list has not resolved yet. */
    data object Listing : WindowStatus
    data object Ready : WindowStatus
    data class Failed(val message: String) : WindowStatus
}

/** A chapter held by the window. [loads] is true when its pages are fetched over the network. */
data class WindowChapter(
    val chapterId: String,
    val number: Int,
    val loads: Boolean = true,
    val status: WindowStatus = WindowStatus.Listing
)

/** The chapters held in memory, ascending by reading order, at most [MAX_WINDOW_CHAPTERS]. */
data class ChapterWindow(val chapters: List<WindowChapter> = emptyList()) {
    val ids: List<String> get() = chapters.map { it.chapterId }

    fun indexOf(chapterId: String): Int = chapters.indexOfFirst { it.chapterId == chapterId }

    /**
     * Adds [chapter] after the last one; already present: replaced in place. Over the maximum, the earliest
     * chapters are dropped, but never [keepId] (the visible chapter) or anything after it.
     */
    fun append(chapter: WindowChapter, keepId: String? = null): ChapterWindow {
        if (indexOf(chapter.chapterId) >= 0) return replace(chapter)
        var list = chapters + chapter
        while (list.size > MAX_WINDOW_CHAPTERS && list.first().chapterId != keepId) list = list.drop(1)
        return ChapterWindow(list)
    }

    /** Replaces the chapter with the same id (status changed); no-op when absent. */
    fun replace(chapter: WindowChapter): ChapterWindow =
        ChapterWindow(chapters.map { if (it.chapterId == chapter.chapterId) chapter else it })

    /** Drops [ids] from the window. */
    fun remove(ids: Collection<String>): ChapterWindow = ChapterWindow(chapters.filter { it.chapterId !in ids })

    /** A hard jump: the window becomes just [chapter]. */
    fun reset(chapter: WindowChapter): ChapterWindow = ChapterWindow(listOf(chapter))
}

/** A loaded chapter's place in the flat page list. */
data class ChapterSegment(val chapterId: String, val number: Int, val firstIndex: Int, val size: Int) {
    val endIndex: Int get() = firstIndex + size
}

/** A page addressed by chapter and index inside it; stable when earlier chapters are unloaded. */
data class PageKey(val chapterId: String, val pageIndex: Int)

/** Lays chapters out back to back as segments: [chapters] are (id, number, page count) in reading order. */
fun layoutSegments(chapters: List<Triple<String, Int, Int>>): List<ChapterSegment> {
    var first = 0
    return chapters.map { (id, number, size) ->
        ChapterSegment(id, number, first, size).also { first += size }
    }
}

/** Every page of [segments] in order. */
fun flattenPages(segments: List<ChapterSegment>): List<PageKey> =
    segments.flatMap { s -> (0 until s.size).map { PageKey(s.chapterId, it) } }

/** Flat index of the page ([chapterId], [pageIndex]), or -1 when its chapter is not loaded or it is out of range. */
fun flatIndexOf(segments: List<ChapterSegment>, chapterId: String, pageIndex: Int): Int {
    val s = segments.firstOrNull { it.chapterId == chapterId } ?: return -1
    return if (pageIndex in 0 until s.size) s.firstIndex + pageIndex else -1
}

/** The segment holding flat [index], or null. */
fun segmentAtFlatIndex(segments: List<ChapterSegment>, index: Int): ChapterSegment? =
    segments.firstOrNull { index >= it.firstIndex && index < it.endIndex }

/** The page at flat [index], or null when out of range. */
fun keyAtFlatIndex(segments: List<ChapterSegment>, index: Int): PageKey? =
    segmentAtFlatIndex(segments, index)?.let { PageKey(it.chapterId, index - it.firstIndex) }

/**
 * Whether to open the next chapter now. [visiblePage] is the visible page's index inside the last loaded
 * chapter, which has [lastSegmentSize] pages. Wi-Fi-only on a metered link waits until the tail card shows.
 */
fun shouldAppend(
    visiblePage: Int,
    lastSegmentSize: Int,
    threshold: Int = PREFETCH_LAST_PAGES,
    hasNext: Boolean,
    wifiOnlyAndMetered: Boolean,
    tailCardVisible: Boolean
): Boolean {
    if (!hasNext) return false
    if (wifiOnlyAndMetered) return tailCardVisible
    return tailCardVisible || (lastSegmentSize > 0 && visiblePage >= lastSegmentSize - threshold)
}

/**
 * Chapters to unload when [newVisible] becomes the visible chapter: those two or more places before it, keeping
 * the one directly before. Empty when [newVisible] is not in the window.
 */
fun unloadSet(window: ChapterWindow, newVisible: String): List<String> {
    val at = window.indexOf(newVisible)
    if (at < 0) return emptyList()
    return window.chapters.take(maxOf(0, at - 1)).map { it.chapterId }
}

/** What follows the last loaded chapter in the strip. */
sealed interface TailState {
    /** No tail card (local comics, or the strip is not chapter based). */
    data object None : TailState
    /** A next chapter exists but is not appended yet; the card offers to load it. */
    data class Next(val chapterId: String? = null, val number: Int? = null) : TailState
    data class Loading(val number: Int) : TailState
    data class Failed(val chapterId: String, val message: String) : TailState
    /** The series ends here. */
    data object End : TailState
}

/**
 * The chapter next to [fromId] in [all] (reading order) in direction [step] (1 or -1) that is in [visibleIds].
 * [fromId] itself need not be visible (an explicitly opened hidden chapter): the walk starts from its place in the
 * full order. Null when [fromId] is unknown or nothing visible lies that way.
 */
fun visibleNeighbour(all: List<Chapter>, visibleIds: Set<String>, fromId: String, step: Int): Chapter? {
    val from = all.indexOfFirst { it.id == fromId }
    if (from < 0) return null
    var i = from + step
    while (i in all.indices) {
        if (all[i].id in visibleIds) return all[i]
        i += step
    }
    return null
}
