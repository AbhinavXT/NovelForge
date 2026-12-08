package com.abhinavxt.novelforge.data.manga

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class MangaSeriesViewTest {
    private lateinit var prefs: MangaPreferences

    @Before fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("manga_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        prefs = MangaPreferences(ctx)
    }

    private val global = MangaViewSettings(background = MangaBackground.GRAY, tapLayout = MangaTapLayout.KINDLE, brightness = 20)

    @Test fun noOverrideByDefault() {
        assertNull(prefs.seriesView("a"))
    }

    @Test fun overrideRoundTripAndClear() {
        val v = MangaSeriesView(MangaBackground.WHITE, MangaScale.FIT_WIDTH, 8, 10, true, true, 40, true, true)
        prefs.setSeriesView("a", v)
        assertEquals(v, prefs.seriesView("a"))
        assertNull(prefs.seriesView("b"))
        prefs.setSeriesView("b", v)
        prefs.clearSeriesView("a")
        assertNull(prefs.seriesView("a"))
        assertNotNull(prefs.seriesView("b"))
    }

    @Test fun clearDoesNotTouchSimilarIds() {
        val v = MangaSeriesView.of(global)
        prefs.setSeriesView("1", v)
        prefs.setSeriesView("12", v)
        prefs.clearSeriesView("1")
        assertNull(prefs.seriesView("1"))
        assertNotNull(prefs.seriesView("12"))
    }

    @Test fun cropAndSplitGlobalRoundTrip() {
        prefs.view = MangaViewSettings(cropBorders = true, splitWide = true)
        assertEquals(true, prefs.view.cropBorders)
        assertEquals(true, prefs.view.splitWide)
    }

    @Test fun effectiveViewOverridesOnlyCoveredFields() {
        val s = MangaSeriesView(MangaBackground.WHITE, MangaScale.FIT_WIDTH, 16, 5, true, false, 30, true, true)
        val e = effectiveView(global, s)
        assertEquals(MangaBackground.WHITE, e.background)
        assertEquals(MangaScale.FIT_WIDTH, e.scale)
        assertEquals(16, e.webtoonGapDp)
        assertEquals(true, e.cropBorders)
        assertEquals(true, e.splitWide)
        assertEquals(MangaTapLayout.KINDLE, e.tapLayout)
        assertEquals(20, e.brightness)
        assertEquals(global, effectiveView(global, null))
    }

    @Test fun routeEditWithoutSeriesGoesToGlobal() {
        val edited = global.copy(background = MangaBackground.BLACK)
        val (g, s) = routeViewEdit(edited, global, seriesActive = false)
        assertEquals(edited, g)
        assertNull(s)
    }

    @Test fun routeCoveredEditWithSeriesKeepsGlobal() {
        val edited = global.copy(grayscale = true)
        val (g, s) = routeViewEdit(edited, global, seriesActive = true)
        assertEquals(global, g)
        assertEquals(true, s!!.grayscale)
    }

    @Test fun routeUncoveredEditWithSeriesGoesToGlobal() {
        val edited = global.copy(tapLayout = MangaTapLayout.EDGE, brightness = null)
        val (g, s) = routeViewEdit(edited, global, seriesActive = true)
        assertEquals(MangaTapLayout.EDGE, g.tapLayout)
        assertNull(g.brightness)
        assertEquals(MangaBackground.GRAY, g.background)
        assertEquals(MangaSeriesView.of(global), s)
    }
}
