package com.abhinavxt.novelforge.data.tts.export

import com.abhinavxt.novelforge.data.tts.GeneratedAudioData
import com.abhinavxt.novelforge.data.tts.SherpaModelConfig
import com.abhinavxt.novelforge.data.tts.ModelType
import com.abhinavxt.novelforge.data.tts.VoiceCast
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class ExportSynthTest {
    @get:Rule val tmp = TemporaryFolder()

    private class FakeVoice(
        override val sampleRate: Int,
        override val speakerCount: Int = 1,
        val value: Float = 0.5f,
        val failOn: String? = null,
    ) : SherpaVoice {
        val calls = ArrayList<Triple<String, Int, Float>>()
        var released = 0
        override fun generate(text: String, speakerId: Int, speed: Float): GeneratedAudioData? {
            calls += Triple(text, speakerId, speed)
            if (failOn != null && text.contains(failOn)) return null
            return GeneratedAudioData(FloatArray(sampleRate / 10) { value }, sampleRate) // 100 ms
        }
        override fun release() { released++ }
    }

    private fun cfg(id: String) = SherpaModelConfig(ModelType.VITS, "/m/$id.onnx", "/m/tokens.txt")

    private class FakeSource(val installed: Set<String>, val voices: MutableMap<String, FakeVoice>) : SherpaModelSource {
        val loaded = ArrayList<String>()
        override fun configFor(modelId: String) = if (modelId in installed) SherpaModelConfig(ModelType.VITS, "/m/$modelId.onnx", "/m/t.txt") else null
        override fun load(config: SherpaModelConfig): SherpaVoice? {
            val id = config.modelPath.substringAfterLast('/').removeSuffix(".onnx")
            loaded += id
            return voices[id]
        }
    }

    private val mem = { ExportMemoryPolicy.DeviceMemory(4L shl 30, 256, false) }
    private fun factory(src: SherpaModelSource, backend: SystemTtsBackend? = null) =
        ExportSynthFactory(src, { backend ?: FakeSys() }, tmp.root, mem)

    // ---- factory mapping ----

    @Test fun sherpaWithoutModelIsMissing() = runBlocking {
        try { factory(FakeSource(emptySet(), mutableMapOf())).open(VoiceSpec(modelId = null)); fail() }
        catch (e: VoiceMissingException) { assertEquals(ExportWaitReason.VOICE_MISSING, e.toWaitReason()) }
    }

    @Test fun deletedModelIsMissing() = runBlocking {
        try { factory(FakeSource(emptySet(), mutableMapOf())).open(VoiceSpec(modelId = "gone")); fail() }
        catch (e: VoiceMissingException) { }
    }

    @Test fun failedLoadIsSynthExceptionNotMissing() = runBlocking {
        try { factory(FakeSource(setOf("a"), mutableMapOf())).open(VoiceSpec(modelId = "a")); fail() }
        catch (e: VoiceMissingException) { fail("must not park as missing") }
        catch (e: ExportSynthException) { }
    }

    @Test fun sherpaSpecOpensNarratorModelAtItsRate() = runBlocking {
        val v = FakeVoice(22050)
        val s = factory(FakeSource(setOf("a"), mutableMapOf("a" to v))).open(VoiceSpec(modelId = "a", speakerId = 3, speed = 1.2f))
        assertEquals(22050, s.sampleRate)
        s.synthesize("Hello there.")
        assertEquals(Triple("Hello there.", 3, 1.2f), v.calls.single())
        s.close(); s.close()
        assertEquals(1, v.released)
    }

    @Test fun systemVoiceMissingIsMissing() = runBlocking {
        try { factory(FakeSource(emptySet(), mutableMapOf()), FakeSys(voices = setOf("en-a"))).open(VoiceSpec(engine = ExportEngine.SYSTEM, systemVoiceName = "en-zz")); fail() }
        catch (e: VoiceMissingException) { }
    }

    @Test fun systemSpecProbesRate() = runBlocking {
        val sys = FakeSys(voices = setOf("en-a"), rate = 24000)
        val s = factory(FakeSource(emptySet(), mutableMapOf()), sys).open(VoiceSpec(engine = ExportEngine.SYSTEM, systemVoiceName = "en-a"))
        assertEquals(24000, s.sampleRate)
        s.close()
        assertTrue(sys.shutdown)
    }

    @Test fun systemEngineErrorShutsBackendDown() = runBlocking {
        val sys = FakeSys(ok = false)
        try { factory(FakeSource(emptySet(), mutableMapOf()), sys).open(VoiceSpec(engine = ExportEngine.SYSTEM)); fail() }
        catch (e: ExportSynthException) { assertTrue(sys.shutdown) }
    }

    // ---- sherpa synth ----

    private fun synth(narrator: FakeVoice, spec: VoiceSpec = VoiceSpec(modelId = "n", paragraphPauseMs = 0), extras: Map<String, FakeVoice> = emptyMap(), cap: Int = 1) =
        SherpaExportSynth(narrator, spec, cap, { extras[it] }, Dispatchers.Unconfined)

    @Test fun sentencesGetPausesBetweenThem() = runBlocking {
        val v = FakeVoice(1000)
        val pcm = synth(v, VoiceSpec(modelId = "n", sentencePauseMs = 200)).synthesize("One. Two. Three.")
        assertEquals(3, v.calls.size)
        assertEquals(3 * 100 + 2 * 200, pcm.size) // 100 samples per sentence, 200 per gap, none trailing
    }

    @Test fun blankTextIsEmpty() = runBlocking {
        assertEquals(0, synth(FakeVoice(1000)).synthesize("  \n ").size)
    }

    @Test fun castSpeakerNumberUsesNarratorModel() = runBlocking {
        val v = FakeVoice(1000, speakerCount = 10)
        val s = synth(v, VoiceSpec(modelId = "n", speakerId = 2))
        s.synthesize("A.", null); s.synthesize("B.", "7"); s.synthesize("C.", "99"); s.synthesize("D.", "n")
        assertEquals(listOf(2, 7, 2, 2), v.calls.map { it.second })
    }

    @Test fun castModelIsResampledToNarratorRate() = runBlocking {
        val n = FakeVoice(1000, value = 0.5f)
        val x = FakeVoice(2000, value = 0.5f)
        val pcm = synth(n, extras = mapOf("x" to x)).synthesize("Hi.", "x")
        assertEquals(1, x.calls.size)
        assertEquals(0, n.calls.size)
        assertEquals(100, pcm.size) // 200 samples @2000 -> 100 @1000
        assertTrue(pcm.drop(40).dropLast(40).all { Math.abs(it - 16383) < 200 }) // low-pass leaves the middle of a constant intact
    }

    @Test fun missingCastModelReadsAsNarratorAndIsNotRetried() = runBlocking {
        val n = FakeVoice(1000)
        var opens = 0
        val s = SherpaExportSynth(n, VoiceSpec(modelId = "n"), 1, { opens++; null }, Dispatchers.Unconfined)
        s.synthesize("A.", "gone"); s.synthesize("B.", "gone")
        assertEquals(2, n.calls.size)
        assertEquals(1, opens)
    }

    @Test fun oneAtATimeReleasesEvictedCastModel() = runBlocking {
        val n = FakeVoice(1000); val a = FakeVoice(1000); val b = FakeVoice(1000)
        val s = synth(n, extras = mapOf("a" to a, "b" to b), cap = 1)
        s.synthesize("x.", "a"); s.synthesize("x.", "b")
        assertEquals(1, a.released)
        assertEquals(0, b.released)
        s.close()
        assertEquals(1, b.released); assertEquals(1, n.released)
    }

    @Test fun engineProducingNothingForRealTextFails() = runBlocking {
        try { synth(FakeVoice(1000, failOn = "bad")).synthesize("This is bad."); fail() }
        catch (e: ExportSynthException) { }
    }

    @Test fun punctuationOnlyNothingIsSkipped() = runBlocking {
        assertEquals(0, synth(FakeVoice(1000, failOn = "...")).synthesize("...").size)
    }

    @Test fun closedSynthRefuses() = runBlocking {
        val s = synth(FakeVoice(1000)); s.close()
        try { s.synthesize("Hi."); fail() } catch (e: IllegalStateException) { }
    }

    @Test fun castExtrasFromSnapshotAreOpenedOnDemandOnly() = runBlocking {
        val cast = VoiceCast(enabled = true, narrator = "n", characters = mapOf("Bob" to "b", "Al" to "3"), otherDialogue = "gone")
        val n = FakeVoice(1000); val b = FakeVoice(1000)
        val src = FakeSource(setOf("n", "b"), mutableMapOf("n" to n, "b" to b))
        val s = factory(src).open(VoiceSpec(modelId = "n", castJson = Gson().toJson(cast)))
        assertEquals(listOf("n"), src.loaded) // extras are lazy
        s.synthesize("Hi.", "b")
        assertEquals(listOf("n", "b"), src.loaded)
    }

    // ---- system synth + wav ----

    class FakeSys(
        val voices: Set<String> = setOf("en-a", "en-b"),
        val rate: Int = 16000,
        val ok: Boolean = true,
    ) : SystemTtsBackend {
        val calls = ArrayList<Pair<String?, String>>()
        var selected: String? = null
        var shutdown = false
        override val voiceNames get() = voices
        override suspend fun setVoice(name: String): Boolean { if (name !in voices) return false; selected = name; return true }
        override suspend fun synthesizeToWav(text: String, file: File, speed: Float, pitch: Float): Boolean {
            calls += selected to text
            if (!ok) return false
            file.writeBytes(wav(rate, ShortArray(rate / 10) { 1000 }))
            return true
        }
        override fun shutdown() { shutdown = true }
    }

    companion object {
        fun wav(rate: Int, pcm: ShortArray, channels: Int = 1, streamedSize: Boolean = false): ByteArray {
            val data = ByteBuffer.allocate(pcm.size * 2).order(ByteOrder.LITTLE_ENDIAN).also { b -> pcm.forEach { b.putShort(it) } }.array()
            val o = ByteArrayOutputStream()
            fun i(v: Int) = o.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array())
            fun s(v: Int) = o.write(ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort(v.toShort()).array())
            o.write("RIFF".toByteArray()); i(36 + data.size); o.write("WAVEfmt ".toByteArray()); i(16); s(1); s(channels)
            i(rate); i(rate * 2 * channels); s(2 * channels); s(16)
            o.write("data".toByteArray()); i(if (streamedSize) 0 else data.size); o.write(data)
            return o.toByteArray()
        }
    }

    @Test fun wavParsesRateAndSamples() {
        val a = WavPcm.parse(wav(22050, shortArrayOf(1, -2, 3)))
        assertNotNull(a); assertEquals(22050, a!!.sampleRate); assertEquals(listOf<Short>(1, -2, 3), a.samples.toList())
    }

    @Test fun wavStreamedSizeAndStereoAndGarbage() {
        assertEquals(3, WavPcm.parse(wav(8000, shortArrayOf(1, 2, 3), streamedSize = true))!!.samples.size)
        assertEquals(listOf<Short>(1, 3), WavPcm.parse(wav(8000, shortArrayOf(1, 2, 3, 4), channels = 2))!!.samples.toList())
        assertEquals(null, WavPcm.parse(ByteArray(10)))
    }

    @Test fun systemSynthGroupsSentencesWithoutPauseAndSelectsCastVoice() = runBlocking {
        val sys = FakeSys()
        val s = SystemExportSynth.create(sys, VoiceSpec(engine = ExportEngine.SYSTEM, systemVoiceName = "en-a"), tmp.root, dispatcher = Dispatchers.Unconfined)
        sys.calls.clear() // drop the rate probe
        val pcm = s.synthesize("One. Two.", "en-b")
        assertEquals(listOf("en-b" to "One. Two."), sys.calls)
        assertEquals(1600, pcm.size)
        s.synthesize("Narrator.", null)
        assertEquals("en-a", sys.selected) // back to the narrator
        assertTrue(tmp.root.listFiles()!!.none { it.name.startsWith("export_sys_") }) // temp wavs removed
    }

    @Test fun systemSynthPausesAndResamplesCastVoice() = runBlocking {
        val sys = FakeSys(rate = 16000)
        val s = SystemExportSynth.create(sys, VoiceSpec(engine = ExportEngine.SYSTEM, sentencePauseMs = 100), tmp.root, dispatcher = Dispatchers.Unconfined)
        sys.calls.clear()
        val pcm = s.synthesize("One. Two.")
        assertEquals(2, sys.calls.size)
        assertEquals(1600 * 2 + 1600, pcm.size)
    }
}

