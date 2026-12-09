package com.abhinavxt.novelforge.ui.components

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import com.abhinavxt.novelforge.data.manga.MAX_ZOOM
import com.abhinavxt.novelforge.data.manga.MangaZoomStart
import com.abhinavxt.novelforge.data.manga.clampPan
import com.abhinavxt.novelforge.data.manga.fitSize
import com.abhinavxt.novelforge.data.manga.zoomTranslation
import com.abhinavxt.novelforge.data.manga.webtoonZoomConsumes

/** Webtoon-only zoom-out floor; paged layers keep 1x. */
const val WEBTOON_MIN_ZOOM = 0.5f

/** Scale a double tap goes to: back to 1x when zoomed in, otherwise the chosen [level] (2x or 3x). */
fun doubleTapTarget(current: Float, level: Float): Float = if (current > 1.01f) 1f else level

/**
 * Horizontal translation that shows the chosen side of content [contentW] wide (at 1x) scaled by [scale]
 * inside a view [viewW] wide. Positive translation shows the left edge. Automatic follows the reading
 * direction: right side in RTL, left in LTR. Content that still fits gives 0.
 */
fun startPan(position: MangaZoomStart, rtl: Boolean, contentW: Float, viewW: Float, scale: Float): Float {
    val m = maxOf(0f, (contentW * scale - viewW) / 2f)
    val side = when (position) {
        MangaZoomStart.AUTOMATIC -> if (rtl) MangaZoomStart.RIGHT else MangaZoomStart.LEFT
        else -> position
    }
    return when (side) {
        MangaZoomStart.LEFT -> m
        MangaZoomStart.RIGHT -> -m
        else -> 0f
    }
}

/** Zoom and pan of one reader layer, applied with graphicsLayer about the layer's centre. */
@Stable
class MangaZoomState(private val minScale: Float = 1f) {
    var scale by mutableFloatStateOf(1f)
        private set
    var tx by mutableFloatStateOf(0f)
        private set
    var ty by mutableFloatStateOf(0f)
        private set

    val zoomed: Boolean get() = scale > 1.01f

    fun reset() {
        scale = 1f; tx = 0f; ty = 0f
    }

    /**
     * Scales by [zoom] about [focal] (box coordinates) and pans by [pan], then clamps to the content:
     * [aspect] is the content's w/h fitted in the box (null = fills the box). [lockY] keeps vertical
     * translation at 0 (webtoon: the list scrolls vertically itself).
     */
    fun transform(zoom: Float, focal: Offset, pan: Offset, boxW: Float, boxH: Float, aspect: Float?, lockY: Boolean) {
        val (cw, ch) = if (aspect == null) boxW to boxH else fitSize(boxW, boxH, aspect)
        val newScale = (scale * zoom).coerceIn(minScale, MAX_ZOOM)
        val nx = zoomTranslation(tx, scale, newScale, focal.x - boxW / 2f) + pan.x
        val ny = zoomTranslation(ty, scale, newScale, focal.y - boxH / 2f) + pan.y
        scale = newScale
        tx = clampPan(nx, newScale, boxW, cw)
        ty = if (lockY) 0f else clampPan(ny, newScale, boxH, ch)
    }

    /**
     * Double tap: back to 1x when zoomed in, otherwise to [level]. When [start] is given (paged layers)
     * the horizontal pan goes to that side instead of the tap point; vertical still follows the tap.
     */
    fun toggle(
        focal: Offset, boxW: Float, boxH: Float, aspect: Float?, lockY: Boolean,
        level: Float = 2f, start: MangaZoomStart? = null, rtl: Boolean = false
    ) {
        val target = doubleTapTarget(scale, level)
        if (target == 1f) { reset(); return }
        transform(target / scale, focal, Offset.Zero, boxW, boxH, aspect, lockY)
        if (start != null) {
            val cw = if (aspect == null) boxW else fitSize(boxW, boxH, aspect).first
            tx = clampPan(startPan(start, rtl, cw, boxW, scale), scale, boxW, cw)
        }
    }
}

/**
 * Pinch zoom and (when zoomed) pan. Paged layers consume the gestures they use so the pager does not
 * scroll; the webtoon layer watches in the initial pass, takes only horizontal drags and leaves
 * vertical ones to the list. Two fingers are always consumed, so a pinch never turns into a tap or scroll.
 */
fun Modifier.mangaZoomGestures(state: MangaZoomState, webtoon: Boolean, aspect: Float?): Modifier =
    pointerInput(state, webtoon, aspect) {
        val pass = if (webtoon) PointerEventPass.Initial else PointerEventPass.Main
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = pass)
            do {
                val event = awaitPointerEvent(pass)
                val pressed = event.changes.count { it.pressed }
                if (pressed >= 2 || state.zoomed) {
                    val zoom = event.calculateZoom()
                    val pan = event.calculatePan()
                    val centroid = event.calculateCentroid(useCurrent = false)
                    if (centroid != Offset.Unspecified && (zoom != 1f || pan != Offset.Zero)) {
                        state.transform(zoom, centroid, pan, size.width.toFloat(), size.height.toFloat(), aspect, webtoon)
                        val consume = !webtoon || webtoonZoomConsumes(pressed, pan.x, pan.y)
                        if (consume) event.changes.forEach { if (it.positionChanged()) it.consume() }
                    }
                }
            } while (event.changes.any { it.pressed })
        }
    }
