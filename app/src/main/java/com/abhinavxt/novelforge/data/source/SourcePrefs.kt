package com.abhinavxt.novelforge.data.source

import android.content.Context
import com.abhinavxt.novelforge.data.server.ServerSource
import com.abhinavxt.novelforge.data.source.plugin.JsPluginSource
import com.abhinavxt.novelforge.data.translation.AiCompletions
import com.abhinavxt.novelforge.data.translation.TranslationConfig
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

/** A saved Browse filter combination for one source. Null = the provider's default. */
data class BrowsePreset(
    val name: String,
    val category: String? = null,
    val orderBy: String? = null,
    val tag: String? = null,
)

/** A preset checked against what the source offers today; [changed] when a value had to be dropped. */
data class ResolvedPreset(
    val category: String?,
    val orderBy: String?,
    val tag: String?,
    val changed: Boolean,
)

/** Language of a source: a plugin's declared language, "en" for everything else. */
fun sourceLanguage(source: Source): String =
    ((source as? JsPluginSource)?.plugin?.lang ?: "").trim().lowercase().ifEmpty { "en" }

/** A book is raw when its source language differs from the translation target (base codes; empty/"multi"/"all" never). */
fun isRaw(sourceLang: String, targetLang: String): Boolean {
    fun base(t: String) = t.trim().lowercase().substringBefore('-').substringBefore('_')
    val s = base(sourceLang)
    return s.isNotEmpty() && s != "multi" && s != "all" && s != base(targetLang)
}

/** Adding a raw book turns translation on only when an engine can actually run. */
fun shouldAutoTranslate(sourceLang: String, config: TranslationConfig): Boolean =
    isRaw(sourceLang, config.targetLanguage) && AiCompletions.canTranslate(config)

/** Distinct languages of [sources], English first, then alphabetical. */
fun availableLanguages(sources: List<Source>): List<String> =
    sources.map(::sourceLanguage).distinct().sortedWith(compareBy({ it != "en" }, { it }))

/** Sources a global search runs on: excluded ones never, and with [pinnedOnly] only pinned ones. */
fun <T> globalSearchSources(
    all: List<T>,
    id: (T) -> String,
    pinned: Set<String>,
    excluded: Set<String>,
    pinnedOnly: Boolean,
): List<T> = all.filter { id(it) !in excluded && (!pinnedOnly || id(it) in pinned) }

/** What a global search looks for. */
enum class SearchTypeFilter { ALL, NOVELS, COMICS }

/** A source's content type, or null when unknown (a plugin that failed to load). Komga/Kavita servers are comics; built-in sources are novels. */
fun sourceIsComic(source: Source): Boolean? = when (source) {
    is JsPluginSource -> source.declaredContentType?.let { it == "manga" }
    is ServerSource -> true
    else -> false
}

/** Sources the filter queries; a source of unknown type is only in ALL. Skipped sources are never searched. */
fun <T> filterSourcesByType(all: List<T>, filter: SearchTypeFilter, isComic: (T) -> Boolean?): List<T> =
    if (filter == SearchTypeFilter.ALL) all
    else all.filter { isComic(it) == (filter == SearchTypeFilter.COMICS) }

/** Drops preset values the source no longer offers (to null) and flags the preset as changed. */
fun resolvePreset(preset: BrowsePreset, filters: BrowseFilters): ResolvedPreset {
    fun check(value: String?, options: List<FilterOption>): String? =
        value?.takeIf { v -> options.any { it.value == v } }
    val category = check(preset.category, filters.categories)
    val orderBy = check(preset.orderBy, filters.orderBys)
    val tag = check(preset.tag, filters.tags)
    return ResolvedPreset(
        category, orderBy, tag,
        changed = category != preset.category || orderBy != preset.orderBy || tag != preset.tag,
    )
}

