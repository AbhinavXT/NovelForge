package com.abhinavxt.novelforge.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.buildAnnotatedString
import com.abhinavxt.novelforge.ui.components.BionicReading.add
import com.abhinavxt.novelforge.util.MatchHighlight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RangeBackgroundsTest {

    private val text = "\"Eventually, the month-long period came to an end.\" He sighed."
    private val spoken = text.indexOf("month-long").let { it until it + "month-long".length }

    private fun build(bionic: Boolean, dropCap: Boolean, range: IntRange): Pair<AnnotatedString, RangeBackgrounds> {
        val bg = RangeBackgrounds(drawn = dropCap)
        val built = buildAnnotatedString {
            append(text)
            if (bionic) add(BionicReading.ranges(text))
            if (dropCap) with(DropCap) { add(text, Color.Black) }
            with(bg) { add(range.first, range.last + 1, Color.Yellow) }
        }
        return built to bg
    }

    private fun highlighted(built: AnnotatedString, bg: RangeBackgrounds): String {
        val drawn = bg.pending.singleOrNull()
        if (drawn != null) return built.text.substring(drawn.start, drawn.end)
        val span = built.spanStyles.single { it.item.background == Color.Yellow }
        return built.text.substring(span.start, span.end)
    }

    @Test
    fun textNeverChangesWhateverIsEnabled() {
        for (bionic in listOf(false, true)) for (dropCap in listOf(false, true)) {
            assertEquals(text, build(bionic, dropCap, spoken).first.text)
        }
    }

    @Test
    fun highlightedSubstringMatchesPlainTextInEveryCombination() {
        val middle = spoken
        val start = text.indexOf("Eventually").let { it until it + "Eventually".length }
        for (bionic in listOf(false, true)) for (dropCap in listOf(false, true)) for (r in listOf(start, middle)) {
            val (built, bg) = build(bionic, dropCap, r)
            assertEquals(text.substring(r.first, r.last + 1), highlighted(built, bg))
        }
    }

    @Test
    fun dropCapParagraphDrawsItsHighlightsInsteadOfSpans() {
        val (built, bg) = build(bionic = true, dropCap = true, range = spoken)
        assertEquals(1, bg.pending.size)
        assertTrue(built.spanStyles.none { it.item.background == Color.Yellow })
    }

    @Test
    fun plainParagraphKeepsSpans() {
        val (built, bg) = build(bionic = true, dropCap = false, range = spoken)
        assertTrue(bg.pending.isEmpty())
        assertEquals(1, built.spanStyles.count { it.item.background == Color.Yellow })
    }

    @Test
    fun bandSitsAroundTheBaselineAtBodyLineHeight() {
        val (top, bottom) = RangeBackgrounds.band(baseline = 200f, lineHeightPx = 100f)
        assertEquals(115f, top, 0.001f)
        assertEquals(215f, bottom, 0.001f)
    }

    @Test
    fun searchMatchesOnDropCapParagraphAreDrawnNotSpanned() {
        val bg = RangeBackgrounds(drawn = true)
        val active = 0 until 3
        val other = 10 until 13
        val built = buildAnnotatedString {
            append(text)
            with(MatchHighlight) { addSearchSpans(listOf(active, other), active, Color.Black, Color.White, bg) }
        }
        assertEquals(listOf(0 to 3, 10 to 13), bg.pending.map { it.start to it.end })
        assertEquals(Color.Black, bg.pending[0].color)
        assertTrue(built.spanStyles.none { it.item.background != Color.Unspecified })
        assertEquals(1, built.spanStyles.count { it.item.color == Color.White && it.start == 0 && it.end == 3 })
    }

    @Test
    fun searchMatchesOnPlainParagraphStaySpans() {
        val bg = RangeBackgrounds(drawn = false)
        val built = buildAnnotatedString {
            append(text)
            with(MatchHighlight) { addSearchSpans(listOf(0 until 3), null, Color.Black, Color.White, bg) }
        }
        assertTrue(bg.pending.isEmpty())
        assertEquals(1, built.spanStyles.count { it.item.background != Color.Unspecified })
    }

    @Test
    fun justifiedLineSpreadsItsSlackOverTheSpaces() {
        // 40px of slack over 4 spaces: the 3rd word starts 20px right of its natural x.
        val extra = RangeBackgrounds.extraPerSpace(lineWidth = 400f, naturalRight = 360f, spaces = 4)
        assertEquals(10f, extra, 0f)
        assertEquals(0f, RangeBackgrounds.extraPerSpace(400f, 360f, 0), 0f)
        assertEquals(0f, RangeBackgrounds.extraPerSpace(300f, 360f, 4), 0f)
    }
}
