package com.abhinavxt.novelforge.data.merge

import androidx.room.withTransaction
import com.abhinavxt.novelforge.data.NovelRepository
import com.abhinavxt.novelforge.data.UserFacingException
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.claimOutsideLike
import com.abhinavxt.novelforge.data.database.BookmarkEntity
import com.abhinavxt.novelforge.data.database.ChapterEntity
import com.abhinavxt.novelforge.data.database.ChapterReactionEntity
import com.abhinavxt.novelforge.data.database.ContentType
import com.abhinavxt.novelforge.data.database.EntryChapterRow
import com.abhinavxt.novelforge.data.database.HighlightEntity
import com.abhinavxt.novelforge.data.database.MergeChapterEntity
import com.abhinavxt.novelforge.data.database.MergeMemberEntity
import com.abhinavxt.novelforge.data.database.NovelCategoryCrossRef
import com.abhinavxt.novelforge.data.database.NovelEntity
import com.abhinavxt.novelforge.data.model.Novel
import com.abhinavxt.novelforge.data.source.SourceManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/** A merge operation that cannot be done. The message is meant for the user. */
class MergeRefusedException(message: String, val memberIds: List<String> = emptyList()) : UserFacingException(message)

data class MergeOutcome(
    val report: MergeReport,
    val totalChapters: Int,
    /** The target was a library book and was folded into the entry (design D8). */
    val absorbedLibraryBook: Boolean,
    /** Downloaded chapters of the absorbed book that now belong to the entry. */
    val downloadsKept: Int,
    /** Downloaded chapters of the absorbed book dropped because the entry already had that chapter downloaded. */
    val downloadsDiscarded: Int,
    /** False for a preview: nothing was changed because [downloadsDiscarded] needs `confirmDiscardDownloads`. */
    val applied: Boolean = true,
)

data class RefreshOutcome(
    val merged: Boolean,
    val refreshedMembers: List<String>,
    /** memberId to the reason; the member's stored listing was kept. */
    val failedMembers: Map<String, String>,
    val allFailed: Boolean,
    /** Slots that are new in the merged list (not copies of a chapter already there). */
    val newSlots: Int,
    val totalChapters: Int,
)

data class SplitOutcome(val memberId: String, val movedChapters: Int, val totalChapters: Int, val becameOrdinary: Boolean)

/**
 * Data operations of merged entries (docs/state/M17_MERGE.md section 4). Every public operation that writes is one
 * [AppDatabase.withTransaction]; network fetches happen before it, in the caller or via a lambda.
 *
 * Standing rules, because this is user data that is hard to undo:
 * - A chapter row that holds text, or that a bookmark, highlight, stat or the reading position points at, is never
 *   deleted by a rebuild; it is kept and listed after the merged chapters. Only [removeMember] deletes served
 *   rows, and only with `confirmDeleteDownloads` when they hold text.
 * - Rows are re-keyed (every stored chapter id follows, see MergeDao.repoint*), never recreated, so marks survive.
 */
