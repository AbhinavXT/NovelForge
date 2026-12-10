package com.abhinavxt.novelforge.data.recs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecommenderTest {
    private val day = 86_400_000L
    private val now = 1_000 * day

    private fun book(
        id: String = "b", title: String = "T$id", author: String = "", status: String? = null,
        progress: Boolean = false, cur: Int = 0, total: Int = 100, daysAgo: Double = 0.0,
        genres: List<String> = emptyList(), source: String = "lib", type: String = "NOVEL", hidden: Boolean = false, liked: Boolean = false, rating: Int = 0
    ) = RecBook(id, listOf(source), title, author, type, status, progress, cur, total,
        now - (daysAgo * day).toLong(), genres, hidden, liked, rating)

    private fun done(id: String, author: String = "", genres: List<String> = emptyList(), source: String = "lib") =
        book(id, author = author, status = "COMPLETED", genres = genres, source = source)

    private fun cand(
        id: String, title: String = "C$id", author: String = "", source: String = "s1", genres: List<String> = emptyList(),
        hits: List<RecHit> = listOf(RecHit("POPULAR", "x")), type: String = "NOVEL"
    ) = RecCandidate(id, source, title, author, type, null, "", genres, hits)

    private val sources = mapOf(
        "lib" to RecSource("lib", "Lib", "en"), "s1" to RecSource("s1", "S1", "en"),
        "s2" to RecSource("s2", "S2", "en"), "s3" to RecSource("s3", "S3", "en"),
        "s4" to RecSource("s4", "S4", "en"), "s5" to RecSource("s5", "S5", "en"),
        "adult" to RecSource("adult", "Adult", "en", nsfw = true), "fr" to RecSource("fr", "FR", "fr")
    )

    private fun input(
        books: List<RecBook>, cands: List<RecCandidate>, members: List<RecMember> = emptyList(),
        dismissed: Set<String> = emptySet(), adult: Boolean = false
    ) = RecInput(books, members, dismissed, cands, sources, adult, now)

    private fun ranked(i: RecInput) = Recommender.rank(i)["NOVEL"].orEmpty()

    // --- weight table ---

    @Test fun `weight table rows`() {
        val rows = listOf(
            "dropped" to (book(status = "DROPPED", progress = true, cur = 50) to -1.0),
            "dropped without progress" to (book(status = "DROPPED") to -1.0),
            "abandoned" to (book(progress = true, cur = 5, daysAgo = 100.0) to -0.5),
            "completed" to (book(status = "COMPLETED") to 1.0),
            "completed with progress" to (book(status = "COMPLETED", progress = true, cur = 3, daysAgo = 400.0) to 1.0),
            "fraction 0.9" to (book(progress = true, cur = 90, daysAgo = 500.0) to 1.0),
            "reading fresh" to (book(progress = true, cur = 50) to 0.65),
            "reading 90 days" to (book(progress = true, cur = 50, daysAgo = 90.0) to 0.325),
            "recency floor" to (book(progress = true, cur = 50, daysAgo = 2000.0) to 0.65 * 0.25),
            "on hold" to (book(status = "ON_HOLD") to 0.2),
            "on hold stale with progress is not abandoned" to
                (book(status = "ON_HOLD", progress = true, cur = 5, daysAgo = 90.0) to (0.3 + 0.7 * 0.05) * 0.5),
            "plan to read" to (book(status = "PLAN_TO_READ") to 0.1),
            "library, no progress" to (book() to 0.1)
        )
        for ((name, r) in rows) assertEquals(name, r.second, Recommender.bookWeight(r.first, now), 1e-9)
    }

    private fun Double.pow(e: Double) = Math.pow(this, e)

    @Test fun `abandoned boundaries`() {
        fun ab(daysAgo: Double = 100.0, cur: Int = 10, total: Int = 100, status: String? = null) =
            Recommender.isAbandoned(book(progress = true, cur = cur, total = total, daysAgo = daysAgo, status = status), now)
        assertFalse("59 days", ab(daysAgo = 59.0))
        assertTrue("61 days", ab(daysAgo = 61.0))
        assertTrue("fraction 0.29", ab(cur = 29))
        assertFalse("fraction 0.31", ab(cur = 31))
        assertTrue("5 chapters left", ab(cur = 1, total = 6))
        assertFalse("4 chapters left", ab(cur = 1, total = 5))
        assertFalse("caught up, still ongoing", ab(cur = 8, total = 10))
        assertFalse("on hold", ab(status = "ON_HOLD"))
        assertFalse("plan to read", ab(status = "PLAN_TO_READ"))
        assertFalse("completed", ab(status = "COMPLETED"))
        assertFalse("no progress row", Recommender.isAbandoned(book(daysAgo = 100.0), now))
    }

    // --- profile and scoring ---

    @Test fun `no positive book means cold start`() {
        val books = listOf(book("d", status = "DROPPED"))
        assertTrue(Recommender.rank(input(books, listOf(cand("1")))).isEmpty())
    }

    @Test fun `profiles are per content type`() {
        val books = listOf(done("n"), book("m", status = "COMPLETED", type = "MANGA"), book("x", type = "MANGA", status = "DROPPED"))
        val p = Recommender.profiles(input(books, emptyList()))
        assertEquals(setOf("NOVEL", "MANGA"), p.keys)
        val out = Recommender.rank(input(books, listOf(cand("1", type = "MANGA"), cand("2"))))
        assertEquals(listOf("2"), out["NOVEL"]!!.map { it.candidate.id })
        assertEquals(listOf("1"), out["MANGA"]!!.map { it.candidate.id })
    }

    @Test fun `genre keys fold punctuation and aliases`() {
        assertEquals("science fiction", Recommender.genreKey("Sci-Fi"))
        assertEquals("slice of life", Recommender.genreKey("Slice-of-Life"))
        assertEquals("romantic comedy", Recommender.genreKey("Rom-Com"))
        assertEquals("action and adventure", Recommender.genreKey("Action & Adventure"))
    }

    @Test fun `tag from dropped book pushes candidate below a neutral one`() {
        val books = listOf(done("a", genres = listOf("Fantasy")), book("d", status = "DROPPED", genres = listOf("Romance")))
        val hit = listOf(RecHit("RELATED", "Ta", "a"))
        val out = ranked(input(books, listOf(
            cand("neutral", hits = hit), cand("romance", genres = listOf("Romance"), hits = hit)
        )))
        assertEquals(listOf("neutral", "romance"), out.map { it.candidate.id })
        assertTrue(out[0].score > out[1].score)
    }

    @Test fun `tag match and author match raise the score`() {
        val books = listOf(done("a", author = "Ann", genres = listOf("Fantasy")))
        val out = ranked(input(books, listOf(
            cand("plain"), cand("tag", genres = listOf("fantasy")), cand("auth", author = "ann")
        )))
        assertEquals(setOf("tag", "auth", "plain"), out.map { it.candidate.id }.toSet())
        assertTrue(out.indexOfFirst { it.candidate.id == "auth" } < out.indexOfFirst { it.candidate.id == "plain" })
        assertTrue(out.indexOfFirst { it.candidate.id == "tag" } < out.indexOfFirst { it.candidate.id == "plain" })
    }

    @Test fun `score at or below zero is dropped`() {
        val books = listOf(done("a", genres = listOf("Fantasy")), book("d", status = "DROPPED", genres = listOf("Romance")))
        assertTrue(ranked(input(books, listOf(cand("r", genres = listOf("Romance"))))).isEmpty())
    }

    @Test fun `language mismatch halves the score`() {
        val books = listOf(done("a"))
        val out = ranked(input(books, listOf(cand("en", source = "s1"), cand("fr", source = "fr"))))
        assertEquals(out.first { it.candidate.id == "en" }.score / 2, out.first { it.candidate.id == "fr" }.score, 1e-9)
    }

    // --- reasons ---

    @Test fun `reason prefers related to the heaviest seed over author tag popular`() {
        val books = listOf(
            done("a"), book("b", progress = true, cur = 50)
        )
        val hits = listOf(RecHit("POPULAR", "S1"), RecHit("RELATED", "Tb", "b"), RecHit("AUTHOR", "Z"), RecHit("RELATED", "Ta", "a"))
        val r = ranked(input(books, listOf(cand("1", hits = hits)))).single()
        assertEquals("RELATED", r.reasonKind)
        assertEquals("a", r.reasonNovelId)
        assertEquals("Ta", r.reasonLabel)
    }

    @Test fun `reason is liked when the heaviest related seed is liked`() {
        val books = listOf(done("a").copy(liked = true), done("b"))
        val liked = ranked(input(books, listOf(cand("1", hits = listOf(RecHit("RELATED", "Ta", "a")))))).single()
        assertEquals("LIKED", liked.reasonKind)
        assertEquals("a", liked.reasonNovelId)
        assertEquals("Ta", liked.reasonLabel)
        val plain = ranked(input(books, listOf(cand("2", hits = listOf(RecHit("RELATED", "Tb", "b")))))).single()
        assertEquals("RELATED", plain.reasonKind)
    }

    @Test fun `blocked genre removes candidates including alias and case variants`() {
        val books = listOf(done("a"))
        val cands = listOf(
            cand("ok", genres = listOf("Fantasy")), cand("scifi", genres = listOf("Sci-Fi")),
            cand("none"), cand("upper", genres = listOf("Fantasy", "SCIENCE FICTION"))
        )
        val i = RecInput(books, emptyList(), emptySet(), cands, sources, false, now, blockedGenres = setOf("science fiction"))
        assertEquals(setOf("ok", "none"), ranked(i).map { it.candidate.id }.toSet())
    }

    @Test fun `allowed languages keep matching and unknown-language sources only`() {
        val cands = listOf(cand("en", source = "s1"), cand("fr", source = "fr"), cand("unk", source = "nowhere"))
        fun ids(langs: Set<String>) = ranked(RecInput(listOf(done("a")), emptyList(), emptySet(), cands, sources, false, now, allowedLanguages = langs))
            .map { it.candidate.id }.toSet()
        assertEquals(setOf("en", "fr", "unk"), ids(emptySet()))
        assertEquals(setOf("en", "unk"), ids(setOf("en")))
        assertEquals(setOf("fr", "unk"), ids(setOf("fr")))
    }

    @Test fun `reason falls back to author then tag then popular`() {
        val books = listOf(done("a", author = "Ann", genres = listOf("Fantasy")))
        val none = emptyList<RecHit>()
        val out = ranked(input(books, listOf(
            cand("au", author = "Ann", hits = none),
            cand("tg", genres = listOf("Fantasy"), hits = none),
            cand("pp", hits = listOf(RecHit("LATEST", "New on S1")))
        ))).associateBy { it.candidate.id }
        assertEquals("AUTHOR", out["au"]!!.reasonKind)
        assertEquals("TAG", out["tg"]!!.reasonKind)
        assertEquals("LATEST", out["pp"]!!.reasonKind)
    }

    // --- exclusion and dedupe ---

    @Test fun `library ids and titles are excluded`() {
        val books = listOf(done("a"), book("o", title = "Owned Book"))
        val out = ranked(input(books, listOf(
            cand("a"), cand("x", title = "owned book!"), cand("ok")
        )))
        assertEquals(listOf("ok"), out.map { it.candidate.id })
    }

    @Test fun `a book liked outside the library is a liked seed and is never recommended`() {
        val likedOutside = RecBook("lo", listOf("lib"), "Liked Out", "", "NOVEL", null, false, 0, 0, now, emptyList(), liked = true)
        val i = input(listOf(likedOutside), listOf(cand("lo"), cand("x", title = "liked out"), cand("ok")))
        assertEquals(2.0, Recommender.bookWeight(likedOutside, now), 0.0)
        assertEquals(listOf("lo"), Recommender.profiles(i)["NOVEL"]!!.seeds.map { it.book.id })
        assertEquals(listOf("ok"), ranked(i).map { it.candidate.id })
    }

    @Test fun `cross-source duplicate of a merge member is excluded`() {
        val books = listOf(done("a"))
        val members = listOf(RecMember("m1", "The Merged Tale (Novel)", "NOVEL"))
        val out = ranked(input(books, listOf(
            cand("m1", title = "other"), cand("z", title = "Merged Tale", source = "s2"), cand("ok")
        ), members))
        assertEquals(listOf("ok"), out.map { it.candidate.id })
    }

    @Test fun `same title of another content type is not a duplicate`() {
        val books = listOf(done("a"), book("m", title = "Shared", type = "MANGA", status = "COMPLETED"))
        val out = ranked(input(books, listOf(cand("n", title = "Shared"))))
        assertEquals(listOf("n"), out.map { it.candidate.id })
    }

    @Test fun `dismissal made against another source id still hides the title`() {
        val books = listOf(done("a"))
        val key = Recommender.dismissalKey("NOVEL", "Foo Bar")
        val out = ranked(input(books, listOf(
            cand("other-source-id", title = "foo bar", source = "s2"), cand("ok")
        ), dismissed = setOf(key)))
        assertEquals(listOf("ok"), out.map { it.candidate.id })
    }

    @Test fun `hidden category books are never seeds and their titles are not suggested`() {
        val hiddenOnly = listOf(done("h").copy(hidden = true))
        assertTrue(Recommender.rank(input(hiddenOnly, listOf(cand("1")))).isEmpty())
        val books = listOf(done("a"), done("h", genres = listOf("Secret")).copy(hidden = true, title = "Hidden Gem"))
        val i = input(books, listOf(cand("1", title = "Hidden Gem", source = "s2"), cand("2", genres = listOf("Secret"))))
        val out = ranked(i)
        assertEquals(listOf("2"), out.map { it.candidate.id })
        assertNull(Recommender.profiles(i)["NOVEL"]!!.tagScore["secret"])
        assertTrue(Recommender.profiles(i)["NOVEL"]!!.seeds.none { it.book.id == "h" })
    }

    @Test fun `nsfw sources are skipped as seeds and candidates when adult is off`() {
        val adultBook = done("n", source = "adult")
        assertTrue(Recommender.rank(input(listOf(adultBook), listOf(cand("1")))).isEmpty())
        assertEquals(listOf("1"), ranked(input(listOf(adultBook), listOf(cand("1")), adult = true)).map { it.candidate.id })

        val books = listOf(done("a"))
        val cands = listOf(cand("x", source = "adult"), cand("ok"))
        assertEquals(listOf("ok"), ranked(input(books, cands)).map { it.candidate.id })
        assertEquals(setOf("x", "ok"), ranked(input(books, cands, adult = true)).map { it.candidate.id }.toSet())
    }

    @Test fun `nsfw book still blocks its own title when adult is off`() {
        val books = listOf(done("a"), book("n", title = "Naughty", source = "adult"))
        assertTrue(ranked(input(books, listOf(cand("1", title = "Naughty", source = "s2")))).isEmpty())
    }

    @Test fun `duplicate candidates merge to the source you use most and union genres and hits`() {
        val books = listOf(done("a", source = "s2"), done("b", source = "s2"), done("c", source = "s1"))
        val out = ranked(input(books, listOf(
            cand("1", title = "Same", source = "s1", genres = listOf("A"), hits = listOf(RecHit("POPULAR", "S1"))),
            cand("2", title = "same", source = "s2", genres = listOf("B"), hits = listOf(RecHit("TAG", "B")))
        ))).single()
        assertEquals("2", out.candidate.id)
        assertEquals(setOf("A", "B"), out.candidate.genres.toSet())
        assertEquals(2, out.candidate.hits.size)
        assertEquals("TAG", out.reasonKind)
    }

    @Test fun `same title with two different known authors stays two books`() {
        val out = ranked(input(listOf(done("a")), listOf(
            cand("1", title = "Echo", author = "Ann"), cand("2", title = "Echo", author = "Bob", source = "s2"),
            cand("3", title = "Echo", author = "", source = "s3")
        )))
        assertEquals(2, out.size)
    }

    // --- diversity ---

    @Test fun `fifty candidates from one seed fill twenty`() {
        val books = listOf(done("a"))
        val cands = (1..50).map { cand("c$it", hits = listOf(RecHit("RELATED", "Ta", "a")), source = "s${it % 5 + 1}") }
        assertEquals(20, ranked(input(books, cands)).size)
    }

    @Test fun `per seed cap holds while other seeds can fill`() {
        val books = ('a'..'e').map { done("$it") }
        val cands = ('a'..'e').flatMap { s ->
            (1..12).map { n ->
                cand("$s$n", hits = listOf(RecHit("RELATED", "T$s", "$s")), source = "s${n % 5 + 1}")
            }
        }
        val out = ranked(input(books, cands))
        assertEquals(20, out.size)
        val firstPass = out.take(15).groupingBy { it.reasonNovelId }.eachCount()
        assertEquals(5, firstPass.size)
        assertTrue(firstPass.values.all { it <= 3 })
    }

    @Test fun `per author cap holds while others can fill`() {
        val books = listOf(done("a"))
        val zed = (1..5).map { n -> cand("z$n", author = "Zed", hits = List(3) { RecHit("POPULAR", "p$n") }) }
        val others = (1..5).map { cand("o$it", author = "Au$it", hits = listOf(RecHit("POPULAR", "q$it"))) }
        val out = ranked(input(books, zed + others))
        assertEquals(10, out.size)
        assertEquals(2, out.take(7).count { it.candidate.author == "Zed" })
    }

    @Test fun `per source cap is forty percent of the list`() {
        val books = listOf(done("a"))
        val big = (1..30).map { n -> cand("b$n", source = "s1", hits = List(3) { RecHit("POPULAR", "p$n") }) }
        val small = (1..12).map { cand("s$it", source = "s${it % 2 + 2}", hits = listOf(RecHit("POPULAR", "q$it"))) }
        val out = ranked(input(books, big + small))
        assertEquals(20, out.size)
        assertEquals(8, out.count { it.candidate.sourceId == "s1" })
        assertEquals(6, out.count { it.candidate.sourceId == "s2" })
    }

    @Test fun `ranks are sequential and reasons set`() {
        val out = ranked(input(listOf(done("a")), (1..4).map { cand("c$it", source = "s$it") }))
        assertEquals(listOf(0, 1, 2, 3), out.map { it.rank })
        assertNotNull(out.first().reasonLabel)
    }

    @Test fun `liked book outweighs a completed one`() {
        val books = listOf(
            book("l", author = "Ann", genres = listOf("Romance"), liked = true),
            done("c", author = "Bob", genres = listOf("Action"))
        )
        val p = Recommender.profiles(input(books, emptyList()))["NOVEL"]!!
        assertEquals(2.0, Recommender.bookWeight(books[0], now), 1e-9)
        assertTrue(p.tagScore.getValue("romance") > p.tagScore.getValue("action"))
        assertTrue(p.authorScore.getValue("ann") > p.authorScore.getValue("bob"))
    }

    @Test fun `ratings 5 and 4 raise the weight, 1 and 2 count as dropped, 3 and unrated change nothing`() {
        assertEquals(2.0, Recommender.bookWeight(book("a", rating = 5), now), 1e-9)
        assertEquals(1.5, Recommender.bookWeight(book("a", rating = 4), now), 1e-9)
        assertEquals(-1.0, Recommender.bookWeight(book("a", rating = 1), now), 1e-9)
        assertEquals(-1.0, Recommender.bookWeight(book("a", rating = 2), now), 1e-9)
        assertEquals(Recommender.bookWeight(book("a"), now), Recommender.bookWeight(book("a", rating = 3), now), 1e-9)
        // A 4 never lowers a heavier book: a completed one keeps its own weight.
        assertEquals(Recommender.bookWeight(done("c"), now), Recommender.bookWeight(done("c").copy(rating = 3), now), 1e-9)
    }

    @Test fun `liked beats a low rating`() {
        assertEquals(2.0, Recommender.bookWeight(book("a", liked = true, rating = 1), now), 1e-9)
    }

    @Test fun `liked overrides dropped`() {
        assertEquals(2.0, Recommender.bookWeight(book("d", status = "DROPPED", liked = true), now), 1e-9)
        assertEquals(-1.0, Recommender.bookWeight(book("d", status = "DROPPED"), now), 1e-9)
    }

    @Test fun `liked books come first among seeds`() {
        val books = (1..6).map { done("c$it") } + book("l", liked = true)
        val seeds = Recommender.profiles(input(books, emptyList()))["NOVEL"]!!.seeds
        assertEquals("l", seeds.first().book.id)
        assertEquals(5, seeds.size)
    }

    // --- recently shown ---

    private val t0 = now
    private fun shownPair(imp: Map<String, RecImpression>): List<String> {
        val base = input(listOf(book(status = "COMPLETED")), listOf(cand("ca", title = "Alpha"), cand("cb", title = "Beta")))
        return ranked(RecInput(base.books, base.members, base.dismissedKeys, base.candidates, base.sources, base.adultSources, now, imp)).map { it.candidate.id }
    }

    @Test fun `recently shown candidate ranks below an equal one`() {
        val key = Recommender.dismissalKey("NOVEL", "Alpha")
        assertEquals(listOf("ca", "cb"), shownPair(emptyMap()))
        assertEquals(listOf("cb", "ca"), shownPair(mapOf(key to RecImpression(1, t0 - 1000))))
    }

    @Test fun `expired impression is ignored`() {
        val key = Recommender.dismissalKey("NOVEL", "Alpha")
        val old = t0 - Recommender.IMPRESSION_TTL_MS - 1
        assertEquals(listOf("ca", "cb"), shownPair(mapOf(key to RecImpression(5, old))))
    }

    @Test fun `penalty floors at 0_3`() {
        fun scoreOf(times: Int): Double {
            val key = Recommender.dismissalKey("NOVEL", "Alpha")
            val base = input(listOf(book(status = "COMPLETED")), listOf(cand("ca", title = "Alpha")))
            return ranked(RecInput(base.books, base.members, base.dismissedKeys, base.candidates, base.sources, base.adultSources, now,
                mapOf(key to RecImpression(times, t0)))).single().score
        }
        val plain = scoreOf(0)
        assertEquals(plain * 0.7, scoreOf(1), 1e-9)
        assertEquals(plain * 0.3, scoreOf(3), 1e-9)
        assertEquals(plain * 0.3, scoreOf(10), 1e-9)
    }

    @Test fun `impression counting rule`() {
        val k = "NOVEL|alpha"
        val first = Recommender.countImpression(null, k, 10, 100)!!
        assertEquals(1, first.timesShown)
        assertNull(Recommender.countImpression(first, k, 10, 200))
        val second = Recommender.countImpression(first, k, 20, 300)!!
        assertEquals(2, second.timesShown)
        val stale = Recommender.countImpression(second, k, 30, 300 + Recommender.IMPRESSION_TTL_MS + 1)!!
        assertEquals(1, stale.timesShown)
    }
}
