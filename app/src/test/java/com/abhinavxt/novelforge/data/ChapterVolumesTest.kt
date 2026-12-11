package com.abhinavxt.novelforge.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChapterVolumesTest {
    @Test fun parsesCommonPrefixes() {
        assertEquals(3, volumeOf("Volume 3 Chapter 12: The Gate"))
        assertEquals(2, volumeOf("Vol. 2 - Chapter 5"))
        assertEquals(2, volumeOf("vol 2 – Ch 5"))
        assertEquals(1, volumeOf("BOOK 1: Awakening"))
        assertEquals(12, volumeOf("Volume 12"))
    }

    @Test fun parsesRomanNumeralsUpToTwenty() {
        assertEquals(4, volumeOf("Vol IV - The Siege"))
        assertEquals(4, volumeOf("Volume IV Chapter 3"))
        assertEquals(9, volumeOf("Volume ix: Ashes"))
        assertEquals(20, volumeOf("Vol. XX"))
        assertNull(volumeOf("Volume XXI"))
        assertNull(volumeOf("Volume IIII"))
    }

    @Test fun ignoresTitlesWithoutAVolumePrefix() {
        assertNull(volumeOf("Chapter 5: Volume 3 begins"))
        assertNull(volumeOf("Bookkeeper's Tale"))
        assertNull(volumeOf("Volumes of Sand"))
        assertNull(volumeOf("Book Two"))
        assertNull(volumeOf(""))
        assertNull(volumeOf("Book I Am Back"))
        assertNull(volumeOf("Book IV - The Siege"))
        assertNull(volumeOf("Volume I Am Back"))
        assertNull(volumeOf("Book 2024"))
        assertNull(volumeOf("Volume 1234"))
    }

    @Test fun headersGoAtTheFirstChapterOfEachVolume() {
        val titles = listOf("Vol. 1 Chapter 1", "Vol. 1 Chapter 2", "Interlude", "Vol. 2 Chapter 3", "Chapter 4")
        assertEquals(mapOf(0 to 1, 3 to 2), volumeHeaders(titles))
    }

    @Test fun descendingOrderGetsHeadersInDisplayOrder() {
        val titles = listOf("Volume II Ch 4", "Volume II Ch 3", "Volume I Ch 2", "Volume I Ch 1")
        assertEquals(mapOf(0 to 2, 2 to 1), volumeHeaders(titles))
    }

    @Test fun fewerThanTwoVolumesShowNoHeaders() {
        assertEquals(emptyMap<Int, Int>(), volumeHeaders(listOf("Vol 1 A", "Vol 1 B", "C")))
        assertEquals(emptyMap<Int, Int>(), volumeHeaders(listOf("Chapter 1", "Chapter 2")))
        assertEquals(emptyMap<Int, Int>(), volumeHeaders(emptyList()))
    }

    @Test fun untaggedLeadingChaptersGetNoHeader() {
        assertEquals(mapOf(1 to 1, 2 to 2), volumeHeaders(listOf("Prologue", "Book 1 Ch 1", "Book 2 Ch 2")))
    }

    @Test fun mixedOrderGetsNoHeaders() {
        assertEquals(emptyMap<Int, Int>(), volumeHeaders(listOf("Vol 1 Ch 1", "Vol 2 Ch 50", "Vol 1 Ch 2", "Vol 2 Ch 51")))
    }
}
