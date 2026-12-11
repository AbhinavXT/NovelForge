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

    @Test fun lateTickPastBoundaryStillTriggers() {
        // chapter 1 ends at 120 s; tick lands at 125 s, already in chapter 2, whose end is far away
        assertTrue(AudiobookMath.endOfChapterTriggered(125_000, 300_000, 1, 2))
        assertFalse(AudiobookMath.endOfChapterTriggered(100_000, 120_000, 1, 1))
    }

    @Test fun oneChapterBook() {
        val one = listOf(AudioChapter(0, 0, "only"))
        assertEquals(0, AudiobookMath.chapterAt(one, 0, 500_000))
        assertEquals(500_000, AudiobookMath.chapterEndMs(one, 0, 500_000))
        assertEquals(0, AudiobookMath.previousChapterTarget(one, 0, 1_000))
        assertEquals(0, AudiobookMath.previousChapterTarget(one, 0, 90_000))
    }

    @Test fun sleepRemainingSurvivesPause() {
        // 10 s left at pause; resumed 5 min later the new deadline still gives 10 s
        val remaining = AudiobookMath.sleepRemainingMs(70_000, 60_000)
        assertEquals(10_000, AudiobookMath.sleepRemainingMs(360_000 + remaining, 360_000))
    }

    @Test fun skipOverflowCarriesIntoLaterTracks() {
        // 18 s files: 17 s + 30 s overflows 29 s into track 2 (18 s), then 11 s into track 3
        val first = AudiobookMath.skipTarget(17_000, 30_000, 18_000)
        assertEquals(AudiobookMath.SkipTarget(1, 29_000), first)
        val second = AudiobookMath.skipTarget(0, first.ms, 18_000)
        assertEquals(AudiobookMath.SkipTarget(1, 11_000), second)
        assertEquals(AudiobookMath.SkipTarget(0, 11_000), AudiobookMath.skipTarget(0, second.ms, 18_000))
        assertEquals(AudiobookMath.SkipTarget(0, 10_000), AudiobookMath.skipTarget(5_000, 5_000, 18_000))
    }

    @Test fun unknownDurationClampsInsteadOfChaining() {
        assertEquals(AudiobookMath.SkipTarget(0, 30_000), AudiobookMath.skipTarget(0, 30_000, 0))
        assertEquals(AudiobookMath.SkipTarget(0, 0), AudiobookMath.skipTarget(5_000, -10_000, 0))
    }

    @Test fun skipBackOverflowGoesToPreviousTrackEnd() {
        assertEquals(AudiobookMath.SkipTarget(-1, 4_000), AudiobookMath.skipTarget(6_000, -10_000, 18_000))
        assertEquals(AudiobookMath.SkipTarget(0, 14_000), AudiobookMath.skipTarget(18_000, -4_000, 18_000))
    }

    @Test fun endOfChapterArmedBeforePlayFiresAfterHandOver() {
        // armed on chapter 0 while paused; a gapless hand-over already moved the live chapter to 1
        assertTrue(AudiobookMath.endOfChapterTriggered(200, 18_000, 0, 1))
    }

    @Test fun finishedOnlyInLastThirtySecondsOfLastTrack() {
        assertTrue(AudiobookMath.isFinished(2, 3, 570_000, 600_000))
        assertTrue(AudiobookMath.isFinished(0, 1, 600_000, 600_000))
        assertFalse(AudiobookMath.isFinished(2, 3, 569_999, 600_000))
        assertFalse(AudiobookMath.isFinished(1, 3, 599_000, 600_000))
        assertFalse(AudiobookMath.isFinished(0, 1, 5, 0))
    }
}
