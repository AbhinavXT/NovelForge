package com.abhinavxt.novelforge.data.epub.mobi

/**
 * Positions of every '<' and '>' in a string, so "is offset p inside a tag, and where does that
 * tag end" is a binary search instead of a scan back and forward through the whole text.
 */
class TagIndex(private val s: String) {
    private val lt: IntArray
    private val gt: IntArray

    init {
        var a = IntArray(256); var an = 0
        var b = IntArray(256); var bn = 0
        for (i in s.indices) {
            when (s[i]) {
                '<' -> { if (an == a.size) a = a.copyOf(an * 2); a[an++] = i }
                '>' -> { if (bn == b.size) b = b.copyOf(bn * 2); b[bn++] = i }
            }
        }
        lt = a.copyOf(an)
        gt = b.copyOf(bn)
    }

    /** Index of the last element < [limit], or -1. */
    private fun lastBefore(arr: IntArray, limit: Int): Int {
        var lo = 0; var hi = arr.size - 1; var ans = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (arr[mid] < limit) { ans = mid; lo = mid + 1 } else hi = mid - 1
        }
        return ans
    }

    /** Offset of the first '>' at or after [p], or -1. */
    fun gtFrom(p: Int): Int {
        val next = lastBefore(gt, p) + 1
        return if (next >= gt.size) -1 else gt[next]
    }

    /** Moves [p] past the end of the tag it falls inside, if any. */
    fun outsideTag(p: Int): Int {
        if (p <= 0) return 0
        val l = lastBefore(lt, p).let { if (it < 0) -1 else lt[it] }
        val g = lastBefore(gt, p).let { if (it < 0) -1 else gt[it] }
        if (l > g) {
            val next = lastBefore(gt, p) + 1 // first '>' at or after p
            return if (next >= gt.size) s.length else gt[next] + 1
        }
        return p
    }
}
