package com.abhinavxt.novelforge.data.tts.export

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ForegroundInfo
import androidx.work.WorkInfo
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.AudioExportChapterEntity as Row
import com.abhinavxt.novelforge.data.database.AudioExportDao
import com.abhinavxt.novelforge.data.database.AudioExportJobEntity as Job
import com.abhinavxt.novelforge.worker.AudioExportDeps
import com.abhinavxt.novelforge.worker.AudioExportWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Ignore
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * A job must survive the process dying at any stage. A "kill" is a worker run that is cancelled at a chosen point; the
 * hard variant also leaves the row as a dead process would (RUNNING / ASSEMBLING), and a NEW worker instance resumes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ExportKillLifecycleTest {
    @get:Rule val tmp = TemporaryFolder()
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: AppDatabase
    private lateinit var dao: AudioExportDao
    private lateinit var segments: FileSegmentStore
    private val target = FakeTarget()

    private var synthCalls = 0
    private var killAtSynthCall = -1
    private var killRemux = false
    private var keepSegments = false
    private val chaptersLoaded = ArrayList<String>()

    private class PassRemuxer(val kill: () -> Boolean) : SegmentRemuxer {
        override suspend fun remux(inputs: List<File>, output: File, check: () -> Unit, firstIsOldVolume: Boolean): List<Long> {
            if (kill()) throw CancellationException("killed while assembling")
            output.writeBytes(inputs.fold(ByteArray(0)) { a, f -> check(); a + f.readBytes() })
            return inputs.map { it.length() }
        }
    }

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
        segments = FileSegmentStore(tmp.newFolder("seg"))
        ExportRunState.reset()
        WorkManagerTestInitHelper.initializeTestWorkManager(context, Configuration.Builder().build())
        installWorker()
    }

    @After fun tearDown() { db.close(); ExportRunState.reset() }

    /** A new "process": a fresh runner, synth factory and deps over the same database, segment store and target. */
    private fun installWorker() {
        val runner = ExportWiring.buildRunner(
            dao = dao,
            synths = {
                FakeSynth(onCall = { _, _, _ ->
                    synthCalls++
                    if (synthCalls == killAtSynthCall) throw CancellationException("killed while rendering")
                })
            },
            segments = segments,
            targets = { _, _ -> target },
            chapterText = { _, id -> chaptersLoaded += id; LoadedChapter("Paragraph one of $id.\nParagraph two.") },
            covers = { null },
            stagingRoot = tmp.newFolder("stage" + System.nanoTime()),
            chapterWord = "Chapter",
            remuxer = PassRemuxer { killRemux },
            encoders = FakeEncoders(),
            volumeTagger = { _, _, _ -> },
            chapterTagger = { _, _, _ -> },
            localFree = { null },
        )
        AudioExportWorker.depsProvider = {
            AudioExportDeps(
                dao = dao, runner = runner, notifier = notifier, segments = segments, clock = { 5_000L },
                afterDone = { if (!keepSegments) segments.delete(it) },
                stopReasonOf = { WorkInfo.STOP_REASON_PREEMPT }, promote = { _, _ -> },
            )
        }
    }

    private suspend fun enqueue(id: String, chapters: Int = 3, spec: ExportSpec = ExportSpec(format = ExportFormat.M4B_BOOK)) {
        dao.upsertJob(
            Job(id, "novel", "Book", Job.KIND_MANUAL, Job.STATUS_QUEUED, position = 0, specJson = spec.toJson(), createdAt = 1,
                totalChapters = chapters, totalChars = 300L),
        )
        dao.upsertChapters((1..chapters).map { Row(id, "c$it", it, "Title $it") })
    }

    /** One worker run on a brand-new worker instance; true when it was killed. */
    private fun run(): Boolean = try {
        runBlocking { TestListenableWorkerBuilder<AudioExportWorker>(context).build().doWork() }
        false
    } catch (_: CancellationException) { true }

    private fun killRow(id: String, status: String) = runBlocking {
        // a dead process never ran its cleanup: the row keeps whatever it said last
        dao.setStatus(id, status, null, null)
    }

    private fun assertFinishedCleanly(id: String, chapters: Int = 3) = runBlocking {
        val job = dao.getJob(id)!!
        assertEquals("${job.waitReason} ${job.error}", Job.STATUS_DONE, job.status)
        val outs = ExportOutput.listFromJson(job.outputsJson)
        assertEquals(1, outs.size)
        assertEquals(1, outs[0].firstOrd); assertEquals(chapters, outs[0].lastOrd)
        assertTrue(outs.all { target.exists(it.uri) })
        assertEquals("orphan or duplicate files: ${target.files.keys}", 1, target.files.size)
        assertTrue("uncommitted temps left: ${target.temps}", target.temps.isEmpty())
        assertFalse(File(tmp.root, "seg/$id").exists())
        assertEquals(0, dao.getPendingChapters(id).size)
    }

    private fun cleanRunCalls(): Int {
        runBlocking { enqueue("probe") }
        run()
        val n = synthCalls
        assertFinishedCleanly("probe")
        target.files.clear(); synthCalls = 0; chaptersLoaded.clear()
        runBlocking { dao.deleteJob("probe") }
        return n
    }

    // ---------------------------------------------------------------- rendering

    @Test fun killedAtEverySynthCallResumesToDoneWithoutRerenderingFinishedChapters() = runBlocking {
        val total = cleanRunCalls()
        val perChapter = total / 3
        assertTrue(total > 3)
        for (k in 1..total) {
            for (hard in listOf(false, true)) {
                val id = "j$k$hard"
                target.files.clear(); synthCalls = 0; chaptersLoaded.clear()
                enqueue(id)
                killAtSynthCall = k
                assertTrue("run $k should have been killed", run())
                if (hard) killRow(id, Job.STATUS_RUNNING)
                killAtSynthCall = -1
                installWorker() // new process
                val callsBefore = synthCalls
                run()
                assertFinishedCleanly(id)
                assertTrue(
                    "kill at $k hard=$hard: ${synthCalls} calls, clean run needs $total",
                    synthCalls <= total + perChapter, // at most the chapter that was in flight is redone
                )
                assertTrue("rendered nothing after resume", synthCalls > callsBefore)
            }
        }
    }

    @Test fun killedBetweenChaptersKeepsCheckpointsAndNeverReloadsDoneChapters() = runBlocking {
        val perChapter = cleanRunCalls() / 3
        enqueue("k")
        killAtSynthCall = perChapter + 1 // first call of chapter 2
        assertTrue(run())
        killRow("k", Job.STATUS_RUNNING)
        val rows = dao.getChapters("k")
        assertEquals(Row.CHAPTER_DONE, rows[0].status)
        assertEquals(Row.CHAPTER_PENDING, rows[1].status)
        killAtSynthCall = -1
        chaptersLoaded.clear()
        installWorker()
        run()
        assertEquals(listOf("c2", "c3"), chaptersLoaded)
        assertEquals(Job.STATUS_DONE, dao.getJob("k")!!.status)
    }

    // ---------------------------------------------------------------- assembling

    @Test fun killedWhileAssemblingResumesFromTheSegmentsWithoutRendering() = runBlocking {
        for (hard in listOf(false, true)) {
            val id = "asm$hard"
            target.files.clear()
            enqueue(id)
            killRemux = true
            assertTrue(run())
            assertEquals(0, dao.getPendingChapters(id).size) // every chapter was already checkpointed
            if (hard) killRow(id, Job.STATUS_ASSEMBLING)
            killRemux = false
            installWorker()
            val callsBefore = synthCalls
            run()
            assertEquals("nothing re-synthesised", callsBefore, synthCalls)
            assertFinishedCleanly(id)
        }
    }

    // ---------------------------------------------------------------- after commit, before DONE

    @Ignore("BUG: rerun after a kill between commit and DONE commits a second copy ('Book_audiobook (2).m4b') and leaves the first as an orphan")
    @Test fun diedAfterCommitBeforeDoneAssemblesAgainWithoutLeavingAnOrphan() = runBlocking {
        enqueue("j")
        keepSegments = true // the real process died before the post-DONE cleanup
        run()
        keepSegments = false
        assertTrue(File(tmp.root, "seg/j").exists())
        val committed = target.files.keys.toSet()
        // The process died right after the commit: rows say ASSEMBLING, no outputs recorded, segments still staged.
        val job = dao.getJob("j")!!
        dao.updateJob(job.copy(status = Job.STATUS_ASSEMBLING, outputsJson = null, finishedAt = null))
        installWorker()
        val callsBefore = synthCalls
        run()
        val after = dao.getJob("j")!!
        assertEquals(Job.STATUS_DONE, after.status)
        assertEquals(callsBefore, synthCalls)
        val outs = ExportOutput.listFromJson(after.outputsJson)
        assertEquals(1, outs.size)
        assertTrue(outs.all { target.exists(it.uri) })
        // a second copy of the book ("Book_audiobook (2).m4b") would be an orphan the user can never clean up
        assertEquals("files before $committed, after ${target.files.keys}", committed.size, target.files.size)
    }

    // ---------------------------------------------------------------- chapter-file formats

    @Test fun chapterFilesKilledMidwayAreNotDuplicatedOnResume() = runBlocking {
        val spec = ExportSpec(format = ExportFormat.M4A_CHAPTERS)
        enqueue("probe", spec = spec); run()
        val clean = synthCalls
        assertEquals(3, target.files.size)
        target.files.clear(); synthCalls = 0
        runBlocking { dao.deleteJob("probe") }

        enqueue("ch", spec = spec)
        killAtSynthCall = clean / 3 * 2 + 1 // start of chapter 3
        assertTrue(run())
        killRow("ch", Job.STATUS_RUNNING)
        killAtSynthCall = -1
        installWorker()
        run()
        val job = dao.getJob("ch")!!
        assertEquals(Job.STATUS_DONE, job.status)
        assertEquals("one file per chapter: ${target.files.keys}", 3, target.files.size)
        assertEquals(0, target.temps.size)
    }
}
