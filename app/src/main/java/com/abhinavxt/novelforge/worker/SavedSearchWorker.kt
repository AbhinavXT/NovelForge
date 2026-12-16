package com.abhinavxt.novelforge.worker

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.ContentType
import com.abhinavxt.novelforge.data.database.SavedSearchEntity
import com.abhinavxt.novelforge.data.discovery.SavedSearchRepository
import com.abhinavxt.novelforge.data.discovery.WatchHit
import com.abhinavxt.novelforge.data.discovery.WatchFetch
import com.abhinavxt.novelforge.data.discovery.WatchRunner
import com.abhinavxt.novelforge.data.discovery.WatchSources
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import com.abhinavxt.novelforge.data.discovery.titleKey
import com.abhinavxt.novelforge.data.discovery.watchNotificationText
import com.abhinavxt.novelforge.data.recs.RecPrefs
import com.abhinavxt.novelforge.data.recs.TagSearch
import com.abhinavxt.novelforge.data.recs.loadRecInput
import com.abhinavxt.novelforge.data.server.ServerSource
import com.abhinavxt.novelforge.data.source.SearchTypeFilter
import com.abhinavxt.novelforge.data.source.Source
import com.abhinavxt.novelforge.data.source.SourceManager
import com.abhinavxt.novelforge.data.source.SourcePrefs
import com.abhinavxt.novelforge.data.source.filterSourcesByType
import com.abhinavxt.novelforge.data.source.health.HealthStatus
import com.abhinavxt.novelforge.data.source.health.SourceHealthStore
import com.abhinavxt.novelforge.data.source.plugin.PluginManager
import com.abhinavxt.novelforge.data.source.sourceIsComic
import com.abhinavxt.novelforge.ui.viewmodel.GlobalSearcher
import com.abhinavxt.novelforge.ui.viewmodel.SourceSearchStatus
import com.abhinavxt.novelforge.ui.viewmodel.feedSources
import com.abhinavxt.novelforge.util.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Runs the saved searches and watched tags and notifies about new matches. Scheduling is in
 * [com.abhinavxt.novelforge.data.discovery.WatchScheduler]. Budget per run mirrors the recommender's: 60 source calls,
 * 4 at once, 15 s a call, 4 minutes, at most 8 sources per watch.
 */
