package com.abhinavxt.novelforge.ui.viewmodel

import com.abhinavxt.novelforge.data.database.AudioBookSettingsEntity
import com.abhinavxt.novelforge.data.database.AudioExportChapterEntity
import com.abhinavxt.novelforge.data.database.AudioExportJobEntity
import com.abhinavxt.novelforge.data.tts.export.ExportEngine
import com.abhinavxt.novelforge.data.tts.export.ExportFormat
import com.abhinavxt.novelforge.data.tts.export.ExportSpec
import com.abhinavxt.novelforge.data.tts.export.OutputKind
import com.abhinavxt.novelforge.data.tts.export.OutputSpec
import com.abhinavxt.novelforge.data.tts.export.SelectionMode
import com.abhinavxt.novelforge.data.tts.export.VoiceSpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeGateway : MakeAudiobookGateway {
    var book: BookInfo? = BookInfo("Book", "Author", (1..10).map { ChapterRef("c$it", "Chapter $it") }, "c4", 3000)
    var saved: AudioBookSettingsEntity? = null
    var voiceList = listOf(
        VoiceOption("sherpa:piper-a", "Piper A", ExportEngine.SHERPA, "piper-a"),
        VoiceOption("google:en-x", "System X", ExportEngine.SYSTEM, "en-x"),
    )
    var current: String? = "sherpa:piper-a"
    var cast: CastSnapshot? = null
    var mp3 = false
    var permissionNeeded = true
    var treeOk = true
    var enqueueError: Exception? = null
    var previewError: Exception? = null
    var firstText: String? = "First paragraph.\nSecond."
    val jobs = mutableListOf<AudioExportJobEntity>()
    val rows = mutableListOf<List<AudioExportChapterEntity>>()
    var previewed: Pair<VoiceSpec, String>? = null
    var stopCalls = 0

    override suspend fun loadBook(novelId: String) = book
    override suspend fun savedSettings(novelId: String) = saved
    override suspend fun saveSettings(settings: AudioBookSettingsEntity) { saved = settings }
    override suspend fun voices() = voiceList
    override fun currentVoiceKey() = current
    override fun voiceDefaults() = VoiceDefaults(1.1f, 1f, 0, 600)
    override fun castFor(novelId: String, voice: VoiceOption) = cast.takeIf { voice.key == current }
    override fun mp3Available() = mp3
    override fun needsStoragePermission(output: OutputSpec) = permissionNeeded && output.kind == OutputKind.MEDIASTORE_MUSIC
    override fun treeAccessible(treeUri: String) = treeOk
    override fun freeBytes(output: OutputSpec): Long? = 1_000_000_000L
    override suspend fun firstChapterText(novelId: String) = firstText
    override suspend fun enqueue(job: AudioExportJobEntity, rows: List<AudioExportChapterEntity>): String {
        enqueueError?.let { throw it }
        jobs += job; this.rows += rows
        return job.id
    }
    override suspend fun preview(voice: VoiceSpec, text: String) {
        previewError?.let { throw it }
        previewed = voice to text
    }
    override fun stopPreview() { stopCalls++ }
}

class MakeAudiobookViewModelTest {
    private fun vm(g: FakeGateway) = MakeAudiobookViewModel(
        "n1", g, CoroutineScope(Dispatchers.Unconfined), clock = { 42L }, newId = { "job1" },
    )

    private fun loaded(g: FakeGateway = FakeGateway().also { it.permissionNeeded = false }): Pair<MakeAudiobookViewModel, FakeGateway> {
        val v = vm(g)
        runBlocking { v.loadNow() }
        return v to g
    }

    private fun spec(g: FakeGateway) = ExportSpec.fromJson(g.jobs.single().specJson)!!

    @Test fun defaults_fullBookM4b64_currentVoice_cleanupOn() {
        val (v, _) = loaded()
        val s = v.state.value
        assertEquals(ExportFormat.M4B_BOOK, s.format)
        assertEquals(64, s.bitrateKbps)
        assertEquals("sherpa:piper-a", s.voiceKey)
        assertEquals(ChapterScope.ALL, s.scope)
        assertEquals(OutputKind.MEDIASTORE_MUSIC, s.outputKind)
        assertTrue(s.cleanup.announceChapterTitles && s.cleanup.skipTranslatorNotes && s.cleanup.skipLinksAndWatermarks)
        assertEquals(1.1f, s.speed)
        assertEquals(600, s.paragraphPauseMs)
        assertTrue(s.remember)
        assertFalse(s.mp3Available)
        assertNotNull(s.estimate)
        assertTrue(s.estimate!!.bytes > 0)
    }

