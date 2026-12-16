package com.abhinavxt.novelforge.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShelfSpineTest {
    @Test fun stableAndInRange() {
        assertEquals(ShelfSpine.fallbackColor("Dune"), ShelfSpine.fallbackColor("Dune"))
        for (n in listOf(0, 50, 1000)) for (h in listOf(0, 3, 12345, Int.MAX_VALUE)) {
            assertTrue(ShelfSpine.widthDp(n, h) in 30..46)
            assertTrue(ShelfSpine.heightDp(h) in 150..174)
        }
    }

    @Test fun textContrast() {
        assertEquals(0xFF000000.toInt(), ShelfSpine.textColor(0xFFFFFF00.toInt()))
        assertEquals(0xFFFFFFFF.toInt(), ShelfSpine.textColor(0xFF000080.toInt()))
    }

    @Test fun packsRows() {
        assertEquals(listOf(0..1, 2..3), ShelfSpine.packRows(listOf(30, 30, 30, 30), 70, 4))
        assertEquals(listOf(0..0), ShelfSpine.packRows(listOf(100), 50, 4))
    }
}
