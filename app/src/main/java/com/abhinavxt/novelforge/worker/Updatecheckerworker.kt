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
import androidx.room.withTransaction
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.ChapterEntity
import com.abhinavxt.novelforge.data.database.ContentType
import com.abhinavxt.novelforge.data.effectiveCover
import com.abhinavxt.novelforge.data.source.SourceManager
import com.abhinavxt.novelforge.util.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Chapters of a fresh listing that are new to the library: those whose id is not stored yet, so a chapter
 * added mid-list (e.g. 12.5) is found. If the book has stored chapters and none of the fresh ids match
 * (the source re-keyed every id), falls back to `number > existingMax` so a re-key does not report the
 * whole book as new.
 */
fun newChaptersByIds(
    fresh: List<com.abhinavxt.novelforge.data.model.Chapter>,
    stored: List<com.abhinavxt.novelforge.data.database.StoredChapterKey>,
    existingMax: Int
): List<com.abhinavxt.novelforge.data.model.Chapter> {
    val storedIds = stored.mapTo(HashSet()) { it.id }
    if (storedIds.isNotEmpty() && fresh.none { it.id in storedIds }) {
        return fresh.filter { it.number > existingMax }
    }
    // A stored chapter missing from the listing was probably re-keyed (its URL changed); an unknown
    // fresh chapter at the same position is that chapter again, not a new one.
    val freshIds = fresh.mapTo(HashSet()) { it.id }
    val vanished = stored.filter { it.id !in freshIds }
    // Only chapters at or before the last chapter that still matches by id can be a re-keyed old one;
    // anything beyond that boundary is genuinely new (e.g. released after locked chapters were pulled).
    val matched = fresh.filter { it.id in storedIds }
    val boundaryOrdinal = matched.maxOfOrNull { it.number } ?: Int.MIN_VALUE
    val boundaryDeclared = matched.mapNotNull { it.chapterNumber }.maxOrNull()
    val vanishedNumbers = vanished.mapTo(HashSet()) { it.number }
    val vanishedUndeclaredNumbers = vanished.filter { it.chapterNumber == null }.mapTo(HashSet()) { it.number }
    val vanishedDeclared = vanished.mapNotNullTo(HashSet()) { it.chapterNumber }
    val result = fresh.filter { f ->
        if (f.id in storedIds) return@filter false
        val declared = f.chapterNumber
        val reKeyed = if (declared != null && declared in vanishedDeclared && boundaryDeclared != null) {
            declared <= boundaryDeclared
        } else {
            // No declared number on one side (or no declared boundary): compare by ordinal.
            val pool = if (declared == null) vanishedNumbers else vanishedUndeclaredNumbers
            f.number in pool && f.number <= boundaryOrdinal
        }
        !reKeyed
    }
    // Far too many "new" chapters at once means the listing changed shape, not that the author wrote a lot.
    if (result.size > NEW_CHAPTER_CAP && result.size > stored.size / 2) {
        return fresh.filter { it.number > existingMax }
    }
    return result
}

private const val NEW_CHAPTER_CAP = 20

/** What one update pass of a merged entry found. */
data class MergedUpdate(
    /** Chapters that are new slots of the merged list (not duplicate copies from a second source). */
    val newChapters: List<com.abhinavxt.novelforge.data.model.Chapter>,
    val latestNumber: Int,
    val totalChapters: Int,
    val allFailed: Boolean,
)

/**
 * Update pass for a merged entry: refreshes every source through the merge (one failing source keeps its stored
 * listing and the others still update), and reports only new slots as new chapters. When every source failed an
 * update error is recorded for the entry, naming the failing sources; otherwise any earlier error is cleared.
 */
