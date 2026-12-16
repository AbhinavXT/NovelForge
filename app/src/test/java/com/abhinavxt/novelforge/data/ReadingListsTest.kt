package com.abhinavxt.novelforge.data

import com.abhinavxt.novelforge.data.model.NovelPreview
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingListsTest {
    private val list = ReadingList(
        "Weekend reads",
        listOf(
            ReadingListItem("Solo Leveling", "Chugong", "MANGA", "mangadex", "MangaDex", "https://mangadex.org/title/1"),
            ReadingListItem("Lord of the Mysteries", "Cuttlefish", "NOVEL"),
        ),
    )

    @Test fun jsonRoundTrip() {
        assertEquals(list, ReadingLists.parse(ReadingLists.toJson(list)))
    }

    @Test fun textRoundTripKeepsTitlesAuthorsTypesAndUrls() {
        val back = ReadingLists.parse(ReadingLists.toText(list))!!
        assertEquals("Weekend reads", back.name)
        assertEquals(list.items.map { Triple(it.title, it.author, it.type) }, back.items.map { Triple(it.title, it.author, it.type) })
        assertEquals("https://mangadex.org/title/1", back.items[0].url)
    }

    @Test fun exportLeavesSourceOutWhenPrivate() {
        val item = ReadingLists.itemOf("Local Book", "Me", "NOVEL", "local", "Local", "local://x", shareSource = false)
        assertNull(item.url); assertNull(item.sourceId); assertNull(item.sourceName)
        val shared = ReadingLists.itemOf("B", "", "manga", "s", "S", "https://s/b", shareSource = true)
        assertEquals("MANGA", shared.type)
        assertEquals("https://s/b", shared.url)
    }

    @Test fun badInputIsRejectedOrTolerated() {
        assertNull(ReadingLists.parse(""))
        assertNull(ReadingLists.parse("not a list at all"))
        assertNull(ReadingLists.parse("{broken json"))
        assertNull(ReadingLists.parse("""{"format":"other","items":[{"title":"x"}]}"""))
        assertNull(ReadingLists.parse("""{"format":"novelforge-list","items":[]}"""))
        // bare array, wrong types, missing fields, unsafe url, unknown fields
        val p = ReadingLists.parse("""[{"title":"A","extra":1},{"title":5},{"author":"no title"},"junk",
            {"title":"B","type":"comic","url":"javascript:alert(1)","sourceId":"s"}]""")!!
        assertEquals(listOf("A", "B"), p.items.map { it.title })
        assertEquals("MANGA", p.items[1].type)
        assertNull(p.items[1].url)
    }

    @Test fun itemsAreCapped() {
        val many = (1..300).joinToString(",", "[", "]") { """{"title":"Book $it"}""" }
        assertEquals(ReadingLists.MAX_ITEMS, ReadingLists.parse(many)!!.items.size)
    }

    @Test fun urlPlanOnlyWhenUrlBelongsToInstalledSite() {
        val item = list.items[0]
        val site = { id: String -> if (id == "mangadex") "https://mangadex.org" else null }
        assertEquals(ResolutionPlan.ByUrl("mangadex", "https://mangadex.org/title/1"), ReadingLists.planFor(item, site))
        assertEquals(ResolutionPlan.BySearch, ReadingLists.planFor(item) { null })
        assertEquals(ResolutionPlan.BySearch, ReadingLists.planFor(list.items[1]) { "https://x.org" })
    }

    @Test fun urlOnAnotherHostFallsBackToSearch() {
        val evil = list.items[0].copy(url = "https://192.168.1.5/title/1")
        assertEquals(ResolutionPlan.BySearch, ReadingLists.planFor(evil) { "https://mangadex.org" })
        val lookalike = list.items[0].copy(url = "https://evilmangadex.org/x")
        assertEquals(ResolutionPlan.BySearch, ReadingLists.planFor(lookalike) { "https://mangadex.org" })
        val creds = list.items[0].copy(url = "https://mangadex.org@evil.com/x")
        assertEquals(ResolutionPlan.BySearch, ReadingLists.planFor(creds) { "https://mangadex.org" })
    }

    @Test fun httpRefusedUnlessSiteIsHttp() {
        assertTrue(!ReadingLists.urlAllowedForSite("http://mangadex.org/a", "https://mangadex.org"))
        assertTrue(ReadingLists.urlAllowedForSite("http://old.example/a", "http://old.example"))
        assertTrue(!ReadingLists.urlAllowedForSite("ftp://mangadex.org/a", "https://mangadex.org"))
    }

    @Test fun subdomainAndWwwAllowed() {
        assertTrue(ReadingLists.urlAllowedForSite("https://api.mangadex.org/a", "https://mangadex.org"))
        assertTrue(ReadingLists.urlAllowedForSite("https://mangadex.org/a", "https://www.mangadex.org/"))
        assertTrue(!ReadingLists.urlAllowedForSite("https://mangadex.org/a", null))
    }

    @Test fun overlongTextLinesAreCappedBeforeParsing() {
        val line = "- " + "x".repeat(100_000) + " (Novel)"
        // The cut line loses its "(Novel)" tail, so it no longer parses; the point is it is bounded and fast.
        assertNull(ReadingLists.parse("My list\n$line"))
        val ok = ReadingLists.parse("My list\n- " + "y".repeat(400) + " (Novel)")!!
        assertEquals(1, ok.items.size)
        assertTrue(ok.items[0].title.length <= ReadingLists.MAX_FIELD_CHARS)
    }

    @Test fun jsonFieldsAreCapped() {
        val big = "z".repeat(5000)
        val p = ReadingLists.parse("""{"format":"novelforge-list","name":"$big","items":[
            {"title":"$big","author":"$big","sourceId":"$big","sourceName":"$big","url":"https://a.org/$big"}]}""")!!
        assertEquals(ReadingLists.MAX_FIELD_CHARS, p.name.length)
        val i = p.items[0]
        assertEquals(ReadingLists.MAX_FIELD_CHARS, i.title.length)
        assertEquals(ReadingLists.MAX_FIELD_CHARS, i.author.length)
        assertEquals(ReadingLists.MAX_FIELD_CHARS, i.sourceId!!.length)
        assertNull(i.url)
    }

    @Test fun pickMatchTakesFirstSameBook() {
        fun p(id: String, t: String, a: String) = NovelPreview(id, t, a, null, "", "")
        val item = ReadingListItem("Lord of the Mysteries", "Cuttlefish")
        val hit = ReadingLists.pickMatch(item, listOf(p("1", "Lord of Mysteries 2", ""), p("2", "lord of the mysteries (Novel)", "Cuttlefish"), p("3", "Lord of the Mysteries", "")))
        assertEquals("2", hit?.id)
        assertNull(ReadingLists.pickMatch(item, listOf(p("4", "Lord of the Mysteries", "Someone Else"))))
        assertNull(ReadingLists.pickMatch(item, listOf(p("5", "Lord of the Mysteries", "")), candidateType = "MANGA"))
    }

    @Test fun inLibraryMatchesByTitleKeyAndType() {
        val item = ReadingListItem("The Wandering Inn", "pirateaba")
        assertTrue(ReadingLists.inLibrary(item, "Wandering Inn", "", "NOVEL"))
        assertTrue(!ReadingLists.inLibrary(item, "Wandering Inn", "", "MANGA"))
        assertTrue(!ReadingLists.inLibrary(item, "Wandering Inn", "Other", "NOVEL"))
    }
}
