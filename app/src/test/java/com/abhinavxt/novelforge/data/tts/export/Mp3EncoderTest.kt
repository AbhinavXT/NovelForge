package com.abhinavxt.novelforge.data.tts.export

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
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

    @Test fun encodesToolValidFramesWithTag() {
        val f = File.createTempFile("mp3", ".mp3")
        try {
            val rate = 22050
            val tags = AudioTags(title = "Chapter 1", album = "Book", artist = "Author", narrator = "Voice", trackNumber = 3,
                coverJpeg = byteArrayOf(1, 2, 3, 4))
            val s = Mp3Encoder().open(rate, 64, tags, f)
            val pcm = tone(rate, 5)
            s.write(pcm, 0, 10001); s.write(pcm, 10001, pcm.size - 10001)
            val ms = runBlocking { s.finish() }; s.close()
            assertEquals(5000L, ms)
            val b = f.readBytes()
            assertEquals("ID3", String(b, 0, 3)); assertEquals(4, b[3].toInt())
            val tagLen = 10 + syncsafe(b, 6)
            val text = String(b, 0, tagLen, Charsets.ISO_8859_1)
            assertTrue(text.contains("TIT2") && text.contains("Chapter 1") && text.contains("TRCK") && text.contains("APIC"))
            // walk frames: 12-bit sync 0xFFF, MPEG-2 L3 (version bits 10, layer 01), 64 kbps, 22050 Hz, mono
            var pos = tagLen; var frames = 0
            while (pos + 4 <= b.size) {
                val h = ((b[pos].toInt() and 0xFF) shl 24) or ((b[pos + 1].toInt() and 0xFF) shl 16) or
                    ((b[pos + 2].toInt() and 0xFF) shl 8) or (b[pos + 3].toInt() and 0xFF)
                assertEquals("sync at $pos", 0xFFF, h ushr 20)
                assertEquals("MPEG-2", 2, (h shr 19) and 3); assertEquals("Layer III", 1, (h shr 17) and 3)
                assertEquals(64, bitrates[(h shr 12) and 0xF]); assertEquals(rate, rates[(h shr 10) and 3])
                assertEquals("mono", 3, (h shr 6) and 3)
                val pad = (h shr 9) and 1
                pos += 144 * 64000 / 2 / rate + pad; frames++ // MPEG-2 L3: 72 * br / rate
            }
            assertEquals(b.size, pos)
            val seconds = frames * 576.0 / rate
            assertEquals(5.0, seconds, 5.0 * 0.02 + 0.05) // within 2% (+ encoder delay/flush frame)
        } finally { f.delete() }
    }

    @Test fun cancelledFinishLeavesNoFile() {
        val f = File.createTempFile("mp3", ".mp3")
        val s = Mp3Encoder().open(22050, 64, AudioTags(), f)
        s.write(tone(22050, 1))
        runBlocking {
            val job = async(start = CoroutineStart.LAZY) { s.finish() }
            job.cancel()
            try { job.await(); fail() } catch (_: kotlinx.coroutines.CancellationException) {}
        }
        s.close()
        assertFalse(f.exists())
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
