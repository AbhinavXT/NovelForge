package com.abhinavxt.novelforge.ui.viewmodel

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.NovelRepository
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.source.SourceManager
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
    fun close() = db.close()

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
    fun `search opens with no source`() {
        val vm = SearchViewModel(NovelRepository(db), app)
        idle()
        assertNull(vm.selectedSource.value)
        vm.onSearchQueryChange("x")
        vm.searchNow()
        idle()
    }
}
