package com.abhinavxt.novelforge.ui.viewmodel

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.database.RecDismissalEntity
import com.abhinavxt.novelforge.data.database.RecImpressionEntity
import com.abhinavxt.novelforge.data.recs.Recommender
import com.abhinavxt.novelforge.data.database.RecommendationEntity
import com.abhinavxt.novelforge.data.recs.RecPrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** In-memory stand-in for the DAO: rows per type minus dismissed titles, like the real read-time filter. */
internal class FakeRecsStore : RecsStore {
    val rows = MutableStateFlow<List<RecommendationEntity>>(emptyList())
    val dismissed = MutableStateFlow<Map<String, RecDismissalEntity>>(emptyMap())
    override fun observe(type: String): Flow<List<RecommendationEntity>> =
        combine(rows, dismissed) { r, d ->
            r.filter { it.contentType == type && "${it.contentType}|${it.title.lowercase()}" !in d.keys }
        }
    override suspend fun dismiss(row: RecDismissalEntity) { dismissed.value = dismissed.value + (row.key to row) }
    override suspend fun undismiss(key: String) { dismissed.value = dismissed.value - key }
    override fun observeDismissalCount(): Flow<Int> = dismissed.map { it.size }
    override suspend fun clearDismissals() { dismissed.value = emptyMap() }
    val impressions = mutableMapOf<String, RecImpressionEntity>()
    override suspend fun recordShown(key: String, batchAt: Long, now: Long) {
        Recommender.countImpression(impressions[key], key, batchAt, now)?.let { impressions[key] = it }
    }
    override suspend fun markOpened(key: String, batchAt: Long, now: Long) { impressions[key] = RecImpressionEntity(key, batchAt, 0, now) }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HomeRecsTest {
    private lateinit var prefs: RecPrefs
    private val store = FakeRecsStore()
    private val running = MutableStateFlow(false)
    private val signals = MutableStateFlow(true)
    private var refreshes = 0
    private lateinit var recs: HomeRecs

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        ctx.getSharedPreferences(RecPrefs.PREFS, 0).edit().clear().commit()
        prefs = RecPrefs(ctx)
        recs = HomeRecs(CoroutineScope(Dispatchers.Unconfined), store, prefs, running, signals, { refreshes++ })
    }

    @Test fun `collapsed defaults to false, persists and shows in the ui`() {
        assertFalse(prefs.collapsed)
        assertFalse(recs.ui.value.collapsed)
        recs.setCollapsed(true)
        assertTrue(RecPrefs(ApplicationProvider.getApplicationContext<Application>()).collapsed)
        assertTrue(prefs.collapsed)
        recs.setCollapsed(false)
        assertFalse(prefs.collapsed)
    }

    private fun row(id: String, title: String, type: String = "NOVEL", kind: String = "RELATED", label: String = "Seed", genres: String? = null) =
        RecommendationEntity(id, type, "src", title, "A", null, "", genres, 1.0, 0, kind, label, null, 1)

    private val state get() = recs.ui.value.state

    @Test
    fun shownCountsOncePerBatchAndOpenedResetsIt() {
        val card = row("a", "Alpha").toCard()
        recs.shown(card); recs.shown(card)
        assertEquals(1, store.impressions[card.dismissKey]?.timesShown)
        recs.shown(card.copy(batchAt = 2))
        assertEquals(2, store.impressions[card.dismissKey]?.timesShown)
        recs.opened(card)
        assertEquals(0, store.impressions[card.dismissKey]?.timesShown)
        recs.shown(card) // back from the detail page, same batch
        assertEquals(0, store.impressions[card.dismissKey]?.timesShown)
        recs.shown(card.copy(batchAt = 3))
        assertEquals(1, store.impressions[card.dismissKey]?.timesShown)
    }

    @Test
    fun coldStartWithoutSignals() {
        signals.value = false
        assertEquals(RecsState.COLD, state)
    }

    @Test
    fun findFirstWhenSignalsButNeverRun() {
        assertEquals(RecsState.FIND_FIRST, state)
    }

    @Test
    fun loadingWhileRunning() {
        running.value = true
        assertEquals(RecsState.LOADING, state)
        assertTrue(recs.ui.value.running)
    }

    @Test
    fun emptyAfterARunWithNothingFound() {
        prefs.firstRunDone = true
        recs.reload()
        assertEquals(RecsState.EMPTY, state)
    }

