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

    @Test
    fun duplicateNamesAreAllKeptWithStableTieBreak() {
        val out = AudiobookSource.orderedAudioEntries(
            listOf("a.mp3" to "u2", "ch10.mp3" to "u3", "a.mp3" to "u1", "ch2.mp3" to "u4", "x.jpg" to "u5")
        ) { it }
        assertEquals(listOf("u1", "u2", "u4", "u3"), out.map { it.second })
    }

    @Test
    fun mp4FamilyFallsBackToMimeWhenNameMissingOrExtensionless() {
        assertTrue(AudiobookSource.isMp4Family(null, "audio/x-m4b"))
        assertTrue(AudiobookSource.isMp4Family("Book", "audio/mp4; codecs=x"))
        assertTrue(AudiobookSource.isMp4Family("Book.M4B", null))
        assertFalse(AudiobookSource.isMp4Family("Book", "audio/mpeg"))
        assertFalse(AudiobookSource.isMp4Family(null, null))
    }

    @Test
    fun generatedFoldersUseChapterOrderImportedKeepNaturalOrder() {
        val names = listOf("Chapter_10.5_V.wav" to "a", "Chapter_10_V.wav" to "b", "Chapter_2_V.wav" to "c")
        assertEquals(listOf("c", "b", "a"), AudiobookSource.orderedAudioEntries(names, generated = true) { it }.map { it.second })
        assertEquals(listOf("c", "a", "b"), AudiobookSource.orderedAudioEntries(names) { it }.map { it.second })
        assertTrue(AudiobookSource.isGeneratedFolder("/storage/emulated/0/Music/NovelForge/My_Novel"))
        assertFalse(AudiobookSource.isGeneratedFolder("/storage/emulated/0/Audiobooks/NovelForge"))
    }
}
