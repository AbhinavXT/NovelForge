package com.abhinavxt.novelforge.data.audiobook

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.tts.M4BAudiobookBuilder
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class Mp4ChaptersTest {

    private class MemChannel(private val data: ByteArray) : SeekableByteChannel {
        private var p = 0L
        override fun read(dst: ByteBuffer): Int {
            if (p >= data.size) return -1
            val n = minOf(dst.remaining(), (data.size - p).toInt())
            dst.put(data, p.toInt(), n); p += n; return n
        }
        override fun write(src: ByteBuffer): Int = throw UnsupportedOperationException()
        override fun position() = p
        override fun position(newPosition: Long): SeekableByteChannel { p = newPosition; return this }
        override fun size() = data.size.toLong()
        override fun truncate(size: Long): SeekableByteChannel = throw UnsupportedOperationException()
        override fun isOpen() = true
        override fun close() {}
    }

    private fun box(type: String, body: ByteArray, big: Boolean = false, zero: Boolean = false): ByteArray {
        val head = when {
            big -> ByteBuffer.allocate(16).putInt(1).put(type.toByteArray()).putLong(16L + body.size)
            zero -> ByteBuffer.allocate(8).putInt(0).put(type.toByteArray())
            else -> ByteBuffer.allocate(8).putInt(8 + body.size).put(type.toByteArray())
        }
        return head.array() + body
    }

    private fun chplV1(): ByteArray {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val marks = listOf(
            M4BAudiobookBuilder.ChapterMark("Intro", 0L),
            M4BAudiobookBuilder.ChapterMark("Chapter é 2", 61_500_000L),
            M4BAudiobookBuilder.ChapterMark("End", 3_600_000_000L),
        )
        return M4BAudiobookBuilder(ctx).buildChplAtom(marks)
    }

    private val ftyp get() = box("ftyp", "M4B ".toByteArray() + ByteArray(4))
    private val expected = listOf(
        ChapterMark(0, "Intro"), ChapterMark(61_500, "Chapter é 2"), ChapterMark(3_600_000, "End"),
    )

    @Test fun roundTripFromBuilder() {
        val file = ftyp + box("moov", box("mvhd", ByteArray(8)) + box("udta", chplV1())) + box("mdat", ByteArray(5))
        assertEquals(expected, Mp4Chapters.read(MemChannel(file)))
    }

    @Test fun sixtyFourBitSizesAndSizeZero() {
        val big = ftyp + box("moov", box("udta", chplV1(), big = true), big = true)
        assertEquals(expected, Mp4Chapters.read(MemChannel(big)))
        val zero = ftyp + box("moov", box("udta", chplV1()), zero = true)
        assertEquals(expected, Mp4Chapters.read(MemChannel(zero)))
    }

    @Test fun version0HasNoReservedByte() {
        val body = ByteBuffer.allocate(4 + 4 + 8 + 1 + 1).put(0).put(ByteArray(3)).putInt(1)
            .putLong(20_000_000L).put(1).put("A".toByteArray()).array()
        val file = ftyp + box("moov", box("udta", box("chpl", body)))
        assertEquals(listOf(ChapterMark(2000, "A")), Mp4Chapters.read(MemChannel(file)))
    }

    @Test fun truncatedAndGarbageReturnEmpty() {
        val file = ftyp + box("moov", box("udta", chplV1()))
        for (n in 0 until file.size) {
            Mp4Chapters.read(MemChannel(file.copyOf(n))) // must not throw
        }
        assertEquals(emptyList<ChapterMark>(), Mp4Chapters.read(MemChannel(file.copyOf(file.size - 4))))
        assertEquals(emptyList<ChapterMark>(), Mp4Chapters.read(MemChannel(ByteArray(0))))
        val rnd = java.util.Random(1)
        repeat(200) {
            val g = ByteArray(rnd.nextInt(200)).also(rnd::nextBytes)
            assertEquals(emptyList<ChapterMark>(), Mp4Chapters.read(MemChannel(g)))
        }
        val bad = ByteBuffer.allocate(8).putInt(0x7FFFFFFF).put("moov".toByteArray()).array()
        assertEquals(emptyList<ChapterMark>(), Mp4Chapters.read(MemChannel(bad)))
    }

    private fun i32(vararg v: Int) = ByteBuffer.allocate(4 * v.size).also { b -> v.forEach(b::putInt) }.array()
    private fun full(type: String, vararg v: Int) = box(type, i32(*v))

    private fun sample(t: String) = t.toByteArray().let { ByteBuffer.allocate(2 + it.size).putShort(it.size.toShort()).put(it).array() }

    /** ftyp + mdat(3 text samples) + moov(audio trak with tref/chap -> track 2, text trak 2). */
    private fun qtFile(wide: Boolean = false, withChpl: Boolean = false): ByteArray {
        val samples = listOf(sample("One"), sample("Tw\u00f3"), sample("Three"))
        val head = ftyp
        val dataStart = head.size + 8L
        val offs = samples.runningFold(dataStart) { a, x -> a + x.size }.take(2) // chunk1: 2 samples, chunk2: 1
        val offs2 = listOf(offs[0], offs[0] + samples[0].size + samples[1].size)
        val stco = if (wide) box("co64", i32(0, 2) + offs2.flatMap { listOf(0, it.toInt()) }.let { i32(*it.toIntArray()) })
        else full("stco", 0, 2, offs2[0].toInt(), offs2[1].toInt())
        val stbl = box("stbl",
            full("stts", 0, 2, 1, 1000, 2, 500) + // 1 sample of 1000, 2 of 500 (timescale 1000)
                full("stsc", 0, 1, 1, 2, 1) + stco +
                full("stsz", 0, 0, 3, samples[0].size, samples[1].size, samples[2].size))
        val text = box("trak", box("tkhd", i32(0, 0, 0, 2)) +
            box("mdia", box("mdhd", i32(0, 0, 0, 1000, 0)) + box("minf", stbl)))
        val audio = box("trak", box("tkhd", i32(0, 0, 0, 1)) + box("tref", box("chap", i32(2))))
        val udta = if (withChpl) box("udta", chplV1()) else ByteArray(0)
        return head + box("mdat", samples.reduce { a, b -> a + b }) + box("moov", audio + text + udta)
    }

    private val qtExpected = listOf(ChapterMark(0, "One"), ChapterMark(1000, "Tw\u00f3"), ChapterMark(1500, "Three"))

    @Test fun quickTimeChapterTrack() {
        assertEquals(qtExpected, Mp4Chapters.read(MemChannel(qtFile())))
        assertEquals(qtExpected, Mp4Chapters.read(MemChannel(qtFile(wide = true))))
    }

    @Test fun chplWinsOverChapterTrack() {
        assertEquals(expected, Mp4Chapters.read(MemChannel(qtFile(withChpl = true))))
    }

    @Test fun truncatedChapterTrackNeverThrows() {
        val file = qtFile()
        for (n in 0 until file.size) Mp4Chapters.read(MemChannel(file.copyOf(n)))
        // huge sample count must be rejected, not allocated
        val bad = qtFile()
        val at = String(bad, Charsets.ISO_8859_1).indexOf("stsz") + 4 + 8
        ByteBuffer.wrap(bad).putInt(at, 0x7FFFFFFF)
        assertEquals(emptyList<ChapterMark>(), Mp4Chapters.read(MemChannel(bad)))
    }

    private fun fixture(name: String) =
        java.nio.channels.FileChannel.open(
            java.nio.file.Paths.get(javaClass.getResource("/audiobook/$name")!!.toURI()),
        )

    // Files made with ffmpeg: 3 s silent AAC, chapters One/Two/Three at 0/1000/2000 ms.
    private val ffmpegExpected = listOf(ChapterMark(0, "One"), ChapterMark(1000, "Two"), ChapterMark(2000, "Three"))

    @Test fun ffmpegChplAndTrack() {
        fixture("ffmpeg_chpl_and_track.m4b").use { assertEquals(ffmpegExpected, Mp4Chapters.read(it)) }
    }

    @Test fun ffmpegTrackOnly() {
        fixture("ffmpeg_track_only.m4b").use { assertEquals(ffmpegExpected, Mp4Chapters.read(it)) }
    }
}
