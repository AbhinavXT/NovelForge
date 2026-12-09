package com.abhinavxt.novelforge.data

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.ChapterEntity
import com.abhinavxt.novelforge.data.database.DownloadQueueEntity
import com.abhinavxt.novelforge.data.model.Novel
import com.abhinavxt.novelforge.data.model.NovelPreview
import com.abhinavxt.novelforge.data.source.Source
import com.abhinavxt.novelforge.data.source.SourceManager
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ChapterSourceResolutionTest {

    private class FakeSource(override val id: String) : Source {
        override val name = id
        override val baseUrl = "https://$id.test"
        val fetched = mutableListOf<String>()
        override suspend fun search(query: String): List<NovelPreview> = emptyList()
        override suspend fun getPopular(page: Int): List<NovelPreview> = emptyList()
        override suspend fun getNovelDetails(novelUrl: String): Novel? = null
        override suspend fun getChapterContent(chapterUrl: String): String? {
            fetched += chapterUrl
            return "text from $id: $chapterUrl"
        }
    }

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
    private val repo = NovelRepository(db)
    private val queue = DownloadQueue(db.downloadQueueDao(), db.chapterDao())
    private val primary = FakeSource("zzprimary")
    private val member = FakeSource("zzmember")

    @Before
    fun setUp() {
        SourceManager.registerSource(primary)
        SourceManager.registerSource(member)
        runBlocking {
            db.chapterDao().insertChapter(ChapterEntity("zzprimary_1-1", "zzprimary_1", 1, "One", "own-url"))
            db.chapterDao().insertChapter(
                ChapterEntity("zzmember_9-2", "zzprimary_1", 2, "Two", "member-url", originNovelId = "zzmember_9")
            )
        }
    }

    @After
    fun tearDown() {
        SourceManager.unregisterSource("zzprimary")
        SourceManager.unregisterSource("zzmember")
        db.close()
    }

    private fun queued(chapterId: String, n: Int, url: String) = DownloadQueueEntity(
        chapterId = chapterId, novelId = "zzprimary_1", novelTitle = "Book",
        chapterNumber = n, chapterTitle = "Ch $n", chapterUrl = url, addedAt = n.toLong()
    )

    @Test
    fun sourceIdIsTheOriginOrTheEntry() = runBlocking {
        assertEquals("zzprimary_1", repo.sourceIdFor("zzprimary_1", "zzprimary_1-1"))
        assertEquals("zzmember_9", repo.sourceIdFor("zzprimary_1", "zzmember_9-2"))
        assertNull(db.chapterDao().getOriginNovelId("missing"))
    }

    @Test
    fun repositoryFetchesAChapterFromItsOriginSource() = runBlocking {
        assertEquals("text from zzmember: member-url", repo.getChapterContent("zzprimary_1", "zzmember_9-2", "member-url"))
        assertEquals("text from zzprimary: own-url", repo.getChapterContent("zzprimary_1", "zzprimary_1-1", "own-url"))
        assertEquals(listOf("member-url"), member.fetched)
        assertEquals(listOf("own-url"), primary.fetched)
        assertEquals("text from zzmember: member-url", repo.fetchChapterText("zzprimary_1", "zzmember_9-2", "member-url"))
    }

    @Test
    fun downloadFetchesFromTheOriginSource() = runBlocking {
        assertEquals(true, repo.downloadChapter("zzprimary_1", "zzmember_9-2", "member-url"))
        assertEquals(listOf("member-url"), member.fetched)
        assertEquals(emptyList<String>(), primary.fetched)
    }

    @Test
    fun queueRowIsThrottledAndFetchedUnderItsOriginSource() = runBlocking {
        val own = queued("zzprimary_1-1", 1, "own-url")
        val merged = queued("zzmember_9-2", 2, "member-url")
        db.downloadQueueDao().insertAll(listOf(own, merged))

        assertEquals("zzprimary", queue.sourceKeyOf(own))
        assertEquals("zzmember", queue.sourceKeyOf(merged))
        assertEquals("text from zzmember: member-url", queue.fetchText(merged))
        assertEquals("text from zzprimary: own-url", queue.fetchText(own))

        // With the entry's own source busy, the merged chapter (served by the member) is still claimable...
        assertEquals("zzmember_9-2", queue.claimNext(setOf("zzprimary"))!!.chapterId)
        // ...and with the member busy only the own chapter is.
        assertEquals("zzprimary_1-1", queue.claimNext(setOf("zzmember"))!!.chapterId)
    }
}
