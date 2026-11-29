package com.abhinavxt.novelforge.data.manga

/**
 * Human ordering for file paths: "p2" before "p10", "Ch 9" before "Ch 10".
 *
 * Paths are compared segment by segment (split on '/'), each segment as
 * alternating runs of digits and non-digits. Digit runs compare by value
 * (leading zeros ignored), text runs case-insensitively. Anything still equal
 * falls back to the raw strings so the order is total and stable.
 * Pure Kotlin on purpose, so it is unit-testable on the JVM.
 */
object NaturalOrder : Comparator<String> {

    override fun compare(a: String, b: String): Int {
        val sa = a.split('/')
        val sb = b.split('/')
        val n = minOf(sa.size, sb.size)
        for (i in 0 until n) {
            val c = compareSegment(sa[i], sb[i])
            if (c != 0) return c
        }
        if (sa.size != sb.size) return sa.size.compareTo(sb.size)
        return a.compareTo(b)
    }

    private fun compareSegment(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            val da = a[i].isAsciiDigit()
            val db = b[j].isAsciiDigit()
            if (da && db) {
                var ie = i
                while (ie < a.length && a[ie].isAsciiDigit()) ie++
                var je = j
                while (je < b.length && b[je].isAsciiDigit()) je++
                val na = a.substring(i, ie).trimStart('0')
                val nb = b.substring(j, je).trimStart('0')
                if (na.length != nb.length) return na.length.compareTo(nb.length)
                val c = na.compareTo(nb)
                if (c != 0) return c
                i = ie
                j = je
            } else if (da != db) {
                // A digit run sorts before text, so "1" < "a".
                return if (da) -1 else 1
            } else {
                var ie = i
                while (ie < a.length && !a[ie].isAsciiDigit()) ie++
                var je = j
                while (je < b.length && !b[je].isAsciiDigit()) je++
                val c = a.substring(i, ie).lowercase().compareTo(b.substring(j, je).lowercase())
                if (c != 0) return c
                i = ie
                j = je
            }
        }
        return (a.length - i).compareTo(b.length - j)
    }

    private fun Char.isAsciiDigit() = this in '0'..'9'
}
