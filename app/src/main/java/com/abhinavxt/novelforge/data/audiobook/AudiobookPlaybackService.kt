package com.abhinavxt.novelforge.data.audiobook

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.MediaMetadataRetriever
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.support.v4.media.session.MediaSessionCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.abhinavxt.novelforge.MainActivity
import com.abhinavxt.novelforge.NovelReaderApplication
import com.abhinavxt.novelforge.R
import com.abhinavxt.novelforge.util.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Pure player-state to session mapping, kept out of the service so it can be unit tested. */
internal object AudiobookSessionMapper {
    private const val ALWAYS = PlaybackState.ACTION_STOP or PlaybackState.ACTION_SEEK_TO or
        PlaybackState.ACTION_FAST_FORWARD or PlaybackState.ACTION_REWIND or PlaybackState.ACTION_PLAY_PAUSE

    fun actions(s: AudiobookPlaybackState): Long {
        var a = ALWAYS or if (s.isPlaying) PlaybackState.ACTION_PAUSE else PlaybackState.ACTION_PLAY
        if (s.chapterIndex + 1 < s.chapters.size) a = a or PlaybackState.ACTION_SKIP_TO_NEXT
        if (s.chapters.isNotEmpty()) a = a or PlaybackState.ACTION_SKIP_TO_PREVIOUS
        return a
    }

    fun state(s: AudiobookPlaybackState): Int = when {
        s.error != null -> PlaybackState.STATE_ERROR
        s.isLoading -> PlaybackState.STATE_BUFFERING
        s.isPlaying -> PlaybackState.STATE_PLAYING
        else -> PlaybackState.STATE_PAUSED
    }

    /** Second line of the media card: the chapter, empty when it would only repeat the book title. */
    fun subtitle(s: AudiobookPlaybackState): String =
        s.chapters.getOrNull(s.chapterIndex)?.title?.takeIf { it.isNotBlank() && it != s.title } ?: ""
}

/** Foreground service that keeps the app-scoped [AudiobookPlayer] alive in the background and exposes it to the system. */
class AudiobookPlaybackService : Service() {

