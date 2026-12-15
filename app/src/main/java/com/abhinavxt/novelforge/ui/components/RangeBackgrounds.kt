package com.abhinavxt.novelforge.ui.components

import android.os.Build
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextAlign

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

        /**
         * Extra width each space of a justified line gets. The layout's offsets
         * (getBoundingBox) ignore justification, which is applied only when the
         * line is drawn, so rects would drift left along the line. [lineWidth]
         * is the width the line is stretched to, [naturalRight] its unstretched
         * right edge, [spaces] the U+0020 spaces before its visible end (the
         * only ones Android's inter-word justification stretches).
         */
        fun extraPerSpace(lineWidth: Float, naturalRight: Float, spaces: Int): Float =
            if (spaces > 0) maxOf(0f, lineWidth - naturalRight) / spaces else 0f
    }
}

/** Draws [items] behind the text of the layout last reported through onTextLayout. */
fun Modifier.rangeBackgrounds(layout: TextLayoutResult?, items: List<RangeBackground>): Modifier {
    if (layout == null || items.isEmpty()) return this
    return drawBehind {
        val text = layout.layoutInput.text.text
        val length = text.length
        val style = layout.layoutInput.style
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
                val ls = layout.getLineStart(line)
                val visibleEnd = layout.getLineEnd(line, visibleEnd = true)
                // Justified lines (all but a paragraph's last, API 26+) are stretched only when
                // drawn; getLineRight already reports the stretched edge, so measure the natural
                // one from the last visible character, which is as unstretched as a and b.
                val extra = if (
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                    style.textAlign == TextAlign.Justify &&
                    line < layout.lineCount - 1 && text[layout.getLineEnd(line) - 1] != '\n'
                ) {
                    RangeBackgrounds.extraPerSpace(
                        layout.multiParagraph.width, layout.getBoundingBox(visibleEnd - 1).right,
                        (ls until visibleEnd).count { text[it] == ' ' }
                    )
                } else 0f
                val left = minOf(a.left, b.left) + extra * (ls until from).count { text[it] == ' ' }
                val right = maxOf(a.right, b.right) + extra * (ls until to).count { text[it] == ' ' }
                val lineHeight = style.lineHeight.takeIf { it.isSp }?.toPx() ?: (style.fontSize.toPx() * 1.3f)
                val (top, bottom) = RangeBackgrounds.band(layout.getLineBaseline(line), lineHeight)
                drawRect(item.color, Offset(left, top), Size(right - left, bottom - top))
            }
        }
    }
}
