package com.abhinavxt.novelforge.data.recs

import android.content.Context
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.source.SourceManager
import com.abhinavxt.novelforge.data.source.health.SourceHealthStore
import kotlinx.coroutines.CancellationException

/**
 * Cached "More like this" for [novelId], with the user's exclusions (Not interested, owned books, filters) applied,
 * or null when nothing usable is cached or reading failed. No network. [exclude] is the filter applied to a hit.
 */
suspend fun readCachedMoreLike(
    cache: MoreLikeCache,
    novelId: String,
    exclude: suspend (List<RecCandidate>) -> List<RecCandidate>
): List<RecCandidate>? = try {
    cache.read(novelId)?.let { exclude(it) }
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    null
}

/** [readCachedMoreLike] with the app's own exclusions. */
suspend fun readCachedMoreLike(context: Context, cache: MoreLikeCache, novelId: String): List<RecCandidate>? =
    readCachedMoreLike(cache, novelId) {
        val prefs = RecPrefs(context)
        excludeKnown(it, loadRecInput(AppDatabase.getDatabase(context), prefs.adultSources, prefs.blockedGenres, prefs.allowedLanguages), novelId)
    }

/**
 * Fetches "More like this" over the network (the caller decides when: a tap) and caches the result per book.
 * A load already running for the same book and settings is joined. Shared by the book page and the reader's
 * "What next" card. [onPartial] receives results as sources answer.
 */
suspend fun fetchMoreLike(
    context: Context,
    cache: MoreLikeCache,
    novelId: String,
    title: String,
    author: String,
    contentType: String,
    genres: List<String>,
    totalChapters: Int,
    onPartial: (List<RecCandidate>) -> Unit = {}
): List<RecCandidate> {
    val prefs = RecPrefs(context)
    val variant = "${prefs.adultSources}|${prefs.allowedLanguages.sorted()}|${prefs.blockedGenres.sorted()}"
    return MoreLikeLoader(cache).load(novelId, variant, onPartial = onPartial) { partial ->
        SourceHealthStore.load(context)
        val input = loadRecInput(AppDatabase.getDatabase(context), prefs.adultSources, prefs.blockedGenres, prefs.allowedLanguages)
        val seed = input.books.firstOrNull { it.id == novelId } ?: RecBook(
            id = novelId, sourceIds = listOfNotNull(SourceManager.getSourceFromNovelId(novelId)?.id),
            title = title, author = author, contentType = contentType, readingStatus = null,
            hasProgress = false, currentChapter = 0, totalChapters = totalChapters, lastReadAt = input.now,
            genres = genres
        )
        appRecFetcher(prefs.adultSources, interactive = true)
            .moreLike(seed, input, onPartial = { p -> partial(p.map { it.candidate }) }).map { it.candidate }
    }
}

/** The "What next" card shows only after the last chapter of a book that is over; never for an ongoing book. */
fun shouldShowWhatNext(isLastChapter: Boolean, isOver: Boolean): Boolean = isLastChapter && isOver

/** True only when the list is loaded, the chapter is in it ([index] >= 0) and it is the final one. */
fun isLastChapterIndex(listSize: Int, index: Int): Boolean = listSize > 0 && index >= 0 && index == listSize - 1
