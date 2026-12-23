package com.abhinavxt.novelforge.data.tts.export

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.AudioBookSettingsEntity
import com.abhinavxt.novelforge.data.database.AudioExportChapterEntity as Row
import com.abhinavxt.novelforge.data.database.AudioExportDao
import com.abhinavxt.novelforge.data.database.AudioExportJobEntity as Job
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
class AutoExporterTest {
    private lateinit var db: AppDatabase
    private lateinit var dao: AudioExportDao
    private var book = (1..5).map { AutoChapter("c$it", "Title $it", true) }
    private val downloads = ArrayList<List<String>>()
    private var kicks = 0
    private var n = 0
    private val spec = ExportSpec(voice = VoiceSpec(modelId = "voice-a"))

    private fun exporter() = AutoExporter(
        dao, chapters = { book }, download = { _, _, ids -> downloads += ids }, kick = { kicks++ },
        clock = { 100L }, newId = { "auto${n++}" },
    )

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Application>(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        dao = db.audioExportDao()
    }

    @After fun tearDown() = db.close()

    private suspend fun settings(auto: Boolean = true, s: ExportSpec = spec) =
        dao.upsertBookSettings(AudioBookSettingsEntity("novel", s.toJson(), autoExport = auto))

    private suspend fun autoJobs() = dao.getJobsForNovel("novel").filter { it.kind == Job.KIND_AUTO_NEW_CHAPTERS }

    @Test fun toggleOffEnqueuesNothing() = runBlocking {
        settings(auto = false)
        exporter().onNewChapters("novel", "Book", listOf("c4"))
        assertEquals(0, dao.getJobsForNovel("novel").size)
        assertEquals(0, kicks)
    }

    @Test fun noSettingsEnqueuesNothing() = runBlocking {
        exporter().onNewChapters("novel", "Book", listOf("c4"))
        assertEquals(0, dao.getJobsForNovel("novel").size)
    }

    @Test fun newChaptersBecomeOneQueuedAutoJobWithTheSavedSpec() = runBlocking {
        settings()
        exporter().onNewChapters("novel", "Book", listOf("c4", "c5"))
        val job = autoJobs().single()
        assertEquals(Job.STATUS_QUEUED, job.status)
        assertEquals(2, job.totalChapters)
        assertEquals(listOf(4 to "c4", 5 to "c5"), dao.getChapters(job.id).sortedBy { it.ord }.map { it.ord to it.chapterId })
        val s = ExportSpec.fromJson(job.specJson)!!
        assertEquals("voice-a", s.voice.modelId)
        assertEquals(listOf("c4", "c5"), s.chapters.ids)
        assertEquals(1, kicks)
        assertEquals(0, downloads.size)
    }

    @Test fun laterChecksMergeIntoTheSameJob() = runBlocking {
        settings()
        exporter().onNewChapters("novel", "Book", listOf("c4"))
        exporter().onNewChapters("novel", "Book", listOf("c4", "c5")) // c4 again: no duplicate row
        val job = autoJobs().single()
        assertEquals(2, job.totalChapters)
        assertEquals(listOf("c4", "c5"), dao.getChapters(job.id).sortedBy { it.ord }.map { it.chapterId })
        assertEquals(listOf("c4", "c5"), ExportSpec.fromJson(job.specJson)!!.chapters.ids)
    }

    @Test fun aRunningJobIsNotMergedInto() = runBlocking {
        settings()
        exporter().onNewChapters("novel", "Book", listOf("c4"))
        dao.setStatus("auto0", Job.STATUS_RUNNING)
        exporter().onNewChapters("novel", "Book", listOf("c5"))
        assertEquals(2, autoJobs().size)
        assertEquals(1, dao.getChapters("auto0").size)
    }

