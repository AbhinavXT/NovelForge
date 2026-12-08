package com.abhinavxt.novelforge.data

import android.app.Application
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.ReadingStatus
import com.abhinavxt.novelforge.data.model.Chapter
import com.abhinavxt.novelforge.data.model.Novel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** M14 batch B: custom cover, fetchedAt, chapter bookmarks, mark all, bulk categories, backup v3. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DataLayerM14Test {

    private lateinit var db: AppDatabase
    private lateinit var repo: NovelRepository
    private val context get() = ApplicationProvider.getApplicationContext<Application>()

    private fun novel(id: String, chapters: IntRange, cover: String? = "https://x/c.jpg") = Novel(
        id = id, title = "Book $id", author = "A", coverUrl = cover, description = "",
        source = "Site", status = "Ongoing",
        chapters = chapters.map { Chapter(id = "${id}_c$it", number = it, title = "Chapter $it", url = "https://x/$id/$it") }
    )

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        repo = NovelRepository(db)
    }

    @After
    fun tearDown() = db.close()

    // ---- pure helpers ----

    @Test
    fun effectiveCoverPrefersCustom() {
        assertEquals("/c.png", effectiveCover("/c.png", "http://x"))
        assertEquals("http://x", effectiveCover(null, "http://x"))
        assertEquals("http://x", effectiveCover("", "http://x"))
        assertNull(effectiveCover(null, null))
    }

    @Test
    fun customCoverNameIsStableForIdAndNewPerTime() {
        val a = customCoverName("novel", 1L, "png")
        assertEquals(a, customCoverName("novel", 1L, ".PNG"))
        assertTrue(a.endsWith("_1.png"))
        assertEquals(12, a.substringBefore('_').length)
        assertFalse(a == customCoverName("novel", 2L, "png"))
        assertFalse(a.substringBefore('_') == customCoverName("other", 1L, "png").substringBefore('_'))
        assertTrue(customCoverName("n", 1L, "").endsWith(".jpg"))
    }

    @Test
    fun bookmarkTargetsAddsMissingOrRemovesAll() {
        val c = (1..3).map { Chapter("c$it", it, "T", "u") }
        assertEquals(c to emptyList<Chapter>(), bookmarkTargets(c, emptySet()))
        val partial = bookmarkTargets(c, setOf("c1"))
        assertEquals(listOf("c2", "c3"), partial.first.map { it.id })
        assertTrue(partial.second.isEmpty())
        val all = bookmarkTargets(c, setOf("c1", "c2", "c3", "zz"))
        assertTrue(all.first.isEmpty())
        assertEquals(c, all.second)
        assertEquals(emptyList<Chapter>() to emptyList<Chapter>(), bookmarkTargets(emptyList(), setOf("c1")))
    }

    // ---- custom cover ----

    @Test
    fun customCoverSurvivesAddToLibraryAndShowsAsCover() = runBlocking {
        repo.addToLibrary(novel("n1", 1..2))
        val dir = File(context.cacheDir, "covers-test").apply { deleteRecursively() }
        val src = File(context.cacheDir, "src.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val path = repo.setCustomCover("n1", src, "png", dir)!!
        assertTrue(File(path).exists())
        assertEquals(path, repo.getNovelById("n1")!!.coverUrl)

        // Re-adding with the displayed (custom) cover keeps the source cover and the custom one.
        repo.addToLibrary(repo.getNovelById("n1")!!.copy(chapters = novel("n1", 1..2).chapters))
        val row = db.novelDao().getNovelById("n1")!!
        assertEquals(path, row.customCover)
        assertEquals("https://x/c.jpg", row.coverUrl)

        // A second cover replaces and deletes the first.
        Thread.sleep(2)
        val path2 = repo.setCustomCover("n1", src, "png", dir)!!
        assertFalse(File(path).exists())
        assertTrue(File(path2).exists())

        repo.clearCustomCover("n1")
        assertFalse(File(path2).exists())
        assertEquals("https://x/c.jpg", repo.getNovelById("n1")!!.coverUrl)
    }

    @Test
    fun migrateCarriesCustomCover() = runBlocking {
        repo.addToLibrary(novel("old", 1..3))
        val dir = File(context.cacheDir, "covers-test2").apply { deleteRecursively() }
        val src = File(context.cacheDir, "src2.png").apply { writeBytes(byteArrayOf(9)) }
        val path = repo.setCustomCover("old", src, "png", dir)!!
        repo.migrateNovel("old", novel("new", 1..3))
        assertEquals(path, db.novelDao().getNovelById("new")!!.customCover)
    }

    // ---- fetchedAt ----

    @Test
    fun fetchedAtSetOnNewRowsOnlyAndKeptOnRefresh() = runBlocking {
        repo.addToLibrary(novel("f", 1..2))
        val first = db.chapterDao().getChapterById("f_c1")!!.fetchedAt
        assertNotNull(first)
        Thread.sleep(5)
        repo.addToLibrary(novel("f", 1..3))
        assertEquals(first, db.chapterDao().getChapterById("f_c1")!!.fetchedAt)
        assertTrue(db.chapterDao().getChapterById("f_c3")!!.fetchedAt!! > first!!)
        assertEquals(2, db.chapterDao().fetchTimes("f").size)
    }

    // ---- chapter bookmarks ----

    @Test
    fun chapterBookmarksAddRemoveAndStayApartFromParagraphBookmarks() = runBlocking {
        repo.addToLibrary(novel("b", 1..3))
        val chapters = repo.getChaptersOnce("b")
        repo.addBookmark("b", "b_c1", "u", 1, "Chapter 1", 4, "text")
        repo.setChapterBookmarks("b", chapters.take(2), true)
        repo.setChapterBookmarks("b", chapters.take(2), true) // idempotent
        assertEquals(setOf("b_c1", "b_c2"), repo.chapterBookmarkIds("b").first())
        assertEquals(setOf("b_c1", "b_c2"), repo.bookmarkedChapterIds("b").first())
        assertEquals(3, repo.getBookmarkCount("b").first())

        repo.setChapterBookmarks("b", chapters.take(2), false)
        assertTrue(repo.chapterBookmarkIds("b").first().isEmpty())
        assertEquals(setOf("b_c1"), repo.bookmarkedChapterIds("b").first()) // paragraph bookmark survives
    }

    // ---- mark all ----

    @Test
    fun markAllReadAndUnreadMovePointerAndStatus() = runBlocking {
        repo.addToLibrary(novel("m", 1..4))
        repo.saveReadingProgress("m", "m_c2", 2)
        val lastRead = db.readingProgressDao().getProgress("m")!!.lastReadAt

        repo.markAllRead("m")
        var p = db.readingProgressDao().getProgress("m")!!
        assertEquals("m_c4", p.currentChapterId)
        assertEquals(lastRead, p.lastReadAt)
        assertEquals(ReadingStatus.COMPLETED, repo.getReadingStatuses().first()["m"])

        repo.markAllUnread("m")
        p = db.readingProgressDao().getProgress("m")!!
        assertEquals("m_c1", p.currentChapterId)
        assertEquals(lastRead, p.lastReadAt)
        assertEquals(ReadingStatus.READING, repo.getReadingStatuses().first()["m"])

        repo.setReadingStatus("m", ReadingStatus.ON_HOLD)
        repo.markAllUnread("m")
        assertEquals(ReadingStatus.ON_HOLD, repo.getReadingStatuses().first()["m"])
    }

    @Test
    fun setReadPointerMovesWithoutTouchingLastReadAt() = runBlocking {
        repo.addToLibrary(novel("p", 1..4))
        val ch = repo.getChaptersOnce("p")[2]
        repo.setReadPointer("p", ch, 7)
        val p = db.readingProgressDao().getProgress("p")!!
        assertEquals("p_c3", p.currentChapterId)
        assertEquals(3, p.currentChapterNumber)
        assertEquals(7, p.paragraphIndex)
        assertEquals(0L, p.lastReadAt)
    }

    // ---- bulk categories ----

    @Test
    fun bulkCategoryHelpers() = runBlocking {
        repo.addToLibrary(novel("a", 1..1)); repo.addToLibrary(novel("c", 1..1))
        val x = repo.createCategory("X"); val y = repo.createCategory("Y")
        repo.setNovelCategories("a", setOf(x))
        repo.addNovelsToCategories(listOf("a", "c"), setOf(y))
        assertEquals(setOf(x, y), repo.getCategoryIdsForNovel("a"))
        assertEquals(setOf(y), repo.getCategoryIdsForNovel("c"))
        repo.removeNovelsFromCategories(listOf("a", "c"), setOf(y))
        assertEquals(setOf(x), repo.getCategoryIdsForNovel("a"))
        assertTrue(repo.getCategoryIdsForNovel("c").isEmpty())

        repo.setReadingStatus(listOf("a", "c"), ReadingStatus.DROPPED)
        assertEquals(ReadingStatus.DROPPED, repo.getReadingStatuses().first()["c"])
    }

    // ---- backup v3 ----

    @Test
    fun backupRoundTripKeepsCategoriesAndCustomCover() = runBlocking {
        repo.addToLibrary(novel("r", 1..2))
        val x = repo.createCategory("Favourites")
        repo.setNovelCategories("r", setOf(x))
        val dir = File(context.cacheDir, "covers-test3").apply { deleteRecursively() }
        val src = File(context.cacheDir, "src3.png").apply { writeBytes(byteArrayOf(5)) }
        val path = repo.setCustomCover("r", src, "png", dir)!!

        val file = File(context.cacheDir, "bk.json")
        val manager = BackupManager(context, repo)
        assertTrue(manager.createBackup(Uri.fromFile(file)) is BackupResult.Success)
        assertTrue(file.readText().contains("\"version\": 3"))

        // Wipe, with a pre-existing category of the same name in different case.
        repo.removeFromLibrary("r")
        repo.deleteCategory(x)
        val existing = repo.createCategory("favourites")
        assertTrue(manager.restoreBackup(Uri.fromFile(file)) is BackupResult.Success)

        assertEquals(path, db.novelDao().getNovelById("r")!!.customCover)
        assertEquals(setOf(existing), repo.getCategoryIdsForNovel("r"))
        assertEquals(1, repo.getCategories().first().size)
    }

    @Test
    fun backupRestoreDropsCustomCoverWhoseFileIsGone() = runBlocking {
        repo.addToLibrary(novel("g", 1..1))
        val dir = File(context.cacheDir, "covers-test4").apply { deleteRecursively() }
        val src = File(context.cacheDir, "src4.png").apply { writeBytes(byteArrayOf(5)) }
        val path = repo.setCustomCover("g", src, "png", dir)!!
        val file = File(context.cacheDir, "bk2.json")
        val manager = BackupManager(context, repo)
        manager.createBackup(Uri.fromFile(file))
        File(path).delete()
        manager.restoreBackup(Uri.fromFile(file))
        assertNull(db.novelDao().getNovelById("g")!!.customCover)
    }

    @Test
    fun v2BackupWithoutCategoriesRestores() = runBlocking {
        val json = """{"version":2,"createdAt":1,"novels":[{"id":"o","title":"Old","author":"","description":"","source":"S",
            "sourceUrl":"o","status":"","totalChapters":0,"addedToLibraryAt":1,"lastUpdatedAt":1}],
            "chapters":[],"readingProgress":[]}"""
        val file = File(context.cacheDir, "v2.json").apply { writeText(json) }
        repo.createCategory("Keep")
        val result = BackupManager(context, repo).restoreBackup(Uri.fromFile(file))
        assertTrue(result.toString(), result is BackupResult.Success)
        assertNotNull(db.novelDao().getNovelById("o"))
        assertEquals(1, repo.getCategories().first().size)
    }
}
