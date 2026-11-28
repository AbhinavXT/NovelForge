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
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.abhinavxt.novelforge.data.source.plugin.PluginManager
import com.abhinavxt.novelforge.util.Logger
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException

/**
 * Periodic worker that checks plugin repositories and notifies when updates are
 * available. First-party plugins are updated by [PluginManager.checkUpdates];
 * third-party updates are only announced, never installed.
 */
class ExtensionUpdateWorker(
    private val context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        return try {
            // No-op when the app already initialised it; sets it up in a cold worker process.
            PluginManager.init(context)
            PluginManager.checkUpdates(autoUpdateFirstParty = true)

            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val pending = PluginManager.updateStatus.value.updates
            val pendingKeys = pending.mapValues { (id, p) -> "$id@${p.version}" }
            val previous = prefs.getStringSet(PREF_NOTIFIED, emptySet()).orEmpty()
            val decision = decideNotification(pendingKeys.values.toSet(), previous)

            if (decision.toNotify.isNotEmpty()) {
                val names = pending.filter { (id, p) -> "$id@${p.version}" in decision.toNotify }
                    .values.map { it.name }.sorted()
                if (notify(names)) {
                    prefs.edit().putStringSet(PREF_NOTIFIED, decision.newNotified).apply()
                } else {
                    // Not posted (no permission): still drop entries that are no longer pending,
                    // but leave the new ones un-notified so they are announced once allowed.
                    val pruned = previous intersect pendingKeys.values.toSet()
                    if (pruned != previous) prefs.edit().putStringSet(PREF_NOTIFIED, pruned).apply()
                }
            } else if (decision.newNotified != previous) {
                prefs.edit().putStringSet(PREF_NOTIFIED, decision.newNotified).apply()
            }
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Extension update check failed", e)
            Result.retry()
        }
    }

    /** Returns true if the notification was posted. */
    private fun notify(names: List<String>): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) return false

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID, "Extension updates", NotificationManager.IMPORTANCE_LOW
            ).apply { description = "Notifications when source extension updates are available" }
            context.getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        }

        val intent = Intent(context, com.abhinavxt.novelforge.MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val title = "${names.size} extension update${if (names.size == 1) "" else "s"} available"
        val body = names.joinToString(", ")
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
        return true
    }

    /** Outcome of comparing pending updates against what was already announced. */
    data class Decision(val toNotify: Set<String>, val newNotified: Set<String>)

    companion object {
        private const val TAG = "ExtensionUpdateWorker"
        private const val CHANNEL_ID = "extension_updates"
        private const val NOTIFICATION_ID = 9003
        private const val WORK_NAME = "extension_update_check"

        const val PREFS = "source_plugins"
        const val PREF_ENABLED = "ext_update_check"
        const val PREF_NOTIFIED = "notified_updates"

        /**
         * [pending] are `id@version` keys of updates available now, [notified] those already
         * announced. Returns the not-yet-announced keys, and the stored set to keep
         * (previously notified entries still pending, pruned of the rest). The caller
         * should store [Decision.newNotified] only once notifying succeeded.
         */
        fun decideNotification(pending: Set<String>, notified: Set<String>): Decision {
            val stillPending = notified.intersect(pending)
            val fresh = pending - notified
            return Decision(fresh, stillPending + fresh)
        }

        fun isEnabled(context: Context): Boolean =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(PREF_ENABLED, true)

        /** Persists the setting and enqueues or cancels the periodic check. */
        fun setEnabled(context: Context, enabled: Boolean) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(PREF_ENABLED, enabled).apply()
            schedule(context, enabled)
        }

        fun schedule(context: Context, enabled: Boolean) {
            val wm = WorkManager.getInstance(context)
            if (!enabled) {
                wm.cancelUniqueWork(WORK_NAME)
                return
            }
            val request = PeriodicWorkRequestBuilder<ExtensionUpdateWorker>(12, TimeUnit.HOURS)
                .setConstraints(
                    Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
                )
                .build()
            wm.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
