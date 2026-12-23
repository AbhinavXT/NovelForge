package com.abhinavxt.novelforge.data.tts.export

import com.abhinavxt.novelforge.data.audiobook.ChapterMark
import com.abhinavxt.novelforge.data.database.AudioExportChapterEntity as Row
import com.abhinavxt.novelforge.data.database.AudioExportJobEntity as Job
import com.abhinavxt.novelforge.data.tts.WavFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

class BookAssemblerTest {
    private lateinit var dir: File
    private lateinit var staging: File
    private lateinit var segDir: File
    private val target = FakeTarget()

    @Before fun setUp() {
        dir = File.createTempFile("asm", "").also { it.delete(); it.mkdirs() }
        staging = File(dir, "staging"); segDir = File(dir, "segs").also { it.mkdirs() }
    }

    @After fun tearDown() { dir.deleteRecursively() }

    /** Remuxer fake: output = concatenated bytes of the inputs; length of each input = its byte size in ms. */
    private class FakeRemuxer : SegmentRemuxer {
        var calls = 0
        override suspend fun remux(inputs: List<File>, output: File, check: () -> Unit, firstIsOldVolume: Boolean): List<Long> {
            calls++
            output.writeBytes(inputs.fold(ByteArray(0)) { a, f -> check(); a + f.readBytes() })
            return inputs.map { it.length() }
        }
    }

    private class FakeTagger : VolumeTagger {
        val calls = ArrayList<Pair<AudioTags, List<ChapterMark>>>()
        override fun tag(file: File, tags: AudioTags, chapters: List<ChapterMark>) { calls += tags to chapters }
    }

    private fun spec(keep: Boolean = false) = ExportSpec(keepChapterFiles = keep)
    private fun job(id: String = "j") = Job(id, "novel", "Book", Job.KIND_MANUAL, Job.STATUS_ASSEMBLING, position = 0, specJson = "{}")

    /** Segment i has i*1000+1000 bytes and a duration (gap-free) of (bytes - 500) ms so length = bytes. */
    private fun rows(n: Int, startOrd: Int = 1) = (0 until n).map { i ->
        val ord = startOrd + i
        val f = File(segDir, "c$ord.m4a")
        val size = 1000 + i * 1000
        f.writeBytes(ByteArray(size) { ord.toByte() })
        Row("j", "id$ord", ord, "Chapter $ord", Row.CHAPTER_DONE, f.path, (size - 500).toLong(), 22050, size.toLong(), "h")
    }

    private fun req(rows: List<Row>, spec: ExportSpec = spec(), stop: StopSignal = StopSignal { null }, parts: MutableList<Pair<Int, Int>> = ArrayList(), jobId: String = "j") =
        AssemblyRequest(job(jobId), spec, rows, target, stop) { p, t -> parts += p to t }

    private fun assembler(
        remuxer: SegmentRemuxer = FakeRemuxer(),
        tagger: VolumeTagger = FakeTagger(),
        existing: ExportOutput? = null,
        oldMarks: List<ChapterMark> = emptyList(),
        free: Long? = null,
        cover: ByteArray? = null,
    ) = BookAssembler(
        staging, remuxer, CoverLoader { cover }, { existing }, tagger, readChapters = { oldMarks }, localFree = { free },
        today = { "2026-12-23" }, io = Dispatchers.Unconfined,
    )

    @Test fun singleVolumeIsTaggedWithGapAwareMarkersAndCommitted() = runBlocking {
        val rs = rows(3)
        val tagger = FakeTagger()
        val parts = ArrayList<Pair<Int, Int>>()
        val out = assembler(tagger = tagger, cover = byteArrayOf(9)).assemble(req(rs, parts = parts))
        assertEquals(1, out.size)
        assertEquals("Book_audiobook.m4b", out[0].uri)
        assertEquals(listOf(1 to 1), parts)
        assertEquals(1, out[0].volume); assertEquals(1, out[0].firstOrd); assertEquals(3, out[0].lastOrd)
        assertEquals(1000L + 2000 + 3000, target.files.getValue("Book_audiobook.m4b").size.toLong())
        val (tags, marks) = tagger.calls.single()
        assertEquals(listOf(0L, 1000L, 3000L), marks.map { it.startMs })
        assertEquals(listOf("Chapter 1", "Chapter 2", "Chapter 3"), marks.map { it.title })
        assertEquals("Book", tags.album); assertEquals("Book", tags.title); assertNotNull(tags.coverJpeg)
        assertTrue(rs.all { File(it.fileUri!!).isFile })        // segments are never deleted here
        assertFalse(staging.resolve("j").exists())               // staging cleaned
    }

