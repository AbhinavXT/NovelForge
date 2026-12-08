package com.abhinavxt.novelforge.ui.viewmodel

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.ChapterEntity
import com.abhinavxt.novelforge.data.database.NovelEntity
import com.abhinavxt.novelforge.data.manga.RemoteChapterDownloader
import com.abhinavxt.novelforge.data.model.Chapter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The list's delete-with-Undo against the real DAOs: only the tapped chapter goes, and the list's state follows the database. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ChapterDownloadDeleteTest {

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After
    fun close() {
        scope.cancel()
        db.close()
    }

    private suspend fun seed(downloaded: Set<Int>) {
        db.novelDao().insertNovel(NovelEntity("n", "Book", "", null, "", "src", "", 20))
        db.chapterDao().insertChapters((1..20).map { ChapterEntity("c$it", "n", it, "Chapter $it", "url$it") })
        downloaded.forEach { db.chapterDao().markChapterDownloaded("c$it", "x", 1L) }
    }

    private suspend fun listFromDb(): List<Chapter> {
        val ids = db.chapterDao().getDownloadedChapterIds("n").toSet()
        return (1..20).map { Chapter("c$it", it, "Chapter $it", "url$it", "c$it" in ids) }
    }

    @Test
    fun offlineFilterAndDescendingOrderDeleteExactlyTheTappedChapter() = runBlocking {
        seed(setOf(2, 3, 13, 20))
        val downloader = RemoteChapterDownloader(context.filesDir, db)
        val deletes = PendingDownloadDeletes(scope, 100) { downloader.delete("n", it) }

        // The list as shown: Offline filter on, newest first. The tap is on the row for ch3.
        val shown = orderChapters(listFromDb(), true).filter { it.isDownloaded }
        assertEquals(listOf("c20", "c13", "c3", "c2"), shown.map { it.id })
        deletes.request(shown[2].id)
        delay(800)

        assertEquals(setOf("c2", "c13", "c20"), db.chapterDao().getDownloadedChapterIds("n").toSet())
        assertEquals(false, db.chapterDao().isDownloaded("c3"))
    }

    @Test
    fun afterTheCommitTheListStateShowsNotDownloadedWithoutReopening() = runBlocking {
        seed(setOf(2, 3, 13))
        val downloader = RemoteChapterDownloader(context.filesDir, db)
        // A copy of the list taken before the delete, as a late writer would put back.
        val stale = listFromDb()
        val deletes = PendingDownloadDeletes(scope, 100) { downloader.delete("n", it) }
        deletes.request("c3")
        delay(800)

        val ids = db.chapterDao().observeDownloadedChapterIds("n").first().toSet()
        val synced = withDownloadedFlags(stale, ids)!!
        assertEquals(false, synced.first { it.id == "c3" }.isDownloaded)
        assertEquals(true, synced.first { it.id == "c13" }.isDownloaded)
        assertNull(withDownloadedFlags(synced, ids))
    }

    @Test
    fun aDownloadTurnsTheFlagOnInTheListState() = runBlocking {
        seed(setOf(2))
        val before = listFromDb()
        db.chapterDao().markChapterDownloaded("c5", "x", 2L)
        val ids = db.chapterDao().observeDownloadedChapterIds("n").first().toSet()
        val synced = withDownloadedFlags(before, ids)!!
        assertEquals(setOf("c2", "c5"), synced.filter { it.isDownloaded }.map { it.id }.toSet())
    }
}
