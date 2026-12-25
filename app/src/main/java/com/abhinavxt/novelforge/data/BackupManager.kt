package com.abhinavxt.novelforge.data

import android.content.Context
import android.net.Uri
import com.abhinavxt.novelforge.data.database.ChapterEntity
import com.abhinavxt.novelforge.data.database.LikedBookEntity
import com.abhinavxt.novelforge.data.database.BookmarkEntity
import com.abhinavxt.novelforge.data.database.ContentType
import com.abhinavxt.novelforge.data.manga.isRemoteComic
import com.abhinavxt.novelforge.data.database.MergeChapterEntity
import com.abhinavxt.novelforge.data.database.MergeMemberEntity
import com.abhinavxt.novelforge.data.database.NovelEntity
import com.abhinavxt.novelforge.data.database.PronunciationEntry
import com.abhinavxt.novelforge.data.database.RecDismissalEntity
import com.abhinavxt.novelforge.data.database.RecommendationDao
import com.abhinavxt.novelforge.data.database.TextReplacementEntity
import com.abhinavxt.novelforge.data.database.ReadingProgressEntity
import com.abhinavxt.novelforge.util.Logger
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Data class representing the complete backup
 */
data class BackupData(
    val version: Int = BACKUP_VERSION,
    val createdAt: Long = System.currentTimeMillis(),
    val novels: List<NovelBackup>,
    val chapters: List<ChapterBackup>,
    val readingProgress: List<ReadingProgressBackup>,
    val readerSettings: ReaderSettingsBackup?,
    val ttsSettings: TTSSettingsBackup?,
    val bookmarks: List<BookmarkBackup>? = null,
    val pronunciationEntries: List<PronunciationBackup>? = null,
    val readingStats: List<ReadingStatBackup>? = null,
    val textReplacements: List<TextReplacementBackup>? = null,
    val vocabulary: List<VocabularyBackup>? = null,
    val glossary: List<GlossaryBackup>? = null,
    /** Translated chapters' original text, so a restored translation can still be undone. */
    val chapterOriginals: List<ChapterOriginalBackup>? = null,
    /** v3: library categories and which novels are in them; null in older backups. */
    val categories: List<CategoryBackup>? = null,
    val categoryLinks: List<CategoryLinkBackup>? = null,
    /**
     * Merged entries (library section; BACKUP_VERSION stays 3). Absent in older backups and when nothing
     * is merged; older apps ignore them and show the entry as one book.
     */
    val mergeMembers: List<MergeMemberBackup>? = null,
    val mergeChapters: List<MergeChapterBackup>? = null,
    /** "Not interested" titles (BACKUP_VERSION stays 3); absent in older backups, ignored by older apps. */
    val recDismissals: List<RecDismissalBackup>? = null,
    /** Books liked outside the library; null or absent restores nothing (never wipes). Not synced: local only. */
    val likedBooks: List<LikedBookBackup>? = null,
    /** Saved searches and watched tags (no seen-set); null or absent restores nothing. Not synced. */
    val savedSearches: List<SavedSearchBackup>? = null,
    /** Per-book audiobook export settings, without folder grants or output locations; absent in older backups. */
    val audioBookSettings: List<AudioBookSettingsBackup>? = null,
    /** Global audiobook export preferences, each value as "b:true", "i:3", "l:5", "f:1.5" or "s:text". */
    val audioExportPrefs: Map<String, String>? = null
) {
    companion object {
        const val BACKUP_VERSION = 3
    }
}

/**
 * Pages are not in the backup, but replacing the novel row leaves its page rows and files alone
 * (no foreign keys), so a comic restored on the same device stays readable. A comic is archived
 * only when the backup says so, or when its pages are really gone: no page rows, or no pages
 * directory, or the first page file missing.
 */
internal fun restoredComicNeedsReimport(
    backupArchivedAt: Long?,
    pageRowCount: Int,
    dirExists: Boolean,
    firstPageFileExists: Boolean
): Boolean = backupArchivedAt != null || pageRowCount == 0 || !dirExists || !firstPageFileExists

data class NovelBackup(
    val id: String,
    val title: String,
    val author: String,
    val coverUrl: String?,
    val description: String,
    val source: String,
    val sourceUrl: String,
    val status: String,
    val totalChapters: Int,
    val addedToLibraryAt: Long,
    val lastUpdatedAt: Long,

    /**
     * Nullable with a default so backups written before this field existed
     * still deserialize — Gson leaves absent fields alone, and every older
     * backup simply restores a null.
     *
     * Worth carrying: without it, a restore would strip the library-folder
     * dedupe key from every scanned book, and the next scan would import
     * the whole folder a second time.
     */
    val sourceUri: String? = null,

    /**
     * Same nullable-with-default treatment as [sourceUri], and for the same
     * reason: older backups simply restore a null.
     *
     * Dropping it would be worse than dropping the URI. A restore that lost
     * every hash would leave the whole library invisible to duplicate
     * detection, and the next import of files the user already owns would
     * sail straight through.
     */
    val contentHash: String? = null,

    /**
     * Archive state, nullable for the same reason as the fields above.
     * Without these an archived book would restore as an ordinary book with
     * no text, and its fingerprint — the only proof a later restore from
     * its file lines up with its bookmarks — would be gone.
     */
    val archivedAt: Long? = null,
    val textFingerprint: String? = null,
    // v24 shelf status and per-book look; null in older backups.
    val readingStatus: String? = null,
    // v40 liked flag; null in older backups.
    val liked: Boolean? = null,
    // v42 star rating; null in older backups (none).
    // Double so a hand-edited "4.5" cannot fail the whole import; rounded and clamped on restore.
    val rating: Double? = null,
    val readerSettingsJson: String? = null,
    // v25 book language; null in older backups.
    val language: String? = null,
    // v26 translate switch; null in older backups.
    val translate: Boolean? = null,
    // v32 comics; null in older backups, which restore as NOVEL / null. Page images are not backed up.
    val contentType: String? = null,
    val readerMode: String? = null,
    // v3 user-chosen cover (device path); restored only when the file exists. Null in older backups.
    val customCover: String? = null,
    // v38 display genres joined by '\n'; null in older backups.
    val genres: String? = null
)

