package com.abhinavxt.novelforge.data.recs

import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.ContentType
import com.abhinavxt.novelforge.data.model.Novel
import com.abhinavxt.novelforge.data.model.NovelPreview
import com.abhinavxt.novelforge.data.normalizeTitle
import com.abhinavxt.novelforge.data.server.ServerSource
import com.abhinavxt.novelforge.data.source.BrowseSource
import com.abhinavxt.novelforge.data.source.Source
import com.abhinavxt.novelforge.data.source.SourceManager
import com.abhinavxt.novelforge.data.source.health.HealthStatus
import com.abhinavxt.novelforge.data.source.health.SourceHealthStore
import com.abhinavxt.novelforge.data.source.plugin.JsPluginSource
import com.abhinavxt.novelforge.data.source.plugin.PluginManager
import com.abhinavxt.novelforge.ui.viewmodel.GlobalSearcher
import com.abhinavxt.novelforge.ui.viewmodel.SourceSearchStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicReferenceArray
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/** Counts of the last run, stored as JSON in [RecPrefs.lastRun]. [skipped] = sources that asked for a browser check. */
data class RecLastRun(
    val time: Long,
    val answered: Int,
    val browserCheck: Int,
    val failed: Int,
    val requests: Int,
    val recommended: Int
)

/**
 * One run's candidate collection (design: docs/state/M18_RECS.md section 3). Create one per run:
 * the request budget and the browser-check list live in the instance.
 *
 * Komga/Kavita servers are never candidate sources. Every request goes through [call], which
 * enforces the source filters, the budget (total and per source), 4 at once and the per-call timeout.
 */
