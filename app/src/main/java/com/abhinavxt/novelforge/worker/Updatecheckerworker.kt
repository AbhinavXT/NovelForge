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

            // #23: Group by source to throttle per-host
            val novelsBySource = novels.groupBy { novel ->
                novel.id.substringBefore("_")
            }

            for ((sourcePrefix, sourceNovels) in novelsBySource) {
                var requestCount = 0

                for (novel in sourceNovels) {
                    val source = SourceManager.getSourceFromNovelId(novel.id)
                    if (source == null) {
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

                        val novelUrl = SourceManager.constructNovelUrl(novel.id)
                        if (novelUrl.isBlank() || novelUrl.startsWith("local://")) continue

                        val freshNovel = source.getNovelDetails(novelUrl)
                        if (freshNovel == null) {
                            app.repository.recordUpdateError(novel.id, novel.title, "The source returned no details")
                            continue
                        }
                        app.repository.clearUpdateError(novel.id)
                        val existingMax = chapterDao.getMaxChapterNumber(novel.id) ?: 0

                        // Keep the source status current so a title that just finished is skipped next run.
                        val statusChanged = freshNovel.status.isNotBlank() && freshNovel.status != novel.status
                        // Targeted UPDATEs: the row in hand is a snapshot from the start of the run.
                        if (statusChanged) novelDao.setSourceStatus(novel.id, freshNovel.status)

                        val newChapters = freshNovel.chapters.filter { it.number > existingMax }
                        if (newChapters.isEmpty()) continue

                        val now = System.currentTimeMillis()
                        val newEntities = newChapters.map { ch ->
                            ChapterEntity(
                                id = ch.id,
                                novelId = novel.id,
                                number = ch.number,
                                title = ch.title,
                                url = ch.url,
                                isDownloaded = false,
                                fetchedAt = now
                            )
                        }
                        chapterDao.insertChapters(newEntities)

                        novelDao.setChapterCount(novel.id, freshNovel.chapters.size, now)

                        // Feed row for the Updates screen.
                        updateDao.insertUpdate(
                            updateEntityFor(
                                novelId = novel.id,
                                title = novel.title,
                                cover = effectiveCover(novel.customCover, novel.coverUrl),
                                newChapters = newChapters.size,
                                latestChapterNumber = newChapters.maxOf { it.number },
                                now = now
                            )
                        )

                        updatedNovels.add(Triple(novel.id, novel.title, newChapters.size))
                        Logger.d(TAG, "${novel.title}: ${newChapters.size} new chapters")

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
                                e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                            )
                        }
                    }
                }
            }

            // Send notification if there are updates
            if (updatedNovels.isNotEmpty()) {
                // Titles in hidden categories are never named on the lock screen or shade.
                val hiddenIds = runCatching { db.categoryDao().observeNovelIdsInHiddenCategories().first().toSet() }
                    .getOrDefault(emptySet())
                val (hiddenUpdates, visibleUpdates) = updatedNovels.partition { it.first in hiddenIds }
                sendUpdateNotification(
                    updates = visibleUpdates.map { it.second to it.third },
                    novelIds = visibleUpdates.map { it.first },
                    hiddenCount = hiddenUpdates.size,
                    hiddenChapters = hiddenUpdates.sumOf { it.third },
                    autoDownloaded = autoDownload,
                    queuedNovelIds = queuedIds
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
        queuedNovelIds: Set<String>
    ) {
        createNotificationChannel()

        // Check notification permission on Android 13+
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(
                    context, Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) return
        }

        val text = updateNotificationText(
            updates, hiddenCount, hiddenChapters,
            novelIds.map { autoDownloaded && it in queuedNovelIds }
        )
        val title = text.first
        val body = text.second

        // Deep-link: tapping the notification opens the novel detail screen
        // Single novel → opens that novel. Multiple → opens library.
        val intent = Intent(context, com.abhinavxt.novelforge.MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (novelIds.size == 1 && hiddenCount == 0) {
                putExtra(EXTRA_NAVIGATE_NOVEL, novelIds[0])
            }
        }
        val pendingIntent = PendingIntent.getActivity(
            context, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .build()

        NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
    }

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
    val lines = updates.indices.map { i ->
        val (name, count) = updates[i]
        if (queued.getOrElse(i) { false }) "$name — $count new, queued to download" else "$name — $count new"
    } + listOfNotNull(
        if (hiddenCount > 0) "$hiddenCount ${if (hiddenCount == 1) "title" else "titles"} updated" else null
    )
    return title to lines.joinToString("\n")
}
