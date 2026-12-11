package com.abhinavxt.novelforge.data.source.plugin

// Per-source settings declared by a plugin (`preferences` export) and the
// values the user chose.
//
// Storage is one SharedPreferences file per plugin, `plugin_prefs_<sourceId>`.
// Values are String (text, select) or Boolean (switch). The plugin can only
// read them (`prefs.get` in JS); the settings screen is the only writer.
//
// Free of Android imports except [sharedPreferencesStore], so the model and
// the JS bridge can be unit-tested on the plain JVM.

import android.content.Context

enum class PluginPrefType(val key: String) {
    TEXT("text"),
    SWITCH("switch"),
    SELECT("select");

    companion object {
        fun fromKey(key: String?): PluginPrefType? = entries.firstOrNull { it.key == key }
    }
}

data class PluginPrefOption(val label: String, val value: String)

/**
 * One declared setting. [default] is a String for text/select and a Boolean for
 * switch; [options] is non-empty for select only.
 */
data class PluginPreference(
    val key: String,
    val type: PluginPrefType,
    val title: String,
    val summary: String?,
    val default: Any,
    val options: List<PluginPrefOption> = emptyList(),
) {
    /** True when [value] is a legal value for this setting. */
    fun accepts(value: Any?): Boolean = when (type) {
        PluginPrefType.TEXT -> value is String
        PluginPrefType.SWITCH -> value is Boolean
        PluginPrefType.SELECT -> value is String && options.any { it.value == value }
    }
}

/** Minimal key-value store for one plugin's settings. Values are String or Boolean. */
interface PluginPrefStore {
    /** The stored String or Boolean, or null when nothing is stored. */
    fun get(key: String): Any?
    fun put(key: String, value: Any)
    fun remove(key: String)
    fun clear()
}

/** In-memory store, for tests and for sources that have no Android context. */
class MemoryPluginPrefStore : PluginPrefStore {
    private val map = java.util.concurrent.ConcurrentHashMap<String, Any>()
    override fun get(key: String): Any? = map[key]
    override fun put(key: String, value: Any) { map[key] = value }
    override fun remove(key: String) { map.remove(key) }
    override fun clear() = map.clear()
}

/** App-owned per-source switch "Load through browser", stored next to the plugin's own keys. Plugins cannot declare `__` keys. */
const val BROWSER_PREF_KEY = "__nf_browser"

/** The stored "Load through browser" choice, or [default] (the plugin's `browserFetch`) when the user never chose. */
fun browserFetchOn(store: PluginPrefStore?, default: Boolean): Boolean =
    (store?.get(BROWSER_PREF_KEY) as? Boolean) ?: default

/** Name of the SharedPreferences file that holds a source's settings. */
fun pluginPrefsFileName(sourceId: String): String = "plugin_prefs_$sourceId"

/** The store backed by the plugin's own SharedPreferences file. */
fun sharedPreferencesStore(context: Context, sourceId: String): PluginPrefStore {
    val sp = context.applicationContext.getSharedPreferences(pluginPrefsFileName(sourceId), Context.MODE_PRIVATE)
    return object : PluginPrefStore {
        override fun get(key: String): Any? {
            if (!sp.contains(key)) return null
            return try { sp.getString(key, null) } catch (e: ClassCastException) {
                try { if (sp.contains(key)) sp.getBoolean(key, false) else null } catch (e2: ClassCastException) { null }
            }
        }
        override fun put(key: String, value: Any) {
            val e = sp.edit()
            when (value) {
                is String -> e.putString(key, value)
                is Boolean -> e.putBoolean(key, value)
                else -> throw IllegalArgumentException("unsupported preference value: ${value.javaClass.simpleName}")
            }
            e.apply()
        }
        override fun remove(key: String) { sp.edit().remove(key).apply() }
        override fun clear() { sp.edit().clear().apply() }
    }
}

/**
 * The typed view the settings screen uses: declared preferences plus the store.
 * Values stored with the wrong type (or a select value no longer offered) are
 * ignored and the default applies.
 */
class PluginPreferences(
    val declared: List<PluginPreference>,
    private val store: PluginPrefStore,
) {
    private fun find(key: String): PluginPreference? = declared.firstOrNull { it.key == key }

    /** Current value: the stored one if valid, else the declared default. Null for an unknown key. */
    fun get(key: String): Any? {
        val pref = find(key) ?: return null
        val stored = store.get(key)
        return if (pref.accepts(stored)) stored else pref.default
    }

    fun getString(key: String): String? = get(key) as? String
    fun getBoolean(key: String): Boolean? = get(key) as? Boolean

    /** True when the user has changed [key] from its default. */
    fun isCustomised(key: String): Boolean {
        val pref = find(key) ?: return false
        val stored = store.get(key)
        return pref.accepts(stored) && stored != pref.default
    }

    /** Stores [value]. Returns false (and stores nothing) for an unknown key or an illegal value. */
    fun set(key: String, value: Any): Boolean {
        val pref = find(key) ?: return false
        if (!pref.accepts(value)) return false
        store.put(key, value)
        return true
    }

    fun reset(key: String) = store.remove(key)

    fun resetAll() = store.clear()
}