class ExportSynthRobustnessTest {
    @get:Rule val tmp = TemporaryFolder()

    private class HangingSystem : SystemTtsBackend {
        var shutdown = false
        override val voiceNames = setOf("v")
        override suspend fun setVoice(name: String) = true
        override suspend fun synthesizeToWav(text: String, file: File, speed: Float, pitch: Float): Boolean {
            kotlinx.coroutines.delay(Long.MAX_VALUE); return true
        }
        override fun shutdown() { shutdown = true }
    }

    @Test fun hungEngineAtOpenFailsWithSynthException() = runBlocking {
        val b = HangingSystem()
        try { SystemExportSynth.create(b, VoiceSpec(engine = ExportEngine.SYSTEM), tmp.root, timeoutFor = { 50 }); fail() }
        catch (e: ExportSynthException) { assertTrue(b.shutdown) }
    }

    @Test fun hungEngineMidJobFailsWithSynthException() = runBlocking {
        var hang = false
        val inner = ExportSynthTest.Companion
        val b = object : SystemTtsBackend {
            override val voiceNames = setOf("v")
            override suspend fun setVoice(name: String) = true
            override suspend fun synthesizeToWav(text: String, file: File, speed: Float, pitch: Float): Boolean {
                if (hang) kotlinx.coroutines.delay(Long.MAX_VALUE)
                file.writeBytes(inner.wav(8000, ShortArray(800) { 5 })); return true
            }
            override fun shutdown() {}
        }
        val s = SystemExportSynth.create(b, VoiceSpec(engine = ExportEngine.SYSTEM), tmp.root, timeoutFor = { 100 })
        hang = true
        try { s.synthesize("Hello."); fail() } catch (e: ExportSynthException) { }
    }

