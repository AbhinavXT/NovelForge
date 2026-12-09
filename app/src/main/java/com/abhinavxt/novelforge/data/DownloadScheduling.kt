package com.abhinavxt.novelforge.data

import com.abhinavxt.novelforge.data.database.DownloadQueueEntity

/** The source a book belongs to; the same rule the update worker uses (`<source>_<id>`). */
fun sourceKey(novelId: String): String = novelId.substringBefore("_")

/**
 * The row to start next: the first in queue order whose source has nothing in flight, so one source
 * never gets two chapters at once and a busy source does not hold up the others. [queued] must be in
 * queue order and hold only waiting rows.
 */
fun pickNext(queued: List<DownloadQueueEntity>, busySources: Set<String>): DownloadQueueEntity? =
    queued.firstOrNull { sourceKey(it.novelId) !in busySources }

/** How many sources may download at once. */
const val MIN_SOURCES_AT_ONCE = 1
const val MAX_SOURCES_AT_ONCE = 3
