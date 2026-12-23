package com.abhinavxt.novelforge.data.tts.export

/** Small pure helpers shared by the export synthesisers. */
internal object SynthText {
    private const val TAPS = 63

    /**
     * [samples] from [from] Hz to [to] Hz. Downsampling is low-passed first (windowed-sinc, cutoff 0.45 x [to]) so
     * content above the new Nyquist does not alias into the speech band; upsampling is plain linear interpolation.
     */
    fun resample(samples: FloatArray, from: Int, to: Int): FloatArray {
        if (from == to || from <= 0 || to <= 0 || samples.isEmpty()) return samples
        val src = if (to < from) lowPass(samples, 0.45 * to / from) else samples
        return com.abhinavxt.novelforge.data.tts.Resample.linear(src, from, to)
    }

    /** FIR low-pass; [cutoff] is a fraction of the sample rate (0..0.5). */
    internal fun lowPass(x: FloatArray, cutoff: Double): FloatArray {
        val half = TAPS / 2
        val h = DoubleArray(TAPS) { k ->
            val n = k - half
            val sinc = if (n == 0) 2 * cutoff else Math.sin(2 * Math.PI * cutoff * n) / (Math.PI * n)
            sinc * (0.54 - 0.46 * Math.cos(2 * Math.PI * k / (TAPS - 1)))
        }
        val sum = h.sum()
        for (k in h.indices) h[k] /= sum
        return FloatArray(x.size) { i ->
            var acc = 0.0
            for (k in 0 until TAPS) {
                val j = i + k - half
                if (j in x.indices) acc += h[k] * x[j]
            }
            acc.toFloat()
        }
    }

    private val GAP = Regex("(?<=[.!?。！？])\\s+")

    /** Sentences of one paragraph (trimmed, non-blank). */
    fun sentences(text: String): List<String> = text.trim().split(GAP).map { it.trim() }.filter { it.isNotEmpty() }

    fun silence(ms: Int, rate: Int): Int = if (ms <= 0) 0 else (rate.toLong() * ms / 1000).toInt()

    fun toShorts(f: FloatArray): ShortArray = ShortArray(f.size) { i ->
        val v = (f[i] * 32767f).toInt()
        (if (v > 32767) 32767 else if (v < -32768) -32768 else v).toShort()
    }
}

internal class PcmBuilder {
    private var buf = ShortArray(16384)
    var size = 0
        private set

    private fun ensure(extra: Int) {
        if (size + extra > buf.size) buf = buf.copyOf(maxOf(buf.size * 2, size + extra))
    }

    fun add(p: ShortArray) { ensure(p.size); p.copyInto(buf, size); size += p.size }
    fun addSilence(n: Int) { ensure(n); java.util.Arrays.fill(buf, size, size + n, 0); size += n }
    fun toArray(): ShortArray = buf.copyOf(size)
}
