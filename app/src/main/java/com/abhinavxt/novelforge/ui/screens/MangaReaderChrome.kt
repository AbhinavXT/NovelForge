package com.abhinavxt.novelforge.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.abhinavxt.novelforge.data.manga.MangaPageRef
import kotlin.math.abs
import kotlin.math.roundToInt

// ── Pure helpers (unit-tested) ─────────────────────────────────────────

/** Chapter label for the top bar; source titles often carry the number already, so one label only. */
internal fun mangaChapterLabel(title: String?, number: Int): String =
    title?.takeIf { it.isNotBlank() } ?: "Ch. $number"

/** TalkBack description of a page image: "Page 3 of 20, Chapter 5". [page] is 1-based within its chapter. */
internal fun mangaPageDescription(page: Int, pageCount: Int, chapterNumber: Int): String =
    "Page $page of $pageCount, Chapter $chapterNumber"

/** Spoken when the chapter on screen changes. */
internal fun mangaChapterAnnouncement(title: String?, number: Int): String =
    "Now reading ${mangaChapterLabel(title, number)}"

/** Page count per chapter number, for [mangaPageDescription]. */
internal fun pageCountsByChapter(pages: List<MangaPageRef>): Map<Int, Int> =
    pages.groupingBy { it.chapterNumber }.eachCount()

/** Flat page indices of [chapterNumber] in [pages] (empty when absent); pages are ordered by chapter. */
internal fun chapterPageRange(pages: List<MangaPageRef>, chapterNumber: Int): IntRange {
    val first = pages.indexOfFirst { it.chapterNumber == chapterNumber }
    if (first < 0) return IntRange.EMPTY
    return first..pages.indexOfLast { it.chapterNumber == chapterNumber }
}

/** Slider position (0 until count) for a chapter-local page; RTL reverses the slider. */
internal fun sliderValueFor(local: Int, count: Int, rtl: Boolean): Float =
    (if (rtl) count - 1 - local else local).coerceIn(0, (count - 1).coerceAtLeast(0)).toFloat()

/** Inverse of [sliderValueFor]. */
internal fun localPageFor(value: Float, count: Int, rtl: Boolean): Int {
    val v = value.roundToInt().coerceIn(0, (count - 1).coerceAtLeast(0))
    return if (rtl) count - 1 - v else v
}

/** First page of the chapter [delta] chapters away from the one holding [index], or null at the ends. */
internal fun adjacentChapterStart(pages: List<MangaPageRef>, index: Int, delta: Int): Int? {
    val here = pages.getOrNull(index)?.chapterNumber ?: return null
    val numbers = pages.map { it.chapterNumber }.distinct()
    val target = numbers.getOrNull(numbers.indexOf(here) + delta) ?: return null
    return pages.indexOfFirst { it.chapterNumber == target }.takeIf { it >= 0 }
}

/** True once the reader moved a page, or about 1/8 of one (webtoon), from where the bars were shown. */
internal fun scrolledAway(baseIndex: Int, baseOffset: Float, index: Int, offset: Float): Boolean =
    index != baseIndex || abs(offset - baseOffset) >= 0.125f

/** A request for a reader to jump to a flat page index; [nonce] makes repeats distinct. */
internal data class MangaSeek(val index: Int, val nonce: Int)

// ── Composables ────────────────────────────────────────────────────────

/**
 * Top and bottom bars for the manga reader, laid out like the novel reader's (see ReaderChrome.kt) but
 * without the text-only controls. Drawn over the content with the same slide + fade.
 */
