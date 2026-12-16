package com.abhinavxt.novelforge.data.discovery

import com.abhinavxt.novelforge.data.model.NovelPreview
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TitleKeyTest {
    private fun p(title: String, author: String = "") = NovelPreview("i", title, author, null, "", "S")

    @Test fun `bookStatusOf maps known words`() {
        assertEquals(BookStatus.COMPLETED, bookStatusOf("Completed"))
        assertEquals(BookStatus.COMPLETED, bookStatusOf("ENDED"))
        assertEquals(BookStatus.COMPLETED, bookStatusOf(" finished "))
        assertEquals(BookStatus.ONGOING, bookStatusOf("Ongoing"))
        assertEquals(BookStatus.ONGOING, bookStatusOf("RELEASING"))
        assertEquals(BookStatus.ONGOING, bookStatusOf("Publishing"))
        assertEquals(BookStatus.HIATUS, bookStatusOf("On Hiatus"))
        assertEquals(BookStatus.CANCELLED, bookStatusOf("Cancelled"))
        assertEquals(BookStatus.CANCELLED, bookStatusOf("ABANDONED"))
        assertEquals(BookStatus.CANCELLED, bookStatusOf("Dropped"))
    }

    @Test fun `bookStatusOf is null for unknown`() {
        assertNull(bookStatusOf(null))
        assertNull(bookStatusOf(""))
        assertNull(bookStatusOf("   "))
        assertNull(bookStatusOf("weird"))
    }

    @Test fun `titleKey combines type and normalized title`() {
        assertEquals("NOVEL|" + com.abhinavxt.novelforge.data.normalizeTitle("Solo  Leveling"), titleKey("NOVEL", "Solo  Leveling"))
        assertEquals(titleKey("MANGA", "Solo Leveling"), titleKey("MANGA", " solo leveling "))
        assertFalse(titleKey("NOVEL", "A") == titleKey("MANGA", "A"))
    }

    @Test fun `sameBook needs same title and compatible authors`() {
        assertTrue(sameBook(p("Solo Leveling", "Chugong"), p("solo leveling", "chugong")))
        assertTrue(sameBook(p("Solo Leveling", ""), p("Solo Leveling", "Chugong")))
        assertTrue(sameBook(p("Solo Leveling", "Chugong"), p("Solo Leveling", "")))
        assertFalse(sameBook(p("Solo Leveling", "Chugong"), p("Solo Leveling", "Someone Else")))
        assertFalse(sameBook(p("Solo Leveling"), p("Other Title")))
        assertFalse(sameBook(p("Solo Leveling"), p("Solo Leveling"), "NOVEL", "MANGA"))
    }
}