    @Test fun missingChaptersWaitDownloadThenRun() = runBlocking {
        settings()
        book = book.map { if (it.id == "c5") it.copy(isDownloaded = false) else it }
        exporter().onNewChapters("novel", "Book", listOf("c4", "c5"))
        val job = autoJobs().single()
        assertEquals(Job.STATUS_WAITING, job.status)
        assertEquals(Job.WAIT_CONTENT, job.waitReason)
        assertEquals(listOf(listOf("c5")), downloads)
        assertNull(dao.nextRunnable())

        exporter().onContentLanded() // still missing: stays parked
        assertEquals(Job.STATUS_WAITING, dao.getJob(job.id)!!.status)

        book = book.map { it.copy(isDownloaded = true) }
        exporter().onContentLanded()
        assertEquals(Job.STATUS_QUEUED, dao.getJob(job.id)!!.status)
        assertEquals(job.id, dao.nextRunnable()!!.id)
        assertEquals(1, kicks)
    }

    @Test fun mergingDownloadedChaptersIntoAWaitingJobKeepsItWaitingUntilAllLanded() = runBlocking {
        settings()
        book = book.map { if (it.id == "c4") it.copy(isDownloaded = false) else it }
        exporter().onNewChapters("novel", "Book", listOf("c4"))
        exporter().onNewChapters("novel", "Book", listOf("c5"))
        val job = autoJobs().single()
        assertEquals(Job.STATUS_WAITING, job.status)
        assertEquals(2, job.totalChapters)
    }

    @Test fun mergeRacingAClaimLeavesTheRunningJobAloneAndMakesAnotherJob() = runBlocking {
        settings()
        exporter().onNewChapters("novel", "Book", listOf("c4"))
        val before = dao.getJob("auto0")!!
        // The worker claims the job after the merge has read it (getChapters) and before it writes.
        val racing = object : AudioExportDao by dao {
            override suspend fun getChapters(jobId: String) = dao.getChapters(jobId).also { dao.claimJob(jobId) }
        }
        AutoExporter(racing, chapters = { book }, download = { _, _, _ -> }, kick = { }, clock = { 100L }, newId = { "auto${n++}" })
            .onNewChapters("novel", "Book", listOf("c5"))
        val running = dao.getJob("auto0")!!
        assertEquals(Job.STATUS_RUNNING, running.status)
        assertEquals(before.specJson, running.specJson)
        assertEquals(1, running.totalChapters)
        assertEquals(listOf("c4"), dao.getChapters("auto0").map { it.chapterId }) // no stray row on the running job
        val fresh = autoJobs().single { it.id != "auto0" }
        assertEquals(Job.STATUS_QUEUED, fresh.status)
        assertEquals(listOf("c5"), dao.getChapters(fresh.id).map { it.chapterId })
        assertEquals(listOf("c5"), ExportSpec.fromJson(fresh.specJson)!!.chapters.ids)
    }

    @Test fun mergeNeverRevivesAPausedJobOrChangesItsStatus() = runBlocking {
        settings()
        exporter().onNewChapters("novel", "Book", listOf("c4"))
        dao.setStatus("auto0", Job.STATUS_PAUSED, Job.WAIT_USER)
        assertEquals(true, dao.mergeAuto("auto0", "{}", listOf(Row("auto0", "c5", 5, "T")), false))
        assertEquals(Job.STATUS_PAUSED, dao.getJob("auto0")!!.status)
        assertEquals(2, dao.getJob("auto0")!!.totalChapters)
    }

    @Test fun followUpMergesIntoAnEarlierUnfinishedAutoJob() = runBlocking {
        settings()
        exporter().onNewChapters("novel", "Book", listOf("c4"))
        dao.setStatus("auto0", Job.STATUS_WAITING, Job.WAIT_STORAGE_FULL)
        dao.upsertJob(Job("auto1", "novel", "Book", Job.KIND_AUTO_NEW_CHAPTERS, Job.STATUS_QUEUED, position = 9, specJson = spec.toJson(), createdAt = 200))
        dao.upsertChapters(listOf(Row("auto1", "c5", 5, "T5")))
        val follow = dao.getJob("auto1")!!
        assertEquals(true, com.abhinavxt.novelforge.worker.mergeIntoEarlierAutoJob(dao, follow))
        assertNull(dao.getJob("auto1"))
        val earlier = dao.getJob("auto0")!!
        assertEquals(Job.STATUS_QUEUED, earlier.status)
        assertEquals(2, earlier.totalChapters)
        assertEquals(listOf("c4", "c5"), dao.getChapters("auto0").sortedBy { it.ord }.map { it.chapterId })
        assertEquals("auto0", dao.nextRunnable()!!.id)
        // nothing earlier: no merge
        assertEquals(false, com.abhinavxt.novelforge.worker.mergeIntoEarlierAutoJob(dao, earlier))
    }

