package com.abhinavxt.novelforge.data

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.tts.GoogleTTSEngine
import com.abhinavxt.novelforge.data.tts.SherpaOnnxEngine
import com.abhinavxt.novelforge.data.tts.VoiceInfo
import com.abhinavxt.novelforge.data.tts.VoiceLoadFailure
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

/**
 * The chosen neural voice failing to load. There are no native speech libraries on the JVM, so a model folder
 * that looks valid fails with an Error (UnsatisfiedLinkError or similar), the case that used to escape.
 * Loads finish on the main thread, so tests wait by idling the main looper, never by blocking it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TTSManagerFallbackTest {

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val prefs = context.getSharedPreferences("tts_prefs", Context.MODE_PRIVATE)
    private val ryan = "vits-piper-en_US-ryan-medium"
    private val amy = "vits-piper-en_US-amy-medium"
    private val managers = mutableListOf<TTSManager>()

    @Before fun setUp() {
        prefs.edit().clear().commit()
        File(context.filesDir, "tts_models").deleteRecursively()
        prefs.edit().putString("tts_engine", SherpaOnnxEngine.ENGINE_ID).putString("tts_voice", ryan).commit()
    }

    @After fun tearDown() {
        voiceModelLoaderForTests = null
        voiceLoadTimeoutMsForTests = null
        managers.forEach { runCatching { it.shutdown() } }
    }

    /** A fake model load that blocks [gate]'s voices until released, and records overlap and order. */
    private class FakeLoads(private val gated: Set<String?> = emptySet(), private val fail: Set<String?> = emptySet()) {
        val gate = CountDownLatch(1)
        val order = java.util.Collections.synchronizedList(mutableListOf<String?>())
        private val running = AtomicInteger()
        val maxRunning = AtomicInteger()
        fun load(id: String?): VoiceLoadFailure? {
            order += id
            val now = running.incrementAndGet()
            maxRunning.accumulateAndGet(now, ::maxOf)
            try {
                if (id in gated) gate.await()
                Thread.sleep(20)
                return if (id in fail) VoiceLoadFailure.OTHER else null
            } finally {
                running.decrementAndGet()
            }
        }
    }

    private fun construct(): TTSManager = TTSManager(context).also { managers += it }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun waitUntil(what: String, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (true) {
            idle()
            if (cond()) return
            if (System.currentTimeMillis() > end) throw AssertionError("timed out waiting for $what")
            Thread.sleep(10)
        }
    }

    private fun start(): TTSManager {
        val m = TTSManager(context)
        managers += m
        waitUntil("startup load") { !m.engineLoading }
        return m
    }

    /** A folder the engine recognises as a Piper model, so loading gets as far as the native library. */
    private fun fakeModel(id: String) {
        val dir = File(context.filesDir, "tts_models/$id").apply { mkdirs() }
        File(dir, "$id.onnx").writeText("x")
        File(dir, "tokens.txt").writeText("a 1")
        File(dir, "espeak-ng-data").mkdirs()
    }

    private fun assertSavedChoiceIsRyan(m: TTSManager) {
        assertEquals(SherpaOnnxEngine.ENGINE_ID, m.settings.value.engineId)
        assertEquals(ryan, m.settings.value.voiceName)
        assertEquals(SherpaOnnxEngine.ENGINE_ID, prefs.getString("tts_engine", null))
        assertEquals(ryan, prefs.getString("tts_voice", null))
    }

    @Test fun `a missing model folder with no other voices falls back, temporarily, keeping the saved choice`() {
        val m = start()
        val fb = m.fallback.value
        assertNotNull(fb)
        assertEquals(ryan, fb!!.preferredVoiceId)
        assertEquals(VoiceLoadFailure.MODEL_MISSING, fb.failure)
        assertFalse("storage may not be ready yet", fb.permanent)
        assertEquals(GoogleTTSEngine.ENGINE_ID, m.activeEngineId.value)
        assertSavedChoiceIsRyan(m)
        assertNotEquals(TTSState.LOADING, m.state.value)
    }

    @Test fun `a deleted voice, with other voices present, is a permanent failure and is not retried`() {
        fakeModel(amy)
        val m = start()
        assertEquals(VoiceLoadFailure.MODEL_DELETED, m.fallback.value!!.failure)
        assertTrue(m.fallback.value!!.permanent)
        assertFalse(m.retryPreferredVoice())
    }

    @Test fun `an Error thrown by the native load still falls back`() {
        fakeModel(ryan)
        val m = start()
        val fb = m.fallback.value
        assertNotNull("an Error during load must reach the fallback", fb)
        assertEquals(VoiceLoadFailure.LIBRARY, fb!!.failure)
        assertEquals(GoogleTTSEngine.ENGINE_ID, m.activeEngineId.value)
        assertSavedChoiceIsRyan(m)
        assertFalse(m.engineLoading)
    }

    @Test fun `the reason shown is a string resource, not engine text`() {
        val m = start()
        assertEquals(context.getString(VoiceLoadFailure.MODEL_MISSING.reasonRes), m.fallback.value!!.reason)
        assertTrue(m.voiceNotice.value!!.contains(m.fallback.value!!.reason))
    }

    @Test fun `the fallback posts a notice that is kept until acknowledged`() {
        val m = start()
        assertNotNull(m.voiceNotice.value)
        assertTrue(prefs.contains("tts_voice_notice"))
        m.acknowledgeVoiceNotice()
        assertNull(m.voiceNotice.value)
        assertFalse(prefs.contains("tts_voice_notice"))
    }

    @Test fun `a notice from an earlier run is not shown before this run's load`() {
        prefs.edit().putString("tts_engine", GoogleTTSEngine.ENGINE_ID).putString("tts_voice_notice", "old").commit()
        val m = start()
        assertNull(m.voiceNotice.value)
    }

    @Test fun `the next start tries the chosen voice again`() {
        val first = start()
        assertEquals(VoiceLoadFailure.MODEL_MISSING, first.fallback.value!!.failure)
        first.shutdown()
        // Storage is back: the model folder exists now. The next start must load the saved voice, not give up.
        fakeModel(ryan)
        val second = start()
        assertEquals(VoiceLoadFailure.LIBRARY, second.fallback.value!!.failure)
        assertSavedChoiceIsRyan(second)
    }

    @Test fun `a failed retry neither leaves loading set nor repeats the notice`() {
        val m = start()
        m.acknowledgeVoiceNotice()
        assertTrue(m.retryPreferredVoice())
        waitUntil("retry to end") { !m.engineLoading }
        assertNotNull(m.fallback.value)
        assertNull("one notice per failure, not per retry", m.voiceNotice.value)
        assertNotEquals(TTSState.LOADING, m.state.value)
    }

    @Test fun `concurrent retries start one load`() {
        val m = start()
        val started = AtomicInteger()
        val go = CountDownLatch(1)
        // The main thread is held here, so no load can finish while the threads race.
        val threads = List(8) { Thread { go.await(); if (m.retryPreferredVoice()) started.incrementAndGet() } }
        threads.forEach { it.start() }
        go.countDown()
        threads.forEach { it.join() }
        assertEquals(1, started.get())
        waitUntil("retry to end") { !m.engineLoading }
    }

    @Test fun `read-aloud waits for a running retry instead of speaking with the stand-in voice`() {
        val m = start()
        assertTrue(m.retryPreferredVoice())
        m.speakText("One. Two.")
        assertEquals(TTSState.LOADING, m.state.value)
        waitUntil("retry to end") { !m.engineLoading }
    }

    @Test fun `picking a system voice clears the fallback and saves the active engine`() {
        val m = start()
        m.setVoice(VoiceInfo("en-us-x-sfg-local", "US English", engineId = GoogleTTSEngine.ENGINE_ID))
        idle()
        assertNull(m.fallback.value)
        assertNull(m.voiceNotice.value)
        assertEquals(GoogleTTSEngine.ENGINE_ID, m.settings.value.engineId)
        assertEquals(GoogleTTSEngine.ENGINE_ID, prefs.getString("tts_engine", null))
        assertEquals(m.activeEngineId.value, m.settings.value.engineId)
    }

    @Test fun `picking another neural voice in fallback loads that voice and reports its failure`() {
        // Ryan (saved) is gone; Amy exists. The pick must try Amy itself, not the saved or the first model.
        fakeModel(amy)
        val m = start()
        assertEquals(VoiceLoadFailure.MODEL_DELETED, m.fallback.value!!.failure)
        m.acknowledgeVoiceNotice()
        m.setVoice(VoiceInfo(amy, "Piper: Amy", engineId = SherpaOnnxEngine.ENGINE_ID))
        waitUntil("pick and restore to end") { !m.engineLoading }
        // Amy was tried (the native library is what failed, not a missing folder) and the user was told.
        val notice = m.voiceNotice.value
        assertNotNull("a failed pick must be reported", notice)
        assertTrue(notice!!.contains("Piper: Amy"))
        assertTrue(notice.contains(context.getString(VoiceLoadFailure.LIBRARY.reasonRes)))
        // The pick did not take: the saved choice is unchanged, and read-aloud is on the system voice.
        assertSavedChoiceIsRyan(m)
        assertEquals(GoogleTTSEngine.ENGINE_ID, m.activeEngineId.value)
        assertNotEquals(TTSState.LOADING, m.state.value)
    }

    @Test fun `a failed neural pick while the system voice is chosen keeps it and leaves no mismatch`() {
        prefs.edit().putString("tts_engine", GoogleTTSEngine.ENGINE_ID).putString("tts_voice", null).commit()
        fakeModel(ryan)
        val m = start()
        assertNull(m.fallback.value)
        m.setVoice(VoiceInfo(ryan, "Piper: Ryan", engineId = SherpaOnnxEngine.ENGINE_ID))
        waitUntil("pick to end") { !m.engineLoading }
        assertNotEquals(TTSState.LOADING, m.state.value)
        assertNotNull(m.voiceNotice.value)
        assertNull("a failed pick is not a fallback: the saved voice works", m.fallback.value)
        assertEquals(GoogleTTSEngine.ENGINE_ID, m.settings.value.engineId)
        assertEquals(m.activeEngineId.value, m.settings.value.engineId)
    }

    @Test fun `settings changes from several threads are not lost`() {
        val m = start()
        val threads = listOf(
            Thread { repeat(200) { m.setSentencePause(500L) } },
            Thread { repeat(200) { m.setParagraphPause(900L) } },
            Thread { repeat(200) { m.setContinueOnExit(false) } }
        )
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        val s = m.settings.value
        assertEquals(500L, s.sentencePauseMs)
        assertEquals(900L, s.paragraphPauseMs)
        assertFalse(s.continueOnExit)
        assertEquals(SherpaOnnxEngine.ENGINE_ID, s.engineId)
        assertEquals(500L, prefs.getLong("tts_sentence_pause", 0))
        assertEquals(900L, prefs.getLong("tts_paragraph_pause", 0))
    }

    @Test fun `a successful pick is saved and becomes the speaking voice`() {
        prefs.edit().putString("tts_engine", GoogleTTSEngine.ENGINE_ID).putString("tts_voice", null).commit()
        val loads = FakeLoads()
        voiceModelLoaderForTests = loads::load
        val m = start()
        m.setVoice(VoiceInfo(amy, "Piper: Amy", engineId = SherpaOnnxEngine.ENGINE_ID))
        waitUntil("pick to end") { !m.engineLoading }
        assertEquals(listOf<String?>(amy), loads.order)
        assertEquals(SherpaOnnxEngine.ENGINE_ID, m.settings.value.engineId)
        assertEquals(amy, m.settings.value.voiceName)
        assertEquals(SherpaOnnxEngine.ENGINE_ID, m.activeEngineId.value)
        assertNull(m.voiceNotice.value)
        assertNotEquals(TTSState.LOADING, m.state.value)
    }

    @Test fun `a pick made during the startup load is queued, one load at a time, and read-aloud and exports wait`() {
        val loads = FakeLoads(gated = setOf(ryan))
        voiceModelLoaderForTests = loads::load
        val m = construct()
        waitUntil("startup load to begin") { loads.order.isNotEmpty() }
        m.setVoice(VoiceInfo(amy, "Piper: Amy", engineId = SherpaOnnxEngine.ENGINE_ID))
        idle()
        assertTrue(m.engineLoading)
        assertEquals(
            com.abhinavxt.novelforge.data.tts.ExportVoiceStatus.LOADING,
            com.abhinavxt.novelforge.data.tts.exportVoiceStatus(
                m.settings.value.engineId, m.activeEngineId.value, m.engineLoading, m.fallback.value != null
            )
        )
        m.speakText("One. Two.")
        assertEquals("read-aloud waits for the queued pick", TTSState.LOADING, m.state.value)
        assertFalse("a retry may not start beside them", m.retryPreferredVoice())
        loads.gate.countDown()
        waitUntil("loads to end") { !m.engineLoading }
        assertEquals(1, loads.maxRunning.get())
        assertEquals(listOf<String?>(ryan, amy), loads.order)
        // The later pick wins over the startup voice.
        assertEquals(amy, m.settings.value.voiceName)
        assertEquals(SherpaOnnxEngine.ENGINE_ID, m.activeEngineId.value)
    }

    @Test fun `the latest pick wins over a neural load still running`() {
        prefs.edit().putString("tts_engine", GoogleTTSEngine.ENGINE_ID).putString("tts_voice", null).commit()
        val loads = FakeLoads(gated = setOf(amy))
        voiceModelLoaderForTests = loads::load
        val m = start()
        m.setVoice(VoiceInfo(amy, "Piper: Amy", engineId = SherpaOnnxEngine.ENGINE_ID))
        waitUntil("pick load to begin") { loads.order.isNotEmpty() }
        m.setVoice(VoiceInfo("en-us-x-sfg-local", "US English", engineId = GoogleTTSEngine.ENGINE_ID))
        idle()
        loads.gate.countDown()
        waitUntil("pick load to end") { !m.engineLoading }
        assertEquals(GoogleTTSEngine.ENGINE_ID, m.settings.value.engineId)
        assertEquals("en-us-x-sfg-local", m.settings.value.voiceName)
        assertEquals(GoogleTTSEngine.ENGINE_ID, m.activeEngineId.value)
        assertNotEquals(TTSState.LOADING, m.state.value)
    }

    @Test fun `a load that never returns falls back for the session and blocks nothing`() {
        voiceLoadTimeoutMsForTests = 200
        val loads = FakeLoads(gated = setOf(ryan))
        voiceModelLoaderForTests = loads::load
        try {
            val m = start()
            // engineLoading turns false the moment the load is declared stuck, a main-looper hop before the
            // fallback is applied; on a busy machine start() can return inside that gap.
            waitUntil("fallback after the timeout") { m.fallback.value != null }
            val fb = m.fallback.value
            assertNotNull(fb)
            assertEquals(VoiceLoadFailure.TIMEOUT, fb!!.failure)
            assertTrue("no retry while the stuck load holds the engine", fb.permanent)
            assertFalse(m.retryPreferredVoice())
            assertNotNull(m.voiceNotice.value)
            assertSavedChoiceIsRyan(m)
            // Exports and read-aloud go by the fallback instead of waiting on the stuck load.
            assertFalse(m.engineLoading)
            kotlinx.coroutines.runBlocking { kotlinx.coroutines.withTimeout(2_000) { m.awaitVoiceLoad() } }
            m.speakText("One. Two.")
            assertNotEquals(TTSState.LOADING, m.state.value)
            // A new neural pick is not queued behind it silently.
            m.acknowledgeVoiceNotice()
            m.setVoice(VoiceInfo(amy, "Piper: Amy", engineId = SherpaOnnxEngine.ENGINE_ID))
            idle()
            assertEquals(context.getString(com.abhinavxt.novelforge.R.string.voice_still_loading), m.voiceNotice.value)
            assertEquals(listOf<String?>(ryan), loads.order)
            assertSavedChoiceIsRyan(m)
            assertFalse(m.engineLoading)
        } finally {
            loads.gate.countDown()
        }
    }

    @Test fun `a pick that times out does not reload the saved voice and offers no retry`() {
        voiceLoadTimeoutMsForTests = 200
        val loads = FakeLoads(gated = setOf(amy))
        voiceModelLoaderForTests = loads::load
        try {
            val m = start()
            assertNull(m.fallback.value)
            m.setVoice(VoiceInfo(amy, "Piper: Amy", engineId = SherpaOnnxEngine.ENGINE_ID))
            waitUntil("pick to time out") { m.fallback.value != null }
            idle()
            assertEquals(VoiceLoadFailure.TIMEOUT, m.fallback.value!!.failure)
            assertEquals(ryan, m.fallback.value!!.preferredVoiceId)
            assertFalse(m.retryPreferredVoice())
            assertEquals("no automatic reload behind the stuck load", listOf<String?>(ryan, amy), loads.order)
            assertSavedChoiceIsRyan(m)
            assertFalse(m.engineLoading)
            assertNotEquals(TTSState.LOADING, m.state.value)
        } finally {
            loads.gate.countDown()
        }
    }
}