class RecFetcher(
    private val sources: List<Source>,
    private val adultSources: Boolean,
    private val isNsfw: (String) -> Boolean,
    private val isUnhealthy: (String) -> Boolean,
    private val urlFor: (String) -> String,
    private val related: suspend (Source, String) -> List<NovelPreview>? = { s, u -> (s as? JsPluginSource)?.related(u) },
    private val typeOf: (Source) -> String = { if ((it as? JsPluginSource)?.isManga == true) ContentType.MANGA else ContentType.NOVEL },
    private val timeoutMs: Long = CALL_TIMEOUT_MS,
    private val runBudgetMs: Long = RUN_BUDGET_MS,
    private val maxCalls: Int = MAX_CALLS,
    private val maxPerSource: Int = MAX_PER_SOURCE,
    concurrency: Int = CONCURRENCY,
    private val now: () -> Long = System::currentTimeMillis
) {
    private val started = now()
    private val gate = Semaphore(concurrency)
    private val locks = HashMap<String, Mutex>()
    private val state = Any()
    private var used = 0
    private var cap = maxCalls
    private val perSource = HashMap<String, Int>()
    private val blocked = HashSet<String>()
    private val answered = HashSet<String>()
    private val failed = HashSet<String>()
    private val candidates = LinkedHashMap<String, RecCandidate>()
    private var onProgress: (suspend (List<RecCandidate>) -> Unit)? = null

    val requests: Int get() = synchronized(state) { used }

    fun stats(recommended: Int, at: Long = now()) = synchronized(state) {
        RecLastRun(at, answered.size, blocked.size, failed.size, used, recommended)
    }

    private fun usable(s: Source) =
        s !is ServerSource && !isUnhealthy(s.id) && (adultSources || !isNsfw(s.id))

    private fun take(id: String): Boolean = synchronized(state) {
        if (id in blocked || used >= cap || (perSource[id] ?: 0) >= maxPerSource) return false
        used++
        perSource.merge(id, 1, Int::plus)
        true
    }

    private fun remainingMs() = (runBudgetMs - (now() - started)).coerceAtLeast(1)

    /** One timed request ([GlobalSearcher] semantics: a timeout frees the slot, a Cloudflare hit blocks the source). */
    private suspend fun <T> call(source: Source, empty: T, reserved: Boolean = false, block: suspend (Source) -> T): T {
        if (!usable(source)) return empty
        val lock = synchronized(locks) { locks.getOrPut(source.id) { Mutex() } }
        return lock.withLock {
            gate.withPermit {
                // A reserved call already holds its ticket (see runType); it only stops if the source got blocked meanwhile.
                if (reserved) { if (synchronized(state) { source.id in blocked }) return@withPermit empty } else if (!take(source.id)) return@withPermit empty
                val out = AtomicReference<T?>(null)
                val r = GlobalSearcher(1, timeoutMs, Dispatchers.IO) { s, _ -> out.set(block(s)); emptyList() }
                    .searchOne(source, "")
                synchronized(state) {
                    when (r.status) {
                        SourceSearchStatus.NeedsBrowserCheck -> blocked += source.id
                        SourceSearchStatus.Empty -> answered += source.id
                        else -> failed += source.id
                    }
                }
                if (r.status == SourceSearchStatus.Empty) out.get() ?: empty else empty
            }
        }
    }

    /** One source answer, kept in its own slot until merged, so the merge order does not depend on which call finished first. */
    private class Piece(val source: Source, val type: String, val list: List<NovelPreview>, val hit: RecHit, val genres: List<String> = emptyList())

    private fun merge(into: MutableMap<String, RecCandidate>, piece: Piece) {
        for (p in piece.list) {
            val old = into[p.id]
            into[p.id] = old?.copy(hits = old.hits + piece.hit, genres = (old.genres + piece.genres).distinct())
                ?: RecCandidate(p.id, piece.source.id, p.title, p.author, piece.type, p.coverUrl, p.description, piece.genres, listOf(piece.hit))
        }
    }

    private fun mergeSlots(into: MutableMap<String, RecCandidate>, slots: List<AtomicReferenceArray<List<Piece>>>) {
        for (phase in slots) for (i in 0 until phase.length()) phase.get(i)?.forEach { merge(into, it) }
    }

    /** Candidates so far: committed types plus this type's finished slots, merged in the fixed phase order. A failing callback never stops the run. */
    private suspend fun emit(slots: List<AtomicReferenceArray<List<Piece>>>) {
        val cb = onProgress ?: return
        val snap = LinkedHashMap(synchronized(candidates) { LinkedHashMap(candidates) }).also { mergeSlots(it, slots) }.values.toList()
        try { cb(snap) } catch (e: CancellationException) { throw e } catch (e: Exception) { }
    }

    private suspend fun <T> par(items: List<T>, f: suspend (T) -> Unit) =
        coroutineScope { items.map { async { f(it) } }.awaitAll() }

    /** Genres for library books that have none yet; at most [BACKFILL_MAX] requests. An empty list means "fetched, none". */
    suspend fun backfillGenres(books: List<RecBook>): Map<String, List<String>> {
        val out = HashMap<String, List<String>>()
        withTimeoutOrNull(remainingMs()) {
            par(books.take(BACKFILL_MAX)) { b ->
                val src = sources.firstOrNull { it.id == b.sourceIds.firstOrNull() } ?: return@par
                val url = urlFor(b.id).takeIf { it.isNotBlank() } ?: return@par
                val n = call<Novel?>(src, null) { it.getNovelDetails(url) }
                if (n != null) synchronized(out) { out[b.id] = n.genres }
            }
        }
        return out
    }

    /** Related, author, tag browse, popular/latest, enrichment, per content type; partial results survive the run limit. */
    suspend fun collect(input: RecInput, profiles: Map<String, RecProfile>, progress: (suspend (List<RecCandidate>) -> Unit)? = null): List<RecCandidate> {
        onProgress = progress
        withTimeoutOrNull(remainingMs()) {
            var left = profiles.size
            for ((type, p) in profiles) {
                // Each type gets an even share of what is left, so the first one cannot starve the second.
                synchronized(state) { cap = minOf(maxCalls, used + (maxCalls - used) / left) }
                left--
                runType(type, p, input)
            }
        }
        return synchronized(candidates) { candidates.values.toList() }
    }

    /**
     * Up to [limit] suggestions for one book: the same related/author/tag gathering as a full run, seeded on [seed] alone,
     * ranked against the whole library in [input] (owned books, blocked genres and languages apply). Nothing is stored.
     */
    suspend fun moreLike(seed: RecBook, input: RecInput, limit: Int = MORE_LIKE, onPartial: (List<Rec>) -> Unit = {}): List<Rec> {
        // A positive weight whatever the library says about it (dropped, hidden, unread).
        val s = seed.copy(readingStatus = "COMPLETED", hidden = false, hasProgress = true, lastReadAt = input.now)
        val profiles = Recommender.profiles(input.copy(books = listOf(s)))
        // Other-source copies of the seed itself, even when the seed is not in the library.
        val skip = input.dismissedKeys + Recommender.dismissalKey(seed.contentType, seed.title)
        fun ranked(found: List<RecCandidate>) =
            Recommender.rank(input.copy(candidates = found.filter { it.id != seed.id }, dismissedKeys = skip), profiles)[seed.contentType].orEmpty().take(limit)
        // Re-ranking per answer is wasted work: at most one partial per PARTIAL_EVERY_MS; the caller gets the final list as the return value.
        val last = AtomicLong(0)
        return ranked(collect(input.copy(books = listOf(s)), profiles) {
            val t = now()
            val prev = last.get()
            if (t - prev >= PARTIAL_EVERY_MS && last.compareAndSet(prev, t)) onPartial(ranked(it))
        })
    }

    private suspend fun runType(type: String, p: RecProfile, input: RecInput) {
        val byId = sources.filter { typeOf(it) == type && usable(it) }.associateBy { it.id }

        // Call tickets (total and per-source budget) are taken here, in the order the sequential run used (related, author,
        // tag, popular), so which calls run never depends on timing. The calls then run concurrently into fixed slots.
        fun ticket(s: Source) = usable(s) && take(s.id)
        val related = p.seeds.mapNotNull { seed ->
            val src = byId[seed.book.sourceIds.firstOrNull()] ?: return@mapNotNull null
            val url = urlFor(seed.book.id).takeIf { it.isNotBlank() } ?: return@mapNotNull null
            if (!ticket(src)) return@mapNotNull null
            suspend { listOf(Piece(src, type, call(src, emptyList(), true) { related(it, url).orEmpty() }, RecHit("RELATED", seed.book.title, seed.book.id))) }
        }

        // Author search only goes to the sources that served that author's own books.
        val authors = p.authorScore.filterValues { it > 0 }.entries.sortedByDescending { it.value }.take(AUTHORS).map { it.key }
        val author = authors.flatMap { key ->
            val own = input.books.filter { it.contentType == type && normalizeTitle(it.author) == key }
            own.flatMap { it.sourceIds }.distinct().mapNotNull { byId[it] }.map { it to own.first().author }
        }.mapNotNull { (src, author) ->
            if (!ticket(src)) return@mapNotNull null
            suspend {
                val key = normalizeTitle(author)
                val list = call(src, emptyList(), true) { it.search(author) }
                    .filter { it.author.isBlank() || normalizeTitle(it.author) == key }
                listOf(Piece(src, type, list, RecHit("AUTHOR", author)))
            }
        }

        val top = p.sourceScore.entries.sortedByDescending { it.value }
            .mapNotNull { byId[it.key] as? BrowseSource }.filter { it.canBrowse }.take(TOP_SOURCES)
        val tags = p.tagScore.filterValues { it > 0 }.entries.sortedByDescending { it.value }.take(TAGS).map { it.key }
        val tag = top.flatMap { s ->
            tags.mapNotNull { t ->
                s.filters.tags.firstOrNull { Recommender.genreKey(it.label) == t || Recommender.genreKey(it.value) == t }?.let { s to it }
            }
        }.mapNotNull { (s, opt) ->
            if (!ticket(s)) return@mapNotNull null
            suspend { listOf(Piece(s, type, call(s, emptyList(), true) { s.browse(1, null, null, opt.value) }, RecHit("TAG", opt.label), listOf(opt.label))) }
        }

        val popular = top.mapNotNull { s ->
            val first = ticket(s)
            val latest = s.filters.orderBys.firstOrNull { LATEST.containsMatchIn(it.label) }
            val second = latest != null && ticket(s)
            if (!first && !second) return@mapNotNull null
            suspend {
                val out = mutableListOf<Piece>()
                if (first) out.add(Piece(s, type, call(s, emptyList(), true) { s.getPopular(1) }, RecHit("POPULAR", s.name)))
                if (second) out.add(Piece(s, type, call(s, emptyList(), true) { s.browse(1, null, latest!!.value, null) }, RecHit("LATEST", s.name)))
                out
            }
        }

        val phases = listOf(related, author, tag, popular)
        val slots = phases.map { AtomicReferenceArray<List<Piece>>(it.size) }
        try {
            coroutineScope {
                phases.forEachIndexed { pi, units ->
                    units.forEachIndexed { ui, unit ->
                        launch {
                            val r = unit()
                            slots[pi].set(ui, r)
                            if (r.any { it.list.isNotEmpty() }) emit(slots)
                        }
                    }
                }
            }
        } finally {
            // Also on the run limit: finished answers survive.
            synchronized(candidates) { mergeSlots(candidates, slots) }
        }

        val bare = synchronized(candidates) {
            candidates.values.filter { it.contentType == type && it.genres.isEmpty() }
        }.sortedByDescending { it.hits.size }.take(ENRICH_MAX)
        val enrich = bare.mapNotNull { c ->
            val src = byId[c.sourceId] ?: return@mapNotNull null
            val url = urlFor(c.id).takeIf { it.isNotBlank() } ?: return@mapNotNull null
            if (ticket(src)) Triple(c, src, url) else null
        }
        par(enrich) { (c, src, url) ->
            val n = call<Novel?>(src, null, true) { it.getNovelDetails(url) } ?: return@par
            synchronized(candidates) {
                candidates[c.id]?.let {
                    candidates[c.id] = it.copy(
                        genres = n.genres, author = it.author.ifBlank { n.author }, description = it.description.ifBlank { n.description }
                    )
                }
            }
        }
    }

    companion object {
        const val MAX_CALLS = 60
        const val MAX_PER_SOURCE = 8
        const val CONCURRENCY = 4
        const val CALL_TIMEOUT_MS = 15_000L
        const val RUN_BUDGET_MS = 4 * 60_000L
        const val BACKFILL_MAX = 12
        const val MORE_LIKE = 10
        const val PARTIAL_EVERY_MS = 300L
        private const val AUTHORS = 4
        private const val TOP_SOURCES = 4
        private const val TAGS = 3
        private const val ENRICH_MAX = 12
        private val LATEST = Regex("latest|newest|new release|recent|updated", RegexOption.IGNORE_CASE)
    }
}