    @Test fun overTwoFiftyFiveChaptersMakesPartFiles() = runBlocking {
        val tagger = FakeTagger()
        val rs = (1..256).map { ord ->
            val f = File(segDir, "c$ord.m4a").also { it.writeBytes(byteArrayOf(1, 2)) }
            Row("j", "id$ord", ord, "C$ord", Row.CHAPTER_DONE, f.path, 1000, 22050, 2, "h")
        }
        val parts = ArrayList<Pair<Int, Int>>()
        val out = assembler(tagger = tagger).assemble(req(rs, parts = parts))
        assertEquals(listOf("Book_audiobook - Part 1.m4b", "Book_audiobook - Part 2.m4b"), out.map { it.uri })
        assertEquals(listOf(255, 1), tagger.calls.map { it.second.size })
        assertEquals(listOf(1 to 2, 2 to 2), parts)
        assertEquals(listOf(1 to 255, 256 to 256), out.map { it.firstOrd to it.lastOrd })
        assertEquals("Book - Part 2", tagger.calls[1].first.title)
    }

    @Test fun appendKeepsOldTimestampsAndReplacesInPlace() = runBlocking {
        target.files["Book_audiobook.m4b"] = ByteArray(5000) { 7 }
        val old = ExportOutput("Book_audiobook.m4b", 1, 1, 2, 5000)
        val oldMarks = listOf(ChapterMark(0, "Old 1"), ChapterMark(2500, "Old 2"))
        val tagger = FakeTagger()
        val rs = rows(2, startOrd = 3)
        val out = assembler(tagger = tagger, existing = old, oldMarks = oldMarks).assemble(req(rs))
        val marks = tagger.calls.single().second
        // old file is 5000 bytes long = 5000 ms: new chapters start there
        assertEquals(listOf(0L, 2500L, 5000L, 6000L), marks.map { it.startMs })
        assertEquals(listOf("Old 1", "Old 2", "Chapter 3", "Chapter 4"), marks.map { it.title })
        assertEquals(listOf(ExportOutput("Book_audiobook.m4b", 1, 1, 4, 8000)), out)
        assertEquals(setOf("Book_audiobook.m4b"), target.files.keys)
        assertEquals(8000, target.files.getValue("Book_audiobook.m4b").size)
    }

    @Test fun appendPastTwoFiftyFiveStartsANewVolume() = runBlocking {
        target.files["Book_audiobook.m4b"] = ByteArray(10)
        val old = ExportOutput("Book_audiobook.m4b", 1, 1, 255, 10)
        val oldMarks = (0 until 255).map { ChapterMark(it * 10L, "o$it") }
        val tagger = FakeTagger()
        val out = assembler(tagger = tagger, existing = old, oldMarks = oldMarks).assemble(req(rows(2, 256)))
        assertEquals(listOf("Book_audiobook.m4b", "Book_audiobook - Part 2.m4b"), target.files.keys.toList())
        assertEquals(listOf(2), out.map { it.volume })
        assertEquals(2, tagger.calls.single().second.size)
        assertEquals(10, target.files.getValue("Book_audiobook.m4b").size)  // old volume untouched
    }

    @Test fun missingOldVolumeBecomesANewNumberedVolume() = runBlocking {
        val old = ExportOutput("gone.m4b", 2, 1, 200, 10)
        val out = assembler(existing = old).assemble(req(rows(2, 201)))
        assertEquals(listOf("Book_audiobook - Part 2 (ch 201\u2013202).m4b"), out.map { it.uri })
        assertEquals(2, out[0].volume)
    }

