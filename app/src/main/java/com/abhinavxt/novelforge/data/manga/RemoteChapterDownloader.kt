package com.abhinavxt.novelforge.data.manga

import android.content.Context
import android.graphics.BitmapFactory
import androidx.room.withTransaction
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.MangaPageEntity
import com.abhinavxt.novelforge.data.source.PageRequest
import com.abhinavxt.novelforge.data.source.PageSource
import com.abhinavxt.novelforge.data.source.Source
import com.abhinavxt.novelforge.data.source.SourceManager
import com.abhinavxt.novelforge.data.source.plugin.DEFAULT_USER_AGENT
import com.abhinavxt.novelforge.data.source.plugin.PluginManager
import com.abhinavxt.novelforge.util.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Result of one image request. The body is in the destination file when [status] is 2xx. */
class ImageResult(val status: Int, val retryAfterSeconds: Long? = null)

/** Coroutine-context element an [ImageHttp] may use to report `(bytesSoFar, contentLength or null)`. */
class PageProgress(val report: (Long, Long?) -> Unit) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<PageProgress>
}

/** Transport for page images; the app backs it with the plugin OkHttp client, tests with a stub. */
fun interface ImageHttp {
    /** Writes the body to [dest] (at most [maxBytes], else throws IOException) and returns the status. */
    @Throws(IOException::class)
    suspend fun fetch(request: PageRequest, dest: File, maxBytes: Long): ImageResult
}

class OkHttpImageHttp(private val client: () -> OkHttpClient) : ImageHttp {
    override suspend fun fetch(request: PageRequest, dest: File, maxBytes: Long): ImageResult {
        val builder = Request.Builder().url(request.url)
        request.headers.forEach { (k, v) -> builder.header(k, v) }
        if (request.headers.keys.none { it.equals("User-Agent", ignoreCase = true) }) {
            builder.header("User-Agent", DEFAULT_USER_AGENT)
        }
        // callTimeout bounds the whole request, so a server trickling bytes cannot hold the worker.
        val call = client().newBuilder().callTimeout(RemoteChapterDownloader.CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS).build().newCall(builder.build())
        // A blocked socket read ignores thread interrupts; cancelling the call is what unblocks it.
        return coroutineScope {
            val watcher = launch { try { awaitCancellation() } finally { call.cancel() } }
            try {
                val progress = currentCoroutineContext()[PageProgress]
                call.execute().use { response -> readResponse(response, dest, maxBytes, progress) }
            } finally {
                watcher.cancel()
            }
        }
    }

    private fun readResponse(response: okhttp3.Response, dest: File, maxBytes: Long, progress: PageProgress?): ImageResult {
        val body = response.body
        if (!response.isSuccessful || body == null) {
            return ImageResult(response.code, response.header("Retry-After")?.trim()?.toLongOrNull())
        }
        if (body.contentLength() > maxBytes) throw IOException("page larger than ${maxBytes / 1024 / 1024} MB")
        dest.outputStream().use { out ->
            body.byteStream().use { input ->
                val buf = ByteArray(16 * 1024)
                var total = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > maxBytes) throw IOException("page larger than ${maxBytes / 1024 / 1024} MB")
                    out.write(buf, 0, n)
                    progress?.report(total, body.contentLength().takeIf { it > 0 })
                }
            }
        }
        return ImageResult(response.code)
    }
}

/**
 * Downloads a plugin manga chapter into the local comic layout so the reader treats it like
 * an imported one: `filesDir/manga/<novelId>/r/<chapterKey>/<0001>.<ext>`, one [MangaPageEntity]
 * per page (fileName relative to the book dir), chapter flagged downloaded with `content = null`.
 * Everything lands in `manga/.staging/<uuid>` first; rows and flag are written only once every
 * page is on disk, so a chapter is either complete or absent.
 */
