package com.abhinavxt.novelforge.worker

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.abhinavxt.novelforge.MainActivity
import com.abhinavxt.novelforge.NovelReaderApplication
import com.abhinavxt.novelforge.data.DownloadQueue
import com.abhinavxt.novelforge.data.database.DownloadQueueEntity
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.ContentType
import com.abhinavxt.novelforge.data.manga.RemoteChapterDownloader
import com.abhinavxt.novelforge.data.source.SourceManager
import com.abhinavxt.novelforge.util.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.withContext

/**
 * Drains the download queue in queue order, outside any screen, with up to "sources at once" lanes.
 * A source never has two chapters in flight, so its own rate limit and politeness delay hold.
 *
 * Run as unique work, so there is only ever one; enqueuing more chapters while it
 * runs just adds rows it will pick up. State lives in the table, not here: if the
 * process dies the next run starts from whatever the rows say.
 */
class ChapterDownloadWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    private val manager = (context.applicationContext as NovelReaderApplication).downloadManager
    private val queue = manager.queue
    private val database = AppDatabase.getDatabase(context)
    private val downloader = RemoteChapterDownloader(context)

    override suspend fun doWork(): Result {
        if (manager.isPaused) return Result.success()

        val done = AtomicInteger(0)
        val failed = AtomicInteger(0)
        val foreground = AtomicBoolean(false)
        // Sources that asked for a browser check this run, for the result notification only. The hold itself is
        // stored on the rows (see DownloadQueue.holdSource), so it survives the run and nothing restarts it.
        val held: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
        val wifiLock = acquireWifiLock()
        try {
            // Rows added after the last lane left but before we return would wait until the next launch,
            // so look again before finishing.
            while (true) {
                // No lane is running here, so anything still DOWNLOADING belongs to a run that never finished.
                queue.requeueInterrupted()
                runLanes(done, failed, foreground, held)
                // Held rows are never claimable, so this ends once only they are left; a Retry that landed meanwhile
                // made its rows claimable again and is picked up here.
                if (manager.isPaused || queue.next() == null) break
            }
            // Chapters may have landed for a book whose audiobook export was waiting for them.
            runCatching {
                val app = applicationContext as NovelReaderApplication
                com.abhinavxt.novelforge.data.tts.export.ExportWiring
                    .autoExporter(applicationContext, app.repository, manager).onContentLanded()
            }
            val needBrowser = queue.waitingFor(held)
            if (failed.get() > 0 || needBrowser > 0) notifyResult(done.get(), failed.get(), needBrowser)
            return Result.success()
        } finally {
            // Paused, cancelled, the network went or a lane crashed: every chapter in flight goes back in line.
            runCatching { wifiLock?.release() }
            withContext(NonCancellable) {
                runCatching { queue.requeueInterrupted() }
                NotificationManagerCompat.from(applicationContext).cancel(PROGRESS_ID)
            }
        }
    }

    /** Keeps the Wi-Fi radio out of power saving while chapters download; null when the system won't give one. */
    @Suppress("DEPRECATION")
    private fun acquireWifiLock(): WifiManager.WifiLock? = runCatching {
        // Low latency only works with the app in front; high performance also covers screen-off downloads until 34.
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) WifiManager.WIFI_MODE_FULL_LOW_LATENCY
        else WifiManager.WIFI_MODE_FULL_HIGH_PERF
        applicationContext.getSystemService(WifiManager::class.java)?.createWifiLock(mode, WORK_NAME)?.apply {
            setReferenceCounted(false)
            acquire()
        }
    }.onFailure { Logger.e(TAG, "Could not take a Wi-Fi lock", it) }.getOrNull()

    private suspend fun runLanes(
        done: AtomicInteger, failed: AtomicInteger, foreground: AtomicBoolean, held: MutableSet<String>
    ) {
        // Guards row claiming and the busy set, so no row is taken twice and no source runs two at once.
        val lock = Mutex()
        val busy = HashSet<String>()
        var active = 0
        coroutineScope {
            repeat(manager.sourcesAtOnce.value) {
                launch {
                    while (true) {
                        // Read before looking, so a signal that lands after the look is not missed.
                        val seen = manager.wake.value
                        var key: String? = null
                        var exit = false
                        val claimed = lock.withLock {
                            val row = queue.claimNext(busy)
                            if (row == null) {
                                // Leave only when nothing waits and no lane can add more by failing and retrying.
                                exit = active == 0 && queue.next() == null
                            } else {
                                key = queue.sourceKeyOf(row)
                                busy += key!!
                                active++
                            }
                            row
                        }
                        if (claimed == null) {
                            if (exit) break
                            // Either every waiting chapter belongs to a busy source or other lanes are still
                            // working: sleep until a source frees up or rows are added.
                            withTimeoutOrNull(IDLE_WAIT_MS) { manager.wake.first { it != seen } }
                            continue
                        }
                        try {
                            val notification = progressNotification(
                                downloadNotificationTitle(claimed.novelTitle, isHiddenTitle(claimed.novelId)),
                                done.get(), done.get() + queue.pendingCount()
                            )
                            if (foreground.compareAndSet(false, true)) {
                                if (!promote(notification)) foreground.set(false)
                            } else notify(PROGRESS_ID, notification)
                            try {
                                process(claimed, done, failed, held, key!!)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                // A database error on one row must not take the other lanes down with it.
                                Logger.e(TAG, "Could not download ${claimed.chapterTitle}", e)
                                val outcome = runCatching {
                                    queue.recordFailure(claimed, e.message ?: e.javaClass.simpleName)
                                }.getOrNull()
                                if (outcome is DownloadQueue.Outcome.GaveUp) failed.incrementAndGet()
                            }
                        } finally {
                            withContext(NonCancellable) {
                                lock.withLock { busy -= key!!; active-- }
                                manager.signalWork()
                            }
                        }
                    }
                }
            }
        }
    }

    /** Downloads one claimed row and holds its source for the retry and politeness delays. */
    private suspend fun process(
        row: DownloadQueueEntity, done: AtomicInteger, failed: AtomicInteger, held: MutableSet<String>, key: String
    ) {
        val isManga = com.abhinavxt.novelforge.data.manga.contentTypeFor(
            row.novelId, database.novelDao().getNovelById(row.novelId)?.contentType
        ) == ContentType.MANGA
        val result = if (isManga) {
            queue.attemptRemote(row) { downloader.download(it.novelId, it.chapterId, it.chapterUrl) }
        } else {
            queue.attempt(row) { fetch(it) }
        }
        when (val outcome = result) {
            DownloadQueue.Outcome.Done -> {
                done.incrementAndGet()
                manager.noteCompleted(row.novelId)
            }
            DownloadQueue.Outcome.WillRetry -> delay(RETRY_DELAY_MS * (row.attempts + 1))
            DownloadQueue.Outcome.BrowserCheck -> {
                // The rest of this source waits for the user to pass the check; no point asking again now.
                held += key
                Logger.d(TAG, "Browser check needed for source $key")
                return
            }
            is DownloadQueue.Outcome.GaveUp -> {
                failed.incrementAndGet()
                Logger.d(TAG, "Gave up on ${row.chapterTitle}: ${outcome.error}")
            }
        }

        // Be polite to the source. Comic pages are already held to the per-host connection cap.
        if (!isManga) delay(POLITENESS_DELAY_MS)
    }

    private suspend fun fetch(row: com.abhinavxt.novelforge.data.database.DownloadQueueEntity): String? =
        queue.fetchText(row)

    /** Makes the run a foreground service so the system doesn't stop it with the app closed. */
    private suspend fun promote(notification: android.app.Notification): Boolean = try {
        setForeground(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ForegroundInfo(PROGRESS_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                ForegroundInfo(PROGRESS_ID, notification)
            }
        )
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // The system can refuse a start from the background; the work still runs while the app lives.
        Logger.e(TAG, "Could not run in the foreground", e)
        false
    }

    private fun canNotify(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(
                applicationContext, Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED

    private fun notify(id: Int, notification: android.app.Notification) {
        if (!canNotify()) return
        try { NotificationManagerCompat.from(applicationContext).notify(id, notification) } catch (_: SecurityException) { }
    }

    private fun actionIntent(action: String, requestCode: Int): PendingIntent =
        PendingIntent.getBroadcast(
            applicationContext, requestCode,
            Intent(applicationContext, DownloadActionReceiver::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    private fun openDownloadsIntent(): PendingIntent =
        PendingIntent.getActivity(
            applicationContext, 1,
            Intent(applicationContext, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_OPEN_DOWNLOADS, true)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    private fun openAppIntent(): PendingIntent =
        PendingIntent.getActivity(
            applicationContext, 0,
            Intent(applicationContext, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    /** Titles in hidden categories are never named in a notification. */
    private suspend fun isHiddenTitle(novelId: String): Boolean = runCatching {
        novelId in database.categoryDao().observeNovelIdsInHiddenCategories().first()
    }.getOrDefault(false)

    private fun progressNotification(novelTitle: String, done: Int, total: Int): android.app.Notification {
        ensureChannel(applicationContext)
        return NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(if (novelTitle.isBlank()) "Downloading" else "Downloading $novelTitle")
            .setContentText("$done of $total")
            .setProgress(total.coerceAtLeast(1), done, false)
            .setContentIntent(openAppIntent())
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setSilent(true)
            .addAction(0, "Pause", actionIntent(DownloadActionReceiver.ACTION_PAUSE, 1))
            .addAction(0, "Cancel", actionIntent(DownloadActionReceiver.ACTION_CANCEL, 2))
            .build()
    }

    private fun notifyResult(done: Int, failed: Int, needBrowser: Int) {
        ensureChannel(applicationContext)
        notify(
            RESULT_ID,
            NotificationCompat.Builder(applicationContext, CHANNEL_ID)
                .setSmallIcon(if (failed > 0) android.R.drawable.stat_notify_error else android.R.drawable.stat_sys_warning)
                .setContentTitle(downloadResultTitle(done, failed, needBrowser))
                .setContentText(if (done == 0 && failed == 0) "Open Downloads to pass the check" else downloadResultText(failed, needBrowser))
                .setContentIntent(openDownloadsIntent())
                .setAutoCancel(true)
                .build()
        )
    }

    companion object {
        private const val TAG = "ChapterDownloadWorker"
        const val WORK_NAME = "chapter_downloads"

        /** Intent extra on the result notification: open the Downloads screen. */
        const val EXTRA_OPEN_DOWNLOADS = "open_downloads"

        /** Retry after the minimum backoff, not minutes: a stopped user-started download should resume promptly. */
        const val RETRY_DELAY_SECONDS = 10L

        fun request(wifiOnly: Boolean): OneTimeWorkRequest =
            OneTimeWorkRequestBuilder<ChapterDownloadWorker>()
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                        .build()
                )
                .setBackoffCriteria(BackoffPolicy.LINEAR, RETRY_DELAY_SECONDS, TimeUnit.SECONDS)
                .build()
        private const val CHANNEL_ID = "chapter_downloads"
        private const val PROGRESS_ID = 7_100_000
        private const val RESULT_ID = 7_100_001
        private const val POLITENESS_DELAY_MS = 500L
        private const val RETRY_DELAY_MS = 2_000L
        private const val IDLE_WAIT_MS = 5_000L

        private fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            if (manager.getNotificationChannel(CHANNEL_ID) != null) return
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Chapter downloads", NotificationManager.IMPORTANCE_LOW)
                    .apply { description = "Progress of chapters downloading in the background" }
            )
        }
    }
}

/** Handles the Pause and Cancel buttons on the download notification. */
class DownloadActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val manager = (context.applicationContext as? NovelReaderApplication)?.downloadManager ?: return
        when (intent.action) {
            ACTION_PAUSE -> manager.pause()
            ACTION_CANCEL -> manager.cancelAll()
        }
    }

    companion object {
        const val ACTION_PAUSE = "com.abhinavxt.novelforge.action.DOWNLOADS_PAUSE"
        const val ACTION_CANCEL = "com.abhinavxt.novelforge.action.DOWNLOADS_CANCEL"
    }
}

/** Name shown in the download notification: blank (generic text) for a title in a hidden category. */
fun downloadNotificationTitle(novelTitle: String, hidden: Boolean): String = if (hidden) "" else novelTitle

/** The result notification's title: a run that only stopped on browser checks says so instead of "Downloaded 0 chapters". */
fun downloadResultTitle(done: Int, failed: Int, needBrowser: Int): String =
    if (done == 0 && failed == 0 && needBrowser > 0) {
        "$needBrowser chapter${if (needBrowser == 1) "" else "s"} need${if (needBrowser == 1) "s" else ""} a browser check"
    } else "Downloaded $done chapters"

/** The result notification's second line: how many chapters failed and how many wait on a browser check. */
fun downloadResultText(failed: Int, needBrowser: Int): String = listOfNotNull(
    "$failed failed".takeIf { failed > 0 },
    "$needBrowser need a browser check".takeIf { needBrowser > 0 }
).joinToString(", ")
