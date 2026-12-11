package com.abhinavxt.novelforge.data

import org.junit.Assert.assertEquals
import org.junit.Test

class ReaderStatusTest {
    @Test fun footerBase() = assertEquals("45 % · 6 min left", statusFooterText(45, 6, null, null))
    @Test fun footerNoMinutes() = assertEquals("45 %", statusFooterText(45, null, null, null))
    @Test fun footerWithClockAndBattery() =
        assertEquals("45 % · 6 min left · 14:05 · 🔋 80 %", statusFooterText(45, 6, "14:05", 80))
}
