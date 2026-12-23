package com.abhinavxt.novelforge.worker

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ForegroundInfo
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.AudioExportDao
import com.abhinavxt.novelforge.data.database.AudioExportJobEntity
import com.abhinavxt.novelforge.data.tts.export.AudioExportQueue
import com.abhinavxt.novelforge.data.tts.export.ExportHooks
import com.abhinavxt.novelforge.data.tts.export.ExportNotifier
import com.abhinavxt.novelforge.data.tts.export.ExportOutput
import com.abhinavxt.novelforge.data.tts.export.ExportQueuePrefs
import com.abhinavxt.novelforge.data.tts.export.ExportRunState
import com.abhinavxt.novelforge.data.tts.export.ExportSpec
import com.abhinavxt.novelforge.data.tts.export.ExportWaitReason
import com.abhinavxt.novelforge.data.tts.export.FileSegmentStore
import com.abhinavxt.novelforge.data.tts.export.JobOutcome
import com.abhinavxt.novelforge.data.tts.export.JobProgress
import com.abhinavxt.novelforge.data.tts.export.JobRunner
import com.abhinavxt.novelforge.data.tts.export.StopSignal
import com.abhinavxt.novelforge.data.tts.export.exportForegroundType
import com.abhinavxt.novelforge.data.tts.export.formatEta
import com.abhinavxt.novelforge.data.tts.export.resetStaleForWorkerStart
import kotlinx.coroutines.CancellationException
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AudioExportWorkerTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: AppDatabase
    private lateinit var dao: AudioExportDao

    private class FakeNotifier : ExportNotifier {
        val events = mutableListOf<String>()
        override fun foregroundInfo(jobId: String, title: String, progress: JobProgress?): ForegroundInfo {
            events += "fg:$jobId"
            return ForegroundInfo(1, android.app.Notification())
        }
        override fun progress(jobId: String, title: String, progress: JobProgress) { events += "progress:$jobId" }
        override fun done(jobId: String, title: String, outputs: List<ExportOutput>) { events += "done:$jobId" }
        override fun failed(jobId: String, title: String, message: String) { events += "failed:$jobId" }
        override fun paused(jobId: String, title: String, reason: ExportWaitReason, message: String?) { events += "paused:$jobId:$reason" }
        override fun clearProgress() {}
    }

    private val notifier = FakeNotifier()
    private var stopReason = WorkInfo.STOP_REASON_NOT_STOPPED

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        dao = db.audioExportDao()
        ExportRunState.reset()
        context.getSharedPreferences(ExportQueuePrefs.PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        WorkManagerTestInitHelper.initializeTestWorkManager(context, Configuration.Builder().build())
    }

    @After fun tearDown() {
        db.close()
        ExportRunState.reset()
    }

    private var promoteFails = false
    private var lowMemory = false

    private fun install(runner: JobRunner?) {
        AudioExportWorker.depsProvider = {
            AudioExportDeps(
                dao = dao, runner = runner, notifier = notifier,
                segments = FileSegmentStore(File(context.cacheDir, "seg")),
                clock = { 1_000L },
                stopReasonOf = { stopReason },
                promote = { _, _ -> if (promoteFails) throw IllegalStateException("ForegroundServiceStartNotAllowed") },
                lowMemory = { lowMemory },
            )
        }
    }

    private fun job(id: String, position: Int, status: String = AudioExportJobEntity.STATUS_QUEUED, wait: String? = null) =
        AudioExportJobEntity(
            id = id, novelId = "n", title = "Book $id", kind = AudioExportJobEntity.KIND_MANUAL, status = status,
            waitReason = wait, position = position, specJson = ExportSpec().toJson(), createdAt = 1,
        )

    private fun runWorker(): ListenableWorker.Result = runBlocking {
        TestListenableWorkerBuilder<AudioExportWorker>(context).build().doWork()
    }

    private fun status(id: String) = runBlocking { dao.getJob(id)!!.status }

    private val doneRunner = JobRunner { _, _, _ -> JobOutcome.Done() }

    private fun JobRunner(f: suspend (String, ExportHooks, StopSignal) -> JobOutcome) = object : JobRunner {
        override suspend fun run(jobId: String, hooks: ExportHooks, stop: StopSignal) = f(jobId, hooks, stop)
    }

    // ---- run ----

    @Test fun `runs queued jobs in position order one at a time and marks them done`() = runBlocking {
        dao.upsertJob(job("b", 2)); dao.upsertJob(job("a", 1)); dao.upsertJob(job("c", 3, AudioExportJobEntity.STATUS_PAUSED, "USER"))
        val order = mutableListOf<String>()
        var active = 0
        var maxActive = 0
        install(JobRunner { id, _, _ ->
            active++; maxActive = maxOf(maxActive, active)
            order += id
            assertEquals(id, ExportRunState.currentJobId)
            active--
            JobOutcome.Done()
        })
        assertEquals(ListenableWorker.Result.success(), runWorker())
        assertEquals(listOf("a", "b"), order)
        assertEquals(1, maxActive)
        assertEquals("DONE", status("a")); assertEquals("DONE", status("b"))
        assertEquals("PAUSED", status("c")) // paused jobs are never picked up
        assertNull(ExportRunState.currentJobId)
        assertEquals(listOf("fg:a", "fg:b"), notifier.events.filter { it.startsWith("fg") })
    }

    @Test fun `hooks reach the notifier and the failed outcome is persisted`() = runBlocking {
        dao.upsertJob(job("a", 1)); dao.upsertJob(job("b", 2))
        install(JobRunner { id, hooks, _ ->
            hooks.onProgress(JobProgress(id, "Book", 1, 2, "Ch 1", 600))
            if (id == "a") {
                hooks.onJobDone(id, "Book a", ExportSpec(), emptyList()); JobOutcome.Done()
            } else {
                hooks.onJobStopped(id, "Book b", JobOutcome.Failed("boom")); JobOutcome.Failed("boom")
            }
        })
        runWorker()
        assertTrue("progress:a" in notifier.events && "done:a" in notifier.events && "failed:b" in notifier.events)
        val b = dao.getJob("b")!!
        assertEquals("FAILED", b.status); assertEquals("boom", b.error); assertEquals(1_000L, b.finishedAt)
    }

    @Test fun `runner exception fails the job but the queue continues`() = runBlocking {
        dao.upsertJob(job("a", 1)); dao.upsertJob(job("b", 2))
        install(JobRunner { id, _, _ -> if (id == "a") error("kaput") else JobOutcome.Done() })
        runWorker()
        assertEquals("FAILED", status("a")); assertEquals("DONE", status("b"))
    }

    @Test fun `an Error from the runner fails the job with a plain message and notifies`() = runBlocking {
        dao.upsertJob(job("a", 1)); dao.upsertJob(job("b", 2))
        install(JobRunner { id, _, _ -> if (id == "a") throw ExceptionInInitializerError("regex") else JobOutcome.Done() })
        runWorker()
        val a = dao.getJob("a")!!
        assertEquals("FAILED", a.status)
        assertTrue(a.error!!.contains("Export failed unexpectedly"))
        assertTrue("failed:a" in notifier.events)
        assertEquals("DONE", status("b"))
    }

    @Test fun `no runner wired leaves the queue untouched`() = runBlocking {
        dao.upsertJob(job("a", 1))
        install(null)
        assertEquals(ListenableWorker.Result.failure(), runWorker())
        assertEquals("QUEUED", status("a"))
    }

    // ---- stale state ----

    @Test fun `stale RUNNING and ASSEMBLING reset to queued and run again`() = runBlocking {
        dao.upsertJob(job("a", 1, AudioExportJobEntity.STATUS_RUNNING))
        dao.upsertJob(job("b", 2, AudioExportJobEntity.STATUS_ASSEMBLING))
        dao.upsertJob(job("c", 3, AudioExportJobEntity.STATUS_WAITING, "STORAGE_FULL"))
        assertEquals(2, dao.resetStaleForWorkerStart())
        assertEquals("QUEUED", status("a")); assertEquals("QUEUED", status("b")); assertEquals("WAITING", status("c"))
    }

    @Test fun `waiting for constraints becomes runnable when the worker starts, time limit does not`() = runBlocking {
        dao.upsertJob(job("a", 1, AudioExportJobEntity.STATUS_WAITING, "CONSTRAINTS"))
        dao.upsertJob(job("b", 2, AudioExportJobEntity.STATUS_WAITING, "TIME_LIMIT"))
        install(doneRunner)
        runWorker()
        assertEquals("DONE", status("a")); assertEquals("WAITING", status("b"))
    }

    @Test fun `app start resumes time-limited jobs only`() = runBlocking {
        dao.upsertJob(job("a", 1, AudioExportJobEntity.STATUS_WAITING, "TIME_LIMIT"))
        dao.upsertJob(job("b", 2, AudioExportJobEntity.STATUS_WAITING, "VOICE_MISSING"))
        dao.upsertJob(job("c", 3, AudioExportJobEntity.STATUS_PAUSED, "USER"))
        install(JobRunner { _, _, _ -> JobOutcome.Waiting(ExportWaitReason.USER) }) // test WM may run it right away
        AudioExportQueue(context, dao).onAppStart()
        assertEquals("WAITING", status("b")); assertEquals("PAUSED", status("c"))
        assertTrue(status("a") != "WAITING")
    }

    // ---- stop reasons ----

    @Test fun `foreground service timeout parks the job as TIME_LIMIT and is rethrown`() = runBlocking {
        dao.upsertJob(job("a", 1)); dao.upsertJob(job("b", 2))
        stopReason = WorkInfo.STOP_REASON_FOREGROUND_SERVICE_TIMEOUT
        install(JobRunner { _, _, _ -> throw CancellationException("stopped") })
        var thrown: Throwable? = null
        try { runWorker() } catch (e: CancellationException) { thrown = e }
        assertTrue(thrown != null)
        val a = dao.getJob("a")!!
        assertEquals("WAITING", a.status); assertEquals("TIME_LIMIT", a.waitReason)
        assertEquals("QUEUED", status("b"))
        assertTrue(notifier.events.any { it == "paused:a:TIME_LIMIT" })
    }

    @Test fun `charging constraint stop parks as CONSTRAINTS then runs once constraints hold again`() = runBlocking {
        dao.upsertJob(job("a", 1))
        stopReason = WorkInfo.STOP_REASON_CONSTRAINT_CHARGING
        var first = true
        install(JobRunner { _, _, _ -> if (first) { first = false; throw CancellationException() } else JobOutcome.Done() })
        try { runWorker() } catch (_: CancellationException) {}
        assertEquals("WAITING", status("a")); assertEquals("CONSTRAINTS", dao.getJob("a")!!.waitReason)
        stopReason = WorkInfo.STOP_REASON_NOT_STOPPED
        runWorker()
        assertEquals("DONE", status("a"))
    }

    @Test fun `system preemption requeues the job and a second run finishes it`() = runBlocking {
        dao.upsertJob(job("a", 1))
        stopReason = WorkInfo.STOP_REASON_PREEMPT
        var first = true
        install(JobRunner { _, _, _ -> if (first) { first = false; throw CancellationException() } else JobOutcome.Done() })
        try { runWorker() } catch (_: CancellationException) {}
        assertEquals("QUEUED", status("a"))
        stopReason = WorkInfo.STOP_REASON_NOT_STOPPED
        assertEquals(ListenableWorker.Result.success(), runWorker())
        assertEquals("DONE", status("a"))
    }

    @Test fun `user pause of the running job parks it as PAUSED and the queue moves on`() = runBlocking {
        dao.upsertJob(job("a", 1)); dao.upsertJob(job("b", 2))
        install(JobRunner { id, _, stop ->
            if (id == "a") {
                AudioExportQueue(context, dao).pause("a")
                JobOutcome.Waiting(stop.stopRequested() ?: error("pause not seen"))
            } else JobOutcome.Done()
        })
        runWorker()
        val a = dao.getJob("a")!!
        assertEquals("PAUSED", a.status); assertEquals("USER", a.waitReason)
        assertEquals("DONE", status("b"))
    }

    @Test fun `low memory signal parks the running job as LOW_MEMORY and the queue moves on`() = runBlocking {
        dao.upsertJob(job("a", 1)); dao.upsertJob(job("b", 2))
        install(JobRunner { id, _, stop ->
            if (id == "a") {
                lowMemory = true
                assertNull(stop.stopRequested()) // mid-chapter polls never park for memory
                val r = stop.boundaryRequested() ?: error("low memory not seen at the chapter boundary")
                lowMemory = false
                JobOutcome.Waiting(r)
            } else JobOutcome.Done()
        })
        runWorker()
        val a = dao.getJob("a")!!
        assertEquals("WAITING", a.status); assertEquals("LOW_MEMORY", a.waitReason)
        assertEquals("DONE", status("b"))
    }

    @Test fun `resumeLowMemory requeues only low-memory waits`() = runBlocking {
        dao.upsertJob(job("a", 1, AudioExportJobEntity.STATUS_WAITING, "LOW_MEMORY"))
        dao.upsertJob(job("b", 2, AudioExportJobEntity.STATUS_WAITING, "STORAGE_FULL"))
        AudioExportQueue(context, dao).resumeLowMemory()
        assertEquals("QUEUED", status("a")); assertEquals("WAITING", status("b"))
    }

    @Test fun `removing the running job cancels it and keeps CANCELLED`() = runBlocking {
        dao.upsertJob(job("a", 1))
        install(JobRunner { _, _, stop ->
            AudioExportQueue(context, dao).remove("a")
            JobOutcome.Waiting(stop.stopRequested()!!)
        })
        runWorker()
        assertEquals("CANCELLED", status("a"))
        assertEquals(1_000L, dao.getJob("a")!!.finishedAt)
    }

    @Test fun `claim is atomic, only QUEUED jobs and only once`() = runBlocking {
        dao.upsertJob(job("a", 1)); dao.upsertJob(job("p", 2, AudioExportJobEntity.STATUS_PAUSED, "USER"))
        assertEquals(1, dao.claimJob("a")); assertEquals(0, dao.claimJob("a"))
        assertEquals(0, dao.claimJob("p")); assertEquals(0, dao.claimJob("missing"))
        assertEquals("RUNNING", status("a"))
    }

    @Test fun `a job removed before the worker picks it is not run`() = runBlocking {
        dao.upsertJob(job("a", 1)); dao.upsertJob(job("b", 2))
        var ran = mutableListOf<String>()
        install(JobRunner { id, _, _ -> ran += id; JobOutcome.Done() })
        AudioExportQueue(context, dao).remove("a")
        runWorker()
        assertEquals(listOf("b"), ran); assertEquals("CANCELLED", status("a"))
        assertTrue(dao.getJob("a")!!.finishedAt != null)
    }

    @Test fun `refused foreground start runs as a plain job with an ordinary notification`() = runBlocking {
        dao.upsertJob(job("a", 1))
        promoteFails = true
        install(doneRunner)
        assertEquals(ListenableWorker.Result.success(), runWorker())
        assertEquals("DONE", status("a"))
        assertTrue("progress:a" in notifier.events)
    }

    @Test fun `plain job stopped by the 10 minute timeout is requeued and retried`() = runBlocking {
        dao.upsertJob(job("a", 1))
        stopReason = WorkInfo.STOP_REASON_TIMEOUT
        install(JobRunner { _, _, _ -> throw CancellationException() })
        try { runWorker() } catch (_: CancellationException) {}
        assertEquals("QUEUED", status("a"))
    }

    @Test fun `repeated kicks leave one waiting worker and never cancel`() = runBlocking {
        context.getSharedPreferences(ExportQueuePrefs.PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(ExportQueuePrefs.KEY_CHARGING, true).commit()
        val q = AudioExportQueue(context, dao)
        q.enqueue(job("a", 0), emptyList()); q.enqueue(job("b", 0), emptyList()); repeat(10) { q.kick() }
        val infos = WorkManager.getInstance(context).getWorkInfosForUniqueWork(AudioExportWorker.UNIQUE_WORK).get()
        assertEquals(1, infos.size)
        assertEquals(WorkInfo.State.ENQUEUED, infos.single().state)
    }

    @Test fun `kick policy appends once behind a running worker`() {
        val running = listOf(WorkInfo.State.RUNNING)
        assertEquals(androidx.work.ExistingWorkPolicy.APPEND_OR_REPLACE, AudioExportQueue.kickPolicy(running))
        // after the follow-up exists, further kicks do nothing: 10 kicks => at most one follow-up
        assertNull(AudioExportQueue.kickPolicy(running + WorkInfo.State.BLOCKED))
        assertNull(AudioExportQueue.kickPolicy(listOf(WorkInfo.State.ENQUEUED)))
        assertEquals(androidx.work.ExistingWorkPolicy.APPEND_OR_REPLACE, AudioExportQueue.kickPolicy(listOf(WorkInfo.State.SUCCEEDED)))
        assertEquals(androidx.work.ExistingWorkPolicy.APPEND_OR_REPLACE, AudioExportQueue.kickPolicy(emptyList()))
    }

    @Test fun `global charging and battery settings become work constraints`() = runBlocking {
        val sp = context.getSharedPreferences(ExportQueuePrefs.PREFS, Context.MODE_PRIVATE)
        sp.edit().putBoolean(ExportQueuePrefs.KEY_CHARGING, true).putBoolean(ExportQueuePrefs.KEY_BATTERY, true).commit()
        AudioExportQueue(context, dao).enqueue(job("a", 0), emptyList())
        val info = WorkManager.getInstance(context).getWorkInfosForUniqueWork(AudioExportWorker.UNIQUE_WORK).get().single()
        assertTrue(info.constraints.requiresCharging()); assertTrue(info.constraints.requiresBatteryNotLow())
        assertEquals(WorkInfo.State.ENQUEUED, info.state)
        assertEquals("QUEUED", status("a"))
    }

    @Test fun `no constraints when the settings are off, and nothing is scheduled for an empty queue`() = runBlocking {
        AudioExportQueue(context, dao).kick()
        assertTrue(WorkManager.getInstance(context).getWorkInfosForUniqueWork(AudioExportWorker.UNIQUE_WORK).get().isEmpty())
        assertFalse(AudioExportQueue.constraints(false, false).requiresCharging())
    }

    // ---- pure helpers ----

    @Test fun `stop reasons map to park or requeue`() {
        assertEquals(StopDecision.Park(ExportWaitReason.TIME_LIMIT), decideStop(WorkInfo.STOP_REASON_FOREGROUND_SERVICE_TIMEOUT))
        assertEquals(StopDecision.Park(ExportWaitReason.CONSTRAINTS), decideStop(WorkInfo.STOP_REASON_CONSTRAINT_BATTERY_NOT_LOW))
        assertEquals(StopDecision.Requeue, decideStop(WorkInfo.STOP_REASON_CANCELLED_BY_APP))
        assertEquals(StopDecision.Requeue, decideStop(WorkInfo.STOP_REASON_PREEMPT))
        assertEquals(StopDecision.Requeue, decideStop(WorkInfo.STOP_REASON_TIMEOUT))
        assertEquals(StopDecision.Requeue, decideStop(WorkInfo.STOP_REASON_UNKNOWN))
    }

    @Test fun `foreground type per API`() {
        assertEquals(0, exportForegroundType(28))
        assertEquals(0x1, exportForegroundType(29)); assertEquals(0x1, exportForegroundType(34))
        assertEquals(0x2000, exportForegroundType(35)); assertEquals(0x2000, exportForegroundType(36))
    }

    @Test fun `eta text`() {
        assertNull(formatEta(context, null))
        assertEquals("about 5 min left", formatEta(context, 300))
        assertEquals("about 1 h 20 min left", formatEta(context, 4800))
        assertEquals("about 2 h left", formatEta(context, 7200))
        assertEquals("almost done", formatEta(context, 0))
    }

    // ---- Audio tab registration ----

    @Test fun `a finished M4B job replaces the chapter files an earlier job put in the Audio tab`() = runBlocking {
        val repo = com.abhinavxt.novelforge.data.audiobook.AudiobookRepository(db.audiobookDao(), context)
        val reg = com.abhinavxt.novelforge.data.tts.export.LibraryRegistrar(repo, dao) { true }
        val chapterSpec = ExportSpec(format = com.abhinavxt.novelforge.data.tts.export.ExportFormat.M4A_CHAPTERS)
        val bookSpec = ExportSpec(format = com.abhinavxt.novelforge.data.tts.export.ExportFormat.M4B_BOOK)
        fun j(id: String, pos: Int, spec: ExportSpec) = job(id, pos).copy(specJson = spec.toJson())
        dao.upsertJob(j("c", 1, chapterSpec)); dao.upsertJob(j("m", 2, bookSpec))
        val outs = mapOf(
            "c" to listOf(ExportOutput("file:///m/c2.m4a", 0, 2, 2, 5), ExportOutput("file:///m/c3.m4a", 0, 3, 3, 5)),
            "m" to listOf(ExportOutput("file:///m/book.m4b", 1, 2, 3, 9)),
        )
        AudioExportWorker.depsProvider = {
            AudioExportDeps(
                dao = dao, runner = JobRunner { id, _, _ -> JobOutcome.Done(outs.getValue(id)) }, notifier = notifier,
                extraHooks = reg, segments = FileSegmentStore(File(context.cacheDir, "seg")), clock = { 1_000L },
                stopReasonOf = { stopReason },
            )
        }
        assertEquals(ListenableWorker.Result.success(), runWorker())
        val entry = repo.observeImported().first().single()
        val parts = com.abhinavxt.novelforge.data.audiobook.AudiobookSource.readParts(entry.rootUri).parts
        assertEquals(listOf("file:///m/book.m4b"), parts.map { it.uri })
        assertTrue(notifier.events.containsAll(listOf("done:c", "done:m")))
    }
}