private const val INTERACTIVE_TIMEOUT_MS = 8_000L
private const val INTERACTIVE_BUDGET_MS = 30_000L
private const val INTERACTIVE_CONCURRENCY = 8

/** A fetcher over the installed sources with the app's health and adult-source filters. */
fun appRecFetcher(adultSources: Boolean, interactive: Boolean = false): RecFetcher {
    val nsfw = PluginManager.installed.value.filter { it.nsfw }.map { it.sourceId }.toSet()
    return RecFetcher(
        sources = SourceManager.getAllSources(),
        adultSources = adultSources,
        isNsfw = { it in nsfw },
        isUnhealthy = { SourceHealthStore.get(it).status.let { s -> s == HealthStatus.DOWN || s == HealthStatus.CLOUDFLARE } },
        urlFor = SourceManager::constructNovelUrl,
        // Someone is waiting on screen: a slow source is dropped sooner and more requests run at once.
        timeoutMs = if (interactive) INTERACTIVE_TIMEOUT_MS else RecFetcher.CALL_TIMEOUT_MS,
        runBudgetMs = if (interactive) INTERACTIVE_BUDGET_MS else RecFetcher.RUN_BUDGET_MS,
        concurrency = if (interactive) INTERACTIVE_CONCURRENCY else RecFetcher.CONCURRENCY
    )
}

