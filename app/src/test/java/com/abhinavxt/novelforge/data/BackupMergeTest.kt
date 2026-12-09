package com.abhinavxt.novelforge.data

import android.app.Application
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.BookmarkEntity
import com.abhinavxt.novelforge.data.database.ChapterEntity
import com.abhinavxt.novelforge.data.database.NovelEntity
import com.abhinavxt.novelforge.data.merge.MergeRepository
import com.abhinavxt.novelforge.data.model.Chapter
import com.abhinavxt.novelforge.data.model.Novel
import com.google.gson.Gson
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BackupMergeTest {
    private lateinit var app: Application
    private lateinit var db: AppDatabase
    private lateinit var repo: NovelRepository
    private lateinit var merge: MergeRepository
    private lateinit var manager: BackupManager
    private val E = "rr_1"
    private val M = "nb_9"

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).allowMainThreadQueries().build()
        repo = NovelRepository(db)
        merge = MergeRepository(db, repo) { 10_000L }
        manager = BackupManager(app, repo)
    }

    @After
    fun tearDown() = db.close()

    private fun cid(n: String, i: Int) = "$n:c$i"
    private fun chapters(n: String, r: IntRange) = r.mapIndexed { i, k ->
        Chapter(cid(n, k), i + 1, "Chapter $k", "https://$n/$k")
    }

    private suspend fun seed(id: String, r: IntRange) {
        db.novelDao().insertNovel(NovelEntity(id = id, title = "Book", author = "Au", coverUrl = null, description = "d",
            source = "src", status = "Ongoing", totalChapters = r.count(), addedToLibraryAt = 1000L))
        db.chapterDao().insertChapters(chapters(id, r).map {
            ChapterEntity(id = it.id, novelId = id, number = it.number, title = it.title, url = it.url)
        })
    }

    private suspend fun seedMerge() {
        seed(E, 1..3)
        merge.mergeInto(E, Novel(M, "Other", "Au2", null, "d", "src", "Ongoing", chapters(M, 2..5)))
        merge.pin(E, M, cid(M, 2))
    }

    private suspend fun snapshot() = Triple(
        db.mergeDao().getMembers(E),
        db.mergeDao().getChapters(E) + db.mergeDao().getChapters(M),
        db.mergeDao().getEntryRows(E)
    )

    private fun file() = File.createTempFile("backup", ".json", app.cacheDir).also { it.deleteOnExit() }
    private fun uri(f: File) = Uri.fromFile(f)

    @Test
    fun roundTripRestoresTheMerge() = runBlocking {
        seedMerge()
        val before = snapshot()
        assertEquals(2, before.first.size)
        assertTrue(before.third.any { it.originNovelId == M })
        assertTrue(before.second.any { it.pinned })

        val f = file()
        assertTrue(manager.createBackup(uri(f)) is BackupResult.Success)
        db.clearAllTables()
        assertTrue(manager.restoreBackup(uri(f)) is BackupResult.Success)

        assertEquals(before, snapshot())
        assertTrue(merge.isMerged(E))
    }

    @Test
    fun backupVersionUnchangedAndMergeDataInTheLibrarySection() = runBlocking {
        seedMerge()
        val f = file()
        manager.createBackup(uri(f), BackupSelection(emptySet()))
        val data = Gson().fromJson(f.readText(), BackupData::class.java)
        assertEquals(3, data.version)
        assertEquals(2, data.mergeMembers!!.size)
        assertTrue(data.chapters.any { it.originNovelId == M })
    }

    @Test
    fun backupWithoutMergeFieldsRestoresAsBefore() = runBlocking {
        seed(E, 1..3)
        val f = file()
        manager.createBackup(uri(f))
        // Nothing merged: no merge keys are written, so the file is what an older app wrote.
        assertNull(Gson().fromJson(f.readText(), BackupData::class.java).mergeMembers)
        db.clearAllTables()
        assertTrue(manager.restoreBackup(uri(f)) is BackupResult.Success)
        assertEquals(3, db.chapterDao().getChaptersForNovelOnce(E).size)
        assertTrue(db.mergeDao().getMembers(E).isEmpty())
        assertTrue(db.mergeDao().getEntryRows(E).all { it.originNovelId == null })
    }

    @Test
    fun anOlderAppReadingTheBackupIgnoresTheNewFields() = runBlocking {
        seedMerge()
        val f = file()
        manager.createBackup(uri(f))
        // An older ChapterBackup/BackupData lacks the new fields; Gson skips unknown keys.
        data class OldChapter(val id: String, val novelId: String, val number: Int, val title: String, val url: String,
                              val isDownloaded: Boolean, val content: String?, val downloadedAt: Long?)
        data class OldBackup(val version: Int, val chapters: List<OldChapter>)
        val old = Gson().fromJson(f.readText(), OldBackup::class.java)
        assertEquals(3, old.version)
        assertEquals(5, old.chapters.size)
    }

    @Test
    fun restoringIntoALibraryThatAlreadyHasTheEntryReplacesItsMergeWithTheBackups() = runBlocking {
        seedMerge()
        val f = file()
        manager.createBackup(uri(f))
        val before = snapshot()
        merge.setPriority(E, listOf(M, E), false)
        assertEquals(listOf(M, E), db.mergeDao().getMembers(E).map { it.memberId })
        assertTrue(manager.restoreBackup(uri(f)) is BackupResult.Success)
        assertEquals(before.first, db.mergeDao().getMembers(E))
        assertEquals(before.third, db.mergeDao().getEntryRows(E))
    }

    @Test
    fun anInvalidBackupMergeRestoresTheEntryOrdinaryWithoutForeignRows() = runBlocking {
        seedMerge()
        db.bookmarkDao().insertBookmark(BookmarkEntity(novelId = E, chapterId = cid(M, 5), chapterUrl = "https://$M/5",
            chapterNumber = 5, chapterTitle = "Chapter 5", paragraphIndex = 1, textSnippet = "s"))
        db.bookmarkDao().insertBookmark(BookmarkEntity(novelId = E, chapterId = cid(E, 1), chapterUrl = "https://$E/1",
            chapterNumber = 1, chapterTitle = "Chapter 1", paragraphIndex = 1, textSnippet = "s"))
        val f = file()
        manager.createBackup(uri(f))
        db.clearAllTables()
        seed(M, 10..13) // the member exists as its own library book here: the merge is not restorable
        val result = manager.restoreBackup(uri(f))
        assertTrue(result is BackupResult.Success)
        assertTrue((result as BackupResult.Success).message.contains("another source"))
        assertTrue(db.mergeDao().getMembers(E).isEmpty())
        val rows = db.chapterDao().getChaptersForNovelOnce(E)
        // Only the entry's own chapters came back; none with a foreign url or id.
        assertEquals(listOf(cid(E, 1), cid(E, 3)), rows.map { it.id }.sorted())
        assertTrue(rows.all { it.url.contains(E) })
        assertTrue(db.mergeDao().getEntryRows(E).all { it.originNovelId == null })
        assertEquals(4, db.chapterDao().getChaptersForNovelOnce(M).size)
        // The mark on the foreign chapter is dropped, the other kept.
        val marks = db.bookmarkDao().getBookmarksForNovel(E).first()
        assertEquals(listOf(cid(E, 1)), marks.map { it.chapterId })
    }

    @Test
    fun anOlderBackupOverALocallyMergedEntryKeepsTheMerge() = runBlocking {
        seed(E, 1..3)
        val f = file()
        manager.createBackup(uri(f))
        merge.mergeInto(E, Novel(M, "Other", "Au2", null, "d", "src", "Ongoing", chapters(M, 2..5)))
        val before = snapshot()
        assertTrue(manager.restoreBackup(uri(f)) is BackupResult.Success)
        assertEquals(before, snapshot())
        assertTrue(merge.isMerged(E))
    }

    @Test
    fun skippedForeignDownloadsAreCountedInTheSummary() = runBlocking {
        seedMerge()
        db.chapterDao().markChapterDownloaded(cid(M, 4), "foreign text", 5L)
        val f = file()
        manager.createBackup(uri(f))
        db.clearAllTables()
        seed(M, 10..13) // the member is a library book here: merge not restorable
        val result = manager.restoreBackup(uri(f)) as BackupResult.Success
        assertTrue(result.message, result.message.contains("1 downloaded chapters from other sources not restored"))
    }

    @Test
    fun aKeptLocalMergeStillGetsMissingOwnRowsWithTheirTextAndNeverOverwritesExistingOnes() = runBlocking {
        seed(E, 1..3)
        db.chapterDao().markChapterDownloaded(cid(E, 3), "backup text", 5L)
        val f = file()
        manager.createBackup(uri(f))
        merge.mergeInto(E, Novel(M, "Other", "Au2", null, "d", "src", "Ongoing", chapters(M, 4..6)))
        db.chapterDao().markChapterDownloaded(cid(E, 1), "local text", 6L)
        db.mergeDao().deleteChapterRow(E, cid(E, 3)) // missing here, number 3 free
        val before = snapshot()
        assertTrue(manager.restoreBackup(uri(f)) is BackupResult.Success)
        val back = db.chapterDao().getChapterById(cid(E, 3))!!
        assertEquals("backup text", back.content)
        assertEquals("local text", db.chapterDao().getChapterById(cid(E, 1))!!.content)
        assertEquals(before.first, db.mergeDao().getMembers(E))
        assertEquals(before.second, db.mergeDao().getChapters(E) + db.mergeDao().getChapters(M))
        assertTrue(merge.isMerged(E))
        assertEquals(1, db.mergeDao().getEntryRows(E).count { it.id == cid(E, 3) })
    }

    @Test
    fun replacingAMergeNeverLeavesRowsPointingAtAMemberThatIsGone() = runBlocking {
        seedMerge()
        val f = file()
        manager.createBackup(uri(f))
        db.clearAllTables()
        val Z = "zz_7"
        seed(E, 1..3)
        merge.mergeInto(E, Novel(Z, "Z", "Au", null, "d", "src", "Ongoing", chapters(Z, 2..7)))
        assertTrue(db.mergeDao().getEntryRows(E).any { it.originNovelId == Z })
        db.chapterDao().markChapterDownloaded(cid(Z, 7), "z text", 5L)
        val result = manager.restoreBackup(uri(f)) as BackupResult.Success
        assertTrue(result.message, result.message.contains("1 chapters with downloads or bookmarks from sources no longer in this merge were removed"))
        val members = db.mergeDao().getMembers(E).map { it.memberId }.toSet()
        assertEquals(setOf(E, M), members)
        assertTrue(db.mergeDao().getEntryRows(E).all { it.originNovelId == null || it.originNovelId in members })
    }
}
