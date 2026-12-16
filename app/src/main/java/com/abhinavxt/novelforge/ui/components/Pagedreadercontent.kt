package com.abhinavxt.novelforge.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.positionChange
import com.abhinavxt.novelforge.data.Edge
import com.abhinavxt.novelforge.data.fontStep
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.abhinavxt.novelforge.ui.theme.LocalEinkMode
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import coil.compose.AsyncImage
import com.abhinavxt.novelforge.data.epub.BlockStyle
import com.abhinavxt.novelforge.data.epub.Footnote
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.abhinavxt.novelforge.data.model.PageTransition
import com.abhinavxt.novelforge.data.model.ReaderSettings
import com.abhinavxt.novelforge.data.model.TapAction
import com.abhinavxt.novelforge.NovelReaderApplication
import com.abhinavxt.novelforge.VolumeKeyEvent
import com.abhinavxt.novelforge.ui.screens.ThemeColors
import com.abhinavxt.novelforge.ui.screens.textStyle
import com.abhinavxt.novelforge.util.MatchHighlight
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Paged reader — displays chapter content as horizontal pages.
 *
 * HOW PAGINATION WORKS:
 * Unlike a web view that can measure rendered text height, Compose doesn't
 * give us a "how many lines fit on screen" API directly. So we use the
 * TextMeasurer to pre-calculate how many paragraphs fit on each page:
 *
 *  1. Measure the available content height (screen height minus top/bottom bars minus padding)
 *  2. For each paragraph, measure its rendered height using TextMeasurer
 *  3. Greedily fill pages: keep adding paragraphs until the next one would overflow
 *  4. Store the result as pages of [PageItem]s (paragraph indexes and
 *     the book's pictures, each measured at the size it is drawn)
 *
 * This recalculates whenever font size, line spacing, margins, or screen
 * dimensions change. The pager state tracks the current page index, and
 * we map that back to paragraph indices for position saving.
 *
 * PAGE TRANSITIONS:
 * Applied via graphicsLayer on each page inside the HorizontalPager.
 * - SLIDE: default pager behavior (no custom transform needed)
 * - FADE: alpha transition based on page offset
 * - CURL: rotation + perspective transform to simulate a page curl
 * - NONE: instant snap, no animation
 *
 * TAP ZONES:
 * Left 30% → previous page, Right 30% → next page, Center 40% → toggle immersive
 */
@Composable
fun PagedReaderContent(
    paragraphs: List<String>,
    /** The book's own formatting; null shows plain text. */
    formatting: ReaderFormatting? = null,
    /** For the drop cap: a first line repeating the title is not the body. */
    chapterTitle: String = "",
    onFootnoteClick: ((Footnote) -> Unit)? = null,
    settings: ReaderSettings,
    colors: ThemeColors,
    savedParagraphIndex: Int,
    // ── In-book find (owned by ReaderContent) ───────────────────
    // searchQuery highlights every occurrence on rendered pages;
    // activeSearchParagraph/Range mark the current match; a change
    // to searchJumpRequest (monotonic id, paragraphIndex) turns the
    // pager to the page containing that paragraph.
    searchQuery: String = "",
    activeSearchParagraph: Int = -1,
    activeSearchRange: IntRange? = null,
    searchJumpRequest: Pair<Int, Int>? = null,
    // Read-along: the spoken sentence and word are drawn as styles only, so pages never re-flow.
    ttsManager: com.abhinavxt.novelforge.data.TTSManager? = null,
    ttsParagraph: Int = -1,
    onParagraphIndexChanged: (Int) -> Unit,
    onToggleImmersive: () -> Unit,
    onPreviousChapter: () -> Unit,
    onNextChapter: () -> Unit,
    canGoPrevious: Boolean,
    canGoNext: Boolean,
    /** Content for one extra page after the chapter's last (the "What next" card); null for none. */
    endPage: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val coroutineScope = rememberCoroutineScope()

    // Paginate for the space this reader really has. It used to guess
    // "screen height minus 120dp", which overfilled pages once the reader
    // bars sat clear of the system bars: the last line ran under the page
    // number. Nothing is paged until the first measurement arrives.
    var areaPx by remember { mutableStateOf<IntSize?>(null) }
    val sizedModifier = modifier.onSizeChanged { areaPx = it }
    val area = areaPx ?: run {
        Box(sizedModifier.fillMaxSize())
        return
    }
    val contentHeightPx = with(density) {
        area.height - (PAGE_VERTICAL_PADDING * 2 + PAGE_NUMBER_SPACE).toPx()
    }.coerceAtLeast(1f)
    // Wide screens: centre a column (phones get 0 extra).
    val sideInsetDp = com.abhinavxt.novelforge.ui.readerSideInsetDp(with(density) { area.width.toDp().value })
    val contentWidthPx = with(density) {
        area.width - ((settings.horizontalMargin + sideInsetDp) * 2).dp.toPx()
    }.coerceAtLeast(1f)

    // Build the text style used for measurement — must match rendering exactly
    val textStyle = remember(settings) { settings.textStyle() }
    val noteColor = MaterialTheme.colorScheme.primary
    // Measured and drawn from the same helper, so the big initial's taller
    // first line is already counted when pages are filled.
    val dropCapIndex = remember(paragraphs, formatting, chapterTitle, settings.dropCap) {
        if (settings.dropCap) DropCap.paragraphIndex(paragraphs, chapterTitle) { formatting?.get(it)?.block } else null
    }
    val dropCapColor = if (LocalEinkMode.current) Color.Black else colors.text
    val quoteIndentPx = with(density) { QUOTE_INDENT_DP.dp.toPx() }
    val imageSpacingPx = with(density) { IMAGE_SPACING.toPx() }

    // ── Pagination: split paragraphs into pages ─────────────────
    // Recalculates when any display parameter changes.
    val pages = remember(
        paragraphs, formatting, textStyle, dropCapIndex, settings.bionicReading, settings.horizontalMargin,
        settings.paragraphSpacing, contentHeightPx, contentWidthPx
    ) {
        paginateParagraphs(
            paragraphs = paragraphs,
            measureParagraph = { index, widthPx ->
                val format = formatting?.get(index)
                textMeasurer.measure(
                    // Styles change widths (bold) and heights (superscript),
                    // so measure what is drawn. Links don't affect layout.
                    text = buildAnnotatedString {
                        append(paragraphs[index])
                        addBookFormatting(format, noteColor, null)
                        if (settings.bionicReading) with(BionicReading) { add(ranges(paragraphs[index])) }
                        if (index == dropCapIndex) with(DropCap) { add(paragraphs[index], dropCapColor) }
                    },
                    style = textStyle.forBlock(format?.block),
                    constraints = Constraints(
                        maxWidth = (widthPx - if (format?.block == BlockStyle.QUOTE) quoteIndentPx else 0f)
                            .toInt().coerceAtLeast(100)
                    )
                ).size.height.toFloat()
            },
            imagesBefore = { formatting?.get(it)?.imagesBefore.orEmpty() },
            imagesAfter = { formatting?.get(it)?.imagesAfter.orEmpty() },
            imageSize = { image -> imageDisplaySize(image, contentWidthPx, contentHeightPx - imageSpacingPx, density) },
            maxHeightPx = contentHeightPx,
            maxWidthPx = contentWidthPx,
            paragraphSpacingPx = with(density) { settings.paragraphSpacing.dp.toPx() },
            imageSpacingPx = imageSpacingPx
        )
    }

    // Find which page contains the saved paragraph index
    val initialPage = remember(pages, savedParagraphIndex) {
        findPageForParagraph(pages, savedParagraphIndex)
    }

    // Guard: if no pages were generated, show a fallback
    if (pages.isEmpty()) {
        Box(
            modifier = sizedModifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "No content to display",
                color = colors.secondaryText,
                fontSize = 14.sp
            )
        }
        return
    }

    val pagerState = rememberPagerState(
        initialPage = initialPage.coerceIn(0, pages.size - 1),
        pageCount = { pages.size + (if (endPage != null) 1 else 0) }
    )

    // ── In-book find support ────────────────────────────────────
    // Pages hold paragraph indexes, so a rendered paragraph knows its
    // chapter index (for active-match emphasis) without indexOf lookups,
    // which break on duplicate paragraph strings.
    // Turn to the page containing the requested match paragraph.
    // Keyed on the whole request pair — its monotonic id makes
    // repeat jumps to the same paragraph re-trigger.
    // NONE turns pages without the slide; taps and volume keys used to animate anyway.
    val snapTurns by rememberUpdatedState(settings.pageTransition == PageTransition.NONE)
    suspend fun turnTo(page: Int) =
        if (snapTurns) pagerState.scrollToPage(page) else pagerState.animateScrollToPage(page)

    LaunchedEffect(searchJumpRequest) {
        searchJumpRequest?.let { (_, paragraphIndex) ->
            val target = findPageForParagraph(pages, paragraphIndex)
            turnTo(target.coerceIn(0, pages.size - 1))
        }
    }

    // The paragraph being read. Page breaks move when the area changes
    // (full screen hides the bars, font size, margins), so the reader
    // follows this paragraph rather than a page number.
    var anchorParagraph by remember { mutableIntStateOf(savedParagraphIndex) }
    val currentPages by rememberUpdatedState(pages)

    // Track page changes → map back to paragraph index for position saving
    var onEndPage by remember { mutableStateOf(false) }
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.currentPage }.collect { pageIndex ->
            val now = currentPages
            onEndPage = pageIndex >= now.size
            if (pageIndex in now.indices) {
                // Landing on the page that already holds the anchor (after a
                // re-pagination) keeps it, so repeated toggles don't drift back.
                if (findPageForParagraph(now, anchorParagraph) != pageIndex) {
                    firstParagraphOf(now, pageIndex)?.let { anchorParagraph = it }
                }
                onParagraphIndexChanged(anchorParagraph)
            }
        }
    }

    // New page breaks: go back to the page holding the anchor paragraph.
    LaunchedEffect(pages) {
        // Re-pagination (rotation, full screen) keeps a reader who is on the end page there.
        if (onEndPage && endPage != null) {
            if (pagerState.currentPage != pages.size) pagerState.scrollToPage(pages.size)
            return@LaunchedEffect
        }
        val target = findPageForParagraph(pages, anchorParagraph).coerceIn(0, pages.size - 1)
        if (pagerState.currentPage != target) pagerState.scrollToPage(target)
    }

    // ── Volume key navigation (paged mode) ──────────────────────
    // When enabled, volume-down goes to next page, volume-up to previous.
    // At the last/first page, navigates to the next/previous chapter.
    if (settings.volumeKeyNavigation) {
        val context = LocalContext.current
        val app = context.applicationContext as? NovelReaderApplication
        if (app != null) {
            LaunchedEffect(Unit) {
                app.volumeKeyEvents.collect { event ->
                    when (event) {
                        VolumeKeyEvent.DOWN -> {
                            if (pagerState.currentPage < pagerState.pageCount - 1) {
                                turnTo(pagerState.currentPage + 1)
                            } else if (canGoNext) {
                                onNextChapter()
                            }
                        }
                        VolumeKeyEvent.UP -> {
                            if (pagerState.currentPage > 0) {
                                turnTo(pagerState.currentPage - 1)
                            } else if (canGoPrevious) {
                                onPreviousChapter()
                            }
                        }
                    }
                }
            }
        }
    }

    // Tap zones, shared by text pages and the end page.
    fun handleTap(xFrac: Float, yFrac: Float) {
        when (settings.tapZoneLayout.resolve(xFrac = xFrac, yFrac = yFrac)) {
            // Previous page or previous chapter
            TapAction.BACK -> {
                if (pagerState.currentPage > 0) {
                    coroutineScope.launch { turnTo(pagerState.currentPage - 1) }
                } else if (canGoPrevious) {
                    onPreviousChapter()
                }
            }
            // Next page or next chapter
            TapAction.FORWARD -> {
                if (pagerState.currentPage < pagerState.pageCount - 1) {
                    coroutineScope.launch { turnTo(pagerState.currentPage + 1) }
                } else if (canGoNext) {
                    onNextChapter()
                }
            }
            TapAction.MENU -> onToggleImmersive()
        }
    }

    Box(modifier = sizedModifier.fillMaxSize()) {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize(),
            // beyondViewportPageCount keeps adjacent pages composed for smooth transitions
            beyondViewportPageCount = 1
        ) { pageIndex ->
            val pageOffset = (pagerState.currentPage - pageIndex) +
                    pagerState.currentPageOffsetFraction

            // Apply page transition animation based on user preference
            val pageModifier = when (settings.pageTransition) {
                PageTransition.FADE -> Modifier
                    .fillMaxSize()
                    .alpha(1f - abs(pageOffset).coerceIn(0f, 1f))

                PageTransition.CURL -> Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        // Simulate a page curl: rotate around the Y axis with perspective
                        val rotation = pageOffset * -30f
                        rotationY = rotation
                        cameraDistance = 12f * density.density
                        // Slight scale-down for depth
                        val scale = 1f - abs(pageOffset) * 0.1f
                        scaleX = scale.coerceIn(0.85f, 1f)
                        scaleY = scale.coerceIn(0.85f, 1f)
                    }

                PageTransition.NONE -> Modifier.fillMaxSize()

                // SLIDE: default pager behavior, no custom transform
                PageTransition.SLIDE -> Modifier.fillMaxSize()
            }

            // ── Render the page content ─────────────────────────
            // Tap handling is integrated into each page's Box via
            // detectTapGestures — left 30% prev, right 30% next,
            // center 40% toggles immersive. Because this is on the
            // page content itself (not an overlay), HorizontalPager's
            // swipe gesture works naturally alongside taps.
            if (pageIndex >= pages.size) {
                Box(
                    modifier = pageModifier
                        .background(colors.background)
                        .padding(horizontal = (settings.horizontalMargin + sideInsetDp).dp, vertical = PAGE_VERTICAL_PADDING)
                        .pointerInput(pagerState.currentPage, settings.tapZoneLayout) {
                            detectTapGestures { offset -> handleTap(offset.x / size.width, offset.y / size.height) }
                        },
                    contentAlignment = Alignment.Center
                ) { endPage?.invoke() }
                return@HorizontalPager
            }
            Box(
                modifier = pageModifier
                    .background(colors.background)
                    .padding(horizontal = (settings.horizontalMargin + sideInsetDp).dp, vertical = PAGE_VERTICAL_PADDING)
                    .pointerInput(pagerState.currentPage, settings.tapZoneLayout) {
                        detectTapGestures { offset -> handleTap(offset.x / size.width, offset.y / size.height) }
                    }
            ) {
                Column(
                    modifier = Modifier.fillMaxSize()
                ) {
                    // Render this page's paragraphs and pictures
                    pages.getOrNull(pageIndex).orEmpty().forEach { item ->
                        when (item) {
                            is PageItem.Picture -> {
                                val (w, h) = item.sizePx
                                AsyncImage(
                                    model = item.image.file,
                                    contentDescription = item.image.alt,
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier
                                        .align(Alignment.CenterHorizontally)
                                        .padding(bottom = IMAGE_SPACING)
                                        .size(with(density) { w.toDp() }, with(density) { h.toDp() })
                                )
                            }
                            is PageItem.Paragraph -> {
                                val index = item.index
                                val paragraph = paragraphs[index]
                                if (paragraph.isBlank()) return@forEach
                                val format = formatting?.get(index)
                                // Book formatting first, then in-book find
                                // marks on top; the active match gets
                                // inverted emphasis only on the paragraph
                                // that actually holds it.
                                val bionicRanges = remember(paragraph, settings.bionicReading) {
                                    if (settings.bionicReading) BionicReading.ranges(paragraph) else emptyList()
                                }
                                val spoken = ttsManager != null && index == ttsParagraph
                                val ttsSentence = if (spoken) ttsManager!!.currentSentenceInParagraph.collectAsState().value else -1
                                val ttsWord = if (spoken) ttsManager!!.currentWordRange.collectAsState().value else null
                                val sentenceColor = colors.text.copy(alpha = 0.15f)
                                val wordColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)
                                val backgrounds = RangeBackgrounds(drawn = index == dropCapIndex)
                                val annotated = buildAnnotatedString {
                                    append(paragraph)
                                    addBookFormatting(format, noteColor, onFootnoteClick)
                                    if (settings.bionicReading) with(BionicReading) { add(bionicRanges) }
                                    if (index == dropCapIndex) with(DropCap) { add(paragraph, dropCapColor) }
                                    if (spoken) {
                                        sentenceRange(paragraph, ttsSentence)?.let {
                                            with(backgrounds) { add(it.first, it.last + 1, sentenceColor) }
                                        }
                                        ttsWord?.let { w ->
                                            val ws = w.first.coerceIn(0, paragraph.length)
                                            val we = (w.last + 1).coerceIn(ws, paragraph.length)
                                            with(backgrounds) { add(ws, we, wordColor) }
                                        }
                                    }
                                    if (searchQuery.length >= MatchHighlight.MIN_QUERY_LENGTH) {
                                        with(MatchHighlight) {
                                            addSearchSpans(
                                                ranges = MatchHighlight.findOccurrences(paragraph, searchQuery),
                                                activeRange = if (index == activeSearchParagraph) activeSearchRange else null,
                                                textColor = colors.text,
                                                backgroundColor = colors.background,
                                                backgrounds = backgrounds
                                            )
                                        }
                                    }
                                }
                                var textLayout by remember { mutableStateOf<TextLayoutResult?>(null) }
                                Text(
                                    text = annotated,
                                    color = colors.text,
                                    style = textStyle.forBlock(format?.block),
                                    onTextLayout = { textLayout = it },
                                    modifier = Modifier.rangeBackgrounds(textLayout, backgrounds.pending).padding(
                                        start = if (format?.block == BlockStyle.QUOTE) QUOTE_INDENT_DP.dp else 0.dp,
                                        bottom = settings.paragraphSpacing.dp
                                    )
                                )
                            }
                        }
                    }
                }

                // ── Page number indicator at bottom ─────────────
                Text(
                    text = "${pageIndex + 1} / ${pages.size}",
                    color = colors.secondaryText.copy(alpha = 0.5f),
                    fontSize = 11.sp,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 4.dp)
                )
            }
        }
    }
}