    @Test fun timeoutScalesWithLengthAndIsCapped() {
        assertEquals(30_000L + 50 * 100, systemTimeoutMs(100))
        assertEquals(300_000L, systemTimeoutMs(1_000_000))
    }

    @Test fun staleTempWavsAreSweptAtCreate() = runBlocking {
        val stale = File(tmp.root, "export_sys_99.wav").apply { writeText("x") }
        val keep = File(tmp.root, "other.txt").apply { writeText("x") }
        SystemExportSynth.create(ExportSynthTest.FakeSys(), VoiceSpec(engine = ExportEngine.SYSTEM), tmp.root, dispatcher = Dispatchers.Unconfined).close()
        assertTrue(!stale.exists() && keep.exists())
    }

    @Test fun longSentenceIsSplitAtWords() = runBlocking {
        val sys = ExportSynthTest.FakeSys()
        val s = SystemExportSynth.create(sys, VoiceSpec(engine = ExportEngine.SYSTEM), tmp.root, maxInput = 20, dispatcher = Dispatchers.Unconfined)
        sys.calls.clear()
        s.synthesize("alpha beta gamma delta epsilon zeta eta theta")
        assertTrue(sys.calls.size >= 3)
        assertTrue(sys.calls.all { it.second.length <= 20 })
        assertEquals("alpha beta gamma delta epsilon zeta eta theta", sys.calls.joinToString(" ") { it.second })
    }

    @Test fun downsamplingRemovesToneAboveNewNyquist() {
        val from = 16000; val to = 8000
        val tone = FloatArray(from) { (0.8 * Math.sin(2 * Math.PI * 6000 * it / from)).toFloat() } // above 4 kHz Nyquist
        val out = SynthText.resample(tone, from, to)
        val rms = Math.sqrt(out.drop(100).dropLast(100).sumOf { (it * it).toDouble() } / (out.size - 200))
        assertTrue("alias rms $rms", rms < 0.02)
        val low = FloatArray(from) { (0.8 * Math.sin(2 * Math.PI * 1000 * it / from)).toFloat() }
        val lo = SynthText.resample(low, from, to)
        val lrms = Math.sqrt(lo.drop(100).dropLast(100).sumOf { (it * it).toDouble() } / (lo.size - 200))
        assertTrue("speech band kept $lrms", lrms > 0.5)
    }
}
