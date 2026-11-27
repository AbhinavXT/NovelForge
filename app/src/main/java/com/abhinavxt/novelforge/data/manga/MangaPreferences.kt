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

    private companion object {
        const val KEY_DEFAULT_MODE = "default_reader_mode"
    }
}
