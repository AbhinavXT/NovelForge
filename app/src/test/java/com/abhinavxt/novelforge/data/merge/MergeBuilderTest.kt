package com.abhinavxt.novelforge.data.merge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MergeBuilderTest {
    private fun ch(m: String, n: Double) = MergeChapter("$m-$n", n, "Chapter ${n.toString().removeSuffix(".0")}")
    private fun mem(id: String, vararg n: Int, pinned: Set<String> = emptySet()) =
        MergeMember(id, n.map { ch(id, it.toDouble()) }, pinned)
    private fun built(r: MergeResult) = r as MergeResult.Built
    private fun ids(r: MergeResult) = built(r).rows.map { it.chapterId }
    private fun ex(m: String, n: Int, num: Int, dl: Boolean = false) =
        ExistingRow("$m-$n.0", m, num, dl, "Chapter $n", n.toDouble())

    @Test fun tailExtension() {
        val r = built(MergeBuilder.build(listOf(mem("a", 1, 2, 3), mem("b", 2, 3, 4, 5)), emptyList()))
        assertEquals(listOf("a-1.0", "a-2.0", "a-3.0", "b-4.0", "b-5.0"), r.rows.map { it.chapterId })
        assertEquals((1..5).toList(), r.rows.map { it.number })
        assertEquals(2, r.report.sharedKeys)
        assertEquals(2, r.report.addedPerMember["b"])
    }

    @Test fun gapFill() {
        val r = MergeBuilder.build(listOf(mem("a", 1, 2, 4), mem("b", 1, 2, 3, 4)), emptyList())
        assertEquals(listOf("a-1.0", "a-2.0", "b-3.0", "a-4.0"), ids(r))
    }

    @Test fun fractionalKeyAndNormalisation() {
        val a = MergeMember("a", listOf(ch("a", 12.0), MergeChapter("a-x", null, "Chapter 12.50"), ch("a", 13.0)))
        val b = MergeMember("b", listOf(ch("b", 12.0), ch("b", 12.5), ch("b", 13.0)))
        val r = built(MergeBuilder.build(listOf(a, b), emptyList()))
        assertEquals(listOf("a-12.0", "a-x", "a-13.0"), r.rows.map { it.chapterId })
        assertEquals(12.5, r.rows[1].key!!, 0.0)
    }

    @Test fun keylessKeptInTopMemberAndAnchored() {
        val a = MergeMember("a", listOf(MergeChapter("a-p", null, "Prologue"), ch("a", 1.0), MergeChapter("a-s", null, "Side story")) + (2..10).map { ch("a", it.toDouble()) })
        val r = built(MergeBuilder.build(listOf(a, mem("b", 1, 2, 11)), emptyList()))
        assertEquals(listOf("a-p", "a-1.0", "a-s") + (2..10).map { "a-$it.0" } + "b-11.0", r.rows.map { it.chapterId })
    }

    @Test fun keylessHiddenFromLowerMember() {
        val b = MergeMember("b", listOf(MergeChapter("b-p", null, "Announcement")) + (1..9).map { ch("b", it.toDouble()) })
        val r = built(MergeBuilder.build(listOf(mem("a", 1, 2), b), emptyList()))
        assertTrue("b-p" !in r.rows.map { it.chapterId })
        assertEquals(1, r.report.hiddenKeyless["b"])
    }

    @Test fun partGroupingServedByOneMember() {
        val a = MergeMember("a", listOf(MergeChapter("a1", null, "Chapter 5 part 1"), MergeChapter("a2", null, "Chapter 5 part 2"), ch("a", 6.0)))
        val b = MergeMember("b", listOf(MergeChapter("b1", null, "Chapter 5"), ch("b", 6.0)))
        assertEquals(listOf("b1", "b-6.0"), ids(MergeBuilder.build(listOf(b, a), emptyList())))
        val r2 = built(MergeBuilder.build(listOf(a, b), emptyList()))
        assertEquals(listOf("a1", "a2", "a-6.0"), r2.rows.map { it.chapterId })
        assertEquals(listOf(1, 2, 3), r2.rows.map { it.number })
    }

    @Test fun stickyWinnerAfterPriorityChange() {
        val existing = listOf(ex("a", 1, 1), ex("a", 2, 2))
        val r = built(MergeBuilder.build(listOf(mem("b", 1, 2, 3), mem("a", 1, 2)), existing))
        assertEquals(listOf("a-1.0", "a-2.0", "b-3.0"), r.rows.map { it.chapterId })
        assertTrue(r.diff.rekeyed.isEmpty())
    }

    @Test fun pinOverridesSticky() {
        val existing = listOf(ex("a", 1, 1), ex("a", 2, 2))
        val r = built(MergeBuilder.build(listOf(mem("a", 1, 2), mem("b", 1, 2, pinned = setOf("b-2.0"))), existing))
        assertEquals(listOf("a-1.0", "b-2.0"), r.rows.map { it.chapterId })
        assertEquals(listOf(Rekey("a-2.0", "b-2.0", "b")), r.diff.rekeyed)
    }

    @Test fun downloadedNeverSwitched() {
        val existing = listOf(ex("a", 1, 1, dl = true), ex("a", 2, 2))
        val r = built(MergeBuilder.build(listOf(mem("b", 1, 2), mem("a", 1, 2)), existing))
        assertEquals("a-1.0", r.rows[0].chapterId)
        assertEquals("a-2.0", r.rows[1].chapterId) // not downloaded but sticky: stays
        val pinned = built(MergeBuilder.build(listOf(mem("a", 1, 2), mem("b", 1, 2, pinned = setOf("b-1.0"))), existing))
        assertEquals("a-1.0", pinned.rows[0].chapterId) // pin on a downloaded slot is ignored
    }

    @Test fun downloadedKeptWhenRemovedUpstream() {
        val existing = listOf(ex("a", 1, 1, dl = true), ex("a", 2, 2, dl = true), ex("a", 3, 3))
        val r = built(MergeBuilder.build(listOf(mem("a", 1), mem("b", 2, 3)), existing))
        assertEquals(listOf("a-1.0", "a-2.0", "b-3.0"), r.rows.map { it.chapterId })
        assertEquals(listOf(Rekey("a-3.0", "b-3.0", "b")), r.diff.rekeyed)
        assertTrue(r.diff.deletedChapterIds.isEmpty())
    }

    @Test fun nonAlignableRefused() {
        val junk = MergeMember("x", (1..10).map { MergeChapter("x$it", null, "Story $it") })
        assertEquals(MergeResult.Refused(listOf("x")), MergeBuilder.build(listOf(mem("a", 1, 2), junk), emptyList()))
        val shuffled = MergeMember("y", listOf(5, 1, 4, 2, 3, 9, 8).map { ch("y", it.toDouble()) })
        assertTrue(MergeBuilder.build(listOf(mem("a", 1, 2), shuffled), emptyList()) is MergeResult.Refused)
    }

    @Test fun renumberOnMidInsert() {
        val existing = listOf(ex("a", 1, 1), ex("a", 3, 2), ex("a", 4, 3))
        val r = built(MergeBuilder.build(listOf(mem("a", 1, 3, 4), mem("b", 1, 2, 3, 4)), existing))
        assertEquals(listOf("a-1.0", "b-2.0", "a-3.0", "a-4.0"), r.rows.map { it.chapterId })
        assertEquals(listOf("b-2.0"), r.diff.inserted.map { it.chapterId })
        assertEquals(listOf(Renumber("a-3.0", 2, 3), Renumber("a-4.0", 3, 4)), r.diff.renumbered)
    }
}