/** The library as the recommender sees it, plus the sources available to this run (no candidates yet). */
suspend fun loadRecInput(db: AppDatabase, adultSources: Boolean, blockedGenres: Set<String> = emptySet(), allowedLanguages: Set<String> = emptySet(), now: Long = System.currentTimeMillis()): RecInput {
    val novels = db.novelDao().getAllNovelsOnce()
    val progress = db.novelDao().getAllProgressOnce().associateBy { it.novelId }
    val hidden = db.categoryDao().observeNovelIdsInHiddenCategories().first().toSet()
    val members = db.mergeDao().getAllMembers()
    val membersOf = members.groupBy { it.entryId }
    val typeOf = novels.associate { it.id to it.contentType }
    val sourceOf = { id: String -> SourceManager.getSourceFromNovelId(id)?.id }
    val plugins = PluginManager.installed.value.associateBy { it.sourceId }
    val books = novels.map { n ->
        val p = progress[n.id]
        RecBook(
            id = n.id,
            sourceIds = (listOfNotNull(sourceOf(n.id)) + membersOf[n.id].orEmpty().mapNotNull { sourceOf(it.memberId) }).distinct(),
            title = n.title, author = n.author, contentType = n.contentType, readingStatus = n.readingStatus,
            hasProgress = p != null, currentChapter = p?.currentChapterNumber ?: 0, totalChapters = n.totalChapters,
            lastReadAt = p?.lastReadAt ?: n.addedToLibraryAt,
            genres = n.genres.orEmpty().split('\n').filter { it.isNotBlank() },
            hidden = n.id in hidden,
            liked = n.liked,
            rating = n.rating
        )
    }
    // Liked outside the library: seeds with the liked weight, and owned for exclusion like library books.
    val likedOutside = db.likedBookDao().getAll().map { l ->
        RecBook(
            id = l.novelId, sourceIds = listOfNotNull(sourceOf(l.novelId) ?: l.sourceId.takeIf { it.isNotBlank() }),
            title = l.title, author = l.author, contentType = l.contentType, readingStatus = null,
            hasProgress = false, currentChapter = 0, totalChapters = 0, lastReadAt = l.likedAt,
            genres = l.genres.orEmpty().split('\n').filter { it.isNotBlank() }, liked = true
        )
    }.filter { l -> books.none { it.id == l.id } }
    return RecInput(
        books = books + likedOutside,
        members = members.map { RecMember(it.memberId, it.title, typeOf[it.entryId] ?: ContentType.NOVEL) },
        dismissedKeys = db.recommendationDao().getDismissals().map { it.key }.toSet(),
        candidates = emptyList(),
        sources = SourceManager.getAllSources().associate {
            it.id to RecSource(it.id, it.name, plugins[it.id]?.lang, plugins[it.id]?.nsfw == true)
        },
        adultSources = adultSources,
        blockedGenres = blockedGenres,
        allowedLanguages = allowedLanguages,
        now = now,
        impressions = db.recommendationDao().getImpressions().associate { it.key to RecImpression(it.timesShown, it.lastShownAt) }
    )
}
