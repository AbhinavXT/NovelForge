package com.abhinavxt.novelforge.ui.viewmodel

import com.abhinavxt.novelforge.data.model.NovelPreview
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SurpriseTest {
    private fun p(id: String, title: String) = NovelPreview(id, title, "", null, "", "")
    private val novel = { _: NovelPreview -> "NOVEL" }

    @Test fun emptyListGivesNull() {
        assertNull(pickSurprise(emptyList(), novel, emptySet(), emptySet(), emptySet(), Random(1)))
    }

    @Test fun everythingExcludedGivesNull() {
        val items = listOf(p("a", "Owned"), p("b", "Same Title"), p("c", "Nope"))
        val r = pickSurprise(items, novel, setOf("a"), setOf("NOVEL|same title"), setOf("NOVEL|nope"), Random(1))
        assertNull(r)
    }

    @Test fun onlyTheAllowedBookIsEverPicked() {
        val items = listOf(p("a", "Owned"), p("b", "Fresh"), p("c", "Dismissed"), p("d", "Keyed"))
        repeat(30) { seed ->
            val r = pickSurprise(items, novel, setOf("a"), setOf("NOVEL|keyed"), setOf("NOVEL|dismissed"), Random(seed))
            assertEquals("b", r?.id)
        }
    }

    @Test fun typeIsPartOfTheKey() {
        val items = listOf(p("a", "Shared"))
        // A library comic of the same title does not hide the novel.
        assertEquals("a", pickSurprise(items, novel, emptySet(), setOf("MANGA|shared"), emptySet(), Random(1))?.id)
        assertNull(pickSurprise(items, { "MANGA" }, emptySet(), setOf("MANGA|shared"), emptySet(), Random(1)))
    }

    @Test fun pickingVariesAcrossCandidates() {
        val items = (1..6).map { p("id$it", "T$it") }
        val seen = (0..40).mapNotNull { pickSurprise(items, novel, SurpriseExclusions(), Random(it))?.id }.toSet()
        assertTrue(seen.size > 1)
    }
}