    companion object {
        private const val CHANNEL_ID = "audiobook_playback_channel"
        private const val NOTIFICATION_ID = 1002
        private const val TAG = "AudiobookService"
        private const val ACTION_TOGGLE = "TOGGLE_AUDIOBOOK"
        private const val ACTION_REWIND = "REWIND_AUDIOBOOK"
        private const val ACTION_FORWARD = "FORWARD_AUDIOBOOK"
        private const val ACTION_CLOSE = "CLOSE_AUDIOBOOK"
        private const val REWIND_MS = 10_000L
        private const val FORWARD_MS = 30_000L
        private const val IDLE_STOP_MS = 10 * 60_000L

        /** Idempotent: a second start only re-enters onStartCommand. */
        fun start(context: Context) {
            // Android 12+ refuses this from the background (focus regain, sleep-timer resume); playback must go on without the service.
            runCatching { ContextCompat.startForegroundService(context, Intent(context, AudiobookPlaybackService::class.java)) }
                .onFailure { Logger.w(TAG, "Service start refused: ${it.message}") }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, AudiobookPlaybackService::class.java))
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var session: MediaSession? = null
    private var compatToken: MediaSessionCompat.Token? = null
    private var idleJob: kotlinx.coroutines.Job? = null
    private var noisyRegistered = false
    private var inForeground = false
    private var shownKey: List<Any?>? = null
    private var sessionKey: List<Any?>? = null
    private var sessionPos = 0L
    private var sessionAt = 0L
    private var art: Pair<String, Bitmap?>? = null // one book plays at a time
    private val player get() = (application as NovelReaderApplication).audiobookPlayer

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) { player.pause() }
    }

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Audiobook playback", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Controls for the audiobook that is playing"
                    setShowBadge(false)
                }
            )
        }
        val s = MediaSession(this, "NovelForgeAudiobook")
        s.setCallback(object : MediaSession.Callback() {
            override fun onPlay() = player.play()
            override fun onPause() = player.pause()
            override fun onStop() = player.stop()
            override fun onSkipToNext() = player.nextChapter()
            override fun onSkipToPrevious() = player.previousChapter()
            override fun onFastForward() = player.skip(FORWARD_MS)
            override fun onRewind() = player.skip(-REWIND_MS)
            override fun onSeekTo(pos: Long) = player.seekTo(pos)
        })
        s.isActive = true
        session = s
        compatToken = MediaSessionCompat.Token.fromToken(s.sessionToken)
        scope.launch { player.state.collect(::onState) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE -> player.toggle()
            ACTION_REWIND -> player.skip(-REWIND_MS)
            ACTION_FORWARD -> player.skip(FORWARD_MS)
            ACTION_CLOSE -> player.stop()
            else -> {
                // startForegroundService() demands startForeground() soon, book or not.
                val s = player.state.value
                promote(buildNotification(s, s.isPlaying))
                if (s.bookId == null) stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTaskRemoved(rootIntent: Intent?) {
        player.savePosition()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        player.savePosition()
        scope.cancel()
        setNoisy(false)
        session?.apply { isActive = false; release() }
        session = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        // After a pause the notification is detached, so stopForeground no longer owns it.
        getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
        super.onDestroy()
    }

    private fun onState(s: AudiobookPlaybackState) {
        if (s.bookId == null) { stopSelf(); return }
        // The system extrapolates position from position + speed + update time, so only republish on a change or a seek.
        val now = android.os.SystemClock.elapsedRealtime()
        val expected = if (s.isPlaying) sessionPos + ((now - sessionAt) * s.speed).toLong() else sessionPos
        val psKey = listOf(AudiobookSessionMapper.state(s), AudiobookSessionMapper.actions(s), s.chapterIndex, s.speed)
        if (psKey != sessionKey || kotlin.math.abs(s.positionMs - expected) > 1_500) {
            sessionKey = psKey; sessionPos = s.positionMs; sessionAt = now
            session?.setPlaybackState(
                PlaybackState.Builder()
                    .setState(AudiobookSessionMapper.state(s), s.positionMs, if (s.isPlaying) s.speed else 0f)
                    .setActions(AudiobookSessionMapper.actions(s)).build()
            )
        }
        setNoisy(s.isPlaying)
        // A paused service does not linger: stop it (saving the position) after 10 minutes without play.
        if (s.isPlaying || s.isLoading) {
            idleJob?.cancel(); idleJob = null
        } else if (idleJob?.isActive != true) {
            idleJob = scope.launch {
                kotlinx.coroutines.delay(IDLE_STOP_MS)
                player.savePosition()
                player.stop()
            }
        }
        val key = listOf(s.bookId, s.title, AudiobookSessionMapper.subtitle(s), s.isPlaying, s.durationMs, art?.second)
        if (key == shownKey) return
        shownKey = key
        if (art?.first != s.bookId) loadArt(s.bookId)
        session?.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, s.title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, AudiobookSessionMapper.subtitle(s))
                .putLong(MediaMetadata.METADATA_KEY_DURATION, s.durationMs)
                .apply { art?.second?.let { putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it) } }
                .build()
        )
        val n = buildNotification(s, s.isPlaying)
        if (s.isPlaying) {
            promote(n)
        } else {
            if (inForeground) { // keep the notification but let it be swiped away
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_DETACH)
                inForeground = false
            }
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, n)
        }
    }

    private fun promote(n: Notification) {
        runCatching {
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, n,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
            )
            inForeground = true
        }.onFailure {
            Logger.w(TAG, "startForeground failed: ${it.message}")
            stopSelf() // otherwise the system kills the app for never calling startForeground
        }
    }

    private fun setNoisy(on: Boolean) {
        if (on == noisyRegistered) return
        noisyRegistered = on
        if (on) {
            ContextCompat.registerReceiver(
                this, noisyReceiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        } else {
            runCatching { unregisterReceiver(noisyReceiver) }
        }
    }

    private fun loadArt(bookId: String) {
        art = bookId to null // mark as attempted so a book without art is not retried
        scope.launch {
            val bmp = withContext(Dispatchers.IO) {
                runCatching {
                    val e = (application as NovelReaderApplication).audiobookRepository.get(bookId)
                    val src = e?.trackUri ?: e?.rootUri?.takeIf { !e.isFolder }
                    src?.let(::embeddedCover)
                }.getOrNull()
            }
            if (bmp != null && art?.first == bookId) {
                art = bookId to bmp
                onState(player.state.value)
            }
        }
    }

    private fun embeddedCover(src: String): Bitmap? {
        val r = MediaMetadataRetriever()
        try {
            if (src.startsWith("content:") || src.startsWith("file:")) r.setDataSource(this, Uri.parse(src))
            else r.setDataSource(File(src).path)
            val bytes = r.embeddedPicture ?: return null
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
            var sample = 1
            while (o.outWidth / (sample * 2) >= 512 && o.outHeight / (sample * 2) >= 512) sample *= 2
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
        } finally {
            runCatching { r.release() }
        }
    }

    private fun buildNotification(s: AudiobookPlaybackState, playing: Boolean): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).apply { flags = Intent.FLAG_ACTIVITY_SINGLE_TOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val close = action(ACTION_CLOSE, 4)
        val style = androidx.media.app.NotificationCompat.MediaStyle()
            .setShowActionsInCompactView(0, 1, 2).setShowCancelButton(true).setCancelButtonIntent(close)
        compatToken?.let { style.setMediaSession(it) }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(s.title.ifBlank { "Audiobook" })
            .setContentText(AudiobookSessionMapper.subtitle(s))
            .setSmallIcon(R.drawable.ic_notification)
            .setLargeIcon(art?.second)
            .setOngoing(playing)
            .setContentIntent(open)
            .setDeleteIntent(close) // swiping it away while paused stops the service and saves the position
            .addAction(android.R.drawable.ic_media_rew, "Back 10 seconds", action(ACTION_REWIND, 1))
            .addAction(
                if (playing) R.drawable.ic_media_pause else R.drawable.ic_media_play,
                if (playing) "Pause" else "Play", action(ACTION_TOGGLE, 2)
            )
            .addAction(android.R.drawable.ic_media_ff, "Forward 30 seconds", action(ACTION_FORWARD, 3))
            .addAction(R.drawable.ic_media_close, "Close", close)
            .setStyle(style)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .build()
    }

    private fun action(name: String, code: Int): PendingIntent = PendingIntent.getService(
        this, code, Intent(this, AudiobookPlaybackService::class.java).setAction(name),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )
}
