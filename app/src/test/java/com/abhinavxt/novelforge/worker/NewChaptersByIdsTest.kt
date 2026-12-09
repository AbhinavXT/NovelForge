package com.abhinavxt.novelforge.worker

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.ChapterEntity
import com.abhinavxt.novelforge.data.database.NovelEntity
import com.abhinavxt.novelforge.data.model.Chapter
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class NewChaptersByIdsTest {
    private fun ch(id: String, n: Int, cn: Double? = null) = Chapter(id, n, id, "u/$id", chapterNumber = cn)

    @Test
    fun midListFractionalChapterIsNew() {
        val fresh = listOf(ch("a", 1), ch("b", 2), ch("b5", 3, 2.5), ch("c", 4))
        val stored = setOf("a", "b", "c")
        assertEquals(listOf("b5"), newChaptersByIds(fresh, stored, existingMax = 3).map { it.id })
    }

    @Test
    fun appendedChaptersAreNew() {
        val fresh = listOf(ch("a", 1), ch("b", 2), ch("c", 3))
        assertEquals(listOf("c"), newChaptersByIds(fresh, setOf("a", "b"), 2).map { it.id })
    }

    @Test
    fun fullRekeyFallsBackToNumberAboveMax() {
        val fresh = listOf(ch("x1", 1), ch("x2", 2), ch("x3", 3))
        assertEquals(listOf("x3"), newChaptersByIds(fresh, setOf("a", "b"), 2).map { it.id })
    }

    @Test
    fun emptyLibraryTreatsEverythingAsNew() {
        val fresh = listOf(ch("a", 1), ch("b", 2))
        assertEquals(2, newChaptersByIds(fresh, emptySet(), 0).size)
    }

    @Test
    fun noChangeReportsNothing() {
        val fresh = listOf(ch("a", 1), ch("b", 2))
        assertTrue(newChaptersByIds(fresh, setOf("a", "b"), 2).isEmpty())
    }

    @Test
    fun storeFreshChaptersRenumbersKnownAndResyncsProgress() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Application>(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            db.novelDao().insertNovel(NovelEntity(id = "n", title = "t", author = "", coverUrl = null, description = "", source = "s", status = "", totalChapters = 2))
            val dao = db.chapterDao()
            dao.insertChapters(listOf(
                ChapterEntity("a", "n", 1, "a", "u", isDownloaded = true, content = "text a"),
                ChapterEntity("b", "n", 2, "b", "u", isDownloaded = true, content = "text b")
            ))
            db.readingProgressDao().insertProgress(
                com.abhinavxt.novelforge.data.database.ReadingProgressEntity("n", "b", 2, lastReadAt = 1L)
            )
            val fresh = listOf(ch("a", 1), ch("a5", 2, 1.5), ch("b", 3))
            val stored = dao.getChapterIds("n").toSet()
            val new = newChaptersByIds(fresh, stored, 2)
            storeFreshChapters(
                dao, db.readingProgressDao(), "n",
                new.map { ChapterEntity(it.id, "n", it.number, it.title, it.url, chapterNumber = it.chapterNumber) },
                fresh.filter { it.id in stored }
            )
            assertEquals("text b", dao.getChapterById("b")?.content)
            assertEquals(3, db.readingProgressDao().getProgress("n")?.currentChapterNumber)
        } finally {
            db.close()
        }
    }

    @Test
    fun insertingRenumberedExistingChapterKeepsDownloadedText() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Application>(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            db.novelDao().insertNovel(NovelEntity(id = "n", title = "t", author = "", coverUrl = null, description = "", source = "s", status = "", totalChapters = 2))
            val dao = db.chapterDao()
            dao.insertChapters(listOf(
                ChapterEntity("a", "n", 1, "a", "u", isDownloaded = true, content = "text a"),
                ChapterEntity("b", "n", 2, "b", "u", isDownloaded = true, content = "text b")
            ))
            // Source lists a mid-list chapter, so "b" is now ordinal 3.
            val fresh = listOf(ch("a", 1), ch("a5", 2, 1.5), ch("b", 3))
            val new = newChaptersByIds(fresh, dao.getChapterIds("n").toSet(), dao.getMaxChapterNumber("n") ?: 0)
            assertEquals(listOf("a5"), new.map { it.id })
            // Even handing the existing renumbered row to the insert must not wipe it.
            dao.insertChaptersIfAbsent(fresh.map { ChapterEntity(it.id, "n", it.number, it.title, it.url) })
            assertEquals("text b", dao.getChapterById("b")?.content)
            assertEquals(3, dao.getChapterIds("n").size)
        } finally {
            db.close()
        }
    }
}
