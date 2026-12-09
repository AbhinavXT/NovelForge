package com.abhinavxt.novelforge.data.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SpokenOffsetMapTest {

    private fun map(display: String, spoken: String) = SpokenOffsetMap.build(display, spoken)!!

    @Test fun unchangedTextMapsOneToOne() {
        val m = map("The cat sat.", "The cat sat.")
        assertEquals(4 until 7, m.toDisplay(4, 7))
    }

    @Test fun longerReplacementShiftsLaterWords() {
        val display = "Li ran home."
        val spoken = "Lee Wei ran home."
        val m = map(display, spoken)
        val ran = spoken.indexOf("ran")
        assertEquals(display.indexOf("ran") until display.indexOf("ran") + 3, m.toDisplay(ran, ran + 3))
    }

    @Test fun shorterReplacementShiftsLaterWords() {
        val display = "Doctor Smith ran home."
        val spoken = "Dr Smith ran home."
        val m = map(display, spoken)
        val home = spoken.indexOf("home")
        assertEquals(display.indexOf("home") until display.indexOf("home") + 4, m.toDisplay(home, home + 4))
    }

    @Test fun rangeInsideReplacedSpanCoversWholeSpan() {
        val display = "Hello Xiaolong, hi."
        val spoken = "Hello Shao Long, hi."
        val m = map(display, spoken)
        val long = spoken.indexOf("Long")
        assertEquals(6 until 14, m.toDisplay(long, long + 4))
    }

    @Test fun removedTextIsSkipped() {
        val display = "Hello * world"
        val spoken = "Hello world"
        val m = map(display, spoken)
        val w = spoken.indexOf("world")
        assertEquals(display.indexOf("world") until display.length, m.toDisplay(w, spoken.length))
    }

    @Test fun outOfRangeHasNoDisplayRange() {
        val m = map("Ok (sic) go.", "Ok go.")
        assertNull(m.toDisplay(100, 105))
        assertNull(m.toDisplay(3, 3))
    }

    @Test fun quotePartOffsetIsAddedByTheCaller() {
        // The part "said Li." starts 6 characters into its sentence; the map works on the part text.
        val m = map("said Li.", "said Lee.")
        val lee = "said Lee.".indexOf("Lee")
        val r = m.toDisplay(lee, lee + 3)!!
        assertEquals(5 until 7, r)
        assertEquals(11 until 13, (r.first + 6) until (r.last + 7))
    }

    @Test fun hopelessRewriteGivesNoMap() {
        assertNull(SpokenOffsetMap.build("a".repeat(500), "b".repeat(500)))
    }
}
