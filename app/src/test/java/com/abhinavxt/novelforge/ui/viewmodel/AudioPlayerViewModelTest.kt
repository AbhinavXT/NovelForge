package com.abhinavxt.novelforge.ui.viewmodel

import com.abhinavxt.novelforge.data.UserFacingException
import com.abhinavxt.novelforge.data.audiobook.AudioChapter
import com.abhinavxt.novelforge.data.audiobook.AudiobookPlaybackState
import com.abhinavxt.novelforge.ui.viewmodel.AudioPlayerViewModel.Companion.ADD_FAILED
import com.abhinavxt.novelforge.ui.viewmodel.AudioPlayerViewModel.Companion.addErrorMessage
import com.abhinavxt.novelforge.ui.viewmodel.AudioPlayerViewModel.Companion.chapterLabel
import com.abhinavxt.novelforge.ui.viewmodel.AudioPlayerViewModel.Companion.chapterSpan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AudioPlayerViewModelTest {

    private val chapters = listOf(AudioChapter(0, 0, "a"), AudioChapter(0, 60_000, "b"), AudioChapter(0, 150_000, "c"))
    private fun state(index: Int, id: String? = "book") =
        AudiobookPlaybackState(bookId = id, chapters = chapters, chapterIndex = index, durationMs = 300_000)

    @Test
    fun `add error uses the app's own message`() {
        assertEquals("This folder has no audio files.", addErrorMessage(UserFacingException("This folder has no audio files.")))
    }

    @Test
    fun `add error hides internals behind a generic message`() {
        assertEquals(ADD_FAILED, addErrorMessage(IllegalStateException("db locked")))
        assertEquals(ADD_FAILED, addErrorMessage(UserFacingException("")))
    }

    @Test
    fun `chapter label only for the loaded book with known chapters`() {
        assertEquals("Chapter 2 of 3", chapterLabel(state(1), "book"))
        assertNull(chapterLabel(state(1), "other"))
        assertNull(chapterLabel(AudiobookPlaybackState(bookId = "book"), "book"))
    }

    @Test
    fun `chapter span runs to the next chapter or the track end`() {
        assertEquals(60_000L to 90_000L, chapterSpan(state(1)))
        assertEquals(150_000L to 150_000L, chapterSpan(state(2)))
        assertEquals(0L to 300_000L, chapterSpan(AudiobookPlaybackState(durationMs = 300_000)))
    }

    @Test
    fun `track index tells apart files with the same stem`() {
        val paths = listOf("/m/n/a.wav", "/m/n/a.mp3", "/m/n/ch_1.mp3", "/m/n/ch 1.mp3", "/m/n/notes.txt")
        val ordered = com.abhinavxt.novelforge.data.audiobook.AudiobookSource
            .orderedAudioEntries(paths.map { java.io.File(it).name to it }) { it }.map { it.second }
        paths.filter { it != "/m/n/notes.txt" }.forEach {
            assertEquals(ordered.indexOf(it), AudioPlayerViewModel.trackIndexOf(paths, it))
        }
        assertEquals(-1, AudioPlayerViewModel.trackIndexOf(paths, "/m/n/missing.mp3"))
        assertEquals(-1, AudioPlayerViewModel.trackIndexOf(paths, "/m/n/notes.txt"))
    }
}
