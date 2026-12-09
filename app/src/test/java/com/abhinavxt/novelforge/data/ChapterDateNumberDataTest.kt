package com.abhinavxt.novelforge.data

import android.app.Application
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.ReadingProgressEntity
import com.abhinavxt.novelforge.data.importer.ForeignChapter
import com.abhinavxt.novelforge.data.importer.matchChapter
import com.abhinavxt.novelforge.data.model.Chapter
import com.abhinavxt.novelforge.data.model.Novel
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

/** 17.1a: chapterNumber / uploadDate through the listing refresh, progress re-sync, backup and foreign import. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ChapterDateNumberDataTest {

    private lateinit var db: AppDatabase
    private lateinit var repo: NovelRepository
    private val context get() = ApplicationProvider.getApplicationContext<Application>()

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        repo = NovelRepository(db)
    }

    @After fun tearDown() { db.close() }

    private fun novel(vararg chapters: Chapter) = Novel(
        id = "n", title = "Book", author = "A", coverUrl = null, description = "",
        source = "Site", status = "Ongoing", chapters = chapters.toList()
    )

    private fun ch(id: String, number: Int, cn: Double? = null, date: Long? = null) =
        Chapter(id = id, number = number, title = "T $id", url = "u/$id", chapterNumber = cn, uploadDate = date)

    @Test
    fun listingRefreshStoresFieldsAndKeepsKnownDateWhenNewOneIsNull() = runBlocking {
        repo.addToLibrary(novel(ch("a", 1, 1.0, 1_600_000_000_000L), ch("b", 2)))
        db.translationDao().setContent("a", "body")
        var rows = repo.getChaptersOnce("n").associateBy { it.id }
        assertEquals(1.0, rows["a"]!!.chapterNumber!!, 0.0)
        assertEquals(1_600_000_000_000L, rows["a"]!!.uploadDate)
        assertNull(rows["b"]!!.uploadDate)

        // Refresh: a loses its date (parse miss), b gains one and a decimal number.
        repo.addToLibrary(novel(ch("a", 1, 1.0, null), ch("b", 2, 1.5, 1_650_000_000_000L)))
        rows = repo.getChaptersOnce("n").associateBy { it.id }
        assertEquals(1_600_000_000_000L, rows["a"]!!.uploadDate)
        assertEquals(1.5, rows["b"]!!.chapterNumber!!, 0.0)
        assertEquals(1_650_000_000_000L, rows["b"]!!.uploadDate)
        assertEquals("body", db.chapterDao().getChapterById("a")!!.content)
    }

    @Test
    fun refreshResyncsProgressOrdinalToCurrentChapterId() = runBlocking {
        repo.addToLibrary(novel(ch("c1", 1), ch("c2", 2)))
        db.readingProgressDao().saveProgress(
            ReadingProgressEntity(novelId = "n", currentChapterId = "c2", currentChapterNumber = 2, lastReadAt = 1L)
        )
        // A fractional chapter appears between them: ordinals shift, c2 becomes 3.
        repo.addToLibrary(novel(ch("c1", 1, 1.0), ch("c15", 2, 1.5), ch("c2", 3, 2.0)))
        val p = db.readingProgressDao().getProgress("n")!!
        assertEquals("c2", p.currentChapterId)
        assertEquals(3, p.currentChapterNumber)
    }

    @Test
    fun backupRoundTripKeepsFields() = runBlocking {
        repo.addToLibrary(novel(ch("a", 1, 1.5, 1_600_000_000_000L), ch("b", 2)))
        val file = File(context.cacheDir, "bk36.json")
        val manager = BackupManager(context, repo)
        assertTrue(manager.createBackup(Uri.fromFile(file)) is BackupResult.Success)
        assertTrue(file.readText().contains("\"uploadDate\""))
        repo.removeFromLibrary("n")
        assertTrue(manager.restoreBackup(Uri.fromFile(file)) is BackupResult.Success)
        val rows = repo.getChaptersOnce("n").associateBy { it.id }
        assertEquals(1.5, rows["a"]!!.chapterNumber!!, 0.0)
        assertEquals(1_600_000_000_000L, rows["a"]!!.uploadDate)
        assertNull(rows["b"]!!.chapterNumber)
        assertNull(rows["b"]!!.uploadDate)
    }

    @Test
    fun oldBackupWithoutFieldsRestoresWithNulls() = runBlocking {
        val json = """{"version":3,"createdAt":1,"novels":[{"id":"o","title":"Old","author":"","description":"","source":"S",
            "sourceUrl":"o","status":"","totalChapters":1,"addedToLibraryAt":1,"lastUpdatedAt":1}],
            "chapters":[{"id":"oc","novelId":"o","number":4,"title":"Four","url":"u","isDownloaded":false}],"readingProgress":[]}"""
        val file = File(context.cacheDir, "old36.json").apply { writeText(json) }
        val result = BackupManager(context, repo).restoreBackup(Uri.fromFile(file))
        assertTrue(result.toString(), result is BackupResult.Success)
        val row = db.chapterDao().getChapterById("oc")!!
        assertEquals(4, row.number)
        assertNull(row.chapterNumber)
        assertNull(row.uploadDate)
    }

    @Test
    fun matchChapterPrefersExactDecimalThenFloor() {
        val chapters = listOf(ch("a", 1, 1.0), ch("b", 2, 1.5), ch("c", 3, 2.0))
        fun fc(n: Float) = ForeignChapter(url = null, name = null, number = n, read = true, bookmark = false, lastPage = null)
        assertEquals("b", matchChapter(fc(1.5f), chapters)!!.id)
        assertEquals("c", matchChapter(fc(2f), chapters)!!.id)
        // No declared numbers: today's floor rule still applies.
        val plain = listOf(ch("x", 1), ch("y", 2))
        assertEquals("y", matchChapter(fc(2.5f), plain)!!.id)
    }
}
