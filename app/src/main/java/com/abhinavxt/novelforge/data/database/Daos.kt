package com.abhinavxt.novelforge.data.database

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.abhinavxt.novelforge.data.normalizeTitle
import com.abhinavxt.novelforge.data.recs.Recommender
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

@Dao
interface NovelDao {

    @Query("SELECT * FROM novels ORDER BY lastUpdatedAt DESC")
    fun getAllNovels(): Flow<List<NovelEntity>>

    /** Completed books that have been opened, with when they were last read; the "Read it again" candidates. */
    @Query("""
        SELECT n.id AS novelId, n.liked AS liked, p.lastReadAt AS lastReadAt
        FROM novels n JOIN reading_progress p ON p.novelId = n.id
        WHERE n.readingStatus = 'COMPLETED' AND p.lastReadAt > 0
    """)
    fun observeCompletedReads(): Flow<List<CompletedReadRow>>

    /** Source name and remote cover of every novel that has one; used to rebuild the plugin cover-host map. */
    @Query("SELECT DISTINCT source, coverUrl FROM novels WHERE coverUrl LIKE 'http%'")
    suspend fun getRemoteCovers(): List<RemoteCoverRow>

    @Query("SELECT * FROM novels WHERE id = :novelId")
    suspend fun getNovelById(novelId: String): NovelEntity?

