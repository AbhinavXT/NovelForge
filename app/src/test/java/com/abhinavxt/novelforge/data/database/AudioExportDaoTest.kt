package com.abhinavxt.novelforge.data.database

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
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
    fun reorderRollsBackWhenAnUpdateFailsPartway() = runBlocking {
        dao.upsertJob(job("a", 10))
        dao.upsertJob(job("b", 20))
        dao.upsertJob(job("c", 30))
        // Make the second position write (to position 1) fail.
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_pos BEFORE UPDATE OF position ON audio_export_jobs WHEN NEW.position = 1 " +
                "BEGIN SELECT RAISE(ABORT, 'boom'); END"
        )
        var failed = false
        try {
            dao.reorder(listOf("c", "a", "b"))
        } catch (_: Exception) {
            failed = true
        }
        assertEquals(true, failed)
        assertEquals(listOf(10, 20, 30), listOf("a", "b", "c").map { dao.getJob(it)!!.position })
    }

    @Test
    fun reorderPlacesUnlistedJobsAfterWithUniquePositions() = runBlocking {
        dao.upsertJob(job("a", 1))
        dao.upsertJob(job("b", 2))
        dao.upsertJob(job("c", 3))
        dao.upsertJob(job("d", 4))
        dao.reorder(listOf("d", "b"))
        assertEquals(listOf("d", "b", "a", "c"), dao.allJobIdsInOrder())
        assertEquals(listOf(0, 1, 2, 3), dao.allJobIdsInOrder().map { dao.getJob(it)!!.position })
    }

    @Test
    fun upsertingExistingJobKeepsItsChapterRows() = runBlocking {
        dao.upsertJob(job("a", 0))
        dao.upsertChapters(listOf(chapter("a", "c1", 1), chapter("a", "c2", 2)))
        dao.upsertJob(job("a", 0, AudioExportJobEntity.STATUS_RUNNING))
        assertEquals(AudioExportJobEntity.STATUS_RUNNING, dao.getJob("a")!!.status)
        assertEquals(2, dao.getChapters("a").size)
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
    fun deleteFailedJobsCascadesAndKeepsActive() = runBlocking {
        dao.upsertJob(job("done", 0, AudioExportJobEntity.STATUS_FAILED))
        dao.upsertJob(job("live", 1))
        dao.upsertChapters(listOf(chapter("done", "c1", 1), chapter("live", "c1", 1)))
        dao.deleteFailedJobs()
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

    @Test
    fun chapterRowsForNovelJoinTheirJobStatusAndLeaveOtherBooksOut() = runBlocking {
        dao.upsertJob(job("j1", 1, AudioExportJobEntity.STATUS_DONE))
        dao.upsertJob(job("j2", 2).copy(novelId = "other"))
        dao.upsertChapters(listOf(chapter("j1", "c1", 1, AudioExportChapterEntity.CHAPTER_DONE), chapter("j2", "x", 1)))
        val rows = dao.observeChapterRowsForNovel("n").first()
        assertEquals(listOf(NovelExportRow("j1", "c1", AudioExportChapterEntity.CHAPTER_DONE, AudioExportJobEntity.STATUS_DONE)), rows)
        assertEquals(listOf("j1"), dao.observeJobsForNovel("n").first().map { it.id })
    }

    @Test
    fun archivingKeepsFinishedJobsAndTheirChaptersWhileFailedOnesAreDeleted() = runBlocking {
        dao.upsertJob(job("done", 1, AudioExportJobEntity.STATUS_DONE))
        dao.upsertJob(job("bad", 2, AudioExportJobEntity.STATUS_FAILED))
        dao.upsertJob(job("old", 3, AudioExportJobEntity.STATUS_CANCELLED))
        dao.upsertChapters(listOf(chapter("done", "c1", 1, AudioExportChapterEntity.CHAPTER_DONE)))
        dao.archiveDoneJobs()
        dao.deleteFailedJobs()
        assertEquals(listOf("done"), dao.observeJobs().first().map { it.id })
        assertEquals(AudioExportJobEntity.STATUS_ARCHIVED, dao.getJob("done")!!.status)
        // Exported marks survive the clear.
        val rows = dao.observeChapterRowsForNovel("n").first()
        val status = com.abhinavxt.novelforge.data.tts.export.QuickExport.status(
            rows, dao.observeJobsForNovel("n").first().map { it.copy(specJson = com.abhinavxt.novelforge.data.tts.export.ExportSpec().toJson()) }, null
        )
        assertEquals(setOf("c1"), status.exported)
        // Archived jobs are never claimed or runnable.
        assertNull(dao.nextRunnable())
        assertEquals(0, dao.claimJob("done"))
        assertEquals(0, dao.archiveJob("bad"))
    }

    @Test
    fun anArchivedBookStillOffersItsLastVolumeForAppending() = runBlocking {
        val spec = com.abhinavxt.novelforge.data.tts.export.ExportSpec()
        val out = com.abhinavxt.novelforge.data.tts.export.ExportOutput("content://v1", 1, 1, 10, 100)
        dao.upsertJob(
            job("done", 1, AudioExportJobEntity.STATUS_DONE).copy(
                specJson = spec.toJson(), outputsJson = com.abhinavxt.novelforge.data.tts.export.ExportOutput.listToJson(listOf(out)), finishedAt = 5
            )
        )
        dao.archiveDoneJobs()
        val auto = job("auto", 2).copy(kind = AudioExportJobEntity.KIND_AUTO_NEW_CHAPTERS, specJson = spec.toJson())
        val found = com.abhinavxt.novelforge.data.tts.export.ExportWiring.appendableVolume(dao, auto, spec, "Chapter")
        assertEquals("content://v1", found?.uri)
    }

    @Test
    fun anAppendJobStartedFromTheBookPageFindsTheLastVolumeToo() = runBlocking {
        val spec = com.abhinavxt.novelforge.data.tts.export.ExportSpec()
        val out = com.abhinavxt.novelforge.data.tts.export.ExportOutput("content://v1", 1, 1, 10, 100)
        dao.upsertJob(
            job("done", 1, AudioExportJobEntity.STATUS_DONE).copy(
                specJson = spec.toJson(), outputsJson = com.abhinavxt.novelforge.data.tts.export.ExportOutput.listToJson(listOf(out)), finishedAt = 5
            )
        )
        val append = job("app", 2).copy(kind = AudioExportJobEntity.KIND_APPEND_CHAPTERS, specJson = spec.toJson())
        assertEquals("content://v1", com.abhinavxt.novelforge.data.tts.export.ExportWiring.appendableVolume(dao, append, spec, "Chapter")?.uri)
        val manual = append.copy(kind = AudioExportJobEntity.KIND_MANUAL)
        assertNull(com.abhinavxt.novelforge.data.tts.export.ExportWiring.appendableVolume(dao, manual, spec, "Chapter"))
    }
}
