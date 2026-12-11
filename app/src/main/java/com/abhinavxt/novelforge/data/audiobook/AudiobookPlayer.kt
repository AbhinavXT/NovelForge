package com.abhinavxt.novelforge.data.audiobook

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.PowerManager
import android.os.SystemClock
import com.abhinavxt.novelforge.data.SleepTimerMode
import com.abhinavxt.novelforge.data.UserFacingException
import com.abhinavxt.novelforge.data.tts.AudioFocusHelper
import com.abhinavxt.novelforge.data.tts.FocusTarget
import com.abhinavxt.novelforge.util.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class AudiobookPlaybackState(
    val bookId: String? = null, val title: String = "", val chapters: List<AudioChapter> = emptyList(),
    val chapterIndex: Int = 0, val trackIndex: Int = 0, val positionMs: Long = 0, val durationMs: Long = 0,
    val isPlaying: Boolean = false, val isLoading: Boolean = false, val speed: Float = 1f,
    val sleepTimer: SleepTimerMode = SleepTimerMode.NONE, val sleepRemainingMs: Long = 0, val error: String? = null,
)

/**
 * App-scoped audiobook player. Every public method must be called on the main thread: MediaPlayer
 * needs one thread, and all of its callbacks arrive here. Only file/DB work leaves it (via the repository).
 */
