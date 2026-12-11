package com.abhinavxt.novelforge.data

import android.content.Context
import android.content.SharedPreferences

/** Chapter list filters, combined with AND. All false shows everything. */
data class ChapterFilters(
    val unread: Boolean = false,
    val downloaded: Boolean = false,
    val bookmarked: Boolean = false
) {
    val isActive: Boolean get() = unread || downloaded || bookmarked
}

/** Per book: which way the chapter list is ordered (ascending unless flipped) and the scanlator group choices. */
class ChapterSortPrefs(private val prefs: SharedPreferences) {

    constructor(context: Context) : this(context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))

    fun isDescending(novelId: String): Boolean = prefs.getBoolean(key(novelId), false)

    fun setDescending(novelId: String, descending: Boolean) {
        prefs.edit().apply { if (descending) putBoolean(key(novelId), true) else remove(key(novelId)) }.apply()
    }

    fun sortMode(novelId: String): ChapterSortMode =
        when (prefs.getString("mode_$novelId", null)) {
            "number" -> ChapterSortMode.NUMBER
            "date" -> ChapterSortMode.DATE
            else -> ChapterSortMode.SOURCE
        }

    fun setSortMode(novelId: String, mode: ChapterSortMode) {
        prefs.edit().apply {
            when (mode) {
                ChapterSortMode.NUMBER -> putString("mode_$novelId", "number")
                ChapterSortMode.DATE -> putString("mode_$novelId", "date")
                ChapterSortMode.SOURCE -> remove("mode_$novelId")
            }
        }.apply()
    }

    fun groupPrefs(novelId: String): GroupPrefs = GroupPrefs(
        hidden = prefs.getString("hidden_$novelId", null)?.split(SEP)?.filter { it.isNotEmpty() }?.toSet().orEmpty(),
        preferred = prefs.getString("pref_$novelId", null)?.split(SEP)?.filter { it.isNotEmpty() }.orEmpty(),
        dedupe = prefs.getBoolean("dedupe_$novelId", false)
    )

    fun setGroupPrefs(novelId: String, value: GroupPrefs) {
        prefs.edit().apply {
            if (value.hidden.isEmpty()) remove("hidden_$novelId") else putString("hidden_$novelId", value.hidden.joinToString(SEP))
            if (value.preferred.isEmpty()) remove("pref_$novelId") else putString("pref_$novelId", value.preferred.joinToString(SEP))
            if (value.dedupe) putBoolean("dedupe_$novelId", true) else remove("dedupe_$novelId")
        }.apply()
    }

    fun filters(novelId: String): ChapterFilters = ChapterFilters(
        unread = prefs.getBoolean("f_unread_$novelId", false),
        downloaded = prefs.getBoolean("f_dl_$novelId", false),
        bookmarked = prefs.getBoolean("f_bm_$novelId", false)
    )

    fun setFilters(novelId: String, f: ChapterFilters) {
        prefs.edit().apply {
            if (f.unread) putBoolean("f_unread_$novelId", true) else remove("f_unread_$novelId")
            if (f.downloaded) putBoolean("f_dl_$novelId", true) else remove("f_dl_$novelId")
            if (f.bookmarked) putBoolean("f_bm_$novelId", true) else remove("f_bm_$novelId")
        }.apply()
    }

    /** Global (not per book): what a chapter row shows as its title. */
    fun titleMode(): ChapterTitleMode =
        ChapterTitleMode.entries.firstOrNull { it.name == prefs.getString("title_mode", null) } ?: ChapterTitleMode.TITLE_AND_NUMBER

    fun setTitleMode(mode: ChapterTitleMode) {
        prefs.edit().apply { if (mode == ChapterTitleMode.TITLE_AND_NUMBER) remove("title_mode") else putString("title_mode", mode.name) }.apply()
    }

    /** Global: whether the chapter list inserts a header before each volume found in the titles. */
    fun groupByVolume(): Boolean = prefs.getBoolean("group_volumes", false)

    fun setGroupByVolume(on: Boolean) {
        prefs.edit().apply { if (on) putBoolean("group_volumes", true) else remove("group_volumes") }.apply()
    }

    private fun key(novelId: String) = "desc_$novelId"

    companion object {
        const val PREFS_NAME = "chapter_sort"
        private const val SEP = "\n"
    }
}
