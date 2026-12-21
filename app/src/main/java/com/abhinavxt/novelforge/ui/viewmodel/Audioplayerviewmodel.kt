package com.abhinavxt.novelforge.ui.viewmodel

import android.net.Uri
import android.os.Environment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.abhinavxt.novelforge.data.SleepTimerMode
import com.abhinavxt.novelforge.data.UserFacingException
import com.abhinavxt.novelforge.data.audiobook.AudiobookMath
import com.abhinavxt.novelforge.data.audiobook.AudiobookPlaybackState
import com.abhinavxt.novelforge.data.audiobook.AudiobookPlayer
import com.abhinavxt.novelforge.data.audiobook.AudiobookRepository
import com.abhinavxt.novelforge.data.audiobook.AudiobookSource
import com.abhinavxt.novelforge.data.database.AudiobookEntity
import com.abhinavxt.novelforge.util.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

// ── Data models ──────────────────────────────────────────────────

/** A generated audio file on disk (Music/NovelForge/<novel>/). */
data class AudioNovel(
    val folderName: String,
    val displayName: String,
    val chapters: List<AudioFile>,
    val totalDurationMs: Long = 0
)

data class AudioFile(
    val fileName: String,
    val displayName: String,
    val filePath: String,
    val fileSizeBytes: Long = 0
)

// ── ViewModel ────────────────────────────────────────────────────

