package com.abhinavxt.novelforge.data.discovery

import android.content.Context
import android.content.SharedPreferences

/** Preferences for saved searches. Everything stays on the device. */
class WatchPrefs(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE))

    /** The daily run waits for an unmetered network; same default as recommendations. */
    var wifiOnly: Boolean
        get() = prefs.getBoolean(KEY_WIFI_ONLY, true)
        set(v) = prefs.edit().putBoolean(KEY_WIFI_ONLY, v).apply()

    companion object {
        const val PREFS = "watch_prefs"
        const val KEY_WIFI_ONLY = "watch_wifi_only"
    }
}
