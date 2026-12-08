package com.abhinavxt.novelforge.data.manga

import com.abhinavxt.novelforge.data.database.MangaPageEntity
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** How the manga reader lays pages out. Stored by name in NovelEntity.readerMode / MangaPreferences. */
enum class MangaReaderMode {
    WEBTOON, PAGED_LTR, PAGED_RTL,

    /** One page at a time, swiped top to bottom. */
    PAGED_VERTICAL,

    /** Two-page spread; plain SPREAD is the legacy name and takes its direction from the app default. */
    SPREAD, SPREAD_RTL, SPREAD_LTR;

    val isSpread: Boolean get() = this == SPREAD || this == SPREAD_RTL || this == SPREAD_LTR

    companion object {
        fun parse(name: String?): MangaReaderMode? =
            name?.let { n -> entries.firstOrNull { it.name == n } }

        /** Book setting, then the app-wide default, then WEBTOON. Unknown names are ignored. */
        fun resolve(book: String?, global: String?): MangaReaderMode =
            parse(book) ?: parse(global) ?: WEBTOON
    }
}

/**
 * Direction of spreads in [mode]: SPREAD_RTL / SPREAD_LTR carry their own; plain SPREAD (old data)
 * follows [defaultRtl], the app-wide fallback (null = never chosen = left to right).
 */
fun spreadRtlFor(mode: MangaReaderMode, defaultRtl: Boolean?): Boolean = when (mode) {
    MangaReaderMode.SPREAD_RTL -> true
    MangaReaderMode.SPREAD_LTR -> false
    MangaReaderMode.SPREAD -> defaultRtl == true
    else -> false
}

/**
 * The mode to store when the user asks for [requested]. Asking for a spread without a direction keeps
 * the direction of [previous] (a paged or spread mode); a webtoon [previous] falls back to [defaultRtl].
 * Any other request is returned unchanged.
 */
fun pickSpreadMode(requested: MangaReaderMode, previous: MangaReaderMode, defaultRtl: Boolean?): MangaReaderMode {
    if (requested == MangaReaderMode.SPREAD_RTL || requested == MangaReaderMode.SPREAD_LTR) return requested
    if (requested != MangaReaderMode.SPREAD) return requested
    val rtl = when (previous) {
        MangaReaderMode.PAGED_RTL, MangaReaderMode.SPREAD_RTL -> true
        MangaReaderMode.PAGED_LTR, MangaReaderMode.SPREAD_LTR -> false
        else -> defaultRtl == true
    }
    return if (rtl) MangaReaderMode.SPREAD_RTL else MangaReaderMode.SPREAD_LTR
}

/**
 * Page file on disk. MangaPageEntity.fileName is relative to the book directory and already includes
 * the chapter folder (e.g. "3/0001.jpg"), so no chapter segment is added here.
 */
fun mangaPageFile(filesDir: java.io.File, novelId: String, fileName: String): java.io.File =
    java.io.File(com.abhinavxt.novelforge.data.manga.MangaPaths.dirFor(filesDir, novelId), fileName)

/** One page in the flat, whole-book page list. */
data class MangaPageRef(
    val chapterId: String,
    val chapterNumber: Int,
    val pageIndex: Int,
    val fileName: String,
    val width: Int,
    val height: Int
)

/** Orders pages by (chapter number, page index); pages of unknown chapters are dropped. */
fun buildPageRefs(
    pages: List<MangaPageEntity>,
    chapterNumbers: Map<String, Int>
): List<MangaPageRef> = pages.mapNotNull { p ->
    val n = chapterNumbers[p.chapterId] ?: return@mapNotNull null
    MangaPageRef(p.chapterId, n, p.pageIndex, p.fileName, max(1, p.width), max(1, p.height))
}.sortedWith(compareBy({ it.chapterNumber }, { it.pageIndex }))

/** Refs for one remote chapter: pages not Ready yet get a portrait placeholder (no file) so the list is usable at once. */
fun refsFromLoads(chapterId: String, chapterNumber: Int, loads: List<PageLoad>): List<MangaPageRef> =
    loads.mapIndexed { i, l ->
        if (l is PageLoad.Ready) MangaPageRef(chapterId, chapterNumber, i, l.fileName, max(1, l.width), max(1, l.height))
        else MangaPageRef(chapterId, chapterNumber, i, "", 2, 3)
    }

/**
 * Flat index of (chapterNumber, pageIndex). A page index past the chapter's end clamps to its last
 * page; an unknown chapter yields 0 (or -1 when [refs] is empty).
 */
fun flatIndexOf(refs: List<MangaPageRef>, chapterNumber: Int, pageIndex: Int): Int {
    if (refs.isEmpty()) return -1
    val first = refs.indexOfFirst { it.chapterNumber == chapterNumber }
    if (first < 0) return 0
    val last = refs.indexOfLast { it.chapterNumber == chapterNumber }
    var i = first
    while (i < last && refs[i].pageIndex < pageIndex) i++
    return i
}

/** Where the reader opens: a flat page index and the fraction of that page already scrolled past. */
data class MangaStart(val index: Int, val offset: Float)

/** [resolveStart]'s `targetPage` meaning "the chapter's last page" (moving back into the previous chapter). */
const val TARGET_LAST_PAGE = Int.MAX_VALUE

