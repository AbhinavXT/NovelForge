package com.abhinavxt.novelforge.ui.components

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.abhinavxt.novelforge.data.tts.export.SynthFactory
import com.abhinavxt.novelforge.data.tts.export.VoiceSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Speaks a short sample with the export's own synthesiser (never the reader's engine), so the preview is exactly the
 * voice the export will use. Runs off the main thread; cancelling the calling coroutine, or [stop], ends it at once.
 */
class VoicePreviewPlayer(private val synths: SynthFactory, private val maxSeconds: Int = 10) {
    @Volatile private var track: AudioTrack? = null

    suspend fun play(voice: VoiceSpec, text: String) = withContext(Dispatchers.IO) {
        val synth = synths.open(voice.copy(castKey = null, castJson = null))
        try {
            val rate = synth.sampleRate
            val pcm = synth.synthesize(text.take(MAX_CHARS)).let { it.copyOf(minOf(it.size, rate * maxSeconds)) }
            if (pcm.isEmpty()) return@withContext
            ensureActive()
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
                t.play()
                var off = 0
                while (off < pcm.size) {
                    ensureActive()
                    val n = t.write(pcm, off, minOf(4096, pcm.size - off))
                    if (n <= 0) break
                    off += n
                }
                // Let the buffered tail finish, bounded by its own length.
                withTimeoutOrNull(pcm.size * 1000L / rate + 1500) {
                    while (t.playbackHeadPosition < pcm.size) { ensureActive(); delay(40) }
                }
            } finally {
                track = null
                runCatching { t.stop() }
                t.release()
            }
        } finally {
            withContext(NonCancellable) { synth.close() }
        }
    }

    /** Silences the sample immediately (also unblocks a pending write). */
    fun stop() {
        track?.let { runCatching { it.pause(); it.flush() } }
    }

    private companion object { const val MAX_CHARS = 400 }
}
