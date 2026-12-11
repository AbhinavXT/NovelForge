package com.abhinavxt.novelforge.worker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.RecommendationEntity
import com.abhinavxt.novelforge.data.recs.appRecFetcher
import com.abhinavxt.novelforge.data.recs.Rec
import com.abhinavxt.novelforge.data.recs.RecCandidate
import com.abhinavxt.novelforge.data.recs.RecInput
import com.abhinavxt.novelforge.data.recs.RecPrefs
import com.abhinavxt.novelforge.data.recs.Recommender
import com.abhinavxt.novelforge.data.recs.loadRecInput
import com.abhinavxt.novelforge.data.source.health.SourceHealthStore
import com.abhinavxt.novelforge.util.Logger
import com.google.gson.Gson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

/**
 * Refreshes the Recommended cache: backfill genres, profile, collect candidates from the installed
 * sources, rank, replace the rows per content type. Home only reads the cache. Scheduling is in
 * [com.abhinavxt.novelforge.data.recs.RecScheduler].
 */
class RecommendationWorker(
    private val context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val prefs = RecPrefs(context)
        if (!prefs.enabled) return@withContext Result.success()
        // One run at a time per process: a second concurrent run would double the request caps.
        if (!runLock.tryLock()) return@withContext Result.success()
        try {
            SourceHealthStore.load(context)
            val db = AppDatabase.getDatabase(context)
            val fetcher = appRecFetcher(prefs.adultSources)

            db.recommendationDao().pruneImpressions(System.currentTimeMillis() - Recommender.IMPRESSION_TTL_MS)
            var input = loadRecInput(db, prefs.adultSources, prefs.blockedGenres, prefs.allowedLanguages)
            val noGenres = db.novelDao().getAllNovelsOnce().filter { it.genres == null }.map { it.id }.toSet()
            val filled = fetcher.backfillGenres(
                input.books.filter { it.id in noGenres && !it.hidden && it.sourceIds.isNotEmpty() }.sortedByDescending { it.lastReadAt }
            )
            if (filled.isNotEmpty()) {
                filled.forEach { (id, genres) -> db.recommendationDao().setGenres(id, genres) }
                input = loadRecInput(db, prefs.adultSources, prefs.blockedGenres, prefs.allowedLanguages)
            }

            val profiles = Recommender.profiles(input)
            // A type with nothing shown yet gets rows while the run is still collecting (at most every PARTIAL_EVERY_MS),
            // so the first run does not stay empty until the slowest source has answered. Types with rows keep them until the end.
            val dao = db.recommendationDao()
            val empty = profiles.keys.filter { dao.observe(it).first().isEmpty() }.toSet()
            var lastPartial = 0L
            suspend fun write(ranked: Map<String, List<Rec>>, types: Collection<String>, at: Long, minRows: Int = 1) {
                ranked.filterKeys { it in types }.filterValues { it.size >= minRows && it.isNotEmpty() }.forEach { (type, recs) ->
                    if (!writeAllowed(prefs)) return
                    dao.replaceForType(type, recs.mapIndexed { i, r ->
                        RecommendationEntity(
                            id = r.candidate.id, contentType = type, sourceId = r.candidate.sourceId, title = r.candidate.title,
                            author = r.candidate.author, coverUrl = r.candidate.coverUrl, description = r.candidate.description,
                            genres = r.candidate.genres.joinToString("\n").ifEmpty { null }, score = r.score, rank = i,
                            reasonKind = r.reasonKind, reasonLabel = r.reasonLabel, reasonNovelId = r.reasonNovelId, createdAt = at
                        )
                    })
                }
            }
            fun rank(c: List<RecCandidate>) = Recommender.rank(
                RecInput(input.books, input.members, input.dismissedKeys, c, input.sources, input.adultSources, input.now, input.impressions, input.blockedGenres, input.allowedLanguages)
            )
            val partialBusy = Mutex()
            val candidates = fetcher.collect(input, profiles, if (empty.isEmpty()) null else { c ->
                val t = System.currentTimeMillis()
                // Skipped while another partial is being written; a failed partial write is only logged.
                if (t - lastPartial >= PARTIAL_EVERY_MS && partialBusy.tryLock()) {
                    try {
                        lastPartial = t
                        // Partials are not enriched yet: with blocked genres, books whose genres are unknown stay out.
                        val shown = if (input.blockedGenres.isEmpty()) c else c.filter { it.genres.isNotEmpty() }
                        write(rank(shown), empty, t, MIN_PARTIAL_ROWS)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Logger.e(TAG, "Partial write failed: ${e.message}")
                    } finally {
                        partialBusy.unlock()
                    }
                }
            })
            val ranked = rank(candidates)
            val now = System.currentTimeMillis()
            // Turned off (or cancelled) while collecting: writing now would resurrect rows after the clear.
            if (!writeAllowed(prefs)) return@withContext Result.success()
            // An empty result never wipes the previous rows.
            write(ranked, ranked.keys, now)
            if (!writeAllowed(prefs)) return@withContext Result.success()
            val stats = fetcher.stats(ranked.values.sumOf { it.size }, now)
            prefs.lastRun = Gson().toJson(stats)
            Logger.d(TAG, "Recommendations: $stats")
            // Every contacted source failed and none was blocked: most likely no network, so try again later.
            if (stats.answered == 0 && stats.failed > 0 && stats.browserCheck == 0 && runAttemptCount < MAX_RETRIES) Result.retry()
            else Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Recommendation run failed: ${e.message}")
            Result.success()
        } finally {
            runLock.unlock()
        }
    }

    internal fun writeAllowed(prefs: RecPrefs) = prefs.enabled && !isStopped

    companion object {
        internal val runLock = Mutex()
        private const val TAG = "RecommendationWorker"
        private const val MAX_RETRIES = 2
        private const val PARTIAL_EVERY_MS = 5_000L
        private const val MIN_PARTIAL_ROWS = 6
    }
}
