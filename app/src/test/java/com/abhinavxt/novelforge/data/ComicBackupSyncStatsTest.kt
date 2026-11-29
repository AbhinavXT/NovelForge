package com.abhinavxt.novelforge.data

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.ChapterEntity
import com.abhinavxt.novelforge.data.database.ContentType
import com.abhinavxt.novelforge.data.database.NovelEntity
import com.abhinavxt.novelforge.data.database.ReadingProgressEntity
import com.abhinavxt.novelforge.data.manga.MangaImporter
import com.abhinavxt.novelforge.data.sync.LocalChange
import com.abhinavxt.novelforge.data.sync.RoomSyncStore
import com.abhinavxt.novelforge.data.sync.SyncKind
import com.abhinavxt.novelforge.data.sync.SyncRecord
import com.abhinavxt.novelforge.data.sync.keptPageOffset
import com.google.gson.Gson
import com.google.gson.JsonObject
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Comics in backups, re-extraction, sync progress and reading stats. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ComicBackupSyncStatsTest {

    private lateinit var db: AppDatabase
    private val gson = Gson()

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() = db.close()

    private fun novelBackup(contentType: String?, readerMode: String?) = NovelBackup(
        id = "local_c", title = "C", author = "", coverUrl = null, description = "", source = "local",
        sourceUrl = "local_c", status = "Completed", totalChapters = 1, addedToLibraryAt = 1L,
        lastUpdatedAt = 1L, contentType = contentType, readerMode = readerMode,
    )

    // ---- backup ----------------------------------------------------------------------------

    @Test
    fun backupJson_roundTripsComicFields() {
        val back = gson.fromJson(gson.toJson(novelBackup("MANGA", "WEBTOON")), NovelBackup::class.java)
        assertEquals("MANGA", back.contentType)
        assertEquals("WEBTOON", back.readerMode)
        val p = gson.fromJson(
            gson.toJson(ReadingProgressBackup("n", "c", 1, 3, 0, 9L, pageOffset = 0.25f)),
            ReadingProgressBackup::class.java
        )
        assertEquals(0.25f, p.pageOffset!!, 0f)
    }

    @Test
    fun oldBackupJson_withoutComicFields_restoresAsNovel() {
        val oldNovel = """{"id":"a","title":"T","author":"","description":"","source":"local","sourceUrl":"a",
            "status":"x","totalChapters":1,"addedToLibraryAt":1,"lastUpdatedAt":1}"""
        val n = gson.fromJson(oldNovel, NovelBackup::class.java)
        assertNull(n.contentType)
        assertNull(n.readerMode)
        val oldProgress = """{"novelId":"a","currentChapterId":"c","currentChapterNumber":1,"paragraphIndex":2,"chaptersRead":0,"lastReadAt":1}"""
        val p = gson.fromJson(oldProgress, ReadingProgressBackup::class.java)
        assertNull(p.pageOffset)
        assertEquals(0f, p.pageOffset ?: 0f, 0f)
    }

    @Test
    fun restoredComic_staysReadableWhenPagesSurvive() {
        assertFalse(restoredComicNeedsReimport(null, 12, dirExists = true, firstPageFileExists = true))
    }

    @Test
    fun restoredComic_archivedWhenPagesAreGone() {
        assertTrue(restoredComicNeedsReimport(null, 0, dirExists = true, firstPageFileExists = true))
        assertTrue(restoredComicNeedsReimport(null, 12, dirExists = false, firstPageFileExists = false))
        assertTrue(restoredComicNeedsReimport(null, 12, dirExists = true, firstPageFileExists = false))
    }

    @Test
    fun restoredComic_keepsBackupArchivedAt() {
        assertTrue(restoredComicNeedsReimport(5L, 12, dirExists = true, firstPageFileExists = true))
    }

    @Test
    fun reimportKind_fileWhenSourceKnown_bothOtherwise() {
        assertEquals(MangaImporter.Companion.ReimportKind.FILE, MangaImporter.reimportKindFor("content://x"))
        assertEquals(MangaImporter.Companion.ReimportKind.BOTH, MangaImporter.reimportKindFor(null))
    }

    @Test
    fun hashMismatchMessage_cases() {
        assertNull(MangaImporter.hashMismatchMessage("abc", "ABC"))
        assertEquals(MangaImporter.DIFFERENT_COMIC, MangaImporter.hashMismatchMessage("abc", "abd"))
        assertEquals(MangaImporter.NO_HASH, MangaImporter.hashMismatchMessage(null, "abc"))
    }

    // ---- re-extract ------------------------------------------------------------------------

    @Test
    fun reextract_hashCheck() {
        assertTrue(MangaImporter.hashMatches("abc", "ABC"))
        assertFalse(MangaImporter.hashMatches(null, "abc"))
        assertFalse(MangaImporter.hashMatches("abc", "abd"))
        assertEquals("This file is a different comic", MangaImporter.DIFFERENT_COMIC)
    }

    @Test
    fun reextract_unknownBook_reportsError() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val r = MangaImporter(context, db).reextract("missing", null)
        assertTrue(r is com.abhinavxt.novelforge.data.epub.EpubImporter.ImportResult.Error)
    }

    @Test
    fun markComicReimported_clearsArchive_keepsProgress() = runBlocking {
        db.novelDao().insertNovel(comic("local_c", archivedAt = 5L))
        db.chapterDao().insertChapter(ChapterEntity("local_c_ch1", "local_c", 1, "1", "u"))
        db.novelDao().insertProgressReplace(ReadingProgressEntity("local_c", "local_c_ch1", 1, 2, 0, 1L, pageOffset = 0.5f))
        db.novelDao().markComicReimported("local_c", 1, null)
        db.chapterDao().markAllDownloaded("local_c", 9L)
        assertNull(db.novelDao().getNovelById("local_c")!!.archivedAt)
        assertEquals(0.5f, db.readingProgressDao().getProgress("local_c")!!.pageOffset, 0f)
        assertTrue(db.chapterDao().getChapterById("local_c_ch1")!!.isDownloaded)
    }

    // ---- sync ------------------------------------------------------------------------------

    private fun comic(id: String, archivedAt: Long? = null) = NovelEntity(
        id = id, title = "C", author = "", coverUrl = null, description = "", source = "local",
        status = "Completed", totalChapters = 1, contentHash = "HASH", archivedAt = archivedAt,
        contentType = ContentType.MANGA, readerMode = "WEBTOON",
    )

    private fun up(kind: String, key: String, vararg kv: Pair<String, Any>) =
        LocalChange.Upsert(SyncRecord(kind, key, 1L shl 20, "A", false, JsonObject().apply {
            for ((k, v) in kv) if (v is Number) addProperty(k, v) else if (v is Boolean) addProperty(k, v) else addProperty(k, v.toString())
        }))

    @Test
    fun keptPageOffset_samePositionOnly() {
        val local = ReadingProgressEntity("n", "c1", 1, 4, 0, 1L, pageOffset = 0.6f)
        assertEquals(0.6f, keptPageOffset(local, "c1", 4), 0f)
        assertEquals(0f, keptPageOffset(local, "c1", 5), 0f)
        assertEquals(0f, keptPageOffset(local, "c2", 4), 0f)
        assertEquals(0f, keptPageOffset(null, "c1", 4), 0f)
    }

    @Test
    fun syncProgress_samePage_keepsWebtoonOffset_newPage_resets() = runBlocking {
        db.novelDao().insertNovel(comic("local_c"))
        db.chapterDao().insertChapter(ChapterEntity("local_c_ch1", "local_c", 1, "1", "u"))
        db.novelDao().insertProgressReplace(ReadingProgressEntity("local_c", "local_c_ch1", 1, 4, 0, 1L, pageOffset = 0.6f))
        val store = RoomSyncStore(db)
        val book = up(SyncKind.BOOK, "h:HASH", "imported" to true, "title" to "C", "source" to "local", "contentHash" to "HASH")
        fun progress(page: Int) = up(SyncKind.PROGRESS, "h:HASH", "chapterNumber" to 1, "paragraph" to page, "chaptersRead" to 0, "lastReadAt" to 9L)

        store.apply(listOf(book, progress(4)))
        assertEquals(0.6f, db.readingProgressDao().getProgress("local_c")!!.pageOffset, 0f)
        store.apply(listOf(book, progress(7)))
        val p = db.readingProgressDao().getProgress("local_c")!!
        assertEquals(7, p.paragraphIndex)
        assertEquals(0f, p.pageOffset, 0f)
    }

    // ---- stats -----------------------------------------------------------------------------

    @Test
    fun wpm_ignoresComicSessions() = runBlocking {
        db.novelDao().insertNovel(comic("local_c"))
        db.novelDao().insertNovel(comic("local_n").copy(contentType = ContentType.NOVEL, readerMode = null))
        val dao = db.readingStatDao()
        // Text: 3000 words in 15 minutes = 200 WPM. Comic: an hour with no words.
        dao.insertEvent(com.abhinavxt.novelforge.data.database.ReadingStatEvent(novelId = "local_n", chapterId = "x", wordsRead = 3000, readingTimeMs = 15 * 60_000L, completedAt = 1L))
        dao.insertEvent(com.abhinavxt.novelforge.data.database.ReadingStatEvent(novelId = "local_c", chapterId = "y", wordsRead = 0, readingTimeMs = 60 * 60_000L, completedAt = 2L))
        val tracker = ReadingStatsTracker(dao)
        assertEquals(200, tracker.getUserWPM())
        // Overall reading time and chapter count still include the comic.
        assertEquals(75 * 60_000L, dao.getTotalReadingTimeMs())
        assertEquals(2, dao.getTotalChaptersCompleted())
    }
}