@Composable
internal fun BoxScope.MangaReaderChrome(
    visible: Boolean,
    title: String,
    chapterLabel: String?,
    pageCount: Int,
    localPage: Int,
    rtl: Boolean,
    canPrevious: Boolean,
    canNext: Boolean,
    onBack: () -> Unit,
    onChapters: () -> Unit,
    onSeek: (localPage: Int) -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onReadingMode: () -> Unit,
    onFullscreen: () -> Unit,
    onSettings: () -> Unit,
    onThumbnails: (() -> Unit)? = null,
    autoButton: AutoButtonState = AutoButtonState.START,
    onAutoScroll: (() -> Unit)? = null,
    onAutoStop: () -> Unit = {}
) {
    val barColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f)
    val content = MaterialTheme.colorScheme.onSurface
    AnimatedVisibility(
        visible = visible,
        enter = slideInVertically { -it } + fadeIn(),
        exit = slideOutVertically { -it } + fadeOut(),
        modifier = Modifier.align(Alignment.TopCenter)
    ) {
        Column(Modifier.fillMaxWidth().background(barColor).statusBarsPadding()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = content)
            }
            Column(Modifier.weight(1f)) {
                Text(title, color = content, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                if (chapterLabel != null) {
                    Text(
                        chapterLabel, color = content.copy(alpha = 0.7f), maxLines = 1,
                        overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall
                    )
                }
            }
            if (onAutoScroll != null) {
                IconButton(onClick = onAutoScroll) {
                    Icon(
                        if (autoButton == AutoButtonState.STOP) Icons.Filled.Stop else Icons.Filled.PlayArrow,
                        contentDescription = when (autoButton) {
                            AutoButtonState.START -> "Start auto-scroll"
                            AutoButtonState.RESUME -> "Resume auto-scroll"
                            AutoButtonState.STOP -> "Stop auto-scroll"
                        },
                        tint = content
                    )
                }
            }
            IconButton(onClick = onChapters) {
                Icon(Icons.AutoMirrored.Filled.List, contentDescription = "Chapters", tint = content)
            }
        }
        if (autoButton == AutoButtonState.RESUME) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                Text("Auto-scroll paused", color = content.copy(alpha = 0.7f), style = MaterialTheme.typography.labelMedium)
                TextButton(onClick = onAutoStop) { Text("Stop") }
            }
        }
        }
    }
    AnimatedVisibility(
        visible = visible && pageCount > 0,
        enter = slideInVertically { it } + fadeIn(),
        exit = slideOutVertically { it } + fadeOut(),
        modifier = Modifier.align(Alignment.BottomCenter)
    ) {
        Column(Modifier.fillMaxWidth().background(barColor).navigationBarsPadding().padding(horizontal = 4.dp)) {
            // Slider direction is explicit (RTL reverses it), so the system layout direction must not flip it again.
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                var dragging by remember { mutableStateOf<Float?>(null) }
                val value = dragging ?: sliderValueFor(localPage, pageCount, rtl)
                val shown = localPageFor(value, pageCount, rtl) + 1
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onPrevious, enabled = canPrevious) {
                        Icon(Icons.Filled.SkipPrevious, contentDescription = "Previous chapter",
                            tint = if (canPrevious) content else content.copy(alpha = 0.3f))
                    }
                    Text14((if (rtl) pageCount else shown).toString(), content)
                    Slider(
                        value = value,
                        onValueChange = { dragging = it },
                        onValueChangeFinished = { dragging?.let { onSeek(localPageFor(it, pageCount, rtl)) }; dragging = null },
                        valueRange = 0f..(pageCount - 1).coerceAtLeast(1).toFloat(),
                        enabled = pageCount > 1,
                        modifier = Modifier.weight(1f).padding(horizontal = 8.dp)
                            .semantics { contentDescription = "Page $shown of $pageCount" }
                    )
                    Text14((if (rtl) shown else pageCount).toString(), content)
                    IconButton(onClick = onNext, enabled = canNext) {
                        Icon(Icons.Filled.SkipNext, contentDescription = "Next chapter",
                            tint = if (canNext) content else content.copy(alpha = 0.3f))
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                IconButton(onClick = onReadingMode) {
                    Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = "Reading mode", tint = content)
                }
                IconButton(onClick = onFullscreen) {
                    Icon(Icons.Filled.Fullscreen, contentDescription = "Hide bars", tint = content)
                }
                if (onThumbnails != null) {
                    IconButton(onClick = onThumbnails) {
                        Icon(Icons.Filled.GridView, contentDescription = "Page thumbnails", tint = content)
                    }
                }
                IconButton(onClick = onSettings) {
                    Icon(Icons.Default.Settings, contentDescription = "Settings", tint = content)
                }
            }
        }
    }
}

@Composable
private fun Text14(text: String, color: androidx.compose.ui.graphics.Color) =
    Text(text, color = color, style = MaterialTheme.typography.labelMedium, modifier = Modifier.widthIn(min = 28.dp))

/** Small "12 / 60" pill shown while the bars are hidden. */
@Composable
internal fun BoxScope.MangaPagePill(visible: Boolean, text: String) {
    AnimatedVisibility(
        visible = visible, enter = fadeIn(), exit = fadeOut(),
        modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 8.dp)
    ) {
        Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surface.copy(alpha = 0.7f)) {
            Text(text, Modifier.padding(horizontal = 10.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall)
        }
    }
}

/** Hint shown for a few seconds after the bars are hidden with the fullscreen button. */
@Composable
internal fun BoxScope.MangaMenuHint(visible: Boolean) {
    AnimatedVisibility(
        visible = visible, enter = fadeIn(), exit = fadeOut(),
        modifier = Modifier.align(Alignment.Center)
    ) {
        Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f)) {
            Text("Tap the centre for the menu", Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** Pill at the top while auto-scroll waits for the next page and the bars are hidden. */
@Composable
internal fun BoxScope.MangaWaitingPill(visible: Boolean) {
    AnimatedVisibility(
        visible = visible, enter = fadeIn(), exit = fadeOut(),
        modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 8.dp)
    ) {
        Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f)) {
            Text("Waiting for page\u2026", Modifier.padding(horizontal = 12.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium)
        }
    }
}
