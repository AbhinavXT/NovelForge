package com.abhinavxt.novelforge.ui.components

import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import com.abhinavxt.novelforge.data.tts.export.SynthFactory
import com.abhinavxt.novelforge.data.tts.export.SynthText
import com.abhinavxt.novelforge.data.tts.export.VoiceSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Speaks a short sample with the export's own synthesiser (never the reader's engine), so the preview is exactly the
 * voice the export will use. Runs on IO; text is synthesised sentence by sentence with a cancellation check between
 * pieces, so cancelling the caller (or [stop]) ends it quickly, and the model is always released before [play] returns
 * or throws. Holds transient audio focus while playing and stops when another app takes it.
 */
class VoicePreviewPlayer(
    private val synths: SynthFactory,
    private val audioManager: AudioManager? = null,
    private val maxSeconds: Int = 10,
) {
    @Volatile private var track: AudioTrack? = null
    @Volatile private var focusLost = false
    private var focusRequest: AudioFocusRequest? = null

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
            focusLost = true
            stop()
        }
    }

    suspend fun play(voice: VoiceSpec, text: String) = withContext(Dispatchers.IO) {
        focusLost = false
        val synth = synths.open(voice.copy(castKey = null, castJson = null))
        try {
            ensureActive()
            val rate = synth.sampleRate
            val limit = rate * maxSeconds
            val pcm = ShortArray(limit)
            var n = 0
            for (piece in SynthText.sentences(text.take(MAX_CHARS))) {
                ensureActive()
                val part = synth.synthesize(piece)
                val take = minOf(part.size, limit - n)
                System.arraycopy(part, 0, pcm, n, take)
                n += take
                if (n >= limit) break
            }
            if (n == 0) return@withContext
            ensureActive()
            if (!requestFocus()) return@withContext
            try {
                playPcm(pcm, n, rate)
            } finally {
                abandonFocus()
            }
        } finally {
            withContext(NonCancellable) { synth.close() }
        }
    }

    private suspend fun playPcm(pcm: ShortArray, n: Int, rate: Int) {
        val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val t = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
            )
            .setAudioFormat(
                AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
            )
            .setBufferSizeInBytes(maxOf(min, 16384))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        track = t
        try {
            if (focusLost) return
            t.play()
            var off = 0
            while (off < n && !focusLost) {
                currentCoroutineContext().ensureActive()
                val w = t.write(pcm, off, minOf(4096, n - off))
                if (w <= 0) break
                off += w
            }
            // Let the buffered tail finish, bounded by its own length.
            withTimeoutOrNull(n * 1000L / rate + 1500) {
                while (!focusLost && t.playbackHeadPosition < n) { currentCoroutineContext().ensureActive(); delay(40) }
            }
        } finally {
            track = null
            runCatching { t.stop() }
            t.release()
        }
    }

    @Suppress("DEPRECATION")
    private fun requestFocus(): Boolean {
        val am = audioManager ?: return true
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
                )
                .setOnAudioFocusChangeListener(focusListener).build()
            focusRequest = req
            am.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        } else {
            am.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT) ==
                AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }
    }

    @Suppress("DEPRECATION")
    private fun abandonFocus() {
        val am = audioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) focusRequest?.let { am.abandonAudioFocusRequest(it) }
        else am.abandonAudioFocus(focusListener)
        focusRequest = null
    }

    /**
     * Silences the sample at once; also safe before the track exists (the caller's cancellation ends the synthesis
     * loop at its next piece).
     */
    fun stop() {
        track?.let { runCatching { it.pause(); it.flush() } }
    }

    private companion object { const val MAX_CHARS = 400 }
}
