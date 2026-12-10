package com.abhinavxt.novelforge.data.recs

import com.abhinavxt.novelforge.data.database.RecImpressionEntity
import com.abhinavxt.novelforge.data.normalizeTitle
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/** One library entry (a novels row; a merged entry lists every member's source in [sourceIds]). */
data class RecBook(
    val id: String,
    val sourceIds: List<String>,
    val title: String,
    val author: String,
    /** NOVEL | MANGA */
    val contentType: String,
    /** READING | PLAN_TO_READ | ON_HOLD | COMPLETED | DROPPED, or null. */
    val readingStatus: String?,
    val hasProgress: Boolean,
    val currentChapter: Int,
    val totalChapters: Int,
    val lastReadAt: Long,
    val genres: List<String>,
    /** In a hidden category: never a seed, never contributes to the profile. */
    val hidden: Boolean = false,
    /** The reader liked it: weight at least 2.0 (even if dropped) and preferred as a seed. */
    val liked: Boolean = false,
    /** Star rating 1..5, 0 = unrated: 4-5 raise the weight, 1-2 count as dropped. */
    val rating: Int = 0
)

/** A merge member (merge_members row): its id and title still count as "already owned". */
data class RecMember(val memberId: String, val title: String, val contentType: String)

data class RecSource(val id: String, val name: String, val language: String? = null, val nsfw: Boolean = false)

/** One list (source x call kind) that returned a candidate. [seedId] is the library book id for RELATED. */
data class RecHit(val kind: String, val label: String, val seedId: String? = null)

data class RecCandidate(
    val id: String,
    val sourceId: String,
    val title: String,
    val author: String,
    val contentType: String,
    val coverUrl: String?,
    val description: String,
    val genres: List<String>,
    val hits: List<RecHit>
)

data class RecSeed(val book: RecBook, val weight: Double)

class RecProfile(
    val tagScore: Map<String, Double>,
    val authorScore: Map<String, Double>,
    val sourceScore: Map<String, Double>,
    val languages: Set<String>,
    /** Top 5 positive books by weight. */
    val seeds: List<RecSeed>
)

data class Rec(
    val candidate: RecCandidate,
    val score: Double,
    val rank: Int,
    /** LIKED | RELATED | AUTHOR | TAG | POPULAR | LATEST */
    val reasonKind: String,
    val reasonLabel: String,
    val reasonNovelId: String?
)

data class RecInput(
    val books: List<RecBook>,
    val members: List<RecMember>,
    /** Keys from [Recommender.dismissalKey] (rec_dismissals.key). */
    val dismissedKeys: Set<String>,
    val candidates: List<RecCandidate>,
    val sources: Map<String, RecSource>,
    val adultSources: Boolean,
    val now: Long,
    /** rec_impressions by key; only those within [Recommender.IMPRESSION_TTL_MS] of [now] count. */
    val impressions: Map<String, RecImpression> = emptyMap(),
    /** Recommender genre keys the user never wants to see ([Recommender.genreKey]). */
    val blockedGenres: Set<String> = emptySet(),
    /** Language codes ([Recommender.lang]) recommendations may come from; empty = all. Sources of unknown language pass. */
    val allowedLanguages: Set<String> = emptySet()
)

data class RecImpression(val timesShown: Int, val lastShownAt: Long)

/** Pure ranking for the Recommended section (design: docs/state/M18_RECS.md, sections 1 and 4). */
object Recommender {
    const val PER_TYPE = 20
    private const val DAY_MS = 86_400_000.0
    const val IMPRESSION_TTL_MS = 21 * 86_400_000L
    private val IGNORED_AUTHORS = setOf("unknown", "various", "anonymous")
    private val ALIASES = mapOf(
        "sci fi" to "science fiction", "scifi" to "science fiction",
        "sliceoflife" to "slice of life", "rom com" to "romantic comedy", "romcom" to "romantic comedy"
    )
    private val PRIORITY = listOf("RELATED", "AUTHOR", "TAG", "POPULAR", "LATEST")
    private val NOT_ABANDONED = setOf("COMPLETED", "ON_HOLD", "PLAN_TO_READ")
    private val PUNCT = Regex("[^\\p{L}\\p{N}\\s]")
    private val SPACES = Regex("\\s+")