/** Adds [preset], replacing one with the same name (case-insensitive). Blank names are ignored. */
fun upsertPreset(list: List<BrowsePreset>, preset: BrowsePreset): List<BrowsePreset> {
    val name = preset.name.trim()
    if (name.isEmpty()) return list
    return list.filter { !it.name.equals(name, ignoreCase = true) } + preset.copy(name = name)
}

private val gson = Gson()
private val presetsType = object : TypeToken<Map<String, List<BrowsePreset>>>() {}.type

fun encodePresets(map: Map<String, List<BrowsePreset>>): String = gson.toJson(map)

/** Tolerates empty or corrupt text: returns an empty map. */
fun decodePresets(json: String?): Map<String, List<BrowsePreset>> {
    if (json.isNullOrBlank()) return emptyMap()
    return try {
        val raw: Map<String, List<BrowsePreset?>?>? = gson.fromJson(json, presetsType)
        raw.orEmpty().mapValues { (_, l) ->
            l.orEmpty().filterNotNull().filter { !(it.name as String?).isNullOrBlank() }
        }
    } catch (e: Exception) {
        emptyMap()
    }
}

/** On-device store for Browse presets and the global-search scope. Not part of backups. */
class SourcePrefs(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences("source_prefs", Context.MODE_PRIVATE)

    fun presets(sourceId: String): List<BrowsePreset> =
        decodePresets(prefs.getString(KEY_PRESETS, null))[sourceId].orEmpty()

    fun savePreset(sourceId: String, preset: BrowsePreset): List<BrowsePreset> =
        writePresets(sourceId) { upsertPreset(it, preset) }

    fun deletePreset(sourceId: String, name: String): List<BrowsePreset> =
        writePresets(sourceId) { l -> l.filter { it.name != name } }

    private fun writePresets(
        sourceId: String,
        change: (List<BrowsePreset>) -> List<BrowsePreset>,
    ): List<BrowsePreset> {
        val all = decodePresets(prefs.getString(KEY_PRESETS, null)).toMutableMap()
        val updated = change(all[sourceId].orEmpty())
        if (updated.isEmpty()) all.remove(sourceId) else all[sourceId] = updated
        prefs.edit().putString(KEY_PRESETS, encodePresets(all)).apply()
        return updated
    }

    fun excludedIds(): Set<String> = prefs.getStringSet(KEY_EXCLUDED, emptySet())!!.toSet()

    fun setExcludedIds(ids: Set<String>) {
        prefs.edit().putStringSet(KEY_EXCLUDED, ids).apply()
    }

    var pinnedOnly: Boolean
        get() = prefs.getBoolean(KEY_PINNED_ONLY, false)
        set(value) { prefs.edit().putBoolean(KEY_PINNED_ONLY, value).apply() }

    var searchType: SearchTypeFilter
        get() = SearchTypeFilter.entries.firstOrNull { it.name == prefs.getString(KEY_SEARCH_TYPE, null) } ?: SearchTypeFilter.ALL
        set(value) { prefs.edit().putString(KEY_SEARCH_TYPE, value.name).apply() }

    /** Search all sources shows one card per book (true) or one list per source. */
    var searchByTitle: Boolean
        get() = prefs.getBoolean(KEY_SEARCH_BY_TITLE, true)
        set(value) { prefs.edit().putBoolean(KEY_SEARCH_BY_TITLE, value).apply() }

    /** Search all sources cross-source filters as JSON (see CrossFilters); null when never set. */
    var crossFiltersJson: String?
        get() = prefs.getString(KEY_CROSS_FILTERS, null)
        set(value) { prefs.edit().putString(KEY_CROSS_FILTERS, value).apply() }

    private companion object {
        const val KEY_CROSS_FILTERS = "search_cross_filters"
        const val KEY_SEARCH_BY_TITLE = "search_by_title"
        const val KEY_SEARCH_TYPE = "search_type_filter"
        const val KEY_PRESETS = "browse_presets"
        const val KEY_EXCLUDED = "search_excluded_ids"
        const val KEY_PINNED_ONLY = "search_pinned_only"
    }
}
