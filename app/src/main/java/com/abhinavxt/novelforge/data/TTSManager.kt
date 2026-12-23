package com.abhinavxt.novelforge.data

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.Voice
import com.abhinavxt.novelforge.data.tts.CastKind
import com.abhinavxt.novelforge.data.tts.CastVoice
import com.abhinavxt.novelforge.data.tts.CastVoices
import com.abhinavxt.novelforge.data.tts.FocusTarget
import com.abhinavxt.novelforge.data.tts.GoogleTTSEngine
import com.abhinavxt.novelforge.data.tts.PiperVoices
import com.abhinavxt.novelforge.data.tts.Speakers
import com.abhinavxt.novelforge.data.tts.VoiceCast
import com.abhinavxt.novelforge.data.tts.VoiceCasting
import com.abhinavxt.novelforge.data.tts.SherpaOnnxEngine
import com.abhinavxt.novelforge.data.tts.SpokenOffsetMap
import com.abhinavxt.novelforge.data.tts.TTSEngine
import com.abhinavxt.novelforge.R
import com.abhinavxt.novelforge.data.tts.TTSModelManager
import com.abhinavxt.novelforge.data.tts.VoiceInfo
import com.abhinavxt.novelforge.data.tts.FallbackState
import com.abhinavxt.novelforge.data.tts.guardedLoad
import com.abhinavxt.novelforge.util.Logger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File

enum class TTSState {
    IDLE,
    PLAYING,
    PAUSED,
    LOADING,
    ERROR
}

/**
 * Sleep timer modes for TTS playback.
 * NONE = no timer. END_OF_CHAPTER = stop when current chapter finishes.
 * TIMED_* = stop after the specified duration.
 */
enum class SleepTimerMode(val label: String, val durationMs: Long) {
    NONE("Off", 0),
    END_OF_CHAPTER("End of chapter", 0),
    TIMED_15("15 minutes", 15 * 60 * 1000L),
    TIMED_30("30 minutes", 30 * 60 * 1000L),
    TIMED_45("45 minutes", 45 * 60 * 1000L),
    TIMED_60("1 hour", 60 * 60 * 1000L),
}

data class TTSSettings(
    val speed: Float = 1.0f,
    val pitch: Float = 1.0f,
    val voiceName: String? = null,
    val sentencePauseMs: Long = 0L,
    val paragraphPauseMs: Long = 0L,
    val volume: Float = 1.0f,
    val engineId: String = GoogleTTSEngine.ENGINE_ID,  // NEW: persisted engine choice

    /**
     * Keep speaking after the user leaves the reader screen.
     *
     * Default true: the foreground service exists precisely so playback can
     * outlive the screen, which is how audiobook players behave. Off suits
     * people who treat TTS as read-along and expect leaving to stop it.
     *
     * IMPORTANT for whoever wires this up next: check this ONLY on an explicit
     * exit, i.e. the back handler. Never from a DisposableEffect/onDispose.
     * onDispose cannot tell "user navigated away" apart from "Android
     * destroyed the Activity under memory pressure", and the second happens
     * routinely with the screen off -- that was the bug where playback died
     * and the reader vanished mid-chapter.
     */
    val continueOnExit: Boolean = true,

    /** Mark the word being spoken, on top of the sentence highlight. Only engines with word timings (system TTS, Android 8+) can. */
    val highlightWords: Boolean = true
)

private data class TextSegment(
    val text: String,
    val paragraphIndex: Int,
    val sentenceIndexInParagraph: Int,
    val isParagraphEnd: Boolean = false,
    /** Who reads it: a speaker number, a Piper model or a system voice name (see CastKind); blank = the narrator. */
    val voice: String = "",
    /** Where [text] starts in its paragraph (stored text), or -1 when it cannot be found. */
    val offsetInParagraph: Int = -1
)

/**
 * Orchestrates TTS playback: sentence splitting, sequencing, pauses,
 * paragraph tracking, auto-continue, and foreground service.
 *
 * Delegates actual speech synthesis to the active [TTSEngine].
 *
 * ## Engine switching:
 * Call [switchEngine] to change between Google TTS and Sherpa-ONNX.
 * The engine choice is persisted in SharedPreferences.
 */
/** Whether a finished startup Sherpa load should still take over: only if the saved choice is still Sherpa. */
internal fun shouldActivateStartupSherpa(currentEngineId: String): Boolean =
    currentEngineId == SherpaOnnxEngine.ENGINE_ID

/**
 * Settings after the user picks a voice. A pick is applied only once its engine is active (setVoice switches
 * first), so the saved engine is the active one: saved and speaking engine can never disagree after a pick.
 */
internal fun settingsAfterVoicePick(s: TTSSettings, voiceId: String, activeEngineId: String): TTSSettings =
    s.copy(voiceName = voiceId, engineId = activeEngineId)

/** A saved engine id this version knows; anything else (old or corrupt preferences) means the system engine. */
internal fun knownEngineId(id: String?): String =
    if (id == SherpaOnnxEngine.ENGINE_ID) id else GoogleTTSEngine.ENGINE_ID

class TTSManager(private val context: Context) : FocusTarget {

    /** Set by NovelReaderApplication after both are initialized */
    var pronunciationManager: PronunciationManager? = null

    /** Text replacement rules, applied before pronunciation so TTS says what the reader shows. */
    var textReplacements: TextReplacementManager? = null

    /** Each book's character voices; null leaves every line in the narrator's voice. */
    var voiceCasting: com.abhinavxt.novelforge.data.tts.VoiceCasting? = null

    /**
     * The voices characters can be given with the active engine, or null when there is nobody to give them:
     * a multi-speaker neural model's speakers, the other downloaded Piper voices of a single-speaker Piper
     * model's language, or the installed system voices of the narrator's language. Needs at least two.
     */
    fun castVoices(): com.abhinavxt.novelforge.data.tts.CastVoices? {
        val found = when (val engine = activeEngine) {
            is SherpaOnnxEngine -> {
                val model = engine.getCurrentVoiceId() ?: return null
                val count = engine.speakerCount()
                if (count >= 2) {
                    CastVoices(
                        CastKind.SHERPA_SPEAKER, model,
                        Speakers.forModel(model, count).map { it.toCastVoice() }, narrator = "0", narratorPickable = true
                    )
                } else {
                    val catalogue = TTSModelManager.AVAILABLE_MODELS.associateBy { it.id }
                    val voices = engine.castableModels().map {
                        val name = catalogue[it.id]?.displayName
                        CastVoice(it.id, name ?: it.displayName, PiperVoices.genderOf(name))
                    }
                    CastVoices(CastKind.PIPER_MODEL, VoiceCasting.piperKey(model), voices, narrator = model, narratorPickable = false)
                }
            }
            is GoogleTTSEngine -> CastVoices(
                CastKind.GOOGLE_VOICE, VoiceCasting.googleKey(engine.narratorLanguage()),
                engine.castableVoices(), narrator = engine.getCurrentVoiceId().orEmpty(), narratorPickable = false
            )
            else -> return null
        }
        return found.takeIf { it.usable }
    }

