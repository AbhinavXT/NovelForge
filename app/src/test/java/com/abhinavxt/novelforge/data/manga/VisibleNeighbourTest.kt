package com.abhinavxt.novelforge.data.manga

import com.abhinavxt.novelforge.data.GroupPrefs
import com.abhinavxt.novelforge.data.model.Chapter
import com.abhinavxt.novelforge.data.visibleChapters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VisibleNeighbourTest {
    private fun ch(id: String, n: Int, title: String) = Chapter(id, n, title, "u$id")

    private val all = listOf(
        ch("a1", 1, "Ch. 1 [A]"),
        ch("b1", 2, "Ch. 1 [B]"),
        ch("a2", 3, "Ch. 2 [A]"),
        ch("b2", 4, "Ch. 2 [B]"),
        ch("a3", 5, "Ch. 3 [A]")
    )

    private fun next(prefs: GroupPrefs, from: String) =
        visibleNeighbour(all, visibleChapters(all, prefs).map { it.id }.toSet(), from, 1)?.id

    private fun prev(prefs: GroupPrefs, from: String) =
        visibleNeighbour(all, visibleChapters(all, prefs).map { it.id }.toSet(), from, -1)?.id

    @Test fun noGroupsKeepsOrder() {
        assertEquals("b1", next(GroupPrefs(), "a1"))
        assertEquals("a2", next(GroupPrefs(), "b1"))
        assertEquals("a2", prev(GroupPrefs(), "b2"))
        assertNull(prev(GroupPrefs(), "a1"))
        assertNull(next(GroupPrefs(), "a3"))
    }

    @Test fun hiddenGroupIsSkipped() {
        val p = GroupPrefs(hidden = setOf("B"))
        assertEquals("a2", next(p, "a1"))
        assertEquals("a3", next(p, "a2"))
        assertEquals("a1", prev(p, "a2"))
    }

    @Test fun duplicatesPreferStarredGroup() {
        val p = GroupPrefs(preferred = listOf("B"), dedupe = true)
        // visible: b1, b2, a3
        assertEquals("b2", next(p, "b1"))
        assertEquals("a3", next(p, "b2"))
        assertEquals("b1", prev(p, "b2"))
    }

    @Test fun openedHiddenChapterContinuesFromItsPlace() {
        val p = GroupPrefs(hidden = setOf("B"))
        assertEquals("a2", next(p, "b1"))
        assertEquals("a1", prev(p, "b1"))
        assertEquals("a3", next(p, "b2"))
    }

    @Test fun nothingVisibleBeyondEndsOrUnknownId() {
        val p = GroupPrefs(hidden = setOf("A"))
        assertNull(next(p, "b2"))
        assertNull(prev(p, "b1"))
        assertNull(visibleNeighbour(all, setOf("a1"), "zz", 1))
    }
}