// ═══════════════════════════════════════════════════════════════
// Pagination logic
// ═══════════════════════════════════════════════════════════════

/** One thing on a page: a paragraph (by index) or one of the book's pictures. */
internal sealed interface PageItem {
    data class Paragraph(val index: Int) : PageItem
    /** [sizePx] is the (width, height) it is drawn at. */
    data class Picture(val image: ReaderImage, val sizePx: Pair<Float, Float>) : PageItem
}

/**
 * Split a chapter into pages that fit within [maxHeightPx].
 *
 * Greedily fills pages with measured items. A paragraph is never split
 * across pages (this is a deliberate simplification — splitting
 * mid-paragraph requires much more complex layout logic and isn't worth it
 * for novel content where paragraphs are typically short). Pictures are
 * items of their own, placed before (or, at the end, after) the paragraph
 * they belong to; [imageSize] already caps them to the page.
 *
 * If a single paragraph is taller than the page, it gets its own page
 * (will overflow, but better than being invisible).
 */
internal fun paginateParagraphs(
    paragraphs: List<String>,
    measureParagraph: (index: Int, maxWidthPx: Float) -> Float,
    imagesBefore: (Int) -> List<ReaderImage>,
    imagesAfter: (Int) -> List<ReaderImage>,
    imageSize: (ReaderImage) -> Pair<Float, Float>,
    maxHeightPx: Float,
    maxWidthPx: Float,
    paragraphSpacingPx: Float,
    imageSpacingPx: Float
): List<List<PageItem>> {
    if (paragraphs.isEmpty()) return emptyList()

    val pages = mutableListOf<List<PageItem>>()
    var currentPage = mutableListOf<PageItem>()
    var currentHeight = 0f

    fun place(item: PageItem, height: Float) {
        // Check if adding this item would overflow the page
        if (currentPage.isNotEmpty() && currentHeight + height > maxHeightPx) {
            // Save current page and start a new one
            pages.add(currentPage.toList())
            currentPage = mutableListOf()
            currentHeight = 0f
        }
        currentPage.add(item)
        currentHeight += height
    }

    fun placeImages(images: List<ReaderImage>) = images.forEach { image ->
        val size = imageSize(image)
        place(PageItem.Picture(image, size), size.second + imageSpacingPx)
    }

    for (index in paragraphs.indices) {
        placeImages(imagesBefore(index))
        // A paragraph emptied by a text replacement takes no space.
        val height = if (paragraphs[index].isBlank()) 0f else measureParagraph(index, maxWidthPx) + paragraphSpacingPx
        place(PageItem.Paragraph(index), height)
        placeImages(imagesAfter(index))
    }

    // Don't forget the last page
    if (currentPage.isNotEmpty()) {
        pages.add(currentPage.toList())
    }

    return pages
}