    /** The book's cast for the active voices, or null when there are no voices to cast with. */
    fun castFor(novelId: String, voices: CastVoices? = castVoices()): VoiceCast? {
        voices ?: return null
        val stored = voiceCasting?.load(novelId, voices.key) ?: return null
        return if (voices.narratorPickable) stored
        else stored.restrictedTo(voices.voices.map { it.id }.toSet(), voices.narrator)
    }

    /** What the current chapter's segment voices mean (speaker numbers, models or system voices). */
    private var castKind: CastKind? = null

    /** The narrator's voice id when the chapter started; segments carrying it are narration, whatever the narrator is now. */
    private var castNarrator: String? = null

    private fun isNarratorVoice(voice: String) = voice.isBlank() || voice == castNarrator

    /** A line for the neural engine in segment voice [voice]. */
    private fun sherpaLine(text: String, voice: String, engine: SherpaOnnxEngine): SherpaOnnxEngine.Line = when (castKind) {
        CastKind.SHERPA_SPEAKER -> SherpaOnnxEngine.Line(text, voice.toIntOrNull() ?: 0)
        CastKind.PIPER_MODEL -> SherpaOnnxEngine.Line(
            text, 0, voice.takeIf { !isNarratorVoice(it) && it != engine.getCurrentVoiceId() }
        )
        else -> SherpaOnnxEngine.Line(text)
    }

    /** A sentence as it goes to the engine: replacements, then pronunciation. */
    private fun spokenText(text: String): String {
        val shown = textReplacements?.apply(session?.novelId, text) ?: text
        return pronunciationManager?.applyReplacements(shown) ?: shown
    }

    private val prefs = context.getSharedPreferences("tts_prefs", Context.MODE_PRIVATE)
    private val handler = Handler(Looper.getMainLooper())
    private var pauseRunnable: Runnable? = null

    // ── Engines ──────────────────────────────────────────────────

    val googleEngine = GoogleTTSEngine(context)
    /** Public access for AudioExporter and pre-generation */
    val sherpaEngine: SherpaOnnxEngine by lazy {
        val modelsDir = File(context.filesDir, "tts_models")
        modelsDir.mkdirs()
        SherpaOnnxEngine(modelsDir)
    }
    val modelManager: TTSModelManager by lazy { TTSModelManager(context) }

    @Volatile private var activeEngine: TTSEngine = googleEngine

    // ── Observable state ─────────────────────────────────────────

    private val _state = MutableStateFlow(TTSState.IDLE)
    val state: StateFlow<TTSState> = _state.asStateFlow()

    private val _currentSentenceIndex = MutableStateFlow(0)
    val currentSentenceIndex: StateFlow<Int> = _currentSentenceIndex.asStateFlow()

    private val _currentParagraphIndex = MutableStateFlow(0)
    val currentParagraphIndex: StateFlow<Int> = _currentParagraphIndex.asStateFlow()

    private val _currentSentenceInParagraph = MutableStateFlow(0)
    val currentSentenceInParagraph: StateFlow<Int> = _currentSentenceInParagraph.asStateFlow()

    private val _currentWordRange = MutableStateFlow<IntRange?>(null)

    /**
     * The word being spoken, as a range in the current paragraph's stored text (the same offsets the
     * sentence highlight uses), or null: between words, paused, off, or an engine with no word timings.
     */
    val currentWordRange: StateFlow<IntRange?> = _currentWordRange.asStateFlow()

    private val _availableVoices = MutableStateFlow<List<VoiceInfo>>(emptyList())
    val availableVoices: StateFlow<List<VoiceInfo>> = _availableVoices.asStateFlow()

    private val _currentVoice = MutableStateFlow<VoiceInfo?>(null)
    val currentVoice: StateFlow<VoiceInfo?> = _currentVoice.asStateFlow()

    private val _settings = MutableStateFlow(TTSSettings())
    val settings: StateFlow<TTSSettings> = _settings.asStateFlow()

    private val _shouldAutoContinue = MutableStateFlow(false)
    val shouldAutoContinue: StateFlow<Boolean> = _shouldAutoContinue.asStateFlow()

    /**
     * What playback is currently reading, by identity rather than by
     * text. Chapter advance and progress writes both used to live in
     * the reader composable, which meant they stopped existing the
     * moment Android destroyed the Activity — playback would finish
     * the current chapter in the background and then go silent with
     * nowhere to go next, and nothing along the way was ever saved.
     * Holding the identity here lets this class do both itself.
     */
    data class PlaybackSession(
        val novelId: String,
        val chapterId: String,
        val chapterUrl: String,
        val chapterNumber: Int
    )

    @Volatile
    private var session: PlaybackSession? = null

    /**
     * Published so the reader, when it happens to be on screen, can
     * follow a chapter change this class made on its own.
     */
    private val _nowPlaying = MutableStateFlow<PlaybackSession?>(null)
    val nowPlaying: StateFlow<PlaybackSession?> = _nowPlaying.asStateFlow()

    /**
     * Resolved lazily rather than injected: TTSManager is built by the
     * Application, and reaching back for the repository at first use
     * avoids ordering constraints between the two lazy fields. Same
     * route TTSForegroundService already uses to find this class.
     */
    private val repository: com.abhinavxt.novelforge.data.NovelRepository? by lazy {
        (context.applicationContext as? com.abhinavxt.novelforge.NovelReaderApplication)?.repository
    }

