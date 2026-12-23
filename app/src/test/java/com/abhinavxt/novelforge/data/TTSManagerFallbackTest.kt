package com.abhinavxt.novelforge.data

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.tts.GoogleTTSEngine
import com.abhinavxt.novelforge.data.tts.SherpaOnnxEngine
import com.abhinavxt.novelforge.data.tts.VoiceInfo
import kotlinx.coroutines.runBlocking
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

/**
 * The chosen neural voice failing to load at startup. There are no native speech libraries on the JVM, so
 * a model folder that looks valid fails with an Error (UnsatisfiedLinkError or similar), which is the case
 * that used to escape and leave the app stuck.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TTSManagerFallbackTest {

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val prefs = context.getSharedPreferences("tts_prefs", Context.MODE_PRIVATE)
    private val ryan = "vits-piper-en_US-ryan-medium"
    private val managers = mutableListOf<TTSManager>()

    @Before fun setUp() {
        prefs.edit().clear().commit()
        File(context.filesDir, "tts_models").deleteRecursively()
        prefs.edit().putString("tts_engine", SherpaOnnxEngine.ENGINE_ID).putString("tts_voice", ryan).commit()
    }

    @After fun tearDown() {
        managers.forEach { runCatching { it.shutdown() } }
    }

    private fun start(): TTSManager {
        val m = TTSManager(context)
        managers += m
        runBlocking { m.awaitStartupLoad() }
        shadowOf(Looper.getMainLooper()).idle()
        return m
    }

    /** A folder the engine recognises as a Piper model, so loading gets as far as the native library. */
    private fun fakeModel(id: String = ryan) {
        val dir = File(context.filesDir, "tts_models/$id").apply { mkdirs() }
        File(dir, "$id.onnx").writeText("x")
        File(dir, "tokens.txt").writeText("a 1")
        File(dir, "espeak-ng-data").mkdirs()
    }

    private fun waitUntil(what: String, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!cond()) {
            shadowOf(Looper.getMainLooper()).idle()
            if (System.currentTimeMillis() > end) throw AssertionError("timed out waiting for $what")
            Thread.sleep(10)
        }
    }

    @Test fun `a missing model folder falls back without touching the saved choice`() {
        val m = start()
        val fb = m.fallback.value
        assertNotNull(fb)
        assertEquals(ryan, fb!!.preferredVoiceId)
        assertFalse("a missing folder may be storage that is not ready yet", fb.permanent)
        assertEquals(GoogleTTSEngine.ENGINE_ID, m.activeEngineId.value)
        assertEquals(SherpaOnnxEngine.ENGINE_ID, m.settings.value.engineId)
        assertEquals(ryan, m.settings.value.voiceName)
        assertEquals(SherpaOnnxEngine.ENGINE_ID, prefs.getString("tts_engine", null))
        assertEquals(ryan, prefs.getString("tts_voice", null))
        assertFalse(m.engineLoading)
        assertNotEquals(TTSState.LOADING, m.state.value)
    }

    @Test fun `an Error thrown by the native load still falls back`() {
        fakeModel()
        val m = start()
        val fb = m.fallback.value
        assertNotNull("an Error during load must reach the fallback", fb)
        assertEquals(GoogleTTSEngine.ENGINE_ID, m.activeEngineId.value)
        assertEquals(SherpaOnnxEngine.ENGINE_ID, prefs.getString("tts_engine", null))
        assertEquals(ryan, prefs.getString("tts_voice", null))
        assertFalse(m.engineLoading)
    }

    @Test fun `the fallback posts a notice that is kept until acknowledged`() {
        val m = start()
        val notice = m.voiceNotice.value
        assertNotNull(notice)
        assertTrue(prefs.contains("tts_voice_notice"))
        m.acknowledgeVoiceNotice()
        assertNull(m.voiceNotice.value)
        assertFalse(prefs.contains("tts_voice_notice"))
    }

    @Test fun `the next start tries the chosen voice again`() {
        val first = start()
        val firstReason = first.fallback.value!!.reason
        first.shutdown()
        // Storage is back: the model folder exists now. The next start must load the saved voice, not give up.
        fakeModel()
        val second = start()
        val secondReason = second.fallback.value!!.reason
        assertNotEquals("the second start must have attempted the load again", firstReason, secondReason)
        assertEquals(SherpaOnnxEngine.ENGINE_ID, second.settings.value.engineId)
    }

    @Test fun `a retry runs and ends in fallback again without leaving loading set`() {
        val m = start()
        assertTrue(m.retryPreferredVoice())
        waitUntil("retry to end") { !m.engineLoading }
        assertNotNull(m.fallback.value)
        assertNotEquals(TTSState.LOADING, m.state.value)
    }

    @Test fun `picking a system voice clears the fallback and saves the active engine`() {
        val m = start()
        m.setVoice(VoiceInfo("en-us-x-sfg-local", "US English", engineId = GoogleTTSEngine.ENGINE_ID))
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(m.fallback.value)
        assertNull(m.voiceNotice.value)
        assertEquals(GoogleTTSEngine.ENGINE_ID, m.settings.value.engineId)
        assertEquals(GoogleTTSEngine.ENGINE_ID, prefs.getString("tts_engine", null))
        assertEquals(m.activeEngineId.value, m.settings.value.engineId)
    }

    @Test fun `picking a neural voice that fails to load leaves no mismatch and no loading state`() {
        prefs.edit().putString("tts_engine", GoogleTTSEngine.ENGINE_ID).putString("tts_voice", null).commit()
        fakeModel()
        val m = start()
        assertNull(m.fallback.value)
        m.setVoice(VoiceInfo(ryan, "Piper: Ryan", engineId = SherpaOnnxEngine.ENGINE_ID))
        waitUntil("switch to end") { m.state.value != TTSState.LOADING }
        assertEquals(TTSState.ERROR, m.state.value)
        // The pick did not take: saved and active engine still agree.
        assertEquals(GoogleTTSEngine.ENGINE_ID, m.settings.value.engineId)
        assertEquals(m.activeEngineId.value, m.settings.value.engineId)
        assertFalse(m.engineLoading)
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
}