suspend fun updateMergedEntry(
    repository: com.abhinavxt.novelforge.data.NovelRepository,
    novelId: String,
    title: String,
    sourceName: (memberId: String) -> String,
    fetch: suspend (memberId: String) -> com.abhinavxt.novelforge.data.model.Novel?,
): MergedUpdate {
    val before = repository.getChaptersOnce(novelId)
    val beforeIds = before.mapTo(HashSet()) { it.id }
    val beforeKeys = before.mapNotNullTo(HashSet()) {
        com.abhinavxt.novelforge.data.merge.MergeBuilder.chapterKey(it.chapterNumber, it.title)
    }
    val outcome = repository.refreshMergedEntry(novelId, fetch)
    if (outcome.allFailed) {
        val message = outcome.failedMembers.entries.joinToString("; ") { (id, why) -> "${sourceName(id)}: $why" }
            .ifBlank { "No source could be reached" }
        repository.recordUpdateError(novelId, title, message)
        return MergedUpdate(emptyList(), before.maxOfOrNull { it.number } ?: 0, outcome.totalChapters, true)
    }
    repository.clearUpdateError(novelId)
    val after = repository.getChaptersOnce(novelId)
    // A slot that was re-keyed to another source's chapter has a new id but an old key: not new.
    val fresh = after.filter { c ->
        c.id !in beforeIds &&
            com.abhinavxt.novelforge.data.merge.MergeBuilder.chapterKey(c.chapterNumber, c.title)
                .let { it == null || it !in beforeKeys }
    }.sortedBy { it.number }.takeLast(outcome.newSlots)
    return MergedUpdate(fresh, after.maxOfOrNull { it.number } ?: 0, outcome.totalChapters, false)
}

/**
 * Inserts [newEntities] without replacing existing rows, refreshes the listing fields (ordinal, title,
 * url, number, date) of [known] chapters, then re-aligns the saved reading position with its chapter id.
 */
suspend fun storeFreshChapters(
    chapterDao: com.abhinavxt.novelforge.data.database.ChapterDao,
    progressDao: com.abhinavxt.novelforge.data.database.ReadingProgressDao,
    novelId: String,
    newEntities: List<ChapterEntity>,
    known: List<com.abhinavxt.novelforge.data.model.Chapter>
) {
    // IGNORE on conflict: an existing row (and its downloaded text) is never replaced.
    chapterDao.insertChaptersIfAbsent(newEntities)
    known.forEach { chapterDao.updateChapterListing(it.id, it.number, it.title, it.url, it.chapterNumber, it.uploadDate) }
    progressDao.resyncChapterNumber(novelId)
}

/**
 * Periodic WorkManager worker that:
 * 1. Checks all library novels for new chapters
 * 2. Sends a grouped notification if any are found
 * 3. Optionally auto-downloads new chapters (if enabled in prefs)
 *
 * Schedule via [UpdateCheckerWorker.schedule].
 */