class SavedSearchWorker(
    private val context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        if (!runLock.tryLock()) return@withContext Result.success()
        try {
            val manual = inputData.getBoolean(KEY_MANUAL, false)
            val db = AppDatabase.getDatabase(context)
            val dao = db.savedSearchDao()
            val watches = dao.getAll().filter { manual || it.notify }
            if (watches.isEmpty()) return@withContext Result.success()
            SourceHealthStore.load(context)
            val adult = RecPrefs(context).adultSources
            val usable = usableSources(adult)
            var calls = 0
            val runner = WatchRunner(
                dao = dao,
                owned = { ownedKeys(db, adult) },
                knownSources = { SourceManager.getAllSources().map { it.id }.toSet() },
                fetch = { w ->
                    val picked = WatchSources.pick(w, usable).take(MAX_SOURCES_PER_WATCH).take(MAX_CALLS - calls)
                    if (picked.isEmpty()) return@WatchRunner null
                    calls += picked.size
                    fetchHits(w, picked)
                }
            )
            // The time limit keeps what was found so far: results are appended as each watch finishes.
            val results = java.util.concurrent.CopyOnWriteArrayList<Pair<SavedSearchEntity, Int>>()
            withTimeoutOrNull(MAX_RUN_MS) { runner.run(watches, results) }
            if (!manual && !isStopped) notify(results.toList())
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Saved search run failed: ${e.message}")
            Result.success()
        } finally {
            runLock.unlock()
        }
    }

    private fun usableSources(adult: Boolean): List<Source> {
        val nsfw = PluginManager.installed.value.filter { it.nsfw }.map { it.sourceId }.toSet()
        return WatchSources.candidates(context).filter { s ->
            SourceHealthStore.get(s.id).status.let { it != HealthStatus.DOWN && it != HealthStatus.CLOUDFLARE } &&
                (adult || s.id !in nsfw)
        }
    }

    private fun typeOf(s: Source) = WatchSources.typeOf(s)

    /** Null when no source answered. A source behind a Cloudflare check is skipped for the run. */
    private suspend fun fetchHits(w: SavedSearchEntity, sources: List<Source>): WatchFetch? {
        if (w.kind == SavedSearchRepository.KIND_TAG) {
            val type = w.contentType ?: ContentType.NOVEL
            val gate = Semaphore(MAX_CONCURRENT)
            val per = coroutineScope {
                sources.map { src ->
                    async {
                        gate.withPermit {
                            val r = TagSearch(listOf(src), { true }, ::typeOf, CALL_TIMEOUT_MS, 1).search(w.query, type)
                            if (r.asked > 0 && r.failed == 0) src.id to r.items.map { hitOf(it.id, it.title, it.author, it.coverUrl, type, src.id) } else null
                        }
                    }
                }.awaitAll().filterNotNull()
            }
            if (per.isEmpty()) return null
            return WatchFetch(per.flatMap { it.second }, per.map { it.first }.toSet())
        }
        val byId = sources.associateBy { it.id }
        val results = GlobalSearcher(MAX_CONCURRENT, CALL_TIMEOUT_MS, Dispatchers.IO) { s, q -> s.search(q) }
            .search(sources, w.query).toList()
        val answered = results.filter { it.status is SourceSearchStatus.Found || it.status === SourceSearchStatus.Empty }
        if (answered.isEmpty()) return null
        return WatchFetch(answered.flatMap { r ->
            val type = typeOf(byId.getValue(r.sourceId))
            (r.status as? SourceSearchStatus.Found)?.novels.orEmpty().map { hitOf(it.id, it.title, it.author, it.coverUrl, type, r.sourceId, it.status, it.chapterCount, it.genres) }
        }, answered.map { it.sourceId }.toSet())
    }

    private fun hitOf(id: String, title: String, author: String, cover: String?, type: String, sourceId: String = "",
        status: String? = null, chapterCount: Int? = null, genres: List<String> = emptyList()) =
        WatchHit(id, sourceId.ifEmpty { SourceManager.getSourceFromNovelId(id)?.id.orEmpty() }, title, author, cover, type, status, chapterCount, genres)

    private suspend fun ownedKeys(db: AppDatabase, adult: Boolean): Set<String> {
        val input = loadRecInput(db, adult)
        return buildSet {
            input.books.forEach { add(titleKey(it.contentType, it.title)) }
            input.members.forEach { add(titleKey(it.contentType, it.title)) }
            addAll(input.dismissedKeys)
        }
    }

    private fun notify(results: List<Pair<SavedSearchEntity, Int>>) {
        val text = watchNotificationText(results.map { (w, n) -> w.query to n }) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.getSystemService(NotificationManager::class.java)?.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Saved searches", NotificationManager.IMPORTANCE_DEFAULT)
                    .apply { description = "New matches for your saved searches and watched tags" }
            )
        }
        val intent = Intent(context, com.abhinavxt.novelforge.MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_WATCHES, true)
        }
        val pending = PendingIntent.getActivity(context, REQUEST_OPEN_WATCHES, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(text.first)
            .setContentText(text.second.lineSequence().first())
            .setStyle(NotificationCompat.BigTextStyle().bigText(text.second))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(pending)
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
    }

    companion object {
        internal val runLock = Mutex()
        const val KEY_MANUAL = "manual"
        const val EXTRA_OPEN_WATCHES = "open_watches"
        private const val TAG = "SavedSearchWorker"
        private const val CHANNEL_ID = "saved_searches"
        private const val NOTIFICATION_ID = 9041
        private const val REQUEST_OPEN_WATCHES = 9041
        const val MAX_CALLS = 60
        const val MAX_SOURCES_PER_WATCH = 8
        const val MAX_CONCURRENT = 4
        const val CALL_TIMEOUT_MS = 15_000L
        const val MAX_RUN_MS = 4 * 60_000L
    }
}
