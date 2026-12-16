package com.abhinavxt.novelforge.data.discovery

import android.content.Context
import com.abhinavxt.novelforge.data.database.ContentType
import com.abhinavxt.novelforge.data.database.SavedSearchEntity
import com.abhinavxt.novelforge.data.server.ServerSource
import com.abhinavxt.novelforge.data.source.SearchTypeFilter
import com.abhinavxt.novelforge.data.source.Source
import com.abhinavxt.novelforge.data.source.SourceManager
import com.abhinavxt.novelforge.data.source.SourcePrefs
import com.abhinavxt.novelforge.data.source.filterSourcesByType
import com.abhinavxt.novelforge.data.source.sourceIsComic
import com.abhinavxt.novelforge.ui.viewmodel.feedSources

/** Which sources a watch runs on: the feed's choice (pinned, else recent, else first) filtered by the watch's type. */
object WatchSources {
    const val MAX_PER_WATCH = 8

    fun typeOf(s: Source) = if (sourceIsComic(s) == true) ContentType.MANGA else ContentType.NOVEL

    /** Pinned, recent or first sources, excluded ones removed; health and NSFW filtering is left to the caller. */
    fun candidates(context: Context): List<Source> {
        val picker = context.getSharedPreferences("source_picker_prefs", Context.MODE_PRIVATE)
        val pinned = picker.getStringSet("pinned_source_ids", emptySet())!!.toSet()
        val recent = picker.getString("recent_source_ids", "")!!.split(',').filter { it.isNotBlank() }
        return feedSources(SourceManager.getAllSources(), pinned, recent, SourcePrefs(context).excludedIds(), MAX_PER_WATCH)
    }

    fun pick(w: SavedSearchEntity, usable: List<Source>): List<Source> =
        if (w.kind == SavedSearchRepository.KIND_TAG) usable.filter { it !is ServerSource && typeOf(it) == w.contentType }
        else filterSourcesByType(usable, SearchTypeFilter.entries.firstOrNull { it.name == w.contentType } ?: SearchTypeFilter.ALL, ::sourceIsComic)
}
