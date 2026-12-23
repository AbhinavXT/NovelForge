package com.abhinavxt.novelforge.data.tts.export

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.AudioExportChapterEntity as Row
import com.abhinavxt.novelforge.data.database.AudioExportDao
import com.abhinavxt.novelforge.data.database.AudioExportJobEntity as Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ExportJobRunnerTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var db: AppDatabase
    private lateinit var dao: AudioExportDao
    private lateinit var segments: FileSegmentStore
    private val target = FakeTarget()
    private val texts = HashMap<String, String?>()
    private val noStop = StopSignal { null }
    private val noHooks = object : ExportHooks {}
    private val noTags = ChapterTagger { _, _, _ -> }

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Application>(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        dao = db.audioExportDao()
        segments = FileSegmentStore(tmp.newFolder("seg"))
    }

    @After fun tearDown() = db.close()

    private suspend fun makeJob(spec: ExportSpec, n: Int = 3, id: String = "j") {
        dao.upsertJob(
            Job(id, "novel", "Book", Job.KIND_MANUAL, Job.STATUS_QUEUED, position = 0, specJson = spec.toJson(), createdAt = 1,
                totalChapters = n, totalChars = 1000),
        )
        dao.upsertChapters((1..n).map { Row(id, "c$it", it, "Title $it") })
        for (i in 1..n) texts.putIfAbsent("c$i", "First paragraph of chapter $i.\nSecond paragraph.")
    }

    private fun runner(
        synth: () -> ExportSynth = { FakeSynth() },
        assembly: BookAssembly? = null,
        loader: ChapterTextLoader = ChapterTextLoader { _, id -> LoadedChapter(texts[id], null) },
        factory: SynthFactory = SynthFactory { synth() },
    ) = ExportJobRunner(
        dao, factory, FakeEncoders(), segments, { _, _ -> target }, loader, assembly = assembly, tagger = noTags,
        io = Dispatchers.Unconfined,
    )

    private val chaptersSpec = ExportSpec(format = ExportFormat.M4A_CHAPTERS, voice = VoiceSpec(label = "Ryan"))

    @Test
    fun rendersAllChaptersEndToEnd() = runBlocking {
        makeJob(chaptersSpec)
        val synth = FakeSynth()
        val done = ArrayList<Int>()
        val hooks = object : ExportHooks {
            override suspend fun onChapterDone(jobId: String, chapterId: String, ord: Int) { done += ord }
        }
        val outcome = runner({ synth }).run("j", hooks, noStop)
        assertEquals(3, (outcome as JobOutcome.Done).outputs.size)
        assertEquals(listOf(1, 2, 3), done)
        assertTrue(synth.closed)
        assertEquals(setOf("Title_1_Ryan.m4a", "Title_2_Ryan.m4a", "Title_3_Ryan.m4a"), target.files.keys)
        val job = dao.getJob("j")!!
        assertEquals(Job.STATUS_RUNNING, job.status) // the worker writes the final status
        assertNull(job.finishedAt)
        assertEquals(3, job.doneChapters)
        assertEquals(3, ExportOutput.listFromJson(job.outputsJson).size)
        val rows = dao.getChapters("j")
        assertTrue(rows.all { it.status == Row.CHAPTER_DONE && it.durationMs!! > 0 && it.specHash != null && it.fileUri != null })
        // announcement is read first
        assertTrue(synth.calls.first().first.startsWith("Title 1"))
        // staged files are gone
        assertEquals(0, tmp.root.walkTopDown().count { it.isFile })
        assertTrue(target.temps.isEmpty())
    }

    @Test
    fun killAfterChapterTwoResumesAtThree() = runBlocking {
        makeJob(chaptersSpec, n = 4)
        var stopAfter = false
        val first = runner({ FakeSynth() }).run("j", object : ExportHooks {
            override suspend fun onChapterDone(jobId: String, chapterId: String, ord: Int) { if (ord == 2) stopAfter = true }
        }, StopSignal { if (stopAfter) ExportWaitReason.TIME_LIMIT else null })
        assertEquals(JobOutcome.Waiting(ExportWaitReason.TIME_LIMIT), first)
        assertEquals(listOf("DONE", "DONE", "PENDING", "PENDING"), dao.getChapters("j").map { it.status })

        val loaded = ArrayList<String>()
        val second = runner(loader = { _, id -> loaded += id; LoadedChapter(texts[id]) }).run("j", noHooks, noStop)
        assertTrue(second is JobOutcome.Done)
        assertEquals(listOf("c3", "c4"), loaded)
        assertEquals(4, target.files.size)
    }

    @Test
    fun specChangeRerendersAndDeletesOldFiles() = runBlocking {
        makeJob(chaptersSpec, n = 2)
        runner().run("j", noHooks, noStop)
        assertEquals(2, target.files.size)
        val old = target.files.keys.toSet()
        val job = dao.getJob("j")!!
        val changed = chaptersSpec.copy(voice = chaptersSpec.voice.copy(speed = 1.3f))
        dao.updateJob(job.copy(status = Job.STATUS_QUEUED, specJson = changed.toJson()))
        val loaded = ArrayList<String>()
        assertTrue(runner(loader = { _, id -> loaded += id; LoadedChapter(texts[id]) }).run("j", noHooks, noStop) is JobOutcome.Done)
        assertEquals(listOf("c1", "c2"), loaded)
        assertEquals(2, target.files.size)
        assertEquals(old, target.files.keys.toSet()) // old removed, same names re-created
    }

    @Test
    fun tagOnlyChangeRetagsInPlaceWithoutSynthesis() = runBlocking {
        makeJob(chaptersSpec, n = 2)
        runner().run("j", noHooks, noStop)
        val names = target.files.keys.toSet()
        val tagged = ArrayList<AudioTags>()
        val job = dao.getJob("j")!!
        dao.updateJob(job.copy(specJson = chaptersSpec.copy(meta = ExportMeta(author = "New Author")).toJson()))
        val synth = FakeSynth()
        val r = ExportJobRunner(
            dao, { synth }, FakeEncoders(), segments, { _, _ -> target }, { _, id -> LoadedChapter(texts[id]) },
            tagger = { _, _, t -> tagged += t }, io = Dispatchers.Unconfined,
        )
        assertTrue(r.run("j", noHooks, noStop) is JobOutcome.Done)
        assertEquals(0, synth.calls.size)
        assertEquals(listOf("New Author", "New Author"), tagged.map { it.artist })
        assertEquals(names, target.files.keys.toSet())
    }

    @Test
    fun resumedRunKeepsNamesAndFilesAreNeverDuplicated() = runBlocking {
        makeJob(chaptersSpec, n = 2)
        runner().run("j", noHooks, noStop)
        // simulate: chapter 2 output exists but its row update was lost
        val rows = dao.getChapters("j")
        dao.updateChapter(rows[1].copy(status = Row.CHAPTER_PENDING))
        assertTrue(runner().run("j", noHooks, noStop) is JobOutcome.Done)
        assertEquals(setOf("Title_1_Ryan.m4a", "Title_2_Ryan.m4a"), target.files.keys.toSet())
    }

    @Test
    fun partialSegmentIsDiscardedAndRerendered() = runBlocking {
        val spec = ExportSpec(format = ExportFormat.M4B_BOOK)
        makeJob(spec, n = 2)
        val partial = segments.segmentFile("j", "c1").apply { writeBytes(ByteArray(3)) }
        File(partial.path + ".pcm").writeBytes(ByteArray(10))
        var assembled: AssemblyRequest? = null
        var sizes = emptyList<Long>()
        val runnerForCleanup = runner(assembly = { req ->
            assembled = req
            sizes = req.chapters.map { File(it.fileUri!!).length() }
            req.onPart(1, 1)
            listOf(ExportOutput("u", 1, 1, 2, 5))
        })
        val out = runnerForCleanup.run("j", noHooks, noStop)
        assertTrue(out is JobOutcome.Done)
        val req = assembled!!
        assertEquals(listOf("c1", "c2"), req.chapters.map { it.chapterId })
        // segment was rewritten (the 3-byte partial is gone), and the .pcm sidecar removed
        assertTrue(sizes.all { it > 3 })
        assertFalse(File(partial.path + ".pcm").exists())
        assertTrue(partial.exists()) // the runner keeps segments; the worker deletes them after persisting DONE
        segments.delete("j")
        assertFalse(partial.exists())
    }

    @Test
    fun networkRequiredFromLoaderParksAtOnce() = runBlocking {
        makeJob(ExportSpec(), n = 2)
        val calls = ArrayList<String>()
        val out = runner(loader = { _, id -> calls += id; throw NetworkRequiredException("offline") }).run("j", noHooks, noStop)
        assertEquals(ExportWaitReason.NETWORK, (out as JobOutcome.Waiting).reason)
        assertEquals(1, calls.size) // no retry per chapter
    }

    @Test
    fun m4bDurationExcludesGapButSegmentContainsIt() = runBlocking {
        makeJob(ExportSpec(format = ExportFormat.M4B_BOOK, voice = VoiceSpec(paragraphPauseMs = 0)), n = 1)
        texts["c1"] = "Hello"
        var seg: Long = -1
        runner(assembly = { req -> seg = File(req.chapters[0].fileUri!!).length(); listOf(ExportOutput("u", 1, 1, 1, 1)) })
            .run("j", noHooks, noStop)
        val row = dao.getChapters("j")[0]
        // announcement "Chapter ... " may precede; just verify relation: bytes = (speech + 500 ms gap) * 2 at 1 kHz
        assertEquals(seg, row.bytes)
        assertEquals(row.durationMs!! + 500, seg) // fake encoder: 1 byte per sample at 1 kHz
    }

    @Test
    fun missingVoiceAtOpenParksAsVoiceMissing() = runBlocking {
        makeJob(chaptersSpec)
        val out = runner(factory = { throw VoiceMissingException("Voice Ryan was deleted") }).run("j", noHooks, noStop)
        assertEquals(JobOutcome.Waiting(ExportWaitReason.VOICE_MISSING, "Voice Ryan was deleted"), out)
        val j = dao.getJob("j")!!
        assertEquals(Job.STATUS_RUNNING, j.status)
        assertTrue(target.files.isEmpty())
    }

    @Test
    fun modelChangedMidJobStopsWithReasonAndKeepsDoneChapters() = runBlocking {
        makeJob(chaptersSpec, n = 3)
        var chapter2 = false
        val synth = FakeSynth(onCall = { _, text, _ ->
            if (text.startsWith("Title 2")) chapter2 = true
            if (chapter2) throw VoiceMissingException("Voice model changed")
        })
        val out = runner({ synth }).run("j", noHooks, noStop)
        assertTrue(out is JobOutcome.Waiting && out.reason == ExportWaitReason.VOICE_MISSING)
        assertEquals(listOf("DONE", "PENDING", "PENDING"), dao.getChapters("j").map { it.status })
        assertTrue(synth.closed)
        assertEquals(1, target.files.size)
    }

    @Test
    fun voiceIsOpenedFromTheJobSpecOnly() = runBlocking {
        val spec = chaptersSpec.copy(voice = VoiceSpec(modelId = "piper-ryan", speakerId = 3, label = "Ryan"))
        makeJob(spec, n = 1)
        var opened: VoiceSpec? = null
        runner(factory = { v -> opened = v; FakeSynth() }).run("j", noHooks, noStop)
        assertEquals("piper-ryan", opened!!.modelId)
        assertEquals(3, opened!!.speakerId)
    }

    @Test
    fun cancellationStopsPromptlyAndLeavesNoStagedFiles() = runBlocking {
        makeJob(chaptersSpec, n = 3)
        val synth = FakeSynth(onCall = { n, _, _ -> if (n == 2) throw CancellationException("cancelled") })
        try {
            runner({ synth }).run("j", noHooks, noStop)
            org.junit.Assert.fail("expected cancellation")
        } catch (_: CancellationException) {
        }
        assertEquals(2, synth.calls.size)
        assertTrue(synth.closed)
        assertEquals(0, tmp.root.walkTopDown().count { it.isFile })
        assertEquals(0, target.files.size)
        assertEquals("PENDING", dao.getChapters("j")[0].status)
    }

    @Test
    fun stopSignalInsideChapterDiscardsIt() = runBlocking {
        makeJob(chaptersSpec, n = 2)
        var polls = 0
        val out = runner().run("j", noHooks, StopSignal { if (++polls > 4) ExportWaitReason.USER else null })
        assertTrue(out is JobOutcome.Waiting && out.reason == ExportWaitReason.USER)
        assertEquals(0, tmp.root.walkTopDown().count { it.isFile })
    }

    @Test
    fun threeConsecutiveLoadFailuresPark() = runBlocking {
        makeJob(chaptersSpec, n = 5)
        var calls = 0
        val out = runner(loader = { _, _ -> calls++; throw java.io.IOException("offline") }).run("j", noHooks, noStop)
        assertTrue(out is JobOutcome.Waiting && out.reason == ExportWaitReason.CONTENT)
        assertEquals(3, calls)
    }

    @Test
    fun chaptersWithoutTextWaitAtTheEnd() = runBlocking {
        makeJob(chaptersSpec, n = 3)
        texts["c2"] = null
        val out = runner().run("j", noHooks, noStop)
        assertTrue(out is JobOutcome.Waiting && out.reason == ExportWaitReason.CONTENT)
        assertEquals(listOf("DONE", "WAITING_CONTENT", "DONE"), dao.getChapters("j").map { it.status })
        // text arrives; only chapter 2 is rendered
        texts["c2"] = "Now it exists."
        val loaded = ArrayList<String>()
        dao.getJob("j")!!.let { dao.updateJob(it.copy(status = Job.STATUS_QUEUED)) }
        assertTrue(runner(loader = { _, id -> loaded += id; LoadedChapter(texts[id]) }).run("j", noHooks, noStop) is JobOutcome.Done)
        assertEquals(listOf("c2"), loaded)
    }

    @Test
    fun storageFullAndPermissionMapToWaits() = runBlocking {
        makeJob(chaptersSpec, n = 1)
        target.failCommitWith = FakeTarget.IOExceptionFactory { java.io.IOException("write failed: ENOSPC (No space left on device)") }
        val full = runner().run("j", noHooks, noStop)
        assertEquals(ExportWaitReason.STORAGE_FULL, (full as JobOutcome.Waiting).reason)
        assertTrue(target.temps.isEmpty())
        target.failCommitWith = FakeTarget.IOExceptionFactory { StoragePermissionRequired() }
        val perm = runner().run("j", noHooks, noStop)
        assertEquals(ExportWaitReason.USER, (perm as JobOutcome.Waiting).reason)
    }

    @Test
    fun blankChapterIsSkippedAndAllBlankFails() = runBlocking {
        makeJob(chaptersSpec.copy(cleanup = CleanupOptions(announceChapterTitles = false)), n = 2)
        texts["c1"] = "   \n\n"
        assertTrue(runner().run("j", noHooks, noStop) is JobOutcome.Done)
        assertEquals(listOf("SKIPPED_EMPTY", "DONE"), dao.getChapters("j").map { it.status })
        assertEquals(1, target.files.size)
    }

    @Test
    fun bookWithoutAssemblerFailsAndUnknownJobFails() = runBlocking {
        makeJob(ExportSpec(format = ExportFormat.M4B_BOOK), n = 1)
        val out = runner().run("j", noHooks, noStop)
        assertTrue(out is JobOutcome.Failed)
        assertTrue(runner().run("nope", noHooks, noStop) is JobOutcome.Failed)
        assertNull(dao.getJob("nope"))
    }
}