    fun dismissalKey(contentType: String, title: String) = "$contentType|${normalizeTitle(title)}"

    /** The row to store when a card of batch [batchAt] is shown, or null when it was already counted for that batch. */
    fun countImpression(old: RecImpressionEntity?, key: String, batchAt: Long, now: Long): RecImpressionEntity? {
        if (old != null && old.batchAt == batchAt) return null
        val times = if (old == null || now - old.lastShownAt > IMPRESSION_TTL_MS) 1 else old.timesShown + 1
        return RecImpressionEntity(key, batchAt, times, now)
    }

    fun genreKey(g: String): String {
        val k = g.lowercase().replace("&", " and ").replace(PUNCT, " ").replace(SPACES, " ").trim()
        return ALIASES[k] ?: k
    }

    private fun authorKey(a: String): String {
        val k = normalizeTitle(a)
        return if (k in IGNORED_AUTHORS) "" else k
    }

    fun lang(l: String) = l.lowercase().substringBefore('-').substringBefore('_')

    private fun fraction(b: RecBook) =
        if (b.totalChapters <= 0) 0.0 else (b.currentChapter.toDouble() / b.totalChapters).coerceIn(0.0, 1.0)

    /** Implicit drop: stale, barely started, plenty left, and not an explicit keeper. */
    fun isAbandoned(b: RecBook, now: Long): Boolean =
        b.hasProgress && b.readingStatus !in NOT_ABANDONED &&
            (now - b.lastReadAt) / DAY_MS > 60 && fraction(b) < 0.3 &&
            b.totalChapters - b.currentChapter >= 5

    /** Section 1 weight table, first match wins. */
    fun bookWeight(b: RecBook, now: Long): Double =
        when {
            b.liked || b.rating == 5 -> max(2.0, baseWeight(b, now))
            b.rating == 4 -> max(1.5, baseWeight(b, now))
            b.rating in 1..2 -> -1.0
            else -> baseWeight(b, now)
        }

    private fun baseWeight(b: RecBook, now: Long): Double {
        val f = fraction(b)
        return when {
            b.readingStatus == "DROPPED" -> -1.0
            isAbandoned(b, now) -> -0.5
            b.readingStatus == "COMPLETED" || f >= 0.9 -> 1.0
            b.hasProgress -> {
                val days = max(0.0, (now - b.lastReadAt) / DAY_MS)
                (0.3 + 0.7 * f) * max(0.25, 0.5.pow(days / 90))
            }
            b.readingStatus == "ON_HOLD" -> 0.2
            else -> 0.1
        }
    }

    private fun usable(b: RecBook, i: RecInput) =
        !b.hidden && (i.adultSources || b.sourceIds.none { i.sources[it]?.nsfw == true })

    /** Per content type; a type with no positive book is absent (cold start). */
    fun profiles(i: RecInput): Map<String, RecProfile> =
        i.books.filter { usable(it, i) }.groupBy { it.contentType }.mapNotNull { (type, books) ->
            val weighted = books.map { it to bookWeight(it, i.now) }
            val positive = weighted.filter { it.second > 0 }
            if (positive.isEmpty()) return@mapNotNull null
            val tags = HashMap<String, Double>()
            val authors = HashMap<String, Double>()
            val sources = HashMap<String, Double>()
            for ((b, w) in weighted) {
                b.genres.map(::genreKey).filter { it.isNotEmpty() }.distinct().forEach { tags.merge(it, w, Double::plus) }
                authorKey(b.author).takeIf { it.isNotEmpty() }?.let { authors.merge(it, w, Double::plus) }
                if (w > 0) b.sourceIds.distinct().forEach { sources.merge(it, w, Double::plus) }
            }
            val langs = positive.flatMap { (b, _) -> b.sourceIds.mapNotNull { i.sources[it]?.language } }
                .map(::lang).toSet()
            val seeds = positive.sortedWith(compareByDescending<Pair<RecBook, Double>> { it.first.liked }.thenByDescending { it.second }).take(5).map { RecSeed(it.first, it.second) }
            type to RecProfile(tags, authors, sources, langs, seeds)
        }.toMap()

