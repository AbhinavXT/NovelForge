package com.abhinavxt.novelforge.data.manga

import com.abhinavxt.novelforge.data.Tags
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.net.Uri
import android.provider.DocumentsContract
import androidx.room.withTransaction
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.ChapterEntity
import com.abhinavxt.novelforge.data.database.ContentType
import com.abhinavxt.novelforge.data.database.MangaPageEntity
import com.abhinavxt.novelforge.data.database.NovelEntity
import com.abhinavxt.novelforge.data.epub.DocumentFormat
import com.abhinavxt.novelforge.data.epub.EpubImporter.ImportResult
import com.abhinavxt.novelforge.util.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipFile
import kotlin.coroutines.coroutineContext

/**
 * Imports comics (CBZ/ZIP, CBR/CB7/CBT files and folders of images) as MANGA books.
 *
 * Pages are extracted to `filesDir/manga/<novelId>/<chapterNo>/<0001>.<ext>`;
 * [MangaPageEntity.fileName] is the path relative to the book directory
 * (`"<chapterNo>/<0001>.<ext>"`). Chapter rows carry no text (`content = null`,
 * `isDownloaded = true`). Extraction happens in `manga/.staging/<uuid>`, which is
 * renamed into place just before a single DB transaction, and removed on any
 * failure or cancellation.
 */
