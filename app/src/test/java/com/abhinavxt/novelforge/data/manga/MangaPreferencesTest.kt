package com.abhinavxt.novelforge.data.manga

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class MangaPreferencesTest {
    private lateinit var prefs: MangaPreferences

    @Before fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("manga_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        prefs = MangaPreferences(ctx)
    }

    @Test fun autoScrollDefaultsAndClamping() {
        assertEquals(4, prefs.autoScrollLevel)
        assertEquals(true, prefs.autoScrollAdvance)
        prefs.autoScrollLevel = 99
        assertEquals(10, prefs.autoScrollLevel)
        prefs.autoScrollAdvance = false
        assertEquals(false, prefs.autoScrollAdvance)
    }

    @Test fun autoScrollEnabledPersistsAndDefaultsOff() {
        assertEquals(false, prefs.autoScrollEnabled)
        prefs.autoScrollEnabled = true
        assertEquals(true, prefs.autoScrollEnabled)
        val again = MangaPreferences(ApplicationProvider.getApplicationContext<Context>())
        assertEquals(true, again.autoScrollEnabled)
    }

    @Test fun defaultsWhenNothingStored() {
        assertEquals(MangaViewSettings(), prefs.view)
        assertEquals(MangaOrientation.FREE, prefs.orientationFor("a"))
    }

    @Test fun viewSettingsRoundTrip() {
        val v = MangaViewSettings(
            MangaBackground.GRAY, MangaScale.FIT_WIDTH, showPageNumber = false, fullscreen = false,
            drawUnderCutout = true, doubleTapZoom = false, tapLayout = MangaTapLayout.EDGE,
            tapInvert = MangaTapInvert.BOTH, volumeInvert = true, loadAheadWifiOnly = true,
            brightness = -40, grayscale = true, invertColors = true
        )
        prefs.view = v
        assertEquals(v, prefs.view)
    }

    @Test fun preloadAheadRoundTripAndInvalidFallsBack() {
        prefs.view = MangaViewSettings(preloadAhead = 20)
        assertEquals(20, prefs.view.preloadAhead)
        prefs.view = MangaViewSettings(preloadAhead = 7)
        assertEquals(5, prefs.view.preloadAhead)
    }

    @Test fun brightnessClearsBackToSystem() {
        prefs.view = MangaViewSettings(brightness = 60)
        assertEquals(60, prefs.view.brightness)
        prefs.view = MangaViewSettings(brightness = null)
        assertEquals(null, prefs.view.brightness)
    }

    @Test fun brightnessMapping() {
        assertEquals(MangaBrightness(-1f, 0f), mangaBrightness(null))
        assertEquals(MangaBrightness(-1f, 0f), mangaBrightness(0))
        assertEquals(MangaBrightness(0.5f, 0f), mangaBrightness(50))
        assertEquals(MangaBrightness(1f, 0f), mangaBrightness(500))
        assertEquals(MangaBrightness(-1f, 0.4f), mangaBrightness(-40))
        assertEquals(MangaBrightness(-1f, 0.75f), mangaBrightness(-900))
    }

    @Test fun colorMatrices() {
        assertEquals(null, mangaColorMatrix(false, false))
        val inv = mangaColorMatrix(false, true)!!
        assertEquals(-1f, inv[0]); assertEquals(255f, inv[4]); assertEquals(1f, inv[18])
        val gray = mangaColorMatrix(true, false)!!
        assertEquals(0.587f, gray[11]); assertEquals(0f, gray[4])
        val both = mangaColorMatrix(true, true)!!
        assertEquals(-0.299f, both[0]); assertEquals(255f, both[4]); assertEquals(-0.114f, both[12]); assertEquals(1f, both[18])
    }

    @Test fun webtoonGapAndSideRoundTripAndInvalidFallsBack() {
        prefs.view = MangaViewSettings(webtoonGapDp = 16, webtoonSidePct = 15)
        assertEquals(16, prefs.view.webtoonGapDp)
        assertEquals(15, prefs.view.webtoonSidePct)
        prefs.view = MangaViewSettings(webtoonGapDp = 5, webtoonSidePct = 99)
        assertEquals(0, prefs.view.webtoonGapDp)
        assertEquals(0, prefs.view.webtoonSidePct)
    }

    @Test fun warmthRoundTripAndMatrix() {
        prefs.view = MangaViewSettings(warmth = 60)
        assertEquals(60, prefs.view.warmth)
        prefs.view = MangaViewSettings(warmth = 900)
        assertEquals(100, prefs.view.warmth)
        assertEquals(null, mangaColorMatrix(false, false, 0))
        val w = mangaColorMatrix(false, false, 100)!!
        assertEquals(1f, w[0]); assertEquals(0.88f, w[6], 1e-5f); assertEquals(0.55f, w[12], 1e-5f); assertEquals(1f, w[18])
        val inv = mangaColorMatrix(false, true, 100)!!
        assertEquals(255f * 0.55f, inv[14], 1e-3f)
    }

    @Test fun orientationIsPerSeries() {
        prefs.setOrientation("a", MangaOrientation.LOCKED_LANDSCAPE)
        assertEquals(MangaOrientation.LOCKED_LANDSCAPE, prefs.orientationFor("a"))
        assertEquals(MangaOrientation.FREE, prefs.orientationFor("b"))
    }

    @Test fun tapAndAutoDetectStateRoundTrips() {
        assertEquals(null, prefs.tapHintKey)
        prefs.tapHintKey = "EDGE_BOTH"
        assertEquals("EDGE_BOTH", prefs.tapHintKey)
        assertEquals(false, prefs.modeChosenFor("a"))
        prefs.setModeChosen("a")
        assertEquals(true, prefs.modeChosenFor("a"))
        assertEquals(false, prefs.modeChosenFor("b"))
        assertEquals(false, prefs.autoDetectDoneFor("a"))
        prefs.setAutoDetectDone("a")
        assertEquals(true, prefs.autoDetectDoneFor("a"))
        assertEquals(false, prefs.autoDetectDoneFor("b"))
    }

    @Test fun seriesModeOverridesDefault() {
        prefs.defaultReaderMode = MangaReaderMode.PAGED_LTR.name
        assertEquals(MangaReaderMode.WEBTOON, MangaReaderMode.resolve("WEBTOON", prefs.defaultReaderMode))
        assertEquals(MangaReaderMode.PAGED_LTR, MangaReaderMode.resolve(null, prefs.defaultReaderMode))
    }

    @Test fun backgroundRules() {
        val theme = Color(0xFF123456)
        assertEquals(Color.White, mangaBackgroundColor(MangaBackground.BLACK, true, theme))
        assertEquals(Color.Black, mangaBackgroundColor(MangaBackground.BLACK, false, theme))
        assertEquals(theme, mangaBackgroundColor(MangaBackground.THEME, false, theme))
    }

    @Test fun legacyTapZonesOffCarriesOverOnce() {
        assertEquals(false, prefs.adoptLegacyTapOff(false))
        assertEquals(MangaTapLayout.THIRDS, prefs.view.tapLayout)
        assertEquals(true, prefs.adoptLegacyTapOff(true))
        assertEquals(MangaTapLayout.OFF, prefs.view.tapLayout)
        prefs.view = prefs.view.copy(tapLayout = MangaTapLayout.EDGE)
        assertEquals(false, prefs.adoptLegacyTapOff(true))
        assertEquals(MangaTapLayout.EDGE, prefs.view.tapLayout)
    }

    @Test fun legacyTapOffNeverOverridesAChosenLayout() {
        prefs.view = prefs.view.copy(tapLayout = MangaTapLayout.KINDLE)
        assertEquals(false, prefs.adoptLegacyTapOff(true))
        assertEquals(MangaTapLayout.KINDLE, prefs.view.tapLayout)
    }
}
