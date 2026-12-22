package com.abhinavxt.novelforge.widget

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

/**
 * Repaints the home-screen widgets just after local midnight so the highlight of the day and
 * the "min today" line don't show yesterday's values. Each run re-schedules the next one.
 * WorkManager persists across reboots; [MidnightRefreshReceiver] re-aims it after a time-zone
 * or clock change. Inexact by design: no exact-alarm permission is needed.
 */
class MidnightRefreshWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        WidgetUpdater.updateAllNow(applicationContext)
        schedule(applicationContext, policyFor(fromWorker = true))
        return Result.success()
    }

    companion object {
        const val UNIQUE_NAME = "widget_midnight_refresh"

        /** Milliseconds from [now] to the next local midnight, plus a small margin so we land on the new day. */
        fun delayUntilNextMidnightMs(now: ZonedDateTime): Long {
            val next = now.toLocalDate().plusDays(1).atStartOfDay(now.zone)
            return (next.toInstant().toEpochMilli() - now.toInstant().toEpochMilli()).coerceAtLeast(0L) + 5_000L
        }

        /**
         * Policy for a re-schedule: REPLACE from the app or a time change (drop the stale run), but
         * APPEND_OR_REPLACE from the worker itself, since REPLACE would cancel the run that is executing.
         */
        fun policyFor(fromWorker: Boolean): ExistingWorkPolicy =
            if (fromWorker) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.REPLACE

        /** Enqueues a refresh at the next local midnight. */
        fun schedule(context: Context, policy: ExistingWorkPolicy = policyFor(fromWorker = false)) {
            val delay = delayUntilNextMidnightMs(ZonedDateTime.now(ZoneId.systemDefault()))
            val request = OneTimeWorkRequestBuilder<MidnightRefreshWorker>()
                .setInitialDelay(delay, TimeUnit.MILLISECONDS)
                .build()
            WorkManager.getInstance(context.applicationContext)
                .enqueueUniqueWork(UNIQUE_NAME, policy, request)
        }
    }
}

/** Time zone or wall-clock changed: the pending midnight is now wrong, so aim it again. */
class MidnightRefreshReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        MidnightRefreshWorker.schedule(context)
        // The date may have changed too.
        WidgetUpdater.requestUpdate(context)
    }
}