data class CategoryBackup(val id: Long, val name: String, val createdAt: Long = 0L, val hidden: Boolean? = null)

data class CategoryLinkBackup(val novelId: String, val categoryId: Long)

data class ChapterBackup(
    val id: String,
    val novelId: String,
    val number: Int,
    val title: String,
    val url: String,
    val isDownloaded: Boolean,
    val content: String?,
    val downloadedAt: Long?,
    // v36 fields; absent in older backups (read as null), ignored by older apps. BACKUP_VERSION stays 3.
    val chapterNumber: Double? = null,
    val uploadDate: Long? = null,
    /** Merged entries: the member whose source serves this chapter; null = the book's own source. */
    val originNovelId: String? = null
)

data class AudioBookSettingsBackup(val novelId: String, val specJson: String, val autoExport: Boolean, val updatedAt: Long)

data class SavedSearchBackup(
    val kind: String, val query: String, val contentType: String?, val filtersJson: String?,
    val notify: Boolean, val createdAt: Long
)

data class LikedBookBackup(
    val novelId: String, val sourceId: String, val title: String, val author: String,
    val coverUrl: String?, val contentType: String, val genres: String?, val likedAt: Long
)


data class RecDismissalBackup(val key: String, val novelId: String?, val title: String, val dismissedAt: Long)

data class MergeMemberBackup(
    val memberId: String,
    val entryId: String,
    val priority: Int,
    val title: String,
    val author: String? = null,
    val coverUrl: String? = null,
    val status: String? = null,
    val addedAt: Long,
    val lastFetchedAt: Long? = null,
    val lastError: String? = null
)

data class MergeChapterBackup(
    val memberId: String,
    val chapterId: String,
    val position: Int,
    val number: Int,
    val numberDecimal: Double? = null,
    val title: String,
    val url: String,
    val pinned: Boolean = false
)

data class ReadingProgressBackup(
    val novelId: String,
    val currentChapterId: String,
    val currentChapterNumber: Int,
    val paragraphIndex: Int,
    val chaptersRead: Int,
    val lastReadAt: Long,
    /** Webtoon scroll fraction; null in older backups. */
    val pageOffset: Float? = null
)

data class ReaderSettingsBackup(
    val fontSize: Int,
    val theme: String,
    val lineSpacing: Float,
    val font: String
)

data class TTSSettingsBackup(
    val speed: Float,
    val pitch: Float,
    val voiceName: String?,
    val sentencePauseMs: Long,
    val paragraphPauseMs: Long,
    val volume: Float,
    /** "wav" or "aac"; null in backups made before the option existed. */
    val exportFormat: String? = null
)

data class BookmarkBackup(
    val id: Long,
    val novelId: String,
    val chapterId: String,
    val chapterUrl: String,
    val chapterNumber: Int,
    val chapterTitle: String,
    val paragraphIndex: Int,
    val textSnippet: String,
    val note: String?,
    val createdAt: Long
)

data class PronunciationBackup(
    val word: String,
    val replacement: String
)

/** [novelId] null = applies to every book. */
data class TextReplacementBackup(
    val novelId: String?,
    val find: String,
    val replace: String
)

data class GlossaryBackup(val novelId: String, val source: String, val target: String, val note: String)

data class ChapterOriginalBackup(
    val chapterId: String,
    val novelId: String,
    val original: String,
    val translatedHash: Int,
    val engine: String,
    val translatedAt: Long,
    /** Older backups have none. */
    val originalTitle: String? = null
)

/** A saved word with its review schedule. */
data class VocabularyBackup(
    val word: String,
    val definition: String,
    val sentence: String?,
    val novelId: String?,
    val novelTitle: String?,
    val chapterNumber: Int?,
    val box: Int,
    val dueAt: Long,
    val createdAt: Long
)

data class ReadingStatBackup(
    val novelId: String,
    val chapterId: String,
    val wordsRead: Int,
    val readingTimeMs: Long,
    val completedAt: Long
)

/**
 * Result of a backup/restore operation
 */
sealed class BackupResult {
    data class Success(val message: String) : BackupResult()
    data class Error(val message: String) : BackupResult()
}

/**
 * Manages backup and restore operations
 */
