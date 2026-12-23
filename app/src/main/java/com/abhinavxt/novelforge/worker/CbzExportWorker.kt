package com.abhinavxt.novelforge.worker

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.manga.CbzPage
import com.abhinavxt.novelforge.data.manga.MangaPaths
import com.abhinavxt.novelforge.data.manga.RemoteChapterDownloader
import com.abhinavxt.novelforge.data.manga.MangaReaderMode
import com.abhinavxt.novelforge.data.manga.cbzFileName
import com.abhinavxt.novelforge.data.manga.comicInfoXml
import com.abhinavxt.novelforge.data.manga.dedupeCbzName
import com.abhinavxt.novelforge.data.manga.eligibleForCbz
import com.abhinavxt.novelforge.data.manga.writeCbz
import com.abhinavxt.novelforge.util.Logger
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Exports a comic's downloaded or imported chapters as one .cbz per chapter into a folder the user
 * picked (a persisted SAF tree URI), inside a sub-folder named after the series.
 *
 * Enqueue with [CbzExportWorker.enqueue]. Unique work per novel; a second request while one runs
 * is ignored (KEEP).
 */
class CbzExportWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        // Source comics are read for the whole export: hold off a storage move meanwhile (imported comics never move).
        if (inputData.getString(KEY_NOVEL_ID)?.startsWith("local_") != false) return export()
        if (!RemoteChapterDownloader.tryBeginExport()) {
            notifyDone("Export failed", "Comic pages are being moved to other storage. Try again when the move has finished.")
            return Result.failure()
        }
        try { return export() } finally { RemoteChapterDownloader.endExport() }
    }

    private suspend fun export(): Result {
        val novelId = inputData.getString(KEY_NOVEL_ID) ?: return Result.failure()
        val tree = inputData.getString(KEY_TREE_URI)?.let(Uri::parse) ?: return Result.failure()
        val from = inputData.getInt(KEY_FROM, Int.MIN_VALUE)
        val to = inputData.getInt(KEY_TO, Int.MAX_VALUE)
        val resolver = applicationContext.contentResolver

        val granted = resolver.persistedUriPermissions.any { it.uri == tree && it.isWritePermission }
        if (!granted) {
            Logger.w(TAG, "Export folder permission missing")
            notifyDone("Export failed", "The export folder is no longer accessible")
            return Result.failure()
        }

        val db = AppDatabase.getDatabase(applicationContext)
        val novel = db.novelDao().getNovelById(novelId) ?: return Result.failure()
        val isLocal = novelId.startsWith("local_")
        val rtl = MangaReaderMode.parse(novel.readerMode) in setOf(MangaReaderMode.PAGED_RTL, MangaReaderMode.SPREAD_RTL)
        val bookDir = MangaPaths.dirFor(applicationContext.filesDir, novelId)

        // Resolve the work list first so progress has a total.
        val candidates = db.chapterDao().getChaptersForNovelOnce(novelId)
            .let { inListPositions(it, from, to) }
            .mapNotNull { ch ->
                val pages = db.mangaPageDao().pagesForChapter(ch.id)
                val temporary = db.chapterDao().getChapterById(ch.id)?.readerCacheAt != null
                val firstExists = pages.firstOrNull()?.let { File(bookDir, it.fileName).isFile } == true
                if (eligibleForCbz(isLocal, ch.isDownloaded, temporary, pages.isNotEmpty(), firstExists)) ch to pages else null
            }
        if (candidates.isEmpty()) {
            notifyDone("Nothing to export", "No downloaded chapters in that range")
            return Result.success()
        }

        try {
            val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            val seriesFolder = seriesFolder(tree, parent, novel.title) ?: run {
                notifyDone("Export failed", "Could not create a folder for ${novel.title}")
                return Result.failure()
            }
            val taken = childNames(tree, seriesFolder).toMutableSet()

            var exported = 0
            var skippedPages = 0
            var failed = 0
            for ((i, entry) in candidates.withIndex()) {
                currentCoroutineContext().ensureActive()
                val (ch, pages) = entry
                promote(progress(novel.title, i, candidates.size))
                val name = dedupeCbzName(cbzFileName(novel.title, ch.title), taken)
                val doc = DocumentsContract.createDocument(resolver, seriesFolder, CBZ_MIME, name)
                if (doc == null) {
                    failed++
                    continue
                }
                try {
                    val job = currentCoroutineContext()[Job]
                    val result = withContext(Dispatchers.IO) {
                        resolver.openOutputStream(doc)!!.let { CancellableOutputStream(it, job) }.buffered().use { out ->
                        writeCbz(out, pages.map { CbzPage(File(bookDir, it.fileName), it.width, it.height) }) { sizes ->
                            comicInfoXml(
                                series = novel.title,
                                title = ch.title,
                                number = ch.number.toString(),
                                writer = novel.author.takeIf { it.isNotBlank() },
                                summary = novel.description.takeIf { it.isNotBlank() },
                                pageCount = sizes.size,
                                rtl = rtl,
                                pages = sizes
                            )
                        }
                        }
                    }
                    if (result.written == 0) {
                        runCatching { DocumentsContract.deleteDocument(resolver, doc) }
                        failed++
                    } else {
                        taken += name
                        exported++
                        skippedPages += result.missing.size
                    }
                } catch (e: CancellationException) {
                    runCatching { DocumentsContract.deleteDocument(resolver, doc) }
                    throw e
                } catch (e: Exception) {
                    Logger.e(TAG, "Export of ${ch.title} failed", e)
                    runCatching { DocumentsContract.deleteDocument(resolver, doc) }
                    failed++
                }
            }

            val detail = buildList {
                if (failed > 0) add("$failed failed")
                if (skippedPages > 0) add("$skippedPages missing pages skipped")
            }.joinToString(", ")
            notifyDone("Exported $exported chapters", detail.ifEmpty { novel.title })
            return Result.success()
        } finally {
            NotificationManagerCompat.from(applicationContext).cancel(PROGRESS_ID)
        }
    }

    /** Existing child folder named [title], else a new one. */
    private fun seriesFolder(tree: Uri, parent: Uri, title: String): Uri? {
        val resolver = applicationContext.contentResolver
        val folderName = cbzFileName(title, "").removeSuffix(".cbz")
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(parent))
        resolver.query(
            children,
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE
            ),
            null, null, null
        )?.use { c ->
            while (c.moveToNext()) {
                if (c.getString(1) == folderName && c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) {
                    return DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0))
                }
            }
        }
        return DocumentsContract.createDocument(resolver, parent, DocumentsContract.Document.MIME_TYPE_DIR, folderName)
    }

    private fun childNames(tree: Uri, folder: Uri): Set<String> {
        val names = HashSet<String>()
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(folder))
        applicationContext.contentResolver.query(
            children, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null
        )?.use { c -> while (c.moveToNext()) c.getString(0)?.let(names::add) }
        return names
    }

    private fun canNotify(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(
                applicationContext, Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED

    private fun progress(title: String, done: Int, total: Int): android.app.Notification {
        ensureChannel(applicationContext)
        return NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Exporting $title")
            .setContentText("$done of $total chapters")
            .setProgress(total, done, false)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setSilent(true)
            .build()
    }

    private suspend fun promote(notification: android.app.Notification) {
        try {
            setForeground(
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ForegroundInfo(PROGRESS_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                } else {
                    ForegroundInfo(PROGRESS_ID, notification)
                }
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The system can refuse a start from the background; the work still runs while the app lives.
            Logger.e(TAG, "Could not run in the foreground", e)
        }
    }

    private fun notifyDone(title: String, text: String) {
        ensureChannel(applicationContext)
        if (!canNotify()) return
        try {
            NotificationManagerCompat.from(applicationContext).notify(
                RESULT_ID,
                NotificationCompat.Builder(applicationContext, CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setAutoCancel(true)
                    .build()
            )
        } catch (_: SecurityException) {
        }
    }

    companion object {
        private const val TAG = "CbzExportWorker"
        const val KEY_NOVEL_ID = "novelId"
        const val KEY_TREE_URI = "treeUri"
        const val KEY_FROM = "fromNumber"
        const val KEY_TO = "toNumber"
        private const val CBZ_MIME = "application/vnd.comicbook+zip"
        private const val CHANNEL_ID = "cbz_export"
        private const val PROGRESS_ID = 7_200_000
        private const val RESULT_ID = 7_200_001

        fun workName(novelId: String) = "cbz_export_$novelId"

        /**
         * Queues an export of the chapters at 1-based list positions [fromPosition]..[toPosition] (inclusive; defaults = all)
         * into the SAF tree [treeUri]. The caller must have persisted write access to the tree
         * (takePersistableUriPermission) first.
         */
        fun enqueue(
            context: Context,
            novelId: String,
            treeUri: Uri,
            fromPosition: Int = Int.MIN_VALUE,
            toPosition: Int = Int.MAX_VALUE
        ) {
            val request = OneTimeWorkRequestBuilder<CbzExportWorker>()
                .setInputData(
                    Data.Builder()
                        .putString(KEY_NOVEL_ID, novelId)
                        .putString(KEY_TREE_URI, treeUri.toString())
                        .putInt(KEY_FROM, fromPosition)
                        .putInt(KEY_TO, toPosition)
                        .build()
                )
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(workName(novelId), ExistingWorkPolicy.KEEP, request)
        }

        private fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            if (manager.getNotificationChannel(CHANNEL_ID) != null) return
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Comic export", NotificationManager.IMPORTANCE_LOW)
                    .apply { description = "Progress of comics exported as CBZ" }
            )
        }
    }
}

/** Checks [job] on every write, so a cancel stops the export within a page instead of after the chapter. */
private class CancellableOutputStream(out: java.io.OutputStream, private val job: Job?) :
    java.io.FilterOutputStream(out) {
    override fun write(b: Int) {
        job?.ensureActive()
        out.write(b)
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        job?.ensureActive()
        out.write(b, off, len)
    }
}

/** The items at 1-based list positions [from]..[to] (what the Range dialog shows), not those whose number falls there. */
internal fun <T> inListPositions(items: List<T>, from: Int, to: Int): List<T> =
    items.filterIndexed { index, _ -> index + 1 in from..to }
