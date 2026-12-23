package com.abhinavxt.novelforge.data.tts

import org.junit.Assert.assertEquals
import org.junit.Test

class ExportTuningTest {
    @Test fun fastCores_countsAboveMinimum() {
        // 4 little + 3 big + 1 prime
        assertEquals(4, fastCoreCount(listOf(1800L, 1800, 1800, 1800, 2400, 2400, 2400, 3000)))
    }

    @Test fun fastCores_uniformCoresAllCount() = assertEquals(4, fastCoreCount(listOf(2000L, 2000, 2000, 2000)))

    @Test fun fastCores_empty() = assertEquals(0, fastCoreCount(emptyList()))

    @Test fun exportThreads_cappedAtSix() =
        assertEquals(6, exportThreadCount(List(8) { 2000L }, 8, playbackThreads = 4))

    @Test fun exportThreads_neverBelowPlayback() =
        assertEquals(4, exportThreadCount(listOf(1000L, 1000, 1000, 2000), 4, playbackThreads = 4))

    @Test fun exportThreads_fallsBackToHalfCores() {
        assertEquals(4, exportThreadCount(emptyList(), 8, playbackThreads = 2))
        assertEquals(2, exportThreadCount(emptyList(), 2, playbackThreads = 2))
    }
}
