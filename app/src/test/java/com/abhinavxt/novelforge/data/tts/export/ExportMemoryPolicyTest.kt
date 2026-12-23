package com.abhinavxt.novelforge.data.tts.export

import com.abhinavxt.novelforge.data.tts.export.ExportMemoryPolicy.DeviceMemory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportMemoryPolicyTest {
    private val mb = 1024L * 1024
    private fun mem(availMb: Long, cls: Int = 256, low: Boolean = false) = DeviceMemory(availMb * mb, cls, low)

    @Test fun noCastNeedsNoExtras() {
        assertEquals(ExportMemoryPolicy.CastPlan(0, false), ExportMemoryPolicy.planCast(60 * mb, emptyList(), mem(3000)))
    }

    @Test fun plentyOfMemoryKeepsAllCastVoicesResident() {
        val p = ExportMemoryPolicy.planCast(60 * mb, listOf(60 * mb, 60 * mb), mem(3000))
        assertEquals(2, p.maxResidentExtras)
        assertFalse(p.oneAtATime)
    }

    @Test fun capsResidentExtras() {
        val p = ExportMemoryPolicy.planCast(60 * mb, List(5) { 20 * mb }, mem(8000))
        assertEquals(ExportMemoryPolicy.MAX_EXTRAS, p.maxResidentExtras)
    }

    @Test fun tightMemoryLoadsOneAtATime() {
        // narrator ~130 MB + reserve 350 MB leaves little: only one extra of 60 MB (130 MB) fits.
        val p = ExportMemoryPolicy.planCast(60 * mb, listOf(60 * mb, 60 * mb), mem(700))
        assertEquals(1, p.maxResidentExtras)
        assertTrue(p.oneAtATime)
    }

    @Test fun neverBelowOneEvenWhenNothingFits() {
        val p = ExportMemoryPolicy.planCast(300 * mb, listOf(300 * mb), mem(100))
        assertEquals(1, p.maxResidentExtras)
        assertFalse(p.oneAtATime) // only one wanted, so it is not "swapping"
    }

    @Test fun lowRamHalvesTheBudget() {
        val normal = ExportMemoryPolicy.planCast(60 * mb, listOf(60 * mb, 60 * mb), mem(800))
        val low = ExportMemoryPolicy.planCast(60 * mb, listOf(60 * mb, 60 * mb), mem(800, low = true))
        assertEquals(2, normal.maxResidentExtras)
        assertEquals(1, low.maxResidentExtras)
    }

    @Test fun pauseOnlyWhenReaderPlaysHeavyModelAndMemoryShort() {
        val kokoro = 300 * mb
        assertFalse(ExportMemoryPolicy.shouldPause(false, kokoro, mem(100, low = true)))
        assertFalse(ExportMemoryPolicy.shouldPause(true, 60 * mb, mem(100, low = true)))
        assertTrue(ExportMemoryPolicy.shouldPause(true, kokoro, mem(500)))          // 500 < 600
        assertFalse(ExportMemoryPolicy.shouldPause(true, kokoro, mem(900)))
        assertTrue(ExportMemoryPolicy.shouldPause(true, kokoro, mem(4000, low = true)))
    }
}

class ExportMemoryPolicyReaderTest {
    private val mb = 1024L * 1024
    private fun mem(availMb: Long) = ExportMemoryPolicy.DeviceMemory(availMb * mb, 256, false)

    @Test fun narratorMustFitNextToReaderModel() {
        // reserve 350 + narrator 130 = 480 needed.
        assertTrue(ExportMemoryPolicy.planCast(60 * mb, emptyList(), mem(600)).narratorFits)
        assertFalse(ExportMemoryPolicy.planCast(60 * mb, emptyList(), mem(600), readerModelBytes = 60 * mb).narratorFits) // 600-350-130=120 < 130
        assertTrue(ExportMemoryPolicy.planCast(60 * mb, emptyList(), mem(700), readerModelBytes = 60 * mb).narratorFits)
    }

    @Test fun readerModelShrinksCastBudget() {
        val without = ExportMemoryPolicy.planCast(60 * mb, listOf(60 * mb, 60 * mb), mem(900))
        val with = ExportMemoryPolicy.planCast(60 * mb, listOf(60 * mb, 60 * mb), mem(900), readerModelBytes = 100 * mb)
        assertEquals(2, without.maxResidentExtras)
        assertEquals(1, with.maxResidentExtras)
    }
}
