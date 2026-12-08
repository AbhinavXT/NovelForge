package com.abhinavxt.novelforge.data

import android.content.Context

/** One comic series in the Comics history tab, taken from its reading_progress row. */
data class ComicHistoryRow(
    val novelId: String,
    val title: String,
    val coverUrl: String?,
    val chapterId: String,
    val chapterUrl: String,
    val chapterNumber: Int,
    val chapterTitle: String?,
    /** 1-based source page. */
    val page: Int,
    val lastReadAt: Long
)

/**
 * Rows still shown, newest first. A row is hidden while its lastReadAt is not newer than the
 * time stored when the user removed it, so reading again brings it back. Rows with no read time (marked
 * read or unread but never opened) are left out.
 */
fun visibleHistory(rows: List<ComicHistoryRow>, hidden: Map<String, Long>): List<ComicHistoryRow> =
    rows.filter { it.lastReadAt > 0 }.filter { row -> hidden[row.novelId]?.let { row.lastReadAt > it } ?: true }
        .sortedByDescending { it.lastReadAt }

/** Removal marks for the history list; reading progress and stats are never touched. */
class HistoryHiddenStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun all(): Map<String, Long> = prefs.all.mapNotNull { (k, v) ->
        if (k.startsWith(KEY_PREFIX) && v is Long) k.removePrefix(KEY_PREFIX) to v else null
    }.toMap()

    fun hide(novelId: String, lastReadAt: Long) {
        prefs.edit().putLong(KEY_PREFIX + novelId, lastReadAt).apply()
    }

    private companion object {
        const val PREFS = "history_hidden"
        const val KEY_PREFIX = "history_hidden_"
    }
}
