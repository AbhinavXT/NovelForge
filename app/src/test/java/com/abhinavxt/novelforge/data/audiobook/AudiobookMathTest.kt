package com.abhinavxt.novelforge.data.audiobook

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudiobookMathTest {
    private val single = listOf(AudioChapter(0, 0, "a"), AudioChapter(0, 60_000, "b"), AudioChapter(0, 120_000, "c"))
    private val folder = listOf(AudioChapter(0, 0, "a"), AudioChapter(1, 0, "b"), AudioChapter(2, 0, "c"))

    @Test fun chapterAtSingleFile() {
        assertEquals(0, AudiobookMath.chapterAt(single, 0, 0))
        assertEquals(0, AudiobookMath.chapterAt(single, 0, 59_999))
        assertEquals(1, AudiobookMath.chapterAt(single, 0, 60_000))
        assertEquals(2, AudiobookMath.chapterAt(single, 0, 9_999_999))
    }

    @Test fun chapterAtFolderAndEmpty() {
        assertEquals(1, AudiobookMath.chapterAt(folder, 1, 5_000))
        assertEquals(2, AudiobookMath.chapterAt(folder, 2, 0))
        assertEquals(0, AudiobookMath.chapterAt(emptyList(), 0, 100))
    }

    @Test fun chapterEnd() {
        assertEquals(60_000, AudiobookMath.chapterEndMs(single, 0, 300_000))
        assertEquals(300_000, AudiobookMath.chapterEndMs(single, 2, 300_000))
        assertEquals(90_000, AudiobookMath.chapterEndMs(folder, 0, 90_000))
    }

    @Test fun previousRestartsOnlyPastThreeSeconds() {
        assertEquals(1, AudiobookMath.previousChapterTarget(single, 1, 63_001))
        assertEquals(0, AudiobookMath.previousChapterTarget(single, 1, 63_000))
        assertEquals(0, AudiobookMath.previousChapterTarget(single, 0, 1_000))
        assertEquals(1, AudiobookMath.previousChapterTarget(folder, 2, 3_000))
    }

    @Test fun endOfChapterTrigger() {
        assertFalse(AudiobookMath.reachedChapterEnd(59_000, 60_000))
        assertTrue(AudiobookMath.reachedChapterEnd(59_500, 60_000))
        assertFalse(AudiobookMath.reachedChapterEnd(10, 0))
    }

    @Test fun sleepCountdownClampsAtZero() {
        assertEquals(4_000, AudiobookMath.sleepRemainingMs(10_000, 6_000))
        assertEquals(0, AudiobookMath.sleepRemainingMs(10_000, 12_000))
    }

    @Test fun globalMappingRoundTrips() {
        val d = listOf(100L, 200L, 300L)
        assertEquals(350, AudiobookMath.globalPositionMs(d, 2, 50))
        assertEquals(2 to 50L, AudiobookMath.locate(d, 350))
        assertEquals(1 to 0L, AudiobookMath.locate(d, 100))
        assertEquals(2 to 300L, AudiobookMath.locate(d, 9_999))
        assertEquals(0 to 0L, AudiobookMath.locate(d, -5))
    }
}
