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
import androidx.lifecycle.SavedStateHandle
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
    var book: BookInfo? = BookInfo("Book", "Author", (1..10).map { ChapterRef("c$it", "Chapter $it") }, "c1", 3000)
    var saved: AudioBookSettingsEntity? = null
    val cancelledAuto = mutableListOf<String>()
    var saves = 0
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
    var loadError: Exception? = null
    var blockPreview = false
    var treeChecks = 0
    val jobs = mutableListOf<AudioExportJobEntity>()
    val rows = mutableListOf<List<AudioExportChapterEntity>>()
    var previewed: Pair<VoiceSpec, String>? = null
    var stopCalls = 0

    override suspend fun loadBook(novelId: String): BookInfo? { loadError?.let { throw it }; return book }
    override suspend fun savedSettings(novelId: String) = saved
    override suspend fun saveSettings(settings: AudioBookSettingsEntity) { saved = settings; saves++ }
    override suspend fun cancelAutoExport(novelId: String) { cancelledAuto += novelId }
    override suspend fun voices() = voiceList
    override fun currentVoiceKey() = current
    override fun voiceDefaults() = VoiceDefaults(1.1f, 1f, 0, 600)
    override fun castFor(novelId: String, voice: VoiceOption) = cast.takeIf { voice.key == current }
    override fun mp3Available() = mp3
    override fun needsStoragePermission(output: OutputSpec) = permissionNeeded && output.kind == OutputKind.MEDIASTORE_MUSIC
    override fun treeAccessible(treeUri: String): Boolean { treeChecks++; return treeOk }
    override fun freeBytes(output: OutputSpec): Long? = 1_000_000_000L
    var fromPositions = mutableListOf<Int>()
    override suspend fun firstChapterFrom(novelId: String, position: Int): FirstChapter? { fromPositions += position; return firstChapter(novelId) }
    override suspend fun firstChapter(novelId: String) = firstText?.let { FirstChapter("Chapter 1: Start", 1, it) }
    override fun chapterWord() = "Chapter"
    override fun previewBlockedByMemory(voice: VoiceSpec) = blockPreview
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

    @Test fun readerPastChapterOne_startsOnFromReading() {
        val g = FakeGateway().also { it.permissionNeeded = false; it.book = it.book!!.copy(readingChapterId = "c4") }
        val (v, _) = loaded(g)
        assertEquals(ChapterScope.FROM_READING, v.state.value.scope)
        assertEquals(4, v.state.value.readingPosition)
    }

    @Test fun fromReadingPosition_startsAtCurrentChapter() {
        val g = FakeGateway().also { it.permissionNeeded = false; it.book = it.book!!.copy(readingChapterId = "c4") }
        val (v, _) = loaded(g)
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

    @Test fun estimateIsExactWhenTheRangeIsFullyDownloaded() {
        val g = FakeGateway().also { it.permissionNeeded = false }
        g.book = g.book!!.copy(downloadedChapters = 5, downloadedIds = setOf("c3", "c4", "c5", "c6", "c7"))
        val (v, _) = loaded(g)
        assertTrue(v.state.value.estimateApprox) // whole book: 5 of 10
        v.setScope(ChapterScope.RANGE); v.setRange(3, 5)
        val s = v.state.value
        assertFalse(s.estimateApprox)
        assertEquals(3, s.downloadedChapters); assertEquals(3, s.rangeChapters)
    }

    @Test fun cleanedTextPreviewUsesTheFirstChapterOfTheRange() {
        val (v, g) = loaded()
        v.setScope(ChapterScope.RANGE); v.setRange(4, 6)
        runBlocking { v.openCleanedNow() }
        assertEquals(listOf(4), g.fromPositions)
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

    @Test fun autoExport_on_savesCurrentFormAsTheBookSpec_andOffKeepsIt() {
        val g = FakeGateway().also { it.permissionNeeded = false }
        val (v, _) = loaded(g)
        assertFalse(v.state.value.autoExport)
        v.setFormat(ExportFormat.M4A_CHAPTERS)
        runBlocking { v.setAutoExportNow(true) }
        assertTrue(v.state.value.autoExport)
        assertTrue(g.saved!!.autoExport)
        assertEquals(ExportFormat.M4A_CHAPTERS, ExportSpec.fromJson(g.saved!!.specJson)!!.format)
        runBlocking { v.setAutoExportNow(false) }
        assertFalse(v.state.value.autoExport)
        assertFalse(g.saved!!.autoExport)
        assertEquals(ExportFormat.M4A_CHAPTERS, ExportSpec.fromJson(g.saved!!.specJson)!!.format)
        // a fresh screen shows what was stored
        runBlocking { v.setAutoExportNow(true) }
        assertTrue(loaded(g).first.state.value.autoExport)
    }

    @Test fun autoExport_off_cancelsTheBooksAutoJob_onDoesNot() {
        val (v, g) = loaded()
        runBlocking { v.setAutoExportNow(true) }
        assertTrue(g.cancelledAuto.isEmpty())
        runBlocking { v.setAutoExportNow(false) }
        assertEquals(listOf("n1"), g.cancelledAuto)
    }

    @Test fun autoExport_on_savesLaterEditsToTheSpec_andKeepsRecordedOutputs() {
        val g = FakeGateway().also { it.permissionNeeded = false }
        val v = MakeAudiobookViewModel("n1", g, CoroutineScope(Dispatchers.Unconfined), clock = { 42L }, newId = { "job1" }, autoSaveDelayMs = 0)
        runBlocking { v.loadNow() }
        runBlocking { v.setAutoExportNow(true) }
        g.saved = g.saved!!.copy(lastOutputsJson = "recorded") // the worker recorded outputs meanwhile
        v.setFormat(ExportFormat.M4A_CHAPTERS)
        v.setSpeed(1.5f)
        runBlocking { v.saveAutoSpecNow() }
        val spec = ExportSpec.fromJson(g.saved!!.specJson)!!
        assertEquals(ExportFormat.M4A_CHAPTERS, spec.format)
        assertEquals(1.5f, spec.voice.speed)
        assertTrue(g.saved!!.autoExport)
        assertEquals("recorded", g.saved!!.lastOutputsJson)
    }

    @Test fun edits_withAutoExportOff_saveNothing() {
        val g = FakeGateway().also { it.permissionNeeded = false }
        val v = MakeAudiobookViewModel("n1", g, CoroutineScope(Dispatchers.Unconfined), clock = { 42L }, newId = { "job1" }, autoSaveDelayMs = 0)
        runBlocking { v.loadNow() }
        v.setFormat(ExportFormat.M4A_CHAPTERS)
        assertEquals(0, g.saves)
    }

    @Test fun autoExport_on_withoutAUsableSpec_isRefusedWithAnError() {
        val g = FakeGateway().also { it.voiceList = emptyList(); it.current = null }
        val (v, _) = loaded(g)
        runBlocking { v.setAutoExportNow(true) }
        assertFalse(v.state.value.autoExport)
        assertNull(g.saved)
        assertEquals(MakeError.NO_VOICE, v.state.value.error)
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

    @Test fun loadFailure_isInlineErrorWithRetry_notSpinner() {
        val g = FakeGateway().also { it.loadError = RuntimeException("db locked") }
        val v = vm(g)
        runBlocking { v.loadNow() }
        val s = v.state.value
        assertFalse(s.loading)
        assertFalse(s.ready)
        assertEquals(MakeError.LOAD_FAILED, s.error)
        assertEquals("db locked", s.errorDetail)
        g.loadError = null
        runBlocking { v.loadNow() }
        assertTrue(v.state.value.ready)
        assertNull(v.state.value.error)
    }

    @Test fun create_recheckesSafGrant_andAsksToRepick() {
        val g = FakeGateway().also { it.permissionNeeded = false }
        val (v, _) = loaded(g)
        v.setFolder("content://tree/abc")
        g.treeOk = false // revoked after the screen opened
        runBlocking { v.createNow() }
        assertEquals(MakeError.FOLDER_LOST, v.state.value.error)
        assertNull(v.state.value.treeUri)
        assertTrue(g.jobs.isEmpty())
        runBlocking { v.createNow() }
        assertEquals(MakeError.NO_FOLDER, v.state.value.error)
    }

    @Test fun grantedButStillMissingPermission_doesNotLoop() {
        val g = FakeGateway() // permission stays "needed"
        val (v, _) = loaded(g)
        runBlocking { v.createNow() }
        assertTrue(v.state.value.permissionNeeded)
        v.onStoragePermissionResult(true)
        assertFalse(v.state.value.permissionNeeded)
        assertEquals(MakeError.PERMISSION_DENIED, v.state.value.error)
        assertTrue(g.jobs.isEmpty())
    }

    @Test fun afterQueued_editsAndSecondCreateDoNotDuplicate() {
        val (v, g) = loaded()
        runBlocking { v.createNow() }
        v.setFormat(ExportFormat.WAV_CHAPTERS)
        v.setScope(ChapterScope.RANGE)
        assertTrue(v.state.value.queued)
        assertEquals(ExportFormat.M4B_BOOK, v.state.value.format)
        runBlocking { v.createNow() }
        assertEquals(1, g.jobs.size)
    }

    @Test fun previewBlockedByMemory_showsPausePrompt_andNeverPlays() {
        val (v, g) = loaded()
        g.blockPreview = true
        runBlocking { v.previewNow() }
        assertEquals(MakeError.PREVIEW_NEEDS_PAUSE, v.state.value.error)
        assertNull(g.previewed)
        assertFalse(v.state.value.previewing)
    }

    @Test fun previewTaps_areIdempotent_andLateStopWins() {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        var starts = 0
        val base0 = FakeGateway().also { it.permissionNeeded = false }
        val g = object : MakeAudiobookGateway by base0 {
            override suspend fun preview(voice: VoiceSpec, text: String) { starts++; gate.await() }
        }
        val v = MakeAudiobookViewModel("n1", g, CoroutineScope(Dispatchers.Default))
        runBlocking { v.loadNow() }
        v.startPreview()
        assertTrue(v.state.value.previewing) // set synchronously
        v.startPreview(); v.startPreview()
        Thread.sleep(150)
        assertEquals(1, starts)
        v.stopPreview()
        assertFalse(v.state.value.previewing)
        gate.complete(Unit)
        Thread.sleep(100)
        assertFalse(v.state.value.previewing)
    }

    @Test fun restart_waitsForPreviousRunToRelease() {
        val released = java.util.concurrent.atomic.AtomicBoolean(false)
        val overlap = java.util.concurrent.atomic.AtomicBoolean(false)
        var calls = 0
        val base = FakeGateway().also { it.permissionNeeded = false }
        val g = object : MakeAudiobookGateway by base {
            override suspend fun preview(voice: VoiceSpec, text: String) {
                calls++
                if (calls == 2 && !released.get()) overlap.set(true)
                try { kotlinx.coroutines.delay(5_000) } finally {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { kotlinx.coroutines.delay(100) }
                    released.set(true)
                }
            }
        }
        val v = MakeAudiobookViewModel("n1", g, CoroutineScope(Dispatchers.Default))
        runBlocking { v.loadNow() }
        v.startPreview(); Thread.sleep(100)
        v.stopPreview(); v.startPreview()
        Thread.sleep(500)
        assertEquals(2, calls)
        assertFalse("second preview opened before the first released", overlap.get())
        v.stopPreview()
    }

    @Test fun savedStateHandle_restoresFormAfterProcessDeath() {
        val handle = SavedStateHandle()
        val g = FakeGateway().also { it.permissionNeeded = false }
        val v1 = MakeAudiobookViewModel("n1", g, CoroutineScope(Dispatchers.Unconfined), handle = handle)
        runBlocking { v1.loadNow() }
        v1.selectVoice("google:en-x"); v1.setScope(ChapterScope.RANGE); v1.setRange(2, 6)
        v1.setFormat(ExportFormat.WAV_CHAPTERS); v1.setFolder("content://tree/q")
        val v2 = MakeAudiobookViewModel("n1", g, CoroutineScope(Dispatchers.Unconfined), handle = handle)
        runBlocking { v2.loadNow() }
        val s = v2.state.value
        assertEquals("google:en-x", s.voiceKey)
        assertEquals(ChapterScope.RANGE, s.scope)
        assertEquals(2 to 6, s.rangeFrom to s.rangeTo)
        assertEquals(ExportFormat.WAV_CHAPTERS, s.format)
        assertEquals("content://tree/q", s.treeUri)
    }

    @Test fun presetIsDerived_selectedAndRestoredFromSavedSpec() {
        val (v, g) = loaded()
        assertNull(v.state.value.preset)
        v.applyPreset(AudiobookPreset.BEDTIME)
        assertEquals(AudiobookPreset.BEDTIME, v.state.value.preset)
        v.setSpeed(1.3f)
        assertNull(v.state.value.preset)
        v.applyPreset(AudiobookPreset.COMMUTE)
        runBlocking { v.createNow() }
        val (v2, _) = loaded(g)
        assertEquals(AudiobookPreset.COMMUTE, v2.state.value.preset)
    }

    @Test fun rangeTitlesShown_inListOrder() {
        val (v, _) = loaded()
        v.setScope(ChapterScope.RANGE); v.setRange(3, 5)
        assertEquals("Chapter 3", v.state.value.rangeFromTitle)
        assertEquals("Chapter 5", v.state.value.rangeToTitle)
    }

    @Test fun estimateApprox_whenNotAllDownloaded() {
        val g = FakeGateway().also { it.book = it.book!!.copy(downloadedChapters = 4) }
        val (v, _) = loaded(g)
        assertTrue(v.state.value.estimateApprox)
        assertEquals(4, v.state.value.downloadedChapters)
        val (v2, _) = loaded()
        assertFalse(v2.state.value.estimateApprox)
    }

    @Test fun bookDetails_defaultsAndEditsGoIntoMeta() {
        val (v, g) = loaded()
        v.setAuthor("Someone"); v.setNarrator("Me"); v.setYear("2021x9"); v.setGenre("Fantasy"); v.setTitle("New title")
        runBlocking { v.createNow() }
        val m = spec(g).meta
        assertEquals("New title", m.title)
        assertEquals("Someone", m.author)
        assertEquals("Me", m.narrator)
        assertEquals(2021, m.year)
        assertEquals("Fantasy", m.genre)
        val (v2, g2) = loaded()
        runBlocking { v2.createNow() }
        assertEquals("Piper A", spec(g2).meta.narrator)
        assertEquals("Book", spec(g2).meta.title)
        assertEquals("Author", spec(g2).meta.author)
    }

    @Test fun badYear_isInlineError() {
        val (v, g) = loaded()
        v.setYear("12")
        runBlocking { v.createNow() }
        assertEquals(MakeError.BAD_YEAR, v.state.value.error)
        assertTrue(g.jobs.isEmpty())
    }

    @Test fun cleanedText_marksRemovedSpans_followsOptions() {
        val g = FakeGateway().also {
            it.permissionNeeded = false
            it.firstText = "Chapter 1: Start\nHe walked.\n***\nTL note: hi\nRead at example.com now"
        }
        val (v, _) = loaded(g)
        runBlocking { v.openCleanedNow() }
        val s = v.state.value
        assertTrue(s.cleanedOpen)
        assertTrue(s.cleanedLines.first().announcement)
        val removed = s.cleanedLines.flatMap { it.segments }.filter { it.removed }.map { it.text }
        assertTrue(removed.any { it.startsWith("Chapter 1") }) // repeated title
        assertTrue(removed.contains("***"))
        assertTrue(removed.any { it.startsWith("TL note") })
        v.setCleanup(v.state.value.cleanup.copy(skipTranslatorNotes = false, announceChapterTitles = false))
        val s2 = v.state.value
        assertFalse(s2.cleanedLines.any { it.announcement })
        assertFalse(s2.cleanedLines.flatMap { it.segments }.any { it.removed && it.text.startsWith("TL note") })
    }

    @Test fun cleanedText_unavailableWithoutDownloadedChapter() {
        val g = FakeGateway().also { it.firstText = null; it.permissionNeeded = false }
        val (v, _) = loaded(g)
        runBlocking { v.openCleanedNow() }
        assertTrue(v.state.value.cleanedUnavailable)
    }

    @Test fun positions_followListOrder_notChapterTitleNumbers() {
        val g = FakeGateway().also {
            it.permissionNeeded = false
            // Source order; the titles' own numbers (20, 1, 21...) do not match list positions.
            it.book = BookInfo("B", "A", listOf(
                ChapterRef("a", "Chapter 20"), ChapterRef("b", "New story is out"), ChapterRef("c", "Chapter 1"), ChapterRef("d", "Chapter 21"),
            ), "c", 1000)
        }
        val (v, _) = loaded(g)
        v.setScope(ChapterScope.RANGE); v.setRange(2, 3)
        runBlocking { v.createNow() }
        assertEquals(listOf("b", "c"), g.rows.single().map { it.chapterId })
        assertEquals(listOf(2, 3), g.rows.single().map { it.ord })
        assertEquals("New story is out", v.state.value.rangeFromTitle)
        val (v2, _) = loaded(g.also { it.jobs.clear(); it.rows.clear() })
        assertEquals(3, v2.state.value.readingPosition)
    }

    @Test fun initialRange_presetsRangeScope_clampedToBook() {
        val g = FakeGateway().also { it.permissionNeeded = false }
        val v = MakeAudiobookViewModel("n1", g, CoroutineScope(Dispatchers.Unconfined), clock = { 42L }, newId = { "job1" }, initialRange = 10..11)
        runBlocking { v.loadNow() }
        val s = v.state.value
        assertEquals(ChapterScope.RANGE, s.scope)
        assertEquals(10, s.rangeFrom)
        assertEquals(10, s.rangeTo) // 11 is past the 10-chapter book
        assertEquals(10..10, s.selectedPositions())
    }

    @Test fun noInitialRange_keepsWholeBook() {
        val (v, _) = loaded()
        assertEquals(ChapterScope.ALL, v.state.value.scope)
    }

    @Test fun rangeHelpers_fromSelectionAndNavArgs() {
        assertEquals(10..11, MakeAudiobookViewModel.rangeOfSelection(listOf(10, 9)))
        assertEquals(3..7, MakeAudiobookViewModel.rangeOfSelection(listOf(6, 2, 4)))
        assertEquals(null, MakeAudiobookViewModel.rangeOfSelection(emptyList()))
        assertEquals(2..5, MakeAudiobookViewModel.rangeOf(2, 5))
        assertEquals(null, MakeAudiobookViewModel.rangeOf(0, 0))
        assertEquals(null, MakeAudiobookViewModel.rangeOf(5, 2))
    }
}