class AudioPlayerViewModel(
    private val repo: AudiobookRepository,
    private val player: AudiobookPlayer,
) : ViewModel() {

    companion object {
        private const val TAG = "AudioPlayerVM"
        private const val AUDIO_DIR = "NovelForge"
        const val ADD_FAILED = "Couldn't add this audiobook."

        fun provideFactory(repo: AudiobookRepository, player: AudiobookPlayer): ViewModelProvider.Factory {
            return object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return AudioPlayerViewModel(repo, player) as T
                }
            }
        }

        /** The add flow's message for a failure: the app's own wording when it has one, else a generic line. */
        fun addErrorMessage(t: Throwable): String =
            if (t is UserFacingException && !t.message.isNullOrBlank()) t.message!! else ADD_FAILED

        /** "Chapter x of y" for the book the player has loaded, null when that is not [bookId] or chapters are unknown. */
        fun chapterLabel(state: AudiobookPlaybackState, bookId: String): String? =
            if (state.bookId == bookId && state.chapters.isNotEmpty())
                "Chapter ${state.chapterIndex + 1} of ${state.chapters.size}" else null

        /** Position of [target] among the audio files [paths], in the player's track order; -1 when absent. */
        fun trackIndexOf(paths: List<String>, target: String): Int =
            AudiobookSource.orderedAudioEntries(paths.map { File(it).name to it }, generated = true) { it }
                .indexOfFirst { it.second == target }

        /** Start and length of the current chapter within its track, for the chapter-relative seek bar. */
        fun chapterSpan(state: AudiobookPlaybackState): Pair<Long, Long> {
            val c = state.chapters.getOrNull(state.chapterIndex) ?: return 0L to state.durationMs
            val end = AudiobookMath.chapterEndMs(state.chapters, state.chapterIndex, state.durationMs)
            return c.startMs to (end - c.startMs).coerceAtLeast(0)
        }
    }

    // Library state (generated audio on disk)
    private val _novels = MutableStateFlow<List<AudioNovel>>(emptyList())
    val novels: StateFlow<List<AudioNovel>> = _novels.asStateFlow()

    /** Books the user added, newest played first. */
    val audiobooks: StateFlow<List<AudiobookEntity>> = repo.observeImported()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val playbackState: StateFlow<AudiobookPlaybackState> = player.state

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    /** One-off messages for a snackbar. */
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    init {
        scanAudioFiles()
    }

    // ── Library scanning ─────────────────────────────────────────

    private var scanJob: Job? = null

    fun scanAudioFiles() {
        // A newer scan supersedes an older one, so a slow one cannot overwrite fresher results.
        scanJob?.cancel()
        // Directory listing and file sizes: kept off the main thread.
        scanJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val musicDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)
            val novelReaderDir = File(musicDir, AUDIO_DIR)

            if (!novelReaderDir.exists() || !novelReaderDir.isDirectory) {
                _novels.value = emptyList()
                return@launch
            }

            val novelList = novelReaderDir.listFiles()
                ?.filter { it.isDirectory }
                ?.mapNotNull { novelDir ->
                    val chapters = novelDir.listFiles()
                        ?.filter { it.isFile && it.extension.lowercase() in AudiobookSource.AUDIO_EXTENSIONS && !com.abhinavxt.novelforge.data.tts.MergedAudiobook.isOutputName(it.name) }
                        ?.sortedWith { a, b -> com.abhinavxt.novelforge.data.tts.ChapterFileOrder.compare(a.nameWithoutExtension, b.nameWithoutExtension) }
                        ?.map { file ->
                            AudioFile(
                                fileName = file.nameWithoutExtension,
                                displayName = file.nameWithoutExtension
                                    .replace("_", " ")
                                    .replaceFirstChar { it.uppercase() },
                                filePath = file.absolutePath,
                                fileSizeBytes = file.length()
                            )
                        }
                        ?: emptyList()

                    if (chapters.isNotEmpty()) {
                        AudioNovel(
                            folderName = novelDir.name,
                            displayName = novelDir.name
                                .replace("_", " ")
                                .replaceFirstChar { it.uppercase() },
                            chapters = chapters
                        )
                    } else null
                }
                ?.sortedBy { it.displayName }
                ?: emptyList()

            _novels.value = novelList
            Logger.d(TAG, "Found ${novelList.size} novels with audio")
        }
    }

    fun getNovel(folderName: String): AudioNovel? {
        return _novels.value.find { it.folderName == folderName }
    }

    // ── Playback ─────────────────────────────────────────────────

    fun openBook(id: String) {
        viewModelScope.launch { player.open(id) }
    }

    /** Generated files play as one folder book, so chapters, resume and next/previous work; jumps to [filePath]. */
    fun playGenerated(filePath: String) {
        val file = File(filePath)
        val folder = file.parent ?: return
        viewModelScope.launch {
            val id = repo.openGenerated(folder, true)
            player.open(id, autoPlay = false)
            val s = player.state.value
            if (s.bookId != id || s.error != null) return@launch
            val paths = withContext(Dispatchers.IO) {
                File(folder).listFiles()?.filter { it.isFile && !com.abhinavxt.novelforge.data.tts.MergedAudiobook.isOutputName(it.name) }?.map { it.absolutePath }.orEmpty()
            }
            // Folder books have one chapter per track, in the same natural order. No match: start at the top, not the resume point.
            val track = trackIndexOf(paths, filePath).coerceAtLeast(0)
            val idx = s.chapters.indexOfFirst { it.trackIndex == track }.coerceAtLeast(0)
            if (idx != s.chapterIndex) player.jumpToChapter(idx)
            player.play()
        }
    }

    fun togglePlayPause() = player.toggle()
    fun skipForward() = player.skip(AudiobookMath.SKIP_FORWARD_MS)
    fun skipBackward() = player.skip(-AudiobookMath.SKIP_BACK_MS)
    fun nextChapter() = player.nextChapter()
    fun previousChapter() = player.previousChapter()
    fun jumpToChapter(index: Int) = player.jumpToChapter(index)
    fun setSpeed(speed: Float) = player.setSpeed(speed)
    fun setSleepTimer(mode: SleepTimerMode) = player.setSleepTimer(mode)

    /** [fraction] is 0..1 within the current chapter. */
    fun seekInChapter(fraction: Float) {
        val (start, length) = chapterSpan(player.state.value)
        player.seekTo(start + (length * fraction.coerceIn(0f, 1f)).toLong())
    }

    // ── Adding and removing books ────────────────────────────────

    fun addFile(uri: Uri?) = add(uri) { repo.addFile(it) }
    fun addFolder(uri: Uri?) = add(uri) { repo.addFolder(it) }

    private fun add(uri: Uri?, block: suspend (Uri) -> Result<String>) {
        if (uri == null) return
        viewModelScope.launch {
            block(uri).onFailure { _messages.tryEmit(addErrorMessage(it)) }
        }
    }

    /** Removes the library row only; the user's file is never touched. */
    fun removeBook(id: String) {
        viewModelScope.launch {
            if (player.state.value.bookId == id) player.stop()
            repo.remove(id)
        }
    }

    // ── Delete (generated audio) ─────────────────────────────────

    /** Deletes one generated file. Stops playback first if its novel is the open book. */
    fun deleteChapter(chapter: AudioFile) {
        viewModelScope.launch {
            try {
                val file = File(chapter.filePath)
                stopIfPlaying(file.parent)
                if (file.exists()) {
                    withContext(Dispatchers.IO) { file.delete() }
                    Logger.d(TAG, "Deleted audio: ${chapter.filePath}")
                }
                scanAudioFiles()
            } catch (e: Exception) {
                Logger.e(TAG, "Failed to delete chapter: ${chapter.filePath}", e)
            }
        }
    }

    /** Deletes all generated audio for a novel and refreshes. Stops playback first if it is the open book. */
    fun deleteNovel(novel: AudioNovel) {
        viewModelScope.launch {
            try {
                val musicDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)
                val novelDir = File(musicDir, "$AUDIO_DIR/${novel.folderName}")
                stopIfPlaying(novelDir.absolutePath)
                if (novelDir.exists()) {
                    withContext(Dispatchers.IO) { novelDir.deleteRecursively() }
                    Logger.d(TAG, "Deleted novel audio folder: ${novel.folderName}")
                }
                repo.remove(AudiobookRepository.idFor(novelDir.absolutePath))
                scanAudioFiles()
            } catch (e: Exception) {
                Logger.e(TAG, "Failed to delete novel: ${novel.folderName}", e)
            }
        }
    }

    private fun stopIfPlaying(folder: String?) {
        if (folder != null && player.state.value.bookId == AudiobookRepository.idFor(folder)) player.stop()
    }
}
