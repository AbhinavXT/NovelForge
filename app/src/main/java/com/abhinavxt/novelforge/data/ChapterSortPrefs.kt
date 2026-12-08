package com.abhinavxt.novelforge.data

import android.content.Context
import android.content.SharedPreferences

/** Which way each book's chapter list is ordered. Ascending (chapter 1 first) unless the reader flipped it. */
class ChapterSortPrefs(private val prefs: SharedPreferences) {

    constructor(context: Context) : this(context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))

    fun isDescending(novelId: String): Boolean = prefs.getBoolean(key(novelId), false)

    fun setDescending(novelId: String, descending: Boolean) {
        prefs.edit().apply { if (descending) putBoolean(key(novelId), true) else remove(key(novelId)) }.apply()
    }

    private fun key(novelId: String) = "desc_$novelId"

    companion object {
        const val PREFS_NAME = "chapter_sort"
    }
}