/**
 * Opening position. A deep-link [targetPage] wins ([TARGET_LAST_PAGE] is the chapter's last page); otherwise the saved position is used only when it
 * belongs to the chapter being opened; otherwise the chapter's first page.
 */
fun resolveStart(
    refs: List<MangaPageRef>,
    chapterNumber: Int,
    targetPage: Int,
    savedChapterNumber: Int?,
    savedPage: Int,
    savedOffset: Float
): MangaStart {
    if (refs.isEmpty()) return MangaStart(0, 0f)
    if (targetPage == TARGET_LAST_PAGE) {
        val last = refs.indexOfLast { it.chapterNumber == chapterNumber }
        if (last >= 0) return MangaStart(last, 0f)
    }
    if (targetPage >= 0 && targetPage != TARGET_LAST_PAGE) return MangaStart(flatIndexOf(refs, chapterNumber, targetPage), 0f)
    if (savedChapterNumber != null && savedChapterNumber == chapterNumber) {
        return MangaStart(flatIndexOf(refs, savedChapterNumber, savedPage), savedOffset.coerceIn(0f, 1f))
    }
    return MangaStart(flatIndexOf(refs, chapterNumber, 0), 0f)
}

/**
 * Chapter the detail page's Read / Continue button opens: the saved chapter when it still exists in
 * [chapterIds], otherwise the first chapter (null for an empty book).
 */
fun readButtonChapterId(chapterIds: List<String>, savedChapterId: String?): String? =
    if (savedChapterId != null && savedChapterId in chapterIds) savedChapterId else chapterIds.firstOrNull()

/** True when a reported reader position is just the position the reader opened at (no user movement yet). */
fun isOpeningPosition(startIndex: Int, startOffset: Float, index: Int, offset: Float): Boolean =
    index == startIndex && kotlin.math.abs(offset - startOffset) < 0.02f

/** A horizontal band [top, bottom) of a page, in source pixels. */
data class SliceRange(val top: Int, val bottom: Int) {
    val height: Int get() = bottom - top
}

/** Pages taller than this multiple of their width are cut into slices (long webtoon strips). */
const val SLICE_RATIO_THRESHOLD = 3f

/** Target slice height in screen heights. */
const val SLICE_SCREENS = 1.5f

/**
 * Splits a page into slices of about [SLICE_SCREENS] screen heights when height/width exceeds
 * [SLICE_RATIO_THRESHOLD]; otherwise one slice. Slices are equal-sized (no sliver at the end) and
 * cover [0, height) exactly.
 */
fun computeSlices(width: Int, height: Int, screenWidthPx: Int, screenHeightPx: Int): List<SliceRange> {
    if (width <= 0 || height <= 0 || screenWidthPx <= 0 || screenHeightPx <= 0) {
        return listOf(SliceRange(0, max(height, 1)))
    }
    if (height.toFloat() / width <= SLICE_RATIO_THRESHOLD) return listOf(SliceRange(0, height))
    // Source pixels that fill SLICE_SCREENS screens once scaled to the screen width.
    // Also keep each slice at most MAX_DECODE_SIDE tall once decoded (after width-based sampling).
    val sample = widthSampleSize(width, screenWidthPx)
    val target = min(
        max(1f, SLICE_SCREENS * screenHeightPx * width / screenWidthPx),
        (MAX_DECODE_SIDE * sample).toFloat()
    )
    val count = max(2, ceil(height / target).toInt())
    return List(count) { i ->
        SliceRange((height.toLong() * i / count).toInt(), (height.toLong() * (i + 1) / count).toInt())
    }
}

/** Displayed pixel height of a slice at [screenWidthPx] wide. */
fun sliceDisplayHeight(width: Int, slice: SliceRange, screenWidthPx: Int): Float =
    screenWidthPx.toFloat() * slice.height / max(1, width)

/**
 * Webtoon scroll target for a saved position. [sliceHeights] are the displayed heights of the slices
 * of ONE page; [offset] is the fraction of the page's total height already scrolled past. Returns the
 * slice index within the page and the pixel offset into that slice.
 */
fun sliceForOffset(sliceHeights: List<Float>, offset: Float): Pair<Int, Int> {
    if (sliceHeights.isEmpty()) return 0 to 0
    val total = sliceHeights.sum()
    var remaining = offset.coerceIn(0f, 1f) * total
    for (i in sliceHeights.indices) {
        if (remaining < sliceHeights[i] || i == sliceHeights.lastIndex) {
            return i to min(remaining, max(0f, sliceHeights[i] - 1f)).roundToInt()
        }
        remaining -= sliceHeights[i]
    }
    return 0 to 0
}

/** Inverse of [sliceForOffset]: fraction of the page scrolled past, given the top visible slice. */
fun offsetForSlice(sliceHeights: List<Float>, sliceIndex: Int, scrollOffsetPx: Int): Float {
    val total = sliceHeights.sum()
    if (total <= 0f) return 0f
    val before = sliceHeights.take(sliceIndex.coerceIn(0, sliceHeights.size)).sum()
    return ((before + scrollOffsetPx) / total).coerceIn(0f, 1f)
}

