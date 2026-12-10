package com.abhinavxt.novelforge.data.recs

import android.content.Context
import android.content.SharedPreferences

/** Preferences for the Recommended feature. Everything stays on the device. */
class RecPrefs(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE))

    /** The rail is on by default; turning it off cancels the work and clears the cache. */
    var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, true)
        set(v) = prefs.edit().putBoolean(KEY_ENABLED, v).apply()

    /** True once the user has tapped "Find recommendations"; the daily worker is only scheduled after that. */
    var firstRunDone: Boolean
        get() = prefs.getBoolean(KEY_FIRST_RUN_DONE, false)
        set(v) = prefs.edit().putBoolean(KEY_FIRST_RUN_DONE, v).apply()

    var wifiOnly: Boolean
        get() = prefs.getBoolean(KEY_WIFI_ONLY, true)
        set(v) = prefs.edit().putBoolean(KEY_WIFI_ONLY, v).apply()

    /** NSFW sources are excluded (as candidates and as seeds) unless this is on. */
    var adultSources: Boolean
        get() = prefs.getBoolean(KEY_ADULT_SOURCES, false)
        set(v) = prefs.edit().putBoolean(KEY_ADULT_SOURCES, v).apply()

    /** JSON with the time and counts of the last run; null before the first one. */
    var lastRun: String?
        get() = prefs.getString(KEY_LAST_RUN, null)
        set(v) = prefs.edit().putString(KEY_LAST_RUN, v).apply()

    /** [Recommender.genreKey] keys of genres hidden from recommendations. */
    var blockedGenres: Set<String>
        get() = prefs.getStringSet(KEY_BLOCKED_GENRES, emptySet()).orEmpty().toSet()
        set(v) = prefs.edit().putStringSet(KEY_BLOCKED_GENRES, v.toSet()).apply()

    /** [Recommender.lang] codes recommendations may come from; empty = every language. */
    var allowedLanguages: Set<String>
        get() = prefs.getStringSet(KEY_LANGUAGES, emptySet()).orEmpty().toSet()
        set(v) = prefs.edit().putStringSet(KEY_LANGUAGES, v.toSet()).apply()

    /** The Recommended section on Home is folded to its header. */
    var collapsed: Boolean
        get() = prefs.getBoolean(KEY_COLLAPSED, false)
        set(v) = prefs.edit().putBoolean(KEY_COLLAPSED, v).apply()

    companion object {
        const val PREFS = "recs_prefs"
        const val KEY_ENABLED = "recs_enabled"
        const val KEY_FIRST_RUN_DONE = "recs_first_run_done"
        const val KEY_WIFI_ONLY = "recs_wifi_only"
        const val KEY_ADULT_SOURCES = "recs_adult_sources"
        const val KEY_BLOCKED_GENRES = "recs_blocked_genres"
        const val KEY_LANGUAGES = "recs_languages"
        const val KEY_COLLAPSED = "recs_collapsed"
        const val KEY_LAST_RUN = "recs_last_run"
    }
}