    @Test fun missingBook_showsError() {
        val g = FakeGateway().also { it.book = null }
        val (v, _) = loaded(g)
        assertEquals(MakeError.NO_BOOK, v.state.value.error)
    }

    @Test fun create_all_enqueuesSpecAndRows_andQueued() {
        val (v, g) = loaded()
        runBlocking { v.createNow() }
        assertTrue(v.state.value.queued)
        assertNull(v.state.value.error)
        val sp = spec(g)
        assertEquals(SelectionMode.ALL, sp.chapters.mode)
        assertEquals("piper-a", sp.voice.modelId)
        assertEquals("Piper A", sp.meta.narrator)
        assertEquals("Book", sp.meta.title)
        assertEquals(10, g.rows.single().size)
        assertEquals(1, g.rows.single().first().ord)
        assertTrue(g.rows.single().all { it.jobId == "job1" })
        assertEquals(30_000L, g.jobs.single().totalChars)
        assertEquals(AudioExportJobEntity.KIND_MANUAL, g.jobs.single().kind)
    }

    @Test fun fromReadingPosition_startsAtCurrentChapter() {
        val (v, g) = loaded()
        v.setScope(ChapterScope.FROM_READING)
        runBlocking { v.createNow() }
        val sp = spec(g)
        assertEquals(SelectionMode.RANGE, sp.chapters.mode)
        assertEquals(4, sp.chapters.from)
        assertEquals(10, sp.chapters.to)
        assertEquals(listOf("c4", "c5", "c6", "c7", "c8", "c9", "c10"), g.rows.single().map { it.chapterId })
        assertEquals(4, g.rows.single().first().ord)
    }

    @Test fun rangeByPosition_selectsRows() {
        val (v, g) = loaded()
        v.setScope(ChapterScope.RANGE); v.setRange(3, 5)
        runBlocking { v.createNow() }
        assertEquals(listOf("c3", "c4", "c5"), g.rows.single().map { it.chapterId })
        assertEquals(3, spec(g).chapters.from)
    }

    @Test fun badRange_isInlineError_nothingEnqueued() {
        val (v, g) = loaded()
        v.setScope(ChapterScope.RANGE)
        for ((a, b) in listOf(5 to 3, 0 to 4, 2 to 11, 0 to 0)) {
            v.setRange(a, b)
            runBlocking { v.createNow() }
            assertEquals("$a-$b", MakeError.BAD_RANGE, v.state.value.error)
        }
        assertTrue(g.jobs.isEmpty())
    }

    @Test fun smallerRangeShrinksEstimate() {
        val (v, _) = loaded()
        val all = v.state.value.estimate!!.audioSeconds
        v.setScope(ChapterScope.RANGE); v.setRange(1, 2)
        assertTrue(v.state.value.estimate!!.audioSeconds < all)
        v.setRange(5, 2)
        assertNull(v.state.value.estimate)
    }

    @Test fun format_mp3HiddenUnlessAvailable() {
        val (v, _) = loaded()
        v.setFormat(ExportFormat.MP3_CHAPTERS)
        assertEquals(ExportFormat.M4B_BOOK, v.state.value.format)
        val g = FakeGateway().also { it.permissionNeeded = false; it.mp3 = true }
        val (v2, _) = loaded(g)
        v2.setFormat(ExportFormat.MP3_CHAPTERS)
        assertEquals(ExportFormat.MP3_CHAPTERS, v2.state.value.format)
    }

    @Test fun wavEstimateBiggerThanM4b() {
        val (v, _) = loaded()
        val m4b = v.state.value.estimate!!.bytes
        v.setFormat(ExportFormat.WAV_CHAPTERS)
        assertTrue(v.state.value.estimate!!.bytes > m4b)
    }