/** What a tap does, independent of reading direction. */
enum class MangaTap { PREVIOUS, NEXT, MENU }

/**
 * What a tap at ([xFrac], [yFrac]) (0..1 of the page area) does. The layouts are drawn for a left-to-right
 * paged reader: [MangaTapLayout.THIRDS] = left third back, right third forward, middle menu;
 * L_SHAPED = top band and left column back, bottom band and right column forward; KINDLE = a thin menu
 * band on top, the left third back and everything else forward; EDGE = 20% strips at each side turn,
 * the rest is the menu; OFF = every tap is the menu.
 *
 * [invert] flips the screen coordinates first (horizontal, vertical or both), then RTL modes mirror
 * horizontally, then the vertical modes (webtoon, vertical pager) transpose the layout so "left/right"
 * becomes "top/bottom".
 */
fun mangaTapAction(
    xFrac: Float,
    yFrac: Float,
    mode: MangaReaderMode,
    layout: MangaTapLayout,
    invert: MangaTapInvert = MangaTapInvert.NONE
): MangaTap {
    if (layout == MangaTapLayout.OFF) return MangaTap.MENU
    var x = xFrac.coerceIn(0f, 1f)
    var y = yFrac.coerceIn(0f, 1f)
    if (invert == MangaTapInvert.HORIZONTAL || invert == MangaTapInvert.BOTH) x = 1f - x
    if (invert == MangaTapInvert.VERTICAL || invert == MangaTapInvert.BOTH) y = 1f - y
    if (mode == MangaReaderMode.PAGED_RTL || mode == MangaReaderMode.SPREAD_RTL) x = 1f - x
    if (mode == MangaReaderMode.WEBTOON || mode == MangaReaderMode.PAGED_VERTICAL) { val t = x; x = y; y = t }
    val third = 1f / 3f
    return when (layout) {
        MangaTapLayout.THIRDS -> when {
            x < third -> MangaTap.PREVIOUS
            x > 2 * third -> MangaTap.NEXT
            else -> MangaTap.MENU
        }
        MangaTapLayout.L_SHAPED -> when {
            y < third -> MangaTap.PREVIOUS
            y > 2 * third -> MangaTap.NEXT
            x < third -> MangaTap.PREVIOUS
            x > 2 * third -> MangaTap.NEXT
            else -> MangaTap.MENU
        }
        MangaTapLayout.KINDLE -> when {
            y < KINDLE_MENU_BAND -> MangaTap.MENU
            x < third -> MangaTap.PREVIOUS
            else -> MangaTap.NEXT
        }
        MangaTapLayout.EDGE -> when {
            x < EDGE_STRIP -> MangaTap.PREVIOUS
            x > 1f - EDGE_STRIP -> MangaTap.NEXT
            else -> MangaTap.MENU
        }
        MangaTapLayout.OFF -> MangaTap.MENU
    }
}

private const val KINDLE_MENU_BAND = 0.25f
private const val EDGE_STRIP = 0.2f

/** Volume-up goes back and volume-down forward, swapped when [invert] is on. */
fun volumeKeyForward(down: Boolean, invert: Boolean): Boolean = down != invert

// ───────────── Webtoon auto-detect ─────────────

/** A median page taller than this many widths marks a series as a long strip. */
const val WEBTOON_ASPECT = 1.8f

/** Ready pages needed before the rule is applied (earlier pages of a chapter may be a title card). */
const val AUTO_DETECT_MIN_PAGES = 3

/** Median of height/width over [pages]; null when there are none. Even counts average the middle two. */
fun medianAspect(pages: List<MangaPageRef>): Float? {
    val ratios = pages.filter { it.width > 0 && it.height > 0 }.map { it.height.toFloat() / it.width }.sorted()
    if (ratios.isEmpty()) return null
    val mid = ratios.size / 2
    return if (ratios.size % 2 == 1) ratios[mid] else (ratios[mid - 1] + ratios[mid]) / 2f
}

enum class AutoDetect { WAIT, KEEP, WEBTOON }

/**
 * One-shot decision for a series. [WAIT] = not enough pages yet (call again as more load); [KEEP] = leave the
 * mode alone (the user chose one, a mode is already stored, the rule ran before, or the pages are not tall);
 * [WEBTOON] = switch. [allReady] means no more pages are coming, so fewer than [AUTO_DETECT_MIN_PAGES] suffice.
 */
fun autoDetectMode(
    userChose: Boolean,
    alreadyDecided: Boolean,
    storedMode: String?,
    readyPages: List<MangaPageRef>,
    allReady: Boolean
): AutoDetect {
    if (userChose || alreadyDecided || storedMode != null) return AutoDetect.KEEP
    if (readyPages.size < AUTO_DETECT_MIN_PAGES && !(allReady && readyPages.isNotEmpty())) return AutoDetect.WAIT
    val median = medianAspect(readyPages.take(AUTO_DETECT_SAMPLE)) ?: return AutoDetect.WAIT
    return if (median > WEBTOON_ASPECT) AutoDetect.WEBTOON else AutoDetect.KEEP
}

private const val AUTO_DETECT_SAMPLE = 20

