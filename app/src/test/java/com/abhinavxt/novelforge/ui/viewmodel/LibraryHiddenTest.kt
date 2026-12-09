package com.abhinavxt.novelforge.ui.viewmodel

import com.abhinavxt.novelforge.data.database.CategoryEntity
import com.abhinavxt.novelforge.data.filterHidden
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryHiddenTest {
    private val cats = listOf(
        CategoryEntity(id = 1, name = "Shelf"),
        CategoryEntity(id = 2, name = "Private", hidden = true)
    )

    @Test
    fun concealedLeavesHiddenCategoriesOut() {
        assertEquals(listOf(1L), visibleCategories(cats, revealed = false).map { it.id })
    }

    @Test
    fun revealedKeepsEveryCategory() {
        assertEquals(listOf(1L, 2L), visibleCategories(cats, revealed = true).map { it.id })
    }

    @Test
    fun titlesInHiddenCategoriesFollowReveal() {
        val ids = listOf("a", "b", "c")
        val hidden = setOf("b")
        assertEquals(listOf("a", "c"), filterHidden(ids, { it }, hidden, revealed = false))
        assertEquals(ids, filterHidden(ids, { it }, hidden, revealed = true))
    }

    @Test
    fun manageListsHiddenCategoriesEvenWhenConcealed() {
        val allHidden = listOf(
            CategoryEntity(id = 1, name = "A", hidden = true),
            CategoryEntity(id = 2, name = "B", hidden = true)
        )
        assertEquals(emptyList<CategoryEntity>(), visibleCategories(allHidden, revealed = false))
        assertEquals(listOf(1L, 2L), manageableCategories(allHidden).map { it.id })
        assertFalse(showNoCategoriesText(manageableCategories(allHidden)))
    }

    @Test
    fun noCategoriesTextOnlyWithZeroCategories() {
        assertTrue(showNoCategoriesText(manageableCategories(emptyList())))
        assertFalse(showNoCategoriesText(manageableCategories(cats)))
    }
}