class UpdateCheckerWorker(
    private val context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            Logger.d(TAG, "Starting update check...")

            // #21: Access DB through Application singleton instead of creating new instance
            val app = context.applicationContext as com.abhinavxt.novelforge.NovelReaderApplication
            val db = AppDatabase.getDatabase(context)
            val novelDao = db.novelDao()
            val chapterDao = db.chapterDao()
            val updateDao = db.updateDao()
            updateDao.pruneOlderThan(System.currentTimeMillis() - FEED_RETENTION_MS)

            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val autoDownload = prefs.getBoolean(PREF_AUTO_DOWNLOAD, false)
            val autoDownloadSettings = AutoDownloadSettings(
                enabled = autoDownload,
                include = prefs.getStringSet(PREF_AUTO_DL_INCLUDE, emptySet()).toIdSet(),
                exclude = prefs.getStringSet(PREF_AUTO_DL_EXCLUDE, emptySet()).toIdSet(),
                maxPerTitle = prefs.getInt(PREF_AUTO_DL_MAX, 0),
                unreadLimit = prefs.getInt(PREF_AUTO_DL_UNREAD_LIMIT, 0)
            )
            val categoryDao = db.categoryDao()
            // Unread counts as they were before this run adds chapters.
            val unreadBefore = if (autoDownload) {
                chapterDao.getLibraryCounts().first().associate { it.novelId to it.unread }
            } else emptyMap()
            val queuedIds = mutableSetOf<String>()

            val skipCompleted = prefs.getBoolean(PREF_SKIP_COMPLETED, true)
            val smart = context.getSharedPreferences(SMART_PREFS_NAME, Context.MODE_PRIVATE)
            val smartUpdate = prefs.getBoolean(PREF_SMART_UPDATE, false) && !inputData.getBoolean(INPUT_FORCE, false)
            val checkEveryMs = prefs.getLong(PREF_INTERVAL_HOURS, 12) * 60 * 60 * 1000
            val checkNow = System.currentTimeMillis()
            val fetchTimes: Map<String, List<Long>> = if (smartUpdate) {
                chapterDao.allFetchTimes().groupBy({ it.novelId }, { it.fetchedAt })
            } else emptyMap()
            val flags = UpdateFlags(
                skipCompleted = skipCompleted,
                skipNotStarted = prefs.getBoolean(PREF_SKIP_NOT_STARTED, false),
                skipWithUnread = prefs.getBoolean(PREF_SKIP_UNREAD, false)
            )
            val unreadForSkip = if (flags.skipWithUnread) {
                chapterDao.getLibraryCounts().first().associate { it.novelId to it.unread }
            } else emptyMap()
            val startedIds = if (flags.skipNotStarted) {
                db.readingProgressDao().getAllProgress().first().map { it.novelId }.toSet()
            } else emptySet()
            val onlyIds = inputData.getStringArray(INPUT_NOVEL_IDS)?.filterNotNull()?.toSet()
            val categoryId = inputData.getLong(INPUT_CATEGORY, NO_CATEGORY).takeIf { it != NO_CATEGORY }
            val inCategory = categoryId?.let { id ->
                categoryDao.getAllCrossRefsOnce().filter { it.categoryId == id }.map { it.novelId }.toSet()
            }
            val novels = titlesForRun(
                novelDao.getAllNovelsOnce().filter { !it.id.startsWith("local_") }
                    .filter { inCategory == null || it.id in inCategory },
                onlyIds, startedIds, unreadForSkip, flags
            ).filter { n ->
                onlyIds != null ||
                !smartUpdate || isDue(
                    checkNow,
                    fetchTimes[n.id].orEmpty().take(12),
                    smart.getLong("checked_${n.id}", 0L).takeIf { it > 0 },
                    checkEveryMs
                )
            }
            val updatedNovels = mutableListOf<Triple<String, String, Int>>()
            val coverById = mutableMapOf<String, String?>()

            // #23: Group by source to throttle per-host
            val novelsBySource = novels.groupBy { novel ->
                novel.id.substringBefore("_")
            }

            for ((sourcePrefix, sourceNovels) in novelsBySource) {
                var requestCount = 0

                for (novel in sourceNovels) {
                    // A merged entry is refreshed through every one of its sources; its own source may be gone.
                    val merged = runCatching { app.repository.isMergedEntry(novel.id) }.getOrDefault(false)
                    val source = if (merged) null else SourceManager.getSourceFromNovelId(novel.id)
                    if (source == null && !merged) {
                        // A retry the user asked for must say why it did nothing.
                        if (onlyIds != null) runCatching {
                            app.repository.recordUpdateError(novel.id, novel.title, SOURCE_NOT_INSTALLED)
                        }
                        continue
                    }

                    try {
                        // Per-source throttle: 2 seconds between requests to same host
                        if (requestCount > 0) {
                            kotlinx.coroutines.delay(2000)
                        }
                        requestCount++
                        smart.edit().putLong("checked_${novel.id}", System.currentTimeMillis()).apply()

                        val now = System.currentTimeMillis()
                        val newChapters: List<com.abhinavxt.novelforge.data.model.Chapter>
                        val latestNumber: Int
                        val totalCount: Int
                        if (merged) {
                            val r = updateMergedEntry(
                                app.repository, novel.id, novel.title,
                                sourceName = { id -> SourceManager.getSourceFromNovelId(id)?.name ?: id.substringBefore("_") },
                                fetch = { id ->
                                    val src = SourceManager.getSourceFromNovelId(id)
                                        ?: throw IllegalStateException(SOURCE_NOT_INSTALLED)
                                    src.getNovelDetails(SourceManager.constructNovelUrl(id))
                                }
                            )
                            if (r.newChapters.isEmpty()) continue
                            newChapters = r.newChapters
                            latestNumber = r.latestNumber
                            totalCount = r.totalChapters
                        } else {
                            val novelUrl = SourceManager.constructNovelUrl(novel.id)
                            if (novelUrl.isBlank() || novelUrl.startsWith("local://")) continue

                            val freshNovel = checkNotNull(source).getNovelDetails(novelUrl)
                            if (freshNovel == null) {
                                app.repository.recordUpdateError(novel.id, novel.title, "The source returned no details")
                                continue
                            }
                            app.repository.clearUpdateError(novel.id)
                            val existingMax = chapterDao.getMaxChapterNumber(novel.id) ?: 0
                            val stored = chapterDao.getChapterRefs(novel.id)
                            val storedIds = stored.mapTo(HashSet()) { it.id }

                            // Keep the source status current so a title that just finished is skipped next run.
                            val statusChanged = freshNovel.status.isNotBlank() && freshNovel.status != novel.status
                            // Targeted UPDATEs: the row in hand is a snapshot from the start of the run.
                            if (statusChanged) novelDao.setSourceStatus(novel.id, freshNovel.status)
                            db.recommendationDao().setGenres(novel.id, freshNovel.genres)

                            val found = newChaptersByIds(freshNovel.chapters, stored, existingMax)
                            if (found.isEmpty()) continue

                            val newEntities = found.map { ch ->
                                ChapterEntity(
                                    id = ch.id,
                                    novelId = novel.id,
                                    number = ch.number,
                                    title = ch.title,
                                    url = ch.url,
                                    isDownloaded = false,
                                    fetchedAt = now,
                                    chapterNumber = ch.chapterNumber,
                                    uploadDate = ch.uploadDate
                                )
                            }
                            db.withTransaction {
                                storeFreshChapters(
                                    chapterDao, db.readingProgressDao(), novel.id, newEntities,
                                    freshNovel.chapters.filter { it.id in storedIds }
                                )
                            }
                            newChapters = found
                            latestNumber = freshNovel.chapters.maxOf { it.number }
                            totalCount = freshNovel.chapters.size
                        }

                        novelDao.setChapterCount(novel.id, totalCount, now)

                        // Feed row for the Updates screen.
                        updateDao.insertUpdate(
                            updateEntityFor(
                                novelId = novel.id,
                                title = novel.title,
                                cover = effectiveCover(novel.customCover, novel.coverUrl),
                                newChapters = newChapters.size,
                                latestChapterNumber = latestNumber,
                                now = now
                            )
                        )

                        updatedNovels.add(Triple(novel.id, novel.title, newChapters.size))
                        coverById[novel.id] = effectiveCover(novel.customCover, novel.coverUrl)
                        Logger.d(TAG, "${novel.title}: ${newChapters.size} new chapters")

                        // Auto-export (P7): new chapters of a book with it switched on become one AUTO job.
                        runCatching {
                            com.abhinavxt.novelforge.data.tts.export.ExportWiring
                                .autoExporter(context, app.repository, app.downloadManager)
                                .onNewChapters(novel.id, novel.title, newChapters.map { it.id })
                        }.onFailure { Logger.e(TAG, "Auto-export of ${novel.title} failed", it) }

                        // Auto-download: every title goes through the download queue, which honours
                        // Wi-Fi only, retries and shows progress.
                        if (autoDownloadSettings.enabled) {
                            val toQueue = autoDownloadChapters(
                                autoDownloadSettings,
                                categoryDao.getCategoryIdsForNovel(novel.id).toSet(),
                                unreadBefore[novel.id] ?: 0,
                                newChapters
                            )
                            if (toQueue.isNotEmpty()) {
                                app.downloadManager.enqueue(novel.id, novel.title, toQueue)
                                queuedIds.add(novel.id)
                            }
                        }
                    } catch (e: Exception) {
                        Logger.e(TAG, "Failed checking ${novel.title}", e)
                        runCatching {
                            app.repository.recordUpdateError(
                                novel.id, novel.title,
                                if (com.abhinavxt.novelforge.ui.viewmodel.isBrowserCheckError(e)) com.abhinavxt.novelforge.ui.viewmodel.BROWSER_CHECK_MESSAGE
                                else e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                            )
                        }
                    }
                }
            }

            // Send notification if there are updates
            if (updatedNovels.isNotEmpty()) {
                // Titles in hidden categories are never named on the lock screen or shade.
                // If the lookup fails, fail closed: treat every title as hidden (count only, no cover).
                val hiddenIds = runCatching { db.categoryDao().observeNovelIdsInHiddenCategories().first().toSet() }
                    .getOrNull()
                val (hiddenUpdates, visibleUpdates) = partitionHiddenUpdates(updatedNovels, hiddenIds)
                sendUpdateNotification(
                    updates = visibleUpdates.map { it.second to it.third },
                    novelIds = visibleUpdates.map { it.first },
                    hiddenCount = hiddenUpdates.size,
                    hiddenChapters = hiddenUpdates.sumOf { it.third },
                    autoDownloaded = autoDownload,
                    queuedNovelIds = queuedIds,
                    coverUrl = visibleUpdates.singleOrNull()?.takeIf { hiddenUpdates.isEmpty() }
                        ?.let { coverById[it.first] }
                )

                // Store updated novel IDs for badge display in library
                val existingIds = prefs.getStringSet(PREF_UPDATED_NOVEL_IDS, emptySet())
                    ?.toMutableSet() ?: mutableSetOf()
                existingIds.addAll(updatedNovels.map { it.first })
                prefs.edit().putStringSet(PREF_UPDATED_NOVEL_IDS, existingIds).apply()
            }

            Logger.d(TAG, "Update check complete. ${updatedNovels.size} novels updated.")
            Result.success()
        } catch (e: Exception) {
            Logger.e(TAG, "Update check failed", e)
            Result.retry()
        }
    }

    private fun sendUpdateNotification(
        updates: List<Pair<String, Int>>,
        novelIds: List<String>,
        hiddenCount: Int,
        hiddenChapters: Int,
        autoDownloaded: Boolean,
        queuedNovelIds: Set<String>,
        coverUrl: String? = null
    ) {
        createNotificationChannel()

        // Check notification permission on Android 13+
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(
                    context, Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) return
        }

        val content = updateNotificationContent(
            updates, hiddenCount, hiddenChapters,
            novelIds.map { autoDownloaded && it in queuedNovelIds }
        )
        val title = content.title
        val body = content.body

        // Deep-link: a single visible novel opens that novel; otherwise the Updates tab.
        val intent = Intent(context, com.abhinavxt.novelforge.MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (content.single) {
                putExtra(EXTRA_NAVIGATE_NOVEL, novelIds[0])
            } else {
                action = com.abhinavxt.novelforge.widget.AppShortcuts.ACTION_OPEN_UPDATES
            }
        }
        // Distinct request codes so these never collide with other workers' MainActivity intents.
        val requestCode = if (content.single) pendingRequestCode(novelIds[0]) else REQUEST_OPEN_UPDATES
        val pendingIntent = PendingIntent.getActivity(
            context, requestCode, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val style: NotificationCompat.Style = if (content.single) {
            NotificationCompat.BigTextStyle().bigText(body)
        } else {
            NotificationCompat.InboxStyle().also { box ->
                content.lines.forEach { box.addLine(it) }
                content.summary?.let { box.setSummaryText(it) }
            }
        }
        val cover = if (content.single) coverUrl?.let { loadCachedCover(it) } else null

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(body.lineSequence().first())
            .setStyle(style)
            .apply { if (cover != null) setLargeIcon(cover) }
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .build()

        NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
    }

    /**
     * Cover as a small bitmap for the large icon, from Coil's caches only (no network), with a short
     * timeout. Null when it is not cached or loading fails.
     */
    private fun loadCachedCover(url: String): android.graphics.Bitmap? = runCatching {
        kotlinx.coroutines.runBlocking {
            kotlinx.coroutines.withTimeoutOrNull(3_000) {
                val request = coil.request.ImageRequest.Builder(context)
                    .data(url)
                    .size(256)
                    .allowHardware(false)
                    .networkCachePolicy(coil.request.CachePolicy.DISABLED)
                    .build()
                val result = coil.Coil.imageLoader(context).execute(request)
                (result.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
            }
        }
    }.getOrNull()

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Chapter Updates",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Notifications when new chapters are available"
            }
            val manager = context.getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }

    companion object {
        private const val TAG = "UpdateChecker"
        private const val FEED_RETENTION_MS = 90L * 24 * 60 * 60 * 1000
        private const val CHANNEL_ID = "chapter_updates"
        private const val NOTIFICATION_ID = 9001
        private const val WORK_NAME = "novel_update_checker"

        const val PREFS_NAME = "update_checker_prefs"
        const val PREF_ENABLED = "update_checker_enabled"
        const val PREF_INTERVAL_HOURS = "update_checker_interval"
        const val PREF_AUTO_DOWNLOAD = "update_checker_auto_download"
        const val PREF_SKIP_COMPLETED = "update_checker_skip_completed"
        const val PREF_SMART_UPDATE = "update_checker_smart"
        const val SMART_PREFS_NAME = "smart_update"
        private const val INPUT_FORCE = "force"
        private const val INPUT_CATEGORY = "category_id"
        private const val INPUT_NOVEL_IDS = "novel_ids"
        private const val NO_CATEGORY = -1L
        const val PREF_WIFI_ONLY = "update_checker_wifi_only"
        const val PREF_CHARGING_ONLY = "update_checker_charging_only"
        const val PREF_SKIP_NOT_STARTED = "update_checker_skip_not_started"
        const val PREF_SKIP_UNREAD = "update_checker_skip_unread"
        const val PREF_AUTO_DL_INCLUDE = "auto_dl_include"
        const val PREF_AUTO_DL_EXCLUDE = "auto_dl_exclude"
        const val PREF_AUTO_DL_MAX = "auto_dl_max"
        const val PREF_AUTO_DL_UNREAD_LIMIT = "auto_dl_unread_limit"
        const val PREF_UPDATED_NOVEL_IDS = "updated_novel_ids"
        private const val REQUEST_OPEN_UPDATES = 9101
        const val EXTRA_NAVIGATE_NOVEL = "navigate_to_novel"
        const val SOURCE_NOT_INSTALLED = "Source not installed"
        private const val UNIQUE_NOW = "novel_update_checker_now"
        /** WorkManager input data is capped near 10 KB, so a run names at most this many titles. */
        const val IDS_PER_REQUEST = 200

        /**
         * Schedule or cancel the periodic update checker.
         *
         * @param intervalHours How often to check (6, 12, 24, 48 or 168). Minimum is 6 per WorkManager.
         */
        fun schedule(context: Context, enabled: Boolean, intervalHours: Long = 12) {
            val workManager = WorkManager.getInstance(context)

            if (!enabled) {
                workManager.cancelUniqueWork(WORK_NAME)
                Logger.d(TAG, "Update checker disabled")
                return
            }

            val p = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(
                    if (p.getBoolean(PREF_WIFI_ONLY, false)) NetworkType.UNMETERED else NetworkType.CONNECTED
                )
                .setRequiresCharging(p.getBoolean(PREF_CHARGING_ONLY, false))
                .build()

            // Clamp to minimum 6 hours (WorkManager PeriodicWork minimum is 15 min,
            // but checking more often than every 6 hours is wasteful)
            val interval = intervalHours.coerceAtLeast(6)

            val request = PeriodicWorkRequestBuilder<UpdateCheckerWorker>(
                interval, TimeUnit.HOURS
            )
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.MINUTES)
                .build()

            workManager.enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request
            )

            Logger.d(TAG, "Update checker scheduled every ${interval}h")
        }

        /**
         * Run a one-time check immediately. Ignores the Wi-Fi and charging restrictions (the user asked
         * for it) but keeps the skip filters. [categoryId] limits the run to one category, [novelIds]
         * to specific titles (retrying failures). Forced runs skip smart update.
         */
        fun runNow(context: Context, categoryId: Long? = null, novelIds: List<String>? = null) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            // Explicit ids are split into worker-sized requests, run one after another as a single chain.
            val inputs: List<List<String>?> = novelIds?.let { manualBatches(it, IDS_PER_REQUEST) } ?: listOf(null)
            val requests = inputs.map { ids ->
                androidx.work.OneTimeWorkRequestBuilder<UpdateCheckerWorker>()
                    .setConstraints(constraints)
                    .setInputData(
                        androidx.work.Data.Builder()
                            .putBoolean(INPUT_FORCE, true)
                            .putLong(INPUT_CATEGORY, categoryId ?: NO_CATEGORY)
                            .apply { if (ids != null) putStringArray(INPUT_NOVEL_IDS, ids.toTypedArray()) }
                            .build()
                    )
                    .build()
            }

            // Queue behind a run in progress rather than cancelling it (REPLACE dropped earlier batches).
            var chain = WorkManager.getInstance(context).beginUniqueWork(
                UNIQUE_NOW, androidx.work.ExistingWorkPolicy.APPEND_OR_REPLACE, requests.first()
            )
            requests.drop(1).forEach { chain = chain.then(it) }
            chain.enqueue()
            Logger.d(TAG, "One-time update check enqueued")
        }
    }
}
private fun Set<String>?.toIdSet(): Set<Long> = this?.mapNotNull { it.toLongOrNull() }?.toSet() ?: emptySet()

