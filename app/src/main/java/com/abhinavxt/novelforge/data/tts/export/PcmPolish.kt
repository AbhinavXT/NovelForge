package com.abhinavxt.novelforge.data.tts.export

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * F1: silence trim + loudness levelling for ONE chapter of mono 16-bit PCM. Pure Kotlin, streaming (bounded memory).
 *
 * Silence trim ([SilenceTrimmer]): audio is cut into 10 ms frames; a frame whose peak is <= [SILENCE_PEAK] (~-50 dBFS)
 * is silent. Frames are kept or dropped whole and every non-silent frame is kept untouched, so speech is never cut.
 * Leading and trailing silence is dropped; an internal silent run longer than `maxInternalSilenceMs` is collapsed to
 * that length, with [PAD_MS] of silence kept before the first and after the last speech. Only <= max silence is ever buffered (it is released when speech follows, discarded at the end).
 *
 * Loudness: two passes over the (trimmed) chapter. Pass 1 measures RMS over non-silent frames and the peak. Gain moves
 * that RMS to [TARGET_RMS_DBFS] (-18 dBFS speech RMS, roughly -19..-16 LUFS for speech; not true ITU-R BS.1770),
 * limited to +-[MAX_GAIN_DB]. With `peakLimiter` the gain is further capped so the peak stays below [PEAK_LIMIT]
 * (-1 dBFS): a single per-chapter gain, no distortion, so quiet-but-peaky chapters end up a little below target
 * rather than clipping. Samples are always clamped to the 16-bit range, so nothing wraps even without the limiter.
 */
object PcmPolish {
    const val SILENCE_PEAK = 100
    /** Head/tail padding kept around speech so chapters do not start or stop abruptly. */
    const val PAD_MS = 80
    /** Below this peak (-40 dBFS) a chapter is treated as near-silent/noise and gets no gain boost. */
    const val MIN_PEAK_FOR_GAIN = 328
    const val FRAME_MS = 10
    const val TARGET_RMS_DBFS = -18.0
    const val MAX_GAIN_DB = 12.0
    const val PEAK_LIMIT = 0.891 // -1 dBFS

    /** Streaming silence trimmer. Feed blocks with [push]; [finish] drops trailing silence. Emits via [sink]. */
    class SilenceTrimmer(
        sampleRate: Int,
        maxInternalSilenceMs: Int,
        private val sink: (ShortArray, Int, Int) -> Unit,
    ) {
        private val frameLen = (sampleRate * FRAME_MS / 1000).coerceAtLeast(1)
        private val maxSilentFrames = (maxInternalSilenceMs / FRAME_MS).coerceAtLeast(0)
        private val frame = ShortArray(frameLen)
        private var fill = 0
        private val padFrames = PAD_MS / FRAME_MS
        private val lead = ArrayDeque<ShortArray>() // last <= padFrames silent frames before the first speech
        private var seenSpeech = false
        private var silentRun = 0
        private val pending = ArrayList<ShortArray>() // silent frames held until speech follows

        fun push(pcm: ShortArray, offset: Int = 0, length: Int = pcm.size - offset) {
            var i = offset
            val end = offset + length
            while (i < end) {
                val n = minOf(frameLen - fill, end - i)
                System.arraycopy(pcm, i, frame, fill, n)
                fill += n; i += n
                if (fill == frameLen) { onFrame(frame, frameLen); fill = 0 }
            }
        }

        /** Handles the final partial frame; held trailing silence is discarded. */
        fun finish() {
            if (fill > 0) { onFrame(frame, fill); fill = 0 }
            if (seenSpeech) for (p in pending.take(padFrames)) sink(p, 0, p.size)
            pending.clear()
        }

        private fun onFrame(f: ShortArray, len: Int) {
            if (isSilent(f, len)) {
                if (!seenSpeech) {
                    lead.addLast(f.copyOf(len))
                    if (lead.size > padFrames) lead.removeFirst()
                    return
                }
                silentRun++
                if (silentRun <= maxSilentFrames) pending.add(f.copyOf(len))
            } else {
                for (p in lead) sink(p, 0, p.size)
                lead.clear()
                for (p in pending) sink(p, 0, p.size)
                pending.clear()
                silentRun = 0
                seenSpeech = true
                sink(f, 0, len)
            }
        }

        private fun isSilent(f: ShortArray, len: Int): Boolean {
            for (k in 0 until len) if (abs(f[k].toInt()) > SILENCE_PEAK) return false
            return true
        }
    }

    /**
     * Loudness statistics of pass 1. [rms] averages only non-silent 10 ms frames (so pauses do not drag the level
     * down); [peak] covers everything.
     */
    class Stats(sampleRate: Int) {
        private val frameLen = (sampleRate * FRAME_MS / 1000).coerceAtLeast(1)
        private var fill = 0
        private var framePeak = 0
        private var frameSq = 0.0
        var peak = 0
            private set
        private var sumSq = 0.0
        private var count = 0L
        private var total = 0L
        /** Total samples seen. */
        val samples: Long get() = total

