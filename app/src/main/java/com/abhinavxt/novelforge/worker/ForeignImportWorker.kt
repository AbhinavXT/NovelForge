package com.abhinavxt.novelforge.worker

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.abhinavxt.novelforge.NovelReaderApplication
import com.abhinavxt.novelforge.data.importer.ForeignImportState
import com.abhinavxt.novelforge.data.importer.ForeignImporter
import com.abhinavxt.novelforge.data.importer.ImportFormatException
import com.abhinavxt.novelforge.data.importer.ImportOutcome
import com.abhinavxt.novelforge.data.importer.installedSourceCandidates
import com.abhinavxt.novelforge.data.importer.matchAll
import com.abhinavxt.novelforge.data.importer.parseForeignBackup
import com.abhinavxt.novelforge.util.Logger
import kotlinx.coroutines.CancellationException
import java.io.File

/**
 * Imports a backup of another reader app in the background. The backup file was copied to the cache
 * by the screen; only its path travels in the input data. The result goes to [ForeignImportState].
 */
class ForeignImportWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val path = inputData.getString(KEY_PATH) ?: return Result.failure()
        val file = File(path)
        try {
            val backup = parseForeignBackup(file.readBytes())
            val matches = matchAll(backup, installedSourceCandidates())
            val repo = (applicationContext as NovelReaderApplication).repository
            promote(progress(0, matches.size, ""))
            val report = ForeignImporter(repo).apply(matches) { done, total, title ->
                ForeignImportState.set(ForeignImportState.State.Running(done, total, title))
                notify(progress(done, total, title))
            }
            ForeignImportState.set(ForeignImportState.State.Done(report))
            notifyResult(
                "Imported ${report.count(ImportOutcome.IMPORTED)} of ${matches.size} titles",
                "${report.count(ImportOutcome.ALREADY_IN_LIBRARY)} already in library, " +
                    "${report.count(ImportOutcome.NOT_FOUND) + report.count(ImportOutcome.UNMATCHED)} not found, " +
                    "${report.count(ImportOutcome.FAILED)} failed"
            )
            return Result.success()
        } catch (e: CancellationException) {
            ForeignImportState.set(ForeignImportState.State.Failed("Import cancelled"))
            throw e
        } catch (e: ImportFormatException) {
            ForeignImportState.set(ForeignImportState.State.Failed(e.message ?: "Could not read the backup"))
            return Result.failure()
        } catch (e: Exception) {
            Logger.e(TAG, "Import failed", e)
            ForeignImportState.set(ForeignImportState.State.Failed(e.message ?: "Import failed"))
            return Result.failure()
        } finally {
            file.delete()
            NotificationManagerCompat.from(applicationContext).cancel(PROGRESS_ID)
        }
    }

    private suspend fun promote(n: android.app.Notification) {
        try {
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

    private fun canNotify() = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(applicationContext, Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED

    private fun notify(n: android.app.Notification, id: Int = PROGRESS_ID) {
        if (canNotify()) runCatching { NotificationManagerCompat.from(applicationContext).notify(id, n) }
    }

    private fun progress(done: Int, total: Int, title: String): android.app.Notification {
        ensureChannel(applicationContext)
        return NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Importing library")
            .setContentText(if (title.isBlank()) "$done of $total" else "$done of $total: $title")
            .setProgress(total.coerceAtLeast(1), done, false)
            .setOnlyAlertOnce(true).setOngoing(true).setSilent(true)
            .build()
    }

    private fun notifyResult(title: String, text: String) {
        ensureChannel(applicationContext)
        notify(
            NotificationCompat.Builder(applicationContext, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(title).setContentText(text).setAutoCancel(true).build(),
            RESULT_ID
        )
    }

    companion object {
        private const val TAG = "ForeignImportWorker"
        const val WORK_NAME = "foreign_import"
        const val KEY_PATH = "path"
        private const val CHANNEL_ID = "foreign_import"
        private const val PROGRESS_ID = 7_100_010
        private const val RESULT_ID = 7_100_011

        fun inputFor(path: String): Data = Data.Builder().putString(KEY_PATH, path).build()

        private fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val m = context.getSystemService(NotificationManager::class.java) ?: return
            if (m.getNotificationChannel(CHANNEL_ID) != null) return
            m.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Library import", NotificationManager.IMPORTANCE_LOW))
        }
    }
}
