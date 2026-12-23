package com.abhinavxt.novelforge.ui.viewmodel

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.WorkManagerTestInitHelper
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.AudioExportDao
import com.abhinavxt.novelforge.data.database.AudioExportJobEntity
import com.abhinavxt.novelforge.data.tts.export.AudioExportQueue
import com.abhinavxt.novelforge.data.tts.export.ExportQueuePrefs
import com.abhinavxt.novelforge.data.tts.export.ExportRunState
import com.abhinavxt.novelforge.data.tts.export.FileSegmentStore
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
class AudioExportsViewModelTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: AppDatabase
    private lateinit var dao: AudioExportDao
    private lateinit var queue: AudioExportQueue

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        dao = db.audioExportDao()
        ExportRunState.reset()
        context.getSharedPreferences(ExportQueuePrefs.PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        WorkManagerTestInitHelper.initializeTestWorkManager(context, Configuration.Builder().build())
        queue = AudioExportQueue(context, dao, FileSegmentStore(File(context.cacheDir, "seg-test")))
    }

    @After fun tearDown() { db.close(); ExportRunState.reset() }

    private fun job(id: String, status: String = "QUEUED", pos: Int = 0, wait: String? = null) =
        AudioExportJobEntity(
            id = id, novelId = "n$id", title = "Book $id", kind = "MANUAL", status = status,
            waitReason = wait, position = pos, specJson = "{}", createdAt = pos.toLong()
        )

    private fun vm() = AudioExportsViewModel(dao, queue, ExportQueuePrefs(context))
    /** viewModelScope runs on Main; Room hops to its executor and back, so pump the main looper while waiting. */
    private fun settle() {
        repeat(30) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle(); Thread.sleep(20) }
    }

    @Test fun moveSwapsAmongMovableAndKeepsRunningFirst() = runBlocking {
        dao.upsertJob(job("r", "RUNNING", 0))
        dao.upsertJob(job("a", "QUEUED", 1))
        dao.upsertJob(job("b", "PAUSED", 2, "USER"))
        dao.upsertJob(job("c", "QUEUED", 3))
        val vm = vm()
        vm.move("c", -1); settle()
        assertEquals(listOf("r", "a", "c", "b"), dao.allJobIdsInOrder())
        vm.move("a", 1); settle()
        assertEquals(listOf("r", "c", "a", "b"), dao.allJobIdsInOrder())
        vm.move("c", -1); settle() // already first among movable: no-op, never above the running job
        assertEquals(listOf("r", "c", "a", "b"), dao.allJobIdsInOrder())
    }

    @Test fun pauseAndResumeReachTheDatabase() = runBlocking {
        dao.upsertJob(job("a", "QUEUED", 0))
        val vm = vm()
        vm.pause("a"); settle()
        assertEquals("PAUSED", dao.getJob("a")!!.status)
        assertEquals("USER", dao.getJob("a")!!.waitReason)
        vm.resume("a"); settle()
        assertEquals("QUEUED", dao.getJob("a")!!.status)
    }

    @Test fun pausingTheRunningJobSignalsTheWorker() = runBlocking {
        dao.upsertJob(job("r", "RUNNING", 0))
        ExportRunState.currentJobId = "r"
        vm().pause("r"); settle()
        assertTrue(ExportRunState.pauseRequested("r"))
        assertEquals("RUNNING", dao.getJob("r")!!.status)
    }

    @Test fun removingTheRunningJobOnlySignalsCancel() = runBlocking {
        dao.upsertJob(job("r", "RUNNING", 0))
        ExportRunState.currentJobId = "r"
        vm().remove("r"); settle()
        assertTrue(ExportRunState.cancelRequested("r"))
        assertEquals("RUNNING", dao.getJob("r")!!.status) // the worker writes CANCELLED
    }

    @Test fun removeQueuedCancelsAndRemoveFinishedArchives() = runBlocking {
        dao.upsertJob(job("q", "QUEUED", 0))
        dao.upsertJob(job("d", "DONE", 1))
        val vm = vm()
        vm.remove("q"); vm.remove("d"); settle()
        assertEquals("CANCELLED", dao.getJob("q")!!.status)
        assertEquals("ARCHIVED", dao.getJob("d")!!.status)
    }

    @Test fun removingFinishedJobsDeletesStagedSegments() = runBlocking {
        val root = File(context.cacheDir, "seg-test")
        fun stage(id: String) = File(root, id).apply { mkdirs(); File(this, "x.pcm").writeText("x") }
        val d = stage("d"); val f = stage("f"); val q = stage("q")
        dao.upsertJob(job("d", "DONE", 0)); dao.upsertJob(job("f", "FAILED", 1)); dao.upsertJob(job("q", "QUEUED", 2))
        vm().remove("d"); settle()
        assertFalse(d.exists()); assertEquals("ARCHIVED", dao.getJob("d")!!.status) // done jobs are archived, not deleted
        vm().clearFinished(); settle()
        assertFalse(f.exists()); assertTrue(q.exists()); assertNull(dao.getJob("f"))
    }

    @Test fun clearFinishedArchivesDoneAndDeletesFailed() = runBlocking {
        dao.upsertJob(job("q", "QUEUED", 0))
        dao.upsertJob(job("d", "DONE", 1))
        dao.upsertJob(job("f", "FAILED", 2))
        vm().clearFinished(); settle()
        // The finished job is archived (so what it exported is remembered); the failed one is deleted.
        assertEquals(listOf("q", "d"), dao.allJobIdsInOrder())
        assertEquals("ARCHIVED", dao.getJob("d")!!.status)
        assertEquals(listOf("q"), vm().rows.first().map { it.job.id })
    }

    @Test fun settingsTogglesPersist() {
        val vm = vm()
        vm.setOnlyWhileCharging(true); vm.setBatteryNotLow(true); settle()
        val p = ExportQueuePrefs(context)
        assertTrue(p.onlyWhileCharging); assertTrue(p.batteryNotLow)
        assertTrue(vm.onlyWhileCharging.value)
        vm.setOnlyWhileCharging(false); settle()
        assertFalse(ExportQueuePrefs(context).onlyWhileCharging)
    }

    @Test fun rowsOrderRunningFirstWithMoveFlagsAndEta() = runBlocking {
        dao.upsertJob(job("a", "QUEUED", 0))
        dao.upsertJob(job("r", "RUNNING", 5).copy(totalChars = 1000, doneChars = 250, synthMsSpent = 10_000))
        dao.upsertJob(job("d", "DONE", 2).copy(finishedAt = 9))
        val rows = vm().rows.first()
        assertEquals(listOf("r", "a", "d"), rows.map { it.job.id })
        assertEquals(25, rows[0].percent)
        assertEquals(30L, rows[0].etaSeconds) // 750 chars left at 40 ms/char
        assertFalse(rows[1].canMoveUp); assertFalse(rows[1].canMoveDown)
    }

    @Test fun networkReturnRequeuesOnlyNetworkWaiters() = runBlocking {
        dao.upsertJob(job("n", "WAITING", 0, "NETWORK"))
        dao.upsertJob(job("v", "WAITING", 1, "VOICE_MISSING"))
        dao.upsertJob(job("p", "PAUSED", 2, "USER"))
        assertEquals(1, queue.resumeNetwork(unmetered = true, wifiOnly = true))
        assertEquals("QUEUED", dao.getJob("n")!!.status)
        assertEquals("WAITING", dao.getJob("v")!!.status)
        assertEquals("PAUSED", dao.getJob("p")!!.status)
    }

    @Test fun wifiOnlyIgnoresMeteredNetworkButAnyNetworkOtherwise() = runBlocking {
        dao.upsertJob(job("n", "WAITING", 0, "NETWORK"))
        assertEquals(0, queue.resumeNetwork(unmetered = false, wifiOnly = true))
        assertEquals("WAITING", dao.getJob("n")!!.status)
        assertEquals(1, queue.resumeNetwork(unmetered = false, wifiOnly = false))
        assertEquals("QUEUED", dao.getJob("n")!!.status)
    }
}

class NetworkResumeGateTest {
    @Test fun onlyBecomingValidatedOrUnmeteredCounts() {
        val g = NetworkResumeGateAccess()
        assertFalse(g.gate.onCapabilities("a", validated = false, unmetered = false))
        assertTrue(g.gate.onCapabilities("a", validated = true, unmetered = false))
        assertFalse(g.gate.onCapabilities("a", validated = true, unmetered = false)) // signal-strength noise
        assertTrue(g.gate.onCapabilities("a", validated = true, unmetered = true))   // became unmetered
        g.gate.onLost("a")
        assertTrue(g.gate.onCapabilities("a", validated = true, unmetered = true))   // came back
    }

    @Test fun minimumIntervalBetweenResumes() {
        val g = NetworkResumeGateAccess()
        assertTrue(g.gate.tryAcquire())
        g.now += 29_000; assertFalse(g.gate.tryAcquire())
        g.now += 2_000; assertTrue(g.gate.tryAcquire())
    }

    private class NetworkResumeGateAccess {
        var now = 1_000L
        val gate = com.abhinavxt.novelforge.data.tts.export.NetworkResumeGate(30_000L) { now }
    }
}
