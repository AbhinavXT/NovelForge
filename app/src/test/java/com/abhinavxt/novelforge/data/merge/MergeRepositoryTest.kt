package com.abhinavxt.novelforge.data.merge

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.NovelRepository
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.BookmarkEntity
import com.abhinavxt.novelforge.data.database.CategoryEntity
import com.abhinavxt.novelforge.data.database.ChapterEntity
import com.abhinavxt.novelforge.data.database.ChapterFormattingEntity
import com.abhinavxt.novelforge.data.database.ChapterOriginalEntity
import com.abhinavxt.novelforge.data.database.DownloadQueueEntity
import com.abhinavxt.novelforge.data.database.HighlightEntity
import com.abhinavxt.novelforge.data.database.MangaPageEntity
import com.abhinavxt.novelforge.data.database.MergeChapterEntity
import com.abhinavxt.novelforge.data.database.MergeMemberEntity
import com.abhinavxt.novelforge.data.database.NovelCategoryCrossRef
import com.abhinavxt.novelforge.data.database.NovelEntity
import com.abhinavxt.novelforge.data.database.ReadingProgressEntity
import com.abhinavxt.novelforge.data.database.ReadingStatEvent
import com.abhinavxt.novelforge.data.model.Chapter
import com.abhinavxt.novelforge.data.model.Novel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MergeRepositoryTest {
    private lateinit var db: AppDatabase
    private lateinit var repo: NovelRepository
    private lateinit var merge: MergeRepository
    private var now = 10_000L

    private val E = "rr_1"
    private val M = "nb_9"

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).allowMainThreadQueries().build()
        repo = NovelRepository(db)
        merge = MergeRepository(db, repo) { now }
    }

    @After
    fun tearDown() = db.close()

    // ── helpers ─────────────────────────────────────────────

    private fun cid(novel: String, n: Int) = "$novel:c$n"
    private fun chapters(novel: String, nums: IntRange) = nums.mapIndexed { i, n ->
        Chapter(id = cid(novel, n), number = i + 1, title = "Chapter $n", url = "https://$novel/$n")
    }
    private fun novel(id: String, nums: IntRange, title: String = "Book") =
        Novel(id, title, "Au", null, "d", "src", "Ongoing", chapters(id, nums))

    private fun entity(id: String, added: Long = 1000L) = NovelEntity(
        id = id, title = "Book", author = "Au", coverUrl = null, description = "d", source = "src", status = "Ongoing",
        totalChapters = 0, addedToLibraryAt = added,
    )

    /** A library book with chapters [nums] (all undownloaded) of [id]. */
    private suspend fun seed(id: String, nums: IntRange, added: Long = 1000L) {
        db.novelDao().insertNovel(entity(id, added).copy(totalChapters = nums.count(), previousTotalChapters = nums.count()))
        db.chapterDao().insertChapters(chapters(id, nums).map {
            ChapterEntity(id = it.id, novelId = id, number = it.number, title = it.title, url = it.url)
        })
    }

    private suspend fun download(id: String, text: String = "text of $id") {
        val c = db.chapterDao().getChapterById(id)!!
        db.chapterDao().insertChapter(c.copy(isDownloaded = true, content = text, downloadedAt = 1L))
    }

    private suspend fun bookmark(novelId: String, chapterId: String, number: Int, para: Int = 3) =
        db.bookmarkDao().insertBookmark(BookmarkEntity(
            novelId = novelId, chapterId = chapterId, chapterUrl = "old-url", chapterNumber = number,
            chapterTitle = "old", paragraphIndex = para, textSnippet = "s",
        ))

    private suspend fun highlight(novelId: String, chapterId: String, number: Int) =
        db.highlightDao().insertHighlight(HighlightEntity(
            novelId = novelId, chapterId = chapterId, chapterNumber = number, chapterTitle = "old",
            paragraphIndex = 2, startOffset = 1, endOffset = 4, selectedText = "abc",
        ))

    private suspend fun rows(entry: String) = db.mergeDao().getEntryRows(entry)
    private suspend fun ids(entry: String) = rows(entry).map { it.id }

    private fun scalar(sql: String): Long =
        db.openHelper.readableDatabase.query(sql).use { it.moveToFirst(); it.getLong(0) }

    private fun refused(block: suspend () -> Unit): MergeRefusedException {
        try {
            runBlocking { block() }
        } catch (e: MergeRefusedException) {
            return e
        }
        fail("expected a refusal")
        throw IllegalStateException()
    }

    // ── merge ───────────────────────────────────────────────

    @Test
    fun absorbingALikedLibraryBook_leavesNoLikedBooksRowAndLikesTheEntry() = runBlocking {
        seed(E, 1..3)
        seed(M, 2..5)
        db.novelDao().setLiked(M, true)
        assertTrue(merge.mergeInto(E, novel(M, 2..5)).absorbedLibraryBook)
        assertNull(db.likedBookDao().get(M))
        assertEquals(true, db.novelDao().getNovelById(E)!!.liked)
    }

    @Test
    fun splittingOffABook_claimsAnOutsideLikeRow() = runBlocking {
        seed(E, 1..3)
        merge.mergeInto(E, novel(M, 2..5))
        db.likedBookDao().put(com.abhinavxt.novelforge.data.database.LikedBookEntity(M, "s", "T", "A", null, "NOVEL", null, 1))
        merge.splitOff(E, M)
        assertEquals(true, db.novelDao().getNovelById(M)!!.liked)
        assertNull(db.likedBookDao().get(M))
    }

    @Test
    fun mergeTwoListings_extendsTheEntryAndRecordsMembers() = runBlocking {
        seed(E, 1..3)
        download(cid(E, 2))
        val out = merge.mergeInto(E, novel(M, 2..5))

        assertFalse(out.absorbedLibraryBook)
        assertEquals(5, out.totalChapters)
        assertEquals(listOf(cid(E, 1), cid(E, 2), cid(E, 3), cid(M, 4), cid(M, 5)), ids(E))
        assertEquals((1..5).toList(), rows(E).map { it.number })
        assertEquals(listOf(null, null, null, M, M), rows(E).map { it.originNovelId })
        // The entry's own downloaded text is untouched.
        assertEquals("text of ${cid(E, 2)}", db.chapterDao().getChapterById(cid(E, 2))!!.content)
        val members = db.mergeDao().getMembers(E)
        assertEquals(listOf(E, M), members.map { it.memberId })
        assertEquals(listOf(0, 1), members.map { it.priority })
        assertEquals(3, db.mergeDao().getChapters(E).size)
        assertEquals(4, db.mergeDao().getChapters(M).size)
        val n = db.novelDao().getNovelById(E)!!
        assertEquals(5, n.totalChapters)
        assertEquals(5, n.previousTotalChapters) // the merge is not announced as new chapters
        assertNull(db.novelDao().getNovelById(M))
    }

    @Test
    fun mergeRefusesAMemberWhoseChaptersHaveNoNumbers_andWritesNothing() = runBlocking {
        seed(E, 1..3)
        val bad = Novel(M, "Book", "Au", null, "d", "src", "Ongoing",
            (1..4).map { Chapter("$M:x$it", it, "Untitled part", "u$it") })
        val e = refused { merge.mergeInto(E, bad) }
        assertTrue(e.memberIds.contains(M))
        assertTrue(db.mergeDao().getMembers(E).isEmpty())
        assertTrue(db.mergeDao().getChapters(E).isEmpty())
        assertEquals(3, ids(E).size)
    }

    @Test
    fun mergeRefusals() = runBlocking {
        seed(E, 1..3)
        refused { merge.mergeInto(E, novel(E, 1..3)) }                       // itself
        refused { merge.mergeInto(E, novel(M, 1..2).copy(contentType = "MANGA")) } // comics
        refused { merge.mergeInto(E, novel(M, 1..1).copy(chapters = emptyList())) }
        merge.mergeInto(E, novel(M, 2..5))
        refused { merge.mergeInto(E, novel("zz_3", 1..2).copy(id = M)) }      // already a member
        Unit
    }

    // ── absorb (D8) ─────────────────────────────────────────

    @Test
    fun absorbingALibraryBook_keepsMarksProgressDownloadsAndRemovesItsRow() = runBlocking {
        seed(E, 1..3)
        seed(M, 1..5, added = 500L)
        download(cid(M, 5))
        download(cid(M, 2)) // E does not have chapter 2 downloaded: M's copy is kept and pinned
        bookmark(E, cid(E, 2), 2, para = 1)
        bookmark(M, cid(M, 2), 2, para = 9)
        bookmark(M, cid(M, 4), 4, para = 5)
        highlight(M, cid(M, 5), 5)
        db.chapterReactionDao().upsert(com.abhinavxt.novelforge.data.database.ChapterReactionEntity(cid(M, 4), M, "😮", null, 1L))
        db.readingProgressDao().saveProgress(ReadingProgressEntity(E, cid(E, 3), 3, 1, 2, lastReadAt = 100))
        db.readingProgressDao().saveProgress(ReadingProgressEntity(M, cid(M, 4), 4, 7, 3, lastReadAt = 900))
        db.readingStatDao().insertEvent(ReadingStatEvent(novelId = M, chapterId = cid(M, 1), wordsRead = 10, readingTimeMs = 5))
        val cat = db.categoryDao().insertCategory(CategoryEntity(name = "Fav"))
        db.categoryDao().insertCrossRefs(listOf(NovelCategoryCrossRef(M, cat)))

        val out = merge.mergeInto(E, novel(M, 1..5))

        assertTrue(out.absorbedLibraryBook)
        assertEquals(2, out.downloadsKept)
        // Sync sees the absorbed book's row go, exactly as for a source move.
        assertNull(db.novelDao().getNovelById(M))
        assertEquals(0, scalar("SELECT COUNT(*) FROM chapters WHERE novelId = '$M'"))
        assertEquals(0, scalar("SELECT COUNT(*) FROM bookmarks WHERE novelId = '$M'"))
        assertEquals(0, scalar("SELECT COUNT(*) FROM highlights WHERE novelId = '$M'"))
        assertEquals(0, scalar("SELECT COUNT(*) FROM reading_progress WHERE novelId = '$M'"))

        // Downloads: M's text for chapters 2 and 5 is still there, now in the entry.
        val c2 = db.chapterDao().getChapterById(cid(M, 2))!!
        assertEquals(E, c2.novelId); assertEquals(M, c2.originNovelId); assertTrue(c2.isDownloaded)
        assertEquals("text of ${cid(M, 2)}", c2.content)
        assertEquals("text of ${cid(M, 5)}", db.chapterDao().getChapterById(cid(M, 5))!!.content)
        assertEquals(5, ids(E).size)
        assertEquals((1..5).toList(), rows(E).map { it.number })
        assertNull(db.chapterDao().getChapterById(cid(E, 2))) // E's empty copy of chapter 2 gave way to the downloaded one

        // Marks: E's own bookmark followed its chapter 2 row to the downloaded copy; M's moved by chapter number.
        val bms = db.bookmarkDao().getBookmarksForNovelOnce(E)
        assertEquals(3, bms.size)
        assertTrue(bms.all { it.chapterId in ids(E) })
        val onTwo = bms.filter { it.chapterNumber == 2 }
        assertEquals(2, onTwo.size)
        assertEquals(setOf(1, 9), onTwo.map { it.paragraphIndex }.toSet())
        val four = bms.single { it.chapterId == cid(M, 4) }
        assertEquals(4, four.chapterNumber); assertEquals(5, four.paragraphIndex)
        assertEquals(cid(M, 5), db.highlightDao().getHighlightsForNovelOnce(E).single().chapterId)
        val rx = db.chapterReactionDao().getForNovel(E).single()
        assertEquals(cid(M, 4), rx.chapterId); assertEquals(0, db.chapterReactionDao().getForNovel(M).size)

        // Progress: M's is more recent.
        val p = db.readingProgressDao().getProgress(E)!!
        assertEquals(cid(M, 4), p.currentChapterId); assertEquals(4, p.currentChapterNumber); assertEquals(7, p.paragraphIndex)
        assertEquals(1, scalar("SELECT COUNT(*) FROM reading_stats WHERE novelId = '$E'"))
        assertEquals(listOf(cat), db.categoryDao().getCategoryIdsForNovel(E))
        assertEquals(5, db.novelDao().getNovelById(E)!!.previousTotalChapters)
    }

    @Test
    fun absorb_whenBothHaveTheChapterDownloaded_theEntryKeepsItsOwn() = runBlocking {
        seed(E, 1..3); seed(M, 1..3)
        download(cid(E, 2), "mine"); download(cid(M, 2), "theirs")
        val out = merge.mergeInto(E, novel(M, 1..3))
        assertEquals(1, out.downloadsDiscarded)
        assertEquals("mine", db.chapterDao().getChapterById(cid(E, 2))!!.content)
        assertEquals(3, ids(E).size)
    }

    // ── split off ───────────────────────────────────────────

    @Test
    fun ratings_surviveAbsorbSplitOffAndMigration() = runBlocking {
        seed(E, 1..3)
        seed(M, 1..5, added = 500L)
        db.novelDao().setRating(M, 4)
        merge.mergeInto(E, novel(M, 1..5))
        assertEquals(4, db.novelDao().getNovelById(E)!!.rating)

        val e2 = "rr_2"; val m2 = "nb_8"
        seed(e2, 1..3)
        merge.mergeInto(e2, novel(m2, 2..5))
        db.novelDao().setRating(e2, 5)
        merge.splitOff(e2, m2, sourceName = "NovelBin")
        assertEquals(5, db.novelDao().getNovelById(m2)!!.rating)

        seed("old_1", 1..3)
        db.novelDao().setRating("old_1", 2)
        repo.migrateNovel("old_1", novel("new_1", 1..3))
        assertEquals(2, db.novelDao().getNovelById("new_1")!!.rating)
    }

    @Test
    fun likes_surviveAbsorbSplitOffAndMigration() = runBlocking {
        // Absorbing a liked library book likes the entry.
        seed(E, 1..3)
        seed(M, 1..5, added = 500L)
        db.novelDao().setLiked(M, true)
        merge.mergeInto(E, novel(M, 1..5))
        assertTrue(db.novelDao().getNovelById(E)!!.liked)

        // A member split out of a liked entry stays liked.
        val e2 = "rr_2"; val m2 = "nb_8"
        seed(e2, 1..3)
        merge.mergeInto(e2, novel(m2, 2..5))
        db.novelDao().setLiked(e2, true)
        merge.splitOff(e2, m2, sourceName = "NovelBin")
        assertTrue(db.novelDao().getNovelById(m2)!!.liked)

        // Moving a liked book to another source keeps the like.
        seed("old_1", 1..3)
        db.novelDao().setLiked("old_1", true)
        repo.migrateNovel("old_1", novel("new_1", 1..3))
        assertTrue(db.novelDao().getNovelById("new_1")!!.liked)
    }

    @Test
    fun splitOff_restoresTheMemberAsItsOwnBookWithDownloadsAndMarks() = runBlocking {
        seed(E, 1..3, added = 1000L)
        merge.mergeInto(E, novel(M, 2..5))
        download(cid(M, 4))
        bookmark(E, cid(M, 4), 4, para = 6)
        highlight(E, cid(M, 4), 4)
        bookmark(E, cid(E, 1), 1)
        db.readingProgressDao().saveProgress(ReadingProgressEntity(E, cid(M, 4), 4, 2, 3, lastReadAt = 50))
        val cat = db.categoryDao().insertCategory(CategoryEntity(name = "Fav"))
        db.categoryDao().insertCrossRefs(listOf(NovelCategoryCrossRef(E, cat)))
        now = 99_000L

        val out = merge.splitOff(E, M, sourceName = "NovelBin")

        assertTrue(out.becameOrdinary)
        val book = db.novelDao().getNovelById(M)!!
        assertEquals(99_000L, book.addedToLibraryAt) // newer than any tombstone left by an earlier absorb
        assertEquals("NovelBin", book.source)
        assertEquals(4, db.chapterDao().getChapterCount(M)) // chapters 2..5 of M's own list, own numbering
        val c4 = db.chapterDao().getChapterById(cid(M, 4))!!
        assertEquals(M, c4.novelId); assertNull(c4.originNovelId); assertTrue(c4.isDownloaded)
        assertEquals("text of ${cid(M, 4)}", c4.content)
        assertEquals(3, c4.number) // M's own number
        val bm = db.bookmarkDao().getBookmarksForNovelOnce(M).single()
        assertEquals(cid(M, 4), bm.chapterId); assertEquals(6, bm.paragraphIndex); assertEquals(3, bm.chapterNumber)
        assertEquals(cid(M, 4), db.highlightDao().getHighlightsForNovelOnce(M).single().chapterId)
        assertEquals(cid(M, 4), db.readingProgressDao().getProgress(M)!!.currentChapterId)
        assertEquals(listOf(cat), db.categoryDao().getCategoryIdsForNovel(M))

        // The entry is ordinary again, its position moved to the nearest chapter, its own marks intact.
        assertEquals(listOf(cid(E, 1), cid(E, 2), cid(E, 3)), ids(E))
        assertTrue(rows(E).all { it.originNovelId == null })
        assertTrue(db.mergeDao().getMembers(E).isEmpty())
        assertEquals(0, scalar("SELECT COUNT(*) FROM merge_chapters"))
        assertEquals(cid(E, 3), db.readingProgressDao().getProgress(E)!!.currentChapterId)
        assertEquals(1, db.bookmarkDao().getBookmarksForNovelOnce(E).size)
        assertEquals(3, db.novelDao().getNovelById(E)!!.totalChapters)
    }

    @Test
    fun splitOffRefusesThePrimary() = runBlocking {
        seed(E, 1..3)
        merge.mergeInto(E, novel(M, 2..5))
        refused { merge.splitOff(E, E) }
        refused { merge.removeMember(E, E) }
        Unit
    }

    @Test
    fun removeMember_needsConfirmationForDownloads_thenMovesMarksToAnotherSource() = runBlocking {
        seed(E, 1..3)
        merge.mergeInto(E, novel(M, 1..5)) // M also lists 1..3, but E serves them
        merge.setPriority(E, listOf(M, E), applyToExisting = true) // now M serves 1..3 (none downloaded)
        download(cid(M, 2))
        bookmark(E, cid(M, 1), 1, para = 4)
        assertEquals(1, merge.downloadedServedBy(E, M))
        refused { merge.removeMember(E, M) }
        assertNotNull(db.chapterDao().getChapterById(cid(M, 2))) // nothing happened

        merge.removeMember(E, M, confirmDeleteDownloads = true)
        assertEquals(listOf(cid(E, 1), cid(E, 2), cid(E, 3)), ids(E))
        assertNull(db.chapterDao().getChapterById(cid(M, 2)))
        val bm = db.bookmarkDao().getBookmarksForNovelOnce(E).single()
        assertEquals(cid(E, 1), bm.chapterId) // same chapter number, from the remaining source
        assertEquals(0, scalar("SELECT COUNT(*) FROM merge_members"))
    }

    // ── rekey helper ────────────────────────────────────────

    @Test
    fun rekey_movesEveryReferenceToTheChapter() = runBlocking {
        seed(E, 1..3)
        val old = cid(E, 2)
        val new = cid(M, 2)
        db.mergeDao().upsertMember(MergeMemberEntity(E, E, 0, "t", addedAt = 1))
        db.mergeDao().upsertMember(MergeMemberEntity(M, E, 1, "t", addedAt = 1))
        db.mergeDao().upsertChapters(listOf(MergeChapterEntity(M, new, 0, 2, 2.0, "Chapter 2 (M)", "https://m/2")))
        bookmark(E, old, 2); highlight(E, old, 2)
        db.readingProgressDao().saveProgress(ReadingProgressEntity(E, old, 2, 0, 1, lastReadAt = 1))
        db.readingStatDao().insertEvent(ReadingStatEvent(novelId = E, chapterId = old, wordsRead = 1, readingTimeMs = 1))
        db.downloadQueueDao().insertAll(listOf(DownloadQueueEntity(old, E, "t", 2, "c", "u")))
        db.bookFormattingDao().insertFormatting(listOf(ChapterFormattingEntity(old, E, "{}")))
        db.translationDao().saveOriginal(ChapterOriginalEntity(old, E, "orig", 1, "ai"))
        db.mangaPageDao().insertAll(listOf(MangaPageEntity(old, 0, E, "f", 1, 1)))

        merge.rekey(E, old, M, new)

        val row = db.chapterDao().getChapterById(new)!!
        assertEquals(E, row.novelId); assertEquals(M, row.originNovelId)
        assertEquals("https://m/2", row.url); assertEquals("Chapter 2 (M)", row.title)
        assertNull(db.chapterDao().getChapterById(old))
        for (table in listOf("bookmarks", "highlights", "reading_stats", "download_queue", "chapter_formatting", "chapter_originals", "manga_pages")) {
            assertEquals(table, 0, scalar("SELECT COUNT(*) FROM $table WHERE chapterId = '$old'"))
            assertEquals(table, 1, scalar("SELECT COUNT(*) FROM $table WHERE chapterId = '$new'"))
        }
        assertEquals(new, db.readingProgressDao().getProgress(E)!!.currentChapterId)
        assertEquals("https://m/2", db.bookmarkDao().getBookmarksForNovelOnce(E).single().chapterUrl)
        assertEquals(1, scalar("SELECT COUNT(*) FROM download_queue WHERE chapterUrl = 'https://m/2'"))
    }

    @Test
    fun rekeyNeverMovesAwayDownloadedText() = runBlocking {
        seed(E, 1..3)
        download(cid(E, 2))
        db.mergeDao().upsertMember(MergeMemberEntity(M, E, 1, "t", addedAt = 1))
        db.mergeDao().upsertChapters(listOf(MergeChapterEntity(M, cid(M, 2), 0, 2, 2.0, "Chapter 2", "u")))
        merge.rekey(E, cid(E, 2), M, cid(M, 2))
        assertEquals("text of ${cid(E, 2)}", db.chapterDao().getChapterById(cid(E, 2))!!.content)
        assertNull(db.chapterDao().getChapterById(cid(M, 2)))
    }

    @Test
    fun rekeyKeepsTheSearchIndexConsistent() = runBlocking {
        seed(E, 1..2)
        db.mergeDao().upsertMember(MergeMemberEntity(M, E, 1, "t", addedAt = 1))
        db.mergeDao().upsertChapters(listOf(MergeChapterEntity(M, cid(M, 2), 0, 2, 2.0, "Chapter 2", "u")))
        // Text on the old row would normally block a rekey; do the raw rename the way the helper does for a row without text.
        db.mergeDao().renameChapter(E, cid(E, 1), cid(M, 1), "u", "Chapter 1", 1.0, M)
        db.chapterDao().insertChapter(db.chapterDao().getChapterById(cid(M, 1))!!.copy(isDownloaded = true, content = "zebra story"))
        db.mergeDao().renameChapter(E, cid(M, 1), cid(E, 1), "u", "Chapter 1", 1.0, null)
        val hits = db.chapterDao().searchChapterContent("zebra")
        assertEquals(listOf(cid(E, 1)), hits.map { it.chapterId })
    }

    // ── priority and pins ───────────────────────────────────

    @Test
    fun changePriority_repicksOnlyUndownloadedUnpinnedSlots_andKeepsReferences() = runBlocking {
        seed(E, 1..3)
        merge.mergeInto(E, novel(M, 1..5))
        download(cid(E, 2))
        bookmark(E, cid(E, 1), 1, para = 8)
        db.readingProgressDao().saveProgress(ReadingProgressEntity(E, cid(E, 3), 3, 0, 1, lastReadAt = 1))

        merge.setPriority(E, listOf(M, E), applyToExisting = false)
        assertEquals(listOf(cid(E, 1), cid(E, 2), cid(E, 3), cid(M, 4), cid(M, 5)), ids(E)) // sticky

        merge.setPriority(E, listOf(M, E), applyToExisting = true)
        assertEquals(listOf(cid(M, 1), cid(E, 2), cid(M, 3), cid(M, 4), cid(M, 5)), ids(E)) // downloaded slot kept
        assertEquals((1..5).toList(), rows(E).map { it.number })
        assertEquals("text of ${cid(E, 2)}", db.chapterDao().getChapterById(cid(E, 2))!!.content)
        val bm = db.bookmarkDao().getBookmarksForNovelOnce(E).single()
        assertEquals(cid(M, 1), bm.chapterId); assertEquals(8, bm.paragraphIndex)
        assertEquals(cid(M, 3), db.readingProgressDao().getProgress(E)!!.currentChapterId)
        assertEquals(M, rows(E).first().originNovelId)
        assertEquals(1, db.mergeDao().getMembers(E).first { it.memberId == E }.priority)
    }

    @Test
    fun pin_rekeysTheSlot_andRefusesToDropDownloadedTextWithoutConsent() = runBlocking {
        seed(E, 1..3)
        merge.mergeInto(E, novel(M, 1..5))
        bookmark(E, cid(E, 2), 2)
        merge.pin(E, M, cid(M, 2))
        assertEquals(listOf(cid(E, 1), cid(M, 2), cid(E, 3), cid(M, 4), cid(M, 5)), ids(E))
        assertEquals(cid(M, 2), db.bookmarkDao().getBookmarksForNovelOnce(E).single().chapterId)
        assertTrue(db.mergeDao().getChapters(M).first { it.chapterId == cid(M, 2) }.pinned)

        // Pinned slots survive a later "apply to existing".
        merge.setPriority(E, listOf(M, E), applyToExisting = true)
        assertEquals(cid(M, 2), ids(E)[1])

        // Back to E for chapter 3 after downloading M's copy there: refused, then allowed when asked.
        merge.pin(E, M, cid(M, 3))
        download(cid(M, 3))
        refused { merge.pin(E, E, cid(E, 3)) }
        assertEquals("text of ${cid(M, 3)}", db.chapterDao().getChapterById(cid(M, 3))!!.content)
        merge.pin(E, E, cid(E, 3), deleteDownload = true)
        assertEquals(cid(E, 3), ids(E)[2])
        assertNull(db.chapterDao().getChapterById(cid(M, 3)))
    }

    // ── refresh ─────────────────────────────────────────────

    @Test
    fun refresh_addsNewSlots_withoutSwitchingDownloadedChapters() = runBlocking {
        seed(E, 1..3)
        merge.mergeInto(E, novel(M, 2..5))
        download(cid(M, 4))
        val before = db.novelDao().getNovelById(E)!!.previousTotalChapters

        val out = merge.refreshEntry(E) { id ->
            when (id) {
                E -> novel(E, 1..4)       // the primary now lists 4 as well
                else -> novel(M, 2..6)     // and M adds 6
            }
        }

        assertTrue(out.merged)
        assertEquals(setOf(E, M), out.refreshedMembers.toSet())
        assertEquals(1, out.newSlots)
        assertEquals(listOf(cid(E, 1), cid(E, 2), cid(E, 3), cid(M, 4), cid(M, 5), cid(M, 6)), ids(E))
        assertEquals("text of ${cid(M, 4)}", db.chapterDao().getChapterById(cid(M, 4))!!.content)
        assertNull(db.chapterDao().getChapterById(cid(E, 4)))
        assertEquals(4, db.mergeDao().getChapters(E).size)
        val n = db.novelDao().getNovelById(E)!!
        assertEquals(6, n.totalChapters); assertEquals(before, n.previousTotalChapters) // the new slot shows as new
    }

    @Test
    fun refresh_aFailingMemberKeepsItsListing_andIsRecorded() = runBlocking {
        seed(E, 1..3)
        merge.mergeInto(E, novel(M, 2..5))
        val out = merge.refreshEntry(E) { id -> if (id == M) throw java.io.IOException("offline") else novel(E, 1..3) }
        assertEquals(listOf(E), out.refreshedMembers)
        assertEquals("offline", out.failedMembers[M])
        assertFalse(out.allFailed)
        assertEquals(5, ids(E).size)
        assertEquals(4, db.mergeDao().getChapters(M).size)
        assertEquals("offline", db.mergeDao().getMember(M)!!.lastError)

        val all = merge.refreshEntry(E) { null }
        assertTrue(all.allFailed)
        assertEquals(5, ids(E).size)
    }

    @Test
    fun refresh_aListingThatNoLongerLinesUpIsRejected_othersStillUpdate() = runBlocking {
        seed(E, 1..3)
        merge.mergeInto(E, novel(M, 2..5))
        val junk = Novel(M, "Book", "Au", null, "d", "src", "Ongoing", (1..5).map { Chapter("$M:j$it", it, "Untitled", "u") })
        val out = merge.refreshEntry(E) { id -> if (id == M) junk else novel(E, 1..4) }
        assertEquals(listOf(E), out.refreshedMembers)
        assertNotNull(out.failedMembers[M])
        assertEquals(4, db.mergeDao().getChapters(M).size) // the stored listing was put back
        assertEquals(listOf(cid(E, 1), cid(E, 2), cid(E, 3), cid(M, 4), cid(M, 5)), ids(E)) // slot 4 stays with M (sticky)
    }

    // ── delete ──────────────────────────────────────────────

    @Test
    fun deletingTheEntry_leavesNoMergeRows() = runBlocking {
        seed(E, 1..3)
        merge.mergeInto(E, novel(M, 2..5))
        assertTrue(scalar("SELECT COUNT(*) FROM merge_chapters") > 0)
        repo.removeFromLibrary(E)
        assertEquals(0, scalar("SELECT COUNT(*) FROM merge_members"))
        assertEquals(0, scalar("SELECT COUNT(*) FROM merge_chapters"))
        assertEquals(0, scalar("SELECT COUNT(*) FROM chapters"))
    }

    // ── QA fixes ────────────────────────────────────────────

    private fun mixed(id: String) = Novel(id, "Book", "Au", null, "d", "src", "Ongoing", listOf(
        Chapter("$id:p", 1, "Prologue", "u0"),
        Chapter("$id:c1", 2, "Chapter 1", "u1"), Chapter("$id:c2", 3, "Chapter 2", "u2"),
        Chapter("$id:x", 4, "Interlude", "ux"), Chapter("$id:c3", 5, "Chapter 3", "u3"),
        Chapter("$id:c4", 6, "Chapter 4", "u4"), Chapter("$id:c5", 7, "Chapter 5", "u5"),
        Chapter("$id:c6", 8, "Chapter 6", "u6"), Chapter("$id:c7", 9, "Chapter 7", "u7"), Chapter("$id:c8", 10, "Chapter 8", "u8"),
    ))

    private suspend fun seedMixed(id: String) {
        val n = mixed(id)
        db.novelDao().insertNovel(entity(id).copy(totalChapters = n.chapters.size))
        db.chapterDao().insertChapters(n.chapters.map { ChapterEntity(id = it.id, novelId = id, number = it.number, title = it.title, url = it.url) })
    }

    @Test
    fun absorb_progressOnAnUnnumberedChapterAnchorsToThePreviousNumberedOne_andNeverGoesBackwards() = runBlocking {
        seed(E, 1..5)
        seedMixed(M)
        db.readingProgressDao().saveProgress(ReadingProgressEntity(M, "$M:x", 4, 7, 2, lastReadAt = 900))
        db.readingProgressDao().saveProgress(ReadingProgressEntity(E, cid(E, 1), 1, 0, 0, lastReadAt = 100))
        bookmark(M, "$M:x", 4, para = 5)
        merge.mergeInto(E, mixed(M))
        val p = db.readingProgressDao().getProgress(E)!!
        assertEquals(cid(E, 2), p.currentChapterId) // after Chapter 2, not the top
        assertEquals(0, p.paragraphIndex)
        assertEquals(cid(E, 2), db.bookmarkDao().getBookmarksForNovelOnce(E).single().chapterId)
    }

    @Test
    fun absorb_keepsTheLaterPosition() = runBlocking {
        seed(E, 1..5); seed(M, 1..5)
        db.readingProgressDao().saveProgress(ReadingProgressEntity(E, cid(E, 4), 4, 2, 3, lastReadAt = 100))
        db.readingProgressDao().saveProgress(ReadingProgressEntity(M, cid(M, 2), 2, 1, 1, lastReadAt = 900))
        merge.mergeInto(E, novel(M, 1..5))
        assertEquals(cid(E, 4), db.readingProgressDao().getProgress(E)!!.currentChapterId)
    }

    @Test
    fun absorb_movesGlossary_entryTermsWin_andKeepsTheCoverFile() = runBlocking {
        val cover = java.io.File.createTempFile("cover", ".jpg").also { it.writeText("x") }
        seed(E, 1..3); seed(M, 1..3)
        db.novelDao().setCustomCover(M, cover.path)
        val tr = db.translationDao()
        tr.saveTerm(com.abhinavxt.novelforge.data.database.GlossaryTermEntity(novelId = E, source = "A", target = "mine"))
        tr.saveTerm(com.abhinavxt.novelforge.data.database.GlossaryTermEntity(novelId = M, source = "A", target = "theirs"))
        tr.saveTerm(com.abhinavxt.novelforge.data.database.GlossaryTermEntity(novelId = M, source = "B", target = "bee"))
        merge.mergeInto(E, novel(M, 1..3))
        val g = tr.getGlossary(E).associate { it.source to it.target }
        assertEquals(mapOf("A" to "mine", "B" to "bee"), g)
        assertEquals(0, tr.getGlossary(M).size)
        assertTrue(cover.exists())
        cover.delete()
        Unit
    }

    @Test
    fun absorb_duplicateDownloadsNeedConfirmation() = runBlocking {
        seed(E, 1..3); seed(M, 1..3)
        download(cid(E, 2), "mine"); download(cid(M, 2), "theirs")
        val preview = merge.mergeInto(E, novel(M, 1..3))
        assertFalse(preview.applied); assertEquals(1, preview.downloadsDiscarded)
        assertNotNull(db.novelDao().getNovelById(M))
        assertTrue(db.mergeDao().getMembers(E).isEmpty())
        assertEquals("theirs", db.chapterDao().getChapterById(cid(M, 2))!!.content)
        val done = merge.mergeInto(E, novel(M, 1..3), confirmDiscardDownloads = true)
        assertTrue(done.applied); assertNull(db.novelDao().getNovelById(M))
    }

    @Test
    fun absorb_keepsARowWhoseHighlightHasNoCounterpart() = runBlocking {
        seed(E, 1..3); seedMixed(M)
        highlight(M, "$M:x", 4)
        merge.mergeInto(E, mixed(M))
        val h = db.highlightDao().getHighlightsForNovelOnce(E).single()
        assertEquals("$M:x", h.chapterId)
        assertNotNull(db.chapterDao().getChapterById("$M:x")) // still openable
        assertEquals(E, db.chapterDao().getChapterById("$M:x")!!.novelId)
    }

    @Test
    fun removeMember_keepsARowThatAHighlightStillPointsAt() = runBlocking {
        seed(E, 1..3)
        merge.mergeInto(E, novel(M, 1..5))
        highlight(E, cid(M, 5), 5) // only M has chapter 5
        merge.removeMember(E, M)
        val h = db.highlightDao().getHighlightsForNovelOnce(E).single()
        assertNotNull(db.chapterDao().getChapterById(h.chapterId))
        assertNull(db.chapterDao().getChapterById(cid(M, 4))) // nothing pointed at this one
    }

    @Test
    fun priorityChange_keepsAnUnnumberedRowWithMarksInPlace() = runBlocking {
        seed(E, 1..5)
        db.chapterDao().insertChapter(ChapterEntity(id = "$E:x", novelId = E, number = 3, title = "Interlude", url = "ux"))
        db.chapterDao().getChaptersForNovelOnce(E).sortedBy { it.number }.forEachIndexed { i, c -> db.mergeDao().setNumber(E, c.id, i + 1) }
        bookmark(E, "$E:x", 3)
        db.readingProgressDao().saveProgress(ReadingProgressEntity(E, "$E:x", 3, 0, 1, lastReadAt = 1))
        merge.mergeInto(E, novel(M, 1..5))
        val numberBefore = rows(E).first { it.id == "$E:x" }.number
        merge.setPriority(E, listOf(M, E), applyToExisting = true)
        val row = rows(E).first { it.id == "$E:x" }
        assertEquals(numberBefore, row.number)
        assertTrue(row.number <= 6) // not past the end
        assertEquals("$E:x", db.readingProgressDao().getProgress(E)!!.currentChapterId)
    }

    @Test
    fun numberChanges_resetTheCodex_andNotifyTheWidgetHook() = runBlocking {
        val notified = mutableListOf<String>()
        val r2 = NovelRepository(db, onProgressSaved = { notified += it })
        val m2 = MergeRepository(db, r2) { now }
        seed(E, 1..3)
        db.codexDao().upsertNames(listOf(com.abhinavxt.novelforge.data.database.CodexNameEntity(novelId = E, name = "Zed", occurrences = 3, chapterCount = 1, firstChapterNumber = 1)))
        db.codexDao().saveScanInfo(com.abhinavxt.novelforge.data.database.CodexScanInfoEntity(E, 3, 3, 1L))
        m2.mergeInto(E, novel(M, 0..2)) // chapter 0 goes in front: everything renumbers
        assertTrue(db.codexDao().getNamesOnce(E).isEmpty())
        assertNull(db.codexDao().getScanInfo(E))
        assertTrue(E in notified)
    }

    @Test
    fun mutatingDaoCallsAreScopedToTheEntry_andPublicRekeyChecksOwnership() = runBlocking {
        seed(E, 1..3); seed("zz_5", 1..3)
        db.mergeDao().setNumber(E, "zz_5:c1", 42)
        assertEquals(1, db.chapterDao().getChapterById("zz_5:c1")!!.number)
        db.mergeDao().upsertMember(MergeMemberEntity(M, E, 1, "t", addedAt = 1))
        refused { merge.rekey(E, "zz_5:c1", M, cid(M, 1)) }
        Unit
    }

    @Test
    fun ordinaryBooksAreUnaffected() = runBlocking {
        seed(E, 1..3)
        repo.removeFromLibrary(E)
        assertEquals(0, scalar("SELECT COUNT(*) FROM chapters"))
    }
}
