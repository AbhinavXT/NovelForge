package com.abhinavxt.novelforge.data.tts

/**
 * Maps offsets in the text an engine speaks back onto the sentence the reader holds.
 *
 * Text replacements and the pronunciation dictionary change a sentence before it is spoken, so a word
 * range the engine reports (offsets into what it was given) does not line up with the stored text.
 * The map is built by aligning the two strings: stretches that are equal map one to one, and any
 * stretch that was rewritten maps as a whole (a range touching a replacement covers all of it).
 */
class SpokenOffsetMap private constructor(private val segments: List<Segment>) {

    /** [displayLength] characters at [displayStart] were spoken as [spokenLength] at [spokenStart]. */
    data class Segment(
        val displayStart: Int,
        val spokenStart: Int,
        val displayLength: Int,
        val spokenLength: Int,
        val replaced: Boolean
    )

    /**
     * The spoken range [start, end) as a display range, or null when none of it is on screen text
     * (spoken text a replacement invented, or an out-of-range request).
     */
    fun toDisplay(start: Int, end: Int): IntRange? {
        if (start < 0 || end <= start) return null
        var from = -1
        var to = -1
        for (seg in segments) {
            if (seg.spokenLength == 0) continue
            val segEnd = seg.spokenStart + seg.spokenLength
            if (segEnd <= start || seg.spokenStart >= end) continue
            if (seg.replaced) {
                if (seg.displayLength == 0) continue
                if (from < 0) from = seg.displayStart
                to = seg.displayStart + seg.displayLength
            } else {
                val s = maxOf(start, seg.spokenStart) - seg.spokenStart + seg.displayStart
                val e = minOf(end, segEnd) - seg.spokenStart + seg.displayStart
                if (from < 0) from = s
                to = e
            }
        }
        return if (from in 0 until to) from until to else null
    }

    companion object {
        /** Longest rewritten stretch (on either side) the aligner will look across. */
        private const val MAX_GAP = 400
        private const val ANCHOR = 3

        /** Spoken text identical to the display text. */
        fun identity(length: Int) = SpokenOffsetMap(listOf(Segment(0, 0, length, length, false)))

        /** The map from [display] to [spoken], or null when they cannot be told apart reliably. */
        fun build(display: String, spoken: String): SpokenOffsetMap? {
            if (display == spoken) return identity(display.length)
            val n = display.length
            val m = spoken.length
            val out = ArrayList<Segment>()
            var i = 0
            var j = 0
            while (i < n || j < m) {
                val eqStart = i
                while (i < n && j < m && display[i] == spoken[j]) { i++; j++ }
                if (i > eqStart) out += Segment(eqStart, j - (i - eqStart), i - eqStart, i - eqStart, false)
                if (i >= n && j >= m) break
                // Rewritten stretch: the nearest point where both texts agree again.
                var found = false
                var total = 1
                val limit = minOf(MAX_GAP * 2, (n - i) + (m - j))
                while (total <= limit && !found) {
                    for (a in 0..total) {
                        val b = total - a
                        if (a > MAX_GAP || b > MAX_GAP) continue
                        if (resyncs(display, spoken, i + a, j + b)) {
                            out += Segment(i, j, a, b, true)
                            i += a
                            j += b
                            found = true
                            break
                        }
                    }
                    total++
                }
                if (!found) return null
            }
            return SpokenOffsetMap(out)
        }

        private fun resyncs(display: String, spoken: String, i: Int, j: Int): Boolean {
            val ra = display.length - i
            val rb = spoken.length - j
            if (ra < 0 || rb < 0) return false
            if (ra == 0 && rb == 0) return true
            if (ra == 0 || rb == 0) return false
            val k = minOf(ANCHOR, ra, rb)
            return display.regionMatches(i, spoken, j, k)
        }
    }
}
