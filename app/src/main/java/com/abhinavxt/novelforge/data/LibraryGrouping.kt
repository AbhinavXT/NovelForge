package com.abhinavxt.novelforge.data

import com.abhinavxt.novelforge.data.database.ReadingStatus
import com.abhinavxt.novelforge.data.model.Novel

/** What the Library's chip row groups by. Categories is the stored, user-made grouping. */
enum class LibraryGroupBy(val label: String) {
    CATEGORIES("Categories"),
    SOURCE("Source"),
    STATUS("Reading status"),
    TYPE("Type")
}

/** One computed group: [key] is stable for selection, [label] is what the chip shows. */
data class LibraryGroup(val key: String, val label: String, val novelIds: List<String>)

const val IMPORTED_LABEL = "Imported"
const val UNKNOWN_SOURCE_LABEL = "Unknown source"
const val NO_STATUS_LABEL = "No status"

/**
 * Splits [novels] into groups for the chip row, ordered by label with empty groups
 * dropped (a group only exists because a book falls in it). [sourceName] returns the
 * source's display name, or null when the source is not installed. [statusOf] returns
 * the book's shelf, or null when it has none. Categories are stored, not computed, so
 * that mode returns no groups.
 */
fun groupsFor(
    novels: List<Novel>,
    mode: LibraryGroupBy,
    sourceName: (Novel) -> String?,
    statusOf: (Novel) -> ReadingStatus? = { null }
): List<LibraryGroup> {
    if (mode == LibraryGroupBy.CATEGORIES) return emptyList()
    val byLabel = linkedMapOf<String, MutableList<String>>()
    for (novel in novels) {
        val label = when (mode) {
            LibraryGroupBy.SOURCE ->
                if (novel.source == "local") IMPORTED_LABEL
                else sourceName(novel)?.takeIf { it.isNotBlank() } ?: UNKNOWN_SOURCE_LABEL
            LibraryGroupBy.STATUS -> statusOf(novel)?.displayName ?: NO_STATUS_LABEL
            LibraryGroupBy.TYPE -> if (novel.contentType == "MANGA") "Comics" else "Books"
            LibraryGroupBy.CATEGORIES -> continue
        }
        byLabel.getOrPut(label) { mutableListOf() }.add(novel.id)
    }
    return byLabel.entries
        .sortedBy { it.key.lowercase() }
        .map { LibraryGroup(key = it.key, label = it.key, novelIds = it.value) }
}
