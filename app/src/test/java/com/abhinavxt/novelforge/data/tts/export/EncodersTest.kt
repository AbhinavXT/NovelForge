package com.abhinavxt.novelforge.data.tts.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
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
            val ms = s.finish(); s.close()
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
            assertEquals(0L, s.finish()); s.close()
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
}