class BackupManager(
    private val context: Context,
    private val repository: NovelRepository,
    var pronunciationManager: PronunciationManager? = null,
    var textReplacements: TextReplacementManager? = null,
    var readingStatsTracker: ReadingStatsTracker? = null,
    private val recDao: RecommendationDao? = null,
    private val savedSearchDao: com.abhinavxt.novelforge.data.database.SavedSearchDao? = null,
    private val audioExportDao: com.abhinavxt.novelforge.data.database.AudioExportDao? = null
) {
    private val gson: Gson = GsonBuilder()
        .setPrettyPrinting()
        .create()

    private val ttsPrefs by lazy {
        context.getSharedPreferences("tts_prefs", Context.MODE_PRIVATE)
    }

    /**
     * Generate a filename for the backup
     */
    fun generateBackupFilename(): String {
        val dateFormat = SimpleDateFormat("yyyy-MM-dd_HHmmss", Locale.US)
        val timestamp = dateFormat.format(Date())
        return "novel_forge_backup_$timestamp.json"
    }

    /**
     * Create a backup and write it to the given URI
     */
    suspend fun createBackup(uri: Uri, selection: BackupSelection = BackupSelection.ALL): BackupResult = withContext(Dispatchers.IO) {
        try {
            Logger.d("BackupManager", "Starting backup creation...")

            // Get all data from database
            val novels = repository.getAllNovelsForBackup()
            val chapters = repository.getAllChaptersForBackup()
            val progress = repository.getAllProgressForBackup()
            val settings = repository.getReaderSettings()

            Logger.d("BackupManager", "Fetched ${novels.size} novels, ${chapters.size} chapters")

            // Convert to backup format
            val novelBackups = novels.map { novel ->
                NovelBackup(
                    id = novel.id,
                    title = novel.title,
                    author = novel.author,
                    coverUrl = novel.coverUrl,
                    description = novel.description,
                    source = novel.source,
                    sourceUrl = novel.id,
                    status = novel.status,
                    totalChapters = novel.totalChapters,
                    addedToLibraryAt = novel.addedToLibraryAt,
                    lastUpdatedAt = novel.lastUpdatedAt,
                    sourceUri = novel.sourceUri,
                    contentHash = novel.contentHash,
                    archivedAt = novel.archivedAt,
                    textFingerprint = novel.textFingerprint,
                    readingStatus = novel.readingStatus,
                    liked = novel.liked,
                    rating = novel.rating.toDouble(),
                    readerSettingsJson = novel.readerSettingsJson,
                    language = novel.language,
                    translate = novel.translate,
                    contentType = novel.contentType,
                    readerMode = novel.readerMode,
                    customCover = novel.customCover,
                    genres = novel.genres
                )
            }

            val chapterBackups = chapters.map { chapter ->
                ChapterBackup(
                    id = chapter.id,
                    novelId = chapter.novelId,
                    number = chapter.number,
                    title = chapter.title,
                    url = chapter.url,
                    isDownloaded = chapter.isDownloaded,
                    content = chapter.content,
                    downloadedAt = chapter.downloadedAt,
                    chapterNumber = chapter.chapterNumber,
                    uploadDate = chapter.uploadDate,
                    originNovelId = chapter.originNovelId
                )
            }

            val progressBackups = progress.map { prog ->
                ReadingProgressBackup(
                    novelId = prog.novelId,
                    currentChapterId = prog.currentChapterId,
                    currentChapterNumber = prog.currentChapterNumber,
                    paragraphIndex = prog.paragraphIndex,
                    chaptersRead = prog.chaptersRead,
                    lastReadAt = prog.lastReadAt,
                    pageOffset = prog.pageOffset
                )
            }

            val settingsBackup = settings?.let {
                ReaderSettingsBackup(
                    fontSize = it.fontSize,
                    theme = it.theme.name,
                    lineSpacing = 1.6f,
                    font = it.font.name
                )
            }

            val ttsBackup = TTSSettingsBackup(
                speed = ttsPrefs.getFloat("tts_speed", 1.0f),
                pitch = ttsPrefs.getFloat("tts_pitch", 1.0f),
                voiceName = ttsPrefs.getString("tts_voice", null),
                sentencePauseMs = ttsPrefs.getLong("tts_sentence_pause", 0L),
                paragraphPauseMs = ttsPrefs.getLong("tts_paragraph_pause", 0L),
                volume = ttsPrefs.getFloat("tts_volume", 1.0f),
                exportFormat = ttsPrefs.getString("tts_export_format", "wav")
            )

            // Bookmarks
            val bookmarkBackups = repository.getAllBookmarksForBackup().map { bm ->
                BookmarkBackup(
                    id = bm.id,
                    novelId = bm.novelId,
                    chapterId = bm.chapterId,
                    chapterUrl = bm.chapterUrl,
                    chapterNumber = bm.chapterNumber,
                    chapterTitle = bm.chapterTitle,
                    paragraphIndex = bm.paragraphIndex,
                    textSnippet = bm.textSnippet,
                    note = bm.note,
                    createdAt = bm.createdAt
                )
            }

            // Pronunciation dictionary
            val pronunciationBackups = pronunciationManager?.getAllForBackup()?.map { entry ->
                PronunciationBackup(word = entry.word, replacement = entry.replacement)
            }

            // Text replacement rules
            val textReplacementBackups = textReplacements?.getAllForBackup()?.map { rule ->
                TextReplacementBackup(novelId = rule.novelId, find = rule.find, replace = rule.replace)
            }

            val vocabularyBackups = repository.getAllVocabularyForBackup().map {
                VocabularyBackup(it.word, it.definition, it.sentence, it.novelId, it.novelTitle,
                    it.chapterNumber, it.box, it.dueAt, it.createdAt)
            }

            // Reading stats
            val readingStatBackups = readingStatsTracker?.getAllForBackup()?.map { event ->
                ReadingStatBackup(
                    novelId = event.novelId,
                    chapterId = event.chapterId,
                    wordsRead = event.wordsRead,
                    readingTimeMs = event.readingTimeMs,
                    completedAt = event.completedAt
                )
            }

            // Create backup object
            val backup = applySelection(BackupData(
                novels = novelBackups,
                chapters = chapterBackups,
                readingProgress = progressBackups,
                readerSettings = settingsBackup,
                ttsSettings = ttsBackup,
                bookmarks = bookmarkBackups,
                pronunciationEntries = pronunciationBackups,
                readingStats = readingStatBackups,
                textReplacements = textReplacementBackups,
                vocabulary = vocabularyBackups,
                glossary = repository.getAllGlossaryForBackup().map {
                    GlossaryBackup(it.novelId, it.source, it.target, it.note)
                },
                chapterOriginals = repository.getAllChapterOriginalsForBackup().map {
                    ChapterOriginalBackup(it.chapterId, it.novelId, it.original, it.translatedHash, it.engine, it.translatedAt, it.originalTitle)
                },
                categories = repository.getAllCategoriesForBackup().map { CategoryBackup(it.id, it.name, it.createdAt, it.hidden) },
                categoryLinks = repository.getAllCategoryLinksForBackup().map { CategoryLinkBackup(it.novelId, it.categoryId) },
                mergeMembers = repository.getAllMergeMembersForBackup().map {
                    MergeMemberBackup(it.memberId, it.entryId, it.priority, it.title, it.author, it.coverUrl, it.status,
                        it.addedAt, it.lastFetchedAt, it.lastError)
                }.ifEmpty { null },
                mergeChapters = repository.getAllMergeChaptersForBackup().map {
                    MergeChapterBackup(it.memberId, it.chapterId, it.position, it.number, it.numberDecimal, it.title, it.url, it.pinned)
                }.ifEmpty { null },
                recDismissals = recDao?.getDismissals()?.map { RecDismissalBackup(it.key, it.novelId, it.title, it.dismissedAt) }
                    ?.ifEmpty { null },
                likedBooks = repository.getLikedBooksForBackup().map {
                    LikedBookBackup(it.novelId, it.sourceId, it.title, it.author, it.coverUrl, it.contentType, it.genres, it.likedAt)
                }.ifEmpty { null },
                savedSearches = savedSearchDao?.getAll()?.map {
                    SavedSearchBackup(it.kind, it.query, it.contentType, it.filtersJson, it.notify, it.createdAt)
                }?.ifEmpty { null },
                audioBookSettings = audioExportDao?.getAllBookSettings()?.mapNotNull { com.abhinavxt.novelforge.data.tts.export.AudioExportBackup.bookSettings(it) }?.ifEmpty { null },
                audioExportPrefs = com.abhinavxt.novelforge.data.tts.export.AudioExportBackup.readPrefs(context.getSharedPreferences(
                    com.abhinavxt.novelforge.data.tts.export.ExportQueuePrefs.PREFS, Context.MODE_PRIVATE)).ifEmpty { null }
            ), selection)

            // Write to file
            val jsonString = gson.toJson(backup)

            context.contentResolver.openOutputStream(uri)?.use { outputStream ->
                outputStream.write(jsonString.toByteArray(Charsets.UTF_8))
            } ?: throw Exception("Could not open output stream")

            val sizeKb = jsonString.length / 1024
            Logger.d("BackupManager", "Backup created successfully (${sizeKb}KB)")

            val bookmarkCount = backup.bookmarks?.size ?: 0
            val pronunciationCount = backup.pronunciationEntries?.size ?: 0
            val statsCount = backup.readingStats?.size ?: 0

            BackupResult.Success(
                "Backup created successfully!\n" +
                        "${novels.size} novels, ${chapters.filter { it.isDownloaded }.size} downloaded chapters" +
                        (if (bookmarkCount > 0) ", $bookmarkCount bookmarks" else "") +
                        (if (pronunciationCount > 0) ", $pronunciationCount pronunciations" else "") +
                        (if (statsCount > 0) ", $statsCount reading sessions" else "")
            )
        } catch (e: Exception) {
            Logger.e("BackupManager", "Backup failed", e)
            BackupResult.Error("Backup failed: ${e.message}")
        }
    }

    /**
     * Restore from a backup file
     */
    /** True for a backed-up comic whose pages are not on this device any more. */
    private suspend fun comicPagesGone(n: NovelBackup): Boolean {
        if (n.contentType != ContentType.MANGA || isRemoteComic(n.id, n.contentType)) return false
        val pages = repository.getMangaPages(n.id)
        val dir = com.abhinavxt.novelforge.data.manga.MangaPaths.dirFor(context.filesDir, n.id)
        return restoredComicNeedsReimport(
            null,
            pages.size,
            dir.isDirectory,
            pages.firstOrNull()?.let { java.io.File(dir, it.fileName).exists() } ?: false
        )
    }

    suspend fun restoreBackup(uri: Uri, includeDownloads: Boolean = true): BackupResult = withContext(Dispatchers.IO) {
        // The whole restore holds the sync gate: no sync can publish half-restored rows, and a sync
        // that was running finishes first. Every exit (return, exception) releases it.
        com.abhinavxt.novelforge.data.sync.SyncGate.restoring(context) { markSyncPending ->
        try {
            Logger.d("BackupManager", "Starting restore from backup...")

            // Read the file
            val jsonString = context.contentResolver.openInputStream(uri)?.use { inputStream ->
                inputStream.bufferedReader().readText()
            } ?: throw Exception("Could not open backup file")

            // Parse the backup
            val backup = gson.fromJson(jsonString, BackupData::class.java)

            Logger.d("BackupManager", "Parsed backup: ${backup.novels.size} novels, version ${backup.version}")

            // Validate version
            if (backup.version > BackupData.BACKUP_VERSION) {
                return@restoring BackupResult.Error(
                    "Backup was created with a newer version of the app. Please update the app first."
                )
            }

            // Restored rows carry old values: the next sync must prefer what sync already holds.
            // Set before the first write, so a failed restore still leaves the token.
            markSyncPending()

            // Restore novels
            var novelsRestored = 0
            var chaptersRestored = 0
            var downloadedRestored = 0

            for (novelBackup in backup.novels) {
                // Never wipe: a backup without liked/rating keeps what this device already has.
                val existing = repository.getNovelEntity(novelBackup.id)
                val novelEntity = NovelEntity(
                    id = novelBackup.id,
                    title = novelBackup.title,
                    author = novelBackup.author,
                    coverUrl = novelBackup.coverUrl,
                    description = novelBackup.description,
                    source = novelBackup.source,
                    status = novelBackup.status,
                    totalChapters = novelBackup.totalChapters,
                    addedToLibraryAt = novelBackup.addedToLibraryAt,
                    lastUpdatedAt = novelBackup.lastUpdatedAt,
                    sourceUri = novelBackup.sourceUri,
                    contentHash = novelBackup.contentHash,
                    // An imported book restored without its text is an
                    // archived book in all but name; marking it so lets the
                    // library offer to bring the text back from the file.
                    archivedAt = novelBackup.archivedAt
                        ?: if (comicPagesGone(novelBackup)
                            || (!includeDownloads && novelBackup.source == "local")
                        ) {
                            System.currentTimeMillis()
                        } else null,
                    textFingerprint = novelBackup.textFingerprint,
                    readingStatus = novelBackup.readingStatus,
                    liked = novelBackup.liked ?: (existing?.liked == true),
                    rating = novelBackup.rating?.let { Math.round(it).toInt().coerceIn(0, 5) } ?: existing?.rating ?: 0,
                    readerSettingsJson = novelBackup.readerSettingsJson,
                    language = novelBackup.language,
                    translate = novelBackup.translate == true,
                    contentType = novelBackup.contentType ?: ContentType.NOVEL,
                    readerMode = novelBackup.readerMode,
                    customCover = novelBackup.customCover?.takeIf {
                        CustomCovers.isOwned(it, CustomCovers.dir(context)) && java.io.File(it).exists()
                    },
                    // Never wipe: a backup without genres keeps what this device already fetched.
                    genres = novelBackup.genres?.takeIf { it.isNotEmpty() }
                        ?: recDao?.getGenres(novelBackup.id)
                        ?: novelBackup.genres
                )
                repository.insertNovelForRestore(novelEntity)
                novelsRestored++
            }

            // Gson can leave nulls in non-null fields, so the check runs inside runCatching: a bad row is skipped.
            backup.likedBooks?.forEach {
                runCatching {
                    if (it.novelId.isNotBlank() && it.title.isNotBlank())
                        repository.restoreLikedBook(LikedBookEntity(it.novelId, it.sourceId, it.title, it.author, it.coverUrl, it.contentType, it.genres, it.likedAt))
                }
            }

            // Saved searches merge by kind, text and type; lastRunAt stays null so the first run re-seeds silently.
            var watchesSkipped = 0
            backup.savedSearches?.forEach {
                runCatching {
                    val dao = savedSearchDao ?: return@runCatching
                    if (it.query.isNotBlank() && it.kind.isNotBlank() && dao.countSame(it.kind, it.query, it.contentType) == 0) {
                        if (dao.count() >= com.abhinavxt.novelforge.data.discovery.SavedSearchRepository.MAX_WATCHES) {
                            watchesSkipped++
                            return@runCatching
                        }
                        dao.insert(com.abhinavxt.novelforge.data.database.SavedSearchEntity(kind = it.kind, query = it.query,
                            contentType = it.contentType, filtersJson = it.filtersJson, notify = it.notify,
                            createdAt = it.createdAt, lastRunAt = null, lastViewedAt = null))
                    }
                }
            }
            if (!backup.savedSearches.isNullOrEmpty()) {
                runCatching { com.abhinavxt.novelforge.data.discovery.WatchScheduler.applySettings(context) }
            }

            // Audiobook export settings: a book keeps its own row when it already has one.
            backup.audioBookSettings?.forEach {
                runCatching {
                    val dao = audioExportDao ?: return@runCatching
                    if (dao.getBookSettings(it.novelId) == null) {
                        dao.upsertBookSettings(com.abhinavxt.novelforge.data.database.AudioBookSettingsEntity(
                            novelId = it.novelId, specJson = it.specJson, autoExport = it.autoExport, updatedAt = it.updatedAt))
                    }
                }
            }
            backup.audioExportPrefs?.let {
                com.abhinavxt.novelforge.data.tts.export.AudioExportBackup.writePrefs(context.getSharedPreferences(
                    com.abhinavxt.novelforge.data.tts.export.ExportQueuePrefs.PREFS, Context.MODE_PRIVATE), it)
            }

            // Dismissals merge by key; REPLACE keeps one row per key, so restoring twice adds nothing.
            backup.recDismissals?.forEach { recDao?.dismiss(RecDismissalEntity(it.key, it.novelId, it.title, it.dismissedAt)) }

            // Merged entries: which backup merges are restorable (needs the novels in place), and what to do
            // with chapters of entries that are not. A restore never removes a merge already on this device.
            val mergeMembers = backup.mergeMembers.orEmpty().map {
                MergeMemberEntity(it.memberId, it.entryId, it.priority, it.title, it.author.orEmpty(), it.coverUrl,
                    it.status.orEmpty(), it.addedAt, it.lastFetchedAt, it.lastError)
            }
            val validMerges = repository.validMergeEntriesForBackup(mergeMembers)
            val keepLocalMerge = backup.novels.map { it.id }
                .filter { it !in validMerges && repository.hasLocalMerge(it) }.toSet()
            // Foreign rows of an entry restored as ordinary are not restored (their id and url belong to another
            // source); their marks move to the same-number chapter of the entry, or are dropped.
            val ownByNumber = backup.chapters.filter { it.originNovelId == null }.associateBy { it.novelId to it.number }
            val foreignTarget = HashMap<String, ChapterBackup?>()
            var marksDropped = 0
            var foreignDownloadsSkipped = 0

            // Restore chapters
            for (chapterBackup in backup.chapters) {
                val entry = chapterBackup.novelId
                if (entry !in validMerges) {
                    val own = chapterBackup.originNovelId == null || chapterBackup.originNovelId == entry
                    if (entry in keepLocalMerge) {
                        // Entry keeps the merge it has here: its rows stay as they are; only own-source rows that
                        // are missing here (with their text) are added.
                        if (!own) continue
                        val added = repository.restoreMissingChapterForBackup(ChapterEntity(
                            id = chapterBackup.id, novelId = entry, number = chapterBackup.number,
                            title = chapterBackup.title, url = chapterBackup.url,
                            isDownloaded = if (includeDownloads) chapterBackup.isDownloaded else false,
                            content = if (includeDownloads) chapterBackup.content else null,
                            downloadedAt = if (includeDownloads) chapterBackup.downloadedAt else null,
                            chapterNumber = chapterBackup.chapterNumber, uploadDate = chapterBackup.uploadDate
                        ))
                        if (added) {
                            chaptersRestored++
                            if (chapterBackup.isDownloaded && includeDownloads) downloadedRestored++
                        }
                        continue
                    }
                    if (chapterBackup.originNovelId != null) {
                        foreignTarget[chapterBackup.id] = ownByNumber[entry to chapterBackup.number]
                        if (chapterBackup.isDownloaded && includeDownloads) foreignDownloadsSkipped++
                        continue
                    }
                }
                val chapterEntity = ChapterEntity(
                    id = chapterBackup.id,
                    novelId = chapterBackup.novelId,
                    number = chapterBackup.number,
                    title = chapterBackup.title,
                    url = chapterBackup.url,
                    isDownloaded = if (includeDownloads) chapterBackup.isDownloaded else false,
                    content = if (includeDownloads) chapterBackup.content else null,
                    downloadedAt = if (includeDownloads) chapterBackup.downloadedAt else null,
                    chapterNumber = chapterBackup.chapterNumber,
                    uploadDate = chapterBackup.uploadDate,
                    originNovelId = chapterBackup.originNovelId
                )
                repository.insertChapterForRestore(chapterEntity)
                chaptersRestored++
                if (chapterBackup.isDownloaded && includeDownloads) {
                    downloadedRestored++
                }
            }

            val staleRemoved = repository.restoreMergesForBackup(
                validMerges,
                mergeMembers,
                backup.mergeChapters.orEmpty().map {
                    MergeChapterEntity(it.memberId, it.chapterId, it.position, it.number, it.numberDecimal, it.title, it.url, it.pinned)
                }
            )

            // Page files are not backed up: a remote comic's chapters are re-downloadable, not downloaded.
            backup.novels.filter { isRemoteComic(it.id, it.contentType) }
                .forEach { repository.markComicChaptersWithoutPagesNotDownloaded(it.id) }

            // Restore categories (v3+): merged by name, then the links through the id mapping.
            backup.categories?.let { cats ->
                repository.restoreCategoriesForBackup(
                    cats.map { it.id to it.name },
                    backup.categoryLinks.orEmpty().map { it.novelId to it.categoryId },
                    cats.filter { it.hidden == true }.map { it.id }.toSet()
                )
            }

            // Restore reading progress
            for (progressBackup in backup.readingProgress) {
                val moved = foreignTarget.containsKey(progressBackup.currentChapterId)
                val target = foreignTarget[progressBackup.currentChapterId]
                if (moved && target == null) { marksDropped++; continue }
                val progressEntity = ReadingProgressEntity(
                    novelId = progressBackup.novelId,
                    currentChapterId = target?.id ?: progressBackup.currentChapterId,
                    currentChapterNumber = target?.number ?: progressBackup.currentChapterNumber,
                    paragraphIndex = progressBackup.paragraphIndex,
                    chaptersRead = progressBackup.chaptersRead,
                    lastReadAt = progressBackup.lastReadAt,
                    pageOffset = progressBackup.pageOffset ?: 0f
                )
                repository.insertProgressForRestore(progressEntity)
            }

            // Restore reader settings
            backup.readerSettings?.let { settings ->
                repository.restoreReaderSettings(
                    fontSize = settings.fontSize,
                    theme = settings.theme,
                    font = settings.font
                )
            }

            // Restore TTS settings
            backup.ttsSettings?.let { tts ->
                ttsPrefs.edit()
                    .putFloat("tts_speed", tts.speed)
                    .putFloat("tts_pitch", tts.pitch)
                    .putString("tts_voice", tts.voiceName)
                    .putLong("tts_sentence_pause", tts.sentencePauseMs)
                    .putLong("tts_paragraph_pause", tts.paragraphPauseMs)
                    .putFloat("tts_volume", tts.volume)
                    // Old backups carry no format: leave the current choice alone.
                    .putString("tts_export_format", tts.exportFormat ?: ttsPrefs.getString("tts_export_format", "wav"))
                    .apply()
            }

            // Restore bookmarks
            var bookmarksRestored = 0
            backup.bookmarks?.forEach { bm0 ->
                var bm = bm0
                if (foreignTarget.containsKey(bm.chapterId)) {
                    val t = foreignTarget[bm.chapterId]
                    if (t == null) { marksDropped++; return@forEach }
                    bm = bm.copy(chapterId = t.id, chapterUrl = t.url, chapterTitle = t.title, chapterNumber = t.number)
                }
                try {
                    repository.insertBookmarkForRestore(
                        BookmarkEntity(
                            id = bm.id,
                            novelId = bm.novelId,
                            chapterId = bm.chapterId,
                            chapterUrl = bm.chapterUrl,
                            chapterNumber = bm.chapterNumber,
                            chapterTitle = bm.chapterTitle,
                            paragraphIndex = bm.paragraphIndex,
                            textSnippet = bm.textSnippet,
                            note = bm.note,
                            createdAt = bm.createdAt
                        )
                    )
                    bookmarksRestored++
                } catch (e: Exception) {
                    Logger.w("BackupManager", "Failed to restore bookmark: ${e.message}")
                }
            }

            // Restore pronunciation dictionary
            var pronunciationsRestored = 0
            backup.pronunciationEntries?.forEach { entry ->
                try {
                    pronunciationManager?.insertForRestore(
                        PronunciationEntry(word = entry.word, replacement = entry.replacement)
                    )
                    pronunciationsRestored++
                } catch (e: Exception) {
                    Logger.w("BackupManager", "Failed to restore pronunciation: ${e.message}")
                }
            }

            // Restore text replacement rules
            try {
                backup.textReplacements?.let { rules ->
                    textReplacements?.insertForRestore(rules.map {
                        TextReplacementEntity(novelId = it.novelId, find = it.find, replace = it.replace)
                    })
                }
            } catch (e: Exception) {
                Logger.w("BackupManager", "Failed to restore text replacements: ${e.message}")
            }

            // Restore the translation glossary, and originals only along with the translated text they undo.
            try {
                repository.restoreTranslationData(
                    backup.glossary.orEmpty().map {
                        com.abhinavxt.novelforge.data.database.GlossaryTermEntity(
                            novelId = it.novelId, source = it.source, target = it.target, note = it.note
                        )
                    },
                    if (!includeDownloads) emptyList() else backup.chapterOriginals.orEmpty().filter { it.chapterId !in foreignTarget }.map {
                        com.abhinavxt.novelforge.data.database.ChapterOriginalEntity(
                            it.chapterId, it.novelId, it.original, it.translatedHash, it.engine, it.translatedAt,
                            it.originalTitle
                        )
                    }
                )
            } catch (e: Exception) {
                Logger.w("BackupManager", "Failed to restore translation data: ${e.message}")
            }

            // Restore vocabulary; a word already saved keeps its card.
            try {
                backup.vocabulary?.let { words ->
                    repository.insertVocabularyForRestore(words.map {
                        com.abhinavxt.novelforge.data.database.VocabularyEntity(
                            word = it.word, key = it.word.trim().lowercase(), definition = it.definition,
                            sentence = it.sentence, novelId = it.novelId, novelTitle = it.novelTitle,
                            chapterNumber = it.chapterNumber, box = it.box, dueAt = it.dueAt, createdAt = it.createdAt
                        )
                    })
                }
            } catch (e: Exception) {
                Logger.w("BackupManager", "Failed to restore vocabulary: ${e.message}")
            }

            // Restore reading stats
            var statsRestored = 0
            backup.readingStats?.forEach { stat0 ->
                var stat = stat0
                if (foreignTarget.containsKey(stat.chapterId)) {
                    val t = foreignTarget[stat.chapterId]
                    if (t == null) { marksDropped++; return@forEach }
                    stat = stat.copy(chapterId = t.id)
                }
                try {
                    readingStatsTracker?.insertForRestore(
                        com.abhinavxt.novelforge.data.database.ReadingStatEvent(
                            novelId = stat.novelId,
                            chapterId = stat.chapterId,
                            wordsRead = stat.wordsRead,
                            readingTimeMs = stat.readingTimeMs,
                            completedAt = stat.completedAt
                        )
                    )
                    statsRestored++
                } catch (e: Exception) {
                    Logger.w("BackupManager", "Failed to restore reading stat: ${e.message}")
                }
            }

            // A restored library keeps its bundled sources, which a fresh install doesn't have.
            try {
                com.abhinavxt.novelforge.data.source.plugin.PluginManager.installForLibrary(repository.getNovelIdPrefixes())
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e("BackupManager", "Installing the library's sources failed", e)
            }

            Logger.d("BackupManager", "Restore completed successfully")
            BackupResult.Success(
                "Restore completed!\n" +
                        "$novelsRestored novels, $chaptersRestored chapters" +
                        (if (downloadedRestored > 0) ", $downloadedRestored downloaded" else "") +
                        (if (bookmarksRestored > 0) ", $bookmarksRestored bookmarks" else "") +
                        (if (pronunciationsRestored > 0) ", $pronunciationsRestored pronunciations" else "") +
                        (if (statsRestored > 0) ", $statsRestored reading sessions" else "") +
                        (if (staleRemoved > 0) "\n$staleRemoved chapters with downloads or bookmarks from sources no longer in this merge were removed" else "") +
                        (if (foreignDownloadsSkipped > 0) "\n$foreignDownloadsSkipped downloaded chapters from other sources not restored" else "") +
                        (if (watchesSkipped > 0) "\n$watchesSkipped saved searches not restored (the limit is ${com.abhinavxt.novelforge.data.discovery.SavedSearchRepository.MAX_WATCHES})" else "") +
                        (if (marksDropped > 0) "\n$marksDropped bookmarks or reading positions pointed at chapters of another source and were skipped" else "")
            )
        } catch (e: com.google.gson.JsonSyntaxException) {
            Logger.e("BackupManager", "Invalid backup file format", e)
            BackupResult.Error("Invalid backup file format. Please select a valid Novel Forge backup.")
        } catch (e: Exception) {
            Logger.e("BackupManager", "Restore failed", e)
            BackupResult.Error("Restore failed: ${e.message}")
        }
        }
    }

    /**
     * Get backup info without restoring
     */
    suspend fun getBackupInfo(uri: Uri): BackupInfo? = withContext(Dispatchers.IO) {
        try {
            val jsonString = context.contentResolver.openInputStream(uri)?.use { inputStream ->
                inputStream.bufferedReader().readText()
            } ?: return@withContext null

            val backup = gson.fromJson(jsonString, BackupData::class.java)

            val dateFormat = SimpleDateFormat("MMM dd, yyyy 'at' h:mm a", Locale.US)
            val createdDate = dateFormat.format(Date(backup.createdAt))

            val downloadedChapters = backup.chapters.count { it.isDownloaded }
            val totalSize = jsonString.length

            BackupInfo(
                novelCount = backup.novels.size,
                chapterCount = backup.chapters.size,
                downloadedChapterCount = downloadedChapters,
                bookmarkCount = backup.bookmarks?.size ?: 0,
                pronunciationCount = backup.pronunciationEntries?.size ?: 0,
                readingStatsCount = backup.readingStats?.size ?: 0,
                sections = sectionCounts(backup),
                createdAt = createdDate,
                version = backup.version,
                sizeBytes = totalSize.toLong()
            )
        } catch (e: Exception) {
            Logger.e("BackupManager", "Failed to read backup info", e)
            null
        }
    }
}

/**
 * Information about a backup file
 */
data class BackupInfo(
    val novelCount: Int,
    val chapterCount: Int,
    val downloadedChapterCount: Int,
    val bookmarkCount: Int = 0,
    val pronunciationCount: Int = 0,
    val readingStatsCount: Int = 0,
    /** Optional sections the file contains, with item counts; a missing key means the file has none. */
    val sections: Map<BackupSection, Int> = emptyMap(),
    val createdAt: String,
    val version: Int,
    val sizeBytes: Long
) {
    val sizeFormatted: String
        get() = when {
            sizeBytes < 1024 -> "$sizeBytes B"
            sizeBytes < 1024 * 1024 -> "${sizeBytes / 1024} KB"
            else -> String.format(Locale.US, "%.1f MB", sizeBytes / (1024.0 * 1024.0))
        }
}