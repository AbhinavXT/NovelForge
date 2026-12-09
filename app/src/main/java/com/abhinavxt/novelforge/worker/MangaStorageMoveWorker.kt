package com.abhinavxt.novelforge.worker

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.room.withTransaction
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.abhinavxt.novelforge.data.manga.ComicStoragePrefs
import com.abhinavxt.novelforge.data.manga.MangaPaths
import com.abhinavxt.novelforge.data.manga.RemoteChapterDownloader
import com.abhinavxt.novelforge.util.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** One file of a move: path relative to the source root and its size. */
data class MoveItem(val rel: String, val size: Long)

/** Pure helpers of the storage move; the worker only sequences them. */
object MangaMovePlan {
    /** Files under [src] that move: skips dot-folders (staging) and imported `local_*` books, which stay internal. */
    fun plan(src: File): List<MoveItem> {
        if (!src.isDirectory) return emptyList()
        val items = ArrayList<MoveItem>()
        src.listFiles { f -> f.isDirectory && !f.name.startsWith(".") && !f.name.startsWith("local_") }?.sortedBy { it.name }?.forEach { book ->
            // walkTopDown follows directory order, which some filesystems leave unsorted.
            book.walkTopDown().filter { it.isFile && !it.name.endsWith(PART_SUFFIX) }
                .map { MoveItem(it.relativeTo(src).path, it.length()) }
                .sortedBy { it.rel }
                .forEach { items += it }
        }
        return items
    }

    /** True when [item] is already in [dst] with the right size (a finished earlier copy). */
    fun isCopied(item: MoveItem, dst: File): Boolean = File(dst, item.rel).let { it.isFile && it.length() == item.size }

    fun bytesToCopy(items: List<MoveItem>, dst: File): Long = items.filterNot { isCopied(it, dst) }.sumOf { it.size }

    /** Copies [item]; false (nothing left behind) when the source vanished, e.g. the page was deleted meanwhile. */
    @Throws(IOException::class)
    fun copyOrSkip(src: File, dst: File, item: MoveItem): Boolean {
        if (!isCopied(item, dst) && !src.exists()) return false
        return try {
            copyVerified(src, dst, item); true
        } catch (e: IOException) {
            if (!src.exists()) false else throw e
        }
    }

    /** True when switching to internal must be refused: the active root is on a card that is gone. */
    fun switchBlockedByMissingCard(activeBase: String?, rootAvailable: Boolean): Boolean = activeBase != null && !rootAvailable

    /** Every item present in [dst] with its size. */
    fun verified(items: List<MoveItem>, dst: File): Boolean = items.all { isCopied(it, dst) }

    /** Copies to a `.mvpart` sibling, checks the size, then renames, so a killed copy never looks complete. */
    @Throws(IOException::class)
    fun copyVerified(src: File, dst: File, item: MoveItem) {
        val target = File(dst, item.rel)
        if (isCopied(item, dst)) return
        target.parentFile?.mkdirs()
        val part = File(target.parentFile, target.name + PART_SUFFIX)
        try {
            src.copyTo(part, overwrite = true)
        } catch (e: IOException) {
            part.delete(); throw e
        }
        if (part.length() != item.size) { part.delete(); throw IOException("Copy of ${item.rel} is incomplete") }
        if (!part.renameTo(target)) { part.delete(); throw IOException("Could not place ${item.rel}") }
    }

    /** Deletes each source file only after re-checking its copy, then removes emptied folders. Returns files kept (copy missing). */
    fun deleteVerifiedSources(items: List<MoveItem>, srcRoot: File, dstRoot: File): Int {
        var kept = 0
        for (item in items) {
            val s = File(srcRoot, item.rel)
            if (!s.exists()) continue
            if (isCopied(item, dstRoot)) s.delete() else kept++
        }
        // Prune folders that became empty (deepest first); non-empty ones simply fail to delete.
        srcRoot.listFiles { f -> f.isDirectory && !f.name.startsWith(".") && !f.name.startsWith("local_") }?.forEach { book ->
            book.walkBottomUp().filter { it.isDirectory }.forEach { it.delete() }
        }
        return kept
    }

    /** Removes copies this move made in [dst] (used when it fails for good, never when it is merely interrupted). */
    fun discardCopies(items: List<MoveItem>, dst: File) {
        items.forEach { File(dst, it.rel).delete(); File(File(dst, it.rel).parentFile, File(dst, it.rel).name + PART_SUFFIX).delete() }
        dst.listFiles { f -> f.isDirectory }?.forEach { book -> book.walkBottomUp().filter { it.isDirectory }.forEach { it.delete() } }
    }

