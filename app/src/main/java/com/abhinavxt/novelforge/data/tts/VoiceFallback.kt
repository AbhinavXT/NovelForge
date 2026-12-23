package com.abhinavxt.novelforge.data.tts

import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The user's chosen voice could not be loaded, so read-aloud is using the system voice for now.
 * Runtime only: the saved choice is never changed by a failed load, and the next start tries it again.
 * [permanent] means retrying in this session is pointless (the model files are unusable).
 */
data class FallbackState(
    val preferredVoiceId: String?,
    val preferredVoiceName: String,
    val reason: String,
    val permanent: Boolean
)

/**
 * Runs a callback-style [load] so that exactly one of [onReady] / [onError] is called, whatever happens:
 * a load that throws anything (an Error such as OutOfMemoryError or UnsatisfiedLinkError included)
 * before calling back is reported through [onError]. Later callbacks after the first are ignored.
 */
fun guardedLoad(
    load: (onReady: () -> Unit, onError: (String) -> Unit) -> Unit,
    onReady: () -> Unit,
    onError: (String) -> Unit
) {
    val done = AtomicBoolean(false)
    try {
        load(
            { if (done.compareAndSet(false, true)) onReady() },
            { reason -> if (done.compareAndSet(false, true)) onError(reason) }
        )
    } catch (t: Throwable) {
        if (done.compareAndSet(false, true)) onError(loadFailureReason(t))
    }
}

/** A short reason for a load that threw. */
fun loadFailureReason(t: Throwable): String = when (t) {
    is OutOfMemoryError -> "not enough memory"
    is UnsatisfiedLinkError, is NoClassDefFoundError -> "the speech library could not be loaded"
    else -> t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
}

/**
 * The one-time "your voice couldn't be loaded" notice. Kept in preferences until the user has seen it
 * ([acknowledge]), so leaving a screen while it shows, or the app being killed, does not lose it.
 */
class VoiceNoticeStore(private val prefs: SharedPreferences) {
    private val _notice = MutableStateFlow(prefs.getString(KEY, null))
    val notice: StateFlow<String?> = _notice.asStateFlow()

    fun post(text: String) {
        prefs.edit().putString(KEY, text).apply()
        _notice.value = text
    }

    /** The user has seen it, or it no longer applies (the voice loaded, or they picked another). */
    fun acknowledge() {
        if (_notice.value == null && !prefs.contains(KEY)) return
        prefs.edit().remove(KEY).apply()
        _notice.value = null
    }

    companion object {
        const val KEY = "tts_voice_notice"
    }
}
