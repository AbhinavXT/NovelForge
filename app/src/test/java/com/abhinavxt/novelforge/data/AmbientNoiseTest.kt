package com.abhinavxt.novelforge.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class AmbientNoiseTest {
    private fun gen(t: AmbientType): FloatArray =
        FloatArray(44100).also { AmbientNoise.fill(NoiseState(t, 7), it) }

    private fun meanDiff(a: FloatArray) = (1 until a.size).sumOf { abs(a[it] - a[it - 1]).toDouble() } / a.size
    private fun meanAbs(a: FloatArray) = a.sumOf { abs(it).toDouble() } / a.size

    @Test fun boundedAndNonSilent() {
        for (t in listOf(AmbientType.RAIN, AmbientType.BROWN, AmbientType.PINK)) {
            val a = gen(t)
            assertTrue("$t bounded", a.all { it in -1f..1f })
            assertTrue("$t audible", meanAbs(a) > 0.01)
        }
    }

    @Test fun brownHasLessHighFrequencyThanWhite() {
        val s = NoiseState(AmbientType.BROWN, 3)
        val white = FloatArray(44100) { AmbientNoise.white(s) }
        assertTrue(meanDiff(gen(AmbientType.BROWN)) < meanDiff(white) * 0.5)
    }

    @Test
    fun writeErrorsStopPlayback() {
        assertTrue(AmbientSound.writeFailed(android.media.AudioTrack.ERROR_DEAD_OBJECT))
        assertTrue(AmbientSound.writeFailed(android.media.AudioTrack.ERROR_INVALID_OPERATION))
        assertTrue(AmbientSound.writeFailed(android.media.AudioTrack.ERROR))
        assertFalse(AmbientSound.writeFailed(0))
        assertFalse(AmbientSound.writeFailed(2205))
    }
}
