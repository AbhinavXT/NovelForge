package com.abhinavxt.novelforge.data.discovery

import com.abhinavxt.novelforge.data.database.SavedSearchDao
import com.abhinavxt.novelforge.data.database.SavedSearchEntity

/** What one watch found: [hits], and the ids of the sources that answered (an empty answer counts). */
data class WatchFetch(val hits: List<WatchHit>, val answered: Set<String>)

/**
 * Runs watches against the seen-set, least recently run first so a limited request budget rotates through all of
 * them. [fetch] returns null when no source answered (the watch is left untouched). [owned] is the library / merge /
 * dismissed keys.
 */
class WatchRunner(
    private val dao: SavedSearchDao,
    private val owned: suspend () -> Set<String>,
    private val fetch: suspend (SavedSearchEntity) -> WatchFetch?,
    private val now: () -> Long = System::currentTimeMillis,
    /** Ids of sources that still exist; seeded markers of removed sources are dropped. Null keeps all. */
    private val knownSources: (() -> Set<String>)? = null
) {
    /**
     * The watches that had new matches with the number of each. Results are appended to [out] as they come, so a
     * caller that cancels the run (time limit) still has everything found so far.
     */
    suspend fun run(watches: List<SavedSearchEntity>, out: MutableList<Pair<SavedSearchEntity, Int>> = ArrayList()): List<Pair<SavedSearchEntity, Int>> {
        val ownedKeys = owned()
        for (w in watches.sortedBy { it.lastRunAt ?: Long.MIN_VALUE }) {
            val f = fetch(w) ?: continue
            val at = now()
            val seeded = parseSeeded(w.seededSources)
            val outcome = evaluateWatch(w.id, seeded, if (w.kind == SavedSearchRepository.KIND_QUERY) applySavedFilters(w.filtersJson, f.hits) else f.hits, dao.seenKeys(w.id).toSet(), ownedKeys, at)
            dao.storeRun(w.id, outcome.store, at, KEEP_SEEN, (seeded + f.answered).let { all -> knownSources?.invoke()?.let { k -> all.filter { it in k } } ?: all }.joinToString("\n"))
            if (outcome.newHits.isNotEmpty()) out += w to outcome.newHits.size
        }
        return out
    }

    companion object {
        const val KEEP_SEEN = 2000
    }
}