class MangaImporter(
    private val context: Context,
    private val database: AppDatabase = AppDatabase.getDatabase(context)
) {
    private val novelDao = database.novelDao()
    private val chapterDao = database.chapterDao()
    private val pageDao = database.mangaPageDao()

    /**
     * A readable file inside an archive or folder. [name] is its normalised relative path.
     * [localFile] is set when the bytes already sit in a private staging file (RAR/7z
     * extraction), so the pipeline can move it instead of copying it again.
     */
    private class Entry(
        val name: String,
        val size: Long,
        val localFile: File? = null,
        val open: () -> InputStream
    )

    /**
     * Import a CBZ/ZIP file. The file is copied to the cache while hashing, so
     * a duplicate is rejected before anything is extracted.
     * [sourceUri] is recorded on the book when the caller holds lasting access.
     */
    suspend fun importCbz(uri: Uri, sourceUri: String? = null, existing: NovelEntity? = null): ImportResult =
        importFile(uri, sourceUri, "cbz", existing) { temp, fallbackTitle, hash, budget ->
            try {
                ZipFile(temp).use { zip ->
                    val entries = ArrayList<Entry>()
                    val all = zip.entries()
                    var count = 0
                    while (all.hasMoreElements()) {
                        val e = all.nextElement()
                        if (e.isDirectory) continue
                        if (++count > MAX_ENTRIES) {
                            return@use ImportResult.Error(
                                "This archive has too many files (limit $MAX_ENTRIES)."
                            )
                        }
                        val path = ComicLayout.safePath(e.name) ?: continue
                        entries.add(Entry(path, e.size) { zip.getInputStream(e) })
                    }
                    importEntries(entries, fallbackTitle, hash, sourceUri, budget, existing = existing)
                }
            } catch (e: java.util.zip.ZipException) {
                Logger.e(TAG, "Not a readable zip", e)
                ImportResult.Error("Could not open this file as a CBZ/ZIP archive.")
            }
        }

    /**
     * Import an EPUB that [MangaEpubProbe] found to be a comic. [file] is a readable copy of
     * the EPUB (the caller deletes it); only the pages the probe listed are extracted.
     * [fileHash] is the EPUB's hash, already checked for duplicates by the caller.
     */
    suspend fun importEpubComic(
        file: File,
        probe: MangaEpubProbe.Result,
        fileHash: String?,
        sourceUri: String?,
        fallbackTitle: String
    ): ImportResult = withContext(Dispatchers.IO) {
        try {
            ZipFile(file).use { zip ->
                val entries = ArrayList<Entry>()
                val wanted = LinkedHashSet<String>()
                probe.chapters.forEach { wanted.addAll(it.paths) }
                for (name in wanted) {
                    val e = zip.getEntry(name) ?: continue
                    val path = ComicLayout.safePath(e.name) ?: continue
                    entries.add(Entry(path, e.size) { zip.getInputStream(e) })
                }
                importEntries(entries, fallbackTitle, fileHash, sourceUri, newBudget(), epub = probe)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "EPUB comic import failed", e)
            ImportResult.Error("Import failed: ${e.message ?: "Unknown error"}")
        }
    }

    /**
     * Import a CBR (RAR4/RAR5), CB7 (7z) or CBT (tar) file with libarchive. Archives are read
     * forward-only, so pages and ComicInfo.xml are first extracted to a private
     * directory under the staging root and then fed through the same pipeline as CBZ.
     */
    suspend fun importArchive(uri: Uri, sourceUri: String? = null, existing: NovelEntity? = null): ImportResult =
        importFile(uri, sourceUri, "cbr", existing) { temp, fallbackTitle, hash, budget ->
            val rawDir = File(File(File(context.filesDir, "manga"), ".staging"), "raw-${UUID.randomUUID()}")
            val ctx = coroutineContext
            try {
                val extracted = try {
                    LibArchiveEntrySource(temp).use { source ->
                        ArchiveExtractor.extract(source, rawDir, budget, MAX_ENTRIES) { ctx.ensureActive() }
                    }
                } catch (e: PasswordProtectedArchiveException) {
                    return@importFile ImportResult.Error(e.message!!)
                } catch (e: TooManyEntriesException) {
                    return@importFile ImportResult.Error(e.message!!)
                } catch (e: me.zhanghai.android.libarchive.ArchiveException) {
                    Logger.e(TAG, "Not a readable archive", e)
                    return@importFile ImportResult.Error(
                        "Could not open this file as a CBR/CB7/CBT archive. It may be corrupt or in an unsupported format."
                    )
                } catch (e: Throwable) {
                    if (e !is UnsatisfiedLinkError && e !is NoClassDefFoundError && e !is ExceptionInInitializerError) throw e
                    Logger.e(TAG, "libarchive unavailable", e)
                    return@importFile ImportResult.Error("CBR/CB7/CBT import is not available on this device.")
                }
                val entries = extracted.map { x ->
                    Entry(x.name, x.file.length(), x.file) { x.file.inputStream() }
                }
                importEntries(entries, fallbackTitle, hash, sourceUri, budget, existing = existing)
            } finally {
                rawDir.deleteRecursively()
            }
        }

    /**
     * Copies [uri] to the cache while hashing, rejects duplicates, then runs [process]
     * on the copy. The copy is always deleted.
     */
    private suspend fun importFile(
        uri: Uri,
        sourceUri: String?,
        tempExt: String,
        existing: NovelEntity?,
        process: suspend (temp: File, fallbackTitle: String, hash: String, budget: ByteBudget) -> ImportResult
    ): ImportResult = withContext(Dispatchers.IO) {
        val temp = File(context.cacheDir, "comic_import_${UUID.randomUUID()}.$tempExt")
        val budget = newBudget()
        try {
            val hash = copyWithHash(uri, temp, budget)
                ?: return@withContext ImportResult.Error("Could not read the file.")
            if (existing != null) {
                hashMismatchMessage(existing.contentHash, hash)?.let { return@withContext ImportResult.Error(it) }
            } else {
                novelDao.findByContentHash(hash)?.let { dup ->
                    if (sourceUri != null) novelDao.linkImportedFile(dup.id, hash, sourceUri)
                    return@withContext ImportResult.Duplicate(dup.title)
                }
            }
            val displayName = DocumentFormat.displayName(context, uri)
            val fallbackTitle = displayName.substringBeforeLast('.').ifBlank { "Comic" }
            process(temp, fallbackTitle, hash, budget)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Comic import failed", e)
            ImportResult.Error("Import failed: ${e.message ?: "Unknown error"}")
        } finally {
            temp.delete()
        }
    }

    /**
     * Import a folder of images picked with the system folder picker
     * (ACTION_OPEN_DOCUMENT_TREE). Subfolders that hold images become chapters.
     * No lasting grant on [treeUri] is kept. With [existing], the pages of that comic are
     * rebuilt instead, provided the folder hashes to the comic's stored hash.
     */
    suspend fun importFolder(treeUri: Uri, existing: NovelEntity? = null): ImportResult = withContext(Dispatchers.IO) {
        try {
            val budget = newBudget()
            val resolver = context.contentResolver
            val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
            val rootUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocId)
            val title = queryName(rootUri)?.ifBlank { null } ?: "Comic"

            val entries = ArrayList<Entry>()
            val queue = ArrayDeque<Triple<String, String, Int>>() // docId, relative prefix, depth
            queue.add(Triple(rootDocId, "", 0))
            val visited = HashSet<String>()
            visited.add(rootDocId)
            var seen = 0 // files and directories both count toward MAX_ENTRIES
            while (queue.isNotEmpty()) {
                coroutineContext.ensureActive()
                val (docId, prefix, depth) = queue.removeFirst()
                val children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
                resolver.query(
                    children,
                    arrayOf(
                        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                        DocumentsContract.Document.COLUMN_MIME_TYPE,
                        DocumentsContract.Document.COLUMN_SIZE
                    ),
                    null, null, null
                )?.use { c ->
                    while (c.moveToNext()) {
                        val childId = c.getString(0) ?: continue
                        val name = c.getString(1) ?: continue
                        val mime = c.getString(2)
                        val size = if (c.isNull(3)) -1L else c.getLong(3)
                        val rel = if (prefix.isEmpty()) name else "$prefix/$name"
                        if (++seen > MAX_ENTRIES) {
                            return@withContext ImportResult.Error(
                                "This folder has too many files (limit $MAX_ENTRIES)."
                            )
                        }
                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                            if (depth < MAX_DEPTH && !name.startsWith(".") && visited.add(childId)) {
                                queue.add(Triple(childId, rel, depth + 1))
                            }
                        } else {
                            val safe = ComicLayout.safePath(rel) ?: continue
                            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                            entries.add(Entry(safe, size) {
                                resolver.openInputStream(docUri)
                                    ?: throw java.io.IOException("Could not open $safe")
                            })
                        }
                    }
                }
            }
            importEntries(entries, title, fileHash = null, sourceUri = null, budget = budget, existing = existing)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Folder import failed", e)
            ImportResult.Error("Import failed: ${e.message ?: "Unknown error"}")
        }
    }

    /**
     * Shared pipeline: plan chapters, extract into staging, build the cover,
     * move into place, write the DB rows in one transaction.
     * [fileHash] null means "hash the page paths and bytes while extracting"
     * (folders); the duplicate check then happens after extraction.
     */
    private suspend fun importEntries(
        entries: List<Entry>,
        fallbackTitle: String,
        fileHash: String?,
        sourceUri: String?,
        budget: ByteBudget,
        epub: MangaEpubProbe.Result? = null,
        existing: NovelEntity? = null
    ): ImportResult {
        val bySize = entries.associateBy { it.name }
        // An EPUB's chapters and page order come from its spine and contents, not folders.
        val plans = if (epub != null) {
            epub.chapters.map { c -> ComicChapterPlan(c.title, c.paths.filter { it in bySize }) }
                .filter { it.paths.isNotEmpty() }
        } else {
            ComicLayout.group(entries.map { it.name })
        }
        if (plans.isEmpty()) {
            return ImportResult.Error("No images found. A comic needs .jpg, .png, .webp, .gif or .bmp pages.")
        }

        // Entries already on disk in a private file are moved, not copied, so they need no more space.
        val totalBytes = plans.sumOf { p ->
            p.paths.sumOf { path -> bySize.getValue(path).let { if (it.localFile != null) 0L else it.size.coerceAtLeast(0) } }
        }
        val mangaRoot = File(context.filesDir, "manga")
        mangaRoot.mkdirs()
        if (totalBytes > budget.remaining) {
            return ImportResult.Error("Not enough free storage to import this comic.")
        }
        cleanStaleStaging(File(mangaRoot, ".staging"), System.currentTimeMillis(), STALE_STAGING_MS)

        val comicInfo = bySize.values
            .firstOrNull { it.name.substringAfterLast('/').equals("ComicInfo.xml", ignoreCase = true) }
            ?.takeIf { it.size in 0..MAX_COMIC_INFO_BYTES }
            ?.let { e -> runCatching { e.open().use { it.readBytes() } }.getOrNull() }
            ?.let { ComicInfo.parse(it) }

        // Re-extraction rebuilds pages under the same book and chapter ids.
        val novelId = existing?.id ?: "local_${UUID.randomUUID().toString().take(8)}"
        val oldDir = File(File(mangaRoot, ".staging"), "old-${UUID.randomUUID()}")
        var movedOld = false
        val staging = File(File(mangaRoot, ".staging"), UUID.randomUUID().toString())
        val finalDir = MangaPaths.dirFor(context.filesDir, novelId)
        val coverFile = File(File(context.filesDir, "covers"), "$novelId.jpg")
        var committed = false
        var placedNew = false
        try {
            val digest = if (fileHash == null) MessageDigest.getInstance("SHA-256") else null

            class PageRow(val chapterNo: Int, val index: Int, val file: String, val w: Int, val h: Int, val path: String)
            val rows = ArrayList<PageRow>()
            val chapterTitles = ArrayList<String>()

            for (plan in plans) {
                coroutineContext.ensureActive()
                val chapterNo = chapterTitles.size + 1
                var index = 0
                for (path in plan.paths) {
                    coroutineContext.ensureActive()
                    val entry = bySize.getValue(path)
                    val ext = ComicLayout.extensionOf(path)
                    val rel = "$chapterNo/${"%04d".format(index + 1)}.$ext"
                    val out = File(staging, rel)
                    out.parentFile!!.mkdirs()
                    digest?.update(path.toByteArray(Charsets.UTF_8))
                    val moved = digest == null && entry.localFile?.renameTo(out) == true
                    if (!moved) {
                        entry.open().use { input ->
                            FileOutputStream(out).use { os -> copyLimited(input, os, digest, budget) }
                        }
                    }
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(out.absolutePath, bounds)
                    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                        out.delete() // not a decodable image; skip it
                        continue
                    }
                    rows.add(PageRow(chapterNo, index, rel, bounds.outWidth, bounds.outHeight, path))
                    index++
                }
                if (index > 0) chapterTitles.add(plan.title)
            }
            if (rows.isEmpty()) return ImportResult.Error("None of the images in this comic could be read.")

            val contentHash = fileHash ?: digest!!.digest().toHex()
            if (fileHash == null) {
                if (existing == null) {
                    novelDao.findByContentHash(contentHash)?.let { return ImportResult.Duplicate(it.title) }
                } else {
                    hashMismatchMessage(existing.contentHash, contentHash)?.let { return ImportResult.Error(it) }
                }
            }

            // ComicInfo's Image index refers to the archive's image order, not the surviving rows.
            val coverPath0 = epub?.coverPath ?: ComicInfo.resolveCoverPath(comicInfo?.coverPage, plans.flatMap { it.paths })
            val coverRow = rows.firstOrNull { it.path == coverPath0 } ?: rows.first()
            val coverPath = writeCover(File(staging, coverRow.file), coverFile)

            if (!finalDir.parentFile!!.exists()) finalDir.parentFile!!.mkdirs()
            if (existing != null && finalDir.exists()) {
                movedOld = finalDir.renameTo(oldDir)
                if (!movedOld) {
                    // Leave the old pages and rows exactly as they were.
                    return ImportResult.Error("Could not replace the existing pages. Nothing was changed.")
                }
            }
            if (!staging.renameTo(finalDir)) throw java.io.IOException("Could not move imported pages into place")
            placedNew = true

            val now = System.currentTimeMillis()
            val title = (epub?.title ?: comicInfo?.series ?: comicInfo?.title)?.takeIf { it.isNotBlank() } ?: fallbackTitle
            val novel = NovelEntity(
                id = novelId,
                title = title,
                author = epub?.author ?: comicInfo?.writer ?: "",
                coverUrl = coverPath,
                description = epub?.description ?: comicInfo?.summary ?: "",
                source = "local",
                status = "Completed",
                totalChapters = chapterTitles.size,
                previousTotalChapters = chapterTitles.size,
                addedToLibraryAt = now,
                lastUpdatedAt = now,
                sourceUri = sourceUri,
                contentHash = contentHash,
                language = epub?.language ?: comicInfo?.language,
                genres = existing?.genres ?: Tags.join(epub?.subjects ?: comicInfo?.tags.orEmpty()),
                textFingerprint = null,
                contentType = ContentType.MANGA,
                readerMode = epub?.readerMode ?: comicInfo?.readerMode
            )
            val chapters = chapterTitles.mapIndexed { i, t ->
                val n = i + 1
                ChapterEntity(
                    id = "${novelId}_ch$n",
                    novelId = novelId,
                    number = n,
                    title = t,
                    url = "local://$novelId/$n",
                    isDownloaded = true,
                    content = null,
                    downloadedAt = now
                )
            }
            val pages = rows.map {
                MangaPageEntity("${novelId}_ch${it.chapterNo}", it.index, novelId, it.file, it.w, it.h)
            }
            // Commit and flag together: a cancellation after commit must not delete the files.
            withContext(NonCancellable) {
                database.withTransaction {
                    if (existing != null) {
                        // Same book, same chapter ids: progress, bookmarks and shelves stay attached.
                        pageDao.deleteForNovel(novelId)
                        pageDao.insertAll(pages)
                        chapterDao.insertChaptersIfAbsent(chapters)
                        chapterDao.markAllDownloaded(novelId, now)
                        chapters.forEach { chapterDao.updateChapterTitle(it.id, it.title) }
                        // A shorter rebuild: chapters without pages go, unless they hold bookmarks or progress.
                        chapterDao.deleteComicChaptersWithoutPages(novelId)
                        chapterDao.markComicChaptersWithoutPagesNotDownloaded(novelId)
                        novelDao.markComicReimported(novelId, chapterTitles.size, coverPath)
                    } else {
                        novelDao.insertNovel(novel)
                        chapterDao.insertChapters(chapters)
                        pageDao.insertAll(pages)
                    }
                }
                committed = true
                oldDir.deleteRecursively()
            }
            return ImportResult.Success(novelId, existing?.title ?: title, chapterTitles.size)
        } finally {
            if (!committed) {
                withContext(NonCancellable) {
                    staging.deleteRecursively()
                    if (placedNew) finalDir.deleteRecursively()
                    if (movedOld) oldDir.renameTo(finalDir)
                    if (existing == null) coverFile.delete()
                }
            }
            // Drop the staging parent when this was the only import in flight.
            File(mangaRoot, ".staging").delete()
        }
    }

    /**
     * Rebuilds the pages of an existing comic (restored from a backup or synced from another
     * device) from a file. [uri] is a file the user picked; null falls back to the stored
     * source if it is still readable. The file must be the same comic (matching content hash).
     * Comics imported from a folder are rebuilt with [reextractFolder] instead.
     */
    suspend fun reextract(novelId: String, uri: Uri?): ImportResult = withContext(Dispatchers.IO) {
        val novel = novelDao.getNovelById(novelId)
        if (novel == null || novel.contentType != ContentType.MANGA) {
            return@withContext ImportResult.Error("This comic is no longer in your library.")
        }
        val target = uri ?: novel.sourceUri?.let { runCatching { Uri.parse(it) }.getOrNull() }
        val readable = target != null && runCatching {
            context.contentResolver.openInputStream(target)?.use { true } ?: false
        }.getOrDefault(false)
        if (target == null || !readable) {
            return@withContext ImportResult.Error(NEEDS_FILE)
        }
        when (DocumentFormat.detect(context, target)) {
            DocumentFormat.CBZ -> importCbz(target, null, novel)
            DocumentFormat.COMIC_ARCHIVE -> importArchive(target, null, novel)
            else -> ImportResult.Error("Pick the original CBZ, CBR, CB7 or CBT file.")
        }
    }

    /** Rebuilds a comic that was imported from a folder; [treeUri] must hash to the stored hash. */
    suspend fun reextractFolder(novelId: String, treeUri: Uri): ImportResult = withContext(Dispatchers.IO) {
        val novel = novelDao.getNovelById(novelId)
        if (novel == null || novel.contentType != ContentType.MANGA) {
            return@withContext ImportResult.Error("This comic is no longer in your library.")
        }
        importFolder(treeUri, novel)
    }

    /** Which picker "Re-import" should offer for [novelId]. */
    suspend fun reimportKind(novelId: String): ReimportKind =
        reimportKindFor(novelDao.getNovelById(novelId)?.sourceUri)

    private fun newBudget(): ByteBudget {
        val root = context.filesDir
        return ByteBudget((root.usableSpace - SPACE_MARGIN).coerceAtLeast(0))
    }

    private fun copyWithHash(uri: Uri, dest: File, budget: ByteBudget): String? {
        val digest = MessageDigest.getInstance("SHA-256")
        val stream = context.contentResolver.openInputStream(uri) ?: return null
        DigestInputStream(stream, digest).use { input ->
            FileOutputStream(dest).use { out ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    budget.consume(n.toLong())
                    out.write(buf, 0, n)
                }
            }
        }
        return digest.digest().toHex()
    }

    private fun queryName(uri: Uri): String? = runCatching {
        context.contentResolver.query(
            uri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null
        )?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull()

    /**
     * 600px-wide JPEG at covers/<id>.jpg. A tall strip (ratio above 2) is cropped
     * to 2:3 from the top. Returns the path, or null when the cover could not be made
     * (the book is still imported).
     */
    private fun writeCover(page: File, dest: File): String? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(page.absolutePath, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        val sample = (w / COVER_WIDTH).coerceAtLeast(1).let { Integer.highestOneBit(it) }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        var bmp: Bitmap? = if (h.toFloat() / w > 2f) {
            val region = Rect(0, 0, w, (w * 1.5f).toInt())
            val decoder = if (android.os.Build.VERSION.SDK_INT >= 31) {
                BitmapRegionDecoder.newInstance(page.absolutePath)
            } else {
                @Suppress("DEPRECATION") BitmapRegionDecoder.newInstance(page.absolutePath, false)
            }
            try { decoder?.decodeRegion(region, opts) } finally { decoder?.recycle() }
        } else {
            BitmapFactory.decodeFile(page.absolutePath, opts)
        }
        if (bmp == null) {
            null
        } else {
            if (bmp.width > COVER_WIDTH) {
                val scaled = Bitmap.createScaledBitmap(
                    bmp, COVER_WIDTH, (bmp.height * COVER_WIDTH.toFloat() / bmp.width).toInt().coerceAtLeast(1), true
                )
                if (scaled !== bmp) bmp.recycle()
                bmp = scaled
            }
            dest.parentFile!!.mkdirs()
            FileOutputStream(dest).use { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }
            bmp.recycle()
            dest.absolutePath
        }
    } catch (e: Exception) {
        Logger.e(TAG, "Cover generation failed", e)
        null
    }

    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }

    companion object {
        private const val TAG = "MangaImporter"
        const val DIFFERENT_COMIC = "This file is a different comic"
        const val NEEDS_FILE = "Pick the original CBZ, CBR, CB7 or CBT file, or the original folder."

        const val NO_HASH = "This comic can't be verified; delete it and import the file again"

        enum class ReimportKind { FILE, BOTH }

        /**
         * Folder imports record no sourceUri (and hash paths plus bytes, indistinguishable from a
         * file hash), while a file import with lasting access records one. So a stored sourceUri
         * means a file; without one the kind is unknown and both pickers are offered.
         */
        internal fun reimportKindFor(sourceUri: String?): ReimportKind =
            if (sourceUri != null) ReimportKind.FILE else ReimportKind.BOTH

        /** A re-extract source must hash to the book's own hash; a book with no stored hash cannot be checked. */
        internal fun hashMatches(expected: String?, actual: String): Boolean =
            expected != null && expected.equals(actual, ignoreCase = true)

        /** Error text when [actual] is not acceptable for a book stored with [expected]; null when it matches. */
        internal fun hashMismatchMessage(expected: String?, actual: String): String? = when {
            expected == null -> NO_HASH
            hashMatches(expected, actual) -> null
            else -> DIFFERENT_COMIC
        }
        private const val MAX_ENTRIES = 20_000
        private const val MAX_COMIC_INFO_BYTES = 1L * 1024 * 1024
        private const val MAX_DEPTH = 10
        private const val SPACE_MARGIN = 50L * 1024 * 1024
        private const val COVER_WIDTH = 600
        private const val STALE_STAGING_MS = 60L * 60 * 1000

        /** Deletes abandoned staging directories (e.g. from a killed process) older than [maxAgeMs]. */
        internal fun cleanStaleStaging(stagingRoot: File, now: Long, maxAgeMs: Long) {
            stagingRoot.listFiles()?.forEach { dir ->
                if (now - dir.lastModified() > maxAgeMs) dir.deleteRecursively()
            }
        }

        /** Deletes everything a comic book keeps on disk: its pages directory. */
        fun deleteBookFiles(context: Context, novelId: String) {
            // refuses (throws) rather than delete outside filesDir/manga
            MangaPaths.dirFor(context.filesDir, novelId).deleteRecursively()
        }
    }
}

/**
 * Running total of bytes written during one import. [consume] throws once the total
 * exceeds [limit], so a zip that lies about its sizes cannot fill the disk.
 */
internal class ByteBudget(private val limit: Long) {
    private var used = 0L
    val remaining: Long get() = limit - used

    fun consume(n: Long) {
        used += n
        if (used > limit) throw java.io.IOException("Not enough free storage to import this comic.")
    }
}