    @Test fun permissionBranch_requestsThenContinuesWhenGranted() {
        val g = FakeGateway() // permissionNeeded = true
        val (v, _) = loaded(g)
        runBlocking { v.createNow() }
        assertTrue(v.state.value.permissionNeeded)
        assertTrue(g.jobs.isEmpty())
        assertFalse(v.state.value.queued)
        g.permissionNeeded = false
        v.onStoragePermissionResult(true)
        assertTrue(v.state.value.queued)
        assertFalse(v.state.value.permissionNeeded)
        assertEquals(1, g.jobs.size)
    }

    @Test fun permissionDenied_isInlineError() {
        val (v, g) = loaded(FakeGateway())
        runBlocking { v.createNow() }
        v.onStoragePermissionResult(false)
        assertEquals(MakeError.PERMISSION_DENIED, v.state.value.error)
        assertTrue(g.jobs.isEmpty())
    }

    @Test fun safFolder_skipsPermissionBranch() {
        val (v, g) = loaded(FakeGateway())
        v.setFolder("content://tree/abc")
        runBlocking { v.createNow() }
        assertTrue(v.state.value.queued)
        assertEquals(OutputKind.SAF, spec(g).output.kind)
        assertEquals("content://tree/abc", spec(g).output.treeUri)
    }

    @Test fun enqueueFailure_isInlineError_andCanRetry() {
        val (v, g) = loaded()
        g.enqueueError = RuntimeException("disk full")
        runBlocking { v.createNow() }
        assertEquals(MakeError.ENQUEUE_FAILED, v.state.value.error)
        assertEquals("disk full", v.state.value.errorDetail)
        assertFalse(v.state.value.working)
        g.enqueueError = null
        runBlocking { v.createNow() }
        assertTrue(v.state.value.queued)
    }

    @Test fun badNamingToken_blocksCreate() {
        val (v, g) = loaded()
        v.setBookPattern("{book}_{bogus}")
        runBlocking { v.createNow() }
        assertEquals(MakeError.BAD_NAMING, v.state.value.error)
        assertTrue(g.jobs.isEmpty())
    }

    @Test fun noVoices_isInlineError() {
        val g = FakeGateway().also { it.voiceList = emptyList(); it.current = null; it.permissionNeeded = false }
        val (v, _) = loaded(g)
        runBlocking { v.createNow() }
        assertEquals(MakeError.NO_VOICE, v.state.value.error)
    }

    @Test fun safWithoutFolder_isError() {
        val (v, _) = loaded()
        v.setFolder("")
        runBlocking { v.createNow() }
        assertEquals(MakeError.NO_FOLDER, v.state.value.error)
    }

    @Test fun remember_savesSpec_andPrefillsNextTime() {
        val (v, g) = loaded()
        v.selectVoice("google:en-x")
        v.setFormat(ExportFormat.M4A_CHAPTERS)
        v.setBitrate(128)
        v.applyPreset(AudiobookPreset.BEDTIME)
        runBlocking { v.createNow() }
        val saved = g.saved!!
        assertEquals(42L, saved.updatedAt)
        val (v2, _) = loaded(g)
        val s = v2.state.value
        assertEquals("google:en-x", s.voiceKey)
        assertEquals(ExportFormat.M4A_CHAPTERS, s.format)
        assertEquals(128, s.bitrateKbps)
        assertEquals(0.9f, s.speed)
        assertTrue(s.polish.normalizeLoudness)
        assertEquals(ChapterScope.ALL, s.scope)
    }

    @Test fun remember_off_savesNothing_andKeepsAutoExport() {
        val g = FakeGateway().also { it.permissionNeeded = false }
        val (v, _) = loaded(g)
        v.setRemember(false)
        runBlocking { v.createNow() }
        assertNull(g.saved)
        val g2 = FakeGateway().also {
            it.permissionNeeded = false
            it.saved = AudioBookSettingsEntity("n1", ExportSpec().toJson(), autoExport = true, lastOutputsJson = "[]")
        }
        val (v2, _) = loaded(g2)
        runBlocking { v2.createNow() }
        assertTrue(g2.saved!!.autoExport)
        assertEquals("[]", g2.saved!!.lastOutputsJson)
    }

