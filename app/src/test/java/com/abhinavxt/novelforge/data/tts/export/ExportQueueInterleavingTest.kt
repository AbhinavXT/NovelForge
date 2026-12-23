package com.abhinavxt.novelforge.data.tts.export

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ForegroundInfo
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.AudioExportChapterEntity as Row
import com.abhinavxt.novelforge.data.database.AudioExportDao
import com.abhinavxt.novelforge.data.database.AudioExportJobEntity as Job
import com.abhinavxt.novelforge.worker.AudioExportDeps
import com.abhinavxt.novelforge.worker.AudioExportWorker
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.random.Random

/** Queue order under reorder / pause / resume / remove interleavings (checked against a tiny model) and ARCHIVED rules. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ExportQueueInterleavingTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: AppDatabase
    private lateinit var dao: AudioExportDao
    private lateinit var queue: AudioExportQueue
    private var tick = 0L
    private val ran = ArrayList<String>()

    private val notifier = object : ExportNotifier {
        override fun foregroundInfo(jobId: String, title: String, progress: JobProgress?) = ForegroundInfo(1, android.app.Notification())
        override fun progress(jobId: String, title: String, progress: JobProgress) {}
        override fun done(jobId: String, title: String, outputs: List<ExportOutput>) {}
        override fun failed(jobId: String, title: String, message: String) {}
        override fun paused(jobId: String, title: String, reason: ExportWaitReason, message: String?) {}
        override fun clearProgress() {}
    }

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        dao = db.audioExportDao()
        ExportRunState.reset()
        context.getSharedPreferences(ExportQueuePrefs.PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        WorkManagerTestInitHelper.initializeTestWorkManager(context, Configuration.Builder().setExecutor { /* scheduled work never runs by itself; tests drive the worker */ }.build())
        queue = AudioExportQueue(context, dao, FileSegmentStore(File(context.cacheDir, "qseg")), clock = { ++tick })
        AudioExportWorker.depsProvider = {
            AudioExportDeps(
                dao = dao,
                runner = object : JobRunner {
                    override suspend fun run(jobId: String, hooks: ExportHooks, stop: StopSignal): JobOutcome {
                        ran += jobId
                        dao.getChapters(jobId).forEach { dao.updateChapter(it.copy(status = Row.CHAPTER_DONE)) }
                        return JobOutcome.Done()
                    }
                },
                notifier = notifier, segments = FileSegmentStore(File(context.cacheDir, "qseg")), clock = { 1L },
                stopReasonOf = { WorkInfo.STOP_REASON_NOT_STOPPED }, promote = { _, _ -> },
            )
        }
    }

    @After fun tearDown() { db.close(); ExportRunState.reset() }

    private fun job(id: String, kind: String = Job.KIND_MANUAL, status: String = Job.STATUS_QUEUED, pos: Int = 0) =
        Job(id, "n", "Book $id", kind, status, position = pos, specJson = ExportSpec().toJson(), totalChapters = 1)

    private suspend fun add(id: String) = queue.enqueue(job(id), listOf(Row(id, "c-$id", 1, "T")))

    private fun worker() = runBlocking { TestListenableWorkerBuilder<AudioExportWorker>(context).build().doWork() }

    // ---------------------------------------------------------------- model-based interleavings

    private class Model {
        val order = ArrayList<String>()
        val status = HashMap<String, String>()
        fun next() = order.firstOrNull { status[it] == Job.STATUS_QUEUED }
    }

    @Test fun randomInterleavingsMatchTheModelAtEveryStep() = runBlocking {
        for (seed in 1..25) {
            val rnd = Random(seed)
            db.clearAllTables()
            val m = Model()
            var n = 0
            fun check(step: String) = runBlocking {
                assertEquals("seed $seed after $step: order", m.order.toList(), dao.allJobIdsInOrder())
                assertEquals("seed $seed after $step: next", m.next(), dao.nextRunnable()?.id)
                m.order.forEach { assertEquals("seed $seed $step: status of $it", m.status[it], dao.getJob(it)!!.status) }
                val positions = dao.observeJobs().first().map { it.position }
                assertEquals("seed $seed after $step: duplicate positions $positions", positions.size, positions.toSet().size)
            }
            repeat(45) {
                val ids = m.order.toList()
                when (rnd.nextInt(8)) {
                    0, 1 -> { val id = "j${n++}"; add(id); m.order += id; m.status[id] = Job.STATUS_QUEUED; check("enqueue $id") }
                    2 -> if (ids.isNotEmpty()) {
                        val pick = ids.shuffled(rnd).take(1 + rnd.nextInt(ids.size)).toMutableList()
                        if (rnd.nextInt(4) == 0) pick.add(rnd.nextInt(pick.size + 1), "ghost")
                        queue.reorder(pick)
                        val real = pick.filter { it in m.order }
                        val rest = m.order.filter { it !in real }
                        m.order.clear(); m.order += real + rest
                        check("reorder $pick")
                    }
                    3 -> if (ids.isNotEmpty()) {
                        val id = ids.random(rnd); queue.pause(id)
                        if (m.status[id] == Job.STATUS_QUEUED || m.status[id] == Job.STATUS_WAITING) m.status[id] = Job.STATUS_PAUSED
                        check("pause $id")
                    }
                    4 -> if (ids.isNotEmpty()) {
                        val id = ids.random(rnd); queue.resume(id)
                        if (m.status[id] in setOf(Job.STATUS_PAUSED, Job.STATUS_WAITING, Job.STATUS_FAILED)) m.status[id] = Job.STATUS_QUEUED
                        check("resume $id")
                    }
                    5 -> if (ids.isNotEmpty()) {
                        val id = ids.random(rnd); queue.remove(id)
                        if (m.status[id] in Job.ACTIVE_STATUSES) m.status[id] = Job.STATUS_CANCELLED
                        check("remove $id")
                    }
                    6 -> m.next()?.let { id ->
                        assertEquals(1, dao.claimJob(id)); assertEquals(0, dao.claimJob(id))
                        dao.setStatus(id, Job.STATUS_DONE); m.status[id] = Job.STATUS_DONE
                        if (rnd.nextBoolean()) { dao.archiveJob(id); m.status[id] = Job.STATUS_ARCHIVED }
                        check("run $id")
                    }
                    7 -> m.next()?.let { id ->
                        dao.setStatus(id, Job.STATUS_WAITING, Job.WAIT_STORAGE_FULL); m.status[id] = Job.STATUS_WAITING
                        check("wait $id")
                    }
                }
            }
            // drain with the real worker: it must run exactly the queued jobs, in model order
            val expected = m.order.filter { m.status[it] == Job.STATUS_QUEUED }
            ran.clear(); worker()
            assertEquals("seed $seed drain", expected, ran.toList())
        }
    }

    @Test fun resumedJobKeepsItsOriginalPlaceNotTheEnd() = runBlocking {
        add("a"); add("b"); add("c")
        queue.pause("a")
        assertEquals("b", dao.nextRunnable()!!.id)
        queue.resume("a")
        assertEquals("a", dao.nextRunnable()!!.id)
        queue.reorder(listOf("c", "a"))
        queue.pause("c"); queue.pause("a")
        assertEquals("b", dao.nextRunnable()!!.id)
        queue.resume("a"); queue.resume("c")
        assertEquals(listOf("c", "a", "b"), dao.allJobIdsInOrder())
        assertEquals("c", dao.nextRunnable()!!.id)
    }

    @Test fun removedJobCanNeverComeBackByResumeOrReorder() = runBlocking {
        add("a"); add("b")
        queue.remove("a")
        queue.resume("a")
        queue.reorder(listOf("a", "b"))
        assertEquals(Job.STATUS_CANCELLED, dao.getJob("a")!!.status)
        assertEquals("b", dao.nextRunnable()!!.id)
        ran.clear(); worker()
        assertEquals(listOf("b"), ran)
    }

    @Test fun reorderWhileTheRunningJobIsPausedDoesNotLetItSkipTheLine() = runBlocking {
        add("a"); add("b"); add("c")
        dao.claimJob("a") // a is running
        ExportRunState.currentJobId = "a"
        queue.pause("a") // request only; row is the worker's to write
        assertEquals(Job.STATUS_RUNNING, dao.getJob("a")!!.status)
        queue.reorder(listOf("c", "b", "a"))
        assertEquals("c", dao.nextRunnable()!!.id) // RUNNING a is never returned
        ExportRunState.reset()
    }

    // ---------------------------------------------------------------- ARCHIVED is inert

    private suspend fun archived(id: String, kind: String = Job.KIND_MANUAL) {
        dao.upsertJob(job(id, kind, Job.STATUS_DONE, pos = 0).copy(outputsJson = ExportOutput.listToJson(listOf(ExportOutput("u", 1, 1, 1, 1)))))
        dao.upsertChapters(listOf(Row(id, "c-$id", 1, "T", status = Row.CHAPTER_DONE)))
        assertEquals(1, dao.archiveJob(id))
    }

    @Test fun archivedJobsAreNeverClaimedRunOrReturnedAsRunnable() = runBlocking {
        archived("old")
        assertNull(dao.nextRunnable())
        assertEquals(0, dao.claimJob("old"))
        ran.clear(); worker()
        assertTrue(ran.isEmpty())
        assertEquals(Job.STATUS_ARCHIVED, dao.getJob("old")!!.status)
    }

    @Test fun nothingInTheQueueApiRevivesAnArchivedJob() = runBlocking {
        archived("old")
        add("live")
        queue.resume("old"); queue.pause("old"); queue.remove("old")
        queue.resumeLowMemory(); queue.resumeNetwork(unmetered = true, wifiOnly = false); queue.onAppStart()
        queue.reorder(listOf("old", "live"))
        assertEquals(0, dao.resetStaleForWorkerStart())
        assertEquals(Job.STATUS_ARCHIVED, dao.getJob("old")!!.status)
        assertEquals(1, dao.getChapters("old").size) // remove() must not delete or cancel it
        queue.removeFinished("old")
        queue.clearFinished()
        assertEquals(Job.STATUS_ARCHIVED, dao.getJob("old")!!.status)
        assertEquals("live", dao.nextRunnable()!!.id)
    }

    @Test fun anArchivedWaitingLookalikeIsNotKicked() = runBlocking {
        archived("old")
        queue.kick()
        val infos = WorkManager.getInstance(context).getWorkInfosForUniqueWork(AudioExportWorker.UNIQUE_WORK).get()
        assertTrue("worker scheduled for an archived job: $infos", infos.isEmpty())
    }

    @Test fun autoMergeNeverTouchesAnArchivedAutoJob() = runBlocking {
        archived("old", Job.KIND_AUTO_NEW_CHAPTERS)
        assertFalse(dao.mergeAuto("old", ExportSpec().toJson(), listOf(Row("old", "new", 2, "New")), waiting = false))
        assertEquals(1, dao.getChapters("old").size)
        assertEquals(1, dao.getJob("old")!!.totalChapters)
        // and the follow-up merge refuses an archived target and an archived source
        dao.upsertJob(job("follow", Job.KIND_AUTO_NEW_CHAPTERS))
        dao.upsertChapters(listOf(Row("follow", "x", 5, "X")))
        assertFalse(dao.mergeFollowUp("follow", "old"))
        assertEquals(Job.STATUS_ARCHIVED, dao.getJob("old")!!.status)
        assertEquals(1, dao.getChapters("follow").size)
        assertFalse(dao.mergeFollowUp("old", "follow"))
    }

    @Test fun autoExporterMakesANewJobInsteadOfMergingIntoAnArchivedOne() = runBlocking {
        archived("old", Job.KIND_AUTO_NEW_CHAPTERS)
        dao.upsertBookSettings(com.abhinavxt.novelforge.data.database.AudioBookSettingsEntity("n", ExportSpec().toJson(), autoExport = true))
        var kicked = 0
        AutoExporter(
            dao, chapters = { listOf(AutoChapter("c-old", "T", true), AutoChapter("new", "N", true)) },
            download = { _, _, _ -> }, kick = { kicked++ }, newId = { "fresh" },
        ).onNewChapters("n", "Book", listOf("new"))
        assertEquals(Job.STATUS_ARCHIVED, dao.getJob("old")!!.status)
        assertEquals(1, dao.getChapters("old").size)
        val fresh = dao.getJob("fresh")!!
        assertEquals(Job.STATUS_QUEUED, fresh.status)
        assertEquals(listOf("new"), dao.getChapters("fresh").map { it.chapterId })
        assertEquals(1, kicked)
    }
}