        fun add(pcm: ShortArray, off: Int, len: Int) {
            for (k in off until off + len) {
                val v = pcm[k].toInt()
                val a = abs(v)
                if (a > peak) peak = a
                if (a > framePeak) framePeak = a
                frameSq += v.toDouble() * v
                if (++fill == frameLen) endFrame()
            }
            total += len
        }

        private fun endFrame() {
            if (framePeak > SILENCE_PEAK) { sumSq += frameSq; count += fill }
            fill = 0; framePeak = 0; frameSq = 0.0
        }

        val rms: Double
            get() {
                var s = sumSq; var c = count
                if (fill > 0 && framePeak > SILENCE_PEAK) { s += frameSq; c += fill }
                return if (c == 0L) 0.0 else sqrt(s / c)
            }
    }

    /** Linear gain for [stats] under [options]; 1.0 when levelling is off or the audio is empty/silent. */
    fun gainFor(stats: Stats, options: PolishOptions): Double {
        if (stats.peak == 0 || stats.rms <= 0.0) return 1.0
        var g = 1.0
        if (options.normalizeLoudness && stats.peak >= MIN_PEAK_FOR_GAIN) {
            val target = 32768.0 * 10.0.pow(TARGET_RMS_DBFS / 20.0)
            val max = 10.0.pow(MAX_GAIN_DB / 20.0)
            g = (target / stats.rms).coerceIn(1.0 / max, max)
        }
        if (options.peakLimiter) g = minOf(g, PEAK_LIMIT * 32768.0 / stats.peak)
        return g
    }

    /** Applies [gain] in place with saturation to the 16-bit range. */
    fun applyGain(pcm: ShortArray, off: Int, len: Int, gain: Double) {
        if (gain == 1.0) return
        for (k in off until off + len) {
            val v = Math.round(pcm[k] * gain).toInt().coerceIn(-32768, 32767)
            pcm[k] = v.toShort()
        }
    }

    /** In-memory convenience (tests, short audio): trim + level a whole chapter. */
    fun process(pcm: ShortArray, sampleRate: Int, options: PolishOptions): ShortArray {
        val out = ArrayList<ShortArray>()
        fun trimmed(sink: (ShortArray, Int, Int) -> Unit) {
            if (options.trimSilence) {
                val t = SilenceTrimmer(sampleRate, options.maxInternalSilenceMs, sink)
                t.push(pcm); t.finish()
            } else sink(pcm, 0, pcm.size)
        }
        val stats = Stats(sampleRate)
        trimmed { b, o, l -> stats.add(b, o, l) }
        val gain = gainFor(stats, options)
        trimmed { b, o, l -> val c = b.copyOfRange(o, o + l); applyGain(c, 0, c.size, gain); out.add(c) }
        val res = ShortArray(out.sumOf { it.size })
        var p = 0
        for (c in out) { System.arraycopy(c, 0, res, p, c.size); p += c.size }
        return res
    }

    /**
     * Streaming two-pass polish of raw little-endian 16-bit mono PCM [src] into [dst]. Returns samples written.
     * No-op copy when [options] enable nothing.
     */
    fun processFile(src: File, dst: File, sampleRate: Int, options: PolishOptions): Long {
        val buf = ByteArray(16384)
        fun forEachBlock(use: (ShortArray, Int) -> Unit) {
            BufferedInputStream(src.inputStream(), 65536).use { ins ->
                val shorts = ShortArray(buf.size / 2)
                var carry = -1
                while (true) {
                    val n = ins.read(buf)
                    if (n < 0) break
                    var s = 0; var i = 0
                    if (carry >= 0 && n > 0) { shorts[s++] = ((buf[0].toInt() shl 8) or carry).toShort(); i = 1; carry = -1 }
                    while (i + 1 < n) { shorts[s++] = ((buf[i + 1].toInt() shl 8) or (buf[i].toInt() and 0xFF)).toShort(); i += 2 }
                    if (i < n) carry = buf[i].toInt() and 0xFF
                    if (s > 0) use(shorts, s)
                }
            }
        }
        fun trimmed(sink: (ShortArray, Int, Int) -> Unit) {
            if (options.trimSilence) {
                val t = SilenceTrimmer(sampleRate, options.maxInternalSilenceMs, sink)
                forEachBlock { b, n -> t.push(b, 0, n) }
                t.finish()
            } else forEachBlock { b, n -> sink(b, 0, n) }
        }
        val stats = Stats(sampleRate)
        if (options.normalizeLoudness || options.peakLimiter) trimmed { b, o, l -> stats.add(b, o, l) }
        val gain = if (stats.samples > 0) gainFor(stats, options) else 1.0
        var written = 0L
        BufferedOutputStream(dst.outputStream(), 65536).use { out ->
            val ob = ByteArray(2048 * 2)
            trimmed { b, o, l ->
                val c = b.copyOfRange(o, o + l)
                applyGain(c, 0, l, gain)
                var k = 0
                while (k < l) {
                    val m = minOf(2048, l - k)
                    for (j in 0 until m) { val v = c[k + j].toInt(); ob[2 * j] = v.toByte(); ob[2 * j + 1] = (v shr 8).toByte() }
                    out.write(ob, 0, m * 2)
                    k += m
                }
                written += l
            }
        }
        return written
    }
}