    @Test
    fun rowsPerTypeWithReasonCaptions() {
        prefs.firstRunDone = true
        store.rows.value = listOf(
            row("a", "Alpha", kind = "RELATED", label = "Seed"),
            row("b", "Beta", type = "MANGA", kind = "LATEST", label = "Src"),
            row("c", "Gamma", kind = "AUTHOR", label = "Writer"),
            row("d", "Delta", kind = "LIKED", label = "Hit")
        )
        val ui = recs.ui.value
        assertEquals(RecsState.ROWS, ui.state)
        assertEquals(listOf("Because you read Seed", "By Writer", "Because you liked Hit"), ui.novels.map { it.caption })
        assertEquals(listOf("New on Src"), ui.manga.map { it.caption })
    }

    @Test
    fun blockedGenresHideCachedRowsOnReload() {
        store.rows.value = listOf(row("a", "Alpha", genres = "Fantasy\nSci-Fi"), row("b", "Beta", genres = "Romance"), row("c", "Gamma"))
        assertEquals(3, recs.ui.value.novels.size)
        prefs.blockedGenres = setOf("science fiction")
        recs.reload()
        assertEquals(listOf("Beta", "Gamma"), recs.ui.value.novels.map { it.title })
    }

    @Test
    fun allowedLanguagesFilterAtDisplayTimeAndUnknownPasses() {
        recs = HomeRecs(CoroutineScope(Dispatchers.Unconfined), store, prefs, running, signals, { refreshes++ },
            languages = { mapOf("en" to "en-US", "fr" to "fr") })
        fun r(id: String, src: String) = row(id, id).copy(sourceId = src)
        store.rows.value = listOf(r("A", "en"), r("B", "fr"), r("C", "zz"))
        assertEquals(3, recs.ui.value.novels.size)
        prefs.allowedLanguages = setOf("en")
        recs.reload()
        assertEquals(listOf("A", "C"), recs.ui.value.novels.map { it.title })
        prefs.allowedLanguages = emptySet()
        recs.reload()
        assertEquals(3, recs.ui.value.novels.size)
    }

    @Test
    fun hiddenCardLeavesAtOnceAndReturnsOnUnhide() {
        store.rows.value = listOf(row("a", "Alpha"), row("b", "Beta"))
        recs.hide("a")
        assertEquals(listOf("Beta"), recs.ui.value.novels.map { it.title })
        recs.unhide("a")
        assertEquals(2, recs.ui.value.novels.size)
    }

    @Test
    fun rowsStayWhileRefreshing() {
        store.rows.value = listOf(row("a", "Alpha"))
        running.value = true
        assertEquals(RecsState.ROWS, state)
        assertTrue(recs.ui.value.running)
    }

    @Test
    fun featureOffMeansNoRowEvenWithCachedRows() {
        store.rows.value = listOf(row("a", "Alpha"))
        prefs.enabled = false
        recs.reload()
        assertEquals(RecsState.OFF, state)
        assertTrue(recs.ui.value.novels.isEmpty())
    }

    @Test
    fun dismissHidesTheCardAndEmitsForTheSnackbar() = runBlocking {
        prefs.firstRunDone = true
        store.rows.value = listOf(row("a", "Alpha"), row("b", "Beta"))
        val card = recs.ui.value.novels.first()
        val emitted = mutableListOf<RecCard>()
        val job = kotlinx.coroutines.GlobalScope.launch(Dispatchers.Unconfined) { recs.dismissed.collect { emitted += it } }
        recs.dismiss(card)
        job.cancel()
        assertEquals(listOf(card), emitted)
        assertEquals(listOf("Beta"), recs.ui.value.novels.map { it.title })
        recs.undo(card)
        assertEquals(listOf("Alpha", "Beta"), recs.ui.value.novels.map { it.title })
    }

    @Test
    fun refreshCallsTheInjectedRunner() {
        recs.refresh()
        assertEquals(1, refreshes)
    }

    @Test
    fun lastRunTextParsesTimeAndCounts() {
        assertNull(recsLastRunText(null) { "x" })
        assertNull(recsLastRunText("not json") { "x" })
        assertEquals(
            "T5, 7 sources answered, 1 needs a browser check",
            recsLastRunText("""{"time":5,"answered":7,"browserCheck":1}""") { "T$it" }
        )
    }
}