    @Test fun stopBeforeAnyCommitThrowsAndLeavesNothing() {
        val rs = rows(2)
        try {
            runBlocking { assembler().assemble(req(rs, stop = StopSignal { ExportWaitReason.USER })) }
            fail()
        } catch (e: RenderStopped) { assertEquals(ExportWaitReason.USER, e.reason) }
        assertTrue(target.files.isEmpty()); assertTrue(target.temps.isEmpty())
        assertFalse(staging.resolve("j").exists())
        assertTrue(rs.all { File(it.fileUri!!).isFile })
    }

    @Test fun failureOnSecondVolumeRemovesTheFirst() {
        val rs = (1..256).map { ord ->
            val f = File(segDir, "c$ord.m4a").also { it.writeBytes(byteArrayOf(1)) }
            Row("j", "id$ord", ord, "C$ord", Row.CHAPTER_DONE, f.path, 1000, 22050, 1, "h")
        }
        var n = 0
        val flaky = SegmentRemuxer { inputs, output, _, _ -> if (++n == 2) throw IOException("boom"); output.writeBytes(ByteArray(1)); inputs.map { 1L } }
        try { runBlocking { assembler(remuxer = flaky).assemble(req(rs)) }; fail() } catch (e: IOException) { assertEquals("boom", e.message) }
        assertTrue(target.files.isEmpty())
        assertTrue(rs.all { File(it.fileUri!!).isFile })
    }

    @Test fun commitFailureAbortsTempAndRollsBack() {
        target.failCommitWith = FakeTarget.IOExceptionFactory { IOException("No space left on device") }
        try { runBlocking { assembler().assemble(req(rows(1))) }; fail() } catch (e: IOException) { assertTrue(isNoSpace(e)) }
        assertTrue(target.temps.isEmpty()); assertTrue(target.files.isEmpty())
    }

    @Test fun lowLocalSpaceIsReportedAsStorageFullBeforeWork() {
        val remuxer = FakeRemuxer()
        try { runBlocking { assembler(remuxer = remuxer, free = 1000).assemble(req(rows(2))) }; fail() } catch (e: IOException) {
            assertTrue(isNoSpace(e)); assertTrue(e.message!!.contains("Not enough free space"))
        }
        assertEquals(0, remuxer.calls)
    }

    @Test fun missingSegmentFailsWithClearMessage() {
        val rs = rows(2)
        File(rs[1].fileUri!!).delete()
        try { runBlocking { assembler().assemble(req(rs)) }; fail() } catch (e: IOException) { assertTrue(e.message!!.contains("Chapter 2")) }
    }

    @Test fun keepChapterFilesCommitsTaggedCopiesAndKeepsSegments() = runBlocking {
        val rs = rows(2)
        val chapterTags = ArrayList<AudioTags>()
        val a = BookAssembler(
            staging, FakeRemuxer(), CoverLoader { null }, { null }, FakeTagger(),
            ChapterTagger { _, _, t -> chapterTags += t }, localFree = { null }, today = { "d" }, io = Dispatchers.Unconfined,
        )
        val out = a.assemble(req(rs, spec(keep = true)))
        assertEquals(listOf(1, 0, 0), out.map { it.volume })
        assertEquals("Book_audiobook.m4b", out[0].uri)
        assertEquals(listOf("Chapter_1_.m4a", "Chapter_2_.m4a"), out.drop(1).map { it.uri })
        assertEquals(listOf(1, 2), chapterTags.map { it.trackNumber })
        assertTrue(rs.all { File(it.fileUri!!).isFile })
    }

    // ── WAV merge ───────────────────────────────────────────────────────────────

    private fun wavBytes(samples: Int, value: Byte, withInfo: Boolean = true): ByteArray {
        val data = ByteArray(samples * 2) { value }
        val info = if (withInfo) WavInfoTags.buildChunk(AudioTags(title = "t")) else ByteArray(0)
        return WavFormat.header(data.size.toLong(), 1000, 1, 16) + data + info
    }

