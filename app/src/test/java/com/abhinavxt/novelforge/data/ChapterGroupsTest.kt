package com.abhinavxt.novelforge.data

import com.abhinavxt.novelforge.data.model.Chapter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChapterGroupsTest {
    private fun ch(id: String, title: String) = Chapter(id, 0, title, "u$id", false)

    @Test
    fun parsesTrailingBracketGroup() {
        assertEquals("Group A", chapterGroup("Vol. 2 Ch. 12.5 - Title [Group A]"))
        assertEquals("X", chapterGroup("Chapter 3 [X] "))
    }

    @Test
    fun noGroupWhenNoTrailingBracket() {
        assertNull(chapterGroup("Chapter 3 - Title"))
        assertNull(chapterGroup("Chapter [3] Title"))
        assertNull(chapterGroup("Chapter 3 []"))
    }

    @Test
    fun numberKeyNormalises() {
        assertEquals("12", chapterNumberKey("Chapter 012"))
        assertEquals("12.5", chapterNumberKey("Vol. 2 Ch. 12.50 - T [G]"))
        assertEquals("0", chapterNumberKey("Ch.0"))
        assertNull(chapterNumberKey("Oneshot"))
    }

    @Test
    fun defaultPrefsChangeNothing() {
        val list = listOf(ch("a", "Ch. 1 [A]"), ch("b", "Ch. 1 [B]"))
        assertEquals(list, visibleChapters(list, GroupPrefs()))
    }

    @Test
    fun hiddenGroupDropsItsChaptersButKeepsNoGroupOnes() {
        val list = listOf(ch("a", "Ch. 1 [A]"), ch("b", "Ch. 2 [B]"), ch("c", "Ch. 3"), ch("d", "Oneshot [B]"))
        val ids = visibleChapters(list, GroupPrefs(hidden = setOf("B"))).map { it.id }
        assertEquals(listOf("a", "c"), ids)
    }

    @Test
    fun dedupeKeepsFirstWhenNoPreference() {
        val list = listOf(ch("a", "Ch. 1 [A]"), ch("b", "Ch. 1 [B]"), ch("c", "Ch. 2 [B]"))
        assertEquals(listOf("a", "c"), visibleChapters(list, GroupPrefs(dedupe = true)).map { it.id })
    }

    @Test
    fun dedupePrefersChosenGroupInPreferredOrder() {
        val list = listOf(
            ch("a", "Ch. 1 [A]"), ch("b", "Ch. 1 [B]"), ch("c", "Ch. 1 [C]"),
            ch("d", "Ch. 2 [A]"), ch("e", "Ch. 2 [C]")
        )
        val prefs = GroupPrefs(preferred = listOf("C", "B"), dedupe = true)
        assertEquals(listOf("c", "e"), visibleChapters(list, prefs).map { it.id })
    }

    @Test
    fun dedupeKeepsKeylessChaptersAndOrder() {
        val list = listOf(ch("a", "Oneshot [A]"), ch("b", "Oneshot [B]"), ch("c", "Ch. 01 [A]"), ch("d", "Ch. 1 [B]"))
        val prefs = GroupPrefs(preferred = listOf("B"), dedupe = true)
        assertEquals(listOf("a", "b", "d"), visibleChapters(list, prefs).map { it.id })
    }

    @Test
    fun dedupeIgnoresHiddenGroups() {
        val list = listOf(ch("a", "Ch. 1 [A]"), ch("b", "Ch. 1 [B]"))
        val prefs = GroupPrefs(hidden = setOf("A"), dedupe = true)
        assertEquals(listOf("b"), visibleChapters(list, prefs).map { it.id })
    }

    @Test
    fun groupsListCountsAndSorts() {
        val list = listOf(ch("a", "Ch. 1 [B]"), ch("b", "Ch. 2 [A]"), ch("c", "Ch. 3 [A]"), ch("d", "Ch. 4"))
        assertEquals(listOf("A" to 2, "B" to 1), chapterGroups(list))
    }
}