    @Query("SELECT EXISTS(SELECT 1 FROM novels WHERE id = :novelId)")
    suspend fun isNovelInLibrary(novelId: String): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM novels WHERE id = :novelId)")
    fun isNovelInLibraryFlow(novelId: String): Flow<Boolean>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertNovel(novel: NovelEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertNovels(novels: List<NovelEntity>)

    @Update
    suspend fun updateNovel(novel: NovelEntity)

    @Delete
    suspend fun deleteNovel(novel: NovelEntity)

    @Query("DELETE FROM novels WHERE id = :novelId")
    suspend fun deleteNovelById(novelId: String)

    // ============ Backup/Restore Queries ============

    @Query("SELECT * FROM novels")
    suspend fun getAllNovelsOnce(): List<NovelEntity>

    @Query("SELECT * FROM chapters")
    suspend fun getAllChaptersOnce(): List<ChapterEntity>

    @Query("SELECT * FROM reading_progress")
    suspend fun getAllProgressOnce(): List<ReadingProgressEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertChapterReplace(chapter: ChapterEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertProgressReplace(progress: ReadingProgressEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSettingsReplace(settings: ReaderSettingsEntity)

    // ── NEW: Mark novel as "seen" to clear update badge ─────────
    @Query("UPDATE novels SET readerMode = :mode WHERE id = :novelId")
    suspend fun setReaderMode(novelId: String, mode: String?)

    /** Update checker: only the source's status, so a cover or shelf change made meanwhile survives. */
    @Query("UPDATE novels SET status = :status WHERE id = :novelId")
    suspend fun setSourceStatus(novelId: String, status: String)

    /** Update checker: only the chapter count and timestamp. */
    @Query("UPDATE novels SET totalChapters = :total, lastUpdatedAt = :now WHERE id = :novelId")
    suspend fun setChapterCount(novelId: String, total: Int, now: Long)

    @Query("UPDATE novels SET customCover = :path WHERE id = :novelId")
    suspend fun setCustomCover(novelId: String, path: String?)

    @Query("SELECT customCover FROM novels WHERE id = :novelId")
    suspend fun getCustomCover(novelId: String): String?

    @Query("SELECT liked FROM novels WHERE id = :novelId")
    fun observeLiked(novelId: String): kotlinx.coroutines.flow.Flow<Boolean?>

    @Query("SELECT rating FROM novels WHERE id = :novelId")
    fun observeRating(novelId: String): kotlinx.coroutines.flow.Flow<Int?>

    @Query("SELECT customCover FROM novels WHERE id = :novelId")
    fun observeCustomCover(novelId: String): kotlinx.coroutines.flow.Flow<String?>

    @Query("UPDATE novels SET previousTotalChapters = totalChapters WHERE id = :novelId")
    suspend fun markUpdateSeen(novelId: String)

    // ── Library-folder scan ─────────────────────────────────────

    /**
     * Every file URI already represented in the library. The scan subtracts
     * this from what it finds on disk, so a rescan of a 300-book folder
     * does one query instead of 300 existence checks.
     */
    @Query("SELECT sourceUri FROM novels WHERE sourceUri IS NOT NULL")
    suspend fun getImportedSourceUris(): List<String>

    @Query("SELECT sourceUri FROM novels WHERE id = :novelId")
    suspend fun getSourceUri(novelId: String): String?

    /**
     * Title of the book already holding this file's hash, or null if the
     * file is new. Returns the title rather than a boolean so the import
     * can name what it skipped instead of reporting a bare count.
     */
    @Query("SELECT title FROM novels WHERE contentHash = :hash LIMIT 1")
    suspend fun findTitleByContentHash(hash: String): String?

    @Query("SELECT * FROM novels WHERE contentHash = :hash LIMIT 1")
    suspend fun findByContentHash(hash: String): NovelEntity?

    /** Whether any book records [uri] as its file, so its grant is still needed. */
    @Query("SELECT EXISTS(SELECT 1 FROM novels WHERE sourceUri = :uri)")
    suspend fun isSourceUriInUse(uri: String): Boolean

    /**
     * Fallback duplicate check for books the hash cannot see: anything
     * imported before `contentHash` existed has none, so an exact-bytes
     * match will never fire for them.
     *
     * NOCASE on both columns because the same book imported from two
     * differently-cased files should still collide. Deliberately narrow —
     * title AND author, not title alone — so two unrelated books sharing a
     * common title are not merged.
     */
    @Query(
        "SELECT * FROM novels " +
                "WHERE title = :title COLLATE NOCASE " +
                "AND author = :author COLLATE NOCASE LIMIT 1"
    )
    suspend fun findByTitleAndAuthor(title: String, author: String): NovelEntity?

    /**
     * Attach a file's identity to a book that was already in the library
     * without one, so the legacy gap closes the first time the file is seen
     * rather than on every future import.
     *
     * COALESCE means this only ever fills a blank: a book that already has
     * a hash or a source URI keeps the one it has, so re-importing a
     * different edition can never steal the original's identity.
     */
    @Query(
        "UPDATE novels SET " +
                "contentHash = COALESCE(contentHash, :hash), " +
                "sourceUri = COALESCE(sourceUri, :uri) " +
                "WHERE id = :novelId"
    )
    suspend fun linkImportedFile(novelId: String, hash: String?, uri: String?)

    // ── Archive ─────────────────────────────────────────────────

    @Query(
        "UPDATE novels SET archivedAt = :archivedAt, textFingerprint = :fingerprint " +
                "WHERE id = :novelId"
    )
    suspend fun markArchived(novelId: String, archivedAt: Long, fingerprint: String)

    /**
     * Clear the archive mark after the text is back. [uri] replaces the
     * stored source only when given, which is the case when the user had to
     * point at the file again because the old one moved.
     */
    @Query(
        "UPDATE novels SET archivedAt = NULL, textFingerprint = :fingerprint, " +
                "totalChapters = :totalChapters, sourceUri = COALESCE(:uri, sourceUri) " +
                "WHERE id = :novelId"
    )
    suspend fun markRestored(
        novelId: String,
        fingerprint: String,
        totalChapters: Int,
        uri: String?
    )

    /** A comic's pages are back (re-extracted): clear the archive mark and refresh count and cover. */
    @Query(
        "UPDATE novels SET archivedAt = NULL, totalChapters = :totalChapters, " +
                "coverUrl = COALESCE(:coverUrl, coverUrl) WHERE id = :novelId"
    )
    suspend fun markComicReimported(novelId: String, totalChapters: Int, coverUrl: String?)

    @Query("SELECT id FROM novels WHERE archivedAt IS NOT NULL")
    fun getArchivedNovelIds(): Flow<List<String>>

    /** Imported books still holding their text, in the order a bulk archive works through them. */
    @Query(
        "SELECT id FROM novels WHERE source = 'local' AND archivedAt IS NULL AND contentType != 'MANGA' " +
                "ORDER BY title COLLATE NOCASE"
    )
    suspend fun getUnarchivedLocalNovelIds(): List<String>

    @Query("UPDATE novels SET readingStatus = :status WHERE id = :novelId")
    suspend fun setReadingStatus(novelId: String, status: String?)

    @Query("UPDATE novels SET liked = :liked WHERE id = :novelId")
    suspend fun setLiked(novelId: String, liked: Boolean)

    @Query("UPDATE novels SET liked = NOT liked WHERE id = :novelId")
    suspend fun toggleLiked(novelId: String)

    @Query("UPDATE novels SET rating = :rating WHERE id = :novelId")
    suspend fun setRating(novelId: String, rating: Int)

    /** Tap [stars]: sets it, or clears it when it is already the rating, in one statement. */
    @Query("UPDATE novels SET rating = CASE WHEN rating = :stars THEN 0 ELSE :stars END WHERE id = :novelId")
    suspend fun toggleRating(novelId: String, stars: Int)

    /** Starting a book moves it from nothing or Plan to read onto Reading; any other choice the reader made stays. */
    @Query("UPDATE novels SET readingStatus = 'READING' WHERE id = :novelId AND (readingStatus IS NULL OR readingStatus = 'PLAN_TO_READ')")
    suspend fun markReading(novelId: String)

    @Query("SELECT id FROM novels WHERE liked = 1")
    fun observeLikedIds(): Flow<List<String>>

    @Query("SELECT id, rating FROM novels WHERE rating > 0")
    fun observeRatings(): Flow<List<NovelRatingRow>>

    @Query("SELECT id, readingStatus FROM novels WHERE readingStatus IS NOT NULL")
    fun getReadingStatuses(): Flow<List<NovelStatusRow>>

    @Query("SELECT readerSettingsJson FROM novels WHERE id = :novelId")
    suspend fun getReaderSettingsJson(novelId: String): String?

    @Query("UPDATE novels SET readerSettingsJson = :json WHERE id = :novelId")
    suspend fun setReaderSettingsJson(novelId: String, json: String?)

    @Query("SELECT language FROM novels WHERE id = :novelId")
    suspend fun getLanguage(novelId: String): String?

    @Query("UPDATE novels SET language = :language WHERE id = :novelId")
    suspend fun setLanguage(novelId: String, language: String?)

    // ── Sync ────────────────────────────────────────────────────

    /** Imported books that hold their text but have no fingerprint yet (backfilled for sync). */
    @Query("SELECT id FROM novels WHERE source = 'local' AND textFingerprint IS NULL AND archivedAt IS NULL")
    suspend fun getLocalNovelIdsWithoutFingerprint(): List<String>

    @Query("UPDATE novels SET textFingerprint = :fingerprint WHERE id = :novelId")
    suspend fun setFingerprint(novelId: String, fingerprint: String)

    @Query("SELECT * FROM categories")
    suspend fun getAllCategoriesOnce(): List<CategoryEntity>

    @Query("SELECT * FROM novel_categories")
    suspend fun getAllCrossRefsOnce(): List<NovelCategoryCrossRef>

    @Query("""
        SELECT rs.novelId AS novelId, c.number AS chapterNumber, rs.wordsRead AS wordsRead,
               rs.readingTimeMs AS readingTimeMs, rs.completedAt AS completedAt
        FROM reading_stats rs LEFT JOIN chapters c ON c.id = rs.chapterId
        ORDER BY rs.id
    """)
    suspend fun getStatSyncRows(): List<StatSyncRow>

    // Source migration: rows that only need their novelId re-pointed.
    @Query("UPDATE reading_stats SET novelId = :to WHERE novelId = :from")
    suspend fun moveReadingStats(from: String, to: String)

    @Query("UPDATE text_replacements SET novelId = :to WHERE novelId = :from")
    suspend fun moveTextReplacements(from: String, to: String)

    @Query("UPDATE novel_categories SET novelId = :to WHERE novelId = :from")
    suspend fun moveCategories(from: String, to: String)
}

/** Id, title and url of one chapter row. For sync. */
data class ChapterRef(val id: String, val title: String, val url: String)

/** One reading-stat event with the number of its chapter (null when the chapter row is gone). For sync. */
data class StatSyncRow(
    val novelId: String,
    val chapterNumber: Int?,
    val wordsRead: Int,
    val readingTimeMs: Long,
    val completedAt: Long
)

data class NovelStatusRow(val id: String, val readingStatus: String)
data class NovelRatingRow(val id: String, val rating: Int)

/** A highlight with what it takes to show it outside its book and open the reader at it. */
data class HighlightWithBook(
    @androidx.room.Embedded val highlight: HighlightEntity,
    val novelTitle: String,
    val chapterUrl: String?,
    // For the quote card's byline; defaulted so other constructors are unaffected.
    val novelAuthor: String = ""
)

/**
 * Lightweight projection of ChapterEntity WITHOUT the content column.
 *
 * ChapterEntity.content holds the full chapter text for downloaded
 * chapters. A `SELECT *` list query therefore materializes every
 * downloaded chapter's prose in RAM just to render a title list —
 * 500 downloaded chapters ≈ 5–10 MB per Flow emission, and risks
 * SQLite's 2 MB CursorWindow limit. All list consumers only need
 * the fields below; content is fetched one chapter at a time via
 * getChapterById() when actually reading.
 */
data class ChapterListItem(
    val id: String,
    val novelId: String,
    val number: Int,
    val title: String,
    val url: String,
    val isDownloaded: Boolean,
    val downloadedAt: Long?,
    val chapterNumber: Double? = null,
    val uploadDate: Long? = null
)

/**
 * Per-novel download aggregate, computed in SQL instead of loading
 * every chapter's content to sum sizes in Kotlin (see
 * NovelRepository.getNovelsWithDownloads).
 * sizeChars is SUM(LENGTH(content)) over downloaded chapters —
 * multiply by 2 for an approximate UTF-16 in-memory byte count.
 */
data class NovelDownloadAggregate(
    val novelId: String,
    val totalChapters: Int,
    val downloadedChapters: Int,
    val sizeChars: Long
)

/** How many chapters a book has, from one grouped query over all books. */
data class NovelChapterCount(
    val novelId: String,
    val total: Int
)

/**
 * Per-book numbers for the Library's badges, filters and sorts. [unread] counts
 * chapters past the reading position; [downloaded] counts explicit downloads
 * only (a temporary reader cache is not one).
 */
data class NovelLibraryCounts(
    val novelId: String,
    val unread: Int,
    val downloaded: Int,
    val addedAt: Long,
    val updatedAt: Long
)

/** Downloaded chapters and their total text length, for reading-time estimates. */
data class ChapterLengths(
    val chapters: Int,
    val chars: Long
)

@Dao
interface ChapterDao {
    /** Downloaded chapters numbered above [afterNumber] and their text length. */
    @Query("""
        SELECT COUNT(*) AS chapters, COALESCE(SUM(LENGTH(content)), 0) AS chars
        FROM chapters
        WHERE novelId = :novelId AND isDownloaded = 1 AND number > :afterNumber
    """)
    suspend fun getDownloadedLengths(novelId: String, afterNumber: Int = Int.MIN_VALUE): ChapterLengths


    /** The stored text of chapters [from]..[to], for the recap; chapters without text are left out. */
    @Query("SELECT number, content FROM chapters WHERE novelId = :novelId AND number BETWEEN :from AND :to AND content IS NOT NULL ORDER BY number")
    suspend fun getStoredTexts(novelId: String, from: Int, to: Int): List<ChapterText>

    /**
     * Numbers of the latest chapters up to [to] whose text contains [lower], [capitalised] or [upper]
     * (a word's case forms: letters and digits only, so no LIKE wildcards). SQLite's LIKE folds case
     * for ASCII only, so the non-ASCII case forms are passed in explicitly.
     */
    @Query("SELECT number FROM chapters WHERE novelId = :novelId AND number <= :to AND (content LIKE '%' || :lower || '%' OR content LIKE '%' || :capitalised || '%' OR content LIKE '%' || :upper || '%') ORDER BY number DESC LIMIT :limit")
    suspend fun getNumbersContaining(novelId: String, lower: String, capitalised: String, upper: String, to: Int, limit: Int): List<Int>

    @Query("""
        SELECT id, novelId, number, title, url, isDownloaded, downloadedAt, chapterNumber, uploadDate
        FROM chapters WHERE novelId = :novelId ORDER BY number ASC
    """)
    fun getChaptersForNovel(novelId: String): Flow<List<ChapterListItem>>

    @Query("SELECT * FROM chapters WHERE id = :chapterId")
    suspend fun getChapterById(chapterId: String): ChapterEntity?

    /** The member novel serving this chapter in a merged entry (v37); null for ordinary chapters. */
    @Query("SELECT originNovelId FROM chapters WHERE id = :chapterId")
    suspend fun getOriginNovelId(chapterId: String): String?

    /** Whether the chapter holds stored text; null when it has no row. Cheaper than loading the text to ask. */
    @Query("SELECT isDownloaded FROM chapters WHERE id = :chapterId")
    suspend fun isDownloaded(chapterId: String): Boolean?

    /** The local row of chapter [number] (sync resolves positions by number); null when not fetched yet. */
    @Query("SELECT id, title, url FROM chapters WHERE novelId = :novelId AND number = :number ORDER BY id LIMIT 1")
    suspend fun getChapterRefByNumber(novelId: String, number: Int): ChapterRef?

    @Query("SELECT COUNT(*) FROM chapters WHERE novelId = :novelId")
    suspend fun getChapterCount(novelId: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertChapter(chapter: ChapterEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertChapters(chapters: List<ChapterEntity>)

    @Query("UPDATE chapters SET isDownloaded = 1, downloadedAt = :now WHERE novelId = :novelId")
    suspend fun markAllDownloaded(novelId: String, now: Long)

    @Query("UPDATE chapters SET title = :title WHERE id = :chapterId")
    suspend fun updateChapterTitle(chapterId: String, title: String)

    /**
     * After a comic is rebuilt with fewer chapters: drops chapter rows that have no pages
     * and no bookmark or reading position pointing at them.
     */
    @Query("""
        DELETE FROM chapters WHERE novelId = :novelId
        AND id NOT IN (SELECT chapterId FROM manga_pages WHERE novelId = :novelId)
        AND id NOT IN (SELECT chapterId FROM bookmarks WHERE novelId = :novelId)
        AND id NOT IN (SELECT currentChapterId FROM reading_progress WHERE novelId = :novelId)
    """)
    suspend fun deleteComicChaptersWithoutPages(novelId: String)

    /** Chapters of a comic that still have no pages (kept for their bookmarks or progress) are not downloaded. */
    @Query("""
        UPDATE chapters SET isDownloaded = 0, downloadedAt = NULL WHERE novelId = :novelId
        AND id NOT IN (SELECT chapterId FROM manga_pages WHERE novelId = :novelId)
    """)
    suspend fun markComicChaptersWithoutPagesNotDownloaded(novelId: String)

    /** Distinct first-seen times of a novel's chapters, newest first (smart update cadence). */
    @Query("SELECT DISTINCT fetchedAt FROM chapters WHERE novelId = :id AND fetchedAt IS NOT NULL ORDER BY fetchedAt DESC LIMIT 12")
    suspend fun fetchTimes(id: String): List<Long>

    /** [fetchTimes] for every novel at once; the caller groups by novelId and keeps the newest few. */
    @Query("SELECT DISTINCT novelId, fetchedAt FROM chapters WHERE fetchedAt IS NOT NULL ORDER BY fetchedAt DESC")
    suspend fun allFetchTimes(): List<NovelFetchTime>

    /** Id, ordinal and declared number of every stored chapter (update check: spot re-keyed chapters). */
    @Query("SELECT id, number, chapterNumber FROM chapters WHERE novelId = :novelId")
    suspend fun getChapterRefs(novelId: String): List<StoredChapterKey>

    /** Ids of every stored chapter of a book (update check: which fresh chapters are new). */
    @Query("SELECT id FROM chapters WHERE novelId = :novelId")
    suspend fun getChapterIds(novelId: String): List<String>

    /** Adds only the chapters that have no row yet; existing rows keep their downloaded text. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertChaptersIfAbsent(chapters: List<ChapterEntity>)

    @Query("UPDATE chapters SET isDownloaded = 1, content = :content, downloadedAt = :downloadedAt WHERE id = :chapterId")
    suspend fun markChapterDownloaded(chapterId: String, content: String, downloadedAt: Long)

    @Query("DELETE FROM chapters WHERE novelId = :novelId")
    suspend fun deleteChaptersForNovel(novelId: String)

    @Query("DELETE FROM chapters WHERE novelId = :novelId AND number > :maxNumber")
    suspend fun deleteChaptersAfter(novelId: String, maxNumber: Int)

    @Query("UPDATE chapters SET isDownloaded = :isDownloaded, content = :content, downloadedAt = :downloadedAt WHERE id = :chapterId")
    suspend fun updateDownloadStatus(
        chapterId: String,
        isDownloaded: Boolean,
        content: String?,
        downloadedAt: Long?
    )

    @Query("SELECT COUNT(*) FROM chapters WHERE novelId = :novelId AND isDownloaded = 1")
    fun getDownloadedChapterCount(novelId: String): Flow<Int>

    @Query("UPDATE chapters SET isDownloaded = 0, content = NULL, downloadedAt = NULL, readerCacheAt = NULL WHERE novelId = :novelId")
    suspend fun deleteAllDownloadsForNovel(novelId: String)

    @Query("UPDATE chapters SET isDownloaded = 0, content = NULL, downloadedAt = NULL, readerCacheAt = NULL WHERE id = :chapterId")
    suspend fun deleteDownload(chapterId: String)

    /** The reader fetched this chapter: pages are on disk but it is temporary, not a download. */
    @Query("UPDATE chapters SET isDownloaded = 0, content = NULL, downloadedAt = NULL, readerCacheAt = :now WHERE id = :chapterId")
    suspend fun markCached(chapterId: String, now: Long)

    /** A comic chapter whose pages are all committed by a user-initiated download. */
    @Query("UPDATE chapters SET isDownloaded = 1, content = NULL, downloadedAt = :now, readerCacheAt = NULL WHERE id = :chapterId")
    suspend fun markExplicit(chapterId: String, now: Long)

    /** Makes a temporary chapter an explicit download. Idempotent. */
    @Query("UPDATE chapters SET isDownloaded = 1, downloadedAt = :now, readerCacheAt = NULL WHERE id = :chapterId AND readerCacheAt IS NOT NULL")
    suspend fun promoteCached(chapterId: String, now: Long): Int

    @Query("SELECT readerCacheAt FROM chapters WHERE id = :chapterId")
    suspend fun readerCacheAt(chapterId: String): Long?

    /** Chapters kept only as reader cache, per book. */
    @Query("SELECT id FROM chapters WHERE novelId = :novelId AND readerCacheAt IS NOT NULL")
    suspend fun getCachedChapterIds(novelId: String): List<String>

    @Query("SELECT DISTINCT novelId FROM chapters WHERE readerCacheAt IS NOT NULL")
    suspend fun novelIdsWithCachedChapters(): List<String>

    /** Id of the chapter numbered just above [number], or null. */
    @Query("SELECT id FROM chapters WHERE novelId = :novelId AND number > :number ORDER BY number ASC LIMIT 1")
    suspend fun getNextChapterId(novelId: String, number: Int): String?

    /**
     * Refreshes the listing fields of existing rows without touching download state or text. A null [uploadDate]
     * keeps the known one, so a transient parse miss does not wipe it.
     */
    @Query("""
        UPDATE chapters SET number = :number, title = :title, url = :url, chapterNumber = :chapterNumber,
        uploadDate = COALESCE(:uploadDate, uploadDate) WHERE id = :chapterId
    """)
    suspend fun updateChapterListing(
        chapterId: String, number: Int, title: String, url: String,
        chapterNumber: Double? = null, uploadDate: Long? = null
    )

    @Query("""
        SELECT id, novelId, number, title, url, isDownloaded, downloadedAt, chapterNumber, uploadDate
        FROM chapters WHERE novelId = :novelId ORDER BY number ASC
    """)
    suspend fun getChaptersForNovelOnce(novelId: String): List<ChapterListItem>

    // ── One-query replacement for the per-chapter isChapterDownloaded()
    //    loop in NovelDetailViewModel. Returns just the ids of downloaded
    //    chapters; the caller does set-membership checks in memory. ──
    @Query("SELECT id FROM chapters WHERE novelId = :novelId AND isDownloaded = 1")
    suspend fun getDownloadedChapterIds(novelId: String): List<String>

    /** Live version, so ticks appear as a background download finishes each chapter. */
    @Query("SELECT id FROM chapters WHERE novelId = :novelId AND isDownloaded = 1")
    fun observeDownloadedChapterIds(novelId: String): Flow<List<String>>

    // ── One-query replacement for the load-everything-and-sum-in-Kotlin
    //    approach in getNovelsWithDownloads(). LENGTH(content) runs inside
    //    SQLite; no chapter text ever crosses into the app process. ──
    @Query("""
        SELECT novelId,
               COUNT(*) AS totalChapters,
               SUM(CASE WHEN isDownloaded = 1 THEN 1 ELSE 0 END) AS downloadedChapters,
               COALESCE(SUM(CASE WHEN isDownloaded = 1 THEN LENGTH(content) ELSE 0 END), 0) AS sizeChars
        FROM chapters
        GROUP BY novelId
        HAVING downloadedChapters > 0
    """)
    suspend fun getDownloadAggregates(): List<NovelDownloadAggregate>

    // Chapter totals for every book in one query, so the Library can show
    // progress without a query per book. Counts rows, as Home does.
    @Query("SELECT novelId, COUNT(*) AS total FROM chapters GROUP BY novelId")
    fun getChapterCounts(): Flow<List<NovelChapterCount>>

    // Unread and downloaded counts for every book in one grouped query. Starts from novels, so a book
    // with no chapters yet still gets a row (zero counts, its own dates). With a saved position the
    // chapter being read counts as unread; with none every chapter does.
    @Query("""
        SELECT n.id AS novelId,
               COALESCE(SUM(CASE WHEN c.id IS NULL THEN 0
                                 WHEN p.novelId IS NULL OR c.number >= p.currentChapterNumber THEN 1
                                 ELSE 0 END), 0) AS unread,
               COALESCE(SUM(CASE WHEN c.isDownloaded = 1 THEN 1 ELSE 0 END), 0) AS downloaded,
               n.addedToLibraryAt AS addedAt,
               n.lastUpdatedAt AS updatedAt
        FROM novels n
        LEFT JOIN chapters c ON c.novelId = n.id
        LEFT JOIN reading_progress p ON p.novelId = n.id
        GROUP BY n.id
    """)
    fun getLibraryCounts(): Flow<List<NovelLibraryCounts>>

    @Delete
    suspend fun deleteChapter(chapter: ChapterEntity)

    // For update checker: get the highest chapter number stored for a novel
    @Query("SELECT MAX(number) FROM chapters WHERE novelId = :novelId")
    suspend fun getMaxChapterNumber(novelId: String): Int?

    // ── Full-text search over downloaded chapter content ────────
    // Joins the FTS index back to chapters (via the shared rowid)
    // and novels for display metadata. snippet() args: table,
    // match-start marker, match-end marker, ellipsis, column (-1 =
    // the matched one), approx tokens of context. \u0001/\u0002 are
    // control chars that can't appear in prose — the UI splits on
    // them to bold the match. Ordered by novel so the screen can
    // group results with simple adjacency, capped to keep a common
    // word from materializing thousands of rows.
    @Query("""
        SELECT c.id AS chapterId,
               c.novelId AS novelId,
               c.number AS chapterNumber,
               c.title AS chapterTitle,
               c.url AS chapterUrl,
               n.title AS novelTitle,
               n.coverUrl AS coverUrl,
               snippet(chapters_fts, '${'\u0001'}', '${'\u0002'}', '…', -1, 10) AS snippet
        FROM chapters_fts
        JOIN chapters c ON c.rowid = chapters_fts.rowid
        JOIN novels n ON n.id = c.novelId
        WHERE chapters_fts MATCH :ftsQuery
        ORDER BY n.title ASC, c.number ASC
        LIMIT 200
    """)
    suspend fun searchChapterContent(ftsQuery: String): List<ChapterSearchResult>
}

/**
 * One full-text search hit: enough metadata to render a grouped
 * result row (novel header + chapter line + snippet) and to
 * navigate straight into the reader.
 */
data class ChapterSearchResult(
    val chapterId: String,
    val novelId: String,
    val chapterNumber: Int,
    val chapterTitle: String,
    val chapterUrl: String,
    val novelTitle: String,
    val coverUrl: String?,
    val snippet: String
)

// ============ Character Codex (v16) ============

@Dao
interface CodexDao {

    // Display floor lives here, not in the scan: every candidate is
    // stored so partial counts survive across incremental scans, and
    // only names that have actually earned an entry are read back.
    @Query("""
        SELECT * FROM codex_names
        WHERE novelId = :novelId AND occurrences >= :minOccurrences
        ORDER BY occurrences DESC LIMIT 300
    """)
    fun getNamesFlow(novelId: String, minOccurrences: Int): Flow<List<CodexNameEntity>>

    @Query("SELECT * FROM codex_names WHERE novelId = :novelId")
    suspend fun getNamesOnce(novelId: String): List<CodexNameEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertNames(names: List<CodexNameEntity>)

    @Query("DELETE FROM codex_names WHERE novelId = :novelId")
    suspend fun clearNames(novelId: String)

    @Query("DELETE FROM codex_names WHERE novelId = :novelId AND name IN (:names)")
    suspend fun deleteNames(novelId: String, names: List<String>)

    @Query("SELECT * FROM codex_scan_info WHERE novelId = :novelId")
    suspend fun getScanInfo(novelId: String): CodexScanInfoEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveScanInfo(info: CodexScanInfoEntity)

    @Query("DELETE FROM codex_scan_info WHERE novelId = :novelId")
    suspend fun clearScanInfo(novelId: String)

    // ── Mentions: live FTS lookup, spoiler-capped ────────────────
    // Same index the library search uses; scoped to one novel and
    // capped at the reader's current chapter so the codex can't
    // spoil. Ordered by chapter for the timeline + sparkline.
    @Query("""
        SELECT c.id AS chapterId,
               c.number AS chapterNumber,
               c.title AS chapterTitle,
               c.url AS chapterUrl,
               snippet(chapters_fts, '${'\u0001'}', '${'\u0002'}', '…', -1, 12) AS snippet
        FROM chapters_fts
        JOIN chapters c ON c.rowid = chapters_fts.rowid
        WHERE chapters_fts MATCH :ftsQuery
          AND c.novelId = :novelId
          AND c.number <= :maxChapterNumber
        ORDER BY c.number ASC
        LIMIT 400
    """)
    suspend fun getMentions(
        novelId: String,
        ftsQuery: String,
        maxChapterNumber: Int
    ): List<CodexMention>

    // Lightweight variant for the relationship graph: co-occurrence
    // only needs WHICH chapters a name appears in, not snippets —
    // skipping snippet() keeps ~25 parallel queries cheap.
    @Query("""
        SELECT c.number
        FROM chapters_fts
        JOIN chapters c ON c.rowid = chapters_fts.rowid
        WHERE chapters_fts MATCH :ftsQuery
          AND c.novelId = :novelId
          AND c.number <= :maxChapterNumber
    """)
    suspend fun getMentionChapterNumbers(
        novelId: String,
        ftsQuery: String,
        maxChapterNumber: Int
    ): List<Int>
}

/** One chapter where a codex name appears, with an FTS snippet. */
data class CodexMention(
    val chapterId: String,
    val chapterNumber: Int,
    val chapterTitle: String,
    val chapterUrl: String,
    val snippet: String
)

@Dao
interface ReadingProgressDao {

    /** Re-aligns the stored ordinal with the row of [currentChapterId] after a listing refresh renumbered chapters. */
    @Query("""
        UPDATE reading_progress SET currentChapterNumber = (SELECT c.number FROM chapters c WHERE c.id = reading_progress.currentChapterId)
        WHERE novelId = :novelId
        AND EXISTS (SELECT 1 FROM chapters c WHERE c.id = reading_progress.currentChapterId AND c.novelId = :novelId
                    AND c.number <> reading_progress.currentChapterNumber)
    """)
    suspend fun resyncChapterNumber(novelId: String)

    @Query("SELECT * FROM reading_progress WHERE novelId = :novelId")
    suspend fun getProgress(novelId: String): ReadingProgressEntity?

    @Query("SELECT * FROM reading_progress WHERE novelId = :novelId")
    fun getProgressFlow(novelId: String): Flow<ReadingProgressEntity?>

    @Query("SELECT * FROM reading_progress ORDER BY lastReadAt DESC")
    fun getAllProgress(): Flow<List<ReadingProgressEntity>>

    @Query("SELECT * FROM reading_progress WHERE lastReadAt > 0 ORDER BY lastReadAt DESC LIMIT 1")
    suspend fun getMostRecentProgress(): ReadingProgressEntity?

    @Query("SELECT SUM(chaptersRead) FROM reading_progress")
    suspend fun getTotalChaptersRead(): Int?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveProgress(progress: ReadingProgressEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertProgress(progress: ReadingProgressEntity)

    @Query("""
        UPDATE reading_progress 
        SET currentChapterId = :chapterId, 
            currentChapterNumber = :chapterNumber,
            paragraphIndex = :paragraphIndex,
            lastReadAt = :timestamp 
        WHERE novelId = :novelId
    """)
    suspend fun updateProgress(
        novelId: String,
        chapterId: String,
        chapterNumber: Int = 0,
        paragraphIndex: Int = 0,
        timestamp: Long = System.currentTimeMillis()
    )

    @Query("UPDATE reading_progress SET chaptersRead = chaptersRead + 1, lastReadAt = :timestamp WHERE novelId = :novelId")
    suspend fun incrementChaptersRead(novelId: String, timestamp: Long = System.currentTimeMillis())

    @Query("DELETE FROM reading_progress WHERE novelId = :novelId")
    suspend fun deleteProgress(novelId: String)
}

@Dao
interface ReaderSettingsDao {

    @Query("SELECT * FROM reader_settings WHERE id = 1")
    suspend fun getSettings(): ReaderSettingsEntity?

    @Query("SELECT * FROM reader_settings WHERE id = 1")
    fun getSettingsFlow(): Flow<ReaderSettingsEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveSettings(settings: ReaderSettingsEntity)

    @Query("UPDATE reader_settings SET fontSize = :fontSize WHERE id = 1")
    suspend fun updateFontSize(fontSize: Int)

    @Query("UPDATE reader_settings SET theme = :theme WHERE id = 1")
    suspend fun updateTheme(theme: String)
}

@Dao
interface BookmarkDao {

    @Query("SELECT * FROM bookmarks WHERE novelId = :novelId ORDER BY createdAt DESC")
    fun getBookmarksForNovel(novelId: String): Flow<List<BookmarkEntity>>

    /** Chapters of a novel with a whole-chapter bookmark (paragraphIndex -1). */
    @Query("SELECT chapterId FROM bookmarks WHERE novelId = :novelId AND paragraphIndex = -1")
    fun chapterBookmarkIds(novelId: String): Flow<List<String>>

    /** Chapters of a novel with any bookmark. */
    @Query("SELECT DISTINCT chapterId FROM bookmarks WHERE novelId = :novelId")
    fun bookmarkedChapterIds(novelId: String): Flow<List<String>>

    @Query("DELETE FROM bookmarks WHERE chapterId IN (:chapterIds) AND paragraphIndex = -1")
    suspend fun deleteChapterBookmarks(chapterIds: List<String>)

    @Query("SELECT EXISTS(SELECT 1 FROM bookmarks WHERE chapterId = :chapterId)")
    suspend fun hasBookmarks(chapterId: String): Boolean

    @Query("SELECT * FROM bookmarks WHERE chapterId = :chapterId ORDER BY paragraphIndex ASC")
    fun getBookmarksForChapter(chapterId: String): Flow<List<BookmarkEntity>>

    @Query("SELECT COUNT(*) FROM bookmarks WHERE novelId = :novelId")
    fun getBookmarkCount(novelId: String): Flow<Int>

    @Query("SELECT EXISTS(SELECT 1 FROM bookmarks WHERE chapterId = :chapterId AND paragraphIndex = :paragraphIndex)")
    suspend fun isPositionBookmarked(chapterId: String, paragraphIndex: Int): Boolean

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBookmark(bookmark: BookmarkEntity): Long

    @Query("UPDATE bookmarks SET note = :note WHERE id = :bookmarkId")
    suspend fun updateNote(bookmarkId: Long, note: String?)

    @Query("DELETE FROM bookmarks WHERE id = :bookmarkId")
    suspend fun deleteBookmark(bookmarkId: Long)

    @Query("DELETE FROM bookmarks WHERE novelId = :novelId")
    suspend fun deleteBookmarksForNovel(novelId: String)

    @Query("SELECT * FROM bookmarks")
    suspend fun getAllBookmarksOnce(): List<BookmarkEntity>

    // Phase 7: annotation export
    @Query("SELECT * FROM bookmarks WHERE novelId = :novelId ORDER BY chapterNumber, paragraphIndex")
    suspend fun getBookmarksForNovelOnce(novelId: String): List<BookmarkEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBookmarkReplace(bookmark: BookmarkEntity)
}

// ============ Pronunciation Dictionary DAO ============

@Dao
interface PronunciationDao {

    @Query("SELECT * FROM pronunciation_entries ORDER BY word ASC")
    fun getAllEntries(): Flow<List<PronunciationEntry>>

    @Query("SELECT * FROM pronunciation_entries ORDER BY word ASC")
    suspend fun getAllEntriesOnce(): List<PronunciationEntry>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEntry(entry: PronunciationEntry): Long

    @Query("UPDATE pronunciation_entries SET word = :word, replacement = :replacement WHERE id = :id")
    suspend fun updateEntry(id: Long, word: String, replacement: String)

    @Query("DELETE FROM pronunciation_entries WHERE id = :id")
    suspend fun deleteEntry(id: Long)

    @Query("DELETE FROM pronunciation_entries")
    suspend fun deleteAll()
}

// ============ Reading Stats DAO ============

@Dao
interface ReadingStatDao {

    @Insert
    suspend fun insertEvent(event: ReadingStatEvent)

    // Total words read all time
    @Query("SELECT COALESCE(SUM(wordsRead), 0) FROM reading_stats")
    suspend fun getTotalWordsRead(): Int

    // Total reading time all time (ms)
    @Query("SELECT COALESCE(SUM(readingTimeMs), 0) FROM reading_stats")
    suspend fun getTotalReadingTimeMs(): Long

    /** Reading time over text books only: comic sessions carry no words and would drag WPM down. */
    @Query(
        "SELECT COALESCE(SUM(readingTimeMs), 0) FROM reading_stats " +
                "WHERE novelId NOT IN (SELECT id FROM novels WHERE contentType = 'MANGA')"
    )
    suspend fun getTextReadingTimeMs(): Long

    /** Words over text books only (see [getTextReadingTimeMs]). */
    @Query(
        "SELECT COALESCE(SUM(wordsRead), 0) FROM reading_stats " +
                "WHERE novelId NOT IN (SELECT id FROM novels WHERE contentType = 'MANGA')"
    )
    suspend fun getTextWordsRead(): Int

    // Total chapters completed
    @Query("SELECT COUNT(*) FROM reading_stats")
    suspend fun getTotalChaptersCompleted(): Int

    // Stats for a given day (midnight to midnight)
    @Query("SELECT COALESCE(SUM(wordsRead), 0) FROM reading_stats WHERE completedAt >= :dayStartMs AND completedAt < :dayEndMs")
    suspend fun getWordsReadForDay(dayStartMs: Long, dayEndMs: Long): Int

    @Query("SELECT COALESCE(SUM(readingTimeMs), 0) FROM reading_stats WHERE completedAt >= :dayStartMs AND completedAt < :dayEndMs")
    suspend fun getReadingTimeMsForDay(dayStartMs: Long, dayEndMs: Long): Long

    @Query("SELECT COUNT(*) FROM reading_stats WHERE completedAt >= :dayStartMs AND completedAt < :dayEndMs")
    suspend fun getChaptersCompletedForDay(dayStartMs: Long, dayEndMs: Long): Int

    // Days with any reading activity — return raw timestamps for local timezone bucketing
    @Query("SELECT completedAt FROM reading_stats ORDER BY completedAt DESC")
    suspend fun getAllCompletedTimestamps(): List<Long>

    // Phase 7: reading history — events joined with chapter titles in
    // one query (LEFT JOIN survives deleted chapters).
    @Query("""
        SELECT rs.novelId AS novelId,
               rs.chapterId AS chapterId,
               c.title AS chapterTitle,
               c.number AS chapterNumber,
               rs.wordsRead AS wordsRead,
               rs.readingTimeMs AS readingTimeMs,
               rs.completedAt AS completedAt
        FROM reading_stats rs
        LEFT JOIN chapters c ON c.id = rs.chapterId
        ORDER BY rs.completedAt DESC
        LIMIT :limit
    """)
    suspend fun getHistoryRows(limit: Int): List<HistoryRowData>

    // Per-novel stats
    @Query("SELECT COALESCE(SUM(wordsRead), 0) FROM reading_stats WHERE novelId = :novelId")
    suspend fun getWordsReadForNovel(novelId: String): Int

    @Query("SELECT COALESCE(SUM(readingTimeMs), 0) FROM reading_stats WHERE novelId = :novelId")
    suspend fun getReadingTimeMsForNovel(novelId: String): Long

    @Query("SELECT COUNT(*) FROM reading_stats WHERE novelId = :novelId")
    suspend fun getChaptersCompletedForNovel(novelId: String): Int

    // Recent activity (last 30 days for chart)
    @Query("SELECT * FROM reading_stats WHERE completedAt >= :sinceMs ORDER BY completedAt ASC")
    suspend fun getEventsSince(sinceMs: Long): List<ReadingStatEvent>

    // One calendar year of events for the year-in-review (bounds are local midnights)
    @Query("SELECT * FROM reading_stats WHERE completedAt >= :startMs AND completedAt < :endMs ORDER BY completedAt ASC")
    suspend fun getEventsBetween(startMs: Long, endMs: Long): List<ReadingStatEvent>

    // Recent sessions — latest N sessions for the activity feed
    @Query("SELECT * FROM reading_stats ORDER BY completedAt DESC LIMIT :limit")
    suspend fun getRecentEvents(limit: Int = 20): List<ReadingStatEvent>

    // Longest single reading session in ms
    @Query("SELECT COALESCE(MAX(readingTimeMs), 0) FROM reading_stats")
    suspend fun getLongestSessionMs(): Long

    // Most words read in a single session
    @Query("SELECT COALESCE(MAX(wordsRead), 0) FROM reading_stats")
    suspend fun getMostWordsInSession(): Int

    // Total distinct novels read
    @Query("SELECT COUNT(DISTINCT novelId) FROM reading_stats")
    suspend fun getDistinctNovelsRead(): Int

    // Daily reading time in ms for a given day range — already defined above as getReadingTimeMsForDay
    // For backup
    @Query("SELECT * FROM reading_stats")
    suspend fun getAllEventsOnce(): List<ReadingStatEvent>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEventReplace(event: ReadingStatEvent)
}

// ============ Highlights & Annotations DAO ============

@Dao
interface HighlightDao {

    // Get all highlights for a chapter — used by reader to render overlays
    @Query("SELECT EXISTS(SELECT 1 FROM highlights WHERE chapterId = :chapterId)")
    suspend fun hasHighlights(chapterId: String): Boolean

    @Query("SELECT * FROM highlights WHERE chapterId = :chapterId ORDER BY paragraphIndex ASC, startOffset ASC")
    fun getHighlightsForChapter(chapterId: String): Flow<List<HighlightEntity>>

    // Get all highlights for a novel — used by "All Highlights" screen
    @Query("SELECT * FROM highlights WHERE novelId = :novelId ORDER BY chapterNumber ASC, paragraphIndex ASC")
    fun getHighlightsForNovel(novelId: String): Flow<List<HighlightEntity>>

    // Get highlights with notes only (annotations) — useful for export
    @Query("SELECT * FROM highlights WHERE novelId = :novelId AND note IS NOT NULL AND note != '' ORDER BY chapterNumber ASC, paragraphIndex ASC")
    fun getAnnotationsForNovel(novelId: String): Flow<List<HighlightEntity>>

    // Total highlight count for a novel
    @Query("SELECT COUNT(*) FROM highlights WHERE novelId = :novelId")
    fun getHighlightCount(novelId: String): Flow<Int>

    // Insert a new highlight
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertHighlight(highlight: HighlightEntity): Long

    // Update the note (annotation) on an existing highlight
    @Query("UPDATE highlights SET note = :note, updatedAt = :updatedAt WHERE id = :highlightId")
    suspend fun updateNote(highlightId: Long, note: String?, updatedAt: Long = System.currentTimeMillis())

    // Change highlight color
    @Query("UPDATE highlights SET color = :color, updatedAt = :updatedAt WHERE id = :highlightId")
    suspend fun updateColor(highlightId: Long, color: String, updatedAt: Long = System.currentTimeMillis())

    // Delete a single highlight
    @Query("DELETE FROM highlights WHERE id = :highlightId")
    suspend fun deleteHighlight(highlightId: Long)

    // Delete all highlights for a novel (when removing from library)
    @Query("DELETE FROM highlights WHERE novelId = :novelId")
    suspend fun deleteHighlightsForNovel(novelId: String)

    // Backup/restore
    @Query("SELECT * FROM highlights")
    suspend fun getAllHighlightsOnce(): List<HighlightEntity>

    // Phase 7: annotation export
    @Query("SELECT * FROM highlights WHERE novelId = :novelId ORDER BY chapterNumber, paragraphIndex, startOffset")
    suspend fun getHighlightsForNovelOnce(novelId: String): List<HighlightEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertHighlightReplace(highlight: HighlightEntity)

    // Every highlight across the library, newest first, for the highlights screen and the daily card.
    @Query("""
        SELECT h.*, n.title AS novelTitle, n.author AS novelAuthor, c.url AS chapterUrl FROM highlights h
        JOIN novels n ON n.id = h.novelId
        LEFT JOIN chapters c ON c.id = h.chapterId
        ORDER BY h.createdAt DESC
    """)
    fun getAllHighlightsWithBook(): Flow<List<HighlightWithBook>>
}
// ─────────────────────────────────────────────────────────────────
// Phase 6: collections + updates feed
// ─────────────────────────────────────────────────────────────────

@Dao
interface CategoryDao {

    @Query("SELECT * FROM categories ORDER BY name COLLATE NOCASE ASC")
    fun getAllCategories(): Flow<List<CategoryEntity>>

    @Insert
    suspend fun insertCategory(category: CategoryEntity): Long

    @Query("DELETE FROM categories WHERE id = :categoryId")
    suspend fun deleteCategory(categoryId: Long)

    @Query("DELETE FROM novel_categories WHERE categoryId = :categoryId")
    suspend fun clearCategoryAssignments(categoryId: Long)

    // All novel↔category links as one observable list — the ViewModel
    // folds it into a Map<novelId, Set<categoryId>> for filtering.
    @Query("SELECT * FROM novel_categories")
    fun getAllCrossRefs(): Flow<List<NovelCategoryCrossRef>>

    @Query("SELECT categoryId FROM novel_categories WHERE novelId = :novelId")
    suspend fun getCategoryIdsForNovel(novelId: String): List<Long>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertCrossRefs(refs: List<NovelCategoryCrossRef>)

    @Query("DELETE FROM novel_categories WHERE novelId = :novelId AND categoryId = :categoryId")
    suspend fun deleteCrossRef(novelId: String, categoryId: Long)

    @Query("SELECT * FROM categories")
    suspend fun getAllCategoriesOnce(): List<CategoryEntity>

    @Query("SELECT * FROM novel_categories")
    suspend fun getAllCrossRefsOnce(): List<NovelCategoryCrossRef>

    @Query("DELETE FROM novel_categories WHERE novelId = :novelId")
    suspend fun clearNovelCategories(novelId: String)

    @Query("UPDATE categories SET hidden = :hidden WHERE id = :id")
    suspend fun setHidden(id: Long, hidden: Boolean)

    @Query("SELECT id FROM categories WHERE hidden = 1")
    fun observeHiddenCategoryIds(): Flow<List<Long>>

    /** A title in at least one hidden category counts as hidden. */
    @Query(
        """
        SELECT DISTINCT nc.novelId FROM novel_categories nc
        JOIN categories c ON c.id = nc.categoryId
        WHERE c.hidden = 1
        """
    )
    fun observeNovelIdsInHiddenCategories(): Flow<List<String>>
}

@Dao
interface UpdateErrorDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(error: UpdateErrorEntity)

    @Query("DELETE FROM update_errors WHERE novelId = :novelId")
    suspend fun delete(novelId: String)

    @Query("DELETE FROM update_errors")
    suspend fun deleteAll()

    @Query("SELECT * FROM update_errors ORDER BY failedAt DESC")
    fun observeAll(): Flow<List<UpdateErrorEntity>>

    @Query("SELECT COUNT(*) FROM update_errors")
    fun count(): Flow<Int>
}

@Dao
interface UpdateDao {

    @Query("SELECT * FROM updates ORDER BY foundAt DESC LIMIT 200")
    fun getRecentUpdates(): Flow<List<UpdateEntity>>

    @Insert
    suspend fun insertUpdate(update: UpdateEntity)

    @Query("DELETE FROM updates")
    suspend fun clearAll()

    @Query("DELETE FROM updates WHERE novelId = :novelId")
    suspend fun deleteForNovel(novelId: String)

    @Query("DELETE FROM updates WHERE foundAt < :cutoff")
    suspend fun pruneOlderThan(cutoff: Long)
}

// ─────────────────────────────────────────────────────────────────
// Phase 7: reading history + annotation export
// ─────────────────────────────────────────────────────────────────

/**
 * One reading-history row: a stats event joined with its chapter's
 * title/number. LEFT JOIN because the chapter may have been deleted
 * (novel removed and re-added, etc.) — title/number are then null.
 */
data class HistoryRowData(
    val novelId: String,
    val chapterId: String,
    val chapterTitle: String?,
    val chapterNumber: Int?,
    val wordsRead: Int,
    val readingTimeMs: Long,
    val completedAt: Long
)
/** Formatting and contents of imported books (v21). */
@Dao
interface BookFormattingDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFormatting(rows: List<ChapterFormattingEntity>)

    @Query("SELECT json FROM chapter_formatting WHERE chapterId = :chapterId")
    suspend fun getFormattingJson(chapterId: String): String?

    @Query("DELETE FROM chapter_formatting WHERE novelId = :novelId")
    suspend fun deleteFormattingForNovel(novelId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertToc(rows: List<TocEntryEntity>)

    @Query("SELECT * FROM book_toc WHERE novelId = :novelId ORDER BY position")
    suspend fun getToc(novelId: String): List<TocEntryEntity>

    @Query("DELETE FROM book_toc WHERE novelId = :novelId")
    suspend fun deleteTocForNovel(novelId: String)
}

// ============ Text replacement DAO ============

@Dao
interface TextReplacementDao {

    @Query("SELECT * FROM text_replacements ORDER BY find COLLATE NOCASE ASC")
    fun observeAll(): Flow<List<TextReplacementEntity>>

    @Query("SELECT * FROM text_replacements ORDER BY find COLLATE NOCASE ASC")
    suspend fun getAll(): List<TextReplacementEntity>

    @Insert
    suspend fun insert(rule: TextReplacementEntity): Long

    @Query("UPDATE text_replacements SET novelId = :novelId, find = :find, `replace` = :replace WHERE id = :id")
    suspend fun update(id: Long, novelId: String?, find: String, replace: String)

    @Query("DELETE FROM text_replacements WHERE id = :id")
    suspend fun delete(id: Long)
}

// ============ Vocabulary DAO ============

@Dao
interface VocabularyDao {

    @Query("SELECT * FROM vocabulary ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<VocabularyEntity>>

    @Query("SELECT * FROM vocabulary ORDER BY createdAt DESC")
    suspend fun getAll(): List<VocabularyEntity>

    @Query("SELECT EXISTS(SELECT 1 FROM vocabulary WHERE `key` = :key)")
    suspend fun has(key: String): Boolean

    /** Saving a word twice keeps the first card and its progress. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(word: VocabularyEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(words: List<VocabularyEntity>)

    @Query("UPDATE vocabulary SET box = :box, dueAt = :dueAt WHERE id = :id")
    suspend fun schedule(id: Long, box: Int, dueAt: Long)

    @Query("DELETE FROM vocabulary WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("DELETE FROM vocabulary WHERE `key` = :key")
    suspend fun deleteByKey(key: String)
}

/** A chapter's number and stored text. */
data class ChapterText(val number: Int, val content: String)

// ============ Translation DAO ============

@Dao
interface TranslationDao {

    @Query("SELECT translate FROM novels WHERE id = :novelId")
    suspend fun isTranslateOn(novelId: String): Boolean?

    @Query("SELECT translate FROM novels WHERE id = :novelId")
    fun observeTranslateOn(novelId: String): Flow<Boolean?>

    @Query("SELECT language FROM novels WHERE id = :novelId")
    suspend fun getLanguage(novelId: String): String?

    @Query("UPDATE novels SET translate = :on WHERE id = :novelId")
    suspend fun setTranslate(novelId: String, on: Boolean)

    @Query("SELECT EXISTS(SELECT 1 FROM chapter_originals WHERE chapterId = :chapterId)")
    suspend fun hasOriginal(chapterId: String): Boolean

    @Query("SELECT * FROM chapter_originals WHERE chapterId = :chapterId")
    suspend fun getOriginal(chapterId: String): ChapterOriginalEntity?

    @Query("SELECT * FROM chapter_originals WHERE novelId = :novelId")
    suspend fun getOriginals(novelId: String): List<ChapterOriginalEntity>

    @Query("SELECT * FROM chapter_originals")
    suspend fun getAllOriginals(): List<ChapterOriginalEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveOriginal(original: ChapterOriginalEntity)

    @Query("DELETE FROM chapter_originals WHERE chapterId = :chapterId")
    suspend fun deleteOriginal(chapterId: String)

    @Query("DELETE FROM chapter_originals WHERE novelId = :novelId")
    suspend fun deleteOriginals(novelId: String)

    /** Chapters whose stored text is in place, translated or not; the caller sorts out which are. */
    @Query("SELECT id, content FROM chapters WHERE novelId = :novelId AND content IS NOT NULL ORDER BY number")
    suspend fun getStoredChapterIds(novelId: String): List<StoredChapterRef>

    @Query("SELECT content FROM chapters WHERE id = :chapterId")
    suspend fun getContent(chapterId: String): String?

    @Query("SELECT title FROM chapters WHERE id = :chapterId")
    suspend fun getTitle(chapterId: String): String?

    @Query("UPDATE chapters SET title = :title WHERE id = :chapterId")
    suspend fun setTitle(chapterId: String, title: String)

    /** Stores a chapter's text; one read online becomes downloaded, so its translation is kept. */
    @Query("UPDATE chapters SET content = :content, isDownloaded = 1, downloadedAt = COALESCE(downloadedAt, :now) WHERE id = :chapterId")
    suspend fun setContent(chapterId: String, content: String, now: Long = System.currentTimeMillis())

    @Query("SELECT * FROM glossary_terms WHERE novelId = :novelId ORDER BY source COLLATE NOCASE")
    fun observeGlossary(novelId: String): Flow<List<GlossaryTermEntity>>

    @Query("SELECT * FROM glossary_terms WHERE novelId = :novelId")
    suspend fun getGlossary(novelId: String): List<GlossaryTermEntity>

    @Query("SELECT * FROM glossary_terms")
    suspend fun getAllGlossary(): List<GlossaryTermEntity>

    /** New terms the translator found; one the reader already has is kept as they set it. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addTerms(terms: List<GlossaryTermEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveTerm(term: GlossaryTermEntity): Long

    @Query("DELETE FROM glossary_terms WHERE id = :id")
    suspend fun deleteTerm(id: Long)

    @Query("DELETE FROM glossary_terms WHERE novelId = :novelId")
    suspend fun deleteGlossary(novelId: String)
}

/** A stored chapter's id and text, to tell translated chapters from the rest. */
data class StoredChapterKey(val id: String, val number: Int, val chapterNumber: Double?)

data class StoredChapterRef(val id: String, val content: String)

data class DownloadQueueCounts(
    val queued: Int,
    val downloading: Int,
    val failed: Int
)

/** A queue row held on a browser check, and the novel id whose source serves it (its merge origin, else its own novel). */
data class HeldRow(val chapterId: String, val sourceNovelId: String, val novelId: String, val chapterUrl: String? = null)

@Dao
interface DownloadQueueDao {

    @Query("SELECT * FROM download_queue ORDER BY addedAt, chapterNumber")
    fun observeAll(): Flow<List<DownloadQueueEntity>>

    @Query("SELECT * FROM download_queue WHERE novelId = :novelId ORDER BY addedAt, chapterNumber")
    fun observeForNovel(novelId: String): Flow<List<DownloadQueueEntity>>

    @Query(
        """
        SELECT COALESCE(SUM(status = 'QUEUED' AND (error IS NULL OR error != :hold)), 0) AS queued,
               COALESCE(SUM(status = 'DOWNLOADING'), 0) AS downloading,
               COALESCE(SUM(status = 'FAILED'), 0) AS failed
        FROM download_queue
        """
    )
    fun observeCounts(hold: String): Flow<DownloadQueueCounts>

    /** Lifts the hold on the rows of [chapterIds] held on [hold] (waiting or given up), with fresh attempts. */
    @Query("UPDATE download_queue SET status = 'QUEUED', attempts = 0, error = NULL WHERE chapterId IN (:chapterIds) AND error = :hold AND status != 'DOWNLOADING'")
    suspend fun releaseHeld(chapterIds: List<String>, hold: String): Int

    @Query("SELECT chapterId FROM download_queue")
    suspend fun getQueuedIds(): List<String>

    /** Rows already queued keep their place and attempts: IGNORE, not REPLACE. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(rows: List<DownloadQueueEntity>): List<Long>

    /** The next chapter to fetch; rows that gave up are left alone. */
    @Query("SELECT * FROM download_queue WHERE status = 'QUEUED' ORDER BY addedAt, chapterNumber LIMIT 1")
    suspend fun nextQueued(): DownloadQueueEntity?

    /**
     * The first waiting row whose source (the id prefix before `_`, of the chapter's origin novel when it
     * has one) is not in [busy], or null. Rows carrying [hold] (the browser-check reason) wait for the user
     * and are never returned.
     * One indexed-order query, so lanes never load the whole queue to pick a row.
     */
    @Query(
        """
        SELECT * FROM download_queue
        WHERE status = 'QUEUED' AND (error IS NULL OR error != :hold) AND substr(
            COALESCE((SELECT originNovelId FROM chapters WHERE chapters.id = download_queue.chapterId), novelId), 1,
            instr(COALESCE((SELECT originNovelId FROM chapters WHERE chapters.id = download_queue.chapterId), novelId) || '_', '_') - 1
        ) NOT IN (:busy)
        ORDER BY addedAt, chapterNumber LIMIT 1
        """
    )
    suspend fun nextQueuedExcluding(busy: List<String>, hold: String): DownloadQueueEntity?

    /** Every waiting row in the order the worker takes them. */
    @Query("SELECT * FROM download_queue WHERE status = 'QUEUED' ORDER BY addedAt, chapterNumber")
    suspend fun queuedInOrder(): List<DownloadQueueEntity>

    @Query("SELECT MIN(addedAt) FROM download_queue")
    suspend fun minAddedAt(): Long?

    /** Moves a series in the queue; rows already downloading keep their place. */
    @Query("UPDATE download_queue SET addedAt = :addedAt WHERE novelId = :novelId AND status IN ('QUEUED', 'FAILED')")
    suspend fun setAddedAtForNovel(novelId: String, addedAt: Long)

    /** Retries one failed row. */
    @Query("UPDATE download_queue SET status = 'QUEUED', attempts = 0, error = NULL WHERE chapterId = :chapterId AND status = 'FAILED'")
    suspend fun retryOne(chapterId: String)

    /** Rows the worker could take or is taking; rows held on [hold] wait for the user and do not count. */
    @Query("SELECT COUNT(*) FROM download_queue WHERE (status = 'QUEUED' AND (error IS NULL OR error != :hold)) OR status = 'DOWNLOADING'")
    suspend fun countPending(hold: String): Int

    @Query("UPDATE download_queue SET status = 'DOWNLOADING' WHERE chapterId = :chapterId")
    suspend fun markDownloading(chapterId: String)

    /** A row left DOWNLOADING means the process died mid-fetch; try it again. */
    @Query("UPDATE download_queue SET status = 'QUEUED' WHERE status = 'DOWNLOADING'")
    suspend fun requeueInterrupted()

    @Query("UPDATE download_queue SET status = 'QUEUED', attempts = :attempts, error = :error WHERE chapterId = :chapterId")
    suspend fun markRetry(chapterId: String, attempts: Int, error: String?)

    /** Puts a row back in line without using up an attempt, remembering why it could not be fetched. */
    @Query("UPDATE download_queue SET status = 'QUEUED', error = :error WHERE chapterId = :chapterId")
    suspend fun markHeld(chapterId: String, error: String?)

    /** Rows held on [error] (the browser-check reason), with the novel whose source serves each; waiting or given up. */
    @Query(
        """
        SELECT chapterId, novelId, COALESCE((SELECT originNovelId FROM chapters WHERE chapters.id = download_queue.chapterId), novelId) AS sourceNovelId,
            (SELECT url FROM chapters WHERE chapters.id = download_queue.chapterId) AS chapterUrl
        FROM download_queue WHERE error = :error AND status != 'DOWNLOADING'
        """
    )
    suspend fun heldRows(error: String): List<HeldRow>

    /** [heldRows], live, for the Downloads screen. */
    @Query(
        """
        SELECT chapterId, novelId, COALESCE((SELECT originNovelId FROM chapters WHERE chapters.id = download_queue.chapterId), novelId) AS sourceNovelId,
            (SELECT url FROM chapters WHERE chapters.id = download_queue.chapterId) AS chapterUrl
        FROM download_queue WHERE error = :error AND status != 'DOWNLOADING'
        """
    )
    fun observeHeldRows(error: String): Flow<List<HeldRow>>

    /** Holds every waiting row of source [sourceKey] on [error], so none of them restarts until the user acts. */
    @Query(
        """
        UPDATE download_queue SET error = :error
        WHERE status = 'QUEUED' AND substr(
            COALESCE((SELECT originNovelId FROM chapters WHERE chapters.id = download_queue.chapterId), novelId), 1,
            instr(COALESCE((SELECT originNovelId FROM chapters WHERE chapters.id = download_queue.chapterId), novelId) || '_', '_') - 1
        ) = :sourceKey
        """
    )
    suspend fun holdSource(sourceKey: String, error: String)

    /** Back in line with a fresh set of attempts. */
    @Query("UPDATE download_queue SET status = 'QUEUED', attempts = 0, error = NULL WHERE chapterId IN (:chapterIds)")
    suspend fun requeue(chapterIds: List<String>)

    @Query("UPDATE download_queue SET status = 'FAILED', attempts = :attempts, error = :error WHERE chapterId = :chapterId")
    suspend fun markFailed(chapterId: String, attempts: Int, error: String?)

    @Query("UPDATE download_queue SET status = 'QUEUED', attempts = 0, error = NULL WHERE status = 'FAILED'")
    suspend fun retryFailed()

    @Query("DELETE FROM download_queue WHERE chapterId = :chapterId")
    suspend fun delete(chapterId: String)

    @Query("DELETE FROM download_queue WHERE novelId = :novelId")
    suspend fun deleteForNovel(novelId: String)

    @Query("DELETE FROM download_queue")
    suspend fun deleteAll()
}

@Dao
interface MangaPageDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(pages: List<MangaPageEntity>)

    /** Every page of the book in reading order. */
    @Query("""
        SELECT p.* FROM manga_pages p JOIN chapters c ON c.id = p.chapterId
        WHERE p.novelId = :novelId ORDER BY c.number, p.chapterId, p.pageIndex
    """)
    suspend fun pagesForNovel(novelId: String): List<MangaPageEntity>

    @Query("SELECT * FROM manga_pages WHERE chapterId = :chapterId ORDER BY pageIndex")
    suspend fun pagesForChapter(chapterId: String): List<MangaPageEntity>

    @Query("SELECT DISTINCT chapterId FROM manga_pages")
    suspend fun chapterIdsWithPages(): List<String>

    @Query("DELETE FROM manga_pages WHERE chapterId = :chapterId")
    suspend fun deleteForChapter(chapterId: String)

    @Query("DELETE FROM manga_pages WHERE novelId = :novelId")
    suspend fun deleteForNovel(novelId: String)
}

data class NovelFetchTime(val novelId: String, val fetchedAt: Long)

data class RemoteCoverRow(val source: String, val coverUrl: String?)

@Dao
interface MergeDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMember(member: MergeMemberEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertChapters(chapters: List<MergeChapterEntity>)

    @Query("SELECT * FROM merge_members WHERE entryId = :entryId ORDER BY priority")
    suspend fun getMembers(entryId: String): List<MergeMemberEntity>

    @Query("SELECT * FROM merge_members WHERE entryId = :entryId ORDER BY priority")
    fun observeMembers(entryId: String): Flow<List<MergeMemberEntity>>

    @Query("SELECT * FROM merge_members ORDER BY entryId, priority")
    suspend fun getAllMembers(): List<MergeMemberEntity>

    @Query("SELECT * FROM merge_chapters ORDER BY memberId, position")
    suspend fun getAllChapters(): List<MergeChapterEntity>

    @Query("SELECT * FROM merge_members WHERE memberId = :memberId")
    suspend fun getMember(memberId: String): MergeMemberEntity?

    @Query("SELECT entryId FROM merge_members GROUP BY entryId HAVING COUNT(*) >= 2")
    fun observeMergedEntryIds(): Flow<List<String>>

    @Query("SELECT * FROM merge_chapters WHERE memberId = :memberId ORDER BY position")
    suspend fun getChapters(memberId: String): List<MergeChapterEntity>

    @Query("UPDATE merge_members SET priority = :priority WHERE memberId = :memberId")
    suspend fun setPriority(memberId: String, priority: Int)

    @Query("UPDATE merge_chapters SET pinned = :pinned WHERE memberId = :memberId AND chapterId = :chapterId")
    suspend fun setPinned(memberId: String, chapterId: String, pinned: Boolean)

    @Query("DELETE FROM merge_chapters WHERE memberId = :memberId")
    suspend fun deleteChapters(memberId: String)

    @Query("DELETE FROM merge_members WHERE memberId = :memberId")
    suspend fun deleteMember(memberId: String)

    @Query("DELETE FROM merge_chapters WHERE memberId IN (SELECT memberId FROM merge_members WHERE entryId = :entryId)")
    suspend fun deleteChaptersOfEntry(entryId: String)

    @Query("DELETE FROM merge_members WHERE entryId = :entryId")
    suspend fun deleteMembersOfEntry(entryId: String)

    @Query("UPDATE merge_members SET title = :title, author = :author, coverUrl = :coverUrl, status = :status, lastFetchedAt = :at, lastError = NULL WHERE memberId = :memberId")
    suspend fun markFetched(memberId: String, title: String, author: String, coverUrl: String?, status: String, at: Long)

    @Query("UPDATE merge_members SET lastError = :error WHERE memberId = :memberId")
    suspend fun setError(memberId: String, error: String?)

    @Query("UPDATE novels SET totalChapters = :total, previousTotalChapters = :previous WHERE id = :novelId")
    suspend fun setCounts(novelId: String, total: Int, previous: Int)

    @Query("UPDATE merge_chapters SET pinned = 0 WHERE memberId IN (SELECT memberId FROM merge_members WHERE entryId = :entryId)")
    suspend fun clearPinsOfEntry(entryId: String)

    // ── Rows of a merged entry ─────────────────────────────────────────────

    @Query("SELECT id, number, title, url, isDownloaded, chapterNumber, originNovelId FROM chapters WHERE novelId = :entryId ORDER BY number, id")
    suspend fun getEntryRows(entryId: String): List<EntryChapterRow>

    /** Of [ids], those that hold text or that something of the user's points at; these are never deleted. */
    @Query("""
        SELECT id FROM chapters WHERE id IN (:ids) AND (
            isDownloaded = 1 OR content IS NOT NULL
            OR EXISTS (SELECT 1 FROM bookmarks b WHERE b.chapterId = chapters.id)
            OR EXISTS (SELECT 1 FROM highlights h WHERE h.chapterId = chapters.id)
            OR EXISTS (SELECT 1 FROM reading_stats s WHERE s.chapterId = chapters.id)
            OR EXISTS (SELECT 1 FROM reading_progress p WHERE p.currentChapterId = chapters.id)
        )
    """)
    suspend fun protectedAmong(ids: List<String>): List<String>

    @Query("DELETE FROM chapters WHERE id = :id AND novelId = :novelId")
    suspend fun deleteChapterRow(novelId: String, id: String)

    @Query("DELETE FROM download_queue WHERE chapterId = :id")
    suspend fun deleteQueueRow(id: String)

    @Query("UPDATE chapters SET number = :number WHERE id = :id AND novelId = :novelId AND number <> :number")
    suspend fun setNumber(novelId: String, id: String, number: Int)

    /** Re-ids a row without text: its url, title, declared number and serving member change with it. */
    @Query("UPDATE chapters SET id = :newId, url = :url, title = :title, chapterNumber = :chapterNumber, originNovelId = :origin WHERE id = :old AND novelId = :novelId")
    suspend fun renameChapter(novelId: String, old: String, newId: String, url: String, title: String, chapterNumber: Double?, origin: String?)

    @Query("UPDATE chapters SET isDownloaded = 0, content = NULL, downloadedAt = NULL WHERE id = :id AND novelId = :novelId")
    suspend fun clearChapterText(novelId: String, id: String)

    @Query("UPDATE chapters SET originNovelId = NULL WHERE novelId = :entryId")
    suspend fun clearOrigins(entryId: String)

    @Query("UPDATE chapters SET originNovelId = NULL WHERE id = :id")
    suspend fun clearOrigin(id: String)

    // Every table that stores a chapter id; the one place that list lives (design 4.4).
    @Query("UPDATE bookmarks SET chapterId = :newId, chapterUrl = :url, chapterTitle = :title WHERE chapterId = :old")
    suspend fun repointBookmarks(old: String, newId: String, url: String, title: String)

    @Query("UPDATE highlights SET chapterId = :newId, chapterTitle = :title WHERE chapterId = :old")
    suspend fun repointHighlights(old: String, newId: String, title: String)

    @Query("UPDATE reading_progress SET currentChapterId = :newId WHERE currentChapterId = :old")
    suspend fun repointProgress(old: String, newId: String)

    @Query("UPDATE reading_stats SET chapterId = :newId WHERE chapterId = :old")
    suspend fun repointStats(old: String, newId: String)

    @Query("UPDATE OR REPLACE download_queue SET chapterId = :newId, chapterUrl = :url, chapterTitle = :title WHERE chapterId = :old")
    suspend fun repointQueue(old: String, newId: String, url: String, title: String)

    @Query("UPDATE OR IGNORE chapter_formatting SET chapterId = :newId WHERE chapterId = :old")
    suspend fun repointFormatting(old: String, newId: String)

    @Query("UPDATE OR IGNORE chapter_originals SET chapterId = :newId WHERE chapterId = :old")
    suspend fun repointOriginals(old: String, newId: String)

    @Query("UPDATE OR IGNORE manga_pages SET chapterId = :newId WHERE chapterId = :old")
    suspend fun repointPages(old: String, newId: String)

    @Query("DELETE FROM chapter_originals WHERE chapterId = :id")
    suspend fun deleteOriginal(id: String)

    // After chapters were renumbered: the numbers stored beside a chapter id follow the chapter row.
    @Query("""
        UPDATE bookmarks SET chapterNumber = (SELECT c.number FROM chapters c WHERE c.id = bookmarks.chapterId)
        WHERE novelId = :novelId AND EXISTS (SELECT 1 FROM chapters c WHERE c.id = bookmarks.chapterId AND c.number <> bookmarks.chapterNumber)
    """)
    suspend fun syncBookmarkNumbers(novelId: String)

    @Query("""
        UPDATE highlights SET chapterNumber = (SELECT c.number FROM chapters c WHERE c.id = highlights.chapterId)
        WHERE novelId = :novelId AND EXISTS (SELECT 1 FROM chapters c WHERE c.id = highlights.chapterId AND c.number <> highlights.chapterNumber)
    """)
    suspend fun syncHighlightNumbers(novelId: String)

    @Query("""
        UPDATE download_queue SET chapterNumber = (SELECT c.number FROM chapters c WHERE c.id = download_queue.chapterId)
        WHERE novelId = :novelId AND EXISTS (SELECT 1 FROM chapters c WHERE c.id = download_queue.chapterId AND c.number <> download_queue.chapterNumber)
    """)
    suspend fun syncQueueNumbers(novelId: String)

    // ── Moving rows between a merged entry and one of its members (absorb, split off) ──

    @Query("UPDATE chapters SET novelId = :to, originNovelId = :origin, number = :number WHERE id = :id AND novelId = :from")
    suspend fun moveChapterRow(id: String, from: String, to: String, origin: String?, number: Int)

    @Query("UPDATE bookmarks SET novelId = :to WHERE chapterId IN (:ids)")
    suspend fun moveBookmarksOfChapters(ids: List<String>, to: String)

    @Query("UPDATE highlights SET novelId = :to WHERE chapterId IN (:ids)")
    suspend fun moveHighlightsOfChapters(ids: List<String>, to: String)

    @Query("UPDATE reading_stats SET novelId = :to WHERE chapterId IN (:ids)")
    suspend fun moveStatsOfChapters(ids: List<String>, to: String)

    @Query("UPDATE download_queue SET novelId = :to WHERE chapterId IN (:ids)")
    suspend fun moveQueueOfChapters(ids: List<String>, to: String)

    @Query("UPDATE chapter_formatting SET novelId = :to WHERE chapterId IN (:ids)")
    suspend fun moveFormattingOfChapters(ids: List<String>, to: String)

    @Query("UPDATE chapter_originals SET novelId = :to WHERE chapterId IN (:ids)")
    suspend fun moveOriginalsOfChapters(ids: List<String>, to: String)

    @Query("UPDATE manga_pages SET novelId = :to WHERE chapterId IN (:ids)")
    suspend fun movePagesOfChapters(ids: List<String>, to: String)
}

/** One chapter row of a merged entry, without its text. */
data class EntryChapterRow(
    val id: String,
    val number: Int,
    val title: String,
    val url: String,
    val isDownloaded: Boolean,
    val chapterNumber: Double?,
    val originNovelId: String?
)

/** Recommendation cache and "Not interested" list (v38). */
@Dao
abstract class RecommendationDao {

    @Query("SELECT * FROM recommendations WHERE contentType = :type AND id NOT IN (SELECT id FROM novels) AND id NOT IN (SELECT memberId FROM merge_members) AND id NOT IN (SELECT novelId FROM liked_books) ORDER BY rank")
    protected abstract fun observeUnowned(type: String): Flow<List<RecommendationEntity>>

    @Query("SELECT `key` FROM rec_dismissals")
    protected abstract fun observeDismissedKeys(): Flow<List<String>>

    /** Cached rows for [type] minus library books, merge members and dismissed titles; re-emits when any of them change. */
    fun observe(type: String): Flow<List<RecommendationEntity>> =
        combine(observeUnowned(type), observeDismissedKeys()) { rows, dismissed ->
            val hidden = dismissed.toHashSet()
            rows.filter { "${it.contentType}|${normalizeTitle(it.title)}" !in hidden }
        }

    @Query("DELETE FROM recommendations WHERE contentType = :type")
    protected abstract suspend fun deleteForType(type: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun insertAll(rows: List<RecommendationEntity>)

    /** Swaps a type's rows in one transaction, so a failed insert keeps the previous rows. */
    @Transaction
    open suspend fun replaceForType(type: String, rows: List<RecommendationEntity>) {
        deleteForType(type)
        insertAll(rows)
    }

    @Query("DELETE FROM recommendations")
    abstract suspend fun clearRecommendations()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun dismiss(row: RecDismissalEntity)

    @Query("DELETE FROM rec_dismissals WHERE `key` = :key")
    abstract suspend fun undismiss(key: String)

    @Query("SELECT COUNT(*) FROM rec_dismissals")
    abstract fun observeDismissalCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM rec_dismissals")
    abstract suspend fun dismissalCount(): Int

    @Query("SELECT * FROM rec_dismissals")
    abstract suspend fun getDismissals(): List<RecDismissalEntity>

    @Query("DELETE FROM rec_dismissals")
    abstract suspend fun clearDismissals()

    @Query("SELECT * FROM rec_impressions WHERE `key` = :key")
    protected abstract suspend fun getImpression(key: String): RecImpressionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun putImpression(row: RecImpressionEntity)

    /** Counts a card as shown once per batch; see [Recommender.countImpression]. */
    @Transaction
    open suspend fun recordShown(key: String, batchAt: Long, now: Long) {
        Recommender.countImpression(getImpression(key), key, batchAt, now)?.let { putImpression(it) }
    }

    /** Opened: zero shows for this batch, so re-displaying it is a no-op and a later batch counts from 0. */
    open suspend fun markOpened(key: String, batchAt: Long, now: Long) = putImpression(RecImpressionEntity(key, batchAt, 0, now))

    @Query("DELETE FROM rec_impressions")
    abstract suspend fun clearImpressions()

    @Query("SELECT * FROM rec_impressions")
    abstract suspend fun getImpressions(): List<RecImpressionEntity>

    @Query("DELETE FROM rec_impressions WHERE lastShownAt < :before")
    abstract suspend fun pruneImpressions(before: Long)

    @Query("SELECT genres FROM novels WHERE genres IS NOT NULL AND genres != '' UNION ALL SELECT genres FROM recommendations WHERE genres IS NOT NULL AND genres != ''")
    abstract suspend fun getKnownGenreRows(): List<String>

    @Query("SELECT genres FROM novels WHERE id = :id")
    abstract suspend fun getGenres(id: String): String?

    @Query("UPDATE novels SET genres = :genres WHERE id = :id")
    protected abstract suspend fun overwriteGenres(id: String, genres: String)

    @Query("UPDATE novels SET genres = '' WHERE id = :id AND genres IS NULL")
    protected abstract suspend fun markNoGenres(id: String)

    /** Non-empty genres overwrite; empty ones only mark "fetched, none" when the column is still null. Never wipes. */
    suspend fun setGenres(id: String, genres: List<String>) {
        val joined = genres.map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")
        if (joined.isEmpty()) markNoGenres(id) else overwriteGenres(id, joined)
    }
}

data class CompletedReadRow(val novelId: String, val liked: Boolean, val lastReadAt: Long)

@Dao
interface AudiobookDao {
    /** Imported audiobooks with a saved position, for the Home Continue row. */
    @Query("SELECT * FROM audiobooks WHERE origin = 'imported' AND positionMs > 0")
    fun observeStarted(): Flow<List<AudiobookEntity>>

    @Query("SELECT * FROM audiobooks WHERE origin = 'imported' ORDER BY COALESCE(lastPlayedAt, addedAt) DESC")
    fun observeImported(): Flow<List<AudiobookEntity>>

    @Query("SELECT * FROM audiobooks WHERE id = :id")
    suspend fun get(id: String): AudiobookEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(e: AudiobookEntity)

    @Query("UPDATE audiobooks SET trackUri = :trackUri, positionMs = :positionMs, speed = :speed, lastPlayedAt = :lastPlayedAt WHERE id = :id")
    suspend fun savePosition(id: String, trackUri: String?, positionMs: Long, speed: Float, lastPlayedAt: Long)

    @Query("DELETE FROM audiobooks WHERE id = :id")
    suspend fun delete(id: String)
}

/** After a library row is written: a like given outside the library moves onto it. Call inside a transaction. */
suspend fun AppDatabase.claimOutsideLike(novelId: String) {
    if (likedBookDao().get(novelId) != null) {
        novelDao().setLiked(novelId, true)
        likedBookDao().delete(novelId)
    }
}

/** Liked books that are not in the library (v43). */
@Dao
interface LikedBookDao {
    @Query("SELECT * FROM liked_books")
    suspend fun getAll(): List<LikedBookEntity>

    @Query("SELECT * FROM liked_books WHERE novelId = :id")
    suspend fun get(id: String): LikedBookEntity?

    @Query("SELECT EXISTS(SELECT 1 FROM liked_books WHERE novelId = :id)")
    fun observeExists(id: String): Flow<Boolean>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(row: LikedBookEntity)

    @Query("DELETE FROM liked_books WHERE novelId = :id")
    suspend fun delete(id: String)
}

data class SavedSearchNewCount(val searchId: Long, val n: Int)

@Dao
interface SavedSearchDao {
    @Query("SELECT * FROM saved_searches ORDER BY createdAt DESC, id DESC")
    fun observeAll(): Flow<List<SavedSearchEntity>>

    @Query("SELECT * FROM saved_searches ORDER BY createdAt DESC, id DESC")
    suspend fun getAll(): List<SavedSearchEntity>

    @Query("SELECT * FROM saved_searches WHERE id = :id")
    suspend fun getById(id: Long): SavedSearchEntity?

    @Query("SELECT COUNT(*) FROM saved_searches")
    suspend fun count(): Int

    @Query("SELECT COUNT(*) FROM saved_searches WHERE notify = 1")
    suspend fun countNotify(): Int

    @Query("SELECT COUNT(*) FROM saved_searches WHERE kind = :kind AND LOWER(query) = LOWER(:query) AND IFNULL(contentType, '') = IFNULL(:contentType, '')")
    suspend fun countSame(kind: String, query: String, contentType: String?): Int

    @Query("SELECT * FROM saved_searches WHERE kind = :kind AND LOWER(query) = LOWER(:query) AND IFNULL(contentType, '') = IFNULL(:contentType, '') LIMIT 1")
    suspend fun findSame(kind: String, query: String, contentType: String?): SavedSearchEntity?

    @Query("UPDATE saved_searches SET filtersJson = :filtersJson WHERE id = :id")
    suspend fun setFilters(id: Long, filtersJson: String?)

    @Insert
    suspend fun insert(row: SavedSearchEntity): Long

    @Query("DELETE FROM saved_searches WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("UPDATE saved_searches SET notify = :notify WHERE id = :id")
    suspend fun setNotify(id: Long, notify: Boolean)

    @Query("UPDATE saved_searches SET lastRunAt = :at WHERE id = :id")
    suspend fun setLastRun(id: Long, at: Long)

    @Query("UPDATE saved_searches SET lastViewedAt = :at WHERE id = :id")
    suspend fun setLastViewed(id: Long, at: Long)

    @Query("SELECT itemKey FROM saved_search_seen WHERE searchId = :searchId")
    suspend fun seenKeys(searchId: Long): List<String>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertSeen(rows: List<SavedSearchSeenEntity>)

    @Query("SELECT * FROM saved_search_seen WHERE searchId = :searchId ORDER BY firstSeenAt DESC, title")
    fun observeMatches(searchId: Long): Flow<List<SavedSearchSeenEntity>>

    @Query("SELECT * FROM saved_search_seen WHERE searchId = :searchId")
    suspend fun getSeen(searchId: Long): List<SavedSearchSeenEntity>

    @Query(
        "SELECT s.searchId AS searchId, COUNT(*) AS n FROM saved_search_seen s JOIN saved_searches q ON q.id = s.searchId " +
            "WHERE s.firstSeenAt > IFNULL(q.lastViewedAt, 0) GROUP BY s.searchId"
    )
    fun observeNewCounts(): Flow<List<SavedSearchNewCount>>

    @Query(
        "DELETE FROM saved_search_seen WHERE searchId = :searchId AND itemKey NOT IN " +
            "(SELECT itemKey FROM saved_search_seen WHERE searchId = :searchId ORDER BY firstSeenAt DESC LIMIT :keep)"
    )
    suspend fun prune(searchId: Long, keep: Int)

    @Query("UPDATE saved_searches SET seededSources = :sources WHERE id = :id")
    suspend fun setSeeded(id: Long, sources: String?)

    @Transaction
    suspend fun storeRun(searchId: Long, rows: List<SavedSearchSeenEntity>, at: Long, keep: Int, seeded: String?) {
        insertSeen(rows)
        setLastRun(searchId, at)
        setSeeded(searchId, seeded)
        prune(searchId, keep)
    }
}