private val COMPLETED_STATUSES = setOf("completed", "complete", "finished", "ended")

/** True when a source publication status means the series is finished. */
fun isCompletedStatus(status: String?): Boolean =
    status != null && status.trim().lowercase() in COMPLETED_STATUSES

/** Library titles the update check should visit. */
fun novelsToCheck(
    novels: List<com.abhinavxt.novelforge.data.database.NovelEntity>,
    skipCompleted: Boolean
): List<com.abhinavxt.novelforge.data.database.NovelEntity> =
    if (skipCompleted) novels.filter { !isCompletedStatus(it.status) } else novels


/** Ids deduplicated and split into requests of at most [size]. */
fun manualBatches(ids: List<String>, size: Int): List<List<String>> =
    ids.distinct().chunked(size).ifEmpty { listOf(emptyList()) }

/**
 * Titles a run visits. An explicit [explicitIds] list (a retry) bypasses every skip filter; otherwise
 * the usual filters apply.
 */
fun titlesForRun(
    novels: List<com.abhinavxt.novelforge.data.database.NovelEntity>,
    explicitIds: Set<String>?,
    startedIds: Set<String>,
    unreadById: Map<String, Int>,
    flags: UpdateFlags
): List<com.abhinavxt.novelforge.data.database.NovelEntity> =
    if (explicitIds != null) novels.filter { it.id in explicitIds }
    else titlesToCheck(novels, startedIds, unreadById, flags)

