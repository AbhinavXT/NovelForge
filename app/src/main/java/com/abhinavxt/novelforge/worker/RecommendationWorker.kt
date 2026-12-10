package com.abhinavxt.novelforge.worker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.RecommendationEntity
import com.abhinavxt.novelforge.data.recs.RecFetcher
import com.abhinavxt.novelforge.data.recs.RecInput
import com.abhinavxt.novelforge.data.recs.RecPrefs
import com.abhinavxt.novelforge.data.recs.Recommender
import com.abhinavxt.novelforge.data.recs.loadRecInput
import com.abhinavxt.novelforge.data.source.SourceManager
import com.abhinavxt.novelforge.data.source.health.HealthStatus
import com.abhinavxt.novelforge.data.source.health.SourceHealthStore
import com.abhinavxt.novelforge.data.source.plugin.PluginManager
import com.abhinavxt.novelforge.util.Logger
import com.google.gson.Gson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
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
            val nsfw = PluginManager.installed.value.filter { it.nsfw }.map { it.sourceId }.toSet()
            val fetcher = RecFetcher(
                sources = SourceManager.getAllSources(),
                adultSources = prefs.adultSources,
                isNsfw = { it in nsfw },
                isUnhealthy = { SourceHealthStore.get(it).status.let { s -> s == HealthStatus.DOWN || s == HealthStatus.CLOUDFLARE } },
                urlFor = SourceManager::constructNovelUrl
            )

            db.recommendationDao().pruneImpressions(System.currentTimeMillis() - Recommender.IMPRESSION_TTL_MS)
            var input = loadRecInput(db, prefs.adultSources, prefs.blockedGenres)
            val noGenres = db.novelDao().getAllNovelsOnce().filter { it.genres == null }.map { it.id }.toSet()
            val filled = fetcher.backfillGenres(
                input.books.filter { it.id in noGenres && !it.hidden && it.sourceIds.isNotEmpty() }.sortedByDescending { it.lastReadAt }
            )
            if (filled.isNotEmpty()) {
                filled.forEach { (id, genres) -> db.recommendationDao().setGenres(id, genres) }
                input = loadRecInput(db, prefs.adultSources, prefs.blockedGenres)
            }

            val profiles = Recommender.profiles(input)
            val candidates = fetcher.collect(input, profiles)
            val ranked = Recommender.rank(
                RecInput(input.books, input.members, input.dismissedKeys, candidates, input.sources, input.adultSources, input.now, input.impressions, input.blockedGenres)
            )
            val now = System.currentTimeMillis()
            // Turned off (or cancelled) while collecting: writing now would resurrect rows after the clear.
            if (!writeAllowed(prefs)) return@withContext Result.success()
            // An empty result never wipes the previous rows.
            ranked.filterValues { it.isNotEmpty() }.forEach { (type, recs) ->
                if (!writeAllowed(prefs)) return@withContext Result.success()
                db.recommendationDao().replaceForType(type, recs.mapIndexed { i, r ->
                    RecommendationEntity(
                        id = r.candidate.id, contentType = type, sourceId = r.candidate.sourceId, title = r.candidate.title,
                        author = r.candidate.author, coverUrl = r.candidate.coverUrl, description = r.candidate.description,
                        genres = r.candidate.genres.joinToString("\n").ifEmpty { null }, score = r.score, rank = i,
                        reasonKind = r.reasonKind, reasonLabel = r.reasonLabel, reasonNovelId = r.reasonNovelId, createdAt = now
                    )
                })
            }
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
    }
}