    @Test fun wavMergeJoinsChaptersWithGapAndInfoChunk() = runBlocking {
        target.files["c1.wav"] = wavBytes(100, 1); target.files["c2.wav"] = wavBytes(50, 2)
        val rs = listOf(
            Row("j", "a", 1, "A", Row.CHAPTER_DONE, "c1.wav", 100, 1000, target.files["c1.wav"]!!.size.toLong(), "h"),
            Row("j", "b", 2, "B", Row.CHAPTER_DONE, "c2.wav", 50, 1000, target.files["c2.wav"]!!.size.toLong(), "h"),
        )
        val out = assembler().assemble(req(rs, ExportSpec(format = ExportFormat.WAV_CHAPTERS, mergeWav = true)))
        assertEquals(listOf("Book_audiobook.wav"), out.map { it.uri })
        val bytes = target.files.getValue("Book_audiobook.wav")
        val gapBytes = 500 * 2           // 1000 Hz, 16-bit mono, 0.5 s
        val data = 200 + gapBytes + 100
        assertEquals(data.toLong(), ByteBuffer.wrap(bytes, 40, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong())
        assertEquals((bytes.size - 8).toLong(), ByteBuffer.wrap(bytes, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong())
        assertEquals(1, bytes[44].toInt()); assertEquals(0, bytes[44 + 200].toInt()); assertEquals(2, bytes[44 + 200 + gapBytes].toInt())
        assertEquals("LIST", String(bytes, 44 + data, 4))
        assertEquals(out[0].bytes, bytes.size.toLong())
        assertEquals(setOf("c1.wav", "c2.wav", "Book_audiobook.wav"), target.files.keys)   // chapter files kept
    }

    @Test fun wavMergeRejectsMixedSampleRates() {
        target.files["c1.wav"] = wavBytes(10, 1)
        target.files["c2.wav"] = WavFormat.header(20, 2000, 1, 16) + ByteArray(20)
        val rs = listOf(
            Row("j", "a", 1, "A", Row.CHAPTER_DONE, "c1.wav", 10, 1000, target.files["c1.wav"]!!.size.toLong(), "h"),
            Row("j", "b", 2, "B", Row.CHAPTER_DONE, "c2.wav", 10, 2000, 64, "h"),
        )
        try { runBlocking { assembler().assemble(req(rs, ExportSpec(format = ExportFormat.WAV_CHAPTERS, mergeWav = true))) }; fail() }
        catch (e: IOException) { assertTrue(e.message!!.contains("Hz")) }
        assertFalse(target.files.containsKey("Book_audiobook.wav"))
    }

    @Test fun appendThenLaterFailureKeepsAppendAndRerunAddsNoDuplicatesOrGaps() {
        target.files["Book_audiobook.m4b"] = ByteArray(10)
        val old = ExportOutput("Book_audiobook.m4b", 1, 1, 254, 10)
        var marks = (0 until 254).map { ChapterMark(it * 10L, "Chapter ${it + 1}") }
        val rs = (255..258).map { ord ->
            val f = File(segDir, "c$ord.m4a").also { it.writeBytes(byteArrayOf(1, 2)) }
            Row("j", "id$ord", ord, "Chapter $ord", Row.CHAPTER_DONE, f.path, 1000, 22050, 2, "h")
        }
        val tagger = object : VolumeTagger {
            override fun tag(file: File, tags: AudioTags, chapters: List<ChapterMark>) { if (chapters.first().startMs == 0L && chapters.size > 200) marks = chapters }
        }
        var n = 0
        val flaky = SegmentRemuxer { inputs, output, _, _ -> if (++n == 2) throw IOException("boom"); output.writeBytes(ByteArray(3)); inputs.map { 5L } }
        fun a(remuxer: SegmentRemuxer) = BookAssembler(
            staging, remuxer, CoverLoader { null }, { old }, tagger, readChapters = { marks }, localFree = { null },
            today = { "d" }, io = Dispatchers.Unconfined,
        )
        try { runBlocking { a(flaky).assemble(req(rs)) }; fail() } catch (e: IOException) { assertEquals("boom", e.message) }
        assertEquals(255, marks.size)                               // appended volume kept
        assertEquals(setOf("Book_audiobook.m4b"), target.files.keys)
        val out = runBlocking { a(FakeRemuxer()).assemble(req(rs)) }
        assertEquals(listOf(2), out.map { it.volume })              // only the rest goes to volume 2
        assertEquals(listOf(256 to 258), out.map { it.firstOrd to it.lastOrd })
        assertEquals(255, marks.size)                               // nothing added twice
    }

    @Test fun rerunWithEverythingAlreadyAppendedAddsNothing() {
        target.files["Book_audiobook.m4b"] = ByteArray(10)
        val old = ExportOutput("Book_audiobook.m4b", 1, 1, 2, 10)
        val marks = listOf(ChapterMark(0, "Chapter 1"), ChapterMark(5, "Chapter 2"), ChapterMark(9, "Chapter 3"))
        val remuxer = FakeRemuxer()
        val out = runBlocking { assembler(remuxer = remuxer, existing = old, oldMarks = marks).assemble(req(rows(2, 2))) }
        assertEquals(0, remuxer.calls)
        assertEquals(listOf(ExportOutput("Book_audiobook.m4b", 1, 1, 3, 10)), out)
    }

    @Test fun emptyChapterListIsRejected() {
        try { runBlocking { assembler().assemble(req(emptyList())) }; fail() } catch (e: IOException) { }
    }

    // ---- one job never overwrites another job's file

    private fun partial() = ExportSpec(chapters = ChapterSelection(SelectionMode.RANGE, 20, 21))

    @Test fun partialRangeNameIncludesTheRange() = runBlocking {
        val outs = assembler().assemble(req(rows(2, startOrd = 20), partial()))
        assertEquals("Book_ch20-21_audiobook.m4b", outs.single().uri)
    }

    @Test fun wholeBookKeepsThePlainName() = runBlocking {
        val outs = assembler().assemble(req(rows(2)))
        assertEquals("Book_audiobook.m4b", outs.single().uri)
    }

    @Test fun aDifferentRangeDoesNotOverwriteAnEarlierExport() = runBlocking {
        val first = assembler().assemble(req(rows(2, startOrd = 20), partial(), jobId = "a")).single().uri
        val firstBytes = target.files.getValue(first).copyOf()
        val second = assembler().assemble(
            req(rows(1, startOrd = 21), ExportSpec(chapters = ChapterSelection(SelectionMode.RANGE, 21, 21)), jobId = "b")
        ).single().uri
        assertTrue(first != second)
        assertEquals(2, target.files.size)
        assertTrue(target.files.getValue(first).contentEquals(firstBytes))
    }

    @Test fun anotherJobWithTheSameNameGetsANumberedFile() = runBlocking {
        val a = assembler().assemble(req(rows(2), jobId = "a")).single().uri
        val b = assembler().assemble(req(rows(2), jobId = "b")).single().uri
        assertEquals("Book_audiobook.m4b", a)
        assertEquals("Book_audiobook (2).m4b", b)
        assertEquals(2, target.files.size)
    }

    @Test fun theSameJobRerunReplacesItsOwnFile() = runBlocking {
        val a = assembler().assemble(req(rows(2), jobId = "a")).single().uri
        // the process died after the commit: the rerun assembles again under the same job id
        val again = assembler().assemble(req(rows(2), jobId = "a")).single().uri
        assertEquals(a, again)
        assertEquals(1, target.files.size)
    }

    @Test fun rerunOfAJobThatAlreadyDodgedAnotherFileReplacesItsOwnNumberedFile() = runBlocking {
        assembler().assemble(req(rows(2), jobId = "a"))
        val b = assembler().assemble(req(rows(2), jobId = "b")).single().uri
        val again = assembler().assemble(req(rows(2), jobId = "b")).single().uri
        assertEquals(b, again)
        assertEquals(2, target.files.size)
    }
}
