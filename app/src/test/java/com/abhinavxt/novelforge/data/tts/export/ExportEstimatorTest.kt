package com.abhinavxt.novelforge.data.tts.export

import org.junit.Assert.*
import org.junit.Test

class ExportEstimatorTest {
    private fun spec(format: ExportFormat = ExportFormat.M4B_BOOK, kbps: Int = 64, speed: Float = 1f, engine: ExportEngine = ExportEngine.SHERPA) =
        ExportSpec(voice = VoiceSpec(engine = engine, speed = speed), format = format, bitrateKbps = kbps)

    @Test fun emptyIsZero() = assertEquals(ExportEstimate(0, 0, 0), ExportEstimator.estimate(0, 5, spec()))

    @Test fun durationFromCharsAndSpeed() {
        val one = ExportEstimator.estimate(150_000, 1, spec(), MeasuredRates(charsPerAudioSec = 15.0))
        assertEquals(10_001L, one.audioSeconds)
        val fast = ExportEstimator.estimate(150_000, 1, spec(speed = 2f), MeasuredRates(charsPerAudioSec = 15.0))
        assertEquals(5_001L, fast.audioSeconds)
    }

    @Test fun sizePerFormatAndBitrate() {
        val m = MeasuredRates(charsPerAudioSec = 10.0)
        val a64 = ExportEstimator.estimate(36_000, 1, spec(kbps = 64), m) // 3600 s
        val a128 = ExportEstimator.estimate(36_000, 1, spec(kbps = 128), m)
        assertEquals(a64.bytes * 2.0, a128.bytes.toDouble(), 2.0)
        assertEquals(3600.5 * 8000 * 1.02, a64.bytes.toDouble(), 10.0)
        val wav = ExportEstimator.estimate(36_000, 1, spec(ExportFormat.WAV_CHAPTERS), m)
        assertEquals(3600.5 * 22050 * 2 + 44, wav.bytes.toDouble(), 10.0)
        assertTrue(wav.bytes > a128.bytes * 2)
    }

    @Test fun timeFromMeasuredRtfOrEngineDefault() {
        val m = ExportEstimator.estimate(36_000, 1, spec(), MeasuredRates(10.0, 0.5))
        assertEquals(3600.5 * 0.5 * ExportEstimator.ENCODE_OVERHEAD, m.makeSeconds.toDouble(), 1.0)
        val sherpa = ExportEstimator.estimate(36_000, 1, spec(), MeasuredRates(10.0))
        val system = ExportEstimator.estimate(36_000, 1, spec(engine = ExportEngine.SYSTEM), MeasuredRates(10.0))
        assertTrue(system.makeSeconds > sherpa.makeSeconds)
    }

    @Test fun chapterGapsAdd() {
        val a = ExportEstimator.estimate(15_000, 1, spec(), MeasuredRates(15.0))
        val b = ExportEstimator.estimate(15_000, 100, spec(), MeasuredRates(15.0))
        assertEquals(1001L, a.audioSeconds)
        assertEquals(1050L, b.audioSeconds)
    }

    @Test fun remaining() {
        assertNull(ExportEstimator.remainingSeconds(100, 0, 0))
        assertEquals(50L, ExportEstimator.remainingSeconds(1000, 2000, 100_000))
        assertEquals(0L, ExportEstimator.remainingSeconds(-5, 10, 1000))
    }
}
