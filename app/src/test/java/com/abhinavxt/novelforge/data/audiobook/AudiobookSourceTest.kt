package com.abhinavxt.novelforge.data.audiobook

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudiobookSourceTest {

    @Test
    fun audioFilterIsCaseInsensitiveAndRejectsOthers() {
        assertTrue(AudiobookSource.isAudioFile("Book.M4B"))
        assertTrue(AudiobookSource.isAudioFile("a.flac"))
        assertFalse(AudiobookSource.isAudioFile("cover.jpg"))
        assertFalse(AudiobookSource.isAudioFile("mp3"))
    }

    @Test
    fun orderedAudioNamesUsesNaturalOrderAndDropsNonAudio() {
        val out = AudiobookSource.orderedAudioNames(listOf("ch10.mp3", "ch2.mp3", "cover.jpg", "ch1.mp3"))
        assertEquals(listOf("ch1.mp3", "ch2.mp3", "ch10.mp3"), out)
    }

    @Test
    fun folderChaptersAreOnePerTrackAtZero() {
        val tracks = listOf(AudioTrack("u1", "One"), AudioTrack("u2", "Two"))
        assertEquals(
            listOf(AudioChapter(0, 0, "One"), AudioChapter(1, 0, "Two")),
            AudiobookSource.chaptersFromTracks(tracks)
        )
    }

    @Test
    fun marksBecomeSortedChaptersWithBlankTitlesNamed() {
        val out = AudiobookSource.chaptersFromMarks(
            listOf(ChapterMark(5000, "B"), ChapterMark(0, " "), ChapterMark(-5, "neg")), "Book"
        )
        assertEquals(listOf(0L, 0L, 5000L), out.map { it.startMs })
        assertEquals("B", out.last().title)
        assertTrue(out.all { it.trackIndex == 0 })
    }

    @Test
    fun noMarksGivesOneChapterTitledByFile() {
        assertEquals(listOf(AudioChapter(0, 0, "Book")), AudiobookSource.chaptersFromMarks(emptyList(), "Book"))
    }

    @Test
    fun titleFromFileName() {
        assertEquals("01 intro", AudiobookSource.titleFromFileName("01_intro.mp3"))
    }
}