    /** True when the roots are the same or one sits inside the other (a move would copy a tree into itself). */
    fun overlaps(a: File, b: File): Boolean {
        val x = a.canonicalPath + File.separator
        val y = b.canonicalPath + File.separator
        return x.startsWith(y) || y.startsWith(x)
    }

    const val PART_SUFFIX = ".mvpart"
}

/**
 * Moves comic pages between internal storage and an SD card. Copy, verify, switch, then delete the
 * source file by file. Progress is derived from what is on disk, so a killed run resumes where it
 * stopped; the source is only deleted once every copy is verified and the active root has switched.
 */
class MangaStorageMoveWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val prefs = ComicStoragePrefs(applicationContext)
        val move = prefs.pendingMove ?: return@withContext Result.success()
        val from = File(move.fromRoot)
        val to = File(move.toRoot)
        if (move.toBase != null && !File(move.toBase).isDirectory) {
            if (prefs.externalBase == move.toBase) {
                // Already switched to the card before the interruption: pages are on the card, only leftovers on the
                // phone remain. Keep the move pending so they are removed once the card is back.
                prefs.lastError = "The SD card is not available. Reinsert it to finish moving; the remaining copies on the phone are kept until then."
                return@withContext Result.success()
            }
            return@withContext fail(prefs, "The SD card is not available. The comics stay where they are.", from, to, emptyList())
        }
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        ensureChannel(nm)
        promote(notification("Preparing…", 0, 0))
        if (!RemoteChapterDownloader.beginMove()) {
            // Readers or downloads still busy: try again later rather than copying a moving target.
            return@withContext Result.retry()
        }
        try {
            if (MangaMovePlan.switchBlockedByMissingCard(prefs.externalBase.takeIf { move.toBase == null }, from.parentFile?.isDirectory == true)) {
                return@withContext fail(prefs, "The SD card is not available, so its comics cannot be moved back.", from, to, emptyList())
            }
            if (MangaMovePlan.overlaps(from, to)) {
                return@withContext fail(prefs, "Invalid storage location.", from, to, emptyList())
            }
            var items = MangaMovePlan.plan(from)
            val needed = MangaMovePlan.bytesToCopy(items, to)
            to.mkdirs()
            val free = (if (to.exists()) to else to.parentFile ?: to).usableSpace
            if (needed + RemoteChapterDownloader.STORAGE_RESERVE_BYTES > free) {
                return@withContext fail(prefs, "Not enough free space at the new location. The comics stay where they are.", from, to, items)
            }
            var done = 0L
            val total = items.sumOf { it.size }
            try {
                val vanished = HashSet<String>()
                for ((i, item) in items.withIndex()) {
                    ensureActive()
                    if (!MangaMovePlan.copyOrSkip(File(from, item.rel), to, item)) { vanished += item.rel; continue }
                    done += item.size
                    if (i % 20 == 0) promote(notification("Moving comic pages", done.coerceAtMost(total), total))
                }
                // Pages deleted during the move are simply not part of it (and leave no stray copy).
                if (vanished.isNotEmpty()) {
                    Logger.w(TAG, "${vanished.size} pages vanished during the move; skipped")
                    items.filter { it.rel in vanished }.forEach { File(to, it.rel).delete() }
                    items = items.filter { it.rel !in vanished }
                }
            } catch (e: CancellationException) {
                throw e // keep partial copies: the next run skips what is verified
            } catch (e: IOException) {
                Logger.e(TAG, "Move failed", e)
                return@withContext fail(prefs, "Moving the comics failed (${e.message ?: "I/O error"}). They stay where they are.", from, to, items)
            }
            if (!MangaMovePlan.verified(items, to)) {
                return@withContext fail(prefs, "Could not verify the copied pages. The comics stay where they are.", from, to, items)
            }
            // Switch: from here the new location is authoritative; a kill leaves only source leftovers to delete.
            prefs.externalBase = move.toBase
            MangaPaths.configureRoot(ComicStoragePrefs.rootFor(move.toBase))
            val kept = MangaMovePlan.deleteVerifiedSources(items, from, to)
            if (kept > 0) Logger.w(TAG, "$kept source files kept: copy missing")
            prefs.lastError = null
            prefs.pendingMove = null
            Result.success()
        } finally {
            RemoteChapterDownloader.endMove()
            runCatching { nm?.cancel(PROGRESS_ID) }
        }
    }

    private fun fail(prefs: ComicStoragePrefs, message: String, from: File, to: File, items: List<MoveItem>): Result {
        // Discarding is safe here: the source is untouched and still active.
        if (MangaPaths.root(applicationContext.filesDir).canonicalPath == from.canonicalPath) MangaMovePlan.discardCopies(items, to)
        prefs.lastError = message
        prefs.pendingMove = null
        return Result.failure()
    }

    private fun notification(text: String, done: Long, total: Long): android.app.Notification =
        NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Moving comic pages")
            .setContentText(text)
            .setProgress(if (total > 0) 100 else 0, if (total > 0) (done * 100 / total).toInt() else 0, total == 0L)
            .setOngoing(true)
            .setSilent(true)
            .build()

    private suspend fun promote(notification: android.app.Notification) {
        try {
            setForeground(
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ForegroundInfo(PROGRESS_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                else ForegroundInfo(PROGRESS_ID, notification)
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Could not run in the foreground", e)
        }
    }

    private fun ensureChannel(nm: NotificationManager?) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || nm == null) return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        nm.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Comic storage", NotificationManager.IMPORTANCE_LOW))
    }

    companion object {
        private const val TAG = "MangaStorageMove"
        const val WORK_NAME = "manga_storage_move"
        private const val CHANNEL_ID = "comic_storage"
        private const val PROGRESS_ID = 7_200_010

        /** Records the move and starts (or resumes) it. [toBase] null = back to internal. */
        fun start(context: Context, toBase: String?) {
            val prefs = ComicStoragePrefs(context)
            val filesDir = context.filesDir
            if (prefs.pendingMove == null) {
                if (MangaMovePlan.switchBlockedByMissingCard(prefs.externalBase, MangaPaths.isRootAvailable())) {
                    prefs.lastError = "The SD card is not available, so its comics cannot be moved. Insert it, or switch anyway in Settings."
                    return
                }
                val from = MangaPaths.root(filesDir)
                val to = ComicStoragePrefs.rootFor(toBase) ?: MangaPaths.internalRoot(filesDir)
                if (from.canonicalPath == to.canonicalPath) return
                prefs.lastError = null
                prefs.pendingMove = ComicStoragePrefs.PendingMove(from.path, to.path, toBase)
            }
            enqueue(context)
        }

        /**
         * Leaves a missing SD card: switches the active root to internal and clears the downloaded flag and page rows of
         * every source comic chapter whose files are gone, so they can be downloaded again. Pages that still exist stay.
         */
        suspend fun abandonCard(context: Context): String = withContext(Dispatchers.IO) {
            val app = context.applicationContext
            abandonCardWith(com.abhinavxt.novelforge.data.database.AppDatabase.getDatabase(app), ComicStoragePrefs(app), app.filesDir)
        }

        /** Core of [abandonCard]; returns a message for the user. Never throws except cancellation. */
        internal suspend fun abandonCardWith(
            db: com.abhinavxt.novelforge.data.database.AppDatabase, prefs: ComicStoragePrefs, filesDir: File, gateWaitMs: Long = 5_000
        ): String {
            if (!RemoteChapterDownloader.beginMove(gateWaitMs)) return "Comic storage is busy. Try again in a moment."
            try {
                val cleared = clearLostChapters(db, MangaPaths.internalRoot(filesDir))
                prefs.externalBase = null
                prefs.pendingMove = null
                prefs.lastError = null
                MangaPaths.configureRoot(null)
                return "Switched to internal storage. $cleared chapters marked not downloaded."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "Leaving the SD card failed", e)
                return "Could not switch storage: ${e.message ?: "unknown error"}. Nothing was changed."
            } finally {
                RemoteChapterDownloader.endMove()
            }
        }

        /**
         * In one transaction, clears page rows and the downloaded flag of every source comic chapter that is not
         * completely present under [internalRoot] (missing or partial). Returns how many were cleared.
         */
        internal suspend fun clearLostChapters(db: com.abhinavxt.novelforge.data.database.AppDatabase, internalRoot: File): Int =
            db.withTransaction {
                var n = 0
                for (chapterId in db.mangaPageDao().chapterIdsWithPages()) {
                    val novelId = db.chapterDao().getChapterById(chapterId)?.novelId ?: continue
                    if (MangaPaths.internalOnly(novelId)) continue
                    val dir = File(internalRoot, MangaPaths.segment(novelId))
                    val pages = db.mangaPageDao().pagesForChapter(chapterId)
                    if (pages.any { !File(dir, it.fileName).isFile }) {
                        db.mangaPageDao().deleteForChapter(chapterId)
                        db.chapterDao().deleteDownload(chapterId)
                        n++
                    }
                }
                n
            }

        /** Re-enqueues an interrupted move; call at startup. */
        fun resumeIfPending(context: Context) {
            if (ComicStoragePrefs(context).pendingMove != null) enqueue(context)
        }

        private fun enqueue(context: Context) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                WORK_NAME, ExistingWorkPolicy.KEEP, OneTimeWorkRequestBuilder<MangaStorageMoveWorker>().build()
            )
        }
    }
}
