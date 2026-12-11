package com.abhinavxt.novelforge.ui.components

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult

/** A coloured background over `start until end` of a paragraph's text. */
class RangeBackground(val start: Int, val end: Int, val color: Color)

/**
 * Highlight backgrounds for a paragraph whose first line holds a drop cap.
 * A `background` span on such a line is drawn from the line's top, which the
 * enlarged initial has pushed far above the body text, so the TTS word and
 * sentence marks float over empty space. These backgrounds are drawn from the
 * layout's baselines instead, banded to the body text; the text itself is untouched, so
 * offsets still mean exactly what they mean in the plain paragraph.
 */
class RangeBackgrounds(private val drawn: Boolean) {
    private val items = ArrayList<RangeBackground>()

    /** Backgrounds to hand to [rangeBackgrounds] (empty unless [drawn]). */
    val pending: List<RangeBackground> get() = items

    /** Colours `start until end`: a span normally, a drawn band when [drawn]. */
    fun AnnotatedString.Builder.add(start: Int, end: Int, color: Color) {
        if (start >= end) return
        if (drawn) items.add(RangeBackground(start, end, color))
        else addStyle(SpanStyle(background = color), start, end)
    }

    companion object {
        /**
         * Vertical extent of a highlight on a line, from its baseline and the
         * body line height. With an enlarged initial in the paragraph the
         * layout's own line tops and bottoms sit about a line above the text
         * (the baselines are right), so they can't be used.
         */
        fun band(baseline: Float, lineHeightPx: Float): Pair<Float, Float> =
            (baseline - lineHeightPx * ASCENT_SHARE) to (baseline + lineHeightPx * (1f - ASCENT_SHARE))

        private const val ASCENT_SHARE = 0.85f
    }
}

/** Draws [items] behind the text of the layout last reported through onTextLayout. */
fun Modifier.rangeBackgrounds(layout: TextLayoutResult?, items: List<RangeBackground>): Modifier {
    if (layout == null || items.isEmpty()) return this
    return drawBehind {
        val length = layout.layoutInput.text.length
        for (item in items) {
            val s = item.start.coerceIn(0, length)
            val e = item.end.coerceIn(s, length)
            if (s >= e) continue
            val last = layout.getLineForOffset(e - 1)
            for (line in layout.getLineForOffset(s)..last) {
                val from = maxOf(s, layout.getLineStart(line))
                val to = minOf(e, layout.getLineEnd(line, visibleEnd = true))
                if (to <= from) continue
                val a = layout.getBoundingBox(from)
                val b = layout.getBoundingBox(to - 1)
                val left = minOf(a.left, b.left)
                val right = maxOf(a.right, b.right)
                val style = layout.layoutInput.style
                val lineHeight = style.lineHeight.takeIf { it.isSp }?.toPx() ?: (style.fontSize.toPx() * 1.3f)
                val (top, bottom) = RangeBackgrounds.band(layout.getLineBaseline(line), lineHeight)
                drawRect(item.color, Offset(left, top), Size(right - left, bottom - top))
            }
        }
    }
}
