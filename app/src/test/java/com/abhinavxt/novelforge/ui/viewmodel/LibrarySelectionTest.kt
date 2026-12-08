package com.abhinavxt.novelforge.ui.viewmodel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class LibrarySelectionTest {
    @Test fun toggleAddsAndRemoves() {
        assertEquals(setOf("a"), toggleSelection(emptySet(), "a"))
        assertEquals(emptySet<String>(), toggleSelection(setOf("a"), "a"))
    }

    @Test fun selectAllKeepsHiddenSelection() {
        assertEquals(setOf("x", "a", "b"), selectAllVisible(setOf("x", "a"), listOf("a", "b")))
    }

    @Test fun invertOnlyTouchesVisible() {
        assertEquals(setOf("x", "b"), invertVisible(setOf("x", "a"), listOf("a", "b")))
        assertEquals(setOf("a", "b"), invertVisible(emptySet(), listOf("a", "b")))
    }

    @Test fun pruneDropsMissing() {
        assertEquals(setOf("a"), pruneSelection(setOf("a", "gone"), listOf("a", "b")))
        val s = setOf("a")
        assertSame(s, pruneSelection(s, listOf("a", "b")))
    }

    @Test fun triStateCounts() {
        val map = mapOf("a" to setOf(1L, 2L), "b" to setOf(1L), "c" to emptySet())
        assertEquals(mapOf(1L to TriState.ALL, 2L to TriState.SOME), categoryDialogState(setOf("a", "b"), map))
        assertEquals(mapOf(1L to TriState.SOME, 2L to TriState.SOME), categoryDialogState(setOf("a", "c"), map))
        assertEquals(emptyMap<Long, TriState>(), categoryDialogState(emptySet(), map))
    }

    @Test fun changesIgnoreUntouchedSome() {
        val initial = mapOf(1L to TriState.SOME, 2L to TriState.ALL, 3L to TriState.SOME)
        val final = mapOf(1L to TriState.SOME, 2L to TriState.NONE, 3L to TriState.ALL, 4L to TriState.ALL)
        assertEquals(setOf(3L, 4L) to setOf(2L), categoryChanges(initial, final))
    }

    @Test fun someToNoneRemoves() {
        assertEquals(emptySet<Long>() to setOf(1L), categoryChanges(mapOf(1L to TriState.SOME), mapOf(1L to TriState.NONE)))
    }

    @Test fun cycle() {
        assertEquals(TriState.ALL, cycleTriState(TriState.NONE))
        assertEquals(TriState.ALL, cycleTriState(TriState.SOME))
        assertEquals(TriState.NONE, cycleTriState(TriState.ALL))
    }

    @Test fun bulkDownloadableSkipsImportedAndArchived() {
        val (ok, skipped) = bulkDownloadable(listOf("src_1", "local_2", "src_3"), setOf("src_3"))
        assertEquals(listOf("src_1"), ok)
        assertEquals(2, skipped)
    }
}
