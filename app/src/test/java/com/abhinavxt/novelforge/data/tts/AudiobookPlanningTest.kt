package com.abhinavxt.novelforge.data.tts

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AudiobookPlanningTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun le(b: ByteBuffer) = b.order(ByteOrder.LITTLE_ENDIAN)

    private fun wav(extraChunk: Int = 0, dataBytes: Int = 8): ByteArray {
        val fmt = le(ByteBuffer.allocate(24)).apply {
            put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(1); putInt(22050); putInt(44100); putShort(2); putShort(16)
        }.array()
        val extra = if (extraChunk > 0) le(ByteBuffer.allocate(8 + extraChunk)).apply {
            put("LIST".toByteArray()); putInt(extraChunk)
        }.array() else ByteArray(0)
        val data = le(ByteBuffer.allocate(8 + dataBytes)).apply {
            put("data".toByteArray()); putInt(dataBytes)
        }.array()
        val body = "WAVE".toByteArray() + fmt + extra + data
        return le(ByteBuffer.allocate(8)).apply { put("RIFF".toByteArray()); putInt(body.size) }.array() + body
    }

    @Test fun parsesCanonical44ByteHeader() {
        val info = WavFormat.parse(WavFormat.BytesSource(wav()))!!
        assertEquals(22050, info.sampleRate); assertEquals(1, info.channels); assertEquals(16, info.bitsPerSample)
        assertEquals(44L, info.dataOffset); assertEquals(8L, info.dataSize)
    }

    @Test fun parsesHeaderWithExtraChunk() {
        val info = WavFormat.parse(WavFormat.BytesSource(wav(extraChunk = 26)))!!
        assertEquals(44L + 8 + 26, info.dataOffset)
        assertEquals(8L, info.dataSize)
    }

    @Test fun oversizedOrUnsetDataSizeIsClampedToFile() {
        val bytes = wav()
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putInt(40, -1)
        assertEquals(8L, WavFormat.parse(WavFormat.BytesSource(bytes))!!.dataSize)
    }

    @Test fun rejectsNonWav() {
        assertNull(WavFormat.parse(WavFormat.BytesSource(ByteArray(100))))
        assertNull(WavFormat.parse(WavFormat.BytesSource(wav().copyOf(20))))
    }

    @Test fun headerWritesUnsignedSizesPast2GB() {
        val size = 3_000_000_000L
        val h = ByteBuffer.wrap(WavFormat.header(size, 22050, 1, 16)).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(44, h.capacity())
        assertEquals(36 + size, h.getInt(4).toLong() and 0xFFFFFFFFL)
        assertEquals(size, h.getInt(40).toLong() and 0xFFFFFFFFL)
        assertEquals(44100, h.getInt(28))
        assertTrue(h.getInt(4) < 0) // would have been a negative signed value
    }

    @Test(expected = IllegalArgumentException::class) fun headerRejectsTooBig() {
        WavFormat.header(0xFFFFFFFFL, 22050, 1, 16)
    }

    @Test fun splitsAtChapterBoundaries() {
        // max 100, gap 10: [40,40] = 90; adding 40 more needs 50 -> new part
        val parts = WavFormat.splitParts(listOf(40, 40, 40, 40, 40), 10, 100)
        assertEquals(listOf(0..1, 2..3, 4..4), parts)
        for (p in parts) assertTrue(WavFormat.partDataSize(listOf(40, 40, 40, 40, 40), p, 10) <= 100)
    }

    @Test fun smallBookIsOnePartAndHugeChapterStandsAlone() {
        assertEquals(listOf(0..2), WavFormat.splitParts(listOf(1, 2, 3), 1, 100))
        assertEquals(listOf(0..0, 1..1, 2..2), WavFormat.splitParts(listOf(10, 500, 10), 1, 100))
        assertEquals(emptyList<IntRange>(), WavFormat.splitParts(emptyList(), 1, 100))
    }

    @Test fun twelveGigabytesSplitsIntoUnderLimitParts() {
        val sizes = List(1085) { 11_000_000L }
        val gap = 22_050L
        val parts = WavFormat.splitParts(sizes, gap)
        assertEquals(1085, parts.sumOf { it.count() })
        assertTrue(parts.size >= 4)
        parts.forEach { assertTrue(WavFormat.partDataSize(sizes, it, gap) <= WavFormat.MAX_PART_DATA_BYTES) }
    }

    @Test fun m4bVolumes() {
        assertEquals(listOf(0..254, 255..509, 510..764, 765..1019, 1020..1084), M4bPlan.splitVolumes(1085))
        assertEquals(listOf(0..254), M4bPlan.splitVolumes(255))
        assertEquals(listOf(0..254, 255..255), M4bPlan.splitVolumes(256))
        assertEquals(emptyList<IntRange>(), M4bPlan.splitVolumes(0))
        assertEquals(listOf(255, 255, 255, 255, 65), M4bPlan.splitVolumes(1085).map { it.count() })
    }

    @Test fun chplCountIsOneByteAtFfmpegOffset() {
        for (n in listOf(3, 255)) {
            val marks = List(n) { M4BAudiobookBuilder.ChapterMark("Chapter ${it + 1}", it * 1_000_000L) }
            val b = ByteBuffer.wrap(M4BAudiobookBuilder.buildChplAtom(marks))
            assertEquals(b.capacity(), b.getInt(0))
            assertEquals("chpl", String(b.array(), 4, 4))
            assertEquals(1, b.get(8).toInt())
            assertEquals(0, b.getInt(12))      // reserved
            assertEquals(n, b.get(16).toInt() and 0xFF)
            assertEquals(0L, b.getLong(17))
            assertEquals("Chapter 1".length, b.get(25).toInt())
        }
    }

    @Test(expected = IllegalArgumentException::class) fun chplRejectsMoreThan255() {
        M4BAudiobookBuilder.buildChplAtom(List(256) { M4BAudiobookBuilder.ChapterMark("c", 0) })
    }

    private fun box(type: String, body: ByteArray): ByteArray =
        ByteBuffer.allocate(8 + body.size).putInt(8 + body.size).put(type.toByteArray()).put(body).array()

    @Test fun injectsIntoMoovAtEndAndLeavesDataUntouched() {
        val ftyp = box("ftyp", "M4B ".toByteArray())
        val mdat = box("mdat", ByteArray(10) { it.toByte() })
        val moov = box("moov", box("mvhd", ByteArray(4)))
        val f = tmp.newFile("a.m4b").also { it.writeBytes(ftyp + mdat + moov) }
        M4BAudiobookBuilder.injectChapterMarkersInto(f, listOf(M4BAudiobookBuilder.ChapterMark("A", 0), M4BAudiobookBuilder.ChapterMark("B", 5_000_000)))
        val out = f.readBytes()
        assertArrayEquals(ftyp + mdat, out.copyOf(ftyp.size + mdat.size))
        val moovPos = ftyp.size + mdat.size
        assertEquals(out.size - moovPos, ByteBuffer.wrap(out).getInt(moovPos))
    }

    @Test fun refusesWhenMoovIsNotLastWithoutChangingFile() {
        val bytes = box("ftyp", ByteArray(4)) + box("moov", box("mvhd", ByteArray(4))) + box("mdat", ByteArray(10))
        val f = tmp.newFile("b.m4b").also { it.writeBytes(bytes) }
        try {
            M4BAudiobookBuilder.injectChapterMarkersInto(f, listOf(M4BAudiobookBuilder.ChapterMark("A", 0)))
            org.junit.Assert.fail("expected refusal")
        } catch (e: IllegalStateException) {
            assertArrayEquals(bytes, f.readBytes())
        }
    }

    @Test fun spaceMessage() {
        assertNull(SpaceCheck.shortfallMessage(100, 100, "x"))
        val msg = SpaceCheck.shortfallMessage(13L shl 30, 2L shl 30, "storage")!!
        assertTrue(msg, msg.contains("13.0 GB") && msg.contains("2.0 GB") && msg.contains("11.0 GB"))
        assertEquals(SpaceCheck.MARGIN_BYTES + 5, SpaceCheck.needed(5))
    }

    @Test fun aacEstimate() {
        // 1 hour of 22.05 kHz mono 16-bit PCM
        val pcm = 3600L * 22050 * 2
        assertEquals(3600L * 16_000 * 105 / 100, M4bPlan.estimateAacBytes(pcm, 22050))
    }

    // ── chapter order ──

    private fun sorted(vararg n: String) = n.toList().sortedWith(ChapterFileOrder)

    @Test fun readingOrderNotTextOrder() {
        val want = listOf("Chapter_1", "Chapter_2", "Chapter_10", "Chapter_10.5", "Chapter_11", "Chapter_100", "Chapter_1000", "Chapter_1001", "Chapter_2000")
        assertEquals(want, sorted(*want.shuffled(java.util.Random(7)).toTypedArray()))
        assertEquals(want, sorted(*want.reversed().toTypedArray()))
    }

    @Test fun mixedAndPaddedNames() {
        assertEquals(
            listOf("Chapter 2 - Title", "Chapter 10 - Another", "Chapter 10.5 - Interlude", "Chapter 011 - Padded"),
            sorted("Chapter 011 - Padded", "Chapter 10.5 - Interlude", "Chapter 2 - Title", "Chapter 10 - Another")
        )
        assertEquals(listOf("Chapter_002_A", "Chapter_010_A"), sorted("Chapter_010_A", "Chapter_002_A"))
        assertEquals(listOf("Prologue", "Chapter_1_A"), sorted("Chapter_1_A", "Prologue"))
    }

    @Test fun sameChapterDifferentVoiceIsStable() {
        assertEquals(listOf("Chapter_3_A", "Chapter_3_B", "Chapter_4_A"), sorted("Chapter_4_A", "Chapter_3_B", "Chapter_3_A"))
    }

    // ── review follow-ups ──

    @Test fun decimalChapterTitlesKeepTheDecimal() {
        assertEquals("Chapter 12", M4BAudiobookBuilder.chapterTitle("Chapter_12_en-US"))
        assertEquals("Chapter 12.5", M4BAudiobookBuilder.chapterTitle("Chapter_12.5_en-US"))
        assertEquals("Chapter 7", M4BAudiobookBuilder.chapterTitle("7_Intro"))
    }

    @Test fun mergedOutputMatcherIsPrecise() {
        for (n in listOf("Novel_audiobook.wav", "Novel_V_audiobook.m4b", "Novel_audiobook - Part 3.wav", "Novel_audiobook - Part 12.m4b"))
            assertTrue(n, MergedAudiobook.isOutputName(n))
        for (n in listOf("My_audiobook_story_Chapter_1_V.wav", "Chapter_1_V.wav", "Novel_audiobook - Part x.wav"))
            assertTrue(n, !MergedAudiobook.isOutputName(n))
    }

    private fun fmtChunk(tag: Int, sub: Int?, size: Int = if (sub == null) 16 else 40): ByteArray {
        val b = le(ByteBuffer.allocate(8 + size))
        b.put("fmt ".toByteArray()); b.putInt(size); b.putShort(tag.toShort()); b.putShort(1); b.putInt(22050); b.putInt(44100); b.putShort(2); b.putShort(16)
        if (sub != null) { b.putShort(22); b.putShort(16); b.putInt(4); b.putShort(sub.toShort()); b.put(ByteArray(14)) }
        return b.array()
    }

    private fun riff(vararg chunks: ByteArray): ByteArray {
        val body = "WAVE".toByteArray() + chunks.fold(ByteArray(0)) { a, c -> a + c }
        return le(ByteBuffer.allocate(8)).apply { put("RIFF".toByteArray()); putInt(body.size) }.array() + body
    }

    private fun dataChunk(declared: Int, actual: Int) =
        le(ByteBuffer.allocate(8 + actual)).apply { put("data".toByteArray()); putInt(declared) }.array()

    @Test fun extensiblePcmAcceptedFloatRejected() {
        assertNotNull(WavFormat.parse(WavFormat.BytesSource(riff(fmtChunk(0xFFFE, 1), dataChunk(8, 8)))))
        assertNull(WavFormat.parse(WavFormat.BytesSource(riff(fmtChunk(0xFFFE, 3), dataChunk(8, 8)))))
    }

    @Test fun unsetDataSizeOnlyRunsToEofWhenLast() {
        val streaming = riff(fmtChunk(1, null), dataChunk(-1, 8))
        assertEquals(8L, WavFormat.parse(WavFormat.BytesSource(streaming))!!.dataSize)
        val zeroLast = riff(fmtChunk(1, null), dataChunk(0, 8))
        assertEquals(8L, WavFormat.parse(WavFormat.BytesSource(zeroLast))!!.dataSize)
        val list = le(ByteBuffer.allocate(8 + 4)).apply { put("LIST".toByteArray()); putInt(4); put("INFO".toByteArray()) }.array()
        val zeroThenChunk = riff(fmtChunk(1, null), dataChunk(0, 0), list)
        assertNull(WavFormat.parse(WavFormat.BytesSource(zeroThenChunk)))
    }
}
