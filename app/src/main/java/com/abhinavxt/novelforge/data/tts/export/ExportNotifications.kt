package com.abhinavxt.novelforge.data.tts.export

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.ForegroundInfo
import com.abhinavxt.novelforge.MainActivity
import com.abhinavxt.novelforge.R
import com.abhinavxt.novelforge.data.database.AppDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** What the worker needs from notifications; the real one is [ExportNotifications], tests use a fake. */
interface ExportNotifier {
    /** Notification to promote the worker with (before any progress is known). */
    fun foregroundInfo(jobId: String, title: String, progress: JobProgress? = null): ForegroundInfo
    fun progress(jobId: String, title: String, progress: JobProgress)
    fun done(jobId: String, title: String, outputs: List<ExportOutput>)
    fun failed(jobId: String, title: String, message: String)
    fun paused(jobId: String, title: String, reason: ExportWaitReason, message: String? = null)
    /** Clears the ongoing notification (job left RUNNING). */
    fun clearProgress()
}

/** Foreground-service type to promote the export worker with on [sdk]; 0 = no type (below API 29). */
fun exportForegroundType(sdk: Int): Int = when {
    sdk >= 35 -> 0x2000 // FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
    sdk >= 29 -> 0x1 // FOREGROUND_SERVICE_TYPE_DATA_SYNC
    else -> 0
}

/** "about 1 h 20 min left" style text; null when there is no estimate. */
fun formatEta(context: Context, etaSeconds: Long?): String? {
    if (etaSeconds == null) return null
    val minutes = (etaSeconds + 59) / 60
    return when {
        etaSeconds <= 0 -> context.getString(R.string.audio_exports_eta_almost_done)
        minutes < 60 -> context.getString(R.string.audio_exports_eta_min, minutes)
        else -> {
            val h = minutes / 60
            val m = minutes % 60
            if (m == 0L) context.getString(R.string.audio_exports_eta_h, h)
            else context.getString(R.string.audio_exports_eta_h_min, h, m)
        }
    }
}

/** One explanatory line per paused state (design: "each has one explanatory line"). */
fun waitReasonText(reason: ExportWaitReason, message: String? = null): String = when (reason) {
    ExportWaitReason.USER -> "Paused"
    ExportWaitReason.TIME_LIMIT -> "Paused by Android's 6-hour limit. Open NovelForge to continue."
    ExportWaitReason.STORAGE_FULL -> "Not enough free space. Free some space, then resume."
    ExportWaitReason.LOW_MEMORY -> "Waiting for the reader to stop playing (low memory)."
    ExportWaitReason.CONTENT -> "Some chapters have no text yet."
    ExportWaitReason.CONSTRAINTS -> "Waiting for charging or battery, as set in Audio exports."
    ExportWaitReason.NETWORK -> message ?: "Waiting for a connection to download chapters."
    ExportWaitReason.VOICE_MISSING -> message ?: "The voice was deleted. Choose another voice."
}

class ExportNotifications(private val context: Context) : ExportNotifier {

