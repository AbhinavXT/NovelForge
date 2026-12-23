package com.abhinavxt.novelforge.data.tts.export

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.sin

class Mp3EncoderTest {
    private val bitrates = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160, 0) // MPEG-2 L3
    private val rates = intArrayOf(22050, 24000, 16000, 0)

    private fun tone(rate: Int, seconds: Int) =
        ShortArray(rate * seconds) { (sin(2 * PI * 440 * it / rate) * 12000).toInt().toShort() }

    private fun syncsafe(b: ByteArray, o: Int) =
        (b[o].toInt() shl 21) or (b[o + 1].toInt() shl 14) or (b[o + 2].toInt() shl 7) or b[o + 3].toInt()

    private fun checkEncoding(rate: Int, kbps: Int) {
        val f = File.createTempFile("mp3", ".mp3")
        try {
            val tags = AudioTags(title = "Chapter 1", album = "Book", artist = "Author", narrator = "Voice", trackNumber = 3,
                coverJpeg = byteArrayOf(1, 2, 3, 4))
            val s = Mp3Encoder().open(rate, kbps, tags, f)
            val pcm = tone(rate, 5)
            s.write(pcm, 0, 10001); s.write(pcm, 10001, pcm.size - 10001)
            val ms = runBlocking { s.finish() }; s.close()
            assertEquals(5000L, ms)
            val b = f.readBytes()
            assertEquals("ID3", String(b, 0, 3)); assertEquals(4, b[3].toInt())
            val tagLen = 10 + syncsafe(b, 6)
            val text = String(b, 0, tagLen, Charsets.ISO_8859_1)
            assertTrue(text.contains("TIT2") && text.contains("Chapter 1") && text.contains("TRCK") && text.contains("APIC"))
            var pos = tagLen; var frames = 0
            while (pos + 4 <= b.size) {
                val h = ((b[pos].toInt() and 0xFF) shl 24) or ((b[pos + 1].toInt() and 0xFF) shl 16) or
                    ((b[pos + 2].toInt() and 0xFF) shl 8) or (b[pos + 3].toInt() and 0xFF)
                assertEquals("sync at $pos", 0xFFF, h ushr 20)
                assertEquals("MPEG-2", 2, (h shr 19) and 3); assertEquals("Layer III", 1, (h shr 17) and 3)
                assertEquals(kbps, bitrates[(h shr 12) and 0xF]); assertEquals(rate, rates[(h shr 10) and 3])
                assertEquals("mono", 3, (h shr 6) and 3)
                if (frames == 0) assertTrue("Info header in first frame", String(b, pos, 60, Charsets.ISO_8859_1).contains("Info"))
                pos += 72 * kbps * 1000 / rate + ((h shr 9) and 1) // MPEG-2 L3 frame length
                frames++
            }
            assertEquals(b.size, pos)
            val seconds = (frames - 1) * 576.0 / rate // minus the Info frame
            assertEquals(5.0, seconds, 5.0 * 0.02 + 0.05)
        } finally { f.delete() }
    }

    @Test fun encodesValidFramesAt22050() = checkEncoding(22050, 64)
    @Test fun encodesValidFramesAt16000() = checkEncoding(16000, 64)
    @Test fun encodesValidFramesAt24000() = checkEncoding(24000, 64)
    @Test fun encodesValidFramesAt128kbps() = checkEncoding(24000, 128)

    @Test fun finishInCancelledContextLeavesNoFile() {
        val f = File.createTempFile("mp3", ".mp3")
        val s = Mp3Encoder().open(22050, 64, AudioTags(), f)
        s.write(tone(22050, 1))
        runBlocking {
            try {
                coroutineScope { currentCoroutineContext().job.cancel(); s.finish() } // cancelled while inside finish()
                fail()
            } catch (_: kotlinx.coroutines.CancellationException) {}
        }
        assertFalse(f.exists())
        try { runBlocking { s.finish() }; fail() } catch (_: IllegalStateException) {}
    }

    @Test fun interruptedWriteDeletesFileKeepsFlagAndFinishFailsClearly() {
        val f = File.createTempFile("mp3", ".mp3")
        val s = Mp3Encoder().open(22050, 64, AudioTags(), f)
        Thread.currentThread().interrupt()
        try {
            s.write(tone(22050, 1)); fail()
        } catch (_: InterruptedException) {
            assertTrue(Thread.interrupted()) // flag was restored; clear it
        }
        assertFalse(f.exists())
        try { runBlocking { s.finish() }; fail() } catch (_: IllegalStateException) {}
    }

    @Test fun closeBeforeFinishDeletesPartialFile() {
        val f = File.createTempFile("mp3", ".mp3")
        val s = Mp3Encoder().open(22050, 64, AudioTags(), f)
        s.write(tone(22050, 1))
        s.close()
        assertFalse(f.exists())
    }

    @Test fun finishedFileSurvivesClose() {
        val f = File.createTempFile("mp3", ".mp3")
        try {
            val s = Mp3Encoder().open(16000, 64, AudioTags(), f)
            s.write(tone(16000, 1))
            runBlocking { s.finish() }; s.close()
            assertTrue(f.length() > 1000)
        } finally { f.delete() }
    }
}
