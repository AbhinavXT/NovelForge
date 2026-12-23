package com.abhinavxt.novelforge.worker

import org.junit.Assert.assertEquals
import org.junit.Test

class CbzRangeTest {
    // Ordinals starting at 0 and a repeated number: position and number disagree.
    private val numbers = listOf(0, 1, 2, 2, 4, 5, 6, 7, 8, 9)

    @Test fun `range picks list positions, not numbers`() {
        assertEquals(listOf(8), inListPositions(numbers, 9, 9))
        assertEquals(listOf(2, 2), inListPositions(numbers, 3, 4))
    }

    @Test fun `the default range keeps every chapter and out of range is empty`() {
        assertEquals(numbers, inListPositions(numbers, Int.MIN_VALUE, Int.MAX_VALUE))
        assertEquals(emptyList<Int>(), inListPositions(numbers, 11, 12))
    }
}
