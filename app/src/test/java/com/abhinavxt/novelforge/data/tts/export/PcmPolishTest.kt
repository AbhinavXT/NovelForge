package com.abhinavxt.novelforge.data.tts.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class PcmPolishTest {
    private val rate = 16000

    private fun tone(ms: Int, amp: Int, freq: Double = 220.0) =
        ShortArray(rate * ms / 1000) { (amp * sin(2 * PI * freq * it / rate)).toInt().toShort() }

    private fun silence(ms: Int) = ShortArray(rate * ms / 1000)
    private fun cat(vararg a: ShortArray) = a.fold(ShortArray(0)) { x, y -> x + y }
    private fun nonSilent(a: ShortArray) = a.filter { abs(it.toInt()) > PcmPolish.SILENCE_PEAK }

    @Test fun trimDropsEdgesAndCollapsesInternal() {
        val speech1 = tone(300, 8000); val speech2 = tone(300, 8000)
        val input = cat(silence(700), speech1, silence(4000), speech2, silence(900))
        val out = PcmPolish.process(input, rate, PolishOptions(trimSilence = true, maxInternalSilenceMs = 1500))
        // 300 + 1500 + 300 ms (frame-aligned) and nothing at the edges
        assertEquals(rate * 2100 / 1000, out.size)
        assertEquals(nonSilent(input).size, nonSilent(out).size)
        assertTrue(abs(out.first().toInt()) <= 8000)
    }

    @Test fun trimKeepsShortSilenceAndAllSpeech() {
        val input = cat(tone(200, 5000), silence(400), tone(200, 5000))
        val out = PcmPolish.process(input, rate, PolishOptions(trimSilence = true))
        assertTrue(out.contentEquals(input))
    }

    @Test fun trimIsChunkIndependent() {
        val input = cat(silence(300), tone(250, 6000), silence(2500), tone(130, 6000), silence(200))
        val whole = PcmPolish.process(input, rate, PolishOptions(trimSilence = true))
        val got = ArrayList<Short>()
        val t = PcmPolish.SilenceTrimmer(rate, 1500) { b, o, l -> for (i in o until o + l) got.add(b[i]) }
        var p = 0
        while (p < input.size) { val n = minOf(137, input.size - p); t.push(input, p, n); p += n }
        t.finish()
        assertTrue(got.toShortArray().contentEquals(whole))
    }

    @Test fun allSilenceYieldsEmpty() {
        assertEquals(0, PcmPolish.process(silence(2000), rate, PolishOptions(trimSilence = true, normalizeLoudness = true)).size)
    }

    @Test fun normalizeMovesRmsTowardTarget() {
        val quiet = tone(1000, 3000)
        val out = PcmPolish.process(quiet, rate, PolishOptions(normalizeLoudness = true))
        val s = PcmPolish.Stats().also { it.add(out, 0, out.size) }
        val dbfs = 20 * kotlin.math.log10(s.rms / 32768.0)
        assertEquals(PcmPolish.TARGET_RMS_DBFS, dbfs, 0.5)
    }

    @Test fun limiterNeverExceedsPeakLimit() {
        val peaky = cat(tone(500, 30000), tone(500, 500))
        val out = PcmPolish.process(peaky, rate, PolishOptions(normalizeLoudness = true, peakLimiter = true))
        assertTrue(out.maxOf { abs(it.toInt()) } <= (PcmPolish.PEAK_LIMIT * 32768).toInt() + 1)
        // Without a limiter, loud input is saturated rather than wrapped.
        val loud = tone(500, 32000)
        val hot = PcmPolish.process(cat(loud, tone(500, 100)), rate, PolishOptions(normalizeLoudness = true))
        assertTrue(hot.all { it in Short.MIN_VALUE..Short.MAX_VALUE })
    }

    @Test fun disabledOptionsAreIdentity() {
        val input = cat(silence(500), tone(300, 4000), silence(500))
        assertTrue(PcmPolish.process(input, rate, PolishOptions()).contentEquals(input))
    }

    @Test fun fileProcessingMatchesInMemory() {
        val input = cat(silence(500), tone(400, 3000), silence(3000), tone(400, 3000), silence(500))
        val opts = PolishOptions(trimSilence = true, normalizeLoudness = true, peakLimiter = true)
        val src = File.createTempFile("pcm", ".raw"); val dst = File.createTempFile("pcm", ".out")
        try {
            val bytes = ByteArray(input.size * 2) { i -> val v = input[i / 2].toInt(); (if (i % 2 == 0) v else v shr 8).toByte() }
            src.writeBytes(bytes)
            val n = PcmPolish.processFile(src, dst, rate, opts)
            val expect = PcmPolish.process(input, rate, opts)
            assertEquals(expect.size.toLong(), n)
            assertEquals(expect.size * 2L, dst.length())
            val b = dst.readBytes()
            val got = ShortArray(expect.size) { ((b[2 * it + 1].toInt() shl 8) or (b[2 * it].toInt() and 0xFF)).toShort() }
            assertTrue(got.contentEquals(expect))
        } finally { src.delete(); dst.delete() }
    }
}
