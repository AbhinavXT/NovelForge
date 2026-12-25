package com.abhinavxt.novelforge.ui.viewmodel

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.NovelRepository
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.model.Novel
import com.abhinavxt.novelforge.data.model.NovelPreview
import com.abhinavxt.novelforge.data.source.Source
import com.abhinavxt.novelforge.data.source.SourceManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A fresh install has no extensions: the screens that use sources must still open. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class NoSourcesViewModelTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).allowMainThreadQueries().build()

    @Before
    fun noSources() = SourceManager.getAllSources().forEach { SourceManager.unregisterSource(it.id) }

    @After
    fun close() {
        noSources() // SourceManager is process-wide: leave no fake source behind.
        db.close()
    }

    private fun idle() = shadowOf(android.os.Looper.getMainLooper()).idle()

    @Test
    fun `browse opens with no source and reports it`() {
        val vm = BrowseViewModel(app)
        idle()
        assertNull(vm.selectedSource.value)
        assertEquals(SourceManager.NO_SOURCES_MESSAGE, vm.catalog.value.error)
        vm.search("x")
        assertEquals(SourceManager.NO_SOURCES_MESSAGE, vm.searchResults.value.error)
    }

    @Test
    fun `migration says there are no extensions`() {
        val vm = MigrationViewModel(NovelRepository(db), "rr_1", "Book", scope = CoroutineScope(Dispatchers.Unconfined))
        assertEquals(MigrationState.Failed(SourceManager.NO_SOURCES_MESSAGE), vm.state.value)
    }

    @Test
    fun `removing the selected source leaves an all-sources search running`() {
        val release = CompletableDeferred<Unit>()
        SourceManager.registerSource(source("first", release))
        SourceManager.registerSource(source("second", release))
        val vm = SearchViewModel(NovelRepository(db), app)
        idle()
        vm.selectAllSources()
        vm.onSearchQueryChange("x")
        vm.searchNow()
        fun searching() = (vm.uiState.value as? SearchUiState.SuccessGrouped)?.searching
        fun await(expected: Int) {
            val deadline = System.currentTimeMillis() + 10_000
            while (searching() != expected && System.currentTimeMillis() < deadline) {
                Thread.sleep(20)
                idle()
            }
            assertEquals(expected, searching())
        }
        await(2)

        SourceManager.unregisterSource(vm.selectedSource.value!!.id)
        idle()
        release.complete(Unit)

        await(0)
    }

    private fun source(id: String, release: CompletableDeferred<Unit>) = object : Source {
        override val id = id
        override val name = id
        override val baseUrl = "https://$id.example"
        override suspend fun search(query: String): List<NovelPreview> {
            release.await()
            return emptyList()
        }
        override suspend fun getPopular(page: Int) = emptyList<NovelPreview>()
        override suspend fun getNovelDetails(novelUrl: String): Novel? = null
        override suspend fun getChapterContent(chapterUrl: String): String? = null
    }

    @Test
    fun `search opens with no source`() {
        val vm = SearchViewModel(NovelRepository(db), app)
        idle()
        assertNull(vm.selectedSource.value)
        vm.onSearchQueryChange("x")
        vm.searchNow()
        idle()
    }
}
