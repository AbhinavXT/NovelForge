package com.abhinavxt.novelforge.data.discovery

import android.content.Context
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.SavedSearchDao
import com.abhinavxt.novelforge.data.database.SavedSearchEntity
import com.abhinavxt.novelforge.data.source.SearchTypeFilter

enum class SaveResult { SAVED, DUPLICATE, LIMIT, UPDATED }

/** Saved searches and watched tags. At most [MAX_WATCHES] so one daily run's request budget covers them all. */
class SavedSearchRepository(
    private val dao: SavedSearchDao,
    private val onChanged: () -> Unit = {},
    private val now: () -> Long = System::currentTimeMillis
) {
    /** Saves a global-search query. [filtersJson] is the D2 filter snapshot, or null. */
    suspend fun saveQuery(query: String, type: SearchTypeFilter, filtersJson: String?): SaveResult =
        save(KIND_QUERY, query.trim(), type.name, filtersJson)

    /** Watches a tag; [contentType] is NOVEL or MANGA. */
    suspend fun saveTag(tag: String, contentType: String): SaveResult =
        save(KIND_TAG, tag.trim(), contentType, null)

    suspend fun isTagWatched(tag: String, contentType: String): Boolean =
        dao.countSame(KIND_TAG, tag.trim(), contentType) > 0

    private suspend fun save(kind: String, query: String, contentType: String, filtersJson: String?): SaveResult {
        if (query.isEmpty()) return SaveResult.DUPLICATE
        dao.findSame(kind, query, contentType)?.let { old ->
            // Same query and type: only new filters count as a change; the seen-set and seeded sources stay.
            if (kind != KIND_QUERY || old.filtersJson == filtersJson) return SaveResult.DUPLICATE
            dao.setFilters(old.id, filtersJson)
            return SaveResult.UPDATED
        }
        if (dao.count() >= MAX_WATCHES) return SaveResult.LIMIT
        dao.insert(SavedSearchEntity(kind = kind, query = query, contentType = contentType, filtersJson = filtersJson,
            notify = true, createdAt = now(), lastRunAt = null, lastViewedAt = null))
        onChanged()
        return SaveResult.SAVED
    }

    companion object {
        const val KIND_QUERY = "QUERY"
        const val KIND_TAG = "TAG"
        const val MAX_WATCHES = 10

        fun get(context: Context): SavedSearchRepository {
            val app = context.applicationContext
            return SavedSearchRepository(AppDatabase.getDatabase(app).savedSearchDao(), { WatchScheduler.offMain { applySettings(app) } })
        }
    }
}
