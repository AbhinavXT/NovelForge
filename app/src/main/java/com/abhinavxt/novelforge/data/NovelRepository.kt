package com.abhinavxt.novelforge.data

import com.abhinavxt.novelforge.data.ai.AssistantContext
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.ContentType
import com.abhinavxt.novelforge.data.database.NovelLibraryCounts
import androidx.room.withTransaction
import com.abhinavxt.novelforge.data.database.BookmarkEntity
import com.abhinavxt.novelforge.data.database.VocabularyEntity
import com.abhinavxt.novelforge.data.database.ChapterEntity
import com.abhinavxt.novelforge.data.database.HighlightEntity
import com.abhinavxt.novelforge.util.ParagraphSplitter
import com.abhinavxt.novelforge.data.database.NovelEntity
import com.abhinavxt.novelforge.data.database.LikedBookEntity
import com.abhinavxt.novelforge.data.database.claimOutsideLike
import com.abhinavxt.novelforge.data.sync.BookIdentity
import com.abhinavxt.novelforge.data.database.ReadingProgressEntity
import com.abhinavxt.novelforge.data.database.ReaderSettingsEntity
import com.abhinavxt.novelforge.data.database.CategoryEntity
import com.abhinavxt.novelforge.data.database.ChapterListItem
import com.abhinavxt.novelforge.data.database.HistoryRowData
import com.abhinavxt.novelforge.data.database.NovelCategoryCrossRef
import com.abhinavxt.novelforge.data.database.UpdateEntity
import com.abhinavxt.novelforge.data.database.MergeChapterEntity
import com.abhinavxt.novelforge.data.database.MergeMemberEntity
import com.abhinavxt.novelforge.data.database.HighlightWithBook
import com.abhinavxt.novelforge.data.database.ReadingStatus
import com.abhinavxt.novelforge.data.model.BookLook
import com.abhinavxt.novelforge.data.model.Chapter
import com.abhinavxt.novelforge.data.model.Novel
import com.abhinavxt.novelforge.data.model.NovelPreview
import com.abhinavxt.novelforge.data.model.ReaderSettings
import com.abhinavxt.novelforge.data.model.ReaderTheme
import com.abhinavxt.novelforge.data.model.ReaderFont
import com.abhinavxt.novelforge.data.model.ReadingMode
import com.abhinavxt.novelforge.data.model.PageTransition
import com.abhinavxt.novelforge.data.source.Source
import com.abhinavxt.novelforge.data.source.SourceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.Flow
import com.abhinavxt.novelforge.data.database.UpdateErrorEntity
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flatMapLatest
import com.abhinavxt.novelforge.ui.screens.NovelDownloadInfo
import com.abhinavxt.novelforge.util.Logger
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * [onProgressSaved] is an optional callback fired after every
 * saveReadingProgress(). The widget subsystem wires this up to refresh
 * the continue-reading widget cache. It's a plain lambda (not a DI thing)
 * to keep the repository free of Android/widget dependencies. Null in
 * tests; the Application sets a real callback at construction time.
 */
