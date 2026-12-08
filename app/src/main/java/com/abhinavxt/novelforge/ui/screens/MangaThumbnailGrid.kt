package com.abhinavxt.novelforge.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.abhinavxt.novelforge.data.manga.MangaPageRef
import com.abhinavxt.novelforge.data.manga.SliceRange

/** One cell of the thumbnail grid. [ready] false means the page is not on disk yet: show its number only. */
internal data class ThumbCell(val flatIndex: Int, val number: Int, val ready: Boolean, val current: Boolean)

/** Cells for the flat page indices in [range] (a chapter). [number] is chapter-local and 1-based. */
internal fun thumbnailCells(range: IntRange, currentIndex: Int, isPlaceholder: (Int) -> Boolean): List<ThumbCell> =
    range.map { ThumbCell(it, it - range.first + 1, !isPlaceholder(it), it == currentIndex) }

private const val THUMB_WIDTH_PX = 240
private const val THUMB_HEIGHT_PX = 360

/**
 * Thumbnails of the chapter on screen. Only pages already on disk are decoded (at a small size); the rest show
 * their number, so opening the grid never starts a download. Tapping a page calls [onPick] with its flat index.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MangaThumbnailGrid(
    novelId: String,
    pages: List<MangaPageRef>,
    range: IntRange,
    currentIndex: Int,
    isPlaceholder: (Int) -> Boolean,
    onPick: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    // Not remembered: [isPlaceholder] follows the reader state, so cells fill in as pages finish loading while open.
    val cells = thumbnailCells(range, currentIndex, isPlaceholder)
    val gridState: LazyGridState = rememberLazyGridState()
    LaunchedEffect(Unit) {
        val at = cells.indexOfFirst { it.current }
        if (at > 0) gridState.scrollToItem(at)
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        LazyVerticalGrid(
            columns = GridCells.Adaptive(96.dp),
            state = gridState,
            contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp),
            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)
        ) {
            items(cells, key = { it.flatIndex }) { cell ->
                val border = if (cell.current) BorderStroke(3.dp, MaterialTheme.colorScheme.primary) else null
                Box(
                    Modifier.fillMaxWidth().aspectRatio(2f / 3f)
                        .clip(MaterialTheme.shapes.small)
                        .then(if (border != null) Modifier.border(border, MaterialTheme.shapes.small) else Modifier)
                        .clickable { onPick(cell.flatIndex); onDismiss() }
                        .semantics {
                            contentDescription = "Page ${cell.number}" + if (cell.current) ", current page" else ""
                            selected = cell.current
                        },
                    contentAlignment = Alignment.Center
                ) {
                    val ref = pages[cell.flatIndex]
                    if (cell.ready) {
                        AsyncImage(
                            model = pageRequest(context, novelId, ref, SliceRange(0, ref.height), THUMB_WIDTH_PX, THUMB_HEIGHT_PX),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxWidth().aspectRatio(2f / 3f)
                        )
                    } else {
                        Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f), contentAlignment = Alignment.Center) {
                            Text(cell.number.toString(), style = MaterialTheme.typography.titleMedium)
                        }
                    }
                    if (cell.ready) {
                        Text(
                            cell.number.toString(),
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.align(Alignment.BottomCenter).padding(2.dp)
                        )
                    }
                }
            }
        }
    }
}