    /** Ranked recommendations per content type (at most [PER_TYPE] each), best first. */
    /** Adult-source, blocked-genre and allowed-language rules; shared with the cached "More like this" read. */
    fun passesFilters(c: RecCandidate, i: RecInput): Boolean =
        (i.adultSources || i.sources[c.sourceId]?.nsfw != true) &&
            (i.blockedGenres.isEmpty() || c.genres.none { genreKey(it) in i.blockedGenres }) &&
            (i.allowedLanguages.isEmpty() || i.sources[c.sourceId]?.language?.let { lang(it) in i.allowedLanguages } != false)

    fun rank(i: RecInput, profiles: Map<String, RecProfile> = profiles(i)): Map<String, List<Rec>> {
        val ownedIds = i.books.map { it.id }.toSet() + i.members.map { it.memberId }
        val ownedKeys = (i.books.map { dismissalKey(it.contentType, it.title) } +
            i.members.map { dismissalKey(it.contentType, it.title) }).toSet()
        val eligible = i.candidates.filter { c ->
            val key = dismissalKey(c.contentType, c.title)
            normalizeTitle(c.title).isNotEmpty() && c.id !in ownedIds && key !in ownedKeys &&
                key !in i.dismissedKeys && passesFilters(c, i)
        }
        return profiles.mapValues { (type, p) ->
            val scored = dedupe(eligible.filter { it.contentType == type }, p)
                .mapNotNull { c -> score(c, p, i)?.let { c to it } }
                .sortedByDescending { it.second }
            diversify(scored.map { (c, s) -> toRec(c, s, p, i) })
        }
    }

    /** Same type and title key merge unless both authors are known and differ. */
    private fun dedupe(cands: List<RecCandidate>, p: RecProfile): List<RecCandidate> {
        val clusters = ArrayList<MutableList<RecCandidate>>()
        for (c in cands) {
            val t = normalizeTitle(c.title)
            val a = authorKey(c.author)
            val home = clusters.firstOrNull { cl ->
                normalizeTitle(cl[0].title) == t &&
                    cl.all { o -> authorKey(o.author).let { it.isEmpty() || a.isEmpty() || it == a } }
            }
            if (home != null) home += c else clusters += mutableListOf(c)
        }
        return clusters.map { cl ->
            val best = cl.maxByOrNull { p.sourceScore[it.sourceId] ?: 0.0 }!!
            best.copy(
                author = best.author.ifBlank { cl.firstOrNull { it.author.isNotBlank() }?.author ?: "" },
                genres = cl.flatMap { it.genres }.distinctBy(::genreKey),
                hits = cl.flatMap { it.hits }
            )
        }
    }

