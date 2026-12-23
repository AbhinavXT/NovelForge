package com.abhinavxt.novelforge.data.tts

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class VoiceFallbackTest {

    private val context = ApplicationProvider.getApplicationContext<Application>()

    private fun outcome(load: (() -> Unit, (String) -> Unit) -> Unit): List<String> {
        val calls = mutableListOf<String>()
        guardedLoad<String>(load, onReady = { calls += "ready" }, onError = { calls += "error:$it" }, fromThrowable = ::loadFailureReason)
        return calls
    }

    @Test fun `an OutOfMemoryError during load reaches onError`() {
        assertEquals(listOf("error:not enough memory"), outcome { _, _ -> throw OutOfMemoryError("big") })
    }

    @Test fun `an UnsatisfiedLinkError during load reaches onError`() {
        assertEquals(
            listOf("error:the speech library could not be loaded"),
            outcome { _, _ -> throw UnsatisfiedLinkError("no lib") }
        )
    }

    @Test fun `an exception during load reaches onError with its message`() {
        assertEquals(listOf("error:bad file"), outcome { _, _ -> throw IllegalStateException("bad file") })
    }

    @Test fun `exactly one callback even when the load calls back and then throws`() {
        assertEquals(listOf("ready"), outcome { ok, _ -> ok(); throw OutOfMemoryError() })
        assertEquals(listOf("error:a"), outcome { _, err -> err("a"); err("b") })
    }

    @Test fun `thrown errors map to failure kinds, memory retryable and a missing library not`() {
        assertEquals(VoiceLoadFailure.OUT_OF_MEMORY, VoiceLoadFailure.of(OutOfMemoryError()))
        assertFalse(VoiceLoadFailure.OUT_OF_MEMORY.permanent)
        assertEquals(VoiceLoadFailure.LIBRARY, VoiceLoadFailure.of(UnsatisfiedLinkError()))
        assertTrue(VoiceLoadFailure.LIBRARY.permanent)
        assertEquals(VoiceLoadFailure.OTHER, VoiceLoadFailure.of(IllegalStateException()))
    }

    @Test fun `every failure kind has a user-facing reason`() {
        VoiceLoadFailure.values().forEach { assertTrue(context.getString(it.reasonRes).isNotBlank()) }
    }

    @Test fun `the voice notice is kept until acknowledged, across restarts`() {
        val prefs = context.getSharedPreferences("notice_test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        VoiceNoticeStore(prefs).post("Ryan couldn't be loaded")
        // A new store (the next app start) still has it: leaving the screen or a restart does not lose it.
        val next = VoiceNoticeStore(prefs)
        assertEquals("Ryan couldn't be loaded", next.notice.value)
        next.acknowledge()
        assertNull(next.notice.value)
        assertNull(VoiceNoticeStore(prefs).notice.value)
        assertFalse(prefs.contains(VoiceNoticeStore.KEY))
    }

    @Test fun `acknowledging with no notice is harmless`() {
        val prefs = context.getSharedPreferences("notice_test2", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        VoiceNoticeStore(prefs).acknowledge()
        assertTrue(prefs.all.isEmpty())
    }
}