/**
 * Notification title and body. Titles in hidden categories are only counted: [hiddenCount] titles with
 * [hiddenChapters] new chapters between them. [queued] marks, per visible update, one queued to download.
 */
fun updateNotificationText(
    updates: List<Pair<String, Int>>,
    hiddenCount: Int,
    hiddenChapters: Int,
    queued: List<Boolean>
): Pair<String, String> {
    val totalNew = updates.sumOf { it.second } + hiddenChapters
    val titles = updates.size + hiddenCount
    val title = if (titles == 1 && hiddenCount == 0) {
        "${updates[0].first}: ${updates[0].second} new chapter${if (updates[0].second > 1) "s" else ""}"
    } else {
        "$totalNew new chapters across $titles novels"
    }
    val lines = updateNotificationLines(updates, hiddenCount, queued)
    return title to lines.joinToString("\n")
}

private fun cleanName(name: String) = name.replace(Regex("\\s*[\\r\\n]+\\s*"), " ")

private fun updateNotificationLines(
    updates: List<Pair<String, Int>>,
    hiddenCount: Int,
    queued: List<Boolean>
): List<String> = updates.indices.map { i ->
    val (name, count) = updates[i]
    if (queued.getOrElse(i) { false }) "$name — $count new, queued to download" else "$name — $count new"
} + listOfNotNull(
    if (hiddenCount > 0) "$hiddenCount ${if (hiddenCount == 1) "title" else "titles"} updated" else null
)