/** Top and bottom padding of a page. */
private val PAGE_VERTICAL_PADDING = 16.dp

/** Room kept under the text for the page number. */
private val PAGE_NUMBER_SPACE = 20.dp

/**
 * The paragraph a page stands for when saving the reading position: its
 * first paragraph, or for a page of pictures only, the paragraph after them.
 */
internal fun firstParagraphOf(pages: List<List<PageItem>>, pageIndex: Int): Int? {
    for (page in pageIndex until pages.size) {
        pages[page].firstNotNullOfOrNull { (it as? PageItem.Paragraph)?.index }?.let { return it }
    }
    // Pictures after the last paragraph.
    for (page in pageIndex downTo 0) {
        pages[page].lastOrNull { it is PageItem.Paragraph }?.let { return (it as PageItem.Paragraph).index }
    }
    return null
}

/**
 * Find which page a given paragraph index falls on.
 * Returns 0 if not found (safe default for the pager).
 */
internal fun findPageForParagraph(
    pages: List<List<PageItem>>,
    targetParagraphIndex: Int
): Int {
    for ((pageIndex, page) in pages.withIndex()) {
        if (page.any { it is PageItem.Paragraph && it.index >= targetParagraphIndex }) {
            return pageIndex
        }
    }
    return 0
}


/**
 * Vertical drags along the left edge (brightness) and the right edge (font
 * size). Only vertical movement is taken, in the initial pass so the list or
 * pager underneath does not also react; a mostly horizontal start is left to
 * them, so page swipes and chapter swipes still work.
 */
