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
    fun keepsSourceOrderAscendingAndReversesItDescending() {
        // Zero and repeated numbers must not be shuffled: the list follows the source.
        val chapters = listOf(0, 3, 3, 1)
        assertEquals(listOf(0, 3, 3, 1), orderChapters(chapters, descending = false))
        assertEquals(listOf(1, 3, 3, 0), orderChapters(chapters, descending = true))
    }
}