class AudiobookPlayer(
    private val context: Context,
    private val repo: AudiobookRepository,
) : FocusTarget {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow(AudiobookPlaybackState())
    val state: StateFlow<AudiobookPlaybackState> = _state.asStateFlow()

    /** T7: the service sets this; called on every play (must be idempotent) with true when playback starts, false when the player stops or fails. */
    var serviceHook: ((start: Boolean) -> Unit)? = null

    // One thread so saves land in call order.
    @OptIn(ExperimentalCoroutinesApi::class)
    private val saveDispatcher = Dispatchers.IO.limitedParallelism(1)

    private val focus = AudioFocusHelper(context, this)
    private var book: ResolvedBook? = null
    private var current: MediaPlayer? = null
    private var prepared = false
    private var wantPlay = false
    private var nextPlayer: MediaPlayer? = null
    private var nextReady = false
    private var volume = 1f
    private var openGen = 0
    private var ticker: Job? = null
    private var sleepJob: Job? = null
    private var lastSaveAt = 0L
    /** Chapter the END_OF_CHAPTER timer was armed on; moves only on a user seek/jump, never on a natural hand-over. */
    private var eocChapter = 0

    // region open / close

    suspend fun open(bookId: String, autoPlay: Boolean = true) = withContext(Dispatchers.Main.immediate) {
        // Already loaded (or loading): keep position, play/pause state, speed and timer. Only a failed load retries.
        if (_state.value.bookId == bookId && (current != null || _state.value.isLoading)) return@withContext
        val gen = ++openGen
        if (book != null) saveNow() // keep the old book's position before it is released
        releaseAll()
        _state.value = AudiobookPlaybackState(bookId = bookId, isLoading = true)
        val entity = repo.get(bookId)
        if (gen != openGen) return@withContext
        if (entity == null) return@withContext fail("This audiobook is no longer in your library.", gen)
        _state.update { it.copy(title = entity.title) }
        val resolved = try {
            AudiobookSource.resolve(context, entity.rootUri, entity.isFolder)
        } catch (e: CancellationException) {
            throw e
        } catch (e: UserFacingException) {
            return@withContext fail(e.message ?: "Couldn't open this audiobook.", gen)
        }
        if (gen != openGen) return@withContext
        book = resolved
        // D5: resume by track uri so folder edits do not shift the position.
        val found = resolved.tracks.indexOfFirst { it.uri == entity.trackUri }
        val track = found.coerceAtLeast(0)
        val pos = if (found >= 0) entity.positionMs else 0L
        volume = 1f
        _state.update {
            it.copy(chapters = resolved.chapters, speed = entity.speed.coerceIn(MIN_SPEED, MAX_SPEED))
        }
        loadTrack(track, pos, autoPlay)
    }

    fun stop() {
        openGen++ // drops any in-flight open
        saveNow()
        releaseAll()
        _state.value = AudiobookPlaybackState()
        serviceHook?.invoke(false) // T7: stop the service
    }

    // endregion

    // region transport

    fun play() {
        val p = current
        if (p == null) {
            // Nothing loaded (released after an error or a failed load): reopen from the start.
            val s = _state.value
            val id = s.bookId
            if (id != null && s.error == null && !s.isLoading) scope.launch { open(id, true) }
            return
        }
        if (!prepared) { wantPlay = true; return }
        if (!_state.value.isPlaying) startPlayback(p)
    }

    override fun pause() {
        wantPlay = false
        val p = current ?: return
        if (!prepared || !_state.value.isPlaying) return
        runCatching { p.pause() }
        ticker?.cancel()
        sleepJob?.cancel() // timed countdown waits while paused; remaining is kept in state
        val pos = position(p)
        _state.update { it.copy(isPlaying = false, positionMs = pos) }
        publishPosition(pos) // also refreshes the chapter, so the Audio tab row is not a tick behind
        saveNow()
    }

    override fun resume() = play()
    override fun isPlaying(): Boolean = _state.value.isPlaying
    override fun setVolume(volume: Float) {
        this.volume = volume
        runCatching { current?.setVolume(volume, volume) }
    }

    /** T7: lets the service persist the position when the task is removed while playing. */
    fun savePosition() = saveNow()

    fun toggle() = if (_state.value.isPlaying) pause() else play()

    fun seekTo(ms: Long) {
        val p = current ?: return
        if (!prepared) return
        val target = ms.coerceIn(0, _state.value.durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE)
        runCatching { p.seekTo(target.toInt()) }
        publishPosition(target)
        saveNow()
    }

    fun skip(deltaMs: Long) {
        val p = current ?: return
        if (!prepared) return
        val s = _state.value
        val pos = position(p)
        val t = AudiobookMath.skipTarget(pos, deltaMs, s.durationMs)
        val next = s.trackIndex + t.step
        if (t.step == 0 || next !in 0 until (book?.tracks?.size ?: 0)) {
            seekTo(if (t.step == 0) t.ms else if (t.step < 0) 0 else s.durationMs)
        } else {
            saveNow()
            loadTrack(next, 0, wantPlay || s.isPlaying, carryMs = t.step * t.ms)
        }
    }

    fun jumpToChapter(index: Int) {
        val b = book ?: return
        val c = b.chapters.getOrNull(index) ?: return
        val play = wantPlay || _state.value.isPlaying
        if (c.trackIndex == _state.value.trackIndex && prepared) {
            seekTo(c.startMs)
        } else {
            saveNow()
            loadTrack(c.trackIndex, c.startMs, play)
        }
    }

    fun nextChapter() = jumpToChapter(_state.value.chapterIndex + 1)

    fun previousChapter() {
        val p = current
        val pos = if (p != null && prepared) position(p) else _state.value.positionMs
        jumpToChapter(AudiobookMath.previousChapterTarget(_state.value.chapters, _state.value.chapterIndex, pos))
    }

    fun setSpeed(speed: Float) {
        val s = speed.coerceIn(MIN_SPEED, MAX_SPEED)
        _state.update { it.copy(speed = s) }
        // Applied only while playing: setPlaybackParams on a paused player can start it on some devices.
        current?.takeIf { prepared && _state.value.isPlaying }?.let { applySpeed(it) }
        saveNow()
    }

    // endregion

    // region sleep timer (D6)

    fun setSleepTimer(mode: SleepTimerMode) {
        sleepJob?.cancel()
        _state.update { it.copy(sleepTimer = mode, sleepRemainingMs = mode.durationMs) }
        eocChapter = _state.value.chapterIndex
        if (mode == SleepTimerMode.END_OF_CHAPTER) {
            // No gapless hand-over: the next track must not start by itself.
            runCatching { current?.setNextMediaPlayer(null) }
            nextPlayer?.let(::releasePlayer); nextPlayer = null; nextReady = false
        } else if (prepared) {
            prepareNext()
        }
        if (_state.value.isPlaying) startSleepCountdown()
    }

    private fun startSleepCountdown() {
        val mode = _state.value.sleepTimer
        val remaining = _state.value.sleepRemainingMs
        sleepJob?.cancel()
        if (mode.durationMs <= 0 || remaining <= 0) return
        val deadline = SystemClock.elapsedRealtime() + remaining
        sleepJob = scope.launch {
            while (true) {
                val left = AudiobookMath.sleepRemainingMs(deadline, SystemClock.elapsedRealtime())
                _state.update { it.copy(sleepRemainingMs = left) }
                if (left <= 0) break
                delay(minOf(1_000L, left))
            }
            sleepFired()
        }
    }

    private fun sleepFired() {
        sleepJob?.cancel()
        _state.update { it.copy(sleepTimer = SleepTimerMode.NONE, sleepRemainingMs = 0) }
        pause()
    }

    // endregion

    // region MediaPlayer plumbing

    /** [carryMs] is a skip that overflowed the previous track: + into this one from its start, - back from its end (needs the duration). */
    private fun loadTrack(index: Int, startMs: Long, play: Boolean, carryMs: Long = 0, userInitiated: Boolean = true) {
        val b = book ?: return
        releasePlayers()
        wantPlay = play
        _state.update {
            it.copy(
                trackIndex = index, positionMs = startMs, durationMs = 0, isLoading = true, isPlaying = false,
                chapterIndex = AudiobookMath.chapterAt(b.chapters, index, startMs), error = null
            )
        }
        if (userInitiated) eocChapter = _state.value.chapterIndex
        val mp = createPlayer(index) ?: return fail("Couldn't play this audio file.")
        current = mp
        mp.setOnPreparedListener {
            if (current !== it) return@setOnPreparedListener
            val dur = it.duration.toLong().coerceAtLeast(0)
            var start = startMs
            if (carryMs != 0L) {
                val t = AudiobookMath.skipTarget(if (carryMs > 0) 0 else dur, carryMs, dur)
                val next = index + t.step
                if (t.step != 0 && next in 0 until b.tracks.size) {
                    loadTrack(next, 0, wantPlay, carryMs = t.step * t.ms, userInitiated = userInitiated)
                    return@setOnPreparedListener
                }
                start = if (t.step == 0) t.ms else if (t.step < 0) 0 else dur
            }
            prepared = true
            if (start > 0) runCatching { it.seekTo(start.toInt()) }
            _state.update { s ->
                s.copy(isLoading = false, durationMs = dur, positionMs = start, chapterIndex = AudiobookMath.chapterAt(b.chapters, index, start))
            }
            if (userInitiated) eocChapter = _state.value.chapterIndex
            if (wantPlay) startPlayback(it)
            prepareNext()
        }
        runCatching { mp.prepareAsync() }.onFailure { fail("Couldn't play this audio file.") }
    }

    private fun createPlayer(index: Int): MediaPlayer? {
        val uriString = book?.tracks?.getOrNull(index)?.uri ?: return null
        val uri = if (uriString.startsWith("content:") || uriString.startsWith("file:")) Uri.parse(uriString)
        else Uri.fromFile(File(uriString))
        val mp = MediaPlayer()
        return try {
            mp.setWakeMode(context, PowerManager.PARTIAL_WAKE_LOCK)
            mp.setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
            )
            mp.setVolume(volume, volume)
            mp.setDataSource(context, uri)
            mp.setOnCompletionListener(::onCompleted)
            mp.setOnErrorListener { p, what, extra ->
                Logger.d(TAG, "MediaPlayer error what=$what extra=$extra")
                when {
                    p === current -> fail("Playback failed. The file may be damaged or no longer accessible.")
                    p === nextPlayer -> { runCatching { current?.setNextMediaPlayer(null) }; releasePlayer(p); nextPlayer = null; nextReady = false }
                }
                true
            }
            mp
        } catch (e: Exception) {
            Logger.d(TAG, "setDataSource failed: ${e.message}")
            releasePlayer(mp)
            null
        }
    }

    /** Pre-loads the following track and links it for gapless hand-over (skipped for END_OF_CHAPTER). */
    private fun prepareNext() {
        val next = _state.value.trackIndex + 1
        if (nextPlayer != null || next >= (book?.tracks?.size ?: 0)) return
        if (_state.value.sleepTimer == SleepTimerMode.END_OF_CHAPTER) return
        val mp = createPlayer(next) ?: return
        nextPlayer = mp
        mp.setOnPreparedListener {
            if (nextPlayer !== it) return@setOnPreparedListener
            nextReady = true
            runCatching { current?.setNextMediaPlayer(it) }
        }
        runCatching { mp.prepareAsync() }.onFailure { releasePlayer(mp); nextPlayer = null }
    }

    private fun onCompleted(p: MediaPlayer) {
        if (p !== current) return
        val b = book ?: return
        val idx = _state.value.trackIndex
        val atEoc = _state.value.sleepTimer == SleepTimerMode.END_OF_CHAPTER
        val next = nextPlayer
        when {
            next != null && nextReady && !atEoc -> { // the next player is already running
                current = next; nextPlayer = null; nextReady = false
                releasePlayer(p)
                _state.update {
                    it.copy(
                        trackIndex = idx + 1, positionMs = 0, durationMs = next.duration.toLong().coerceAtLeast(0),
                        chapterIndex = AudiobookMath.chapterAt(b.chapters, idx + 1, 0)
                    )
                }
                applySpeed(next)
                saveNow()
                prepareNext()
            }
            idx + 1 < b.tracks.size -> {
                if (atEoc) sleepFired()
                saveNow(idx + 1, 0)
                loadTrack(idx + 1, 0, play = !atEoc, userInitiated = false)
            }
            else -> finishBook()
        }
    }

    private fun finishBook() {
        val id = _state.value.bookId
        ticker?.cancel(); sleepJob?.cancel(); focus.abandon()
        // A finished book restarts from the top next time; keep it loaded (paused) so chapter and duration stay right.
        if (id != null) scope.launch(saveDispatcher) { repo.savePosition(id, null, 0, _state.value.speed) }
        _state.update { it.copy(isPlaying = false, sleepTimer = SleepTimerMode.NONE, sleepRemainingMs = 0) }
        serviceHook?.invoke(false) // T7: stop the service
        loadTrack(0, 0, play = false)
    }

    private fun startPlayback(p: MediaPlayer) {
        setVolume(1f) // the helper forgets a duck when it re-requests focus
        // D4 fallback: audio focus does not displace TTS inside one app, so pause it explicitly.
        (context.applicationContext as? com.abhinavxt.novelforge.NovelReaderApplication)?.ttsManagerIfCreated?.pause()
        focus.request() // denial is rare; tapping play must still play
        runCatching { p.start() }.onFailure { return fail("Couldn't start playback.") }
        applySpeed(p)
        _state.update { it.copy(isPlaying = true, error = null) }
        startSleepCountdown()
        serviceHook?.invoke(true) // T7: start the foreground service
        startTicker()
    }

    private fun applySpeed(p: MediaPlayer) {
        runCatching { p.playbackParams = p.playbackParams.setSpeed(_state.value.speed) }
    }

    private fun startTicker() {
        ticker?.cancel()
        lastSaveAt = SystemClock.elapsedRealtime()
        ticker = scope.launch {
            while (true) {
                delay(AudiobookMath.TICK_MS)
                val p = current ?: break
                val b = book ?: break
                val s = _state.value
                val pos = position(p)
                val ch = AudiobookMath.chapterAt(b.chapters, s.trackIndex, pos)
                _state.update { it.copy(positionMs = pos, chapterIndex = ch) }
                val end = AudiobookMath.chapterEndMs(b.chapters, ch, s.durationMs)
                if (s.sleepTimer == SleepTimerMode.END_OF_CHAPTER &&
                    AudiobookMath.endOfChapterTriggered(pos, end, eocChapter, ch)
                ) {
                    sleepFired()
                    break
                }
                val now = SystemClock.elapsedRealtime()
                if (ch != s.chapterIndex || now - lastSaveAt >= AudiobookMath.SAVE_INTERVAL_MS) {
                    lastSaveAt = now
                    saveNow()
                    checkStillStored()
                }
            }
        }
    }

    // endregion

    // region state, saving, errors

    private fun position(p: MediaPlayer): Long =
        runCatching { p.currentPosition.toLong() }.getOrDefault(_state.value.positionMs)

    private fun publishPosition(pos: Long) {
        val b = book ?: return
        _state.update {
            it.copy(positionMs = pos, chapterIndex = AudiobookMath.chapterAt(b.chapters, it.trackIndex, pos))
        }
        eocChapter = _state.value.chapterIndex
    }

    private fun saveNow(trackIndex: Int = _state.value.trackIndex, pos: Long? = null) {
        val s = _state.value
        val id = s.bookId ?: return
        val uri = book?.tracks?.getOrNull(trackIndex)?.uri ?: return
        val position = pos ?: current?.takeIf { prepared }?.let(::position) ?: s.positionMs
        val tracks = book?.tracks?.size ?: 0
        // Same as finishBook: a book ended (or paused in its last 30 s) restarts from the top and leaves Continue.
        val done = pos == null && AudiobookMath.isFinished(trackIndex, tracks, position, s.durationMs)
        scope.launch(saveDispatcher) { if (done) repo.savePosition(id, null, 0, s.speed) else repo.savePosition(id, uri, position, s.speed) }
    }

    /** A book removed from the library mid-play stops cleanly instead of playing on without a row. */
    private fun checkStillStored() {
        val id = _state.value.bookId ?: return
        scope.launch {
            if (withContext(Dispatchers.IO) { repo.get(id) } == null && _state.value.bookId == id) {
                fail("This audiobook was removed from your library.")
            }
        }
    }

    /** Releases everything and surfaces [message]; [gen] drops a failure that belongs to a superseded open. */
    private fun fail(message: String, gen: Int = openGen) {
        if (gen != openGen) return
        releaseAll()
        _state.update { it.copy(isPlaying = false, isLoading = false, error = message) }
        serviceHook?.invoke(false) // T7: stop the service
    }

    private fun releaseAll() {
        ticker?.cancel(); sleepJob?.cancel()
        releasePlayers()
        focus.abandon()
        book = null
        wantPlay = false
        _state.update { it.copy(sleepTimer = SleepTimerMode.NONE, sleepRemainingMs = 0) }
    }

    private fun releasePlayers() {
        ticker?.cancel()
        current?.let(::releasePlayer); current = null
        nextPlayer?.let(::releasePlayer); nextPlayer = null
        prepared = false; nextReady = false
    }

    private fun releasePlayer(p: MediaPlayer) {
        runCatching {
            p.setOnPreparedListener(null); p.setOnCompletionListener(null); p.setOnErrorListener(null)
            p.release()
        }
    }

    // endregion

    private companion object {
        const val TAG = "AudiobookPlayer"
        const val MIN_SPEED = 0.5f
        const val MAX_SPEED = 3f
    }
}