class MergeRepository(
    private val database: AppDatabase,
    private val repository: NovelRepository,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val mergeDao = database.mergeDao()
    private val chapterDao = database.chapterDao()
    private val novelDao = database.novelDao()
    private val progressDao = database.readingProgressDao()
    private val bookmarkDao = database.bookmarkDao()
    private val highlightDao = database.highlightDao()
    private val reactionDao = database.chapterReactionDao()
    private val codexDao = database.codexDao()

    private fun refuse(msg: String): Nothing = throw MergeRefusedException(msg)

    // ============ Reads ============

    suspend fun members(entryId: String): List<MergeMemberEntity> = mergeDao.getMembers(entryId)

    suspend fun isMerged(entryId: String): Boolean = mergeDao.getMembers(entryId).size >= 2

    /** Downloaded chapters of the entry that [memberId] serves (what a remove would delete). */
    suspend fun downloadedServedBy(entryId: String, memberId: String): Int =
        mergeDao.getEntryRows(entryId).count { it.originNovelId == memberId && it.isDownloaded }

    // ============ 4.1 Merge / absorb ============

    /**
     * Adds [target] (its details and chapter list, fetched by the caller) as a member of [entryId]. When [target] is
     * itself a library book it is absorbed like a source move (D8): progress if more recent, bookmarks,
     * highlights, stats, categories, text replacements and downloads join the entry and its row is removed (sync
     * then removes it on other devices, as for a move). If absorbing would discard downloaded text (the entry already
     * has that chapter downloaded) nothing is changed and a preview outcome (`applied = false`, with the count) is
     * returned unless [confirmDiscardDownloads] is true.
     */
    suspend fun mergeInto(entryId: String, target: Novel, confirmDiscardDownloads: Boolean = false): MergeOutcome {
        var absorbedEntity: NovelEntity? = null
        val outcome = database.withTransaction {
            val entry = novelDao.getNovelById(entryId) ?: refuse("The book is no longer in your library.")
            if (target.id == entryId) refuse("That is the same book.")
            if (unsupported(entry)) refuse("Imported, archived and local books can't be merged.")
            if (entry.contentType == ContentType.MANGA || target.contentType == ContentType.MANGA) {
                refuse("Merging comics isn't supported.")
            }
            if (target.id.startsWith("local_")) refuse("Imported books can't be merged.")
            if (target.chapters.isEmpty()) refuse("That source lists no chapters for this book.")
            if (mergeDao.getMember(target.id) != null) refuse("\"${target.title}\" is already part of a merged book.")
            val ownMember = mergeDao.getMember(entryId)
            if (ownMember != null && ownMember.entryId != entryId) refuse("This book is already part of another merged book.")
            val absorbed = novelDao.getNovelById(target.id)
            if (absorbed != null) {
                if (unsupported(absorbed) || absorbed.contentType == ContentType.MANGA) refuse("That book can't be merged.")
                if (mergeDao.getMembers(target.id).isNotEmpty()) refuse("Merging two merged books isn't supported.")
            }
            val now = clock()

            // Library book: which of its downloaded chapters the entry cannot take (it has that chapter downloaded).
            val absorbedKeys = HashMap<String, KeyRef>()
            val absorbedRows = if (absorbed != null) mergeDao.getEntryRows(target.id) else emptyList()
            val move = ArrayList<EntryChapterRow>()
            val discard = ArrayList<EntryChapterRow>()
            if (absorbed != null) {
                absorbedKeys += anchoredRefs(absorbedRows.map { it.id to MergeBuilder.chapterKey(it.chapterNumber, it.title) })
                anchoredRefs(target.chapters.map { it.id to MergeBuilder.chapterKey(it.chapterNumber, it.title) })
                    .forEach { (k, v) -> absorbedKeys.putIfAbsent(k, v) }
                val entryDownloadedKeys = mergeDao.getEntryRows(entryId).filter { it.isDownloaded }
                    .mapNotNull { MergeBuilder.chapterKey(it.chapterNumber, it.title) }.toSet()
                for (r in absorbedRows.filter { it.isDownloaded }) {
                    val k = MergeBuilder.chapterKey(r.chapterNumber, r.title)
                    if (k != null && k in entryDownloadedKeys) discard += r else move += r
                }
                if (discard.isNotEmpty() && !confirmDiscardDownloads) {
                    return@withTransaction MergeOutcome(
                        MergeReport(0, emptyMap(), emptyMap(), 0), chapterDao.getChapterCount(entryId), true, move.size, discard.size, applied = false,
                    )
                }
            }

            // The entry's own listing becomes member 0 the first time.
            if (mergeDao.getMembers(entryId).isEmpty()) {
                val rows = mergeDao.getEntryRows(entryId)
                if (rows.isEmpty()) refuse("This book has no chapters yet.")
                mergeDao.upsertMember(MergeMemberEntity(entryId, entryId, 0, entry.title, entry.author, entry.coverUrl, entry.status, now, now))
                mergeDao.upsertChapters(rows.mapIndexed { i, r ->
                    MergeChapterEntity(entryId, r.id, i, r.number, r.chapterNumber, r.title, r.url)
                })
            }
            val priority = (mergeDao.getMembers(entryId).maxOf { it.priority }) + 1
            mergeDao.upsertMember(MergeMemberEntity(target.id, entryId, priority, target.title, target.author, target.coverUrl, target.status, now, now))
            mergeDao.upsertChapters(listingOf(target))

            // Library book: its downloaded text joins the entry before the list is built, so the builder keeps it.
            if (absorbed != null) {
                val moved = move.map { it.id }.toSet()
                for (r in move) {
                    // MAX_VALUE sorts after the entry's own rows until the build numbers it.
                    mergeDao.moveChapterRow(r.id, target.id, entryId, target.id, Int.MAX_VALUE)
                    if (absorbedKeys[r.id]?.exact == true) mergeDao.setPinned(target.id, r.id, true)
                }
                moveChildren(move.map { it.id }, entryId)
                // Text the entry already has a copy of is dropped (confirmed above); its row then follows the same
                // rule as the other rows. A row something of the user's points at (highlight, bookmark, position) is
                // kept in the entry as a stray row until its marks are remapped; the rest hold ids the build must be
                // free to insert for the entry.
                for (r in discard) { mergeDao.clearChapterText(target.id, r.id); mergeDao.deleteOriginal(r.id) }
                val rest = absorbedRows.filter { it.id !in moved }
                val protectedIds = rest.map { it.id }.chunked(500).flatMap { mergeDao.protectedAmong(it) }.toSet()
                for (r in rest) {
                    if (r.id in protectedIds) {
                        // Its marks stay with the absorbed book until they are remapped (or re-homed) below.
                        mergeDao.moveChapterRow(r.id, target.id, entryId, target.id, Int.MAX_VALUE)
                    } else mergeDao.deleteChapterRow(target.id, r.id)
                }
            }

            // An absorbed book's unnumbered chapters stay hidden like any lower-priority one; their marks are anchored below.
            val built = applyBuild(entryId, noKeep = absorbedRows.map { it.id }.toSet())

            if (absorbed != null) {
                absorbBookData(entryId, entry, absorbed, absorbedRows, absorbedKeys, built.built.rows.map { it.chapterId }.toSet())
                // Marks are on their final rows now; strays nobody points at any more can go.
                sweepStray(entryId, built.built.rows.map { it.chapterId }.toSet(), emptySet(), built.built.rows.size)
                // Glossary: the entry's own terms win; the absorbed book's other terms join (removal deletes its rows).
                val tr = database.translationDao()
                tr.addTerms(tr.getGlossary(absorbed.id).map { it.copy(id = 0, novelId = entryId) })
                codexDao.clearNames(target.id)
                codexDao.clearScanInfo(target.id)
                repository.removeRowsFromLibrary(target.id, keepLike = false)
                absorbedEntity = absorbed
            }
            val total = chapterDao.getChapterCount(entryId)
            // The merge itself must not be announced as new chapters.
            mergeDao.setCounts(entryId, total, total)
            repository.clearCodex(entryId)
            MergeOutcome(built.built.report, total, absorbed != null, move.size, discard.size)
        }
        if (outcome.applied) {
            // The absorbed book's custom cover file is left alone, as a source move leaves it.
            absorbedEntity?.let { repository.cleanupAfterRemoval(it.id) }
            repository.notifyProgressChanged(entryId)
        }
        return outcome
    }

    private fun unsupported(e: NovelEntity) =
        e.id.startsWith("local_") || e.source == "local" || e.sourceUri != null || e.archivedAt != null

    private fun listingOf(n: Novel): List<MergeChapterEntity> = n.chapters.mapIndexed { i, c ->
        MergeChapterEntity(n.id, c.id, i, c.number, c.chapterNumber, c.title, c.url)
    }

    /**
     * Progress, marks, stats, categories, replacements and status of an absorbed book. A chapter without a number is
     * anchored to the nearest previous numbered chapter of its own list (the first numbered one when none precedes it),
     * so nothing falls back to the top of the entry. The entry's position is never moved backwards: the later of the
     * two positions is kept.
     */
    private suspend fun absorbBookData(
        entryId: String, entry: NovelEntity, absorbed: NovelEntity, absorbedRows: List<EntryChapterRow>,
        keyById: Map<String, KeyRef>, listIds: Set<String>,
    ) {
        // Only rows of the merged list are targets; strays kept for their marks are not.
        val rows = mergeDao.getEntryRows(entryId).filter { it.id in listIds }
        val index = SlotIndex(rows)
        val rowIds = rows.map { it.id }.toSet()
        val keyByNumber = absorbedRows.associate { it.number to keyById[it.id] }
        remapMarks(
            bookmarkDao.getBookmarksForNovelOnce(absorbed.id), highlightDao.getHighlightsForNovelOnce(absorbed.id),
            reactionDao.getForNovel(absorbed.id), entryId, rowIds, { id -> keyById[id] }, index,
        )
        // Stats follow their chapter to the slot with the same number, so they don't pin a stray row.
        for (r in absorbedRows) {
            if (r.id in rowIds) continue
            index.slotFor(keyById[r.id]?.key)?.let { mergeDao.repointStats(r.id, it.row.id) }
        }
        val pm = progressDao.getProgress(absorbed.id)
        val pe = progressDao.getProgress(entryId)
        if (pm != null) {
            val row = rows.firstOrNull { it.id == pm.currentChapterId }
            val ref = keyById[pm.currentChapterId] ?: keyByNumber[pm.currentChapterNumber]
            val slot = row?.let { Slot(it, true) } ?: index.slotFor(ref?.key)
            if (slot != null) {
                val better = pe == null || slot.row.number > pe.currentChapterNumber ||
                    (slot.row.number == pe.currentChapterNumber && pm.lastReadAt > pe.lastReadAt)
                if (better) {
                    progressDao.saveProgress(pm.copy(
                        novelId = entryId, currentChapterId = slot.row.id, currentChapterNumber = slot.row.number,
                        paragraphIndex = if (slot.exact && (row != null || ref?.exact != false)) pm.paragraphIndex else 0,
                    ))
                }
            }
        }
        progressDao.deleteProgress(absorbed.id)
        novelDao.moveReadingStats(absorbed.id, entryId)
        novelDao.moveTextReplacements(absorbed.id, entryId)
        val cats = database.categoryDao().getCategoryIdsForNovel(absorbed.id)
        if (cats.isNotEmpty()) database.categoryDao().insertCrossRefs(cats.map { NovelCategoryCrossRef(entryId, it) })
        if (entry.readingStatus == null && absorbed.readingStatus != null) novelDao.setReadingStatus(entryId, absorbed.readingStatus)
        if (!entry.liked && absorbed.liked) novelDao.setLiked(entryId, true)
        if (entry.rating == 0 && absorbed.rating != 0) novelDao.setRating(entryId, absorbed.rating)
    }

    // ============ 4.2 Refresh ============

    /**
     * Fetches every member with [fetchMember] (in parallel, outside any transaction), then replaces the listings
     * that succeeded and rebuilds. A member that fails, returns nothing, or whose chapters no longer line up
     * keeps its stored listing and gets `lastError`. Slots already in the list never switch member (D3), so
     * downloaded chapters keep their text. Recording an update error when every member failed is the caller's.
     */
    suspend fun refreshEntry(entryId: String, fetchMember: suspend (memberId: String) -> Novel?): RefreshOutcome {
        val members = mergeDao.getMembers(entryId)
        if (members.size < 2) return RefreshOutcome(false, emptyList(), emptyMap(), false, 0, 0)
        val fetched: List<Pair<String, Result<Novel?>>> = coroutineScope {
            members.map { m ->
                async {
                    m.memberId to try {
                        Result.success(fetchMember(m.memberId))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Result.failure(e)
                    }
                }
            }.awaitAll()
        }
        return applyFetched(entryId, fetched.toMap()).also { if (it.merged) repository.notifyProgressChanged(entryId) }
    }

    /** One member's fresh listing, e.g. from a detail screen that just loaded it. Routes a single-source write into the merge. */
    suspend fun applyMemberListing(entryId: String, novel: Novel): RefreshOutcome =
        applyFetched(entryId, mapOf(novel.id to Result.success(novel))).also { if (it.merged) repository.notifyProgressChanged(entryId) }

    private suspend fun applyFetched(entryId: String, fetched: Map<String, Result<Novel?>>): RefreshOutcome =
        database.withTransaction {
            val members = mergeDao.getMembers(entryId)
            if (members.size < 2) return@withTransaction RefreshOutcome(false, emptyList(), emptyMap(), false, 0, 0)
            val now = clock()
            val refreshed = ArrayList<String>()
            val failed = LinkedHashMap<String, String>()
            val previous = HashMap<String, List<MergeChapterEntity>>()
            for ((id, result) in fetched) {
                val m = members.firstOrNull { it.memberId == id } ?: continue
                val novel = result.getOrNull()
                when {
                    result.isFailure -> failed[id] = result.exceptionOrNull()?.message ?: "Couldn't load"
                    novel == null || novel.chapters.isEmpty() -> failed[id] = "The source returned no chapters"
                    else -> {
                        val old = mergeDao.getChapters(id)
                        previous[id] = old
                        val pinned = old.filter { it.pinned }.map { it.chapterId }.toSet()
                        mergeDao.deleteChapters(id)
                        mergeDao.upsertChapters(listingOf(novel).map { it.copy(pinned = it.chapterId in pinned) })
                        mergeDao.markFetched(id, novel.title, novel.author, novel.coverUrl, novel.status, now)
                        refreshed += m.memberId
                    }
                }
            }
            var built: BuildResult
            try {
                built = applyBuild(entryId)
            } catch (e: MergeRefusedException) {
                // Nothing was written by the failed build; put the listings that no longer line up back.
                for (id in e.memberIds) {
                    previous[id]?.let { mergeDao.deleteChapters(id); mergeDao.upsertChapters(it) }
                    refreshed.remove(id)
                    failed[id] = "Its chapters no longer line up with the others"
                }
                built = applyBuild(entryId)
            }
            for ((id, msg) in failed) mergeDao.setError(id, msg)
            val total = chapterDao.getChapterCount(entryId)
            RefreshOutcome(true, refreshed, failed, refreshed.isEmpty() && failed.size >= members.size, built.insertedSlots, total)
        }

    // ============ 4.5 Priority and pins ============

    /**
     * Reorders the members ([orderedMemberIds], highest priority first; must be exactly the current members). With
     * [applyToExisting] every slot that is not downloaded and not pinned is re-picked from the new order (its
     * row is re-keyed with every reference); without it only chapters listed from now on follow the order.
     */
    suspend fun setPriority(entryId: String, orderedMemberIds: List<String>, applyToExisting: Boolean) {
        database.withTransaction {
            val members = mergeDao.getMembers(entryId)
            if (members.size < 2 || members.map { it.memberId }.toSet() != orderedMemberIds.toSet() ||
                orderedMemberIds.size != orderedMemberIds.toSet().size
            ) refuse("The order doesn't match the sources of this book.")
            orderedMemberIds.forEachIndexed { i, id -> mergeDao.setPriority(id, i) }
            val pinnedIds = members.flatMap { mergeDao.getChapters(it.memberId) }.filter { it.pinned }.map { it.chapterId }.toSet()
            applyBuild(entryId, repick = { r -> applyToExisting && !r.isDownloaded && r.chapterId !in pinnedIds })
        }
        repository.notifyProgressChanged(entryId)
    }

    /**
     * "Read from this source" for one chapter: pins [chapterId] of [memberId] for its chapter number and re-keys the
     * slot to it. A slot that holds downloaded text from another member is refused unless [deleteDownload]
     * is true, in which case that text (and its translation backup) is deleted first.
     */
    suspend fun pin(entryId: String, memberId: String, chapterId: String, deleteDownload: Boolean = false) {
        database.withTransaction {
            val member = mergeDao.getMember(memberId)
            if (member == null || member.entryId != entryId) refuse("That source isn't part of this book.")
            val chapter = mergeDao.getChapters(memberId).firstOrNull { it.chapterId == chapterId }
                ?: refuse("That source doesn't list this chapter.")
            val key = MergeBuilder.chapterKey(chapter.numberDecimal, chapter.title)
                ?: refuse("This chapter has no number to line it up by.")
            val rows = mergeDao.getEntryRows(entryId)
            val slotRows = rows.filter { MergeBuilder.chapterKey(it.chapterNumber, it.title) == key }
            val foreign = slotRows.filter { (it.originNovelId ?: entryId) != memberId }
            val downloaded = foreign.filter { it.isDownloaded }
            if (downloaded.isNotEmpty()) {
                if (!deleteDownload) refuse("This chapter is downloaded from another source. Delete that download first.")
                downloaded.forEach { mergeDao.clearChapterText(entryId, it.id); mergeDao.deleteOriginal(it.id) }
            }
            for (m in mergeDao.getMembers(entryId)) {
                for (c in mergeDao.getChapters(m.memberId)) {
                    if (c.pinned && MergeBuilder.chapterKey(c.numberDecimal, c.title) == key) mergeDao.setPinned(m.memberId, c.chapterId, false)
                }
            }
            mergeDao.setPinned(memberId, chapterId, true)
            val foreignIds = foreign.map { it.id }.toSet()
            applyBuild(entryId, repick = { it.chapterId in foreignIds })
        }
        repository.notifyProgressChanged(entryId)
    }

    /** Clears a pin. The slot keeps its current member (slots are sticky); only future re-picks change. */
    suspend fun unpin(entryId: String, memberId: String, chapterId: String) {
        database.withTransaction {
            if (mergeDao.getMember(memberId)?.entryId == entryId) mergeDao.setPinned(memberId, chapterId, false)
        }
    }

    // ============ 4.6 Split off and remove ============

    /**
     * Turns [memberId] back into its own library book (lossless unmerge). Rows it serves move to it with their ids,
     * text, bookmarks, highlights, stats and queue entries; its other chapters are inserted undownloaded. Slots it
     * served get a replacement from a remaining member. The new book has `addedToLibraryAt = now`, so a sync
     * tombstone left by an earlier absorb cannot delete it. [sourceName] defaults to the plugin's name.
     */
    suspend fun splitOff(entryId: String, memberId: String, sourceName: String? = null): SplitOutcome =
        detach(entryId, memberId, asBook = true, sourceName = sourceName, confirmDeleteDownloads = false)

    /**
     * Drops [memberId] from the entry. Rows it served are deleted; if any hold text, [confirmDeleteDownloads] must be
     * true (see [downloadedServedBy]). Bookmarks and highlights on those rows move to the same chapter number from
     * another source, or the nearest one.
     */
    suspend fun removeMember(entryId: String, memberId: String, confirmDeleteDownloads: Boolean = false): SplitOutcome =
        detach(entryId, memberId, asBook = false, sourceName = null, confirmDeleteDownloads = confirmDeleteDownloads)

    private suspend fun detach(
        entryId: String, memberId: String, asBook: Boolean, sourceName: String?, confirmDeleteDownloads: Boolean,
    ): SplitOutcome = database.withTransaction {
        val entry = novelDao.getNovelById(entryId) ?: refuse("The book is no longer in your library.")
        if (memberId == entryId) refuse("The main source can't be split off or removed yet. Move it to the lowest priority instead.")
        val member = mergeDao.getMember(memberId)
        if (member == null || member.entryId != entryId) refuse("That source isn't part of this book.")
        if (asBook && novelDao.getNovelById(memberId) != null) refuse("\"${member.title}\" is already in your library.")
        val listing = mergeDao.getChapters(memberId)
        val rows = mergeDao.getEntryRows(entryId)
        val served = rows.filter { it.originNovelId == memberId }
        val servedIds = served.map { it.id }.toSet()
        val keyRefs = anchoredRefs(rows.map { it.id to MergeBuilder.chapterKey(it.chapterNumber, it.title) })
        val downloadedCount = served.count { it.isDownloaded }
        if (!asBook && downloadedCount > 0 && !confirmDeleteDownloads) {
            refuse("$downloadedCount downloaded chapters from this source would be deleted.")
        }
        val now = clock()
        val ownNumber = listing.associate { it.chapterId to it.number }
        val progress = progressDao.getProgress(entryId)
        val positionMoves = progress != null && progress.currentChapterId in servedIds

        if (asBook) {
            val count = maxOf(listing.size, served.size)
            novelDao.insertNovel(NovelEntity(
                id = memberId, title = member.title, author = member.author, coverUrl = member.coverUrl, description = "",
                source = sourceName ?: runCatching { SourceManager.getSourceFromNovelId(memberId)?.name }.getOrNull() ?: "",
                status = member.status, totalChapters = count, addedToLibraryAt = now, lastUpdatedAt = now,
                previousTotalChapters = count, readingStatus = entry.readingStatus, liked = entry.liked, rating = entry.rating,
                language = entry.language, contentType = entry.contentType,
            ))
            database.claimOutsideLike(memberId)
            var extra = (listing.maxOfOrNull { it.number } ?: 0)
            for (r in served) {
                mergeDao.moveChapterRow(r.id, entryId, memberId, null, ownNumber[r.id] ?: ++extra)
            }
            moveChildren(served.map { it.id }, memberId)
            chapterDao.insertChaptersIfAbsent(listing.map {
                ChapterEntity(id = it.chapterId, novelId = memberId, number = it.number, title = it.title, url = it.url,
                    chapterNumber = it.numberDecimal, fetchedAt = now)
            })
            mergeDao.syncBookmarkNumbers(memberId)
            mergeDao.syncHighlightNumbers(memberId)
            mergeDao.syncQueueNumbers(memberId)
            val cats = database.categoryDao().getCategoryIdsForNovel(entryId)
            if (cats.isNotEmpty()) database.categoryDao().insertCrossRefs(cats.map { NovelCategoryCrossRef(memberId, it) })
            if (positionMoves) {
                val cur = chapterDao.getChapterById(progress!!.currentChapterId)
                progressDao.saveProgress(progress.copy(novelId = memberId, currentChapterNumber = cur?.number ?: progress.currentChapterNumber))
            }
        }

        mergeDao.deleteChapters(memberId)
        mergeDao.deleteMember(memberId)
        val built = applyBuild(entryId, exclude = if (asBook) emptySet() else servedIds).built

        // The entry's position or marks that sat on a row that left: same chapter number from another source, else nearest.
        val finalRows = mergeDao.getEntryRows(entryId).filter { it.id !in servedIds || asBook }
        val index = SlotIndex(finalRows)
        if (positionMoves) {
            // The copy given to the split-off book was saved under its own id; the entry's row is still the original.
            val slot = index.slotFor(keyRefs[progress!!.currentChapterId]?.key)
            if (slot != null) {
                progressDao.saveProgress(progress.copy(
                    currentChapterId = slot.row.id, currentChapterNumber = slot.row.number, paragraphIndex = 0))
            }
        }
        if (!asBook) {
            val sb = bookmarkDao.getBookmarksForNovelOnce(entryId).filter { it.chapterId in servedIds }
            val sh = highlightDao.getHighlightsForNovelOnce(entryId).filter { it.chapterId in servedIds }
            val sr = reactionDao.getForNovel(entryId).filter { it.chapterId in servedIds }
            remapMarks(sb, sh, sr, entryId, finalRows.map { it.id }.toSet(), { keyRefs[it] }, index)
            // The member is gone: its rows go with it, unless a highlight or bookmark still points at one (a
            // highlight whose offsets fit no other chapter). Those stay, without their text, listed after the others.
            for (r in served) {
                mergeDao.clearChapterText(entryId, r.id)
                mergeDao.deleteQueueRow(r.id)
                mergeDao.deleteOriginal(r.id)
            }
            sweepStray(entryId, built.rows.map { it.chapterId }.toSet(), emptySet(), built.rows.size)
        }

        var ordinary = false
        val remaining = mergeDao.getMembers(entryId)
        if (remaining.size <= 1) {
            ordinary = true
            remaining.forEach { mergeDao.deleteChapters(it.memberId); mergeDao.deleteMember(it.memberId) }
            mergeDao.clearOrigins(entryId)
        }
        val total = chapterDao.getChapterCount(entryId)
        mergeDao.setCounts(entryId, total, minOf(total, entry.previousTotalChapters))
        repository.clearCodex(entryId)
        SplitOutcome(memberId, served.size, total, ordinary)
    }.also {
        repository.notifyProgressChanged(entryId)
        if (asBook) repository.notifyProgressChanged(memberId)
    }

    // ============ Shared: build, apply, rekey, renumber ============

    private class BuildResult(val built: MergeResult.Built, val insertedSlots: Int)

    private suspend fun loadMembers(entryId: String): List<MergeMember> =
        mergeDao.getMembers(entryId).map { m ->
            val chapters = mergeDao.getChapters(m.memberId)
            MergeMember(
                m.memberId,
                chapters.map { MergeChapter(it.chapterId, it.numberDecimal, it.title) },
                chapters.filter { it.pinned }.map { it.chapterId }.toSet(),
            )
        }

    /**
     * Builds the merged list from the stored member listings and writes the difference. Must run inside a
     * transaction. Throws [MergeRefusedException] before writing anything when a member's chapters don't line up.
     *
     * [repick]: existing rows the builder should treat as unknown, so their slot is picked again by priority/pin;
     * each is re-keyed onto the new winner of its chapter number. [exclude]: rows leaving the entry (removed member).
     */
    private suspend fun applyBuild(
        entryId: String,
        repick: (ExistingRow) -> Boolean = { false },
        exclude: Set<String> = emptySet(),
        noKeep: Set<String> = emptySet(),
    ): BuildResult {
        val members = loadMembers(entryId)
        val rowsNow = mergeDao.getEntryRows(entryId).filter { it.id !in exclude }
        val protectedNow = rowsNow.map { it.id }.chunked(500).flatMap { mergeDao.protectedAmong(it) }.toSet()
        val all = rowsNow.map {
            ExistingRow(it.id, it.originNovelId ?: entryId, it.number, it.isDownloaded, it.title, it.chapterNumber, keep = it.id in protectedNow && it.id !in noKeep)
        }
        // Only a numbered row whose number some member still lists can be re-picked; any other stays where it is.
        val listedKeys = members.flatMap { m -> m.chapters.mapNotNull { MergeBuilder.chapterKey(it.chapterNumber, it.title) } }.toSet()
        val repicked = all.filter { r ->
            repick(r) && MergeBuilder.chapterKey(r.chapterNumber, r.title)?.let { it in listedKeys } == true
        }
        val repickedIds = repicked.map { it.chapterId }.toSet()
        val built = when (val result = MergeBuilder.build(members, all.filter { it.chapterId !in repickedIds })) {
            is MergeResult.Refused -> throw MergeRefusedException(
                "Can't line up chapters from ${result.memberIds.joinToString()}: its chapters have no usable numbers.", result.memberIds)
            is MergeResult.Built -> result
        }
        val listing = HashMap<Pair<String, String>, MergeChapterEntity>()
        for (m in members) mergeDao.getChapters(m.memberId).forEach { listing[m.memberId to it.chapterId] = it }
        val outIds = built.rows.map { it.chapterId }.toSet()

        // Re-key: the builder's own (a slot won by another member) plus the forced re-picks.
        val rekeys = built.diff.rekeyed.toMutableList()
        if (repicked.isNotEmpty()) {
            val keptIds = all.map { it.chapterId }.toSet() - repickedIds
            val claimed = HashSet<String>()
            for (r in repicked) {
                val key = MergeBuilder.chapterKey(r.chapterNumber, r.title) ?: continue
                val target = built.rows.firstOrNull { it.key == key && it.chapterId !in keptIds && it.chapterId !in claimed } ?: continue
                claimed += target.chapterId
                if (target.chapterId != r.chapterId) rekeys += Rekey(r.chapterId, target.chapterId, target.memberId)
            }
        }
        for (rk in rekeys) rekeyChapter(entryId, rk, listing)

        // Rows of the merged list that have no row yet; ids are the serving member's own, so an ignoring insert is safe.
        val now = clock()
        chapterDao.insertChaptersIfAbsent(built.rows.mapNotNull { r ->
            val mc = listing[r.memberId to r.chapterId] ?: return@mapNotNull null
            ChapterEntity(
                id = r.chapterId, novelId = entryId, number = r.number, title = mc.title, url = mc.url,
                chapterNumber = mc.numberDecimal, fetchedAt = now,
                originNovelId = r.memberId.takeIf { it != entryId },
            )
        })
        val before = rowsNow.associateBy { it.id }
        var changed = rekeys.isNotEmpty()
        // Existing chapters moved, left or were re-keyed; plain appended chapters keep the codex valid.
        var existingMoved = rekeys.isNotEmpty()
        for (r in built.rows) {
            val mc = listing[r.memberId to r.chapterId]
            val old = before[r.chapterId]
            // Listing fields of rows that are already there follow the source; text and download state are not touched.
            if (mc != null && old != null) chapterDao.updateChapterListing(r.chapterId, r.number, mc.title, mc.url, mc.numberDecimal, null)
            else mergeDao.setNumber(entryId, r.chapterId, r.number)
            if (old == null || old.number != r.number) changed = true
            if (old != null && old.number != r.number) existingMoved = true
        }

        // Rows that fell out of the list: deleted only when nothing of the user's depends on them.
        if (sweepStray(entryId, outIds, exclude, built.rows.size)) { changed = true; existingMoved = true }

        if (changed) {
            // Numbers stored beside chapter ids follow the chapter rows (design 4.4). Recap and vocabulary keep the
            // number they had when written; they are history, not pointers.
            mergeDao.syncBookmarkNumbers(entryId)
            mergeDao.syncHighlightNumbers(entryId)
            mergeDao.syncQueueNumbers(entryId)
            progressDao.resyncChapterNumber(entryId)
        }
        // Same full reset the codex rescan uses, so the next scan neither double counts nor leaks spoilers.
        if (existingMoved) repository.clearCodex(entryId)
        val total = chapterDao.getChapterCount(entryId)
        novelDao.getNovelById(entryId)?.let { mergeDao.setCounts(entryId, total, it.previousTotalChapters) }
        val inserted = built.rows.count { it.chapterId !in before && rekeys.none { k -> k.newChapterId == it.chapterId } }
        return BuildResult(built, inserted)
    }

    /**
     * Rows of [entryId] that are not in [outIds]: deleted unless text or something of the user's (bookmark, highlight,
     * stat, position) depends on them, in which case they are kept and numbered after the list, in their old order.
     * Returns whether any row was touched.
     */
    private suspend fun sweepStray(entryId: String, outIds: Set<String>, exclude: Set<String>, listSize: Int): Boolean {
        val stray = mergeDao.getEntryRows(entryId).filter { it.id !in outIds && it.id !in exclude }
        if (stray.isEmpty()) return false
        val protectedIds = stray.map { it.id }.chunked(500).flatMap { mergeDao.protectedAmong(it) }.toSet()
        var next = listSize
        for (s in stray) {
            if (s.id in protectedIds) mergeDao.setNumber(entryId, s.id, ++next)
            else { mergeDao.deleteQueueRow(s.id); mergeDao.deleteOriginal(s.id); mergeDao.deleteChapterRow(entryId, s.id) }
        }
        return true
    }

    /**
     * Moves everything that points at row [Rekey.oldChapterId] onto [Rekey.newChapterId]: bookmarks, highlights,
     * reading position, stats, download queue, formatting, translation originals, comic pages. A row with text is
     * never re-keyed (its text belongs to its source). When the new row already exists, the old one is merged
     * into it and removed.
     */
    private suspend fun rekeyChapter(entryId: String, rk: Rekey, listing: Map<Pair<String, String>, MergeChapterEntity>) {
        val mc = listing[rk.newMemberId to rk.newChapterId] ?: return
        val old = rk.oldChapterId
        val new = rk.newChapterId
        if (chapterDao.isDownloaded(old) != false) return // has text (or no row): left alone, the stray pass keeps it
        mergeDao.repointBookmarks(old, new, mc.url, mc.title)
        mergeDao.repointHighlights(old, new, mc.title)
        reactionDao.repoint(old, new)
        mergeDao.repointProgress(old, new)
        mergeDao.repointStats(old, new)
        mergeDao.repointQueue(old, new, mc.url, mc.title)
        mergeDao.repointFormatting(old, new)
        mergeDao.repointOriginals(old, new)
        mergeDao.repointPages(old, new)
        if (chapterDao.isDownloaded(new) != null) {
            mergeDao.deleteChapterRow(entryId, old)
        } else {
            mergeDao.renameChapter(entryId, old, new, mc.url, mc.title, mc.numberDecimal, rk.newMemberId.takeIf { it != entryId })
        }
    }

    /**
     * Re-keys one chapter row of [entryId] onto [newChapterId] of [newMemberId] with every reference
     * (the shared helper of design 4.4). Rows that hold text are left alone.
     */
    suspend fun rekey(entryId: String, oldChapterId: String, newMemberId: String, newChapterId: String) {
        database.withTransaction {
            if (chapterDao.getChapterById(oldChapterId)?.novelId != entryId) refuse("That chapter isn't part of this book.")
            if (mergeDao.getMember(newMemberId)?.entryId != entryId) refuse("That source isn't part of this book.")
            val listing = mergeDao.getChapters(newMemberId).associateBy { newMemberId to it.chapterId }
            rekeyChapter(entryId, Rekey(oldChapterId, newChapterId, newMemberId), listing)
            mergeDao.syncBookmarkNumbers(entryId)
            mergeDao.syncHighlightNumbers(entryId)
        }
        repository.notifyProgressChanged(entryId)
    }

    // ============ Marks ============

    /** A chapter's number key; [exact] is false when it was borrowed from a neighbour (the chapter has no number). */
    private class KeyRef(val key: Double?, val exact: Boolean)

    /** Keys in list order; an unnumbered item takes the previous numbered key, else the first numbered one. */
    private fun anchoredRefs(items: List<Pair<String, Double?>>): Map<String, KeyRef> {
        val out = LinkedHashMap<String, KeyRef>()
        val first = items.firstNotNullOfOrNull { it.second }
        var last: Double? = null
        for ((id, k) in items) {
            if (k != null) last = k
            out[id] = KeyRef(k ?: last ?: first, k != null)
        }
        return out
    }

    private class Slot(val row: EntryChapterRow, val exact: Boolean)

    /** Chapter-number lookup over the final rows: same key, else the nearest lower one, else the first. */
    private class SlotIndex(rows: List<EntryChapterRow>) {
        private val keyed = rows.mapNotNull { r -> MergeBuilder.chapterKey(r.chapterNumber, r.title)?.let { it to r } }
            .sortedBy { it.first }
        private val first = rows.minByOrNull { it.number }

        fun slotFor(key: Double?): Slot? {
            if (key != null) {
                keyed.firstOrNull { it.first == key }?.let { return Slot(it.second, true) }
                keyed.lastOrNull { it.first < key }?.let { return Slot(it.second, false) }
            }
            return keyed.firstOrNull()?.let { Slot(it.second, false) } ?: first?.let { Slot(it, false) }
        }
    }

    /**
     * Points foreign bookmarks and highlights at the entry. Marks on a chapter that is in [rowIds] only change
     * novel; others go to the slot with the same chapter number (position kept) or the nearest (paragraph 0 for
     * bookmarks; a highlight's offsets belong to other text, so it stays where it was, like a source move).
     */
    private suspend fun remapMarks(
        bookmarks: List<BookmarkEntity>, highlights: List<HighlightEntity>, reactions: List<ChapterReactionEntity>,
        entryId: String, rowIds: Set<String>,
        keyOf: (chapterId: String) -> KeyRef?, index: SlotIndex,
    ) {
        for (b in bookmarks) {
            if (b.chapterId in rowIds) { bookmarkDao.insertBookmarkReplace(b.copy(novelId = entryId)); continue }
            val ref = keyOf(b.chapterId)
            val slot = index.slotFor(ref?.key)?.let { Slot(it.row, it.exact && ref?.exact != false) }
            bookmarkDao.insertBookmarkReplace(
                if (slot == null) b.copy(novelId = entryId)
                else b.copy(
                    novelId = entryId, chapterId = slot.row.id, chapterUrl = slot.row.url, chapterNumber = slot.row.number,
                    chapterTitle = slot.row.title,
                    paragraphIndex = if (slot.exact || b.paragraphIndex == -1) b.paragraphIndex else 0,
                )
            )
        }
        for (h in highlights) {
            if (h.chapterId in rowIds) { highlightDao.insertHighlightReplace(h.copy(novelId = entryId)); continue }
            val ref = keyOf(h.chapterId)
            val slot = index.slotFor(ref?.key)?.takeIf { it.exact && ref?.exact != false }
            highlightDao.insertHighlightReplace(
                if (slot == null) h.copy(novelId = entryId)
                else h.copy(novelId = entryId, chapterId = slot.row.id, chapterNumber = slot.row.number, chapterTitle = slot.row.title)
            )
        }
        // A reaction is one per chapter: it follows an exact slot (replacing that chapter's own), else stays put.
        for (r in reactions) {
            val slot = if (r.chapterId in rowIds) null else {
                val ref = keyOf(r.chapterId)
                index.slotFor(ref?.key)?.takeIf { it.exact && ref?.exact != false }
            }
            if (slot != null) reactionDao.delete(r.chapterId)
            reactionDao.upsert(r.copy(novelId = entryId, chapterId = slot?.row?.id ?: r.chapterId))
        }
    }

    /** Re-points every table that keys on a chapter id to a different novel (rows moving between entry and member). */
    private suspend fun moveChildren(ids: List<String>, to: String) {
        for (chunk in ids.chunked(500)) {
            mergeDao.moveBookmarksOfChapters(chunk, to)
            mergeDao.moveHighlightsOfChapters(chunk, to)
            reactionDao.moveOfChapters(chunk, to)
            mergeDao.moveStatsOfChapters(chunk, to)
            mergeDao.moveQueueOfChapters(chunk, to)
            mergeDao.moveFormattingOfChapters(chunk, to)
            mergeDao.moveOriginalsOfChapters(chunk, to)
            mergeDao.movePagesOfChapters(chunk, to)
        }
    }
}
