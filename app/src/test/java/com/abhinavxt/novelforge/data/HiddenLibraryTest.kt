package com.abhinavxt.novelforge.data

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.model.Chapter
import com.abhinavxt.novelforge.data.model.Novel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HiddenLibraryTest {

    private lateinit var db: AppDatabase
    private lateinit var repo: NovelRepository

    private fun novel(id: String) = Novel(
        id = id, title = "T $id", author = "A", coverUrl = null, description = "", source = "Site", status = "Ongoing",
        chapters = listOf(Chapter(id = "${id}_c1", number = 1, title = "C1", url = "https://x/$id/1"))
    )

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Application>(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        repo = NovelRepository(db)
    }

    @After
    fun tearDown() {
        HiddenLibrary.conceal()
        db.close()
    }

    @Test
    fun filterHiddenDropsHiddenOnlyWhenConcealed() {
        val items = listOf("a", "b", "c")
        assertEquals(listOf("a", "c"), filterHidden(items, { it }, setOf("b"), revealed = false))
        assertEquals(items, filterHidden(items, { it }, setOf("b"), revealed = true))
        assertEquals(items, filterHidden(items, { it }, emptySet(), revealed = false))
    }

    @Test
    fun revealAndConcealToggleTheFlow() {
        assertFalse(HiddenLibrary.revealed.value)
        HiddenLibrary.reveal()
        assertTrue(HiddenLibrary.revealed.value)
        HiddenLibrary.conceal()
        assertFalse(HiddenLibrary.revealed.value)
    }

    @Test
    fun titleInAnyHiddenCategoryIsHidden() = runBlocking {
        repo.addToLibrary(novel("a")); repo.addToLibrary(novel("b")); repo.addToLibrary(novel("c"))
        val secret = repo.createCategory("Secret")
        val plain = repo.createCategory("Plain")
        repo.setNovelCategories("a", setOf(secret, plain))   // also in a visible category: still hidden
        repo.setNovelCategories("b", setOf(plain))
        assertTrue(repo.hiddenNovelIds().first().isEmpty())
        repo.setCategoryHidden(secret, true)
        assertEquals(setOf("a"), repo.hiddenNovelIds().first())
        assertEquals(setOf(secret), repo.hiddenCategoryIds().first())
        repo.setCategoryHidden(secret, false)
        assertTrue(repo.hiddenNovelIds().first().isEmpty())
    }

    @Test
    fun deletingAHiddenCategoryUnhidesItsTitles() = runBlocking {
        repo.addToLibrary(novel("a"))
        val secret = repo.createCategory("Secret")
        repo.setNovelCategories("a", setOf(secret))
        repo.setCategoryHidden(secret, true)
        repo.deleteCategory(secret)
        assertTrue(repo.hiddenNovelIds().first().isEmpty())
    }

    @Test
    fun backupRestoreKeepsHiddenFlag() = runBlocking {
        repo.addToLibrary(novel("a"))
        repo.restoreCategoriesForBackup(listOf(7L to "Secret", 8L to "Open"), listOf("a" to 7L), setOf(7L))
        assertEquals(setOf("a"), repo.hiddenNovelIds().first())
        // Restoring a visible copy never un-hides.
        repo.restoreCategoriesForBackup(listOf(7L to "Secret"), listOf("a" to 7L), emptySet())
        assertEquals(setOf("a"), repo.hiddenNovelIds().first())
    }

    @Test
    fun updateErrorsRecordReplaceClearAndFollowRemoval() = runBlocking {
        repo.addToLibrary(novel("a")); repo.addToLibrary(novel("b"))
        repo.recordUpdateError("a", "T a", "timeout")
        repo.recordUpdateError("a", "T a", "offline")      // one row per title
        repo.recordUpdateError("b", "T b", "gone")
        assertEquals(2, repo.updateErrors().first().size)
        assertEquals("offline", repo.updateErrors().first().first { it.novelId == "a" }.message)
        repo.clearUpdateError("b")
        assertEquals(listOf("a"), repo.updateErrors().first().map { it.novelId })
        repo.removeRowsFromLibrary("a")
        assertTrue(repo.updateErrors().first().isEmpty())
    }

    @Test
    fun migrateNovelDropsOldUpdateError() = runBlocking {
        repo.addToLibrary(novel("old"))
        repo.recordUpdateError("old", "T", "dead site")
        repo.migrateNovel("old", novel("new"))
        assertTrue(repo.updateErrors().first().isEmpty())
    }
}