/** Stable PendingIntent request code for one title, kept clear of the small codes other workers use. */
fun pendingRequestCode(novelId: String): Int = 10_000 + (novelId.hashCode() and 0x3FFFFFFF) % 1_000_000

/** Splits updates into (hidden, visible). A null [hiddenIds] (lookup failed) hides everything. */
fun partitionHiddenUpdates(
    updated: List<Triple<String, String, Int>>,
    hiddenIds: Set<String>?
): Pair<List<Triple<String, String, Int>>, List<Triple<String, String, Int>>> =
    if (hiddenIds == null) updated to emptyList() else updated.partition { it.first in hiddenIds }

/**
 * Rich notification content. [single] is one visible title and nothing hidden. For several titles
 * [lines] is an inbox list capped at [maxLines] with [summary] "+N more" when cut; hidden titles are
 * never named, only counted in one trailing line.
 */
data class UpdateNotificationContent(
    val title: String,
    val body: String,
    val lines: List<String>,
    val summary: String?,
    val single: Boolean
)

fun updateNotificationContent(
    updates: List<Pair<String, Int>>,
    hiddenCount: Int,
    hiddenChapters: Int,
    queued: List<Boolean>,
    maxLines: Int = 5
): UpdateNotificationContent {
    val clean = updates.map { cleanName(it.first) to it.second }
    val (title, body) = updateNotificationText(clean, hiddenCount, hiddenChapters, queued)
    val single = clean.size == 1 && hiddenCount == 0
    val all = updateNotificationLines(clean, hiddenCount, queued)
    val hiddenLine = if (hiddenCount > 0) all.last() else null
    val named = if (hiddenLine != null) all.dropLast(1) else all
    val shown = named.take(maxLines)
    val more = named.size - shown.size
    return UpdateNotificationContent(
        title = title,
        body = body,
        lines = shown + listOfNotNull(hiddenLine),
        summary = if (more > 0) "+$more more" else null,
        single = single
    )
}