    private val nm get() = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    /** On Android 13+ without the permission nothing is shown (the foreground service itself still runs). */
    fun canNotify(): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Audiobook export", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun open(jobId: String): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .putExtra(EXTRA_OPEN_AUDIO_EXPORTS, true)
            .setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(
            context, jobId.hashCode(), intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    /** Tap on a finished export: MainActivity opens that book's player in the Audio tab. */
    private fun openFinished(jobId: String): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .putExtra(EXTRA_OPEN_AUDIOBOOK_JOB, jobId)
            .setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(
            context, jobId.hashCode() xor 0x5A5A, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun action(jobId: String, act: String): PendingIntent = PendingIntent.getBroadcast(
        context, jobId.hashCode() xor act.hashCode(),
        Intent(context, ExportActionReceiver::class.java).setAction(act).putExtra(EXTRA_JOB_ID, jobId),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun progressNotification(jobId: String, title: String, p: JobProgress?): android.app.Notification {
        ensureChannel()
        val text = when {
            p == null -> "Starting…"
            p.assembling -> "Putting the book together" +
                if (p.assemblyParts > 1) " · part ${p.assemblyPart} of ${p.assemblyParts}" else ""
            else -> "Chapter ${(p.doneChapters + 1).coerceAtMost(p.totalChapters.coerceAtLeast(1))} of ${p.totalChapters}" +
                " · " + (formatEta(context, p.etaSeconds) ?: context.getString(R.string.audio_exports_eta_estimating))
        }
        val b = NotificationCompat.Builder(context, CHANNEL_ID)
            .setContentTitle("Making audiobook · $title")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentIntent(open(jobId))
            .addAction(0, "Pause", action(jobId, ACTION_PAUSE))
            .addAction(0, "Cancel", action(jobId, ACTION_CANCEL))
        if (p != null && p.totalChapters > 0 && !p.assembling) {
            val done = p.doneChapters.coerceIn(0, p.totalChapters)
            b.setProgress(p.totalChapters * 100, done * 100 + (p.chapterFraction * 100).toInt(), false)
        } else {
            b.setProgress(0, 0, true)
        }
        return b.build()
    }

    override fun foregroundInfo(jobId: String, title: String, progress: JobProgress?): ForegroundInfo {
        val n = progressNotification(jobId, title, progress)
        val type = exportForegroundType(Build.VERSION.SDK_INT)
        return if (type != 0) ForegroundInfo(PROGRESS_ID, n, type) else ForegroundInfo(PROGRESS_ID, n)
    }

    override fun progress(jobId: String, title: String, progress: JobProgress) {
        if (!canNotify()) return
        nm.notify(PROGRESS_ID, progressNotification(jobId, title, progress))
    }

    private fun post(jobId: String, n: android.app.Notification) {
        if (!canNotify()) return
        try { NotificationManagerCompat.from(context).notify(RESULT_ID_BASE + (jobId.hashCode() and 0xFFFF), n) }
        catch (_: SecurityException) { /* permission revoked meanwhile */ }
    }

    override fun done(jobId: String, title: String, outputs: List<ExportOutput>) {
        ensureChannel()
        nm.cancel(PROGRESS_ID)
        val mb = outputs.sumOf { it.bytes } / (1024 * 1024)
        post(
            jobId,
            NotificationCompat.Builder(context, CHANNEL_ID)
                .setContentTitle("Ready: $title")
                .setContentText(if (mb > 0) "$mb MB · tap to open" else "Tap to open")
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setAutoCancel(true)
                .setContentIntent(openFinished(jobId))
                .build()
        )
    }

    override fun failed(jobId: String, title: String, message: String) {
        ensureChannel()
        nm.cancel(PROGRESS_ID)
        post(
            jobId,
            NotificationCompat.Builder(context, CHANNEL_ID)
                .setContentTitle("Audiobook failed: $title")
                .setContentText(message)
                .setStyle(NotificationCompat.BigTextStyle().bigText(message))
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setAutoCancel(true)
                .setContentIntent(open(jobId))
                .build()
        )
    }

    override fun paused(jobId: String, title: String, reason: ExportWaitReason, message: String?) {
        ensureChannel()
        nm.cancel(PROGRESS_ID)
        if (reason == ExportWaitReason.USER) return
        post(
            jobId,
            NotificationCompat.Builder(context, CHANNEL_ID)
                .setContentTitle("Audiobook paused: $title")
                .setContentText(waitReasonText(reason, message))
                .setStyle(NotificationCompat.BigTextStyle().bigText(waitReasonText(reason, message)))
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setAutoCancel(true)
                .setContentIntent(open(jobId))
                .build()
        )
    }

    override fun clearProgress() = nm.cancel(PROGRESS_ID)

    companion object {
        /** Same channel as the legacy exporter so existing user settings carry over. */
        const val CHANNEL_ID = "audio_export_channel"
        const val PROGRESS_ID = 2101
        private const val RESULT_ID_BASE = 2200
        const val ACTION_PAUSE = "com.abhinavxt.novelforge.EXPORT_PAUSE"
        const val ACTION_CANCEL = "com.abhinavxt.novelforge.EXPORT_CANCEL"
        const val EXTRA_JOB_ID = "export_job_id"
        /** MainActivity should open the Audio exports queue (T11 handles it). */
        const val EXTRA_OPEN_AUDIO_EXPORTS = "open_audio_exports"
        /** Value is the finished job's id; MainActivity opens the audiobook that job made. */
        const val EXTRA_OPEN_AUDIOBOOK_JOB = "open_audiobook_job"
    }
}

/** Pause / Cancel buttons on the progress notification. */
class ExportActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(ExportNotifications.EXTRA_JOB_ID) ?: return
        val action = intent.action ?: return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val queue = AudioExportQueue(context.applicationContext, AppDatabase.getDatabase(context).audioExportDao())
                when (action) {
                    ExportNotifications.ACTION_PAUSE -> queue.pause(id)
                    ExportNotifications.ACTION_CANCEL -> queue.remove(id)
                }
            } finally {
                pending.finish()
            }
        }
    }
}