class NovelRepository(
    private val database: AppDatabase,
    private val onProgressSaved: (suspend (novelId: String) -> Unit)? = null,
    /**
     * Brings an archived imported book's text back from its file; true when
     * it did. A lambda for the same reason as [onProgressSaved]: the archive
     * needs a Context and a file parser, and the repository stays free of
     * both. Null in tests.
     */
    private val restoreArchived: (suspend (novelId: String) -> Boolean)? = null,
    /** Imported books' formatting and contents. Null in tests. */
    private val formatting: com.abhinavxt.novelforge.data.epub.BookFormattingStore? = null,
    /** Bytes of a comic's page files on disk. Null in tests. */
    private val mangaBytes: ((novelId: String) -> Long)? = null
) {

    private val novelDao = database.novelDao()
    private val recommendationDao = database.recommendationDao()
    private val likedBookDao = database.likedBookDao()
    private val chapterDao = database.chapterDao()
    private val progressDao = database.readingProgressDao()
    private val settingsDao = database.readerSettingsDao()
    private val bookmarkDao = database.bookmarkDao()
    private val highlightDao = database.highlightDao()
    private val categoryDao = database.categoryDao()
    private val updateDao = database.updateDao()
    private val readingStatDao = database.readingStatDao()
    private val codexDao = database.codexDao()
    private val vocabularyDao = database.vocabularyDao()
    private val mergeDao = database.mergeDao()
    /** Operations of merged entries (sources sheet, merge flow). */
    val mergeRepository by lazy { com.abhinavxt.novelforge.data.merge.MergeRepository(database, this) }

    /** Id prefixes of every novel and merge member; names the sources the library came from. */
    suspend fun getNovelIdPrefixes(): List<String> = novelDao.getIdPrefixes()

    // ============ NETWORK OPERATIONS ============

    suspend fun searchNovels(query: String, source: Source = SourceManager.requireDefaultSource()): List<NovelPreview> {
        return source.search(query)
    }

    suspend fun getPopularNovels(page: Int = 1, source: Source = SourceManager.requireDefaultSource()): List<NovelPreview> {
        return source.getPopular(page)
    }

    suspend fun fetchNovelDetails(novelId: String, novelUrl: String): Novel? {
        val source = SourceManager.getSourceFromNovelId(novelId) ?: return null
        return source.getNovelDetails(novelUrl)?.also { saveGenres(it) }
    }

    /** Stores a fetched book's genres on its library row, if it has one; empty never wipes stored genres. */
    private suspend fun saveGenres(novel: Novel) {
        if (novelDao.getNovelById(novel.id) != null) recommendationDao.setGenres(novel.id, novel.genres)
    }

    /** [originNovelId] is the member novel serving the chapter in a merged entry; null uses [novelId]'s source. */
    suspend fun fetchChapterContent(novelId: String, chapterUrl: String, originNovelId: String? = null): String? {
        val source = SourceManager.getSourceFromNovelId(originNovelId ?: novelId) ?: return null
        return source.getChapterContent(chapterUrl)
    }

    /** The novel whose source serves [chapterId]: its merge origin, else [novelId]. */
    suspend fun sourceIdFor(novelId: String, chapterId: String): String =
        chapterDao.getOriginNovelId(chapterId) ?: novelId

    /** Fetches a chapter's text from the source that serves it (the merge origin when it has one). */
    suspend fun fetchChapterText(novelId: String, chapterId: String, chapterUrl: String): String? =
        fetchChapterContent(novelId, chapterUrl, chapterDao.getOriginNovelId(chapterId))

    // ============ LIBRARY OPERATIONS ============

    fun getLibraryNovels(): Flow<List<Novel>> {
        return novelDao.getAllNovels().map { entities ->
            entities.map { entity -> entity.toDomainModel() }
        }
    }

    /** Adds new chapters and refreshes listing fields of known ones; a REPLACE would wipe their download state. */
    private suspend fun upsertChapterListing(chapters: List<ChapterEntity>) {
        // fetchedAt is stamped on new rows only: the insert ignores rows that exist, and the update below never touches it.
        val now = System.currentTimeMillis()
        chapterDao.insertChaptersIfAbsent(chapters.map { if (it.fetchedAt == null) it.copy(fetchedAt = now) else it })
        chapters.forEach { chapterDao.updateChapterListing(it.id, it.number, it.title, it.url, it.chapterNumber, it.uploadDate) }
        // A refresh can renumber chapters; keep the stored position pointing at the same chapter.
        chapters.map { it.novelId }.distinct().forEach { progressDao.resyncChapterNumber(it) }
    }

    /** A book of its own, or a source that is part of a merged entry (docs/state/M17_MERGE.md 4.9). */
    suspend fun isInLibrary(novelId: String): Boolean {
        return novelDao.isNovelInLibrary(novelId) || mergeDao.getMember(novelId) != null
    }

    /** Ids of every source that is a member of a merged entry (live), for Browse/Search labels. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun observeMergedMemberIds(): Flow<Set<String>> = mergeDao.observeMergedEntryIds().flatMapLatest { entries ->
        if (entries.isEmpty()) kotlinx.coroutines.flow.flowOf(emptySet())
        else kotlinx.coroutines.flow.combine(entries.map { mergeDao.observeMembers(it) }) { lists ->
            lists.flatMap { l -> l.map { it.memberId } }.toSet()
        }
    }

    /** Ids of merged entries (live), for the library. */
    fun observeMergedEntryIds(): Flow<Set<String>> = mergeDao.observeMergedEntryIds().map { it.toSet() }

    /** Members of [entryId] in priority order (live). */
    fun observeMergeMembers(entryId: String): Flow<List<com.abhinavxt.novelforge.data.database.MergeMemberEntity>> =
        mergeDao.observeMembers(entryId)

    /** A source that lists a chapter, for the "Read from..." choice. */
    data class ReadFromOption(val memberId: String, val label: String, val chapterId: String, val serving: Boolean, val pinned: Boolean, val servingDownloaded: Boolean = false)

    /** Display name of a merge member: its source's name, else its stored title. */
    fun mergeMemberLabel(memberId: String, fallback: String): String =
        SourceManager.getSourceFromNovelId(memberId)?.name ?: fallback

    /**
     * Live map of chapter id to source name for the rows of merged entry [entryId] that a non-primary source
     * serves. Empty for a book that is not merged.
     */
    fun observeChapterSources(entryId: String): Flow<Map<String, String>> =
        kotlinx.coroutines.flow.combine(chapterDao.getChaptersForNovel(entryId), mergeDao.observeMembers(entryId)) { _, members ->
            if (members.size < 2) emptyMap()
            else {
                val labels = members.associate { it.memberId to mergeMemberLabel(it.memberId, it.title) }
                mergeDao.getEntryRows(entryId).mapNotNull { c -> c.originNovelId?.let { o -> labels[o]?.let { c.id to it } } }.toMap()
            }
        }

    /** The sources of merged entry [entryId] that list the same chapter as [chapterId]; the caller offers a choice when there are two or more. */
    suspend fun readFromOptions(entryId: String, chapterId: String): List<ReadFromOption> {
        val row = chapterDao.getChapterById(chapterId) ?: return emptyList()
        val key = com.abhinavxt.novelforge.data.merge.MergeBuilder.chapterKey(row.chapterNumber, row.title) ?: return emptyList()
        val serving = row.originNovelId ?: entryId
        return mergeDao.getMembers(entryId).mapNotNull { m ->
            val c = mergeDao.getChapters(m.memberId).firstOrNull {
                com.abhinavxt.novelforge.data.merge.MergeBuilder.chapterKey(it.numberDecimal, it.title) == key
            } ?: return@mapNotNull null
            ReadFromOption(m.memberId, mergeMemberLabel(m.memberId, m.title), c.chapterId, m.memberId == serving, c.pinned, row.isDownloaded)
        }
    }

    /** The merge membership of [novelId] (it is a source of a merged book, or the book itself), or null. */
    suspend fun mergeMemberOf(novelId: String) = mergeDao.getMember(novelId)

    /** Title of a library book by id, for messages. */
    suspend fun mergeEntryTitle(entryId: String): String? = novelDao.getNovelById(entryId)?.title

    /** True when [novelId] is a merged entry (two or more sources). Its chapter list is not any one source's. */
    suspend fun isMergedEntry(novelId: String): Boolean = mergeDao.getMembers(novelId).size >= 2

    /**
     * Refreshes every source of a merged entry and rebuilds its list (never replaces it with one source's).
     * [fetch] loads one source's details by novel id.
     */
    suspend fun refreshMergedEntry(
        novelId: String,
        fetch: suspend (memberId: String) -> Novel? = { id ->
            fetchNovelDetails(id, SourceManager.constructNovelUrl(id))
        },
    ): com.abhinavxt.novelforge.data.merge.RefreshOutcome {
        val genresById = java.util.concurrent.ConcurrentHashMap<String, List<String>>()
        val outcome = mergeRepository.refreshEntry(novelId) { id -> fetch(id)?.also { genresById[id] = it.genres } }
        // Union in member order (primary first); setGenres never wipes when nothing came back.
        val union = mergeDao.getMembers(novelId).flatMap { genresById[it.memberId].orEmpty() }
            .map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        recommendationDao.setGenres(novelId, union)
        return outcome
    }

    /**
     * True when [novel] is a merged entry, whose rows already exist and whose list is the merged one: nothing may be
     * written from a Novel in hand (the detail screen shows the stored merged list). Only listings fetched from a
     * source by MergeRepository.refreshEntry reach the merge. Throws for a non-entry member: it can't be added alone.
     */
    private suspend fun isMergedEntryGuard(novel: Novel): Boolean {
        val member = mergeDao.getMember(novel.id) ?: return false
        if (member.entryId != novel.id) {
            val title = novelDao.getNovelById(member.entryId)?.title ?: "another book"
            throw UserFacingException("Already part of \"$title\"")
        }
        return mergeDao.getMembers(novel.id).size >= 2
    }

    fun isInLibraryFlow(novelId: String): Flow<Boolean> {
        return novelDao.isNovelInLibraryFlow(novelId)
    }

    /** Returns true when [novel] was written (a merged entry is left alone: false). */
    suspend fun addToLibrary(novel: Novel): Boolean {
        // A merged entry is already in the library with its rows; nothing is written from a Novel in hand.
        if (isMergedEntryGuard(novel)) return false
        database.withTransaction {
            // REPLACE would reset what a domain Novel cannot carry. MANGA wins:
            // a comic never downgrades, and a source may upgrade a row to MANGA.
            val existing = novelDao.getNovelById(novel.id)
            val novelEntity = novel.toEntity().let {
                if (existing == null) it
                else it.copy(
                    contentType = if (it.contentType == ContentType.MANGA) ContentType.MANGA else existing.contentType,
                    readerMode = existing.readerMode,
                    customCover = existing.customCover,
                    liked = existing.liked,
                    rating = existing.rating,
                    genres = existing.genres,
                    // A Novel read back from the database shows the custom cover as its coverUrl; keep the source's.
                    coverUrl = if (existing.customCover != null && it.coverUrl == existing.customCover) existing.coverUrl else it.coverUrl
                )
            }
            novelDao.insertNovel(novelEntity)
            claimOutsideLike(novel.id)
            recommendationDao.setGenres(novel.id, novel.genres)

            val chapterEntities = novel.chapters.map { chapter ->
                ChapterEntity(
                    id = chapter.id,
                    novelId = novel.id,
                    number = chapter.number,
                    title = chapter.title,
                    url = chapter.url,
                    chapterNumber = chapter.chapterNumber,
                    uploadDate = chapter.uploadDate
                )
            }
            upsertChapterListing(chapterEntities)
        }
        return true
    }

    /**
     * Every file URI the library already holds a book for. The library-folder
     * scan subtracts this from what it finds on disk.
     */
    suspend fun getImportedSourceUris(): Set<String> =
        novelDao.getImportedSourceUris().toSet()

    /** The file a book was imported from, or null if it did not come from one. */
    suspend fun getSourceUri(novelId: String): String? =
        novelDao.getSourceUri(novelId)

    suspend fun isSourceUriInUse(uri: String): Boolean =
        novelDao.isSourceUriInUse(uri)

    /** How an imported chapter looked in its EPUB; null for online chapters and plain books. */
    /** Null for a translated chapter: the book's italics and footnotes point into the original words. */
    suspend fun getChapterFormatting(chapterId: String): com.abhinavxt.novelforge.data.epub.ChapterFormatting? {
        val original = database.translationDao().getOriginal(chapterId)
        if (original != null && chapterDao.getChapterById(chapterId)?.content?.hashCode() == original.translatedHash) return null
        return formatting?.getFormatting(chapterId)
    }

    suspend fun getAllGlossaryForBackup() = database.translationDao().getAllGlossary()

    suspend fun getAllChapterOriginalsForBackup() = database.translationDao().getAllOriginals()

    suspend fun restoreTranslationData(
        terms: List<com.abhinavxt.novelforge.data.database.GlossaryTermEntity>,
        originals: List<com.abhinavxt.novelforge.data.database.ChapterOriginalEntity>
    ) {
        val dao = database.translationDao()
        dao.addTerms(terms)
        originals.forEach { dao.saveOriginal(it) }
    }

    /** An imported book's own table of contents; empty when it has none. */
    suspend fun getBookToc(novelId: String): List<com.abhinavxt.novelforge.data.epub.TocEntry> =
        formatting?.getToc(novelId).orEmpty()

    /** Where a book's pictures are stored. */
    fun bookImagesDir(novelId: String): java.io.File? = formatting?.imagesDir(novelId)

    suspend fun removeFromLibrary(novelId: String) {
        removeRowsFromLibrary(novelId)
        cleanupAfterRemoval(novelId)
    }

    /** The database part of a removal; safe inside a larger transaction (a rollback undoes it fully). */
    suspend fun removeRowsFromLibrary(novelId: String, keepLike: Boolean = true) {
        database.withTransaction {
            // A like survives leaving the library.
            novelDao.getNovelById(novelId)?.takeIf { it.liked && keepLike && !BookIdentity.isImported(it) }?.let {
                likedBookDao.put(LikedBookEntity(it.id, SourceManager.getSourceFromNovelId(it.id)?.id ?: "", it.title, it.author,
                    it.coverUrl, it.contentType, it.genres, System.currentTimeMillis()))
            }
            novelDao.deleteNovelById(novelId)
            chapterDao.deleteChaptersForNovel(novelId)
            progressDao.deleteProgress(novelId)
            bookmarkDao.deleteBookmarksForNovel(novelId)
            highlightDao.deleteHighlightsForNovel(novelId)  // Clean up highlights too
            categoryDao.clearNovelCategories(novelId)       // Phase 6: category links
            updateDao.deleteForNovel(novelId)               // Phase 6: updates feed rows
            database.translationDao().deleteOriginals(novelId)
            database.translationDao().deleteGlossary(novelId)
            database.mangaPageDao().deleteForNovel(novelId) // no FK on manga_pages
            database.downloadQueueDao().deleteForNovel(novelId) // a queued chapter must not refetch a removed book
            database.updateErrorDao().delete(novelId)
            // Merged entry (v37): its members and their listings live and die with it. No-op for ordinary books.
            database.mergeDao().deleteChaptersOfEntry(novelId)
            database.mergeDao().deleteMembersOfEntry(novelId)
        }
    }

    /** What a removal does outside the database: formatting files and the widget hook. */
    suspend fun cleanupAfterRemoval(novelId: String) {
        formatting?.clearAll(novelId)
        // Widget hook — if the removed novel was the widget's novel, the
        // callback will clear the widget. If not, it re-picks the most
        // recent progress. Either way, widget stays consistent.
        try {
            onProgressSaved?.invoke(novelId)
        } catch (e: Exception) {
            Logger.e("NovelRepository", "widget hook (remove) failed", e)
        }
    }

    // ============ CUSTOM COVER ============

    /**
     * Stores [source] (copied) in [coversDir] under a fresh name and points the novel at it; the previous
     * custom file is deleted after the row is updated. Returns the new path, or null if the novel is gone.
     */
    suspend fun setCustomCover(novelId: String, source: java.io.File, ext: String, coversDir: java.io.File): String? =
        withContext(Dispatchers.IO) {
            source.inputStream().use { setCustomCover(novelId, it, ext, coversDir) }
        }

    suspend fun setCustomCover(novelId: String, source: java.io.InputStream, ext: String, coversDir: java.io.File): String? =
        withContext(Dispatchers.IO) {
            val old = novelDao.getCustomCover(novelId)
            if (!novelDao.isNovelInLibrary(novelId)) return@withContext null
            coversDir.mkdirs()
            val target = java.io.File(coversDir, customCoverName(novelId, System.currentTimeMillis(), ext))
            try {
                target.outputStream().use { out -> source.copyTo(out) }
            } catch (e: Exception) {
                target.delete()
                throw e
            }
            novelDao.setCustomCover(novelId, target.absolutePath)
            if (old != null && old != target.absolutePath) CustomCovers.deleteOwned(old, coversDir)
            target.absolutePath
        }

    suspend fun clearCustomCover(novelId: String) = withContext(Dispatchers.IO) {
        val old = novelDao.getCustomCover(novelId)
        novelDao.setCustomCover(novelId, null)
        CustomCovers.deleteOwned(old)
    }

    suspend fun getCustomCover(novelId: String): String? = novelDao.getCustomCover(novelId)

    /** The book's own cover path, live; null while it has none. */
    fun observeCustomCover(novelId: String): Flow<String?> = novelDao.observeCustomCover(novelId)

    /** "NOVEL" or "MANGA"; a book with no row takes its source's type. */
    suspend fun getContentType(novelId: String): String =
        com.abhinavxt.novelforge.data.manga.contentTypeFor(novelId, novelDao.getNovelById(novelId)?.contentType)

    /** Title and own manga reader mode name (null = follow the app default) of a book. */
    suspend fun getMangaBookInfo(novelId: String): Pair<String, String?>? =
        novelDao.getNovelById(novelId)?.let { it.title to it.readerMode }

    /** Saves a book's own manga reader mode (a MangaReaderMode name; null = follow the app default). */
    suspend fun setMangaReaderMode(novelId: String, mode: String?) = novelDao.setReaderMode(novelId, mode)

    /** Every page of a manga book in reading order. */
    suspend fun getMangaPages(novelId: String): List<com.abhinavxt.novelforge.data.database.MangaPageEntity> =
        database.mangaPageDao().pagesForNovel(novelId)

    /** Pages of one chapter in reading order (remote manga reads a chapter at a time). */
    suspend fun getMangaChapterPages(chapterId: String): List<com.abhinavxt.novelforge.data.database.MangaPageEntity> =
        database.mangaPageDao().pagesForChapter(chapterId)

    suspend fun getNovelById(novelId: String): Novel? {
        val entity = novelDao.getNovelById(novelId) ?: return null
        return entity.toDomainModel()
    }

    // ============ CHAPTER OPERATIONS ============

    fun getChapters(novelId: String): Flow<List<Chapter>> {
        return chapterDao.getChaptersForNovel(novelId).map { entities ->
            entities.map { it.toDomainModel() }
        }
    }

    /**
     * One-shot chapter fetch — used by the widget's rebuild path, which
     * runs in a short-lived coroutine and doesn't want to collect a flow.
     */
    suspend fun getChaptersOnce(novelId: String): List<Chapter> {
        return chapterDao.getChaptersForNovelOnce(novelId).map { it.toDomainModel() }
    }

    /**
     * Downloaded text is saved onto a chapter's row, so a download for a
     * chapter with no row saves nothing. This gives the book and every
     * chapter in [novel] a row first: a book not yet in the library is
     * added to it, and a library book gains rows for chapters the source
     * published since. Returns true if the book was added to the library.
     */
    suspend fun prepareForDownload(novel: Novel): Boolean {
        if (isMergedEntryGuard(novel)) return false
        if (!novelDao.isNovelInLibrary(novel.id)) {
            addToLibrary(novel)
            return true
        }
        val now = System.currentTimeMillis()
        chapterDao.insertChaptersIfAbsent(novel.chapters.map { chapter ->
            ChapterEntity(
                id = chapter.id,
                novelId = novel.id,
                number = chapter.number,
                title = chapter.title,
                url = chapter.url,
                fetchedAt = now,
                chapterNumber = chapter.chapterNumber,
                uploadDate = chapter.uploadDate
            )
        })
        return false
    }

    /** A library book and its chapter list as stored, for when the source can't be reached. */
    suspend fun getSavedNovelWithChapters(novelId: String): Novel? =
        getNovelById(novelId)?.copy(chapters = getChaptersOnce(novelId))

    suspend fun downloadChapter(novelId: String, chapterId: String, chapterUrl: String): Boolean {
        return try {
            val content = fetchChapterText(novelId, chapterId, chapterUrl)
            if (content != null) {
                chapterDao.markChapterDownloaded(
                    chapterId = chapterId,
                    content = content,
                    downloadedAt = System.currentTimeMillis()
                )
                true
            } else {
                false
            }
        } catch (e: Exception) {
            Logger.e("Error", e)
            false
        }
    }

    // ============ READING PROGRESS OPERATIONS ============

    fun getReadingProgressFlow(novelId: String): Flow<ReadingProgressEntity?> {
        return progressDao.getProgressFlow(novelId)
    }

    suspend fun saveReadingProgress(
        novelId: String,
        chapterId: String,
        chapterNumber: Int,
        paragraphIndex: Int = 0,
        pageOffset: Float = 0f,
        // False for a move that must not count as another chapter read (manga strip scrolled back across a divider).
        countRead: Boolean = true
    ) {
        val existing = progressDao.getProgress(novelId)

        val chaptersRead = if (existing != null) {
            if (existing.currentChapterId != chapterId && countRead) {
                existing.chaptersRead + 1
            } else {
                existing.chaptersRead
            }
        } else {
            1
        }

        progressDao.saveProgress(
            ReadingProgressEntity(
                novelId = novelId,
                currentChapterId = chapterId,
                currentChapterNumber = chapterNumber,
                paragraphIndex = paragraphIndex,
                chaptersRead = chaptersRead,
                lastReadAt = System.currentTimeMillis(),
                pageOffset = pageOffset
            )
        )
        novelDao.markReading(novelId)

        // Widget hook — refresh the continue-reading widget cache.
        // Wrapped in try/catch so widget failures never break chapter
        // reading (the most critical user flow in the app).
        try {
            onProgressSaved?.invoke(novelId)
        } catch (e: Exception) {
            Logger.e("NovelRepository", "widget hook (save) failed", e)
        }
    }

    /**
     * Moves the saved position to the start of a chapter for "mark read / unread". Unlike
     * [saveReadingProgress] it leaves lastReadAt, chaptersRead and the shelf status alone, so marking
     * does not revive a Completed or On-hold book or bring back a History row the user removed.
     * A book with no saved position gets a row with lastReadAt 0.
     */
    suspend fun movePointerOnly(novelId: String, chapterId: String, chapterNumber: Int) {
        val existing = progressDao.getProgress(novelId)
        progressDao.saveProgress(
            (existing ?: ReadingProgressEntity(novelId = novelId, currentChapterId = chapterId, lastReadAt = 0L))
                .copy(
                    currentChapterId = chapterId,
                    currentChapterNumber = chapterNumber,
                    paragraphIndex = 0,
                    pageOffset = 0f
                )
        )
        try {
            onProgressSaved?.invoke(novelId)
        } catch (e: Exception) {
            Logger.e("NovelRepository", "widget hook (move) failed", e)
        }
    }

    /** Liked on its library row, or liked while outside the library. */
    fun observeLiked(novelId: String): Flow<Boolean> =
        kotlinx.coroutines.flow.combine(novelDao.observeLiked(novelId), likedBookDao.observeExists(novelId)) { row, outside -> row == true || outside }
            .distinctUntilChanged()

    /** Likes or unlikes a book that is not in the library, without adding it. */
    suspend fun toggleLikedOutside(novel: Novel) {
        database.withTransaction {
            if (likedBookDao.get(novel.id) != null) likedBookDao.delete(novel.id)
            else likedBookDao.put(LikedBookEntity(
                novel.id, SourceManager.getSourceFromNovelId(novel.id)?.id ?: novel.source, novel.title, novel.author,
                novel.coverUrl, novel.contentType, novel.genres.joinToString("\n").ifEmpty { null }, System.currentTimeMillis()
            ))
        }
    }

    /** Likes a recommendation card's book without adding it to the library. */
    suspend fun likeOutside(row: LikedBookEntity) = likedBookDao.put(row)


    suspend fun getLikedBooksForBackup(): List<LikedBookEntity> = likedBookDao.getAll()

    /** Restore: a liked book already in the library is liked there instead. */
    suspend fun restoreLikedBook(row: LikedBookEntity) {
        database.withTransaction {
            if (novelDao.isNovelInLibrary(row.novelId)) novelDao.setLiked(row.novelId, true) else likedBookDao.put(row)
        }
    }

    /** Called inside a transaction after a library row is written: a like given outside the library moves onto it. */
    private suspend fun claimOutsideLike(novelId: String) = database.claimOutsideLike(novelId)

    /** Flips the combined state shown by [observeLiked]; a leftover outside row must not keep the heart lit. */
    suspend fun toggleLiked(novelId: String) {
        database.withTransaction {
            val lit = novelDao.getNovelById(novelId)?.liked == true || likedBookDao.get(novelId) != null
            novelDao.setLiked(novelId, !lit)
            likedBookDao.delete(novelId)
        }
    }

    fun observeRating(novelId: String): Flow<Int> = novelDao.observeRating(novelId).map { it ?: 0 }

    suspend fun toggleRating(novelId: String, stars: Int) { if (stars in 1..5) novelDao.toggleRating(novelId, stars) }

    /** Stars 1..5; anything else clears the rating. */
    suspend fun setRating(novelId: String, rating: Int) = novelDao.setRating(novelId, if (rating in 1..5) rating else 0)

    /**
     * Marks the whole title read: the position goes to the last chapter (stored order) and the shelf
     * status becomes Completed (the library counts Completed as fully read). Keeps lastReadAt.
     */
    suspend fun markAllRead(novelId: String) {
        val last = chapterDao.getChaptersForNovelOnce(novelId).lastOrNull() ?: return
        movePointerOnly(novelId, last.id, last.number)
        novelDao.setReadingStatus(novelId, ReadingStatus.COMPLETED.name)
    }

    /**
     * Marks the whole title unread: the position goes to the first chapter. A Completed title goes back
     * to Reading. Keeps lastReadAt, so the title stays in History only if it was already there.
     */
    suspend fun markAllUnread(novelId: String) {
        val first = chapterDao.getChaptersForNovelOnce(novelId).firstOrNull() ?: return
        movePointerOnly(novelId, first.id, first.number)
        if (novelDao.getNovelById(novelId)?.readingStatus == ReadingStatus.COMPLETED.name) {
            novelDao.setReadingStatus(novelId, ReadingStatus.READING.name)
        }
    }

    /**
     * Sets the saved position to [chapter] at [pageIndex] (paragraph or page) without touching
     * lastReadAt, chaptersRead or the shelf status; for importers. A title with no position gets lastReadAt 0.
     */
    suspend fun setReadPointer(novelId: String, chapter: Chapter, pageIndex: Int = 0) {
        val existing = progressDao.getProgress(novelId)
        progressDao.saveProgress(
            (existing ?: ReadingProgressEntity(novelId = novelId, currentChapterId = chapter.id, lastReadAt = 0L))
                .copy(
                    currentChapterId = chapter.id,
                    currentChapterNumber = chapter.number,
                    paragraphIndex = pageIndex.coerceAtLeast(0),
                    pageOffset = 0f
                )
        )
        try {
            onProgressSaved?.invoke(novelId)
        } catch (e: Exception) {
            Logger.e("NovelRepository", "widget hook (pointer) failed", e)
        }
    }

    /**
     * Saves reading progress only if it moves the bookmark forward.
     *
     * Two things write this row automatically — the reader's scroll
     * observer and TTS playback — and while both are live they'd
     * otherwise fight, so glancing back at an earlier paragraph while
     * listening would rewind the position you'd already heard past.
     * Comparing chapter first, then paragraph, means whichever is
     * further ahead wins.
     *
     * Deliberately NOT the default: explicit navigation — tapping an
     * earlier chapter, opening a bookmark — must still be able to move
     * the pointer back, and those callers use [saveReadingProgress].
     */
    suspend fun saveReadingProgressForward(
        novelId: String,
        chapterId: String,
        chapterNumber: Int,
        paragraphIndex: Int
    ) {
        val existing = progressDao.getProgress(novelId)
        if (existing != null) {
            val behind = existing.currentChapterNumber > chapterNumber ||
                    (existing.currentChapterNumber == chapterNumber &&
                            existing.paragraphIndex >= paragraphIndex)
            if (behind) return
        }
        saveReadingProgress(novelId, chapterId, chapterNumber, paragraphIndex)
    }

    suspend fun getReadingProgress(novelId: String): ReadingProgressEntity? {
        return progressDao.getProgress(novelId)
    }

    /** The position "Ask the book" may read up to; a Completed book is not cut off at its saved position. */
    suspend fun getAskLimit(novelId: String): Pair<Int, Int?>? {
        val progress = progressDao.getProgress(novelId)
        val completed = novelDao.getNovelById(novelId)?.readingStatus == ReadingStatus.COMPLETED.name
        return AssistantContext.readLimit(
            progress?.let { it.currentChapterNumber to it.paragraphIndex },
            completed,
            if (completed) chapterDao.getMaxChapterNumber(novelId) else null
        )
    }

    suspend fun getMostRecentProgress(): ReadingProgressEntity? {
        return progressDao.getMostRecentProgress()
    }

    /** novelId to chapter total, in one query; the Library's progress denominator. */
    fun getChapterTotals(): Flow<Map<String, Int>> {
        return chapterDao.getChapterCounts().map { rows -> rows.associate { it.novelId to it.total } }
    }

    /** novelId to unread/downloaded counts, in one grouped query. */
    fun getLibraryCounts(): Flow<Map<String, NovelLibraryCounts>> {
        return chapterDao.getLibraryCounts().map { rows -> rows.associateBy { it.novelId } }
    }

    fun observeStartedAudiobooks() = database.audiobookDao().observeStarted()

    fun observeCompletedReads() = novelDao.observeCompletedReads()

    fun getAllReadingProgress(): Flow<List<ReadingProgressEntity>> {
        return progressDao.getAllProgress()
    }

    suspend fun getTotalChaptersRead(): Int {
        return progressDao.getTotalChaptersRead() ?: 0
    }

    /** One entry per comic series with reading progress, for the Comics history tab (unfiltered). */
    fun getComicHistory(): Flow<List<ComicHistoryRow>> {
        return progressDao.getAllProgress().map { rows ->
            rows.mapNotNull { p ->
                val novel = novelDao.getNovelById(p.novelId) ?: return@mapNotNull null
                if (novel.contentType != com.abhinavxt.novelforge.data.database.ContentType.MANGA) return@mapNotNull null
                val chapter = chapterDao.getChapterById(p.currentChapterId) ?: return@mapNotNull null
                ComicHistoryRow(
                    novelId = novel.id,
                    title = novel.title,
                    coverUrl = effectiveCover(novel.customCover, novel.coverUrl),
                    chapterId = chapter.id,
                    chapterUrl = chapter.url,
                    chapterNumber = chapter.number,
                    chapterTitle = chapter.title.takeIf { it.isNotBlank() },
                    page = p.paragraphIndex + 1,
                    lastReadAt = p.lastReadAt
                )
            }
        }
    }

    fun getNovelsWithProgress(): Flow<List<ReadingProgressEntity>> {
        return progressDao.getAllProgress()
    }

    // ============ BOOKMARK OPERATIONS ============

    fun getBookmarksForNovel(novelId: String): Flow<List<BookmarkEntity>> {
        return bookmarkDao.getBookmarksForNovel(novelId).map { sortBookmarks(it) }
    }

    fun getBookmarksForChapter(chapterId: String): Flow<List<BookmarkEntity>> {
        return bookmarkDao.getBookmarksForChapter(chapterId)
    }

    fun getBookmarkCount(novelId: String): Flow<Int> {
        return bookmarkDao.getBookmarkCount(novelId)
    }

    suspend fun isPositionBookmarked(chapterId: String, paragraphIndex: Int): Boolean {
        return bookmarkDao.isPositionBookmarked(chapterId, paragraphIndex)
    }

    suspend fun addBookmark(
        novelId: String,
        chapterId: String,
        chapterUrl: String,
        chapterNumber: Int,
        chapterTitle: String,
        paragraphIndex: Int,
        textSnippet: String,
        note: String? = null
    ): Long {
        val bookmark = BookmarkEntity(
            novelId = novelId,
            chapterId = chapterId,
            chapterUrl = chapterUrl,
            chapterNumber = chapterNumber,
            chapterTitle = chapterTitle,
            paragraphIndex = paragraphIndex,
            textSnippet = textSnippet,
            note = note
        )
        return bookmarkDao.insertBookmark(bookmark)
    }

    // ---- Chapter bookmarks (paragraphIndex = CHAPTER_BOOKMARK) ----

    /** Chapters of [novelId] with a whole-chapter bookmark. */
    fun chapterBookmarkIds(novelId: String): Flow<Set<String>> =
        bookmarkDao.chapterBookmarkIds(novelId).map { it.toSet() }

    /** Chapters of [novelId] with any bookmark (chapter, paragraph or page). */
    fun bookmarkedChapterIds(novelId: String): Flow<Set<String>> =
        bookmarkDao.bookmarkedChapterIds(novelId).map { it.toSet() }

    /** Adds ([on] true) or removes a whole-chapter bookmark on each of [chapters]; paragraph bookmarks are untouched. */
    suspend fun setChapterBookmarks(novelId: String, chapters: List<Chapter>, on: Boolean) {
        if (chapters.isEmpty()) return
        database.withTransaction {
            if (on) {
                for (c in chapters) {
                    if (bookmarkDao.isPositionBookmarked(c.id, CHAPTER_BOOKMARK)) continue
                    bookmarkDao.insertBookmark(
                        BookmarkEntity(
                            novelId = novelId, chapterId = c.id, chapterUrl = c.url, chapterNumber = c.number,
                            chapterTitle = c.title, paragraphIndex = CHAPTER_BOOKMARK, textSnippet = ""
                        )
                    )
                }
            } else {
                chapters.map { it.id }.chunked(500).forEach { bookmarkDao.deleteChapterBookmarks(it) }
            }
        }
    }

    suspend fun updateBookmarkNote(bookmarkId: Long, note: String?) {
        bookmarkDao.updateNote(bookmarkId, note)
    }

    suspend fun deleteBookmark(bookmarkId: Long) {
        bookmarkDao.deleteBookmark(bookmarkId)
    }

    suspend fun deleteBookmarksForNovel(novelId: String) {
        bookmarkDao.deleteBookmarksForNovel(novelId)
    }

    suspend fun getAllBookmarksForBackup(): List<BookmarkEntity> {
        return bookmarkDao.getAllBookmarksOnce()
    }

    suspend fun insertBookmarkForRestore(bookmark: BookmarkEntity) {
        bookmarkDao.insertBookmarkReplace(bookmark)
    }

    // ============ HIGHLIGHT & ANNOTATION OPERATIONS ============

    /**
     * Get all highlights for a chapter. The reader observes this Flow
     * to render highlight overlays on top of paragraph text.
     */
    fun getHighlightsForChapter(chapterId: String): Flow<List<HighlightEntity>> {
        return highlightDao.getHighlightsForChapter(chapterId)
    }

    /**
     * Get all highlights for a novel — powers the "All Highlights" screen
     * accessible from the detail screen or a dedicated nav item.
     */
    fun getHighlightsForNovel(novelId: String): Flow<List<HighlightEntity>> {
        return highlightDao.getHighlightsForNovel(novelId)
    }

    /**
     * Get only highlights that have annotations — for a focused export view.
     */
    fun getAnnotationsForNovel(novelId: String): Flow<List<HighlightEntity>> {
        return highlightDao.getAnnotationsForNovel(novelId)
    }

    fun getHighlightCount(novelId: String): Flow<Int> {
        return highlightDao.getHighlightCount(novelId)
    }

    /**
     * Create a new highlight from a text selection in the reader.
     * Returns the auto-generated highlight ID.
     */
    suspend fun addHighlight(
        novelId: String,
        chapterId: String,
        chapterNumber: Int,
        chapterTitle: String,
        paragraphIndex: Int,
        startOffset: Int,
        endOffset: Int,
        selectedText: String,
        color: String = "YELLOW",
        note: String? = null
    ): Long {
        val highlight = HighlightEntity(
            novelId = novelId,
            chapterId = chapterId,
            chapterNumber = chapterNumber,
            chapterTitle = chapterTitle,
            paragraphIndex = paragraphIndex,
            startOffset = startOffset,
            endOffset = endOffset,
            selectedText = selectedText,
            color = color,
            note = note
        )
        return highlightDao.insertHighlight(highlight)
    }

    suspend fun updateHighlightNote(highlightId: Long, note: String?) {
        highlightDao.updateNote(highlightId, note)
    }

    suspend fun updateHighlightColor(highlightId: Long, color: String) {
        highlightDao.updateColor(highlightId, color)
    }

    suspend fun deleteHighlight(highlightId: Long) {
        highlightDao.deleteHighlight(highlightId)
    }

    // Backup/restore support for highlights
    suspend fun getAllHighlightsForBackup(): List<HighlightEntity> {
        return highlightDao.getAllHighlightsOnce()
    }

    suspend fun insertHighlightForRestore(highlight: HighlightEntity) {
        highlightDao.insertHighlightReplace(highlight)
    }

    // ============ UPDATE CHANGELOG OPERATIONS ============

    /**
     * Get the number of new chapters since the user last viewed the detail screen.
     * Returns 0 if the novel isn't in the library or there are no new chapters.
     */
    suspend fun getNewChapterCount(novelId: String): Int {
        val entity = novelDao.getNovelById(novelId) ?: return 0
        return (entity.totalChapters - entity.previousTotalChapters).coerceAtLeast(0)
    }

    /**
     * Mark the novel's update as "seen" — resets the badge by setting
     * previousTotalChapters = totalChapters.
     */
    suspend fun markUpdateSeen(novelId: String) {
        novelDao.markUpdateSeen(novelId)
    }

    // ============ READER SETTINGS OPERATIONS ============

    suspend fun getReaderSettings(): ReaderSettings {
        val entity = settingsDao.getSettings()
        return entity?.toDomainModel() ?: ReaderSettings()
    }

    fun getReaderSettingsFlow(): Flow<ReaderSettings> {
        return settingsDao.getSettingsFlow().map { entity ->
            entity?.toDomainModel() ?: ReaderSettings()
        }
    }

    suspend fun saveReaderSettings(settings: ReaderSettings) {
        val entity = ReaderSettingsEntity(
            id = 1,
            fontSize = settings.fontSize,
            theme = settings.theme.name,
            lineSpacing = settings.lineSpacing,
            font = settings.font.name,
            // ── New fields ──────────────────────────────────────
            readingMode = settings.readingMode.name,
            pageTransition = settings.pageTransition.name,
            horizontalMargin = settings.horizontalMargin,
            keepScreenOn = settings.keepScreenOn,
            volumeKeyNavigation = settings.volumeKeyNavigation,
            autoScrollSpeed = settings.autoScrollSpeed,  // NEW
            justifyText = settings.justifyText,
            paragraphIndent = settings.paragraphIndent,
            customBackgroundColor = settings.customBackgroundColor,
            customTextColor = settings.customTextColor,
            tapZoneLayout = settings.tapZoneLayout.name,
            customFont = settings.customFont,
            hyphenation = settings.hyphenation,
            paragraphSpacing = settings.paragraphSpacing,
            dropCap = settings.dropCap,
            bionicReading = settings.bionicReading,
        )
        settingsDao.saveSettings(entity)
    }

    // ============ PER-BOOK LOOK ============

    private val gson = com.google.gson.Gson()

    /** This book's own font, size and theme, or null when it follows the app's. */
    suspend fun getBookLook(novelId: String): BookLook? {
        val json = novelDao.getReaderSettingsJson(novelId) ?: return null
        // A copy with a missing or renamed enum would throw on first use; treat it as no override.
        return runCatching { gson.fromJson(json, BookLook::class.java).also { it.applyTo(ReaderSettings()) } }.getOrNull()
    }

    suspend fun setBookLook(novelId: String, look: BookLook?) =
        novelDao.setReaderSettingsJson(novelId, look?.let { gson.toJson(it) })

    /** The book's language tag for hyphenation, or null for the device's. */
    suspend fun getBookLanguage(novelId: String): String? = novelDao.getLanguage(novelId)

    /** Chapter id → stored title for chapters of the book: what translation and restoring change. */
    suspend fun getStoredChapterTitles(novelId: String): Map<String, String> =
        chapterDao.getChaptersForNovel(novelId).first().associate { it.id to it.title }

    /** A chapter's stored title, or null when the chapter isn't stored. */
    suspend fun getChapterTitle(chapterId: String): String? = chapterDao.getChapterById(chapterId)?.title

    /** Chapter id → translated title, for chapters whose title was translated. */
    suspend fun getTranslatedTitles(novelId: String): Map<String, String> {
        val dao = database.translationDao()
        return dao.getOriginals(novelId).filter { it.originalTitle != null }
            .mapNotNull { original -> dao.getTitle(original.chapterId)?.let { original.chapterId to it } }
            .toMap()
    }

    /** Downloaded chapters (all, or only after [afterNumber]) and their text length. */
    suspend fun getDownloadedLengths(novelId: String, afterNumber: Int = Int.MIN_VALUE) =
        chapterDao.getDownloadedLengths(novelId, afterNumber)

    suspend fun setBookLanguage(novelId: String, language: String?) = novelDao.setLanguage(novelId, language)

    // ============ READING STATUS ============

    fun getRatings(): Flow<Map<String, Int>> = novelDao.observeRatings().map { rows -> rows.associate { it.id to it.rating } }

    fun getLikedIds(): Flow<Set<String>> = novelDao.observeLikedIds().map { it.toSet() }

    fun getReadingStatuses(): Flow<Map<String, ReadingStatus>> =
        novelDao.getReadingStatuses().map { rows ->
            rows.mapNotNull { row ->
                runCatching { ReadingStatus.valueOf(row.readingStatus) }.getOrNull()?.let { row.id to it }
            }.toMap()
        }

    suspend fun setReadingStatus(novelId: String, status: ReadingStatus?) =
        novelDao.setReadingStatus(novelId, status?.name)

    /** True when the book is over (see [isOver] for a loaded book). */
    suspend fun isOver(novelId: String): Boolean {
        val novel = novelDao.getNovelById(novelId) ?: return false
        // A manual Completed only counts once the reader is actually at the end of the book.
        val atEnd = novel.readingStatus == ReadingStatus.COMPLETED.name && run {
            val last = chapterDao.getMaxChapterNumber(novelId)
            val at = progressDao.getProgress(novelId)?.currentChapterNumber
            last != null && at != null && at >= last
        }
        return isOver(novel, readToEnd = atEnd)
    }

    /**
     * The reader reached the end of the last chapter. Only a book that is
     * actually over (an imported file, or one its source calls complete)
     * becomes Completed; the end of an ongoing web novel is just a wait.
     */
    suspend fun markFinished(novelId: String) {
        val novel = novelDao.getNovelById(novelId) ?: return
        val over = isOver(novel)
        val current = novel.readingStatus
        if (over && (current == null || current == ReadingStatus.READING.name || current == ReadingStatus.PLAN_TO_READ.name)) {
            novelDao.setReadingStatus(novelId, ReadingStatus.COMPLETED.name)
        }
    }

    // ============ HIGHLIGHT REVIEW ============

    fun getAllHighlightsWithBook(): Flow<List<HighlightWithBook>> =
        highlightDao.getAllHighlightsWithBook()

    // ============ RECAP ============

    /**
     * "Previously in…" for a book last read [Recap.AWAY_DAYS] or more days ago, from [progress]
     * as it was before this visit. Null when it's been less, or there's nothing to show.
     * Uses only text on the device: nothing is fetched for it.
     */
    suspend fun buildRecap(progress: ReadingProgressEntity, now: Long = System.currentTimeMillis()): RecapData? {
        val days = Recap.daysAway(progress.lastReadAt, now)
        if (days < Recap.AWAY_DAYS) return null
        val to = progress.currentChapterNumber
        val texts = chapterDao.getStoredTexts(progress.novelId, to - Recap.CHAPTERS_BACK + 1, to)
        val current = texts.firstOrNull { it.number == to }?.content
        val recap = RecapData(
            daysAway = days,
            chapterNumber = to,
            stoppedAt = current?.let { Recap.stoppedAt(ParagraphSplitter.split(it), progress.paragraphIndex) },
            characters = Recap.characters(
                codexDao.getNamesOnce(progress.novelId).map { it.name to it.firstChapterNumber },
                ceiling = to,
                texts = texts.map { it.content }
            ),
            highlights = highlightDao.getHighlightsForNovelOnce(progress.novelId)
                .filter { it.chapterNumber in (to - Recap.CHAPTERS_BACK + 1)..to }
                .sortedWith(compareByDescending<HighlightEntity> { it.chapterNumber }.thenByDescending { it.paragraphIndex })
                .take(3)
                .map { it.selectedText }
        )
        return recap.takeUnless { it.isEmpty }
    }

    // ============ VOCABULARY ============

    fun observeVocabulary(): Flow<List<VocabularyEntity>> = vocabularyDao.observeAll()

    suspend fun isWordSaved(word: String): Boolean = vocabularyDao.has(word.trim().lowercase())

    suspend fun saveWord(
        word: String, definition: String, sentence: String?,
        novelId: String?, novelTitle: String?, chapterNumber: Int?
    ) {
        val w = word.trim()
        vocabularyDao.insert(
            VocabularyEntity(
                word = w, key = w.lowercase(), definition = definition, sentence = sentence,
                novelId = novelId, novelTitle = novelTitle, chapterNumber = chapterNumber
            )
        )
    }

    suspend fun forgetWord(word: String) = vocabularyDao.deleteByKey(word.trim().lowercase())

    suspend fun deleteWord(id: Long) = vocabularyDao.delete(id)

    /** Records a review answer: see [Vocabulary.next]. */
    suspend fun reviewWord(card: VocabularyEntity, knewIt: Boolean) {
        val (box, dueAt) = Vocabulary.next(card.box, knewIt, System.currentTimeMillis())
        vocabularyDao.schedule(card.id, box, dueAt)
    }

    suspend fun getAllVocabularyForBackup(): List<VocabularyEntity> = vocabularyDao.getAll()

    suspend fun insertVocabularyForRestore(words: List<VocabularyEntity>) = vocabularyDao.insertAll(words)

    // ============ SOURCE MIGRATION ============

    data class MigrationResult(
        val newNovelId: String,
        val matchedChapters: Int,
        val movedBookmarks: Int,
        val movedHighlights: Int,
        /** Bookmarks whose chapter the new source lacks, moved to the top of the nearest one. */
        val bookmarksToNearest: Int = 0
    )

    /**
     * Moves a library book onto another source's copy of it ([target], with
     * its chapter list). Chapters are matched by number. Progress, bookmarks,
     * highlights, categories, stats, status, per-book look and text
     * replacements follow; downloaded text does not, because the new source's
     * text is different. The codex is cleared so the next scan rebuilds it
     * from the new text. Bookmarks and highlights in chapters the new source
     * lacks keep pointing at the old chapter and still show in lists.
     */
    suspend fun migrateNovel(oldId: String, target: Novel): MigrationResult {
        if (target.id == oldId) throw UserFacingException("That's the same source the book already uses.")
        if (target.chapters.isEmpty()) throw UserFacingException("That source lists no chapters for this book.")
        // A merged book has no single source to move from, and a merge member can't be the start or the end of a move.
        if (mergeDao.getMember(oldId) != null) {
            throw UserFacingException("This book is merged from several sources, so it can't be moved to another source.")
        }
        if (mergeDao.getMember(target.id) != null) {
            throw UserFacingException("\"${target.title}\" is already part of a merged book.")
        }
        if (novelDao.isNovelInLibrary(target.id)) {
            throw UserFacingException("\"${target.title}\" from that source is already in your library.")
        }
        val old = novelDao.getNovelById(oldId) ?: throw UserFacingException("The book is no longer in your library.")
        val byNumber = target.chapters.associateBy { it.number }
        val oldChapters = chapterDao.getChaptersForNovelOnce(oldId)
        val oldNumbers = oldChapters.associate { it.id to it.number }
        val matched = oldChapters.count { it.number in byNumber }
        var bookmarksMoved = 0
        var bookmarksToNearest = 0
        var highlightsMoved = 0

        database.withTransaction {
            novelDao.insertNovel(
                target.toEntity().copy(
                    addedToLibraryAt = old.addedToLibraryAt,
                    previousTotalChapters = target.chapters.size,
                    readingStatus = old.readingStatus,
                    liked = old.liked,
                    rating = old.rating,
                    readerSettingsJson = old.readerSettingsJson,
                    language = old.language,
                    contentType = old.contentType,
                    readerMode = old.readerMode,
                    customCover = old.customCover
                )
            )
            database.claimOutsideLike(target.id)
            recommendationDao.setGenres(target.id, target.genres)
            upsertChapterListing(target.chapters.map {
                ChapterEntity(
                    id = it.id, novelId = target.id, number = it.number, title = it.title, url = it.url,
                    chapterNumber = it.chapterNumber, uploadDate = it.uploadDate
                )
            })

            progressDao.getProgress(oldId)?.let { p ->
                val chapter = closestChapter(target.chapters, p.currentChapterNumber)!!
                progressDao.saveProgress(
                    p.copy(novelId = target.id, currentChapterId = chapter.id, currentChapterNumber = chapter.number)
                )
                progressDao.deleteProgress(oldId)
            }
            for (b in bookmarkDao.getBookmarksForNovelOnce(oldId)) {
                val c = byNumber[b.chapterNumber]
                if (c != null) {
                    bookmarksMoved++
                    bookmarkDao.insertBookmarkReplace(b.copy(novelId = target.id, chapterId = c.id, chapterUrl = c.url))
                    continue
                }
                // No counterpart: the nearest chapter, like your place, at its top (the paragraph was other text).
                val near = closestChapter(target.chapters, b.chapterNumber)
                if (near != null) bookmarksToNearest++
                bookmarkDao.insertBookmarkReplace(
                    if (near == null) b.copy(novelId = target.id)
                    else b.copy(
                        novelId = target.id, chapterId = near.id, chapterUrl = near.url,
                        chapterNumber = near.number, chapterTitle = near.title, paragraphIndex = 0
                    )
                )
            }
            for (h in highlightDao.getHighlightsForNovelOnce(oldId)) {
                val c = byNumber[h.chapterNumber]
                if (c != null) highlightsMoved++
                highlightDao.insertHighlightReplace(h.copy(novelId = target.id, chapterId = c?.id ?: h.chapterId))
            }
            novelDao.moveReadingStats(oldId, target.id)
            novelDao.moveTextReplacements(oldId, target.id)
            novelDao.moveCategories(oldId, target.id)
            codexDao.clearNames(oldId)
            codexDao.clearScanInfo(oldId)
            updateDao.deleteForNovel(oldId)
            database.updateErrorDao().delete(oldId)
            chapterDao.deleteChaptersForNovel(oldId)
            database.mangaPageDao().deleteForNovel(oldId)
            novelDao.deleteNovelById(oldId)
        }
        try {
            onProgressSaved?.invoke(target.id)
        } catch (e: Exception) {
            Logger.e("NovelRepository", "widget hook (migrate) failed", e)
        }
        return MigrationResult(target.id, matched, bookmarksMoved, highlightsMoved, bookmarksToNearest)
    }

    // ============ EXTENSION FUNCTIONS FOR MAPPING ============

    private suspend fun NovelEntity.toDomainModel(): Novel {
        return Novel(
            id = this.id,
            title = this.title,
            author = this.author,
            coverUrl = effectiveCover(this.customCover, this.coverUrl),
            description = this.description,
            source = this.source,
            status = this.status,
            chapters = emptyList(),
            contentType = this.contentType,
            genres = Tags.parse(this.genres)
        )
    }

    private fun Novel.toEntity(): NovelEntity {
        return NovelEntity(
            id = this.id,
            title = this.title,
            author = this.author,
            coverUrl = this.coverUrl,
            description = this.description,
            source = this.source,
            status = this.status,
            totalChapters = this.chapters.size,
            contentType = this.contentType,
            // A book just added has nothing new in it yet; without this the
            // detail screen announces every chapter as a new one.
            previousTotalChapters = this.chapters.size
        )
    }

    /**
     * Mapper for the content-free list projection. Unlike the old
     * SELECT * path, isDownloaded now flows through from the DB —
     * previously the mapper dropped it (always false) and ViewModels
     * had to patch it back with per-chapter queries.
     */
    private fun ChapterListItem.toDomainModel(): Chapter {
        return Chapter(
            id = this.id,
            number = this.number,
            title = this.title,
            url = this.url,
            isDownloaded = this.isDownloaded,
            chapterNumber = this.chapterNumber,
            uploadDate = this.uploadDate
        )
    }

    /**
     * Map the DB settings entity to the domain model.
     * Uses safe enum parsing with fallbacks so old/invalid values
     * don't crash the app — important after migrations.
     */
    private fun ReaderSettingsEntity.toDomainModel(): ReaderSettings {
        return ReaderSettings(
            fontSize = this.fontSize,
            theme = try {
                ReaderTheme.valueOf(this.theme)
            } catch (e: Exception) {
                ReaderTheme.PAPER
            },
            font = try {
                ReaderFont.valueOf(this.font)
            } catch (e: Exception) {
                ReaderFont.LITERATA
            },
            lineSpacing = this.lineSpacing,
            // ── New fields with safe parsing ────────────────────
            readingMode = try {
                ReadingMode.valueOf(this.readingMode)
            } catch (e: Exception) {
                ReadingMode.SCROLL
            },
            pageTransition = try {
                PageTransition.valueOf(this.pageTransition)
            } catch (e: Exception) {
                PageTransition.SLIDE
            },
            horizontalMargin = this.horizontalMargin.coerceIn(8, 40),
            keepScreenOn = this.keepScreenOn,
            volumeKeyNavigation = this.volumeKeyNavigation,
            autoScrollSpeed = this.autoScrollSpeed.coerceIn(20, 200),  // NEW
            justifyText = this.justifyText,
            paragraphIndent = this.paragraphIndent,
            customBackgroundColor = this.customBackgroundColor,
            customTextColor = this.customTextColor,
            tapZoneLayout = try {
                com.abhinavxt.novelforge.data.model.TapZoneLayout.valueOf(this.tapZoneLayout)
            } catch (e: Exception) {
                com.abhinavxt.novelforge.data.model.TapZoneLayout.SIDES
            },
            // Fonts aren't in cloud backups, and drawing a missing one crashes.
            customFont = this.customFont?.takeIf { java.io.File(it).isFile },
            hyphenation = this.hyphenation,
            paragraphSpacing = this.paragraphSpacing.coerceIn(0, 32),
            dropCap = this.dropCap,
            bionicReading = this.bionicReading,
        )
    }

    suspend fun getMostRecentReadingProgress(): ReadingProgressEntity? {
        return progressDao.getMostRecentProgress()
    }

    suspend fun getChapterContent(novelId: String, chapterId: String, chapterUrl: String): String? {
        val downloadedChapter = chapterDao.getChapterById(chapterId)
        if (downloadedChapter?.isDownloaded == true && downloadedChapter.content != null) {
            return downloadedChapter.content
        }

        // An archived book has no source to fetch from; its text is in its
        // file. Restoring here means every reader of chapter text — TTS
        // export included — works on archived books without knowing about
        // them. The reader checks first so it can show progress and handle
        // a missing file; this is the fallback for everything else.
        if (restoreArchived != null && isArchived(novelId) && restoreArchived.invoke(novelId)) {
            return chapterDao.getChapterById(chapterId)?.content
        }

        return fetchChapterContent(novelId, chapterUrl, downloadedChapter?.originNovelId)
    }

    suspend fun isArchived(novelId: String): Boolean =
        novelDao.getNovelById(novelId)?.archivedAt != null

    /** Ids of every archived book, for the library's badges and menus. */
    fun getArchivedNovelIds(): Flow<Set<String>> =
        novelDao.getArchivedNovelIds().map { it.toSet() }

    suspend fun isChapterDownloaded(chapterId: String): Boolean {
        return chapterDao.getChapterById(chapterId)?.isDownloaded == true
    }

    fun getDownloadedChapterCount(novelId: String): Flow<Int> {
        return chapterDao.getDownloadedChapterCount(novelId)
    }

    suspend fun getNovelsWithDownloads(): List<NovelDownloadInfo> = withContext(Dispatchers.IO) {
        loadNovelsWithDownloads()
    }

    private suspend fun loadNovelsWithDownloads(): List<NovelDownloadInfo> {
        // Sizes are computed by SQLite (SUM(LENGTH(content))) in one grouped
        // query — the old version loaded the full text of every downloaded
        // chapter into RAM just to call .length on it.
        val aggregates = chapterDao.getDownloadAggregates().associateBy { it.novelId }
        if (aggregates.isEmpty()) return emptyList()

        // Iterate novels (lastUpdatedAt DESC) so result ordering matches
        // the old implementation.
        return novelDao.getAllNovels().first().mapNotNull { novelEntity ->
            val agg = aggregates[novelEntity.id] ?: return@mapNotNull null
            NovelDownloadInfo(
                novelId = novelEntity.id,
                novelTitle = novelEntity.title,
                coverUrl = effectiveCover(novelEntity.customCover, novelEntity.coverUrl),
                downloadedChapters = agg.downloadedChapters,
                totalChapters = agg.totalChapters,
                // LENGTH() counts characters; ×2 approximates UTF-16 bytes,
                // matching the old sizeBytes semantics.
                sizeBytes = agg.sizeChars * 2 + (mangaBytes?.invoke(novelEntity.id) ?: 0L)
            )
        }
    }

    /**
     * Ids of all downloaded chapters for a novel, in one query.
     * Used by NovelDetailViewModel for set-membership status checks
     * instead of a per-chapter isChapterDownloaded() loop (which was
     * N single-row queries for an N-chapter novel).
     */
    suspend fun getDownloadedChapterIds(novelId: String): Set<String> {
        return chapterDao.getDownloadedChapterIds(novelId).toSet()
    }

    // ============ Backup/Restore Methods ============

    suspend fun getAllNovelsForBackup(): List<NovelEntity> {
        return novelDao.getAllNovelsOnce()
    }

    suspend fun getAllChaptersForBackup(): List<ChapterEntity> {
        return novelDao.getAllChaptersOnce()
    }

    suspend fun getAllProgressForBackup(): List<ReadingProgressEntity> {
        return novelDao.getAllProgressOnce()
    }

    suspend fun getNovelEntity(novelId: String) = novelDao.getNovelById(novelId)

    suspend fun insertNovelForRestore(novel: NovelEntity) {
        database.withTransaction {
            novelDao.insertNovel(novel)
            claimOutsideLike(novel.id)
        }
    }

    suspend fun markComicChaptersWithoutPagesNotDownloaded(novelId: String) =
        chapterDao.markComicChaptersWithoutPagesNotDownloaded(novelId)

    suspend fun insertChapterForRestore(chapter: ChapterEntity) {
        novelDao.insertChapterReplace(chapter)
    }

    suspend fun getAllMergeMembersForBackup(): List<MergeMemberEntity> = database.mergeDao().getAllMembers()

    suspend fun getAllMergeChaptersForBackup(): List<MergeChapterEntity> = database.mergeDao().getAllChapters()

    /**
     * The entries whose merge a backup may restore, checked after the novels were restored and before
     * the chapters. An entry needs its own library row, its primary and at least two members, and none
     * of its members may already be a library book or belong to another entry (a book is never both).
     */
    suspend fun validMergeEntriesForBackup(members: List<MergeMemberEntity>): Set<String> {
        val mergeDao = database.mergeDao()
        return members.groupBy { it.entryId }.filter { (entryId, group) ->
            novelDao.getNovelById(entryId) != null &&
                group.size >= 2 && group.any { it.memberId == entryId } &&
                group.all { m ->
                    (m.memberId == entryId || novelDao.getNovelById(m.memberId) == null) &&
                        mergeDao.getMember(m.memberId)?.entryId.let { it == null || it == entryId }
                }
        }.keys
    }

    /**
     * Restores one own-source chapter of an entry that keeps its local merge: only when no row has this id and
     * the entry's list has no row with this number yet (that slot is served by something else here). Never
     * overwrites. Returns whether the row was added.
     */
    suspend fun restoreMissingChapterForBackup(chapter: ChapterEntity): Boolean {
        if (database.chapterDao().getChapterById(chapter.id) != null) return false
        if (database.mergeDao().getEntryRows(chapter.novelId).any { it.number == chapter.number }) return false
        database.chapterDao().insertChaptersIfAbsent(listOf(chapter))
        return true
    }

    /** True when this device already merges [entryId]; a restore leaves such a merge alone unless it replaces it. */
    suspend fun hasLocalMerge(entryId: String): Boolean = database.mergeDao().getMembers(entryId).isNotEmpty()

    /**
     * Recreates the merges of [entries] (from [validMergeEntriesForBackup]) after their chapters were
     * restored. Returns how many stale chapters with text or marks were removed. A merge already on this device for such an entry is replaced by the backup's, like a
     * restored chapter replaces the chapter with the same id. A restore never removes a merge.
     */
    suspend fun restoreMergesForBackup(entries: Set<String>, members: List<MergeMemberEntity>, chapters: List<MergeChapterEntity>): Int =
        database.withTransaction {
            val mergeDao = database.mergeDao()
            var removedProtected = 0
            for (entryId in entries) {
                val group = members.filter { it.entryId == entryId }
                mergeDao.deleteChaptersOfEntry(entryId)
                mergeDao.deleteMembersOfEntry(entryId)
                group.forEach { mergeDao.upsertMember(it) }
                val ids = group.map { it.memberId }.toSet()
                mergeDao.upsertChapters(chapters.filter { it.memberId in ids })
                // Rows that still point at a member of the replaced merge that is no longer in it: a row with
                // text or marks whose url is in the entry's own listing goes back to the entry's source; any
                // other is removed (its url belongs to a source this entry no longer reads from).
                val stale = mergeDao.getEntryRows(entryId).filter { it.originNovelId != null && it.originNovelId !in ids }
                if (stale.isNotEmpty()) {
                    val protectedIds = stale.map { it.id }.chunked(500).flatMap { mergeDao.protectedAmong(it) }.toSet()
                    val ownUrls = mergeDao.getChapters(entryId).map { it.url }.toSet()
                    for (r in stale) {
                        if (r.id in protectedIds && r.url in ownUrls) mergeDao.clearOrigin(r.id)
                        else {
                            if (r.id in protectedIds) removedProtected++
                            mergeDao.deleteQueueRow(r.id); mergeDao.deleteOriginal(r.id); mergeDao.deleteChapterRow(entryId, r.id)
                        }
                    }
                }
            }
            removedProtected
        }

    suspend fun insertProgressForRestore(progress: ReadingProgressEntity) {
        novelDao.insertProgressReplace(progress)
    }

    suspend fun restoreReaderSettings(fontSize: Int, theme: String, font: String) {
        val entity = ReaderSettingsEntity(
            id = 1,
            fontSize = fontSize,
            theme = theme,
            font = font
        )
        novelDao.insertSettingsReplace(entity)
    }

    // ============ CATEGORIES (Phase 6) ============

    fun getCategories(): kotlinx.coroutines.flow.Flow<List<CategoryEntity>> =
        categoryDao.getAllCategories()

    fun getCategoryAssignments(): kotlinx.coroutines.flow.Flow<List<NovelCategoryCrossRef>> =
        categoryDao.getAllCrossRefs()

    suspend fun createCategory(name: String): Long =
        categoryDao.insertCategory(CategoryEntity(name = name.trim()))

    suspend fun deleteCategory(categoryId: Long) {
        // Assignments first so no orphaned links survive
        categoryDao.clearCategoryAssignments(categoryId)
        categoryDao.deleteCategory(categoryId)
    }

    suspend fun getCategoryIdsForNovel(novelId: String): Set<Long> =
        categoryDao.getCategoryIdsForNovel(novelId).toSet()

    /** Replace a novel's category set atomically (clear + insert). */
    suspend fun setNovelCategories(novelId: String, categoryIds: Set<Long>) {
        categoryDao.clearNovelCategories(novelId)
        if (categoryIds.isNotEmpty()) {
            categoryDao.insertCrossRefs(categoryIds.map { NovelCategoryCrossRef(novelId, it) })
        }
    }

    suspend fun setCategoryHidden(categoryId: Long, hidden: Boolean) =
        categoryDao.setHidden(categoryId, hidden)

    /** Ids of titles in at least one hidden category. */
    fun hiddenNovelIds(): kotlinx.coroutines.flow.Flow<Set<String>> =
        categoryDao.observeNovelIdsInHiddenCategories().map { it.toSet() }

    fun hiddenCategoryIds(): kotlinx.coroutines.flow.Flow<Set<Long>> =
        categoryDao.observeHiddenCategoryIds().map { it.toSet() }

    // ============ UPDATE ERRORS ============

    fun updateErrors(): kotlinx.coroutines.flow.Flow<List<UpdateErrorEntity>> =
        database.updateErrorDao().observeAll()

    suspend fun recordUpdateError(novelId: String, title: String, message: String) =
        database.updateErrorDao().upsert(UpdateErrorEntity(novelId, title, message, System.currentTimeMillis()))

    suspend fun clearUpdateError(novelId: String) = database.updateErrorDao().delete(novelId)

    suspend fun clearAllUpdateErrors() = database.updateErrorDao().deleteAll()

    suspend fun getAllCategoriesForBackup(): List<CategoryEntity> = categoryDao.getAllCategoriesOnce()

    suspend fun getAllCategoryLinksForBackup(): List<NovelCategoryCrossRef> = categoryDao.getAllCrossRefsOnce()

    /**
     * Restores categories from a backup: each (backupId, name) pair matches an existing category by
     * name (case-insensitive) or creates one; then each (novelId, backupCategoryId) link is added for
     * novels that exist. Existing links are kept.
     */
    suspend fun restoreCategoriesForBackup(categories: List<Pair<Long, String>>, links: List<Pair<String, Long>>,
        hiddenBackupIds: Set<Long> = emptySet()
    ) {
        database.withTransaction {
            val existing = categoryDao.getAllCategoriesOnce().associateBy { it.name.trim().lowercase() }.toMutableMap()
            val idMap = HashMap<Long, Long>()
            for ((backupId, name) in categories) {
                val key = name.trim().lowercase()
                if (key.isEmpty()) continue
                val local = existing[key] ?: CategoryEntity(name = name.trim()).let {
                    val id = categoryDao.insertCategory(it)
                    it.copy(id = id).also { c -> existing[key] = c }
                }
                idMap[backupId] = local.id
                // A hidden category in the backup stays hidden; a visible one never un-hides an existing one.
                if (backupId in hiddenBackupIds && !local.hidden) categoryDao.setHidden(local.id, true)
            }
            val refs = links.mapNotNull { (novelId, backupCat) ->
                val catId = idMap[backupCat] ?: return@mapNotNull null
                if (!novelDao.isNovelInLibrary(novelId)) return@mapNotNull null
                NovelCategoryCrossRef(novelId, catId)
            }
            if (refs.isNotEmpty()) categoryDao.insertCrossRefs(refs)
        }
    }

    /** Adds every category in [categoryIds] to every novel in [novelIds]; existing links are kept. */
    suspend fun addNovelsToCategories(novelIds: Collection<String>, categoryIds: Set<Long>) {
        if (categoryIds.isEmpty()) return
        database.withTransaction {
            for (id in novelIds) setNovelCategories(id, getCategoryIdsForNovel(id) + categoryIds)
        }
    }

    /** Removes every category in [categoryIds] from every novel in [novelIds]. */
    suspend fun removeNovelsFromCategories(novelIds: Collection<String>, categoryIds: Set<Long>) {
        if (categoryIds.isEmpty()) return
        database.withTransaction {
            for (id in novelIds) {
                val current = getCategoryIdsForNovel(id)
                if (current.any { it in categoryIds }) setNovelCategories(id, current - categoryIds)
            }
        }
    }

    /** Sets the shelf status of every novel in [ids] (null clears it). */
    suspend fun setReadingStatus(ids: Collection<String>, status: ReadingStatus?) {
        database.withTransaction { for (id in ids) novelDao.setReadingStatus(id, status?.name) }
    }

    // ============ UPDATES FEED (Phase 6) ============

    fun getRecentUpdates(): kotlinx.coroutines.flow.Flow<List<UpdateEntity>> =
        updateDao.getRecentUpdates()

    suspend fun clearUpdatesFeed() = updateDao.clearAll()


    // ============ READING HISTORY + EXPORT (Phase 7) ============

    suspend fun getReadingHistory(limit: Int = 300): List<HistoryRowData> =
        readingStatDao.getHistoryRows(limit)

    suspend fun getHighlightsForNovelOnce(novelId: String) =
        highlightDao.getHighlightsForNovelOnce(novelId)

    suspend fun getBookmarksForNovelOnce(novelId: String) =
        bookmarkDao.getBookmarksForNovelOnce(novelId)

    // ============ FULL-TEXT SEARCH (v14) ============

    /**
     * Full-text search over all downloaded chapter content.
     *
     * Raw user input is converted to FTS4 MATCH syntax here so the
     * ViewModel never has to know about it: quotes and FTS operators
     * are stripped (a stray `"` or `'` in the input is a MATCH
     * syntax error → SQLiteException), tokens are implicitly ANDed,
     * and the last token gets a `*` so results appear while the
     * user is still typing ("cultiv" matches "cultivation").
     */
    suspend fun searchDownloadedContent(rawQuery: String): List<com.abhinavxt.novelforge.data.database.ChapterSearchResult> {
        val ftsQuery = toFtsMatchQuery(rawQuery) ?: return emptyList()
        return try {
            chapterDao.searchChapterContent(ftsQuery)
        } catch (e: Exception) {
            // Defense in depth: any residual MATCH syntax issue is a
            // "no results", never a crash.
            Logger.e("FTS search failed for query \"$rawQuery\": ${e.message}")
            emptyList()
        }
    }

    /**
     * Local-only chapter content read (no network fallback), for
     * turning a search hit into a jump-to-paragraph target. Search
     * results are downloaded chapters by definition, so this should
     * never miss; returns null defensively if the download was
     * deleted between search and tap.
     */
    suspend fun getDownloadedChapterContent(chapterId: String): String? {
        return chapterDao.getChapterById(chapterId)?.content
    }

    private fun toFtsMatchQuery(raw: String): String? {
        val tokens = raw
            .replace(Regex("[\"'*^\\-:()]"), " ")   // strip MATCH metacharacters
            .split(Regex("\\s+"))
            .filter { it.isNotBlank() }
        if (tokens.isEmpty()) return null

        return tokens.mapIndexed { i, t ->
            if (i == tokens.lastIndex) "$t*" else t
        }.joinToString(" ")
    }

    // ============ CHARACTER CODEX (v16) ============

    fun getCodexNamesFlow(novelId: String) =
        codexDao.getNamesFlow(novelId, com.abhinavxt.novelforge.data.codex.CodexEngine.MIN_OCCURRENCES)

    /** Chunked: SQLite caps variables per statement at 999. */
    suspend fun deleteCodexNames(novelId: String, names: List<String>) {
        names.chunked(500).forEach { codexDao.deleteNames(novelId, it) }
    }

    suspend fun getCodexNamesOnce(novelId: String) = codexDao.getNamesOnce(novelId)

    suspend fun upsertCodexNames(names: List<com.abhinavxt.novelforge.data.database.CodexNameEntity>) =
        codexDao.upsertNames(names)

    suspend fun getCodexScanInfo(novelId: String) = codexDao.getScanInfo(novelId)

    suspend fun saveCodexScanInfo(info: com.abhinavxt.novelforge.data.database.CodexScanInfoEntity) =
        codexDao.saveScanInfo(info)

    /** Tells the widget (and anything else that follows progress) that a book's position or chapters changed. */
    suspend fun notifyProgressChanged(novelId: String) {
        try {
            onProgressSaved?.invoke(novelId)
        } catch (e: Exception) {
            Logger.e("NovelRepository", "widget hook failed", e)
        }
    }

    suspend fun clearCodex(novelId: String) {
        codexDao.clearNames(novelId)
        codexDao.clearScanInfo(novelId)
    }

    /**
     * Chapters where [name] appears, spoiler-capped at
     * [maxChapterNumber]. Phrase-quoted so multi-word names match as
     * a unit; served by the FTS index, no codex-side mention table.
     */
    suspend fun getCodexMentions(
        novelId: String,
        name: String,
        maxChapterNumber: Int
    ): List<com.abhinavxt.novelforge.data.database.CodexMention> {
        val phrase = com.abhinavxt.novelforge.data.codex.CodexEngine.toPhraseQuery(name)
        return try {
            codexDao.getMentions(novelId, phrase, maxChapterNumber)
        } catch (e: Exception) {
            Logger.e("Codex mention lookup failed for \"$name\": ${e.message}")
            emptyList()
        }
    }

    /**
     * Chapter numbers where [name] appears (spoiler-capped) — the
     * relationship graph's raw material. No snippets, so ~25 of
     * these in parallel stay cheap.
     */
    suspend fun getCodexMentionChapterNumbers(
        novelId: String,
        name: String,
        maxChapterNumber: Int
    ): List<Int> {
        val phrase = com.abhinavxt.novelforge.data.codex.CodexEngine.toPhraseQuery(name)
        return try {
            codexDao.getMentionChapterNumbers(novelId, phrase, maxChapterNumber)
        } catch (e: Exception) {
            Logger.e("Codex chapter lookup failed for \"$name\": ${e.message}")
            emptyList()
        }
    }

}

/** The chapter numbered [number], else the last one before it, else the first. Null only for an empty list. */
internal fun closestChapter(chapters: List<Chapter>, number: Int): Chapter? =
    chapters.firstOrNull { it.number == number }
        ?: chapters.filter { it.number < number }.maxByOrNull { it.number }
        ?: chapters.minByOrNull { it.number }

/**
 * A book is over when it is an imported file, its source says it is complete, or the reader marked it
 * Completed and has actually read to the end ([readToEnd]). A shelf status set by hand, with chapters
 * unread, does not make the book over.
 */
internal fun isOver(novel: NovelEntity, readToEnd: Boolean = false): Boolean =
    novel.source == "local" || novel.status.contains("complet", ignoreCase = true) ||
        (novel.readingStatus == ReadingStatus.COMPLETED.name && readToEnd)
