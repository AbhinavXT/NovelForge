package com.abhinavxt.novelforge.data

import org.junit.Assert.assertEquals
import org.junit.Test

class BookChapterIndexTest {
    @Test fun usesPositionInOrder() = assertEquals(2, bookChapterIndex(listOf("a", "b", "c"), "c", 40))
    @Test fun fallsBackToNumber() = assertEquals(4, bookChapterIndex(listOf("a"), "z", 5))
    @Test fun fallbackNeverNegative() = assertEquals(0, bookChapterIndex(emptyList(), "z", 0))
}
