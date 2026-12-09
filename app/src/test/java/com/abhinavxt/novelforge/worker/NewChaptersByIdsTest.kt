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
    private fun refs(vararg p: Pair<String, Int>) = p.map { com.abhinavxt.novelforge.data.database.StoredChapterKey(it.first, it.second, null) }
    private fun ch(id: String, n: Int, cn: Double? = null) = Chapter(id, n, id, "u/$id", chapterNumber = cn)

    @Test
    fun midListFractionalChapterIsNew() {
        val fresh = listOf(ch("a", 1), ch("b", 2), ch("b5", 3, 2.5), ch("c", 4))
        val stored = refs("a" to 1, "b" to 2, "c" to 3)
        assertEquals(listOf("b5"), newChaptersByIds(fresh, stored, existingMax = 3).map { it.id })
    }

    @Test
    fun appendedChaptersAreNew() {
        val fresh = listOf(ch("a", 1), ch("b", 2), ch("c", 3))
        assertEquals(listOf("c"), newChaptersByIds(fresh, refs("a" to 1, "b" to 2), 2).map { it.id })
    }

    @Test
    fun fullRekeyFallsBackToNumberAboveMax() {
        val fresh = listOf(ch("x1", 1), ch("x2", 2), ch("x3", 3))
        assertEquals(listOf("x3"), newChaptersByIds(fresh, refs("a" to 1, "b" to 2), 2).map { it.id })
    }

    @Test
    fun partialRekeyYieldsNothingNew() {
        val stored = refs("a" to 1, "b" to 2, "c" to 3)
        val fresh = listOf(ch("a2", 1), ch("b", 2), ch("c", 3))
        assertTrue(newChaptersByIds(fresh, stored, 3).isEmpty())
    }

    @Test
    fun partialRekeyPlusAppendedChapterYieldsOnlyThatOne() {
        val stored = refs("a" to 1, "b" to 2, "c" to 3)
        val fresh = listOf(ch("a2", 1), ch("b", 2), ch("c", 3), ch("d", 4))
        assertEquals(listOf("d"), newChaptersByIds(fresh, stored, 3).map { it.id })
    }

    @Test
    fun rekeyMatchesOnDeclaredNumberWhenPresent() {
        val stored = listOf(
            com.abhinavxt.novelforge.data.database.StoredChapterKey("a", 1, 1.0),
            com.abhinavxt.novelforge.data.database.StoredChapterKey("b", 2, 2.0),
            com.abhinavxt.novelforge.data.database.StoredChapterKey("c", 3, 3.0)
        )
        // "b" re-keyed and shifted to ordinal 3 by a new 1.5; the 1.5 is new, the re-keyed 2.0 is not.
        val fresh = listOf(ch("a", 1, 1.0), ch("n", 2, 1.5), ch("b2", 3, 2.0), ch("c", 4, 3.0))
        assertEquals(listOf("n"), newChaptersByIds(fresh, stored, 2).map { it.id })
    }

    @Test
    fun capFallsBackToNumberAboveMax() {
        val stored = refs(*(1..30).map { "s$it" to it }.toTypedArray())
        // 25 unknown mid-list ids with no vanished match: more than 20 and more than half of 30.
        val fresh = stored.map { ch(it.id, it.number) } + (1..25).map { ch("m$it", 5) }
        assertTrue(newChaptersByIds(fresh, stored, 30).isEmpty())
        // Under the cap they are reported.
        val few = stored.map { ch(it.id, it.number) } + (1..3).map { ch("m$it", 5) }
        assertEquals(3, newChaptersByIds(few, stored, 30).size)
    }

    @Test
    fun lockedChaptersPulledThenReleasedAreNew() {
        val stored = refs(*(1..110).map { "s$it" to it }.toTypedArray())
        // 101-110 vanished; real 101-103 appear (new ids) beyond the matched boundary (100).
        val fresh = (1..100).map { ch("s$it", it) } + (101..103).map { ch("r$it", it) }
        assertEquals(listOf("r101", "r102", "r103"), newChaptersByIds(fresh, stored, 110).map { it.id })
    }

    @Test
    fun mixedDeclaredAndUndeclaredRekeyIsNotNew() {
        val stored = listOf(
            com.abhinavxt.novelforge.data.database.StoredChapterKey("a", 1, null),
            com.abhinavxt.novelforge.data.database.StoredChapterKey("b", 2, null),
            com.abhinavxt.novelforge.data.database.StoredChapterKey("c", 3, null)
        )
        // b re-keyed and now declares a number; stored side has none, so compare by ordinal.
        val fresh = listOf(ch("a", 1), ch("b2", 2, 2.0), ch("c", 3))
        assertTrue(newChaptersByIds(fresh, stored, 3).isEmpty())
    }

    @Test
    fun emptyLibraryTreatsEverythingAsNew() {
        val fresh = listOf(ch("a", 1), ch("b", 2))
        assertEquals(2, newChaptersByIds(fresh, emptyList(), 0).size)
    }

    @Test
    fun noChangeReportsNothing() {
        val fresh = listOf(ch("a", 1), ch("b", 2))
        assertTrue(newChaptersByIds(fresh, refs("a" to 1, "b" to 2), 2).isEmpty())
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
            val stored = dao.getChapterRefs("n")
            val new = newChaptersByIds(fresh, stored, 2)
            storeFreshChapters(
                dao, db.readingProgressDao(), "n",
                new.map { ChapterEntity(it.id, "n", it.number, it.title, it.url, chapterNumber = it.chapterNumber) },
                fresh.filter { f -> stored.any { it.id == f.id } }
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
            val new = newChaptersByIds(fresh, dao.getChapterRefs("n"), dao.getMaxChapterNumber("n") ?: 0)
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
