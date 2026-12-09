package com.abhinavxt.novelforge.ui.components

import androidx.compose.ui.geometry.Offset
import com.abhinavxt.novelforge.data.manga.MangaZoomStart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MangaZoomTest {
    @Test fun doubleTapGoesToLevelThenBack() {
        assertEquals(2f, doubleTapTarget(1f, 2f), 0f)
        assertEquals(3f, doubleTapTarget(1f, 3f), 0f)
        assertEquals(1f, doubleTapTarget(3f, 3f), 0f)
        assertEquals(3f, doubleTapTarget(0.5f, 3f), 0f)
    }

    @Test fun startPanSides() {
        // content 1000 wide at 2x in a 1000 view: margin 500
        assertEquals(500f, startPan(MangaZoomStart.LEFT, false, 1000f, 1000f, 2f), 0f)
        assertEquals(-500f, startPan(MangaZoomStart.RIGHT, false, 1000f, 1000f, 2f), 0f)
        assertEquals(0f, startPan(MangaZoomStart.CENTRE, false, 1000f, 1000f, 2f), 0f)
    }

    @Test fun automaticMirrorsInRtl() {
        assertEquals(500f, startPan(MangaZoomStart.AUTOMATIC, false, 1000f, 1000f, 2f), 0f)
        assertEquals(-500f, startPan(MangaZoomStart.AUTOMATIC, true, 1000f, 1000f, 2f), 0f)
    }

    @Test fun startPanIsZeroWhenContentFits() {
        assertEquals(0f, startPan(MangaZoomStart.LEFT, false, 400f, 1000f, 2f), 0f)
    }

    @Test fun toggleAppliesStartPosition() {
        val z = MangaZoomState()
        z.toggle(Offset(500f, 500f), 1000f, 1000f, null, false, level = 3f, start = MangaZoomStart.RIGHT, rtl = false)
        assertEquals(3f, z.scale, 0.001f)
        assertEquals(-1000f, z.tx, 0.001f)
        z.toggle(Offset(500f, 500f), 1000f, 1000f, null, false)
        assertEquals(1f, z.scale, 0f)
    }

    @Test fun webtoonZoomsOutAndCentres() {
        val z = MangaZoomState(minScale = WEBTOON_MIN_ZOOM)
        z.transform(0.1f, Offset(100f, 100f), Offset(50f, 0f), 1000f, 1000f, null, true)
        assertEquals(0.5f, z.scale, 0f)
        assertEquals(0f, z.tx, 0f)
        assertTrue(!z.zoomed)
    }

    @Test fun pagedNeverGoesBelowOne() {
        val z = MangaZoomState()
        z.transform(0.1f, Offset.Zero, Offset.Zero, 1000f, 1000f, null, false)
        assertEquals(1f, z.scale, 0f)
    }
}

class PanelFramingTest {
    @Test fun framesQuarterPanelAtTwoX() {
        // Top-left quarter of content that fills a 1000x1000 box: 2x (x0.96 margin) -> scale 1.92, pan toward top-left.
        val f = panelFraming(com.abhinavxt.novelforge.data.manga.PanelRect(0f, 0f, 0.5f, 0.5f), 1000f, 1000f, 1f)
        assertEquals(1.92f, f.scale, 0.001f)
        assertTrue(f.tx > 0f && f.ty > 0f)
        assertTrue(f.tx <= (1000f * f.scale - 1000f) / 2f + 0.01f)
    }

    @Test fun fullPageStaysAtOneX() {
        val f = panelFraming(com.abhinavxt.novelforge.data.manga.PanelRect(0f, 0f, 1f, 1f), 1000f, 1000f, 1f)
        assertEquals(1f, f.scale, 0f)
        assertEquals(0f, f.tx, 0f)
    }
}