    /** Chapter lookups and progress writes. Cancelled in [shutdown]. */
    private val managerScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO
    )

    /** Last paragraph written, so a save happens per paragraph, not per sentence. */
    private var lastPersistedParagraph = -1

    /** The startup Sherpa model load, while it runs; null when none was needed. */
    @Volatile private var startupLoad: kotlinx.coroutines.Job? = null
    /** A speak request parked until [startupLoad] finishes. */
    private var pendingSpeak: kotlinx.coroutines.Job? = null
    @Volatile private var isShutDown = false

    /** Suspends (without blocking a thread) until the startup model load, if any, has finished. */
    suspend fun awaitStartupLoad() {
        startupLoad?.join()
    }

    private val _activeEngineId = MutableStateFlow(GoogleTTSEngine.ENGINE_ID)
    val activeEngineId: StateFlow<String> = _activeEngineId.asStateFlow()

    private val _engineReady = MutableStateFlow(false)
    val engineReady: StateFlow<Boolean> = _engineReady.asStateFlow()

    // ── Sleep timer ─────────────────────────────────────────────
    private val _sleepTimerMode = MutableStateFlow(SleepTimerMode.NONE)
    val sleepTimerMode: StateFlow<SleepTimerMode> = _sleepTimerMode.asStateFlow()

    /** Remaining milliseconds for timed modes. 0 when not active. */
    private val _sleepTimerRemainingMs = MutableStateFlow(0L)
    val sleepTimerRemainingMs: StateFlow<Long> = _sleepTimerRemainingMs.asStateFlow()

    private var sleepTimerRunnable: Runnable? = null
    private var sleepTimerCountdownRunnable: Runnable? = null
    private var sleepTimerEndTimeMs: Long = 0L

    // ── Sentence tracking ────────────────────────────────────────

    private var segments: List<TextSegment> = emptyList()
    @Volatile private var currentIndex = 0
    private var onChapterComplete: (() -> Unit)? = null

    // Now-playing metadata for notification
    private var nowPlayingNovelTitle: String = ""
    private var nowPlayingChapterTitle: String = ""
    private var nowPlayingCoverUrl: String? = null

    // The chapter last pushed to the media session. updateNotification runs
    // once per SENTENCE; session metadata only needs rewriting when the
    // chapter actually changes, so this guards against redundant churn.
    private var lastPushedChapter: String? = null

    // ── Backward compatibility ───────────────────────────────────
    // These expose the Android Voice objects for the existing voice picker UI.
    // They only work when Google TTS is the active engine.

    private val _androidVoices = MutableStateFlow<List<Voice>>(emptyList())

    /** Android Voice list — only populated when Google TTS is active. */
    @Deprecated("Use availableVoices instead for engine-agnostic voice list")
    val androidVoicesLegacy: StateFlow<List<Voice>> = _androidVoices.asStateFlow()

    // Declared before init: the startup load below runs on another thread and may use them at once.
    /** Guards every change to [_settings] with its save, from whatever thread, so no update is lost or saved stale. */
    private val settingsLock = Any()

    private val voiceNotices = com.abhinavxt.novelforge.data.tts.VoiceNoticeStore(prefs)

    /**
     * The one-time notice that the chosen voice could not be loaded. Kept until [acknowledgeVoiceNotice]
     * is called after it has been shown, so it survives leaving the screen and restarts.
     */
    val voiceNotice: StateFlow<String?> get() = voiceNotices.notice
    fun acknowledgeVoiceNotice() = voiceNotices.acknowledge()

    private val _fallback = MutableStateFlow<FallbackState?>(null)

    /** Non-null while the chosen voice could not be loaded and read-aloud uses the system voice instead. */
    val fallback: StateFlow<FallbackState?> = _fallback.asStateFlow()

    /** A retry of the chosen voice after a fallback, while it runs. */
    @Volatile private var retryLoad: kotlinx.coroutines.Job? = null

    // ── Init ─────────────────────────────────────────────────────

    init {
        loadSavedSettings()

        val savedEngineId = _settings.value.engineId

        // Always initialize Google as default/fallback
        googleEngine.initialize(
            onReady = {
                Logger.d("TTSManager", "Google TTS ready")
                if (savedEngineId == GoogleTTSEngine.ENGINE_ID) {
                    activateEngine(googleEngine)
                } else {
                    // Even if Google isn't the active engine, refresh so
                    // its voices appear in the picker alongside Sherpa voices
                    refreshVoiceList()
                }
            },
            onError = { error ->
                Logger.e("TTSManager", "Google TTS init failed: $error")
                if (savedEngineId == GoogleTTSEngine.ENGINE_ID) {
                    _state.value = TTSState.ERROR
                }
            }
        )

        // If the user chose a neural voice, load it. Loading reads and parses the model natively (seconds on a
        // slow device), and this constructor can run on the main thread during Application.onCreate, so it goes
        // to the IO scope. A failure never changes the saved choice: read-aloud falls back to the system voice
        // for this session (see [fallback]) and the next start tries the chosen voice again.
        if (savedEngineId == SherpaOnnxEngine.ENGINE_ID) {
            startupLoad = managerScope.launch { loadPreferredSherpa() }
        }
    }

    /**
     * Loads the saved Sherpa voice and activates it, or enters [fallback] if it cannot be loaded. Every path,
     * a thrown Error included, ends in one of the two, so nothing waits on it forever.
     */
    private fun loadPreferredSherpa() {
        val preferred = _settings.value.voiceName
        try {
            guardedLoad(
                load = { ok, err ->
                    if (preferred != null) sherpaEngine.loadModel(preferred, ok, err)
                    else sherpaEngine.initialize(ok, err)
                },
                onReady = {
                    if (shouldActivateStartupSherpa(_settings.value.engineId)) {
                        Logger.d("TTSManager", "Sherpa-ONNX ready")
                        _fallback.value = null
                        voiceNotices.acknowledge()
                        activateEngine(sherpaEngine)
                    } else {
                        Logger.d("TTSManager", "Sherpa-ONNX ready, but the user chose another engine meanwhile")
                        refreshVoiceList()
                    }
                },
                onError = { error ->
                    Logger.w("TTSManager", "Sherpa-ONNX load failed: $error, using the system voice for now")
                    // Unless the user already picked something else meanwhile.
                    if (shouldActivateStartupSherpa(_settings.value.engineId)) {
                        enterFallback(preferred, error, sherpaEngine.lastFailurePermanent)
                    }
                }
            )
        } finally {
            // shutdown() may have run while the model was loading and found nothing to release.
            if (isShutDown) runCatching { sherpaEngine.shutdown() }
        }
    }

    /** True while an engine is loading (startup load, a retry or a switch), so an export can wait instead of failing. */
    val engineLoading: Boolean
        get() = startupLoad?.isActive == true || retryLoad?.isActive == true || _state.value == TTSState.LOADING

    private fun enterFallback(preferredId: String?, reason: String, permanent: Boolean) {
        val name = _availableVoices.value.find { it.id == preferredId }?.displayName
            ?: sherpaEngine.getAvailableVoicesSafely().find { it.id == preferredId }?.displayName
            ?: preferredId ?: context.getString(R.string.voice_fallback_unnamed)
        _fallback.value = FallbackState(preferredId, name, reason, permanent)
        activateEngine(googleEngine)
        voiceNotices.post(context.getString(R.string.voice_fallback_notice, name, reason))
    }

    private fun SherpaOnnxEngine.getAvailableVoicesSafely(): List<VoiceInfo> =
        try { getAvailableVoices() } catch (t: Throwable) { emptyList() }

    /**
     * Tries the chosen voice again after a fallback that may be temporary (memory, storage). Does nothing when
     * there is no fallback, the failure is permanent, a load is already running, or read-aloud is in use.
     * Returns whether a retry started.
     */
    fun retryPreferredVoice(): Boolean {
        val fb = _fallback.value ?: return false
        if (fb.permanent || engineLoading || isShutDown) return false
        if (_state.value == TTSState.PLAYING || _state.value == TTSState.PAUSED) return false
        if (_settings.value.engineId != SherpaOnnxEngine.ENGINE_ID) return false
        retryLoad = managerScope.launch { loadPreferredSherpa() }
        return true
    }

    // ── Engine switching ─────────────────────────────────────────

    /**
     * Switch to a different TTS engine.
     * Stops any current playback first.
     */
    fun switchEngine(engineId: String, onReady: () -> Unit = {}, onError: (String) -> Unit = {}) {
        if (engineId == _activeEngineId.value && activeEngine.isReady) {
            onReady()
            return
        }

        stop()

        val engine = when (engineId) {
            GoogleTTSEngine.ENGINE_ID -> googleEngine
            SherpaOnnxEngine.ENGINE_ID -> sherpaEngine
            else -> {
                onError("Unknown engine: $engineId")
                return
            }
        }

        // The user's own choice: it becomes the saved one and ends any fallback.
        val chosen = {
            activateEngine(engine)
            updateSettings { it.copy(engineId = engineId) }
            _fallback.value = null
            voiceNotices.acknowledge()
        }
        if (engine.isReady) {
            chosen()
            onReady()
        } else {
            _state.value = TTSState.LOADING
            val ready = {
                if (_state.value == TTSState.LOADING) _state.value = TTSState.IDLE
                chosen()
                onReady()
            }
            val failed = { error: String ->
                Logger.e("TTSManager", "Engine $engineId init failed: $error")
                _state.value = TTSState.ERROR
                onError(error)
            }
            if (engine is SherpaOnnxEngine) {
                // Model loading is slow native work: never on the main thread, and reuse the startup load.
                managerScope.launch {
                    try {
                        startupLoad?.join()
                        retryLoad?.join()
                        if (engine.isReady) {
                            handler.post { ready() }
                        } else {
                            guardedLoad(
                                load = { ok, err -> engine.initialize(ok, err) },
                                onReady = { handler.post { ready() } },
                                onError = { error -> handler.post { failed(error) } }
                            )
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        handler.post { if (_state.value == TTSState.LOADING) _state.value = TTSState.IDLE }
                        throw e
                    } finally {
                        if (isShutDown) runCatching { engine.shutdown() }
                    }
                }
            } else {
                guardedLoad(load = { ok, err -> engine.initialize(ok, err) }, onReady = ready, onError = failed)
            }
        }
    }

    private fun activateEngine(engine: TTSEngine) {
        activeEngine = engine
        _activeEngineId.value = engine.engineId
        _engineReady.value = true

        // Restore saved voice from preferences
        val savedVoiceName = _settings.value.voiceName
        if (savedVoiceName != null) {
            try {
                engine.setVoice(savedVoiceName)
                Logger.d("TTSManager", "Restored saved voice: $savedVoiceName")
            } catch (e: Exception) {
                Logger.w("TTSManager", "Failed to restore voice $savedVoiceName: ${e.message}")
            }
        }

        // Refresh voice list
        refreshVoiceList()
        Logger.d("TTSManager", "Active engine: ${engine.displayName}")
    }

    fun refreshVoiceList() {
        // Aggregate voices from ALL engines so the picker shows everything
        val allVoices = mutableListOf<VoiceInfo>()

        // Google voices — always include. getAvailableVoices() returns from
        // cachedVoices which stays valid even if the engine isn't "ready" for playback.
        val googleVoices = googleEngine.getAvailableVoices()
        allVoices.addAll(googleVoices)
        Logger.d("TTSManager", "Google voices: ${googleVoices.size}")

        // Sherpa voices — scan downloaded models even if engine isn't active
        val sherpaVoices = sherpaEngine.getAvailableVoices()
        allVoices.addAll(sherpaVoices)
        Logger.d("TTSManager", "Sherpa voices: ${sherpaVoices.size}")

        Logger.d("TTSManager", "Total voices: ${allVoices.size}")
        _availableVoices.value = allVoices

        // Update current voice
        _currentVoice.value = com.abhinavxt.novelforge.data.tts.resolveCurrentVoice(
            all = allVoices,
            activeCurrentId = activeEngine.getCurrentVoiceId(),
            activeEngineId = _activeEngineId.value,
            savedEngineId = _settings.value.engineId,
            savedVoiceId = _settings.value.voiceName
        )

        // Legacy Android Voice support
        if (activeEngine is GoogleTTSEngine) {
            _androidVoices.value = (activeEngine as GoogleTTSEngine).getAndroidVoices()
        } else {
            _androidVoices.value = emptyList()
        }
    }

    fun getAvailableEngines(): List<EngineOption> {
        val hasSherpaModels = modelManager.getDownloadedModelIds().isNotEmpty()
        return listOf(
            EngineOption(
                id = GoogleTTSEngine.ENGINE_ID,
                name = "System TTS (Google)",
                description = "Built-in Android voices",
                isAvailable = true
            ),
            EngineOption(
                id = SherpaOnnxEngine.ENGINE_ID,
                name = "On-Device Neural TTS",
                description = if (hasSherpaModels) "Piper, KittenTTS, Kokoro models"
                else "Download a model to enable",
                isAvailable = hasSherpaModels
            )
        )
    }

    // ── Settings persistence ─────────────────────────────────────

    private fun loadSavedSettings() {
        val speed = prefs.getFloat("tts_speed", 1.0f)
        val pitch = prefs.getFloat("tts_pitch", 1.0f)
        val voiceName = prefs.getString("tts_voice", null)
        val sentencePause = prefs.getLong("tts_sentence_pause", 0L)
        val paragraphPause = prefs.getLong("tts_paragraph_pause", 0L)
        val volume = prefs.getFloat("tts_volume", 1.0f)
        val engineId = knownEngineId(prefs.getString("tts_engine", GoogleTTSEngine.ENGINE_ID))
        val continueOnExit = prefs.getBoolean("tts_continue_on_exit", true)
        val highlightWords = prefs.getBoolean("tts_highlight_words", true)

        _settings.value = TTSSettings(
            speed = speed,
            pitch = pitch,
            voiceName = voiceName,
            sentencePauseMs = sentencePause,
            paragraphPauseMs = paragraphPause,
            volume = volume,
            engineId = engineId,
            continueOnExit = continueOnExit,
            highlightWords = highlightWords
        )
    }

    private fun updateSettings(change: (TTSSettings) -> TTSSettings) {
        synchronized(settingsLock) {
            _settings.value = change(_settings.value)
            saveSettings()
        }
    }

    /** Call only inside [updateSettings]. */
    private fun saveSettings() {
        prefs.edit()
            .putFloat("tts_speed", _settings.value.speed)
            .putFloat("tts_pitch", _settings.value.pitch)
            .putString("tts_voice", _settings.value.voiceName)
            .putLong("tts_sentence_pause", _settings.value.sentencePauseMs)
            .putLong("tts_paragraph_pause", _settings.value.paragraphPauseMs)
            .putFloat("tts_volume", _settings.value.volume)
            .putString("tts_engine", _settings.value.engineId)
            .putBoolean("tts_continue_on_exit", _settings.value.continueOnExit)
            .putBoolean("tts_highlight_words", _settings.value.highlightWords)
            .apply()
    }

    // ── Text parsing (unchanged from original) ───────────────────

    private fun parseTextIntoSegments(text: String, cast: VoiceCast?): List<TextSegment> {
        val pieces = com.abhinavxt.novelforge.data.tts.Dialogue.pieces(
            text, cast?.characters?.keys?.toList().orEmpty(), voiced = cast?.enabled == true
        )
        val lastParagraph = pieces.lastOrNull()?.paragraph ?: 0
        // The same paragraph split Dialogue makes; each piece is a trimmed slice of its paragraph, in order.
        val paragraphs = text.split(Regex("\n\n+|\n")).map { it.trim() }.filter { it.isNotBlank() }
        var cursorParagraph = -1
        var cursor = 0
        return pieces.map {
            if (it.paragraph != cursorParagraph) { cursorParagraph = it.paragraph; cursor = 0 }
            val at = paragraphs.getOrNull(it.paragraph)?.indexOf(it.text, cursor) ?: -1
            if (at >= 0) cursor = at + it.text.length
            TextSegment(
                text = it.text,
                paragraphIndex = it.paragraph,
                sentenceIndexInParagraph = it.sentence,
                isParagraphEnd = it.paragraphEnd && it.paragraph != lastParagraph,
                voice = cast?.voiceFor(it) ?: "",
                offsetInParagraph = at
            )
        }
    }

    // ── Playback control ─────────────────────────────────────────

    fun speakText(
        text: String,
        startFromParagraph: Int = 0,
        novelTitle: String = "",
        chapterTitle: String = "",
        coverUrl: String? = null,
        /**
         * Identity of the chapter being spoken. Optional so exporting
         * and preview callers can pass text alone, but without it this
         * class can neither advance nor save — the reader supplies it.
         */
        novelId: String? = null,
        chapterId: String? = null,
        chapterUrl: String? = null,
        chapterNumber: Int = 0,
        onComplete: (() -> Unit)? = null
    ) {
        // Before the startup-load wait below: the audiobook must stop on the tap, not when the model is ready.
        pauseAudiobook()
        val loading = startupLoad
        if (loading != null && loading.isActive) {
            // The user's engine is still loading: wait for it so the first line is not spoken by the wrong one.
            _state.value = TTSState.LOADING
            pendingSpeak?.cancel()
            pendingSpeak = managerScope.launch {
                loading.join()
                val self = coroutineContext[kotlinx.coroutines.Job]
                handler.post {
                    // A stop() or a newer speakText() since the post supersedes this request.
                    if (pendingSpeak !== self) return@post
                    pendingSpeak = null
                    speakText(text, startFromParagraph, novelTitle, chapterTitle, coverUrl,
                        novelId, chapterId, chapterUrl, chapterNumber, onComplete)
                }
            }
            return
        }
        // A direct request replaces any parked one.
        pendingSpeak?.cancel()
        pendingSpeak = null
        if (!activeEngine.isReady) {
            Logger.e("TTSManager", "Active engine not ready")
            if (_state.value == TTSState.LOADING) _state.value = TTSState.IDLE
            return
        }

        // Use stopPlaybackOnly() instead of stop() — preserves the sleep timer.
        // User might set a 30-min timer THEN press play. The old code called stop()
        // here which cancelled the timer before playback even started.
        stopPlaybackOnly()
        _shouldAutoContinue.value = false

        // Save metadata for notification
        if (novelTitle.isNotBlank()) nowPlayingNovelTitle = novelTitle
        if (chapterTitle.isNotBlank()) nowPlayingChapterTitle = chapterTitle
        if (coverUrl != null) nowPlayingCoverUrl = coverUrl

        val castVoices = castVoices()
        castKind = castVoices?.kind
        castNarrator = castVoices?.narrator
        segments = parseTextIntoSegments(text, novelId?.let { castFor(it, castVoices) })

        if (segments.isEmpty()) {
            Logger.e("TTSManager", "No sentences to speak")
            // Reset rather than fall out: auto-advance sets LOADING before
            // calling in, and leaving it there on an empty chapter would
            // show a spinner over playback that is never going to start.
            _state.value = TTSState.IDLE
            return
        }

        val startIndex = if (startFromParagraph > 0) {
            segments.indexOfFirst { it.paragraphIndex >= startFromParagraph }.takeIf { it >= 0 } ?: 0
        } else {
            0
        }

        Logger.d("TTSManager", "Speaking ${segments.size} segments from paragraph $startFromParagraph (index $startIndex)")

        currentIndex = startIndex
        _currentSentenceIndex.value = currentIndex

        val startSegment = segments.getOrNull(currentIndex)
        _currentParagraphIndex.value = startSegment?.paragraphIndex ?: 0
        _currentSentenceInParagraph.value = startSegment?.sentenceIndexInParagraph ?: 0

        session = if (novelId != null && chapterId != null) {
            PlaybackSession(novelId, chapterId, chapterUrl.orEmpty(), chapterNumber)
        } else {
            null
        }
        _nowPlaying.value = session
        lastPersistedParagraph = -1

        onChapterComplete = onComplete
        _state.value = TTSState.LOADING

        lastPushedChapter = null
        TTSForegroundService.start(
            context,
            nowPlayingNovelTitle.ifBlank { "Novel Forge" },
            nowPlayingChapterTitle,
            nowPlayingCoverUrl
        )

        speakCurrentSentence()
    }

    fun autoContinueIfNeeded(
        text: String,
        startFromParagraph: Int = 0,
        novelTitle: String = "",
        chapterTitle: String = "",
        coverUrl: String? = null,
        novelId: String? = null,
        chapterId: String? = null,
        chapterUrl: String? = null,
        chapterNumber: Int = 0,
        onComplete: (() -> Unit)? = null
    ) {
        if (_shouldAutoContinue.value) {
            Logger.d("TTSManager", "Auto-continuing TTS for new chapter")
            // Named args: speakText gained a coverUrl parameter before
            // onComplete, so a positional call would bind the lambda to it.
            speakText(
                text = text,
                startFromParagraph = startFromParagraph,
                novelTitle = novelTitle,
                chapterTitle = chapterTitle,
                coverUrl = coverUrl,
                novelId = novelId,
                chapterId = chapterId,
                chapterUrl = chapterUrl,
                chapterNumber = chapterNumber,
                onComplete = onComplete
            )
        }
    }

    fun resetAutoContinue() {
        _shouldAutoContinue.value = false
    }

    private fun speakCurrentSentence() {
        if (currentIndex >= segments.size) return

        val segment = segments[currentIndex]
        // Text replacements, then the pronunciation dictionary
        val textToSpeak = spokenText(segment.text)
        if (textToSpeak.isBlank()) {
            // Everything in it was removed (a replacement that deletes a
            // site watermark, say). Move on rather than hand an engine an
            // empty utterance, which some never report as done.
            handler.post {
                if (_state.value == TTSState.PLAYING || _state.value == TTSState.LOADING) onUtteranceDone()
            }
            return
        }
        Logger.d("TTSManager", "Speaking sentence $currentIndex: ${segment.text.take(50)}...")

        val s = _settings.value
        val active = activeEngine  // read once: a late engine switch must not split preparation and playback
        when (val engine = active) {
            is SherpaOnnxEngine -> sherpaLine(textToSpeak, segment.voice, engine).let {
                engine.setSpeakerId(it.speaker)
                engine.setCastModel(it.model)
            }
            is GoogleTTSEngine -> engine.useVoiceForNextUtterance(
                segment.voice.takeIf {
                    castKind == CastKind.GOOGLE_VOICE && !isNarratorVoice(it) && it != engine.getCurrentVoiceId()
                }
            )
            else -> Unit
        }

        // Word highlight: only system TTS reports word ranges; map them from the spoken text back to the paragraph.
        _currentWordRange.value = null
        val wordMap = if (s.highlightWords && active is GoogleTTSEngine && segment.offsetInParagraph >= 0) {
            SpokenOffsetMap.build(segment.text, textToSpeak)
        } else null
        val spokenIndex = currentIndex
        active.setOnRangeListener(
            if (wordMap == null) null
            else { start, end ->
                if (spokenIndex == currentIndex && _state.value == TTSState.PLAYING) {
                    _currentWordRange.value = wordMap.toDisplay(start, end)
                        ?.let { (it.first + segment.offsetInParagraph)..(it.last + segment.offsetInParagraph) }
                }
            }
        )

        active.speak(
            text = textToSpeak,
            utteranceId = "sentence_$currentIndex",
            speed = s.speed,
            pitch = s.pitch,
            volume = s.volume,
            onStart = {
                _state.value = TTSState.PLAYING
                // Update notification with progress
                val progress = "${currentIndex + 1}/${segments.size}"
                val subtitle = if (nowPlayingChapterTitle.isNotBlank()) {
                    "$nowPlayingChapterTitle  •  $progress"
                } else {
                    "Sentence $progress"
                }
                TTSForegroundService.updateNotification(
                    context,
                    nowPlayingNovelTitle.ifBlank { "Novel Forge" },
                    subtitle,
                    isPlaying = true,
                    chapter = nowPlayingChapterTitle,
                    coverUrl = nowPlayingCoverUrl
                )
                if (lastPushedChapter != nowPlayingChapterTitle) {
                    lastPushedChapter = nowPlayingChapterTitle
                    TTSForegroundService.refreshMetadata(context)
                }
                // Pre-generate the next sentence while this one plays
                pregenerateNextSentences()
            },
            onDone = {
                onUtteranceDone()
            },
            onError = { error ->
                Logger.e("TTSManager", "Utterance error: $error")
                _state.value = TTSState.ERROR
            }
        )
    }

    /**
     * Pre-generate upcoming sentences' audio while current one plays.
     * Only works with SherpaOnnxEngine (on-device TTS). Google TTS handles
     * its own buffering internally.
     */
    private fun pregenerateNextSentences() {
        val sherpaEngine = activeEngine as? SherpaOnnxEngine ?: return
        val count = sherpaEngine.getLookAheadCount()
        val startIdx = currentIndex + 1
        val endIdx = minOf(startIdx + count, segments.size)

        if (startIdx >= segments.size) return

        // The same text speakCurrentSentence will send, so the cache hits.
        val upcoming = segments.subList(startIdx, endIdx).map { sherpaLine(spokenText(it.text), it.voice, sherpaEngine) }.filter { it.text.isNotBlank() }
        val s = _settings.value

        sherpaEngine.pregenerateBatchAsync(
            sentences = upcoming,
            speed = s.speed
        )
    }

    private fun onUtteranceDone() {
        _currentWordRange.value = null
        val currentSegment = segments.getOrNull(currentIndex)
        currentIndex++
        _currentSentenceIndex.value = currentIndex

        if (currentIndex < segments.size) {
            // Update paragraph tracking
            val nextSegment = segments[currentIndex]
            _currentParagraphIndex.value = nextSegment.paragraphIndex
            _currentSentenceInParagraph.value = nextSegment.sentenceIndexInParagraph
            persistProgress(nextSegment.paragraphIndex)

            // Apply pause between sentences/paragraphs
            val pauseMs = if (currentSegment?.isParagraphEnd == true) {
                _settings.value.paragraphPauseMs
            } else if (currentSegment?.paragraphIndex == nextSegment.paragraphIndex &&
                currentSegment.sentenceIndexInParagraph == nextSegment.sentenceIndexInParagraph
            ) {
                0L   // a quote and its tag are one sentence
            } else {
                _settings.value.sentencePauseMs
            }

            if (pauseMs > 0) {
                pauseRunnable = Runnable {
                    if (_state.value == TTSState.PLAYING) {
                        speakCurrentSentence()
                    }
                }
                handler.postDelayed(pauseRunnable!!, pauseMs)
            } else {
                speakCurrentSentence()
            }
        } else {
            // Chapter complete
            if (_sleepTimerMode.value == SleepTimerMode.END_OF_CHAPTER) {
                // Sleep timer: stop after this chapter
                Logger.d("TTSManager", "Sleep timer: stopping at end of chapter")
                cancelSleepTimer()
                stop()
            } else {
                advanceToNextChapter()
            }
        }
    }

    /**
     * Moves to the next downloaded chapter without any help from the UI.
     *
     * The reader composable used to own this, so playback died at the
     * first chapter boundary after Android destroyed the Activity —
     * the service, wake lock, and session were all still healthy, but
     * the only code that knew how to fetch the next chapter had been
     * torn down with the composition.
     *
     * Three outcomes: the next chapter is downloaded and plays; there
     * is no next chapter, so the novel is finished and the service
     * shuts down cleanly; or the next chapter exists but isn't
     * downloaded, which is the one case this class can't resolve on
     * its own — [handOffToUi] leaves the auto-continue flag raised so
     * the reader can fetch it if it happens to be on screen.
     */
    private fun advanceToNextChapter() {
        val current = session
        val repo = repository
        if (current == null || repo == null) {
            handOffToUi()
            return
        }
        _state.value = TTSState.LOADING
        managerScope.launch {
            val next = runCatching {
                val chapters = repo.getChaptersOnce(current.novelId)
                val idx = chapters.indexOfFirst { it.id == current.chapterId }
                if (idx >= 0) chapters.getOrNull(idx + 1) else null
            }.getOrNull()

            val content = next?.let {
                runCatching { repo.getDownloadedChapterContent(it.id) }.getOrNull()
            }

            handler.post {
                when {
                    next == null -> {
                        Logger.d("TTSManager", "End of novel reached; stopping playback")
                        stop()
                    }
                    content.isNullOrBlank() -> {
                        Logger.d("TTSManager", "Next chapter not downloaded; handing off")
                        handOffToUi()
                    }
                    else -> speakText(
                        text = content,
                        novelTitle = nowPlayingNovelTitle,
                        chapterTitle = next.title,
                        coverUrl = nowPlayingCoverUrl,
                        novelId = current.novelId,
                        chapterId = next.id,
                        chapterUrl = next.url,
                        chapterNumber = next.number,
                        onComplete = onChapterComplete
                    )
                }
            }
        }
    }

    /**
     * Stops short of the next chapter and says so. The notification is
     * refreshed deliberately: leaving it frozen mid-sentence is what
     * made a stalled queue look like a playing one.
     */
    private fun handOffToUi() {
        _state.value = TTSState.IDLE
        _shouldAutoContinue.value = true
        TTSForegroundService.updateNotification(
            context,
            nowPlayingNovelTitle.ifBlank { "Novel Forge" },
            "Waiting for the next chapter",
            isPlaying = false,
            chapter = nowPlayingChapterTitle,
            coverUrl = nowPlayingCoverUrl
        )
        onChapterComplete?.invoke()
    }

    /**
     * Writes the listening position, at most once per paragraph.
     *
     * Forward-only: the reader's scroll observer writes to the same row,
     * and while both are live they'd otherwise trade the bookmark back
     * and forth. Whichever is further ahead wins, so glancing back at an
     * earlier paragraph mid-playback can't rewind what you've heard.
     */
    private fun persistProgress(paragraphIndex: Int) {
        if (paragraphIndex == lastPersistedParagraph) return
        lastPersistedParagraph = paragraphIndex
        val current = session ?: return
        val repo = repository ?: return
        managerScope.launch {
            runCatching {
                repo.saveReadingProgressForward(
                    novelId = current.novelId,
                    chapterId = current.chapterId,
                    chapterNumber = current.chapterNumber,
                    paragraphIndex = paragraphIndex
                )
            }.onFailure { Logger.w("TTSManager", "Progress save failed: ${it.message}") }
        }
    }

    private fun cancelPendingPause() {
        pauseRunnable?.let { handler.removeCallbacks(it) }
        pauseRunnable = null
    }

    override fun pause() {
        // LOADING with a sentence in hand means Sherpa is still generating it; stopping cancels it before it starts.
        val loadingSentence = _state.value == TTSState.LOADING && pendingSpeak == null && currentIndex < segments.size
        if (_state.value == TTSState.PLAYING || loadingSentence) {
            cancelPendingPause()
            activeEngine.stop()
            _currentWordRange.value = null
            _state.value = TTSState.PAUSED
        }
    }

    /** D4 fallback: audio focus does not reliably displace the audiobook inside one app. Pausing never starts the other player, so no loop. */
    private fun pauseAudiobook() {
        handler.post {
            (context.applicationContext as? com.abhinavxt.novelforge.NovelReaderApplication)
                ?.audiobookPlayerIfCreated?.takeIf { it.isPlaying() }?.pause()
        }
    }

    override fun resume() {
        if (_state.value == TTSState.PAUSED) {
            pauseAudiobook()
            speakCurrentSentence()
        }
    }

    /**
     * Stops current playback without touching the sleep timer.
     *
     * Used internally by [speakText] when starting new playback — the user
     * might set a 30-min timer, then press play, or auto-continue to the
     * next chapter. In all these cases the timer should keep running.
     *
     * The public [stop] method (below) cancels the timer because that
     * represents the user explicitly stopping TTS.
     */
    private fun stopPlaybackOnly() {
        cancelPendingPause()
        pendingSpeak?.cancel()
        pendingSpeak = null
        activeEngine.stop()
        _currentWordRange.value = null
        currentIndex = 0
        _currentSentenceIndex.value = 0
        _currentParagraphIndex.value = 0
        _currentSentenceInParagraph.value = 0
        segments = emptyList()
        _state.value = TTSState.IDLE
        _shouldAutoContinue.value = false
        session = null
        _nowPlaying.value = null
        lastPersistedParagraph = -1
        nowPlayingNovelTitle = ""
        nowPlayingChapterTitle = ""
        nowPlayingCoverUrl = null
        lastPushedChapter = null
        TTSForegroundService.stop(context)
    }

    fun stop() {
        cancelPendingPause()
        pendingSpeak?.cancel()
        pendingSpeak = null
        cancelSleepTimerInternal()
        _sleepTimerMode.value = SleepTimerMode.NONE
        _sleepTimerRemainingMs.value = 0L
        activeEngine.stop()
        _currentWordRange.value = null
        currentIndex = 0
        _currentSentenceIndex.value = 0
        _currentParagraphIndex.value = 0
        _currentSentenceInParagraph.value = 0
        segments = emptyList()
        _state.value = TTSState.IDLE
        _shouldAutoContinue.value = false
        nowPlayingNovelTitle = ""
        nowPlayingChapterTitle = ""
        nowPlayingCoverUrl = null
        lastPushedChapter = null

        TTSForegroundService.stop(context)
    }

    fun skipToNext() {
        if (currentIndex < segments.size - 1) {
            cancelPendingPause()
            activeEngine.stop()
            currentIndex++
            _currentSentenceIndex.value = currentIndex

            val segment = segments[currentIndex]
            _currentParagraphIndex.value = segment.paragraphIndex
            _currentSentenceInParagraph.value = segment.sentenceIndexInParagraph

            speakCurrentSentence()
        }
    }

    fun skipToPrevious() {
        if (currentIndex > 0) {
            cancelPendingPause()
            activeEngine.stop()
            currentIndex--
            _currentSentenceIndex.value = currentIndex

            val segment = segments[currentIndex]
            _currentParagraphIndex.value = segment.paragraphIndex
            _currentSentenceInParagraph.value = segment.sentenceIndexInParagraph

            speakCurrentSentence()
        }
    }

    // ── Settings setters ─────────────────────────────────────────

    fun setHighlightWords(enabled: Boolean) {
        updateSettings { it.copy(highlightWords = enabled) }
        if (!enabled) _currentWordRange.value = null
    }

    /**
     * Persisted immediately so the value survives even if the process is
     * killed before the next save, which for a background-audio app is a
     * realistic thing to happen.
     */
    fun setContinueOnExit(enabled: Boolean) {
        updateSettings { it.copy(continueOnExit = enabled) }
    }

    fun setSpeed(speed: Float) {
        updateSettings { it.copy(speed = speed.coerceIn(0.5f, 2.0f)) }

        if (_state.value == TTSState.PLAYING) {
            activeEngine.stop()
            speakCurrentSentence()
        }
    }

    fun setPitch(pitch: Float) {
        updateSettings { it.copy(pitch = pitch.coerceIn(0.5f, 2.0f)) }

        if (_state.value == TTSState.PLAYING) {
            activeEngine.stop()
            speakCurrentSentence()
        }
    }

    /** Chapter export format: "wav" (default) or "aac" (.m4a). Read when an export starts. */
    var exportFormat: String
        get() = prefs.getString("tts_export_format", "wav") ?: "wav"
        set(value) { prefs.edit().putString("tts_export_format", value).apply() }

    /** Observable [exportFormat]; also follows writes made by a backup restore. */
    private val _exportFormat = MutableStateFlow(exportFormat)
    val exportFormatFlow: StateFlow<String> = _exportFormat.asStateFlow()
    private val exportFormatListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "tts_export_format") _exportFormat.value = exportFormat
    }.also { prefs.registerOnSharedPreferenceChangeListener(it) }

    fun setSentencePause(pauseMs: Long) {
        updateSettings { it.copy(sentencePauseMs = pauseMs.coerceIn(0L, 2000L)) }
    }

    fun setParagraphPause(pauseMs: Long) {
        updateSettings { it.copy(paragraphPauseMs = pauseMs.coerceIn(0L, 3000L)) }
    }

    override fun setVolume(volume: Float) {
        updateSettings { it.copy(volume = volume.coerceIn(0f, 1f)) }

        if (_state.value == TTSState.PLAYING) {
            activeEngine.stop()
            speakCurrentSentence()
        }
    }

    // ── Sleep timer controls ────────────────────────────────────

    /**
     * Set the sleep timer mode. Cancels any existing timer first.
     *
     * - NONE: no timer
     * - END_OF_CHAPTER: TTS stops when the current chapter finishes
     * - TIMED_*: TTS stops after the specified duration, with a
     *   countdown that updates [sleepTimerRemainingMs] every second
     */
    fun setSleepTimer(mode: SleepTimerMode) {
        cancelSleepTimerInternal()
        _sleepTimerMode.value = mode

        if (mode.durationMs > 0) {
            // Timed mode — schedule stop + start countdown
            sleepTimerEndTimeMs = System.currentTimeMillis() + mode.durationMs
            _sleepTimerRemainingMs.value = mode.durationMs

            // The actual stop runnable
            sleepTimerRunnable = Runnable {
                Logger.d("TTSManager", "Sleep timer expired — stopping TTS")
                cancelSleepTimer()
                stop()
            }
            handler.postDelayed(sleepTimerRunnable!!, mode.durationMs)

            // Countdown ticker — updates remaining time every second for UI display
            startCountdownTicker()

            Logger.d("TTSManager", "Sleep timer set: ${mode.label}")
        } else if (mode == SleepTimerMode.END_OF_CHAPTER) {
            Logger.d("TTSManager", "Sleep timer: will stop at end of chapter")
        }
    }

    /**
     * Cancel the sleep timer and reset to NONE.
     */
    fun cancelSleepTimer() {
        cancelSleepTimerInternal()
        _sleepTimerMode.value = SleepTimerMode.NONE
        _sleepTimerRemainingMs.value = 0L
        Logger.d("TTSManager", "Sleep timer cancelled")
    }

    private fun cancelSleepTimerInternal() {
        sleepTimerRunnable?.let { handler.removeCallbacks(it) }
        sleepTimerRunnable = null
        sleepTimerCountdownRunnable?.let { handler.removeCallbacks(it) }
        sleepTimerCountdownRunnable = null
        sleepTimerEndTimeMs = 0L
    }

    private fun startCountdownTicker() {
        sleepTimerCountdownRunnable = object : Runnable {
            override fun run() {
                val remaining = sleepTimerEndTimeMs - System.currentTimeMillis()
                if (remaining > 0) {
                    _sleepTimerRemainingMs.value = remaining
                    handler.postDelayed(this, 1000L)
                } else {
                    _sleepTimerRemainingMs.value = 0L
                }
            }
        }
        handler.post(sleepTimerCountdownRunnable!!)
    }

    // ── Voice selection ──────────────────────────────────────────

    fun setVoice(voiceInfo: VoiceInfo) {
        // If the voice belongs to a different engine, switch first
        if (voiceInfo.engineId.isNotBlank() && voiceInfo.engineId != _activeEngineId.value) {
            Logger.d("TTSManager", "Voice belongs to ${voiceInfo.engineId}, switching engine…")
            switchEngine(
                engineId = voiceInfo.engineId,
                onReady = {
                    applyVoice(voiceInfo)
                },
                onError = { error ->
                    Logger.e("TTSManager", "Engine switch failed: $error")
                }
            )
        } else {
            applyVoice(voiceInfo)
        }
    }

    private fun applyVoice(voiceInfo: VoiceInfo) {
        activeEngine.setVoice(voiceInfo.id)
        _currentVoice.value = voiceInfo
        updateSettings { settingsAfterVoicePick(it, voiceInfo.id, _activeEngineId.value) }
        // The user's own pick replaces the voice that could not be loaded.
        _fallback.value = null
        voiceNotices.acknowledge()
        Logger.d("TTSManager", "Voice set to: ${voiceInfo.displayName}")

        if (_state.value == TTSState.PLAYING) {
            activeEngine.stop()
            speakCurrentSentence()
        }
    }

    /**
     * Legacy voice setter for backward compatibility with existing UI
     * that passes Android [Voice] objects directly.
     */
    fun setVoice(voice: Voice) {
        if (activeEngine is GoogleTTSEngine) {
            (activeEngine as GoogleTTSEngine).setAndroidVoice(voice)
            updateSettings { settingsAfterVoicePick(it, voice.name, GoogleTTSEngine.ENGINE_ID) }
            _fallback.value = null
            voiceNotices.acknowledge()

            val displayName = (activeEngine as GoogleTTSEngine).getVoiceDisplayName(voice)
            _currentVoice.value = VoiceInfo(
                id = voice.name,
                displayName = displayName,
                isDownloaded = true,
                engineId = GoogleTTSEngine.ENGINE_ID
            )

            if (_state.value == TTSState.PLAYING) {
                activeEngine.stop()
                speakCurrentSentence()
            }
        }
    }

    /**
     * Legacy helper for existing voice picker that uses [Voice] display names.
     */
    fun getVoiceDisplayName(voice: Voice): String {
        return if (activeEngine is GoogleTTSEngine) {
            (activeEngine as GoogleTTSEngine).getVoiceDisplayName(voice)
        } else {
            voice.name
        }
    }

    // ── Lifecycle ────────────────────────────────────────────────

    fun shutdown() {
        isShutDown = true
        cancelPendingPause()
        managerScope.cancel()
        googleEngine.shutdown()
        if (sherpaEngine.isReady) {
            sherpaEngine.shutdown()
        }
        TTSForegroundService.stop(context)
    }

    // ── Query helpers ────────────────────────────────────────────

    override fun isPlaying(): Boolean = _state.value == TTSState.PLAYING

    fun getSentenceCount(): Int = segments.size

    fun getCurrentEngineName(): String = activeEngine.displayName
}

/**
 * Engine option shown in the engine picker UI.
 */
data class EngineOption(
    val id: String,
    val name: String,
    val description: String,
    val isAvailable: Boolean
)