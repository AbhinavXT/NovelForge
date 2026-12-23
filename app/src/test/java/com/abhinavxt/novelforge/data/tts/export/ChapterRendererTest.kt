package com.abhinavxt.novelforge.data.tts.export

import com.google.gson.Gson
import com.abhinavxt.novelforge.data.tts.VoiceCast
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ChapterRendererTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun longParagraphIsSplitWithinTheLimit() {
        val sentence = "This is a sentence of some length. "
        val text = sentence.repeat(300)
        val parts = ChapterRenderer.splitForSynth(text, 4000)
        assertTrue(parts.size >= 3)
        assertTrue(parts.all { it.length <= 4000 && it.isNotBlank() })
        assertEquals(text.trim().replace(Regex("\\s+"), " "), parts.joinToString(" "))
        val word = "x".repeat(10000)
        assertTrue(ChapterRenderer.splitForSynth(word, 4000).all { it.length <= 4000 })
        assertTrue(ChapterRenderer.splitForSynth("  ", 10).isEmpty())
    }

    @Test
    fun announcementUsesLocalisedChapterWord() = runBlocking {
        val spec = ExportSpec(format = ExportFormat.WAV_CHAPTERS)
        val synth = FakeSynth()
        val r = ChapterRenderer(synth, FakeEncoders(), FileSegmentStore(tmp.newFolder()), FakeTarget(), { _, _, _ -> })
        r.render(
            ChapterRenderer.Request(
                "j", "c1", "Der Anfang", 3, "Book", "Hallo.", spec, ExportSpecHash.fingerprint(spec, "Kapitel"),
                ExportSpecHash.tagFingerprint(spec), AudioTags(), "Kapitel", null, "c1",
            ),
            { null },
        )
        assertTrue(synth.calls.first().first.startsWith("Kapitel 3"))
        assertTrue(synth.calls.all { it.first.length <= ChapterRenderer.PIECE_CHARS })
    }

    @Test
    fun reportsProgressAfterEveryPiece() = runBlocking {
        val spec = ExportSpec(format = ExportFormat.WAV_CHAPTERS)
        val seen = mutableListOf<Int>()
        val r = ChapterRenderer(FakeSynth(), FakeEncoders(), FileSegmentStore(tmp.newFolder()), FakeTarget(), { _, _, _ -> })
        r.render(
            ChapterRenderer.Request(
                "j", "c1", "T", 1, "Book", "One. Two.\nThree.", spec, ExportSpecHash.fingerprint(spec, "Chapter"),
                ExportSpecHash.tagFingerprint(spec), AudioTags(), "Chapter", null, "c1", onPiece = { chars, _ -> seen += chars },
            ),
            { null },
        )
        assertTrue(seen.isNotEmpty())
        assertEquals(seen.sorted(), seen)
    }

    @Test
    fun castVoicesGetTheirOwnSynthCalls() = runBlocking {
        val cast = VoiceCast(enabled = true, narrator = "0", otherDialogue = "7", characters = mapOf("Li Wei" to "5"))
        val spec = ExportSpec(
            format = ExportFormat.WAV_CHAPTERS,
            voice = VoiceSpec(castJson = Gson().toJson(cast)),
            cleanup = CleanupOptions(announceChapterTitles = false),
        )
        val synth = FakeSynth()
        val target = FakeTarget()
        val r = ChapterRenderer(synth, FakeEncoders(), FileSegmentStore(tmp.newFolder()), target, { _, _, _ -> })
        val res = r.render(
            ChapterRenderer.Request(
                "j", "c1", "T", null, "Book", "\"Go away,\" said Li Wei. He left.", spec,
                ExportSpecHash.fingerprint(spec), ExportSpecHash.tagFingerprint(spec), AudioTags(), "Kapitel", null, "c1",
            ),
            { null },
        )
        assertTrue(res is ChapterRenderer.Result.Rendered)
        assertTrue("keys=${synth.calls}", synth.calls.any { it.second == "5" })
        assertTrue(synth.calls.any { it.second == null })
        assertEquals(setOf("c1.wav"), target.files.keys)
    }
}