    private fun score(c: RecCandidate, p: RecProfile, i: RecInput): Double? {
        val tags = c.genres.map(::genreKey).filter { it.isNotEmpty() }.distinct()
        val maxTag = p.tagScore.values.maxOrNull()?.takeIf { it > 0 } ?: 1.0
        val tagPart = if (tags.isEmpty()) 0.0
        else tags.sumOf { (p.tagScore[it] ?: 0.0) / maxTag } / sqrt(tags.size.toDouble())
        val maxAuthor = p.authorScore.values.maxOrNull()?.takeIf { it > 0 } ?: 1.0
        val a = authorKey(c.author)
        // Negative when the author is mostly in dropped books; the design only states 0..1.
        val authorMatch = if (a.isEmpty()) 0.0 else ((p.authorScore[a] ?: 0.0) / maxAuthor).coerceIn(-1.0, 1.0)
        val seedWeights = p.seeds.associate { it.book.id to it.weight }
        val related = min(3.0, c.hits.filter { it.kind == "RELATED" }.mapNotNull { it.seedId }.distinct()
            .sumOf { seedWeights[it] ?: 0.0 })
        val popular = if (c.hits.any { it.kind == "POPULAR" || it.kind == "LATEST" }) 1.0 else 0.0
        var s = tagPart + 1.5 * authorMatch + 2.0 * related + 0.3 * ln(1.0 + c.hits.size) + 0.2 * popular
        val l = i.sources[c.sourceId]?.language
        if (l != null && p.languages.isNotEmpty() && lang(l) !in p.languages) s *= 0.5
        i.impressions[dismissalKey(c.contentType, c.title)]?.takeIf { i.now - it.lastShownAt <= IMPRESSION_TTL_MS }
            ?.let { s *= max(0.3, 1 - 0.3 * it.timesShown) }
        return s.takeIf { it > 0 }
    }

    /** Strongest hit wins (RELATED by heaviest seed, then AUTHOR, TAG, POPULAR, LATEST); else derive one. */
    private fun toRec(c: RecCandidate, s: Double, p: RecProfile, i: RecInput): Rec {
        val seedWeights = p.seeds.associate { it.book.id to it.weight }
        val hit = c.hits.filter { it.kind in PRIORITY }.minWithOrNull(
            compareBy<RecHit> { PRIORITY.indexOf(it.kind) }.thenByDescending { seedWeights[it.seedId] ?: 0.0 }
        )
        if (hit != null) {
            val liked = hit.kind == "RELATED" && p.seeds.any { it.book.id == hit.seedId && it.book.liked }
            return Rec(c, s, 0, if (liked) "LIKED" else hit.kind, hit.label, hit.seedId)
        }
        val a = authorKey(c.author)
        if (a.isNotEmpty() && (p.authorScore[a] ?: 0.0) > 0) return Rec(c, s, 0, "AUTHOR", c.author, null)
        val tag = c.genres.maxByOrNull { p.tagScore[genreKey(it)] ?: 0.0 }
        if (tag != null && (p.tagScore[genreKey(tag)] ?: 0.0) > 0) return Rec(c, s, 0, "TAG", tag, null)
        return Rec(c, s, 0, "POPULAR", i.sources[c.sourceId]?.name ?: c.sourceId, null)
    }

    /** Greedy caps (3 per reason, 2 per author, 40% per source), then a fill pass that ignores them. */
    private fun diversify(sorted: List<Rec>): List<Rec> {
        val picked = ArrayList<Rec>()
        val seed = HashMap<String, Int>()
        val auth = HashMap<String, Int>()
        val src = HashMap<String, Int>()
        val srcCap = (PER_TYPE * 0.4).toInt()
        fun seedKey(r: Rec) = r.reasonNovelId ?: "${r.reasonKind}:${r.reasonLabel}"
        for (r in sorted) {
            if (picked.size >= PER_TYPE) break
            val a = authorKey(r.candidate.author)
            if ((seed[seedKey(r)] ?: 0) >= 3 || (a.isNotEmpty() && (auth[a] ?: 0) >= 2) ||
                (src[r.candidate.sourceId] ?: 0) >= srcCap) continue
            picked += r
            seed.merge(seedKey(r), 1, Int::plus)
            src.merge(r.candidate.sourceId, 1, Int::plus)
            if (a.isNotEmpty()) auth.merge(a, 1, Int::plus)
        }
        for (r in sorted) {
            if (picked.size >= PER_TYPE) break
            if (r !in picked) picked += r
        }
        // Capped picks first, fill after: the caps hold for as long as the pool allows.
        return picked.mapIndexed { n, r -> r.copy(rank = n) }
    }
}
