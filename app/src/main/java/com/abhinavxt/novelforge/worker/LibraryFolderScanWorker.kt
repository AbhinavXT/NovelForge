package com.abhinavxt.novelforge.worker

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ForegroundInfo
import android.content.pm.ServiceInfo
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.abhinavxt.novelforge.NovelReaderApplication
import com.abhinavxt.novelforge.data.epub.EpubImporter
import com.abhinavxt.novelforge.data.epub.LibraryFolderScan
import com.abhinavxt.novelforge.util.Logger
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException

/** Daily background run of the library folder scan. Never deletes or writes to the folder. */
class LibraryFolderScanWorker(
    private val context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        if (!LibraryFolderScan.isAutoScanEnabled(context)) return Result.success()
        val app = context.applicationContext as? NovelReaderApplication ?: return Result.success()
        promote()
        return try {
            val outcome = LibraryFolderScan.run(
                context = context,
                importer = EpubImporter(context),
                alreadyImported = { app.repository.getImportedSourceUris() }
            )
            when (outcome) {
                is LibraryFolderScan.Outcome.Done ->
                    LibraryFolderScan.notificationText(outcome.summary)?.let { notify(it) }
                // Lost permission or no folder: stop quietly. Settings shows
                // the "choose again" state.
                is LibraryFolderScan.Outcome.Error -> Logger.w(TAG, outcome.message)
                LibraryFolderScan.Outcome.AlreadyScanning -> Unit
            }
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Library folder scan failed", e)
            Result.success() // next daily run tries again
        }
    }

    private suspend fun promote() {
        try {
            ensureChannel()
            val n = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("Scanning library folder")
                .setOngoing(true)
                .setSilent(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .build()
            setForeground(
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ForegroundInfo(PROGRESS_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                } else {
                    ForegroundInfo(PROGRESS_ID, n)
                }
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Could not run in the foreground", e)
        }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.getSystemService(NotificationManager::class.java)?.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Library folder", NotificationManager.IMPORTANCE_LOW)
                    .apply { description = "New books found in your library folder" }
            )
        }
    }

    private fun notify(text: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) return
        ensureChannel()
        val intent = Intent(context, com.abhinavxt.novelforge.MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Library updated")
            .setContentText(text)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, n)
    }

    companion object {
        private const val TAG = "LibraryFolderScanWorker"
        private const val CHANNEL_ID = "library_folder_scan"
        private const val NOTIFICATION_ID = 9021
        private const val PROGRESS_ID = 9022
        private const val WORK_NAME = "library_folder_scan"

        /** Enqueue (keeping any existing schedule) or cancel the daily scan. */
        fun schedule(context: Context, enabled: Boolean) {
            val wm = WorkManager.getInstance(context)
            if (!enabled) {
                wm.cancelUniqueWork(WORK_NAME)
                return
            }
            val request = PeriodicWorkRequestBuilder<LibraryFolderScanWorker>(1, TimeUnit.DAYS)
                .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
                .build()
            wm.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
