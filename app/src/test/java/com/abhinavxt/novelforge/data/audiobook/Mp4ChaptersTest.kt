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
}
