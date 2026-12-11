package com.abhinavxt.novelforge.data

import org.junit.Assert.assertEquals
import org.junit.Test

class ReaderStatusTest {
    @Test fun footerBase() = assertEquals("45 % · 6 min left", statusFooterText(45, 6, null, null))
    @Test fun footerNoMinutes() = assertEquals("45 %", statusFooterText(45, null, null, null))
    @Test fun footerWithClockAndBattery() =
        assertEquals("45 % · 6 min left · 14:05 · 🔋 80 %", statusFooterText(45, 6, "14:05", 80))
    @Test fun rulerClampsTop() = assertEquals(0f, rulerPositionAfterDrag(0.1f, -500f, 1000f, 100f), 0.0001f)
    @Test fun rulerClampsBottom() = assertEquals(0.9f, rulerPositionAfterDrag(0.8f, 500f, 1000f, 100f), 0.0001f)
    @Test fun rulerMoves() = assertEquals(0.5f, rulerPositionAfterDrag(0.4f, 100f, 1000f, 100f), 0.0001f)
    @Test fun rulerTallerThanArea() = assertEquals(0f, rulerPositionAfterDrag(0.4f, 10f, 50f, 100f), 0f)
}
