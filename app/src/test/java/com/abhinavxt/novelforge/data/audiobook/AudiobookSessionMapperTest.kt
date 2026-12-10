package com.abhinavxt.novelforge.data.audiobook

import android.media.session.PlaybackState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudiobookSessionMapperTest {
    private val chapters = listOf(AudioChapter(0, 0, "One"), AudioChapter(0, 1000, "Two"))

    @Test fun statePriority() {
        val b = AudiobookPlaybackState(bookId = "b", isPlaying = true)
        assertEquals(PlaybackState.STATE_PLAYING, AudiobookSessionMapper.state(b))
        assertEquals(PlaybackState.STATE_PAUSED, AudiobookSessionMapper.state(b.copy(isPlaying = false)))
        assertEquals(PlaybackState.STATE_BUFFERING, AudiobookSessionMapper.state(b.copy(isLoading = true, isPlaying = false)))
        assertEquals(PlaybackState.STATE_ERROR, AudiobookSessionMapper.state(b.copy(error = "x", isLoading = true)))
    }

    @Test fun actionsFollowChapterPosition() {
        val s = AudiobookPlaybackState(bookId = "b", chapters = chapters, chapterIndex = 1)
        val a = AudiobookSessionMapper.actions(s)
        assertFalse(a and PlaybackState.ACTION_SKIP_TO_NEXT != 0L)
        assertTrue(a and PlaybackState.ACTION_SKIP_TO_PREVIOUS != 0L)
        assertTrue(a and PlaybackState.ACTION_PLAY != 0L)
        val first = AudiobookSessionMapper.actions(s.copy(chapterIndex = 0, isPlaying = true))
        assertTrue(first and PlaybackState.ACTION_SKIP_TO_NEXT != 0L)
        assertTrue(first and PlaybackState.ACTION_PAUSE != 0L)
    }

    @Test fun subtitleIsChapterNotBookTitle() {
        assertEquals("Two", AudiobookSessionMapper.subtitle(AudiobookPlaybackState(title = "Book", chapters = chapters, chapterIndex = 1)))
        assertEquals("", AudiobookSessionMapper.subtitle(AudiobookPlaybackState(title = "Book")))
        assertEquals("", AudiobookSessionMapper.subtitle(AudiobookPlaybackState(title = "One", chapters = chapters, chapterIndex = 0)))
    }
}
