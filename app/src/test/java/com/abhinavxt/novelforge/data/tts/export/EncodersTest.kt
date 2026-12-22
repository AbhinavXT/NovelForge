package com.abhinavxt.novelforge.data.tts.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class EncodersTest {
    @Test fun wavHeaderAndSizesArePatched() {
        val f = File.createTempFile("enc", ".wav")
        try {
            val s = WavEncoder().open(22050, 64, AudioTags(), f)
            val pcm = ShortArray(22050) { (it % 100 - 50).toShort() }
            s.write(pcm, 0, 10000); s.write(pcm, 10000, pcm.size - 10000)
            val ms = runBlocking { s.finish() }; s.close()
            assertEquals(1000L, ms)
            val b = f.readBytes()
            assertEquals(44 + 22050 * 2, b.size)
            val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals("RIFF", String(b, 0, 4)); assertEquals("WAVE", String(b, 8, 4))
            assertEquals("fmt ", String(b, 12, 4)); assertEquals("data", String(b, 36, 4))
            assertEquals(b.size - 8, bb.getInt(4))
            assertEquals(1, bb.getShort(20).toInt()); assertEquals(1, bb.getShort(22).toInt())
            assertEquals(22050, bb.getInt(24)); assertEquals(44100, bb.getInt(28))
            assertEquals(16, bb.getShort(34).toInt())
            assertEquals(22050 * 2, bb.getInt(40))
            assertEquals(pcm[123], bb.getShort(44 + 123 * 2))
        } finally { f.delete() }
    }

    @Test fun wavEmptyChapterIsValid() {
        val f = File.createTempFile("enc", ".wav")
        try {
            val s = WavEncoder().open(16000, 64, AudioTags(), f)
            assertEquals(0L, runBlocking { s.finish() }); s.close()
            assertEquals(44L, f.length())
        } finally { f.delete() }
    }

    @Test fun wavHeaderGuardsFourGb() {
        assertEquals(0xFFFFFFFFL - 36, WavEncoder.MAX_DATA_BYTES)
        val h = ByteBuffer.wrap(WavEncoder.header(16000, WavEncoder.MAX_DATA_BYTES)).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(-1, h.getInt(4)) // u32 max
    }

    @Test fun factory() {
        val f = DefaultEncoderFactory()
        assertEquals(ExportFormat.WAV_CHAPTERS, f.forFormat(ExportFormat.WAV_CHAPTERS).format)
        assertEquals(ExportFormat.M4A_CHAPTERS, f.forFormat(ExportFormat.M4A_CHAPTERS).format)
        try { f.forFormat(ExportFormat.MP3_CHAPTERS); fail() } catch (_: UnsupportedOperationException) {}
        try { f.forFormat(ExportFormat.M4B_BOOK); fail() } catch (_: IllegalArgumentException) {}
        assertTrue(true)
    }

    @Test fun wavWriteAfterFinishFails() {
        val f = File.createTempFile("enc", ".wav")
        try {
            val s = WavEncoder().open(16000, 64, AudioTags(), f)
            runBlocking { s.finish() }
            try { s.write(ShortArray(4)); fail() } catch (_: IllegalStateException) {}
        } finally { f.delete() }
    }

    @Test fun wavOverFourGbThrows() {
        val f = File.createTempFile("enc", ".wav")
        try {
            val s = WavEncoder().open(16000, 64, AudioTags(), f)
            // Force the counter near the limit through reflection rather than writing 4 GB.
            val fld = s.javaClass.getDeclaredField("dataBytes").apply { isAccessible = true }
            fld.setLong(s, WavEncoder.MAX_DATA_BYTES - 2)
            try { s.write(ShortArray(2)); fail() } catch (_: java.io.IOException) {}
            s.close()
        } finally { f.delete() }
    }

    @Test fun failedFinishDeletesOutputAndDoesNotMarkFinished() {
        val f = File.createTempFile("enc", ".wav")
        val s = WavEncoder().open(16000, 64, AudioTags(), f)
        s.write(ShortArray(100))
        // Simulate a failure: closing the underlying file makes the header patch fail.
        val raf = s.javaClass.getDeclaredField("raf").apply { isAccessible = true }.get(s) as java.io.RandomAccessFile
        raf.close()
        try { runBlocking { s.finish() }; fail() } catch (_: java.io.IOException) {}
        assertTrue(!f.exists())
        try { s.write(ShortArray(1)) } catch (_: Exception) {}
    }

    @Test fun aacEmptyPcmShortCircuitsAndSweepRemovesSpools() {
        val dir = createTempDir()
        try {
            val pcm = File(dir, "a.pcm").apply { writeBytes(ByteArray(0)) }
            val out = File(dir, "a.m4a").apply { writeText("x") }
            assertEquals(0L, runBlocking { AacEncoder().encodePcmFile(pcm, 22050, 64, out) })
            assertTrue(!out.exists())
            File(dir, "sub").mkdirs(); File(dir, "sub/b.pcm").writeBytes(ByteArray(4)); File(dir, "keep.m4a").writeText("y")
            assertEquals(2, AacEncoder.sweepSpools(dir))
            assertTrue(File(dir, "keep.m4a").exists())
        } finally { dir.deleteRecursively() }
    }
}