/** True when a first tap acts at once on release: only page turns / scrolls, and only at 1x. */
fun tapActsImmediately(action: MangaTap, zoomed: Boolean): Boolean = !zoomed && action != MangaTap.MENU

/** True when a single tap that waited out the double-tap timeout should act (zoomed, only the menu zone). */
fun deferredTapActs(action: MangaTap): Boolean = action == MangaTap.MENU

/**
 * Whether a double tap does anything: zoomed, anywhere resets the zoom; at 1x, only the centre (menu)
 * zone zooms in, so the side zones never delay or swallow a page turn.
 */
fun doubleTapActs(action: MangaTap, zoomed: Boolean): Boolean = zoomed || action == MangaTap.MENU

// ───────────── Decode size limits ─────────────

/** No decoded bitmap is wider or taller than this, whatever the screen. */
const val MAX_DECODE_SIDE = 4096

/** A decoded bitmap holds at most this many screens' worth of pixels. */
const val MAX_DECODE_SCREENS = 3f

/** Largest power of two that keeps the decoded width at or above [targetWidth]. */
fun widthSampleSize(sourceWidth: Int, targetWidth: Int): Int {
    var s = 1
    val target = max(1, targetWidth)
    while (sourceWidth / (s * 2) >= target) s *= 2
    return s
}

/**
 * Smallest power-of-two inSampleSize for decoding a [srcWidth] x [srcHeight] region so the result has
 * at most [MAX_DECODE_SCREENS] screens of pixels and neither side exceeds [MAX_DECODE_SIDE].
 */
fun decodeSampleSizeCap(srcWidth: Int, srcHeight: Int, screenWidthPx: Int, screenHeightPx: Int): Int {
    val w = max(1, srcWidth).toLong()
    val h = max(1, srcHeight).toLong()
    val maxPixels = max(1L, (MAX_DECODE_SCREENS * max(1, screenWidthPx) * max(1, screenHeightPx)).toLong())
    var s = 1
    while (s < 1 shl 16) {
        val dw = (w + s - 1) / s
        val dh = (h + s - 1) / s
        if (dw <= MAX_DECODE_SIDE && dh <= MAX_DECODE_SIDE && dw * dh <= maxPixels) break
        s *= 2
    }
    return s
}

/** The sample size the fetcher uses: width-based, raised as needed to respect the decode cap. */
fun decodeSampleSize(
    srcWidth: Int,
    srcHeight: Int,
    targetWidth: Int,
    screenWidthPx: Int,
    screenHeightPx: Int
): Int = max(
    widthSampleSize(srcWidth, targetWidth),
    decodeSampleSizeCap(srcWidth, srcHeight, screenWidthPx, screenHeightPx)
)

// ───────────── Webtoon position mapping ─────────────

/**
 * List item index and pixel offset for a logical position: [sliceHeights] are the displayed slice
 * heights of the page, [firstItem] the index of that page's first slice item, [offset] the fraction of
 * the page scrolled past. Used on first open and again whenever the viewport size changes.
 */
fun webtoonScrollTarget(firstItem: Int, sliceHeights: List<Float>, offset: Float): Pair<Int, Int> {
    if (firstItem < 0) return 0 to 0
    val (slice, px) = sliceForOffset(sliceHeights, offset)
    return (firstItem + slice) to px
}

// ───────────── Two-page spreads ─────────────

/**
 * Pages [first, first + count) shown together; count is 1 (alone) or 2 (a pair). [part] is WHOLE except for
 * the two display-only halves of a split wide page (count is 1 for those).
 */
data class Spread(val first: Int, val count: Int, val part: PagePart = PagePart.WHOLE) {
    val last: Int get() = first + count - 1
}

/** FIRST / SECOND are the halves of a split wide page in reading order. */
enum class PagePart { WHOLE, FIRST, SECOND }

