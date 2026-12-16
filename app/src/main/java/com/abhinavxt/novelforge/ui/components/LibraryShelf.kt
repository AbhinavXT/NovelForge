package com.abhinavxt.novelforge.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.abhinavxt.novelforge.data.model.Novel
import com.abhinavxt.novelforge.util.CoverAccent
import com.abhinavxt.novelforge.util.CoverPalette

/** Pure helpers for spine looks; all derived from stable inputs so spines never jump around. */
object ShelfSpine {
    private const val MIN_W = 30
    private const val MAX_W = 46

    fun hash(key: String): Int = key.hashCode() and 0x7FFFFFFF

    /** Width in dp: thicker for longer books, nudged by the hash. */
    fun widthDp(chapters: Int, hash: Int): Int =
        (MIN_W + (chapters.coerceIn(0, 400) / 40) + hash % 4).coerceIn(MIN_W, MAX_W)

    /** Height in dp, 150..174. */
    fun heightDp(hash: Int): Int = 150 + (hash / 7) % 25

    /** A muted, stable colour for books with no usable cover colour. */
    fun fallbackColor(title: String): Int {
        val h = (hash(title) % 360).toFloat()
        val c = h / 60f
        val x = 1f - kotlin.math.abs(c % 2f - 1f)
        val (r, g, b) = when (c.toInt()) {
            0 -> Triple(1f, x, 0f); 1 -> Triple(x, 1f, 0f); 2 -> Triple(0f, 1f, x)
            3 -> Triple(0f, x, 1f); 4 -> Triple(x, 0f, 1f); else -> Triple(1f, 0f, x)
        }
        // Blend toward mid grey so the spine is not garish.
        fun ch(v: Float) = ((v * 0.6f + 0.25f) * 255).toInt()
        return (0xFF shl 24) or (ch(r) shl 16) or (ch(g) shl 8) or ch(b)
    }

    /** Black or white, whichever reads better on [spine]. */
    fun textColor(spine: Int): Int =
        if (CoverPalette.luminance(spine) > 0.4) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()

    /** Greedy packing of widths into rows that fit [availableDp] with [gapDp] between spines. */
    fun packRows(widths: List<Int>, availableDp: Int, gapDp: Int): List<IntRange> {
        val rows = mutableListOf<IntRange>()
        var start = 0
        var used = 0
        for (i in widths.indices) {
            val need = widths[i] + if (i > start) gapDp else 0
            if (i > start && used + need > availableDp) {
                rows += start until i
                start = i
                used = widths[i]
            } else used += need
        }
        if (start < widths.size) rows += start until widths.size
        return rows
    }
}

@Composable
fun LibraryShelf(
    novels: List<Novel>,
    selectedIds: Set<String>,
    onClick: (Novel) -> Unit,
    onLongPress: (Novel) -> Unit,
    modifier: Modifier = Modifier
) {
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val gap = 4
        val rows = remember(novels, maxWidth) {
            ShelfSpine.packRows(
                novels.map { ShelfSpine.widthDp(it.chapters.size, ShelfSpine.hash(it.id)) },
                maxWidth.value.toInt(), gap
            )
        }
        LazyColumn(
            contentPadding = PaddingValues(top = 8.dp, bottom = 72.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            items(rows) { range ->
                Column(novels.subList(range.first, range.last + 1), selectedIds, onClick, onLongPress, gap)
            }
        }
    }
}

@Composable
private fun Column(
    books: List<Novel>,
    selectedIds: Set<String>,
    onClick: (Novel) -> Unit,
    onLongPress: (Novel) -> Unit,
    gap: Int
) {
    androidx.compose.foundation.layout.Column {
        Row(
            modifier = Modifier.fillMaxWidth().height(176.dp),
            horizontalArrangement = Arrangement.spacedBy(gap.dp),
            verticalAlignment = Alignment.Bottom
        ) {
            books.forEach { Spine(it, it.id in selectedIds, { onClick(it) }, { onLongPress(it) }) }
        }
        // The plank
        Box(
            Modifier.fillMaxWidth().height(10.dp)
                .background(MaterialTheme.colorScheme.outline.copy(alpha = 0.55f), RoundedCornerShape(2.dp))
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Spine(novel: Novel, selected: Boolean, onClick: () -> Unit, onLongPress: () -> Unit) {
    val context = LocalContext.current
    val h = ShelfSpine.hash(novel.id)
    val fallback = remember(novel.title) { ShelfSpine.fallbackColor(novel.title) }
    var color by remember(novel.coverUrl) {
        mutableStateOf(novel.coverUrl?.let { CoverAccent.cached(it)?.color })
    }
    LaunchedEffect(novel.coverUrl) {
        novel.coverUrl?.let { color = CoverAccent.load(context, it).color }
    }
    val spine = color ?: fallback
    val text = Color(ShelfSpine.textColor(spine))
    Box(
        modifier = Modifier
            .width(ShelfSpine.widthDp(novel.chapters.size, h).dp)
            .height(ShelfSpine.heightDp(h).dp)
            .clip(RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp))
            .background(Color(spine))
            .then(if (selected) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(3.dp)) else Modifier)
            .semantics(mergeDescendants = true) { contentDescription = "${novel.title} by ${novel.author}" }
            .combinedClickable(onClick = onClick, onLongClick = onLongPress),
        contentAlignment = Alignment.Center
    ) {
        // Lay the text out as wide as the spine is tall, then rotate it into place.
        Text(
            text = novel.title,
            color = text,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .layout { measurable, c ->
                    val p = measurable.measure(Constraints(maxWidth = (c.maxHeight - 16.dp.roundToPx()).coerceAtLeast(0)))
                    layout(p.height, p.width) { p.place(-(p.width - p.height) / 2, (p.width - p.height) / 2) }
                }
                .rotate(90f)
        )
    }
}
