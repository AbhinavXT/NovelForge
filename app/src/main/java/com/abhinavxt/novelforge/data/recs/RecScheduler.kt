package com.abhinavxt.novelforge.data.recs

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
import com.abhinavxt.novelforge.worker.RecommendationWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

/** Scheduling of [RecommendationWorker]. No background request happens before the user's first manual run. */
object RecScheduler {
    /** runNow/applySettings block on WorkManager's database; UI callers go through this. */
    fun offMain(block: RecScheduler.() -> Unit) { CoroutineScope(Dispatchers.IO).launch { block() } }

    const val PERIODIC_WORK = "recommendations"
    const val NOW_WORK = "recommendations_now"

    private fun wm(context: Context) = WorkManager.getInstance(context.applicationContext)

    /** Manual run; a tap is consent to mobile data. Also turns on the daily work. */
    fun runNow(context: Context) {
        val prefs = RecPrefs(context)
        prefs.firstRunDone = true
        val request = OneTimeWorkRequestBuilder<RecommendationWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        wm(context).enqueueUniqueWork(NOW_WORK, ExistingWorkPolicy.KEEP, request)
        applySettings(context)
    }

    /** Daily work only when the feature is on and the user has run it once; otherwise cancels it. */
    fun applySettings(context: Context) {
        val prefs = RecPrefs(context)
        if (!prefs.enabled || !prefs.firstRunDone) {
            wm(context).cancelUniqueWork(PERIODIC_WORK)
            return
        }
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (prefs.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .setRequiresBatteryNotLow(true)
            .build()
        // A new periodic job runs its first period at once, which would overlap the manual run: delay it a
        // period. An existing schedule keeps its timing (UPDATE only changes constraints).
        val exists = wm(context).getWorkInfosForUniqueWork(PERIODIC_WORK).get().any { !it.state.isFinished }
        val builder = PeriodicWorkRequestBuilder<RecommendationWorker>(24, TimeUnit.HOURS).setConstraints(constraints)
        if (!exists) builder.setInitialDelay(24, TimeUnit.HOURS)
        val request = builder.build()
        wm(context).enqueueUniquePeriodicWork(PERIODIC_WORK, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    /** Cancels all recommendation work and empties the cache (clearing runs in the background). */
    fun disableAndClear(context: Context) {
        wm(context).cancelUniqueWork(PERIODIC_WORK)
        wm(context).cancelUniqueWork(NOW_WORK)
        val db = AppDatabase.getDatabase(context.applicationContext)
        CoroutineScope(Dispatchers.IO).launch {
            db.recommendationDao().clearRecommendations()
            db.recommendationDao().clearImpressions()
        }
    }

    /** A manual run counts while queued too (waiting for network or a retry); the periodic job is queued between runs. */
    fun isRunning(context: Context): Flow<Boolean> =
        combine(
            wm(context).getWorkInfosForUniqueWorkFlow(NOW_WORK),
            wm(context).getWorkInfosForUniqueWorkFlow(PERIODIC_WORK)
        ) { a, b -> a.any { it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED } || b.any { it.state == WorkInfo.State.RUNNING } }
}
