package com.abhinavxt.novelforge.worker

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.abhinavxt.novelforge.NovelReaderApplication
import com.abhinavxt.novelforge.data.BackupResult
import com.abhinavxt.novelforge.util.Logger
import java.util.concurrent.TimeUnit

/**
 * Scheduled automatic backup (Phase 7, interval and keep count configurable).
 *
 * Writes a timestamped backup file (BackupManager's existing JSON
 * format) into a user-chosen SAF folder, then prunes to the newest
 * [KEEP_COUNT]. Point the folder at a synced directory (Syncthing,
 * Drive, etc.) and you get free multi-device backup.
 *
 * Uses raw DocumentsContract instead of the androidx.documentfile
 * library so no new dependency is needed.
 */
class AutoBackupWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val context = applicationContext
        if (!isEnabled(context)) return Result.success()
        val folderUriString = getFolderUri(context) ?: return Result.success()
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        return try {
            val treeUri = Uri.parse(folderUriString)

            // The user can revoke folder access from system settings at
            // any time. Succeed quietly rather than retry-spinning; the
            // Settings screen shows the folder as needing re-selection.
            val stillGranted = context.contentResolver.persistedUriPermissions.any {
                it.uri == treeUri && it.isWritePermission
            }
            if (!stillGranted) {
                Logger.w(TAG, "Backup folder permission revoked — skipping")
                prefs.edit().putString(PREF_LAST_ERROR, "Choose the folder again").apply()
                return Result.success()
            }

            val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
            val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId)

            val app = context as NovelReaderApplication
            val fileName = autoBackupFileName()

            val fileUri = DocumentsContract.createDocument(
                context.contentResolver,
                parentDocUri,
                "application/json",
                fileName
            ) ?: run {
                Logger.e(TAG, "Could not create backup file in folder")
                prefs.edit().putString(PREF_LAST_ERROR, "Could not create a file in the folder").apply()
                return Result.retry()
            }

            when (val result = app.backupManager.createBackup(fileUri)) {
                is BackupResult.Success -> {
                    pruneOldBackups(context, treeUri)
                    setLastBackupTime(context, System.currentTimeMillis())
                    prefs.edit().remove(PREF_LAST_ERROR).apply()
                    Logger.d(TAG, "Auto-backup written: $fileName")
                    Result.success()
                }
                is BackupResult.Error -> {
                    Logger.e(TAG, "Auto-backup failed: ${result.message}")
                    prefs.edit().putString(PREF_LAST_ERROR, result.message).apply()
                    Result.retry()
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Auto-backup crashed", e)
            prefs.edit().putString(PREF_LAST_ERROR, e.message ?: "Backup failed").apply()
            Result.retry()
        }
    }

    /**
     * Keep only the newest keep-count auto-backup files (manual backups are never touched). Timestamped
     * filenames (yyyy-MM-dd_HHmmss) sort chronologically as strings, so
     * name-descending order == newest first.
     */
    private fun pruneOldBackups(context: Context, treeUri: Uri) {
        try {
            val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, treeDocId)

            val backups = mutableListOf<Pair<String, String>>()  // (docId, name)
            context.contentResolver.query(
                childrenUri,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME
                ),
                null, null, null
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val docId = cursor.getString(0)
                    val name = cursor.getString(1) ?: continue
                    backups.add(docId to name)
                }
            }

            val doomed = autoBackupsToDelete(backups.map { it.second }, getKeepCount(context)).toSet()
            backups
                .filter { it.second in doomed }
                .forEach { (docId, name) ->
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                    try {
                        DocumentsContract.deleteDocument(context.contentResolver, docUri)
                        Logger.d(TAG, "Pruned old backup: $name")
                    } catch (e: Exception) {
                        Logger.e(TAG, "Could not prune $name", e)
                    }
                }
        } catch (e: Exception) {
            // Pruning failure must never fail the backup itself
            Logger.e(TAG, "Prune pass failed", e)
        }
    }

    companion object {
        private const val TAG = "AutoBackupWorker"
        private const val WORK_NAME = "auto_backup_work"
        const val AUTO_PREFIX = "novel_forge_auto_"
        const val DEFAULT_INTERVAL_HOURS = 24
        const val DEFAULT_KEEP = 5
        private const val RUN_NOW_WORK_NAME = "auto_backup_now"
        private const val PREF_INTERVAL = "interval_hours"
        private const val PREF_KEEP = "keep_count"
        private const val PREF_LAST_ERROR = "last_error"

        const val PREFS_NAME = "auto_backup_prefs"
        private const val PREF_ENABLED = "enabled"
        private const val PREF_FOLDER_URI = "folder_uri"
        private const val PREF_LAST_BACKUP = "last_backup_time"

        fun isEnabled(context: Context): Boolean =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(PREF_ENABLED, false)

        /** Persists the flag AND (re)schedules/cancels the work. */
        fun setEnabled(context: Context, enabled: Boolean) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putBoolean(PREF_ENABLED, enabled).apply()
            schedule(context, enabled)
        }

        fun getFolderUri(context: Context): String? =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(PREF_FOLDER_URI, null)

        fun setFolderUri(context: Context, uri: String) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putString(PREF_FOLDER_URI, uri).apply()
        }

        fun getLastBackupTime(context: Context): Long =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getLong(PREF_LAST_BACKUP, 0L)

        private fun setLastBackupTime(context: Context, time: Long) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putLong(PREF_LAST_BACKUP, time).apply()
        }

        fun getIntervalHours(context: Context): Int =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getInt(PREF_INTERVAL, DEFAULT_INTERVAL_HOURS)

        /** Persists the interval and, when enabled, updates the one unique periodic work. */
        fun setIntervalHours(context: Context, hours: Int) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putInt(PREF_INTERVAL, hours).apply()
            if (isEnabled(context)) schedule(context, true)
        }

        fun getKeepCount(context: Context): Int =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getInt(PREF_KEEP, DEFAULT_KEEP)

        fun setKeepCount(context: Context, keep: Int) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putInt(PREF_KEEP, keep).apply()
        }

        fun getLastError(context: Context): String? =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(PREF_LAST_ERROR, null)

        /** One-time backup right now (unique, KEEP: a second tap while running is a no-op). */
        fun runNow(context: Context) {
            val request = OneTimeWorkRequestBuilder<AutoBackupWorker>().build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(RUN_NOW_WORK_NAME, ExistingWorkPolicy.KEEP, request)
        }

        private fun autoBackupFileName(): String {
            val ts = java.text.SimpleDateFormat("yyyy-MM-dd_HHmmss", java.util.Locale.US)
                .format(java.util.Date())
            return "${AUTO_PREFIX}$ts.json"
        }

        fun schedule(context: Context, enabled: Boolean) {
            val workManager = WorkManager.getInstance(context)
            if (!enabled) {
                workManager.cancelUniqueWork(WORK_NAME)
                return
            }
            val constraints = Constraints.Builder()
                .setRequiresBatteryNotLow(true)
                .setRequiresStorageNotLow(true)
                .build()
            val request = PeriodicWorkRequestBuilder<AutoBackupWorker>(
                getIntervalHours(context).toLong(), TimeUnit.HOURS
            )
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.HOURS)
                .build()
            workManager.enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request
            )
        }
    }
}

/**
 * Names to delete so only the newest [keep] auto-backup files remain.
 * Only `novel_forge_auto_*.json` is considered; everything else (manual
 * backups, other files) is ignored. Timestamps in the name sort as strings.
 */
fun autoBackupsToDelete(names: List<String>, keep: Int): List<String> =
    names
        .filter { it.startsWith(AutoBackupWorker.AUTO_PREFIX) && it.endsWith(".json") }
        .sortedDescending()
        .drop(keep.coerceAtLeast(1))
