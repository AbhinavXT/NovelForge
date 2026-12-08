package com.abhinavxt.novelforge.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.abhinavxt.novelforge.data.manga.MangaCropCache
import com.abhinavxt.novelforge.data.manga.MangaPageRef
import com.abhinavxt.novelforge.data.manga.PageRegion
import com.abhinavxt.novelforge.data.manga.mangaPageFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

private const val CROP_BEHIND = 3
private const val CROP_AHEAD = 10
private const val CROP_BUCKET = 4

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
    // One gate and one in-flight set for the life of the reader: effect restarts must not stack decodes.
    val gate = remember { Semaphore(2) }
    val inFlight = remember { java.util.concurrent.ConcurrentHashMap.newKeySet<String>() }
    // Decodes run in this scope, not in the effect, so a restart never cancels or orphans them.
    val scope = rememberCoroutineScope()
    // Window moves in steps, so scrolling a page at a time does not restart the work.
    val bucket = currentIndex / CROP_BUCKET
    val lo = (bucket * CROP_BUCKET - CROP_BEHIND).coerceAtLeast(0)
    val hi = (bucket * CROP_BUCKET + CROP_BUCKET - 1 + CROP_AHEAD).coerceAtMost(pages.lastIndex)
    val readyKey = (lo..hi).map { pageReady(it) }
    LaunchedEffect(novelId, pages, bucket, horizontalOnly, readyKey) {
        // Work outward from the current page.
        val order = (lo..hi).sortedBy { kotlin.math.abs(it - currentIndex) }
        val dir = context.filesDir
        for (i in order) {
            val ref = pages.getOrNull(i) ?: continue
            val key = "${ref.fileName}|$horizontalOnly"
            if (!pageReady(i) || crops.containsKey(ref.fileName) || key in inFlight) continue
            inFlight.add(key)
            launchCrop(scope, gate, dir, novelId, ref, horizontalOnly, { inFlight.remove(key) }) { region ->
                crops = crops + (ref.fileName to region)
            }
        }
    }
    return crops
}

private fun launchCrop(
    scope: kotlinx.coroutines.CoroutineScope,
    gate: Semaphore,
    filesDir: java.io.File,
    novelId: String,
    ref: MangaPageRef,
    horizontalOnly: Boolean,
    done: () -> Unit,
    publish: (PageRegion?) -> Unit
) {
    // invokeOnCompletion also fires if the job is cancelled before it starts, so the entry cannot leak.
    scope.launch {
        val region = gate.withPermit {
            withContext(Dispatchers.IO) {
                MangaCropCache.cropFor(mangaPageFile(filesDir, novelId, ref.fileName), ref.width, ref.height, horizontalOnly)
            }
        }?.let { PageRegion(it[0], it[1], it[2], it[3]) }
        publish(region)
    }.invokeOnCompletion { done() }
}
