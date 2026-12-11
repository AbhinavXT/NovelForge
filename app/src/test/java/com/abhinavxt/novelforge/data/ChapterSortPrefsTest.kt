package com.abhinavxt.novelforge.data

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.ui.viewmodel.orderChapters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ChapterSortPrefsTest {

    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun filtersRoundTripPerBookAndClear() {
        val prefs = ChapterSortPrefs(context)
        assertFalse(prefs.filters("fb").isActive)
        prefs.setFilters("fa", ChapterFilters(unread = true, bookmarked = true))
        val reopened = ChapterSortPrefs(context)
        assertEquals(ChapterFilters(unread = true, bookmarked = true), reopened.filters("fa"))
        assertFalse(reopened.filters("fb").isActive)
        reopened.setFilters("fa", ChapterFilters())
        assertFalse(ChapterSortPrefs(context).filters("fa").isActive)
    }

    @Test
    fun titleModeIsGlobalAndDefaultsToTitleAndNumber() {
        assertEquals(ChapterTitleMode.TITLE_AND_NUMBER, ChapterSortPrefs(context).titleMode())
        ChapterSortPrefs(context).setTitleMode(ChapterTitleMode.NUMBER_ONLY)
        assertEquals(ChapterTitleMode.NUMBER_ONLY, ChapterSortPrefs(context).titleMode())
        ChapterSortPrefs(context).setTitleMode(ChapterTitleMode.TITLE_AND_NUMBER)
        assertEquals(ChapterTitleMode.TITLE_AND_NUMBER, ChapterSortPrefs(context).titleMode())
    }

    @Test
    fun defaultsToAscending() {
        assertFalse(ChapterSortPrefs(context).isDescending("book"))
    }

    @Test
    fun choiceIsPerBookAndSurvivesANewInstance() {
        ChapterSortPrefs(context).setDescending("a", true)
        val reopened = ChapterSortPrefs(context)
        assertTrue(reopened.isDescending("a"))
        assertFalse(reopened.isDescending("b"))
    }

    @Test
    fun switchingBackToAscendingIsRemembered() {
        val prefs = ChapterSortPrefs(context)
        prefs.setDescending("a", true)
        prefs.setDescending("a", false)
        assertFalse(ChapterSortPrefs(context).isDescending("a"))
    }

    @Test
    fun sortModeDefaultsToSourceAndIsRememberedPerBook() {
        val prefs = ChapterSortPrefs(context)
        assertEquals(ChapterSortMode.SOURCE, prefs.sortMode("a"))
        prefs.setSortMode("a", ChapterSortMode.NUMBER)
        assertEquals(ChapterSortMode.NUMBER, ChapterSortPrefs(context).sortMode("a"))
        assertEquals(ChapterSortMode.SOURCE, ChapterSortPrefs(context).sortMode("b"))
        prefs.setSortMode("a", ChapterSortMode.SOURCE)
        assertEquals(ChapterSortMode.SOURCE, ChapterSortPrefs(context).sortMode("a"))
    }

    @Test
    fun keepsSourceOrderAscendingAndReversesItDescending() {
        // Zero and repeated numbers must not be shuffled: the list follows the source.
        val chapters = listOf(0, 3, 3, 1)
        assertEquals(listOf(0, 3, 3, 1), orderChapters(chapters, descending = false))
        assertEquals(listOf(1, 3, 3, 0), orderChapters(chapters, descending = true))
    }

    @Test
    fun groupPrefsRoundTripPerSeries() {
        val prefs = ChapterSortPrefs(context)
        assertTrue(prefs.groupPrefs("a").isDefault)
        val value = GroupPrefs(hidden = setOf("X", "Y Z"), preferred = listOf("B", "A"), dedupe = true)
        prefs.setGroupPrefs("a", value)
        assertEquals(value, ChapterSortPrefs(context).groupPrefs("a"))
        assertTrue(prefs.groupPrefs("b").isDefault)
        prefs.setGroupPrefs("a", GroupPrefs())
        assertTrue(ChapterSortPrefs(context).groupPrefs("a").isDefault)
    }

    @Test
    fun buildChapterRowsAppliesGroupPrefs() {
        val list = listOf(
            com.abhinavxt.novelforge.data.model.Chapter("a", 1, "Ch. 1 [A]", "u", false),
            com.abhinavxt.novelforge.data.model.Chapter("b", 2, "Ch. 1 [B]", "u", false)
        )
        val rows = com.abhinavxt.novelforge.ui.screens.buildChapterRows(
            list, false, ChapterFilters(), "", emptySet(), GroupPrefs(preferred = listOf("B"), dedupe = true)
        )
        assertEquals(listOf("b"), rows.map { it.chapter.id })
    }
}
