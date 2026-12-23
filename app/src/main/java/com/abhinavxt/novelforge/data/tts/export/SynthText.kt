package com.abhinavxt.novelforge.data.tts.export

/** Small pure helpers shared by the export synthesisers. */
internal object SynthText {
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
