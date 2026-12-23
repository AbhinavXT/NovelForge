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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Worker + real ExportJobRunner + BookAssembler wiring with fake synth/encoder/target. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ExportIntegrationTest {
    @get:Rule val tmp = TemporaryFolder()
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: AppDatabase
    private lateinit var dao: AudioExportDao
    private lateinit var segments: FileSegmentStore
    private val target = FakeTarget()
    private val synth = FakeSynth()
    private val loads = ArrayList<String>()
    private var failLoadOn: String? = null

    private class FakeRemuxer : SegmentRemuxer {
        override suspend fun remux(inputs: List<File>, output: File, check: () -> Unit, firstIsOldVolume: Boolean): List<Long> {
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
        val runner = ExportWiring.buildRunner(
            dao = dao,
            synths = { synth },
            segments = segments,
            targets = { _, _ -> target },
            chapterText = { _, id ->
                if (id == failLoadOn) throw CancellationException("stopped")
                loads += id
                LoadedChapter("Paragraph one of $id.\nParagraph two.")
            },
            covers = { null },
            stagingRoot = tmp.newFolder("stage"),
            chapterWord = "Chapter",
            remuxer = FakeRemuxer(),
            encoders = FakeEncoders(),
            volumeTagger = { _, _, _ -> },
            chapterTagger = { _, _, _ -> },
            localFree = { null },
        )
        AudioExportWorker.depsProvider = {
            AudioExportDeps(
                dao = dao, runner = runner, notifier = notifier, segments = segments, clock = { 5_000L },
                stopReasonOf = { WorkInfo.STOP_REASON_PREEMPT }, promote = { _, _ -> },
            )
        }
    }

    @After fun tearDown() { db.close(); ExportRunState.reset() }

    private suspend fun enqueue(id: String = "j", spec: ExportSpec = ExportSpec(format = ExportFormat.M4B_BOOK)) {
        dao.upsertJob(
            Job(id, "novel", "Book", Job.KIND_MANUAL, Job.STATUS_QUEUED, position = 0, specJson = spec.toJson(), createdAt = 1,
                totalChapters = 3, totalChars = 300),
        )
        dao.upsertChapters((1..3).map { Row(id, "c$it", it, "Title $it") })
    }

    private fun work() = runBlocking { TestListenableWorkerBuilder<AudioExportWorker>(context).build().doWork() }

    @Test fun queuedM4bJobRunsToDoneWithOutputsAndCleanedSegments() = runBlocking {
        enqueue()
        work()
        val job = dao.getJob("j")!!
        assertEquals("${job.waitReason} ${job.error}", Job.STATUS_DONE, job.status)
        assertEquals(5_000L, job.finishedAt)
        val outputs = ExportOutput.listFromJson(job.outputsJson)
        assertEquals(1, outputs.size)
        assertEquals(1, outputs[0].volume)
        assertEquals(1, outputs[0].firstOrd); assertEquals(3, outputs[0].lastOrd)
        assertTrue(target.exists(outputs[0].uri))
        assertFalse(File(tmp.root, "seg/j").exists())
    }

    @Test fun stopMidJobRequeuesAndResumesWithoutRerenderingDoneChapters() = runBlocking {
        enqueue()
        failLoadOn = "c3"
        try { work() } catch (_: CancellationException) {}
        assertEquals(Job.STATUS_QUEUED, dao.getJob("j")!!.status)
        assertEquals(listOf("c1", "c2"), loads)
        val synthCallsBefore = synth.calls.size

        failLoadOn = null
        work()
        assertEquals(Job.STATUS_DONE, dao.getJob("j")!!.status)
        assertEquals(listOf("c1", "c2", "c3"), loads) // c1/c2 were not loaded or rendered again
        assertEquals(synthCallsBefore / 2 * 3, synth.calls.size) // only c3 rendered now (same calls per chapter)
        assertNotNull(dao.getJob("j")!!.outputsJson)
    }

    private fun doneJob(id: String, spec: ExportSpec, outs: List<ExportOutput>, kind: String = Job.KIND_MANUAL, pos: Int = 0) =
        Job(id, "novel", "Book", kind, Job.STATUS_DONE, position = pos, specJson = spec.toJson(),
            outputsJson = ExportOutput.listToJson(outs), finishedAt = pos.toLong())

    private val book = listOf(ExportOutput("a.m4a", 0, 1, 1, 10), ExportOutput("book.m4b", 2, 1, 5, 99), ExportOutput("b.m4a", 0, 2, 2, 10))

    @Test fun autoJobAppendsToMatchingVolumeOnly() = runBlocking {
        val spec = ExportSpec()
        dao.upsertJob(doneJob("old", spec, book))
        val auto = Job("auto", "novel", "Book", Job.KIND_AUTO_NEW_CHAPTERS, Job.STATUS_QUEUED, position = 5, specJson = spec.toJson())
        assertEquals("book.m4b", ExportWiring.appendableVolume(dao, auto, spec, "Chapter")?.uri)
        // a different voice, or another output target, must not touch the old file
        val otherVoice = spec.copy(voice = spec.voice.copy(modelId = "other-voice"))
        assertEquals(null, ExportWiring.appendableVolume(dao, auto, otherVoice, "Chapter"))
        val otherTarget = spec.copy(output = OutputSpec(OutputKind.SAF, "content://tree/x"))
        assertEquals(null, ExportWiring.appendableVolume(dao, auto, otherTarget, "Chapter"))
    }

    @Test fun manualJobNeverAppends() = runBlocking {
        val spec = ExportSpec()
        dao.upsertJob(doneJob("old", spec, book))
        val manual = Job("m", "novel", "Book", Job.KIND_MANUAL, Job.STATUS_QUEUED, position = 5, specJson = spec.toJson())
        assertEquals(null, ExportWiring.appendableVolume(dao, manual, spec, "Chapter")) // same voice, other range: still fresh
    }

    @Test fun chapterFileOutputsAreNotBookVolumes() = runBlocking {
        val spec = ExportSpec()
        dao.upsertJob(doneJob("chaptersOnly", spec, listOf(ExportOutput("c.m4a", 0, 1, 1, 1))))
        val auto = Job("auto", "novel", "Book", Job.KIND_AUTO_NEW_CHAPTERS, Job.STATUS_QUEUED, position = 5, specJson = spec.toJson())
        assertEquals(null, ExportWiring.appendableVolume(dao, auto, spec, "Chapter"))
    }
}
