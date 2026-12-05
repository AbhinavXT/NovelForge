package com.abhinavxt.novelforge.ui.viewmodel

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.NovelRepository
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.model.Novel
import com.abhinavxt.novelforge.data.model.NovelPreview
import com.abhinavxt.novelforge.data.source.Source
import com.abhinavxt.novelforge.data.source.SourceManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.CancellationException

/** Browse and Search-tab lists: a failing source shows an error with a retry, and a settings change reloads. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CatalogErrorTest {

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var saved: List<Source>
    private lateinit var db: AppDatabase

    private class FakeSource : Source {
        override val id = "fake"
        override val name = "Fake"
        override val baseUrl = "https://x"
        /** Pages (1-based) that throw; everything else returns two items. */
        val failing = mutableSetOf<Int>()
        var failure: Throwable = IOException("dns failure")
        var searchFails = true
        var calls = 0
        override suspend fun search(query: String): List<NovelPreview> {
            if (searchFails) throw failure
            return listOf(item("s1"))
        }
        override suspend fun getPopular(page: Int): List<NovelPreview> {
            calls++
            if (page in failing) throw failure
            return listOf(item("p$page-a"), item("p$page-b"))
        }
        override suspend fun getNovelDetails(novelUrl: String): Novel? = null
        override suspend fun getChapterContent(chapterUrl: String): String? = null
        private fun item(id: String) = NovelPreview(id, id, "", null, "", "Fake")
    }

    private val fake = FakeSource()

    @Before
    fun setUp() {
        saved = SourceManager.getAllSources()
        saved.forEach { SourceManager.unregisterSource(it.id) }
        SourceManager.registerSource(fake)
        context.getSharedPreferences("source_picker_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() {
        SourceManager.unregisterSource(fake.id)
        saved.forEach { SourceManager.registerSource(it) }
        db.close()
    }

    private fun browse() = BrowseViewModel(context)
    private fun search() = SearchViewModel(NovelRepository(db), context)

    @Test
    fun `browse first page failure shows error then retry succeeds`() {
        fake.failing += 1
        val vm = browse()
        assertEquals("The source failed: dns failure", vm.catalog.value.error)
        assertTrue(vm.catalog.value.items.isEmpty())
        fake.failing.clear()
        vm.reload()
        assertNull(vm.catalog.value.error)
        assertEquals(2, vm.catalog.value.items.size)
    }

    @Test
    fun `browse later page failure keeps page one and retry appends`() {
        fake.failing += 2
        val vm = browse()
        vm.loadMore()
        val s = vm.catalog.value
        assertEquals(2, s.items.size)
        assertNull(s.error)
        assertEquals("The source failed: dns failure", s.loadMoreError)
        assertTrue(!s.endReached && !s.isLoadingMore)
        val callsBefore = fake.calls
        vm.loadMore() // scroll trigger must not auto-retry
        assertEquals(callsBefore, fake.calls)
        fake.failing.clear()
        vm.retryLoadMore()
        assertNull(vm.catalog.value.loadMoreError)
        assertEquals(4, vm.catalog.value.items.size)
    }

    @Test
    fun `browse cancellation is not shown as an error`() {
        fake.failure = CancellationException("x")
        fake.failing += 1
        val vm = browse()
        assertNull(vm.catalog.value.error)
    }

    @Test
    fun `browse reloads when the source settings change`() {
        fake.failing += 1
        val vm = browse()
        assertNotNull(vm.catalog.value.error)
        fake.failing.clear()
        SourceManager.notifySourceChanged("other")
        assertNotNull(vm.catalog.value.error)
        SourceManager.notifySourceChanged("fake")
        assertNull(vm.catalog.value.error)
        assertEquals(2, vm.catalog.value.items.size)
    }

    @Test
    fun `search popular failure is an error state and retry recovers`() {
        fake.failing += 1
        val vm = search()
        assertTrue(vm.popularStatus.value is PopularStatus.Error)
        fake.failing.clear()
        vm.retryPopular()
        assertTrue(vm.popularStatus.value is PopularStatus.Loaded)
        assertEquals(2, vm.popularNovels.value.size)
    }

    @Test
    fun `search failure is an error and settings change reloads popular and search`() {
        fake.failing += 1
        val vm = search()
        vm.onSearchQueryChange("x")
        vm.searchNow()
        assertTrue(vm.uiState.value is SearchUiState.Error)
        fake.failing.clear()
        fake.searchFails = false
        SourceManager.notifySourceChanged("fake")
        assertTrue(vm.popularStatus.value is PopularStatus.Loaded)
        assertEquals(SearchUiState.Success(listOf(NovelPreview("s1", "s1", "", null, "", "Fake"))), vm.uiState.value)
    }
}
