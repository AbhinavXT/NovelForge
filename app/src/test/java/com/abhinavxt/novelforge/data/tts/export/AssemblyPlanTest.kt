package com.abhinavxt.novelforge.data.tts.export

import com.abhinavxt.novelforge.data.audiobook.ChapterMark
import com.abhinavxt.novelforge.data.tts.M4BAudiobookBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer

class AssemblyPlanTest {
    private fun v(volume: Int, first: Int, last: Int, append: Boolean = false) = AssemblyPlan.Volume(volume, first, last, append)

    @Test fun threeHundredChaptersSplitIntoTwoVolumes() {
        assertEquals(listOf(v(1, 0, 254), v(2, 255, 299)), AssemblyPlan.planM4b(300))
        assertEquals(listOf(v(1, 0, 254)), AssemblyPlan.planM4b(255))
        assertEquals(emptyList<AssemblyPlan.Volume>(), AssemblyPlan.planM4b(0))
    }

    @Test fun appendFillsLastVolumeThenStartsNewOne() {
        val plan = AssemblyPlan.planM4b(100, AssemblyPlan.Existing(2, 200))
        assertEquals(listOf(v(2, 0, 54, append = true), v(3, 55, 99)), plan)
    }

    @Test fun appendThatFitsIsOneVolume() {
        assertEquals(listOf(v(1, 0, 4, append = true)), AssemblyPlan.planM4b(5, AssemblyPlan.Existing(1, 250)))
    }

    @Test fun fullLastVolumeStartsNewVolume() {
        assertEquals(listOf(v(3, 0, 2)), AssemblyPlan.planM4b(3, AssemblyPlan.Existing(2, 255)))
    }

    @Test fun appendOverflowsAcrossSeveralVolumes() {
        val plan = AssemblyPlan.planM4b(600, AssemblyPlan.Existing(1, 254))
        assertEquals(listOf(v(1, 0, 0, true), v(2, 1, 255), v(3, 256, 510), v(4, 511, 599)), plan)
        assertTrue(plan.all { it.count <= 255 })
    }

    @Test fun orphanedVolumeNumbersFromStart() {
        assertEquals(listOf(v(4, 0, 1)), AssemblyPlan.planM4b(2, null, startVolume = 4))
    }

    @Test fun markersAddTheGapToEveryChapter() {
        val gap = ExportEstimator.CHAPTER_GAP_MS
        val lengths = listOf(10_000L, 20_000L, 5_000L).map { AssemblyPlan.segmentLengthMs(it) }
        assertEquals(listOf(10_500L, 20_500L, 5_500L), lengths)
        val m = AssemblyPlan.markers(listOf("a", "b", "c"), lengths)
        assertEquals(listOf(0L, 10_000L + gap, 30_000L + 2 * gap), m.map { it.startMs })
        assertEquals(listOf("a", "b", "c"), m.map { it.title })
    }

    @Test fun markersContinueAfterOffsetAndUseFallbackForMissingLengths() {
        val m = AssemblyPlan.markers(listOf("x", "y", "z"), listOf(0L, 700L, 800L), offsetMs = 1000, fallbackMs = listOf(500L, 0L, 0L))
        assertEquals(listOf(1000L, 1500L, 2200L), m.map { it.startMs })
    }

    @Test fun volumeBytesAddOldFileAndOverhead() {
        assertEquals(1020L, AssemblyPlan.volumeBytes(listOf(400L, 300L), 300L))
    }

    @Test fun preflightCountsStagingTwiceAndDestinationOnce() {
        val mb = 1024L * 1024
        val sizes = listOf(100 * mb, 40 * mb)
        // local: 2 x biggest + margin = 232 MB; destination: 140 MB + margin = 172 MB
        assertNull(AssemblyPlan.preflight(sizes, 232 * mb, 172 * mb))
        assertNotNull(AssemblyPlan.preflight(sizes, 231 * mb, 500 * mb))
        assertNotNull(AssemblyPlan.preflight(sizes, 500 * mb, 171 * mb))
        assertNotNull(AssemblyPlan.preflight(sizes, 500 * mb, 172 * mb, extraDestBytes = 1 * mb))
        assertNull(AssemblyPlan.preflight(sizes, null, null))
        assertNull(AssemblyPlan.preflight(emptyList(), 0, 0))
    }

    @Test fun chplRoundTripsThroughAnMp4() {
        val chpl = M4BAudiobookBuilder.buildChplAtom(
            listOf(M4BAudiobookBuilder.ChapterMark("One", 0), M4BAudiobookBuilder.ChapterMark("Zwei \u00e9", 61_500_000L)),
        )
        fun box(type: String, body: ByteArray) = ByteBuffer.allocate(8 + body.size).putInt(8 + body.size).put(type.toByteArray()).put(body).array()
        val moov = box("moov", box("mvhd", ByteArray(4)) + box("udta", chpl))
        val file = File.createTempFile("chpl", ".m4b")
        try {
            file.writeBytes(box("ftyp", ByteArray(8)) + box("mdat", ByteArray(10)) + moov)
            val read = Mp4Chpl.read(file)
            assertEquals(listOf(ChapterMark(0, "One"), ChapterMark(61_500, "Zwei \u00e9")), read)
        } finally { file.delete() }
        val none = File.createTempFile("nochpl", ".m4b")
        try {
            none.writeBytes(box("ftyp", ByteArray(8)) + box("moov", box("mvhd", ByteArray(4))))
            assertEquals(emptyList<ChapterMark>(), Mp4Chpl.read(none))
        } finally { none.delete() }
    }

    @Test fun volumeBytesCapStartsNewVolume() {
        val gb = 1_000_000_000L
        // 2.0 GB each (x1.02): two never fit under 3.8 GB, so each chapter gets its own volume
        assertEquals(listOf(v(1, 0, 0), v(2, 1, 1), v(3, 2, 2)), AssemblyPlan.planM4b(3, segmentBytes = listOf(2 * gb, 2 * gb, 2 * gb)))
        assertEquals(listOf(v(1, 0, 2)), AssemblyPlan.planM4b(3, segmentBytes = listOf(gb, gb, gb)))
        // one chapter above the cap still gets a volume of its own
        assertEquals(listOf(v(1, 0, 0), v(2, 1, 1)), AssemblyPlan.planM4b(2, segmentBytes = listOf(4 * gb, gb)))
        // append: old volume 3.5 GB leaves no room, new volume
        assertEquals(listOf(v(2, 0, 0)), AssemblyPlan.planM4b(1, AssemblyPlan.Existing(1, 10), segmentBytes = listOf(gb), oldBytes = 3_700_000_000L))
    }

    @Test fun alreadyInDerivesFromOrdsAndTitles() {
        val old = listOf("A", "B", "C")
        assertEquals(2, AssemblyPlan.alreadyIn(old, 1, listOf(2 to "B", 3 to "C", 4 to "D")))
        assertEquals(0, AssemblyPlan.alreadyIn(old, 1, listOf(4 to "D", 5 to "E")))
        assertEquals(0, AssemblyPlan.alreadyIn(old, 1, listOf(3 to "X", 4 to "D")))   // same position, other title: not trusted
        assertEquals(0, AssemblyPlan.alreadyIn(listOf("A", "C"), 1, listOf(3 to "C", 4 to "D"))) // beyond the derived last position
    }
}
