package com.abhinavxt.novelforge.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MatchLibraryBookTest {
    private val books = listOf("a" to "Lord of the Mysteries", "b" to "Re:Zero – Starting Life")

    @Test fun matchesIgnoringCaseAndPunctuation() {
        assertEquals("a", matchLibraryBook("lord of the mysteries", books))
        assertEquals("b", matchLibraryBook("Re Zero Starting Life", books))
        assertEquals("a", matchLibraryBook("Lord_of_the_Mysteries", books))
    }

    @Test fun noMatchOrBlank() {
        assertNull(matchLibraryBook("Other", books))
        assertNull(matchLibraryBook("   ", books))
    }
}
