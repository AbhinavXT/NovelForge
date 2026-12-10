package com.abhinavxt.novelforge.worker

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.RecommendationEntity
import com.abhinavxt.novelforge.data.recs.RecPrefs
import com.abhinavxt.novelforge.data.recs.RecScheduler
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RecSchedulerTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val prefs get() = RecPrefs(context)
    private val wm get() = WorkManager.getInstance(context)

    @Before fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(context, Configuration.Builder().build())
        context.getSharedPreferences(RecPrefs.PREFS, Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun periodic() = wm.getWorkInfosForUniqueWork(RecScheduler.PERIODIC_WORK).get()
        .filter { it.state != WorkInfo.State.CANCELLED }

    @Test fun `nothing is scheduled before the first manual run`() {
        RecScheduler.applySettings(context)
        assertTrue(periodic().isEmpty())
    }

    @Test fun `disabled never schedules even after the first run`() {
        prefs.firstRunDone = true
        prefs.enabled = false
        RecScheduler.applySettings(context)
        assertTrue(periodic().isEmpty())
    }

    @Test fun `runNow marks first run, runs once on any network and schedules daily work on wifi`() {
        RecScheduler.runNow(context)
        assertTrue(prefs.firstRunDone)
        val now = wm.getWorkInfosForUniqueWork(RecScheduler.NOW_WORK).get().single()
        assertEquals(NetworkType.CONNECTED, now.constraints.requiredNetworkType)
        assertEquals(NetworkType.UNMETERED, periodic().single().constraints.requiredNetworkType)
    }

    @Test fun `wifi setting switches the constraint and turning the feature off cancels`() {
        prefs.firstRunDone = true
        prefs.wifiOnly = false
        RecScheduler.applySettings(context)
        assertEquals(NetworkType.CONNECTED, periodic().single().constraints.requiredNetworkType)
        prefs.wifiOnly = true
        RecScheduler.applySettings(context)
        assertEquals(NetworkType.UNMETERED, periodic().single().constraints.requiredNetworkType)
        prefs.enabled = false
        RecScheduler.applySettings(context)
        assertTrue(periodic().isEmpty())
    }

    @Test fun `disableAndClear cancels the work and empties the table`() = runBlocking {
        val dao = AppDatabase.getDatabase(context).recommendationDao()
        dao.replaceForType("NOVEL", listOf(RecommendationEntity("n1", "NOVEL", "s", "T", "", null, "", null, 1.0, 0, "POPULAR", "s", null, 0L)))
        prefs.firstRunDone = true
        RecScheduler.applySettings(context)
        RecScheduler.runNow(context)
        RecScheduler.disableAndClear(context)
        assertTrue(periodic().isEmpty())
        assertTrue(wm.getWorkInfosForUniqueWork(RecScheduler.NOW_WORK).get().all { it.state == WorkInfo.State.CANCELLED })
        repeat(100) { if (countRows() != 0) Thread.sleep(50) }
        assertEquals(0, countRows())
    }

    @Test fun `runNow delays the first daily run so it cannot overlap the manual one`() {
        RecScheduler.runNow(context)
        assertTrue(periodic().single().initialDelayMillis >= TimeUnit.HOURS.toMillis(23))
        // A later settings change keeps the existing schedule instead of creating another.
        RecScheduler.applySettings(context)
        assertEquals(1, periodic().size)
    }

    @Test fun `a queued manual run counts as running, a queued daily job does not`() = runBlocking {
        prefs.firstRunDone = true
        RecScheduler.applySettings(context)
        assertEquals(false, RecScheduler.isRunning(context).first())
        RecScheduler.runNow(context)
        assertEquals(true, RecScheduler.isRunning(context).first())
    }

    @Test fun `a second concurrent run does nothing`() = runBlocking {
        val worker = TestListenableWorkerBuilder<RecommendationWorker>(context).build()
        assertTrue(RecommendationWorker.runLock.tryLock())
        try {
            assertEquals(ListenableWorker.Result.success(), worker.doWork())
            assertEquals(null, prefs.lastRun)
        } finally {
            RecommendationWorker.runLock.unlock()
        }
        worker.doWork()
        assertTrue(prefs.lastRun != null)
    }

    @Test fun `no write once the feature is off`() {
        val worker = TestListenableWorkerBuilder<RecommendationWorker>(context).build()
        prefs.enabled = true
        assertTrue(worker.writeAllowed(prefs))
        prefs.enabled = false
        assertEquals(false, worker.writeAllowed(prefs))
    }

    private fun countRows(): Int = AppDatabase.getDatabase(context).openHelper.readableDatabase
        .query("SELECT COUNT(*) FROM recommendations").use { it.moveToFirst(); it.getInt(0) }
}