    @Test fun pendingRowsBlockDone() = runBlocking {
        settings()
        exporter().onNewChapters("novel", "Book", listOf("c4", "c5"))
        dao.claimJob("auto0")
        assertEquals(0, dao.markDoneIfComplete("auto0", null, 9))
        dao.getChapters("auto0").forEach { dao.updateChapter(it.copy(status = Row.CHAPTER_DONE)) }
        assertEquals(1, dao.markDoneIfComplete("auto0", "[]", 9))
        assertEquals(Job.STATUS_DONE, dao.getJob("auto0")!!.status)
    }

    @Test fun recordedOutputsLetAnAutoRunAppendAfterClearFinished() = runBlocking {
        settings()
        val manual = Job("m", "novel", "Book", Job.KIND_MANUAL, Job.STATUS_DONE, position = 0, specJson = spec.toJson(), finishedAt = 1)
        val outs = listOf(ExportOutput("book.m4b", 1, 1, 3, 99))
        ExportWiring.recordOutputs(dao, "novel", spec, outs, "Chapter", 5)
        dao.upsertJob(manual); dao.archiveDoneJobs(); dao.deleteFailedJobs() // Clear finished
        exporter().onNewChapters("novel", "Book", listOf("c4"))
        val auto = autoJobs().single()
        assertEquals("book.m4b", ExportWiring.appendableVolume(dao, auto, ExportSpec.fromJson(auto.specJson)!!, "Chapter")?.uri)
        // a changed voice never appends to the recorded volume
        val other = spec.copy(voice = spec.voice.copy(modelId = "voice-b"))
        assertNull(ExportWiring.appendableVolume(dao, auto, other, "Chapter"))
        // recording again merges by volume
        ExportWiring.recordOutputs(dao, "novel", spec, listOf(ExportOutput("book.m4b", 1, 1, 5, 120), ExportOutput("book2.m4b", 2, 6, 7, 5)), "Chapter", 6)
        assertEquals("book2.m4b", ExportWiring.appendableVolume(dao, auto, spec, "Chapter")?.uri)
    }

    @Test fun voiceMissingJobMergeNotifiesOnce() = runBlocking {
        settings()
        val told = ArrayList<String>()
        val ex = AutoExporter(dao, chapters = { book }, download = { _, _, _ -> }, kick = { }, clock = { 1 }, newId = { "a${n++}" },
            notifyVoiceNeeded = { id, _ -> told += id })
        ex.onNewChapters("novel", "Book", listOf("c4"))
        dao.setStatus("a0", Job.STATUS_WAITING, Job.WAIT_VOICE_MISSING)
        ex.onNewChapters("novel", "Book", listOf("c5"))
        assertEquals(listOf("a0"), told)
    }

    @Test fun voiceChangedSinceLastExportBuildsNewVolumesNotAnAppend() = runBlocking {
        val old = ExportOutput("book.m4b", 1, 1, 3, 99)
        dao.upsertJob(Job("old", "novel", "Book", Job.KIND_MANUAL, Job.STATUS_DONE, position = 0, specJson = spec.toJson(),
            outputsJson = ExportOutput.listToJson(listOf(old)), finishedAt = 1))
        // same voice: the auto job (new chapters only) appends to the old volume
        settings()
        exporter().onNewChapters("novel", "Book", listOf("c4"))
        val same = autoJobs().single()
        assertEquals("book.m4b", ExportWiring.appendableVolume(dao, same, ExportSpec.fromJson(same.specJson)!!, "Chapter")?.uri)
        // voice changed in the saved spec: new volume
        dao.setStatus(same.id, Job.STATUS_CANCELLED)
        settings(s = spec.copy(voice = spec.voice.copy(modelId = "voice-b")))
        exporter().onNewChapters("novel", "Book", listOf("c5"))
        val changed = autoJobs().first { it.status == Job.STATUS_QUEUED }
        assertNull(ExportWiring.appendableVolume(dao, changed, ExportSpec.fromJson(changed.specJson)!!, "Chapter"))
    }
}