class RemoteChapterDownloader(
    private val filesDir: File,
    private val database: AppDatabase,
    private val sourceFor: (novelId: String) -> Source? = SourceManager::getSourceFromNovelId,
    private val http: ImageHttp = OkHttpImageHttp { PluginManager.imageClient },
    private val imageSize: (File) -> Pair<Int, Int>? = ::decodeBounds,
    private val maxPageBytes: Long = MAX_PAGE_BYTES,
    private val maxChapterBytes: Long = MAX_CHAPTER_BYTES,
    private val freeSpace: () -> Long = { filesDir.usableSpace },
    private val pause: suspend (Long) -> Unit = { delay(it) },
) {
    constructor(context: Context) : this(context.filesDir, AppDatabase.getDatabase(context))

    /** [error] is a short user-facing reason when [ok] is false. */
    class Outcome(val ok: Boolean, val error: String? = null)

    private val pageDao = database.mangaPageDao()
    private val chapterDao = database.chapterDao()

    private class Expired : Exception()
    private class PageFailure(message: String) : Exception(message)

    /**
     * Downloads the chapter unless it is already complete. Concurrent calls for the same chapter
     * run one after the other, so the second finds it done. Never throws except for cancellation.
     */
    suspend fun download(
        novelId: String,
        chapterId: String,
        chapterUrl: String,
        onProgress: ((done: Int, total: Int) -> Unit)? = null
    ): Outcome =
        withChapterLock(chapterId) {
            withContext(Dispatchers.IO) {
                if (chapterDao.isDownloaded(chapterId) == true && pageDao.pagesForChapter(chapterId).isNotEmpty()) {
                    return@withContext Outcome(true)
                }
                enter(filesDir)
                try {
                    fetchChapter(novelId, chapterId, chapterUrl, onProgress)
                    Outcome(true)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.e(TAG, "Chapter download failed", e)
                    Outcome(false, e.message ?: "Download failed")
                } finally {
                    leave()
                }
            }
        }

    /** Removes rows, files and the downloaded flag of one chapter. */
    suspend fun delete(novelId: String, chapterId: String) {
        withChapterLock(chapterId) {
            withContext(Dispatchers.IO + NonCancellable) {
                database.withTransaction {
                    pageDao.deleteForChapter(chapterId)
                    chapterDao.deleteDownload(chapterId)
                }
                chapterDir(novelId, chapterId).deleteRecursively()
                // Succeeds only when empty: drop the "r" folder and the book folder once the last chapter is gone.
                File(MangaPaths.dirFor(filesDir, novelId), "r").delete()
                MangaPaths.dirFor(filesDir, novelId).delete()
            }
        }
    }

    private fun chapterDir(novelId: String, chapterId: String) =
        File(File(MangaPaths.dirFor(filesDir, novelId), "r"), chapterKey(chapterId))

    private suspend fun fetchChapter(
        novelId: String,
        chapterId: String,
        chapterUrl: String,
        onProgress: ((Int, Int) -> Unit)?
    ) {
        val source = sourceFor(novelId) as? PageSource ?: throw PageFailure("This source does not provide comic pages")
        var requests = source.getChapterPages(chapterUrl) ?: throw PageFailure("No pages found for this chapter")
        if (requests.isEmpty()) throw PageFailure("No pages found for this chapter")
        val staging = File(remoteStagingRoot(filesDir), UUID.randomUUID().toString())
        val finalDir = chapterDir(novelId, chapterId)
        var committed = false
        var placed = false
        try {
            staging.mkdirs()
            val files = arrayOfNulls<String>(requests.size) // file name inside staging, set once a page is done
            val sizes = arrayOfNulls<Pair<Int, Int>>(requests.size)
            var reResolved = false
            val total = AtomicLong()
            val done = java.util.concurrent.atomic.AtomicInteger()
            onProgress?.invoke(0, requests.size)
            while (true) {
                val expired = AtomicBoolean(false)
                val gate = Semaphore(PARALLEL)
                val pending = files.indices.filter { files[it] == null }
                // A non-expiry failure throws out of the scope and cancels the sibling downloads.
                coroutineScope {
                    pending.map { i ->
                        async {
                            gate.withPermit {
                                if (expired.get()) return@withPermit
                                try {
                                    val (name, size) = fetchPage(requests[i], i, staging, total)
                                    sizes[i] = size
                                    files[i] = name
                                    onProgress?.invoke(done.incrementAndGet(), requests.size)
                                } catch (e: Expired) {
                                    expired.set(true)
                                }
                            }
                        }
                    }.awaitAll()
                }
                if (!expired.get()) break
                if (reResolved) throw PageFailure("Page links expired again")
                reResolved = true
                // Image links are short-lived: ask the plugin for fresh ones and carry on from the failed pages.
                val fresh = source.getChapterPages(chapterUrl)
                if (fresh == null || fresh.size != requests.size) throw PageFailure("Page links expired")
                requests = fresh
            }

            finalDir.deleteRecursively()
            finalDir.parentFile!!.mkdirs()
            if (!staging.renameTo(finalDir)) throw IOException("Could not store the chapter")
            placed = true
            val rel = "r/${chapterKey(chapterId)}"
            val rows = files.indices.map { i ->
                MangaPageEntity(chapterId, i, novelId, "$rel/${files[i]}", sizes[i]!!.first, sizes[i]!!.second)
            }
            // Commit and flag together: a cancellation after commit must not delete the files.
            withContext(NonCancellable) {
                database.withTransaction {
                    pageDao.deleteForChapter(chapterId)
                    pageDao.insertAll(rows)
                    chapterDao.updateDownloadStatus(chapterId, true, null, System.currentTimeMillis())
                }
                committed = true
            }
        } finally {
            if (!committed) {
                withContext(NonCancellable) {
                    staging.deleteRecursively()
                    if (placed) finalDir.deleteRecursively()
                }
            }
            // Only succeed when empty, so another download or an import in flight keeps its folder.
            remoteStagingRoot(filesDir).delete()
            File(filesDir, "manga/.staging").delete()
        }
    }

    /** Downloads one page into [staging]; returns its final file name and pixel size. */
    private suspend fun fetchPage(request: PageRequest, index: Int, staging: File, total: AtomicLong): Pair<String, Pair<Int, Int>> {
        val part = File(staging, "%04d.part".format(index + 1))
        if (freeSpace() < STORAGE_RESERVE_BYTES + maxPageBytes) throw PageFailure("Not enough free storage")
        var result = http.fetch(request, part, maxPageBytes)
        if (result.status == 429) {
            pause((result.retryAfterSeconds ?: 5).coerceIn(1, 30) * 1000)
            result = http.fetch(request, part, maxPageBytes)
        }
        when (result.status) {
            in 200..299 -> Unit
            403, 404, 410 -> throw Expired()
            else -> throw PageFailure("Page ${index + 1} failed (HTTP ${result.status})")
        }
        if (total.addAndGet(part.length()) > maxChapterBytes) throw PageFailure("Chapter is too large")
        if (part.length() > maxPageBytes) throw PageFailure("Page ${index + 1} is too large")
        val ext = sniffExtension(part) ?: throw PageFailure("Page ${index + 1} is not a supported image")
        val size = imageSize(part)?.takeIf { it.first > 0 && it.second > 0 }
            ?: throw PageFailure("Page ${index + 1} could not be read as an image")
        val name = "%04d.%s".format(index + 1, ext)
        if (!part.renameTo(File(staging, name))) throw IOException("Could not store page ${index + 1}")
        return name to size
    }

    companion object {
        private const val TAG = "RemoteChapterDownloader"
        private const val PARALLEL = 3
        const val MAX_PAGE_BYTES = 25L * 1024 * 1024
        const val MAX_CHAPTER_BYTES = 500L * 1024 * 1024
        /** Free space that must remain after a page, so the device is never filled to the brim. */
        const val STORAGE_RESERVE_BYTES = 100L * 1024 * 1024
        const val CALL_TIMEOUT_SECONDS = 120L

        // Process-wide, so the reader, the worker and delete() never touch one chapter at once
        // whichever instance they use. Entries are removed when no caller holds or awaits them.
        private class LockEntry { val mutex = Mutex(); var refs = 0 }
        private val locks = HashMap<String, LockEntry>()

        /** Tests share this static map; a download left running by one test must not block the next. */
        internal fun resetLocksForTests() = synchronized(locks) { locks.clear() }

        private suspend fun <T> withChapterLock(chapterId: String, block: suspend () -> T): T {
            val entry = synchronized(locks) { locks.getOrPut(chapterId) { LockEntry() }.also { it.refs++ } }
            try {
                return entry.mutex.withLock { block() }
            } finally {
                synchronized(locks) { if (--entry.refs == 0) locks.remove(chapterId, entry) }
            }
        }

        // Leftover staging from a killed process is swept once, before the first download of this process.
        private val stagingLock = Any()
        private var swept = false
        private var active = 0

        private fun enter(filesDir: File) = synchronized(stagingLock) {
            if (!swept && active == 0) {
                swept = true
                sweepStaging(filesDir)
            }
            active++
        }

        private fun leave() = synchronized(stagingLock) { active-- }

        internal fun remoteStagingRoot(filesDir: File) = File(filesDir, "manga/.staging/remote")

        internal fun sweepStaging(filesDir: File) {
            // Only this downloader's own subfolder: MangaImporter keeps its working dirs beside it.
            MangaImporter.cleanStaleStaging(remoteStagingRoot(filesDir), System.currentTimeMillis(), -1)
            remoteStagingRoot(filesDir).delete()
            File(filesDir, "manga/.staging").delete()
        }

        /** First 12 hex of sha1(chapterId): ids with odd characters never become paths. */
        fun chapterKey(chapterId: String): String =
            MessageDigest.getInstance("SHA-1").digest(chapterId.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }.take(12)

        /** Extension from the file's magic bytes, or null when it is not a supported image. */
        internal fun sniffExtension(file: File): String? {
            val h = ByteArray(12)
            val n = file.inputStream().use { it.read(h) }
            if (n < 12) return null
            fun at(off: Int, s: String) = s.indices.all { h[off + it] == s[it].code.toByte() }
            return when {
                h[0] == 0xFF.toByte() && h[1] == 0xD8.toByte() && h[2] == 0xFF.toByte() -> "jpg"
                h[0] == 0x89.toByte() && at(1, "PNG") -> "png"
                at(0, "GIF8") -> "gif"
                at(0, "RIFF") && at(8, "WEBP") -> "webp"
                at(4, "ftyp") && (at(8, "avif") || at(8, "avis")) -> "avif"
                else -> null
            }
        }

        private fun decodeBounds(file: File): Pair<Int, Int>? {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, o)
            return if (o.outWidth > 0 && o.outHeight > 0) o.outWidth to o.outHeight else null
        }
    }
}
