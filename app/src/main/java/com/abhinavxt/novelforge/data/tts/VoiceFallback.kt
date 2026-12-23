package com.abhinavxt.novelforge.data.tts

import android.content.SharedPreferences
import androidx.annotation.StringRes
import com.abhinavxt.novelforge.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Why a neural voice could not be loaded. [permanent] failures cannot be fixed by trying again in this session;
 * the others (memory, storage not ready) can. [reasonRes] is the reason as shown to the user.
 */
enum class VoiceLoadFailure(val permanent: Boolean, @param:StringRes val reasonRes: Int) {
    /** No voices are downloaded at all, or the voices folder cannot be read (storage may not be ready). */
    NO_MODELS(false, R.string.voice_failure_no_models),
    /** The voice's folder is missing while the voices folder is unreadable or empty: storage may not be ready. */
    MODEL_MISSING(false, R.string.voice_failure_missing),
    /** The voice's folder is missing while other voices are there: it was deleted. */
    MODEL_DELETED(true, R.string.voice_failure_deleted),
    /** The files are there but are not a model the engine recognises. */
    MODEL_UNREADABLE(true, R.string.voice_failure_unreadable),
    /** The engine refused to open the model. */
    CREATE_FAILED(true, R.string.voice_failure_create),
    OUT_OF_MEMORY(false, R.string.voice_failure_memory),
    /**
     * The load took too long. The native load cannot be stopped and still holds the engine, so the voice counts
     * as failed for the rest of the session: no retry; restarting the app clears it.
     */
    TIMEOUT(true, R.string.voice_failure_timeout),
    /** The native speech library is missing or broken; it will not appear during this session. */
    LIBRARY(true, R.string.voice_failure_library),
    OTHER(false, R.string.voice_failure_other);

    companion object {
        fun of(t: Throwable): VoiceLoadFailure = when (t) {
            is OutOfMemoryError -> OUT_OF_MEMORY
            is UnsatisfiedLinkError, is NoClassDefFoundError, is ExceptionInInitializerError -> LIBRARY
            else -> OTHER
        }
    }
}

/**
 * The user's chosen voice could not be loaded, so read-aloud is using the system voice for now.
 * Runtime only: the saved choice is never changed by a failed load, and the next start tries it again.
 * [reason] is [failure]'s user-facing text; [permanent] means retrying in this session is pointless.
 */
data class FallbackState(
    val preferredVoiceId: String?,
    val preferredVoiceName: String,
    val failure: VoiceLoadFailure,
    val reason: String
) {
    val permanent: Boolean get() = failure.permanent
}

/**
 * Runs a callback-style [load] so that exactly one of [onReady] / [onError] is called, whatever happens:
 * a load that throws anything (an Error such as OutOfMemoryError or UnsatisfiedLinkError included)
 * before calling back is reported through [onError], as [fromThrowable] describes it. Callbacks after
 * the first are ignored.
 */
fun <E> guardedLoad(
    load: (onReady: () -> Unit, onError: (E) -> Unit) -> Unit,
    onReady: () -> Unit,
    onError: (E) -> Unit,
    fromThrowable: (Throwable) -> E
) {
    val done = AtomicBoolean(false)
    try {
        load(
            { if (done.compareAndSet(false, true)) onReady() },
            { reason -> if (done.compareAndSet(false, true)) onError(reason) }
        )
    } catch (t: Throwable) {
        if (done.compareAndSet(false, true)) onError(fromThrowable(t))
    }
}

/** A short reason for a load that threw, for logs and for engines that report errors as text. */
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
