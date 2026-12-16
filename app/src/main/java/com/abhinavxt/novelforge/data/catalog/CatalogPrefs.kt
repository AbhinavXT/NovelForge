package com.abhinavxt.novelforge.data.catalog

import android.content.Context
import android.content.SharedPreferences

/** The one switch for the public catalogs. Off by default; with it off nothing in this package makes a request. */
class CatalogPrefs(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE))

    var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, false)
        set(v) = prefs.edit().putBoolean(KEY_ENABLED, v).apply()

    private companion object {
        const val PREFS = "catalog_prefs"
        const val KEY_ENABLED = "catalogs_enabled"
    }
}