/** A rectangle of a page image in source pixels: [left, right) x [top, bottom). */
data class PageRegion(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

/**
 * One display unit per source page, except a wide page becomes two (its halves, in reading order) when
 * [split] is on. Placeholders (a remote page not loaded yet) are never split.
 */
fun buildSplitUnits(
    pages: List<MangaPageRef>,
    split: Boolean,
    rtl: Boolean,
    isPlaceholder: (Int) -> Boolean
): List<Spread> {
    // Order of the halves is applied by regionFor (rtl); units are FIRST then SECOND either way.
    val out = ArrayList<Spread>(pages.size)
    pages.forEachIndexed { i, p ->
        if (split && isWidePage(p) && !isPlaceholder(i)) {
            out.add(Spread(i, 1, PagePart.FIRST))
            out.add(Spread(i, 1, PagePart.SECOND))
        } else out.add(Spread(i, 1))
    }
    return out
}

/**
 * The visible region of [ref] for [part], in source pixels. Starts from [crop] (or the whole page);
 * [horizontalOnly] keeps the full height. A half is the left or right half of the uncropped page, so
 * the gutter stays at the image centre. FIRST is the right half when [rtl], else the left half.
 */
fun regionFor(
    ref: MangaPageRef,
    part: PagePart,
    rtl: Boolean,
    crop: PageRegion?,
    horizontalOnly: Boolean
): PageRegion {
    val w = ref.width
    val h = ref.height
    var r = crop?.let {
        PageRegion(it.left.coerceIn(0, w), it.top.coerceIn(0, h), it.right.coerceIn(0, w), it.bottom.coerceIn(0, h))
    }?.takeIf { it.width > 0 && it.height > 0 } ?: PageRegion(0, 0, w, h)
    if (horizontalOnly) r = r.copy(top = 0, bottom = h)
    if (part == PagePart.WHOLE) return r
    val leftHalf = (part == PagePart.FIRST) != rtl
    val half = if (leftHalf) PageRegion(0, 0, w / 2, h) else PageRegion(w / 2, 0, w, h)
    val left = maxOf(r.left, half.left)
    val right = minOf(r.right, half.right)
    // Crop entirely inside the other half (a degenerate result): show the plain half.
    if (right <= left) return half.copy(top = r.top, bottom = r.bottom)
    return PageRegion(left, r.top, right, r.bottom)
}

/**
 * Index of the unit showing [page] ([secondHalf] picks the second half of a split page; ignored when the
 * page is not split). Clamped into range; 0 for no units.
 */
fun unitIndexOf(units: List<Spread>, page: Int, secondHalf: Boolean): Int {
    if (units.isEmpty()) return 0
    val hits = units.indices.filter { page in units[it].first..units[it].last }
    if (hits.isEmpty()) return if (page < units.first().first) 0 else units.lastIndex
    if (secondHalf) hits.firstOrNull { units[it].part == PagePart.SECOND }?.let { return it }
    return hits.firstOrNull { units[it].part != PagePart.SECOND } ?: hits.first()
}

/** In-page offset saved for [unit]: 0.5 for the second half of a split page, else 0. */
fun unitOffset(unit: Spread): Float = if (unit.part == PagePart.SECOND) 0.5f else 0f

/** True when the saved [offset] means "second half" (only meaningful for paged layouts). */
fun isSecondHalfOffset(offset: Float): Boolean = offset == SPLIT_SECOND_HALF_OFFSET

/** The one offset paged mode saves for the second half of a split page. */
const val SPLIT_SECOND_HALF_OFFSET = 0.5f

/** Webtoon start offset: the paged split marker means "top of the page" (a webtoon has no halves). */
fun webtoonStartOffset(saved: Float): Float = if (saved == SPLIT_SECOND_HALF_OFFSET) 0f else saved

/** Webtoon offset to save: never exactly the split marker, so paged mode cannot read it as a second half. */
fun webtoonSavedOffset(offset: Float): Float =
    if (offset == SPLIT_SECOND_HALF_OFFSET) Math.nextDown(SPLIT_SECOND_HALF_OFFSET) else offset

/**
 * True when a page's displayed slice heights changed (a crop arrived) so the list position must be re-derived
 * from the logical position instead of keeping the pixel scroll offset.
 */
fun needsPositionCorrection(previous: List<Float>?, now: List<Float>?): Boolean {
    if (previous == null || now == null) return false
    if (previous.size != now.size) return true
    return previous.indices.any { kotlin.math.abs(previous[it] - now[it]) > 0.5f }
}

/**
 * Gives the pages of a spread pair the same vertical range (the union of their crops, clamped to each page's
 * height) so both draw at the same height and meet cleanly at the gutter. A single region is returned as is.
 */
fun alignPairRegions(regions: List<PageRegion>, heights: List<Int>): List<PageRegion> {
    if (regions.size < 2) return regions
    val top = regions.minOf { it.top }
    val bottom = regions.maxOf { it.bottom }
    return regions.mapIndexed { i, r -> r.copy(top = top.coerceIn(0, heights[i]), bottom = bottom.coerceIn(0, heights[i])) }
}

/** A page wider than tall is already a double-page image and always stands alone. */
fun isWidePage(p: MangaPageRef): Boolean = p.width > p.height

/**
 * Groups the flat page list into spreads, in page order. Wide pages stand alone, pairs never cross a
 * chapter, an optional [coverAlone] keeps page 0 on its own, and [shift] pushes the pairing by one page
 * (one extra leading single) to repair a misaligned book.
 */
fun buildSpreads(pages: List<MangaPageRef>, coverAlone: Boolean, shift: Boolean): List<Spread> {
    val out = ArrayList<Spread>()
    var singles = (if (coverAlone) 1 else 0) + (if (shift) 1 else 0)
    var i = 0
    while (i < pages.size) {
        val p = pages[i]
        val next = pages.getOrNull(i + 1)
        val pair = singles <= 0 && !isWidePage(p) && next != null && !isWidePage(next) &&
            next.chapterNumber == p.chapterNumber
        if (singles > 0) singles--
        if (pair) { out.add(Spread(i, 2)); i += 2 } else { out.add(Spread(i, 1)); i++ }
    }
    return out
}

/** Index of the spread that contains [page] (clamped into range; 0 for no spreads). */
fun spreadIndexOf(spreads: List<Spread>, page: Int): Int {
    if (spreads.isEmpty()) return 0
    val i = spreads.indexOfFirst { page <= it.last }
    return if (i < 0) spreads.lastIndex else i
}

/**
 * Page progress is reported against for spread [spreadIndex]: its last page, the furthest page shown.
 * Reporting the first page lost the end of the book (a final pair saved as the page before it) and
 * made every rotation step the saved position back, because the spread containing the saved page
 * resolves to the same pair again.
 */
fun spreadProgressPage(spreads: List<Spread>, spreadIndex: Int): Int =
    spreads.getOrNull(spreadIndex)?.last ?: 0

/** First page of spread [spreadIndex]; this is where a spread layout is entered from another mode. */
fun spreadFirstPage(spreads: List<Spread>, spreadIndex: Int): Int =
    spreads.getOrNull(spreadIndex)?.first ?: 0

/**
 * Position after switching to [to]: the same page, except a spread resolves to its first page. Only
 * webtoon-to-webtoon keeps the in-page offset; everything else starts the page at 0.
 */
fun positionForMode(
    index: Int,
    offset: Float,
    from: MangaReaderMode,
    to: MangaReaderMode,
    spreads: List<Spread>,
    spreadsActive: Boolean = true
): Pair<Int, Float> = when {
    to.isSpread && spreadsActive -> spreadFirstPage(spreads, spreadIndexOf(spreads, index)) to 0f
    from == MangaReaderMode.WEBTOON && to == MangaReaderMode.WEBTOON -> index to offset
    else -> index to 0f
}

/** Spreads need room: landscape or at least 600dp wide. */
fun spreadFits(widthDp: Float, heightDp: Float): Boolean = widthDp > heightDp || widthDp >= 600f

/** Without room for spreads, single paging in the same direction ([spreadRtl] = direction of the spread mode). */
fun effectiveMangaMode(mode: MangaReaderMode, widthDp: Float, heightDp: Float, spreadRtl: Boolean): MangaReaderMode =
    if (mode.isSpread && !spreadFits(widthDp, heightDp)) {
        if (spreadRtl) MangaReaderMode.PAGED_RTL else MangaReaderMode.PAGED_LTR
    } else mode

// ───────────── Zoom math ─────────────

const val MAX_ZOOM = 4f

/** Next scale for a double tap: back to 1x when zoomed, otherwise 2x. */
fun doubleTapScale(scale: Float): Float = if (scale > 1.01f) 1f else 2f

/**
 * Translation along one axis that keeps the point at [focal] (relative to the box centre) fixed while
 * scaling about the centre from [oldScale] to [newScale], given the current translation [t].
 */
fun zoomTranslation(t: Float, oldScale: Float, newScale: Float, focal: Float): Float =
    focal - newScale * (focal - t) / oldScale

/** Clamps a translation so the scaled content ([contentLen] at 1x) never leaves a gap inside the box. */
fun clampPan(t: Float, scale: Float, boxLen: Float, contentLen: Float): Float {
    val m = max(0f, (contentLen * scale - boxLen) / 2f)
    return t.coerceIn(-m, m)
}

/** Size of content with [aspect] (w/h) fitted inside a box. */
fun fitSize(boxW: Float, boxH: Float, aspect: Float): Pair<Float, Float> {
    val a = if (aspect > 0f) aspect else boxW / max(1f, boxH)
    return if (boxW / a <= boxH) boxW to boxW / a else boxH * a to boxH
}

/**
 * Whether the webtoon zoom layer takes a zoomed one-finger move (initial pass) from the list: a pinch always,
 * otherwise only a clearly horizontal pan, so a vertical or slightly diagonal drag still scrolls the list.
 */
fun webtoonZoomConsumes(pressedPointers: Int, panX: Float, panY: Float): Boolean =
    pressedPointers >= 2 || kotlin.math.abs(panX) > 2f * kotlin.math.abs(panY)


// ───────────── Chapter transitions (remote books) ─────────────

/** Which end of a chapter a transition card sits at. */
enum class TransitionSide { PREVIOUS, NEXT }

/** What a transition card shows: the chapter being left and the one it leads to ([toNumber] null = none). */
data class ChapterTransition(
    val side: TransitionSide,
    val fromNumber: Int,
    val toNumber: Int?,
    /** Chapters missing between the two numbers (0 when consecutive or when there is no target). */
    val gap: Int,
    /** True while no chapter numbers are known, so "no neighbour" cannot be claimed yet. */
    val unknown: Boolean = false
)

/** Chapters missing between [from] and [to]: the numbers strictly between them. */
fun chapterGap(from: Int, to: Int): Int = max(0, kotlin.math.abs(to - from) - 1)

/** The transition card for [side] of chapter [current], looking the neighbour up in all chapter [numbers]. */
fun chapterTransition(side: TransitionSide, current: Int, numbers: Collection<Int>): ChapterTransition {
    val other = if (side == TransitionSide.NEXT) numbers.filter { it > current }.minOrNull()
    else numbers.filter { it < current }.maxOrNull()
    return ChapterTransition(side, current, other, other?.let { chapterGap(current, it) } ?: 0, unknown = numbers.isEmpty())
}

/** What a non-page strip item is. */
enum class StripCardKind { PREVIOUS, DIVIDER, TAIL_NEXT, TAIL_LOADING, TAIL_FAILED, TAIL_END }

/** A strip card's content and a key that stays unique when chapters come and go. */
data class StripCard(
    val kind: StripCardKind,
    val key: String,
    val fromNumber: Int? = null,
    val toNumber: Int? = null,
    /** Chapters missing between [fromNumber] and [toNumber]. */
    val gap: Int = 0,
    val message: String? = null,
    /** The chapter the card finishes or leads to, where it has one. */
    val chapterId: String? = null
)

/**
 * One list item of a webtoon strip: a slice of a page, or a card ([pageIndex] = -1). [anchorPage] is the flat
 * page a card counts as, or -1 for the legacy rule (previous = first page, next = last page).
 */
data class StripSlot(
    val pageIndex: Int,
    val sliceIndex: Int,
    val transition: TransitionSide? = null,
    val card: StripCard? = null,
    val anchorPage: Int = -1
) {
    val isTransition: Boolean get() = transition != null
}

/** A chapter in the strip: its id, number and per-page slice counts. */
data class StripSegment(val chapterId: String, val number: Int, val sliceCounts: List<Int>)

/**
 * Slots for [segments] back to back (page indices run on across them). Between two segments sits a divider
 * card (finished / next chapter, with the gap); before the first an optional previous card; after the last the
 * card for [tail]. Cards count as a page by [StripSlot.anchorPage]: a divider as the last page of the chapter
 * it ends, the tail as the last page of the strip.
 */
fun buildStripSlots(segments: List<StripSegment>, previousCard: Boolean, tail: TailState): List<StripSlot> {
    val out = ArrayList<StripSlot>()
    if (previousCard) {
        val first = segments.firstOrNull()
        out.add(
            StripSlot(
                -1, 0, TransitionSide.PREVIOUS,
                StripCard(StripCardKind.PREVIOUS, "card:previous:${first?.chapterId.orEmpty()}", toNumber = first?.number, chapterId = first?.chapterId),
                anchorPage = 0
            )
        )
    }
    var page = 0
    segments.forEachIndexed { i, seg ->
        seg.sliceCounts.forEach { n ->
            for (s in 0 until max(1, n)) out.add(StripSlot(page, s))
            page++
        }
        val next = segments.getOrNull(i + 1)
        if (next != null) {
            out.add(
                StripSlot(
                    -1, 0, TransitionSide.NEXT,
                    StripCard(
                        StripCardKind.DIVIDER, "card:divider:${next.chapterId}",
                        fromNumber = seg.number, toNumber = next.number, gap = chapterGap(seg.number, next.number),
                        chapterId = next.chapterId
                    ),
                    anchorPage = max(0, page - 1)
                )
            )
        }
    }
    val last = segments.lastOrNull()
    val lastId = last?.chapterId.orEmpty()
    val card: StripCard? = when (tail) {
        TailState.None -> null
        is TailState.Next -> StripCard(
            StripCardKind.TAIL_NEXT, "card:next:${tail.chapterId ?: lastId}",
            fromNumber = last?.number, toNumber = tail.number,
            gap = if (last != null && tail.number != null) chapterGap(last.number, tail.number) else 0,
            chapterId = tail.chapterId
        )
        is TailState.Loading -> StripCard(
            StripCardKind.TAIL_LOADING, "card:loading:$lastId", fromNumber = last?.number, toNumber = tail.number,
            gap = if (last != null) chapterGap(last.number, tail.number) else 0
        )
        is TailState.Failed -> StripCard(
            StripCardKind.TAIL_FAILED, "card:failed:${tail.chapterId}", fromNumber = last?.number,
            message = tail.message, chapterId = tail.chapterId
        )
        TailState.End -> StripCard(StripCardKind.TAIL_END, "card:end:$lastId", fromNumber = last?.number)
    }
    if (card != null) out.add(StripSlot(-1, 0, TransitionSide.NEXT, card, anchorPage = max(0, page - 1)))
    return out
}

/** Slots for pages with [sliceCounts] slices each, with optional transition cards before and after. */
fun buildStripSlots(sliceCounts: List<Int>, previousCard: Boolean, nextCard: Boolean): List<StripSlot> {
    val out = ArrayList<StripSlot>()
    if (previousCard) out.add(StripSlot(-1, 0, TransitionSide.PREVIOUS))
    sliceCounts.forEachIndexed { p, n -> for (s in 0 until max(1, n)) out.add(StripSlot(p, s)) }
    if (nextCard) out.add(StripSlot(-1, 0, TransitionSide.NEXT))
    return out
}

/**
 * The page a list position counts as: a page slot is its page, the previous card is the first page and the
 * next card the last, so a transition never produces a page index of its own. -1 for an empty strip.
 */
fun pageForSlot(slots: List<StripSlot>, item: Int, pageCount: Int): Int {
    val slot = slots.getOrNull(item) ?: return if (pageCount > 0) pageCount - 1 else -1
    if (slot.anchorPage >= 0) return slot.anchorPage
    return when (slot.transition) {
        null -> slot.pageIndex
        TransitionSide.PREVIOUS -> 0
        TransitionSide.NEXT -> pageCount - 1
    }
}

/** First list item of each page (-1 when a page has no slot). */
fun firstSlotOfPages(slots: List<StripSlot>, pageCount: Int): IntArray =
    IntArray(pageCount) { -1 }.also { arr ->
        slots.forEachIndexed { i, s -> if (!s.isTransition && s.pageIndex in arr.indices && arr[s.pageIndex] < 0) arr[s.pageIndex] = i }
    }

/** A pager page: a spread ([spread] index) or a transition card. */
data class PagerSlot(val spread: Int, val transition: TransitionSide? = null)

/** Pager page count including the cards. */
fun pagerPageCount(spreadCount: Int, previousCard: Boolean, nextCard: Boolean): Int =
    spreadCount + (if (previousCard) 1 else 0) + (if (nextCard) 1 else 0)

/** What pager page [page] shows; spread indices skip the previous card. */
fun pagerSlot(page: Int, spreadCount: Int, previousCard: Boolean): PagerSlot {
    val lead = if (previousCard) 1 else 0
    return when {
        previousCard && page == 0 -> PagerSlot(-1, TransitionSide.PREVIOUS)
        page - lead >= spreadCount -> PagerSlot(-1, TransitionSide.NEXT)
        else -> PagerSlot(page - lead)
    }
}

/** Pager page that shows spread [spread]. */
fun pagerPageOfSpread(spread: Int, previousCard: Boolean): Int = spread + if (previousCard) 1 else 0

/**
 * Whether the saved scroll offset should be applied now (webtoon): once, when the page the reader opened on
 * turns Ready after it was a placeholder (its height just changed), and only if the user has not moved yet.
 */
fun shouldReapplyOffset(wasReady: Boolean, isReady: Boolean, offset: Float, userMoved: Boolean): Boolean =
    !wasReady && isReady && offset > 0.001f && !userMoved

/**
 * Pixel size to decode a page (or slice) shown at the screen width (fit width): twice the width, height in
 * proportion, scaled down together (aspect kept) so neither side exceeds [MAX_DECODE_SIDE].
 */
fun fitWidthDecodeSize(srcWidth: Int, srcHeight: Int, screenWidthPx: Int): Pair<Int, Int> {
    var w = max(1, screenWidthPx * 2).toLong()
    var h = max(1L, srcHeight.toLong() * w / max(1, srcWidth))
    val big = max(w, h)
    if (big > MAX_DECODE_SIDE) {
        h = max(1L, h * MAX_DECODE_SIDE / big)
        w = max(1L, w * MAX_DECODE_SIDE / big)
    }
    return w.toInt() to h.toInt()
}

/** What a side-zone tap does on a fit-width page that scrolls vertically inside its pager page. */
enum class ScrollTapAction { SCROLL, TURN }

/**
 * A forward tap scrolls while the page has more below, a backward tap while it has more above; only at the
 * edge does the tap turn the page. [value] and [maxValue] are the scroll position and its range in pixels.
 */
fun scrollTapAction(forward: Boolean, value: Int, maxValue: Int): ScrollTapAction =
    if (forward) { if (value < maxValue) ScrollTapAction.SCROLL else ScrollTapAction.TURN }
    else { if (value > 0) ScrollTapAction.SCROLL else ScrollTapAction.TURN }

/** Scroll distance of one such tap: most of the viewport, keeping a little overlap. */
fun scrollTapDistance(viewportPx: Int): Float = viewportPx * 0.85f
/** True when a page shown at the screen width is taller than the viewport and so needs vertical scrolling. */
fun fitWidthOverflows(srcWidth: Int, srcHeight: Int, screenWidthPx: Int, screenHeightPx: Int): Boolean =
    srcWidth > 0 && screenWidthPx.toLong() * srcHeight > screenHeightPx.toLong() * srcWidth

/** True when connectivity has just come back ([wasOnline] false, now true) and some page failed: retry them once. */
fun shouldRetryOnReconnect(wasOnline: Boolean?, online: Boolean, loads: List<PageLoad>): Boolean =
    wasOnline == false && online && loads.any { it is PageLoad.Failed }

/** Share of the pager's extent a drag past the last card must cover to count as a swipe into the next chapter. */
const val EDGE_SWIPE_FRACTION = 0.2f

/** Leftover fling speed (px/s) past a card that counts as a swipe by itself. */
const val EDGE_SWIPE_VELOCITY = 1200f

/**
 * Which neighbouring chapter a release on a transition card should open, or null for none.
 * [onSide] is the card the pager rests on; [drag] and [velocity] are what the pager could not consume,
 * signed in screen axes (x for horizontal, y for vertical). Forward is negative, except in right-to-left
 * where it is positive. A card only leads in its own direction, so a backward drag on the end card does nothing.
 */
fun edgeSwipeTarget(
    onSide: TransitionSide?,
    drag: Float,
    velocity: Float,
    extentPx: Float,
    rtl: Boolean,
    vertical: Boolean
): TransitionSide? {
    onSide ?: return null
    val flip = if (rtl && !vertical) -1f else 1f
    // Positive = reading forward.
    val forwardDrag = -drag * flip
    val forwardVelocity = -velocity * flip
    val threshold = extentPx * EDGE_SWIPE_FRACTION
    val travelled = if (onSide == TransitionSide.NEXT) forwardDrag else -forwardDrag
    val speed = if (onSide == TransitionSide.NEXT) forwardVelocity else -forwardVelocity
    return if (travelled >= threshold || (travelled > 0f && speed >= EDGE_SWIPE_VELOCITY)) onSide else null
}
