package com.abhinavxt.novelforge.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.abhinavxt.novelforge.data.manga.MangaCropCache
import com.abhinavxt.novelforge.data.manga.MangaPageRef
import com.abhinavxt.novelforge.data.manga.PageRegion
import com.abhinavxt.novelforge.data.manga.mangaPageFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

private const val CROP_BEHIND = 3
private const val CROP_AHEAD = 10

/**
 * Crop regions by page file name for the pages around [currentIndex]. A key with a null value means "checked,
 * no crop"; an absent key means not computed yet (draw uncropped). [pageReady] says whether a page file exists
 * (remote pages turn ready over time) and the effect restarts when that changes. Disabled = empty map and no work.
 * A new immutable map is published on each result so callers can key `remember` on it.
 */
@Composable
fun rememberMangaCrops(
    novelId: String,
    pages: List<MangaPageRef>,
    enabled: Boolean,
    currentIndex: Int,
    horizontalOnly: Boolean,
    pageReady: (Int) -> Boolean
): Map<String, PageRegion?> {
    val context = LocalContext.current
    var crops by remember(novelId, enabled, horizontalOnly) { mutableStateOf<Map<String, PageRegion?>>(emptyMap()) }
    if (!enabled) return emptyMap()
    val lo = (currentIndex - CROP_BEHIND).coerceAtLeast(0)
    val hi = (currentIndex + CROP_AHEAD).coerceAtMost(pages.lastIndex)
    val readyKey = (lo..hi).map { pageReady(it) }
    LaunchedEffect(novelId, pages, currentIndex, horizontalOnly, readyKey) {
        val gate = Semaphore(2)
        // Work outward from the current page.
        val order = (lo..hi).sortedBy { kotlin.math.abs(it - currentIndex) }
        val dir = context.filesDir
        coroutineScope {
            for (i in order) {
                val ref = pages.getOrNull(i) ?: continue
                if (!pageReady(i) || crops.containsKey(ref.fileName)) continue
                launchCrop(gate, dir, novelId, ref, horizontalOnly) { region ->
                    crops = crops + (ref.fileName to region)
                }
            }
        }
    }
    return crops
}

private fun kotlinx.coroutines.CoroutineScope.launchCrop(
    gate: Semaphore,
    filesDir: java.io.File,
    novelId: String,
    ref: MangaPageRef,
    horizontalOnly: Boolean,
    publish: (PageRegion?) -> Unit
) {
    async {
        val region = gate.withPermit {
            withContext(Dispatchers.IO) {
                MangaCropCache.cropFor(mangaPageFile(filesDir, novelId, ref.fileName), ref.width, ref.height, horizontalOnly)
            }
        }?.let { PageRegion(it[0], it[1], it[2], it[3]) }
        publish(region)
    }
}
