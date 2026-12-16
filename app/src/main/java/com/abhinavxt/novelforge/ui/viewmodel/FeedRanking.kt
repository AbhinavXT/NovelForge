package com.abhinavxt.novelforge.ui.viewmodel

import com.abhinavxt.novelforge.data.discovery.sameBook
import com.abhinavxt.novelforge.data.model.NovelPreview

/** One book in the merged Popular list: listed by [sourceCount] of the feed's sources. */
data class RankedBook(
    val preview: NovelPreview,
    /** Names of the sources that list it, in the order they answered. */
    val sourceNames: List<String>,
    /** Best (lowest, 0-based) position in any source's list. */
    val bestPosition: Int,
) {
    val sourceCount: Int get() = sourceNames.size
}

/**
 * Merges the popular lists of several sources into one. A book listed by several sources
 * ([sameBook], same content type) is one entry. Order: most sources first, then best position,
 * then first-answering source; ties keep their order, so the list is stable between re-ranks.
 * Only [SourceSearchStatus.Found] rows count. [typeOf] gives a source's content type.
 */
fun rankAcrossSources(rows: List<FeedRow>, typeOf: (sourceId: String) -> String): List<RankedBook> {
    class Group(var preview: NovelPreview, val type: String, val names: MutableList<String>, var best: Int)

    val groups = ArrayList<Group>()
    for (row in rows) {
        val found = (row.status as? SourceSearchStatus.Found)?.novels ?: continue
        val type = typeOf(row.sourceId)
        found.forEachIndexed { position, novel ->
            if (novel.title.isBlank()) return@forEachIndexed
            val group = groups.firstOrNull { sameBook(it.preview, novel, it.type, type) }
            if (group == null) {
                groups += Group(novel, type, mutableListOf(row.sourceName), position)
            } else {
                // A source listing the same book twice still counts once.
                if (row.sourceName !in group.names) group.names += row.sourceName
                if (position < group.best) group.best = position
                if (group.preview.coverUrl == null && novel.coverUrl != null) {
                    group.preview = group.preview.copy(coverUrl = novel.coverUrl)
                }
            }
        }
    }
    return groups
        .sortedWith(compareByDescending<Group> { it.names.size }.thenBy { it.best })
        .map { RankedBook(it.preview, it.names.toList(), it.best) }
}
