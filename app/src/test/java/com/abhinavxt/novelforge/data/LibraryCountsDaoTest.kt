package com.abhinavxt.novelforge.data

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.ChapterEntity
import com.abhinavxt.novelforge.data.database.NovelEntity
import com.abhinavxt.novelforge.data.database.ReadingProgressEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LibraryCountsDaoTest {

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()

    @After
    fun close() = db.close()

    private fun chapter(novel: String, n: Int, downloaded: Boolean = false, cacheAt: Long? = null) = ChapterEntity(
        id = "$novel-$n", novelId = novel, number = n, title = "c$n", url = "u$n",
        isDownloaded = downloaded, content = if (downloaded || cacheAt != null) "text" else null,
        downloadedAt = if (downloaded) 1L else null, readerCacheAt = cacheAt
    )

    @Test
    fun countsUnreadAndExplicitDownloadsInOneQuery() = runBlocking {
        db.novelDao().insertNovel(NovelEntity("a", "A", "", null, "", "src", "", 5, addedToLibraryAt = 7, lastUpdatedAt = 9))
        db.novelDao().insertNovel(NovelEntity("b", "B", "", null, "", "src", "", 2))
        db.chapterDao().insertChapters(
            (1..5).map { chapter("a", it, downloaded = it <= 2, cacheAt = if (it == 3) 5L else null) } +
                    listOf(chapter("b", 1), chapter("b", 2))
        )
        db.readingProgressDao().saveProgress(
            ReadingProgressEntity(novelId = "a", currentChapterId = "a-2", currentChapterNumber = 2, lastReadAt = 1)
        )

        val rows = db.chapterDao().getLibraryCounts().first().associateBy { it.novelId }
        assertEquals(4, rows.getValue("a").unread) // the chapter being read (2) is still unread
        assertEquals(2, rows.getValue("a").downloaded) // the cached chapter 3 is not a download
        assertEquals(7L, rows.getValue("a").addedAt)
        assertEquals(9L, rows.getValue("a").updatedAt)
        assertEquals(2, rows.getValue("b").unread) // no progress: everything unread
        assertEquals(0, rows.getValue("b").downloaded)
    }

    @Test
    fun aBookWithNoChaptersStillGetsARowWithItsDates() = runBlocking {
        db.novelDao().insertNovel(NovelEntity("e", "Empty", "", null, "", "src", "", 0, addedToLibraryAt = 42, lastUpdatedAt = 43))
        val row = db.chapterDao().getLibraryCounts().first().associateBy { it.novelId }.getValue("e")
        assertEquals(0, row.unread)
        assertEquals(0, row.downloaded)
        assertEquals(42L, row.addedAt)
        assertEquals(43L, row.updatedAt)
    }

    @Test
    fun chaptersNumberedFromZeroCountFromTheSavedPosition() = runBlocking {
        db.novelDao().insertNovel(NovelEntity("z", "Zero", "", null, "", "src", "", 3))
        db.chapterDao().insertChapters((0..2).map { chapter("z", it) })
        // No progress row: all three unread.
        assertEquals(3, db.chapterDao().getLibraryCounts().first().single { it.novelId == "z" }.unread)
        // Position in chapter 0 is a position: chapter 0 is the one being read, so still unread.
        db.readingProgressDao().saveProgress(
            ReadingProgressEntity(novelId = "z", currentChapterId = "z-0", currentChapterNumber = 0, lastReadAt = 1)
        )
        assertEquals(3, db.chapterDao().getLibraryCounts().first().single { it.novelId == "z" }.unread)
        db.readingProgressDao().saveProgress(
            ReadingProgressEntity(novelId = "z", currentChapterId = "z-1", currentChapterNumber = 1, lastReadAt = 2)
        )
        assertEquals(2, db.chapterDao().getLibraryCounts().first().single { it.novelId == "z" }.unread)
    }

    @Test
    fun badgePreferencesDefaultAndPersist() {
        val prefs = ThemePreferences(context)
        assertTrue(prefs.libraryShowUnread.value)
        assertFalse(prefs.libraryShowDownloaded.value)
        prefs.setLibraryShowUnread(false)
        prefs.setLibraryShowDownloaded(true)
        val reloaded = ThemePreferences(context)
        assertFalse(reloaded.libraryShowUnread.value)
        assertTrue(reloaded.libraryShowDownloaded.value)
    }
}
