package com.abhinavxt.novelforge.ui.viewmodel

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.BackupManager
import com.abhinavxt.novelforge.data.NovelRepository
import com.abhinavxt.novelforge.data.ThemePreferences
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.recs.RecPrefs
import androidx.room.Room
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import android.os.Looper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SettingsViewModelRecsTest {
    private lateinit var db: AppDatabase
    private lateinit var prefs: RecPrefs
    private lateinit var app: Application
    private val running = MutableStateFlow(false)

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        app.getSharedPreferences(RecPrefs.PREFS, 0).edit().clear().commit()
        db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).allowMainThreadQueries().build()
        prefs = RecPrefs(app)
    }

    @After
    fun tearDown() = db.close()

    private fun vm() = SettingsViewModel(
        BackupManager(app, NovelRepository(db)), ThemePreferences(app), prefs, recsRunning = running
    )

    // viewModelScope runs on the main looper.
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @Test
    fun lastRunUpdatesWhenRunningEnds() {
        val m = vm()
        running.value = true
        idle()
        prefs.lastRun = """{"time":1000}"""
        running.value = false
        idle()
        assertEquals(prefs.lastRun, m.recs.value.lastRun)
    }

    @Test
    fun togglingABlockedGenreStoresItsKey() {
        val m = vm()
        m.toggleBlockedGenre("Sci-Fi")
        assertEquals(setOf("science fiction"), prefs.blockedGenres)
        idle()
        assertEquals(setOf("science fiction"), m.recs.value.blockedGenres)
        m.toggleBlockedGenre("SCIENCE FICTION")
        assertEquals(emptySet<String>(), prefs.blockedGenres)
    }

    @Test
    fun togglingALanguageStoresItsCode() {
        val m = vm()
        m.toggleAllowedLanguage("pt-BR")
        assertEquals(setOf("pt"), prefs.allowedLanguages)
        idle()
        assertEquals(setOf("pt"), m.recs.value.allowedLanguages)
        m.toggleAllowedLanguage("PT")
        assertEquals(emptySet<String>(), prefs.allowedLanguages)
    }

    @Test
    fun disablingReturnsHomeToTheFindState() {
        prefs.firstRunDone = true
        prefs.lastRun = """{"time":1000}"""
        val m = vm()
        m.setRecsEnabled(false)
        m.setRecsEnabled(true)
        idle()
        val home = HomeRecs(CoroutineScope(Dispatchers.Unconfined), FakeRecsStore(), prefs,
            MutableStateFlow(false), MutableStateFlow(true), {})
        assertEquals(RecsState.FIND_FIRST, home.ui.value.state)
        assertNull(m.recs.value.lastRun)
    }
}
