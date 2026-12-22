package com.abhinavxt.novelforge.data.database

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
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
class AudioExportDaoTest {

    private lateinit var db: AppDatabase
    private lateinit var dao: AudioExportDao

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Application>(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        dao = db.audioExportDao()
    }

    @After
    fun tearDown() = db.close()

    private fun job(id: String, position: Int, status: String = AudioExportJobEntity.STATUS_QUEUED, createdAt: Long = 1) =
        AudioExportJobEntity(
            id = id, novelId = "n", title = "Book", kind = AudioExportJobEntity.KIND_MANUAL, status = status,
            position = position, specJson = "{}", createdAt = createdAt
        )

    private fun chapter(jobId: String, id: String, ord: Int, status: String = AudioExportChapterEntity.CHAPTER_PENDING) =
        AudioExportChapterEntity(jobId, id, ord, "Chapter $ord", status)

    @Test
    fun nextRunnableIsLowestQueuedPositionThenOldest() = runBlocking {
        assertNull(dao.nextRunnable())
        dao.upsertJob(job("running", 0, AudioExportJobEntity.STATUS_RUNNING))
        dao.upsertJob(job("paused", 1, AudioExportJobEntity.STATUS_PAUSED))
        dao.upsertJob(job("c", 5))
        dao.upsertJob(job("b", 3, createdAt = 9))
        dao.upsertJob(job("a", 3, createdAt = 2))
        assertEquals("a", dao.nextRunnable()!!.id)
        dao.setStatus("a", AudioExportJobEntity.STATUS_DONE)
        assertEquals("b", dao.nextRunnable()!!.id)
        dao.setStatus("b", AudioExportJobEntity.STATUS_WAITING, AudioExportJobEntity.WAIT_STORAGE_FULL)
        assertEquals("c", dao.nextRunnable()!!.id)
        assertEquals(AudioExportJobEntity.WAIT_STORAGE_FULL, dao.getJob("b")!!.waitReason)
    }

    @Test
    fun reorderRewritesPositionsAndChangesNextRunnable() = runBlocking {
        dao.upsertJob(job("a", 10))
        dao.upsertJob(job("b", 20))
        dao.upsertJob(job("c", 30))
        dao.reorder(listOf("c", "a", "b"))
        assertEquals(listOf(0, 1, 2), listOf("c", "a", "b").map { dao.getJob(it)!!.position })
        assertEquals("c", dao.nextRunnable()!!.id)
        assertEquals(2, dao.maxPosition())
    }

    @Test
    fun reorderIsAtomicWhenAnUpdateFails() = runBlocking {
        dao.upsertJob(job("a", 10))
        dao.upsertJob(job("b", 20))
        try {
            db.runInTransaction<Unit> {
                runBlocking { dao.setPosition("a", 99) }
                throw IllegalStateException("boom")
            }
        } catch (_: IllegalStateException) {
        }
        assertEquals(10, dao.getJob("a")!!.position)
    }

    @Test
    fun deletingJobCascadesToChapters() = runBlocking {
        dao.upsertJob(job("a", 0))
        dao.upsertJob(job("b", 1))
        dao.upsertChapters(listOf(chapter("a", "c1", 1), chapter("a", "c2", 2), chapter("b", "c1", 1)))
        dao.deleteJob("a")
        assertEquals(0, dao.getChapters("a").size)
        assertEquals(1, dao.getChapters("b").size)
    }

    @Test
    fun deleteFinishedJobsCascadesAndKeepsActive() = runBlocking {
        dao.upsertJob(job("done", 0, AudioExportJobEntity.STATUS_DONE))
        dao.upsertJob(job("live", 1))
        dao.upsertChapters(listOf(chapter("done", "c1", 1), chapter("live", "c1", 1)))
        dao.deleteFinishedJobs()
        assertNull(dao.getJob("done"))
        assertEquals(0, dao.getChapters("done").size)
        assertEquals(1, dao.getChapters("live").size)
    }

    @Test
    fun chapterCheckpointsComeBackInOrderAndPendingIsFiltered() = runBlocking {
        dao.upsertJob(job("a", 0))
        dao.upsertChapters(listOf(chapter("a", "c3", 3), chapter("a", "c1", 1), chapter("a", "c2", 2)))
        dao.updateChapter(chapter("a", "c1", 1, AudioExportChapterEntity.CHAPTER_DONE).copy(fileUri = "u", durationMs = 5))
        assertEquals(listOf("c1", "c2", "c3"), dao.getChapters("a").map { it.chapterId })
        assertEquals(listOf("c2", "c3"), dao.getPendingChapters("a").map { it.chapterId })
        assertEquals("u", dao.getChapters("a").first().fileUri)
    }

    @Test
    fun bookSettingsRoundTripAndAutoExportFilter() = runBlocking {
        dao.upsertBookSettings(AudioBookSettingsEntity("n1", "{\"v\":1}", autoExport = true, updatedAt = 3))
        dao.upsertBookSettings(AudioBookSettingsEntity("n2", "{}"))
        assertEquals(true, dao.getBookSettings("n1")!!.autoExport)
        assertEquals(listOf("n1"), dao.getAutoExportBooks().map { it.novelId })
        assertEquals(2, dao.getAllBookSettings().size)
        dao.deleteBookSettings("n1")
        assertNull(dao.getBookSettings("n1"))
    }
}