internal fun Modifier.readerEdgeGestures(
    leftBrightness: Boolean,
    rightFontSize: Boolean,
    enabled: Boolean,
    activity: android.app.Activity?,
    fontSize: Int,
    onFontSizeCommit: (Int) -> Unit,
    onFeedback: (String?) -> Unit,
    /** System back-gesture strips in px; touches inside them are left to the system. */
    gestureInsetLeft: Int = 0,
    gestureInsetRight: Int = 0
): Modifier = pointerInput(leftBrightness, rightFontSize, enabled, activity, fontSize, gestureInsetLeft, gestureInsetRight) {
    val edgePx = 28.dp.toPx()
    val stepPx = 24.dp.toPx()
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        if (!enabled) return@awaitEachGesture
        // The zone covers the system gesture strip plus the usual edge width on each side, so a
        // drag that starts right at the screen edge still counts.
        val zone = if (down.position.x <= gestureInsetLeft + edgePx) Edge.LEFT
        else if (down.position.x >= size.width - gestureInsetRight - edgePx) Edge.RIGHT
        else return@awaitEachGesture
        if (zone == Edge.LEFT && (!leftBrightness || activity == null)) return@awaitEachGesture
        if (zone == Edge.RIGHT && !rightFontSize) return@awaitEachGesture
        var level = activity?.window?.attributes?.screenBrightness ?: 0.5f
        if (level < 0f) level = 0.5f  // -1 = "system" sentinel
        var total = Offset.Zero
        var fontDrag = 0f
        var newSize = fontSize
        var engaged = false
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val change = event.changes.firstOrNull { it.id == down.id } ?: break
            if (!change.pressed) break
            val delta = change.positionChange()
            total += delta
            if (!engaged) {
                if (abs(total.x) > viewConfiguration.touchSlop && abs(total.x) > abs(total.y)) break
                if (abs(total.y) > viewConfiguration.touchSlop) engaged = true else continue
            }
            if (zone == Edge.LEFT) {
                level = (level - delta.y / size.height).coerceIn(0.02f, 1f)
                activity?.let {
                    val lp = it.window.attributes
                    lp.screenBrightness = level
                    it.window.attributes = lp
                }
                onFeedback("Brightness ${(level * 100).toInt()} %")
            } else {
                fontDrag += delta.y
                newSize = (fontSize + fontStep(fontDrag, stepPx)).coerceIn(12, 32)
                onFeedback("Font $newSize")
            }
            change.consume()
        }
        if (engaged) {
            if (zone == Edge.RIGHT && newSize != fontSize) onFontSizeCommit(newSize)
            onFeedback(null)
        }
    }
}
