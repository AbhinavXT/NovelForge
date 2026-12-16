package com.abhinavxt.novelforge.data

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.random.Random

enum class AmbientType { OFF, RAIN, BROWN, PINK }

/** Mutable generator state; one per stream. Samples come out in [-1, 1]. */
class NoiseState(val type: AmbientType, seed: Int = 1) {
    val rng = Random(seed)
    var brown = 0f
    var b0 = 0f; var b1 = 0f; var b2 = 0f; var b3 = 0f; var b4 = 0f; var b5 = 0f; var b6 = 0f
    var rainLp = 0f
    var rainHp = 0f
    var rainPrev = 0f
    var env = 0.7f
    var envTarget = 0.7f
    var envLeft = 0
    var drop = 0f
}

object AmbientNoise {
    const val SAMPLE_RATE = 22050

    fun fill(s: NoiseState, out: FloatArray) {
        when (s.type) {
            AmbientType.BROWN -> for (i in out.indices) out[i] = brown(s)
            AmbientType.PINK -> for (i in out.indices) out[i] = pink(s)
            AmbientType.RAIN -> for (i in out.indices) out[i] = rain(s)
            AmbientType.OFF -> out.fill(0f)
        }
    }

    fun white(s: NoiseState): Float = s.rng.nextFloat() * 2f - 1f

    /** Leaky integrated white noise. */
    fun brown(s: NoiseState): Float {
        s.brown = (s.brown + 0.02f * white(s)) / 1.02f
        return (s.brown * 3.5f).coerceIn(-1f, 1f)
    }

    /** Paul Kellet's economy pink filter. */
    fun pink(s: NoiseState): Float {
        val w = white(s)
        s.b0 = 0.99886f * s.b0 + w * 0.0555179f
        s.b1 = 0.99332f * s.b1 + w * 0.0750759f
        s.b2 = 0.96900f * s.b2 + w * 0.1538520f
        s.b3 = 0.86650f * s.b3 + w * 0.3104856f
        s.b4 = 0.55000f * s.b4 + w * 0.5329522f
        s.b5 = -0.7616f * s.b5 - w * 0.0168980f
        val v = s.b0 + s.b1 + s.b2 + s.b3 + s.b4 + s.b5 + s.b6 + w * 0.5362f
        s.b6 = w * 0.115926f
        return (v * 0.11f).coerceIn(-1f, 1f)
    }

    /** Band-passed noise, slowly wandering level, sparse soft droplets. */
    fun rain(s: NoiseState): Float {
        if (s.envLeft <= 0) {
            s.envTarget = 0.5f + 0.4f * s.rng.nextFloat()
            s.envLeft = SAMPLE_RATE / 2 + s.rng.nextInt(SAMPLE_RATE * 2)
        }
        s.envLeft--
        s.env += (s.envTarget - s.env) * 0.0002f
        val w = white(s)
        s.rainLp += 0.35f * (w - s.rainLp)
        s.rainHp += 0.02f * (s.rainLp - s.rainHp)
        val hiss = (s.rainLp - s.rainHp) * 1.2f
        if (s.rng.nextInt(SAMPLE_RATE / 8) == 0) s.drop = 0.3f + 0.3f * s.rng.nextFloat()
        s.drop *= 0.995f
        val click = s.drop * white(s)
        return (hiss * s.env * 0.6f + click * 0.5f).coerceIn(-1f, 1f)
    }
}

/** Plays synthesised ambient noise on a background thread. Never takes audio focus, so read-aloud is left alone. */
class AmbientSound {
    private var thread: Thread? = null
    @Volatile private var running = false
    @Volatile private var volume = 0.5f
    @Volatile private var track: AudioTrack? = null

    @Synchronized
    fun start(type: AmbientType, volume: Float) {
        stop()
        if (type == AmbientType.OFF) return
        this.volume = volume.coerceIn(0f, 1f)
        running = true
        thread = Thread({ run(type) }, "ambient-sound").also { it.isDaemon = true; it.start() }
    }

    fun setVolume(v: Float) {
        volume = v.coerceIn(0f, 1f)
        track?.setVolume(volume)
    }

    @Synchronized
    fun stop() {
        running = false
        thread?.let { runCatching { it.join(1500) } }
        thread = null
    }

    private fun run(type: AmbientType) {
        val rate = AmbientNoise.SAMPLE_RATE
        val chunk = rate / 10
        val minBuf = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val t = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(rate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(minBuf, chunk * 2 * 2))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        }.getOrNull() ?: run { running = false; return }
        track = t
        val state = NoiseState(type, System.nanoTime().toInt())
        val f = FloatArray(chunk)
        val pcm = ShortArray(chunk)
        val step = 1f / (rate / 2) // 0.5 s ramp
        var gain = 0f
        try {
            t.setVolume(volume)
            t.play()
            while (true) {
                val out = !running
                AmbientNoise.fill(state, f)
                for (i in f.indices) {
                    gain = if (out) maxOf(0f, gain - step) else minOf(1f, gain + step)
                    pcm[i] = (f[i] * gain * 32767f).toInt().toShort()
                }
                t.write(pcm, 0, pcm.size)
                if (out && gain <= 0f) break
            }
        } catch (_: Exception) {
        } finally {
            track = null
            runCatching { t.stop() }
            t.release()
        }
    }
}
