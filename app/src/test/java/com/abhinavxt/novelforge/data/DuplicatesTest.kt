package com.abhinavxt.novelforge.data

import com.abhinavxt.novelforge.data.model.Novel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DuplicatesTest {
    private fun novel(id: String, title: String, type: String = "NOVEL") =
        Novel(id, title, "", null, "", "src", "Ongoing", emptyList(), type)

    @Test fun `case accents and punctuation are ignored`() {
        assertEquals("cafe society", normalizeTitle("  Café   Society! "))
        assertEquals(normalizeTitle("Re:Zero"), normalizeTitle("re zero"))
        assertEquals("rock and roll", normalizeTitle("Rock & Roll"))
    }

    @Test fun `leading the and trailing tags are dropped`() {
        assertEquals("wandering inn", normalizeTitle("The Wandering Inn"))
        assertEquals("wandering inn", normalizeTitle("The Wandering Inn (Novel) [Official]"))
        assertEquals("tag only", normalizeTitle("(Tag Only)"))
    }

    @Test fun `cjk is unchanged and blank stays blank`() {
        assertEquals("斗破苍穹", normalizeTitle("斗破苍穹"))
        assertEquals("", normalizeTitle("  "))
    }

    @Test fun `same id is excluded and content type must match`() {
        val c = novel("a", "The Book")
        val lib = listOf(novel("a", "The Book"), novel("b", "Book (Novel)"), novel("c", "Book", "MANGA"), novel("d", "Other"))
        assertEquals(listOf("b"), findDuplicates(c, lib).map { it.id })
    }

    @Test fun `blank titles never match`() {
        assertTrue(findDuplicates(novel("a", ""), listOf(novel("b", " "))).isEmpty())
    }
}
