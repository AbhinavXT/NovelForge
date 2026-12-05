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

    @Test fun defaultsWhenNothingStored() {
        assertEquals(MangaViewSettings(), prefs.view)
        assertEquals(MangaOrientation.FREE, prefs.orientationFor("a"))
    }

    @Test fun viewSettingsRoundTrip() {
        val v = MangaViewSettings(
            MangaBackground.GRAY, MangaScale.FIT_WIDTH, showPageNumber = false, fullscreen = false,
            drawUnderCutout = true, doubleTapZoom = false, tapLayout = MangaTapLayout.EDGE,
            tapInvert = MangaTapInvert.BOTH, volumeInvert = true, loadAheadWifiOnly = true
        )
        prefs.view = v
        assertEquals(v, prefs.view)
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