    @Test fun savedSettings_withLostFolderOrVoice_fallBack() {
        val saved = ExportSpec(
            voice = VoiceSpec(ExportEngine.SHERPA, modelId = "gone", speed = 1.9f),
            output = OutputSpec(OutputKind.SAF, "content://tree/x"),
        )
        val g = FakeGateway().also { it.saved = AudioBookSettingsEntity("n1", saved.toJson()); it.treeOk = false }
        val (v, _) = loaded(g)
        val s = v.state.value
        assertEquals("sherpa:piper-a", s.voiceKey)
        assertEquals(1.1f, s.speed)
        assertEquals(OutputKind.MEDIASTORE_MUSIC, s.outputKind)
        assertNull(s.treeUri)
    }

    @Test fun corruptSavedSettings_areIgnored() {
        val g = FakeGateway().also { it.saved = AudioBookSettingsEntity("n1", "{not json") }
        val (v, _) = loaded(g)
        assertEquals(64, v.state.value.bitrateKbps)
        assertNull(v.state.value.error)
    }

    @Test fun cast_snapshottedOnlyWhenEnabledAndAvailable() {
        val g = FakeGateway().also { it.cast = CastSnapshot("piper:piper-a", "{}"); it.permissionNeeded = false }
        val (v, _) = loaded(g)
        assertTrue(v.state.value.castAvailable)
        runBlocking { v.createNow() }
        assertEquals("{}", spec(g).voice.castJson)
        assertEquals("piper:piper-a", spec(g).voice.castKey)

        val g2 = FakeGateway().also { it.cast = CastSnapshot("k", "{}"); it.permissionNeeded = false }
        val (v2, _) = loaded(g2)
        v2.setUseCast(false)
        runBlocking { v2.createNow() }
        assertNull(g2.jobs.single().let { ExportSpec.fromJson(it.specJson)!!.voice.castJson })

        val g3 = FakeGateway().also { it.cast = CastSnapshot("k", "{}"); it.permissionNeeded = false }
        val (v3, _) = loaded(g3)
        v3.selectVoice("google:en-x")
        assertFalse(v3.state.value.castAvailable)
    }

    @Test fun preview_usesChosenVoice_andFirstParagraph() {
        val (v, g) = loaded()
        v.selectVoice("google:en-x")
        runBlocking { v.previewNow() }
        val (voice, text) = g.previewed!!
        assertEquals(ExportEngine.SYSTEM, voice.engine)
        assertEquals("en-x", voice.systemVoiceName)
        assertEquals("First paragraph.", text)
        assertFalse(v.state.value.previewing)
    }

    @Test fun preview_failureIsInline_andStopsOnVoiceChange() {
        val (v, g) = loaded()
        g.previewError = RuntimeException("no model")
        runBlocking { v.previewNow() }
        assertEquals(MakeError.PREVIEW_FAILED, v.state.value.error)
        assertFalse(v.state.value.previewing)
        val before = g.stopCalls
        v.selectVoice("google:en-x")
        assertEquals(before + 1, g.stopCalls)
    }

    @Test fun createStopsPreview() {
        val (v, g) = loaded()
        runBlocking { v.createNow() }
        assertTrue(g.stopCalls >= 1)
    }

    @Test fun previewSnippet_cutsAtSentence() {
        assertEquals(MakeAudiobookViewModel.FALLBACK_PREVIEW, MakeAudiobookViewModel.previewSnippet(null))
        assertEquals(MakeAudiobookViewModel.FALLBACK_PREVIEW, MakeAudiobookViewModel.previewSnippet("  \n \n"))
        assertEquals("Hello there.", MakeAudiobookViewModel.previewSnippet("\n  Hello there.  \nNext"))
        val long = ("Sentence number one is here. ".repeat(20)).trim()
        val cut = MakeAudiobookViewModel.previewSnippet(long)
        assertTrue(cut.length <= 240 && cut.endsWith("."))
        val noPunct = "word ".repeat(100).trim()
        assertTrue(MakeAudiobookViewModel.previewSnippet(noPunct).length <= 240)
    }

    @Test fun presets_setSpeedPauseAndPolish() {
        val (v, _) = loaded()
        v.applyPreset(AudiobookPreset.COMMUTE)
        assertEquals(1.15f, v.state.value.speed)
        assertTrue(v.state.value.polish.trimSilence)
        v.applyPreset(AudiobookPreset.STANDARD)
        assertFalse(v.state.value.polish.normalizeLoudness)
    }
}
