package com.abhinavxt.novelforge.data.discovery

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.worker.SavedSearchWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

/** Scheduling of [SavedSearchWorker]: daily while at least one watch notifies; a manual run on request. */
object WatchScheduler {
    const val PERIODIC_WORK = "saved_searches"
    const val NOW_WORK = "saved_searches_now"

    /** Database and WorkManager calls block; UI callers go through this. */
    fun offMain(block: suspend WatchScheduler.() -> Unit) { CoroutineScope(Dispatchers.IO).launch { block() } }

    private fun wm(context: Context) = WorkManager.getInstance(context.applicationContext)

    /** Manual run of every watch; a tap is consent to mobile data. Never notifies (the user is looking). */
    fun runNow(context: Context) {
        val request = OneTimeWorkRequestBuilder<SavedSearchWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInputData(androidx.work.workDataOf(SavedSearchWorker.KEY_MANUAL to true))
            .build()
        wm(context).enqueueUniqueWork(NOW_WORK, ExistingWorkPolicy.KEEP, request)
    }

    /** Daily work only while some watch has notifications on; otherwise cancels it. */
    suspend fun applySettings(context: Context) = kotlinx.coroutines.withContext(Dispatchers.IO) {
        val app = context.applicationContext
        if (AppDatabase.getDatabase(app).savedSearchDao().countNotify() == 0) {
            wm(app).cancelUniqueWork(PERIODIC_WORK)
            return@withContext
        }
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (WatchPrefs(app).wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .setRequiresBatteryNotLow(true)
            .build()
        // First period is delayed a day; an existing schedule keeps its timing (UPDATE only changes constraints).
        val exists = wm(app).getWorkInfosForUniqueWork(PERIODIC_WORK).get().any { !it.state.isFinished }
        val builder = PeriodicWorkRequestBuilder<SavedSearchWorker>(24, TimeUnit.HOURS).setConstraints(constraints)
        if (!exists) builder.setInitialDelay(24, TimeUnit.HOURS)
        wm(app).enqueueUniquePeriodicWork(PERIODIC_WORK, ExistingPeriodicWorkPolicy.UPDATE, builder.build())
    }

    /** A manual run counts while queued; the periodic job only while running. */
    fun isRunning(context: Context): Flow<Boolean> =
        combine(
            wm(context).getWorkInfosForUniqueWorkFlow(NOW_WORK),
            wm(context).getWorkInfosForUniqueWorkFlow(PERIODIC_WORK)
        ) { a, b -> a.any { it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED } || b.any { it.state == WorkInfo.State.RUNNING } }
}
