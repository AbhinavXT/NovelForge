package com.abhinavxt.novelforge.data.manga

import android.content.Context

/** App-wide manga defaults. The settings UI arrives with a later task; for now it is only read. */
class MangaPreferences(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("manga_prefs", Context.MODE_PRIVATE)

    /** Name of a [MangaReaderMode], or null when the user never chose one. */
    var defaultReaderMode: String?
        get() = prefs.getString(KEY_DEFAULT_MODE, null)
        set(value) = prefs.edit().apply {
            if (value == null) remove(KEY_DEFAULT_MODE) else putString(KEY_DEFAULT_MODE, value)
        }.apply()

    /** Fallback direction for legacy plain-SPREAD data; new spread choices store SPREAD_RTL or SPREAD_LTR per book. Null = never chosen. */
    var spreadRtl: Boolean?
        get() = if (prefs.contains(KEY_SPREAD_RTL)) prefs.getBoolean(KEY_SPREAD_RTL, false) else null
        set(value) = prefs.edit().apply {
            if (value == null) remove(KEY_SPREAD_RTL) else putBoolean(KEY_SPREAD_RTL, value)
        }.apply()

    /** Keep the first page of a book on its own when pairing spreads. */
    var spreadCoverAlone: Boolean
        get() = prefs.getBoolean(KEY_COVER_ALONE, true)
        set(value) = prefs.edit().putBoolean(KEY_COVER_ALONE, value).apply()

    private companion object {
        const val KEY_SPREAD_RTL = "spread_rtl"
        const val KEY_COVER_ALONE = "spread_cover_alone"
        const val KEY_DEFAULT_MODE = "default_reader_mode"
    }
}
