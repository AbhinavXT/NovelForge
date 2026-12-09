package com.abhinavxt.novelforge.data.importer

import com.abhinavxt.novelforge.data.model.Chapter
import com.abhinavxt.novelforge.ui.viewmodel.MarkResult
import com.abhinavxt.novelforge.ui.viewmodel.markReadTarget
import kotlin.math.abs
import kotlin.math.floor

/**
 * Where the reading position goes. [completed] means the last chapter was read: use the mark-all-read rule
 * (position on the last chapter, status Completed). Otherwise [chapter] is where reading resumes at [pageIndex].
 */
data class ImportPointer(val chapter: Chapter, val pageIndex: Int, val completed: Boolean)

private fun urlMatches(foreign: String, local: String): Boolean {
    if (foreign.isEmpty() || local.isEmpty()) return false
    if (foreign == local) return true
    val f = foreign.trimEnd('/')
    val l = local.trimEnd('/')
    if (f.isEmpty() || l.isEmpty()) return false
    return (l.endsWith(f) && (f.startsWith("/") || l[l.length - f.length - 1] == '/')) ||
        (f.endsWith(l) && (l.startsWith("/") || f[f.length - l.length - 1] == '/'))
}

/** NovelForge chapter for a foreign one: url suffix first, then the declared chapterNumber exactly, then floor(number) == Chapter.number. */
internal fun matchChapter(fc: ForeignChapter, chapters: List<Chapter>): Chapter? {
    fc.url?.let { u -> chapters.firstOrNull { urlMatches(u, it.url) }?.let { return it } }
    val n = fc.number ?: return null
    if (n < 0f) return null
    chapters.firstOrNull { c -> c.chapterNumber?.let { abs(it - n) < 1e-4 } == true }?.let { return it }
    val whole = floor(n).toInt()
    return chapters.firstOrNull { it.number == whole }
}

/** Null when the entry carries no read data or nothing matches. */
fun importPointer(entry: ForeignEntry, chapters: List<Chapter>): ImportPointer? {
    if (chapters.isEmpty()) return null
    if (entry.chapters.isEmpty()) {
        val pct = entry.progressPercent
        if (pct == null || pct < 0f || pct > 1f) return null
        if (pct >= 1f) return ImportPointer(chapters.last(), 0, true)
        val idx = floor(pct * chapters.size).toInt().coerceIn(0, chapters.size - 1)
        return ImportPointer(chapters[idx], 0, false)
    }
    val read = entry.chapters.filter { it.read }.mapNotNull { matchChapter(it, chapters) }
    val highestRead = read.maxWithOrNull(compareBy<Chapter> { it.number }.thenBy { chapters.indexOf(it) })
    val inProgress = entry.chapters.filter { !it.read && (it.lastPage ?: 0) > 0 }.mapNotNull { fc ->
        matchChapter(fc, chapters)?.let { it to fc.lastPage!! }
    }.filter { (c, _) -> highestRead == null || c.number > highestRead.number }
        .maxByOrNull { it.first.number }

    if (inProgress != null) return ImportPointer(inProgress.first, inProgress.second, false)
    if (highestRead == null) return null
    return when (val r = markReadTarget(chapters, highestRead)) {
        is MarkResult.MovePointer -> ImportPointer(r.chapter, 0, false)
        else -> ImportPointer(chapters.last(), 0, true)
    }
}

/** Chapters of [chapters] that the foreign entry had bookmarked. */
fun importBookmarks(entry: ForeignEntry, chapters: List<Chapter>): List<Chapter> =
    entry.chapters.filter { it.bookmark }.mapNotNull { matchChapter(it, chapters) }.distinctBy { it.id }
