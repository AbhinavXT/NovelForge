package com.abhinavxt.novelforge.data.importer

import com.abhinavxt.novelforge.data.model.Chapter
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Tiny protobuf encoder, test only. */
private class Enc {
    val out = ByteArrayOutputStream()
    fun varintRaw(v0: Long) {
        var v = v0
        while (true) {
            if (v and 0x7fL.inv() == 0L) { out.write(v.toInt()); return }
            out.write(((v and 0x7f) or 0x80).toInt())
            v = v ushr 7
        }
    }
    fun tag(f: Int, t: Int) = varintRaw(((f shl 3) or t).toLong())
    fun v(f: Int, x: Long) { tag(f, 0); varintRaw(x) }
    fun s(f: Int, x: String) { val b = x.toByteArray(); tag(f, 2); varintRaw(b.size.toLong()); out.write(b) }
    fun m(f: Int, x: Enc) { val b = x.out.toByteArray(); tag(f, 2); varintRaw(b.size.toLong()); out.write(b) }
    fun f32(f: Int, x: Float) { tag(f, 5); val b = x.toRawBits(); for (i in 0 until 4) out.write((b ushr (8 * i)) and 0xff) }
    fun packed(f: Int, xs: List<Long>) { val e = Enc(); xs.forEach { e.varintRaw(it) }; tag(f, 2); val b = e.out.toByteArray(); varintRaw(b.size.toLong()); out.write(b) }
    fun bytes() = out.toByteArray()
}

private fun gzip(b: ByteArray): ByteArray {
    val o = ByteArrayOutputStream()
    GZIPOutputStream(o).use { it.write(b) }
    return o.toByteArray()
}

private fun zip(vararg files: Pair<String, String>): ByteArray {
    val o = ByteArrayOutputStream()
    ZipOutputStream(o).use { z ->
        for ((n, c) in files) { z.putNextEntry(ZipEntry(n)); z.write(c.toByteArray()); z.closeEntry() }
    }
    return o.toByteArray()
}

private fun ch(id: String, n: Int, url: String) = Chapter(id, n, "Chapter $n", url)

class ForeignImportParsingTest {

    // ---- ProtoReader ----
    @Test fun varintTenByteAndNegative() {
        val e = Enc(); e.varintRaw(-1L); e.varintRaw(300)
        val r = ProtoReader(e.bytes())
        assertEquals(-1L, r.varint()); assertEquals(300L, r.varint())
    }

    @Test fun fixed32FloatAndFixed64() {
        val e = Enc(); e.f32(1, 12.5f)
        val r = ProtoReader(e.bytes())
        assertEquals((1 shl 3) or 5, r.nextTag()); assertEquals(12.5f, r.float(), 0f)
        val d = ProtoReader(byteArrayOf(1, 0, 0, 0, 0, 0, 0, 0)); assertEquals(1L, d.fixed64())
    }

    @Test fun packedAndUnpackedRepeated() {
        val into = ArrayList<Long>()
        val e = Enc(); e.packed(17, listOf(1, 2, 300)); e.v(17, 7)
        val r = ProtoReader(e.bytes())
        r.forEachField { _, t -> r.repeatedVarint(t, into) }
        assertEquals(listOf(1L, 2L, 300L, 7L), into)
    }

    @Test fun skipUnknownAndGroupsRejected() {
        val e = Enc(); e.v(1, 5); e.s(2, "x"); e.f32(3, 1f); e.tag(4, 1); e.out.write(ByteArray(8))
        val r = ProtoReader(e.bytes())
        var n = 0
        r.forEachField { _, t -> r.skip(t); n++ }
        assertEquals(4, n)
        val g = ProtoReader(byteArrayOf(((1 shl 3) or 3).toByte()))
        val t = g.nextTag()
        try { g.skip(t and 7); fail() } catch (_: ImportFormatException) {}
    }

    @Test fun truncatedInputThrows() {
        val cases = listOf(byteArrayOf(0x08, 0x80.toByte()), byteArrayOf(0x12, 0x05, 1, 2), byteArrayOf(0x0d, 1, 2),
            ByteArray(11) { 0x80.toByte() }, byteArrayOf(0x00))
        for (c in cases) {
            try {
                val r = ProtoReader(c)
                r.forEachField { _, t -> r.skip(t) }
                fail("expected failure for ${c.toList()}")
            } catch (_: ImportFormatException) {}
        }
    }

    // ---- Mihon ----
    private fun mihonFixture(): ByteArray {
        val root = Enc()
        val c1 = Enc().apply { s(1, "/ch/1"); s(2, "Ch 1"); v(4, 1); f32(9, 1f) }
        val c2 = Enc().apply { s(1, "/ch/2"); s(2, "Ch 2"); v(4, 1); v(5, 1); f32(9, 2f) }
        val c3 = Enc().apply { s(1, "/ch/3"); s(2, "Ch 3"); v(6, 4); f32(9, 3f) }
        val hist = Enc().apply { s(1, "/ch/2"); v(2, 1700000000000L) }
        val fav = Enc().apply {
            v(1, 42); s(2, "/manga/a"); s(3, "Alpha"); s(5, "Au"); s(6, "Desc"); s(9, "http://c/a.jpg"); v(13, 5)
            m(16, c1); m(16, c2); m(16, c3); packed(17, listOf(2)); v(100, 1); m(104, hist); s(7, "Action")
        }
        val notFav = Enc().apply { v(1, 42); s(2, "/manga/b"); s(3, "Beta"); v(100, 0) }
        val implicitFav = Enc().apply { v(1, 42); s(2, "/manga/c"); s(3, "Gamma"); packed(17, listOf(9)) }
        root.m(1, fav); root.m(1, notFav); root.m(1, implicitFav)
        root.m(2, Enc().apply { s(1, "Reading"); v(2, 2) })
        root.m(2, Enc().apply { s(1, "Other"); v(2, 3); v(3, 9) })
        root.m(101, Enc().apply { s(1, "MangaDex"); v(2, 42) })
        root.v(999, 1)
        return gzip(root.bytes())
    }

    @Test fun mihonDecode() {
        val b = parseForeignBackup(mihonFixture())
        assertEquals(ForeignApp.MIHON, b.app)
        assertEquals(2, b.entries.size)
        assertEquals(1, b.skippedNonLibrary)
        assertEquals(listOf("Reading", "Other"), b.categories)
        val a = b.entries[0]
        assertEquals("Alpha", a.title); assertEquals("Au", a.author); assertEquals("MangaDex", a.sourceName)
        assertEquals(listOf("Reading"), a.categories)
        assertEquals(3, a.chapters.size)
        assertTrue(a.chapters[0].read); assertTrue(a.chapters[1].bookmark)
        assertEquals(4, a.chapters[2].lastPage); assertEquals(2f, a.chapters[1].number)
        assertEquals(1700000000000L, a.lastReadAt)
        assertEquals(listOf("Other"), b.entries[1].categories) // matched by id fallback
    }

    @Test fun parseFromFileMatchesBytes() {
        val f = java.io.File.createTempFile("fimp", ".bin")
        try {
            f.writeBytes(mihonFixture())
            assertEquals(parseForeignBackup(mihonFixture()), parseForeignBackup(f))
            f.writeBytes(zip("favourites" to "[]"))
            assertEquals(ForeignApp.KOTATSU, parseForeignBackup(f).app)
            f.writeBytes("nope".toByteArray())
            try { parseForeignBackup(f); fail() } catch (e: ImportFormatException) { assertEquals(NOT_A_BACKUP_MESSAGE, e.message) }
        } finally { f.delete() }
    }

    @Test fun copyCappedStopsAtLimit() {
        val f = java.io.File.createTempFile("fimp", ".bin")
        try {
            copyCapped(ByteArray(100).inputStream(), f, 100)
            assertEquals(100L, f.length())
            try { copyCapped(ByteArray(101).inputStream(), f, 100); fail() } catch (_: ImportFormatException) {}
        } finally { f.delete() }
    }

    @Test fun mihonTruncatedAndGarbage() {
        val good = mihonFixture()
        val raw = java.util.zip.GZIPInputStream(good.inputStream()).readBytes()
        // truncated protobuf inside valid gzip
        try { MihonBackup.parse(gzip(raw.copyOf(raw.size - 1))); fail() } catch (_: ImportFormatException) {}
        // truncated gzip
        try { parseForeignBackup(good.copyOf(good.size / 2)); fail() } catch (_: ImportFormatException) {}
        // random bytes with gzip magic
        try { parseForeignBackup(byteArrayOf(0x1f, 0x8b.toByte(), 1, 2, 3)); fail() } catch (_: ImportFormatException) {}
    }

    // ---- detectFormat ----
    @Test fun detectFormats() {
        assertEquals(ForeignApp.MIHON, detectFormat(gzip(byteArrayOf(1))))
        assertEquals(ForeignApp.KOTATSU, detectFormat(zip("favourites" to "[]")))
        assertEquals(ForeignApp.KOTATSU, detectFormat(zip("index" to "[]", "history" to "[]")))
        assertEquals(ForeignApp.LNREADER, detectFormat(zip("Version.json" to "{}")))
        assertNull(detectFormat(zip("other.txt" to "x")))
        assertNull(detectFormat("hello world".toByteArray()))
        assertNull(detectFormat(ByteArray(0)))
        assertNull(detectFormat("PK\u0003\u0004garbage".toByteArray()))
        try { parseForeignBackup("nope".toByteArray()); fail() } catch (e: ImportFormatException) {
            assertEquals(NOT_A_BACKUP_MESSAGE, e.message)
        }
    }

    // ---- Kotatsu ----
    private fun kotatsuZip() = zip(
        "index" to """[{"version":2}]""",
        "categories" to """[{"category_id":1,"title":"Faves"},{"category_id":2,"title":"Later"}]""",
        "favourites" to """[
          {"manga_id":10,"category_id":1,"created_at":50,"manga":{"title":"Kota","url":"/m/10","public_url":"https://www.mangadex.org/title/10","cover_url":"c.jpg","author":"A","source":"MANGADEX"}},
          {"manga_id":10,"category_id":2,"manga":{"title":"Kota","url":"/m/10","source":"MANGADEX"}},
          {"manga_id":11,"category_id":9,"manga":{"title":"Two","url":"/m/11","source":"OTHER"}}]""",
        "history" to """[{"manga_id":10,"percent":0.5,"updated_at":99},{"manga_id":77,"percent":0.1,"updated_at":1}]"""
    )

    @Test fun kotatsuParse() {
        val b = parseForeignBackup(kotatsuZip())
        assertEquals(ForeignApp.KOTATSU, b.app)
        assertEquals(2, b.entries.size)
        assertEquals(1, b.skippedNonLibrary)
        val e = b.entries[0]
        assertEquals("Kota", e.title); assertEquals("MANGADEX", e.sourceName); assertEquals("mangadex.org", e.sourceHost)
        assertEquals(listOf("Faves", "Later"), e.categories)
        assertEquals(0.5f, e.progressPercent!!, 0f); assertEquals(99L, e.lastReadAt); assertEquals(50L, e.addedAt)
        assertTrue(e.chapters.isEmpty())
        assertTrue(b.entries[1].categories.isEmpty()); assertNull(b.entries[1].progressPercent)
    }

    @Test fun kotatsuMalformed() {
        try { parseForeignBackup(zip("favourites" to "{not json")); fail() } catch (_: ImportFormatException) {}
        // valid json of the wrong shape yields an empty library, no crash
        assertEquals(0, parseForeignBackup(zip("favourites.json" to """{"a":1}""")).entries.size)
        val z = kotatsuZip()
        try { KotatsuBackup.parse(z.copyOf(z.size / 2)); fail() } catch (_: ImportFormatException) {}
    }

    // ---- LNReader ----
    private fun lnZip() = zip(
        "Version.json" to """{"version":"2.0.0"}""",
        "Category.json" to """[{"id":1,"name":"Reading","sort":1,"novelIds":[5]}]""",
        "NovelAndChapters/5.json" to """{"id":5,"path":"/novel/x","pluginId":"royalroad","name":"Novel X","cover":"c","summary":"S","author":"Au","inLibrary":true,
           "chapters":[{"path":"/novel/x/1","name":"One","chapterNumber":"1","unread":false,"bookmark":0,"progress":100},
                       {"path":"/novel/x/2","name":"Two","chapterNumber":2,"unread":true,"bookmark":true,"progress":10}]}""",
        "NovelAndChapters/6.json" to """{"id":6,"path":"/n/6","pluginId":"p","name":"Not lib","inLibrary":false,"chapters":[]}"""
    )

    @Test fun lnReaderParse() {
        val b = parseForeignBackup(lnZip())
        assertEquals(ForeignApp.LNREADER, b.app)
        assertEquals(1, b.entries.size); assertEquals(1, b.skippedNonLibrary)
        val e = b.entries[0]
        assertEquals("royalroad", e.pluginIdHint); assertEquals(listOf("Reading"), e.categories)
        assertEquals(listOf("Reading"), b.categories)
        assertTrue(e.chapters[0].read); assertFalse(e.chapters[0].bookmark)
        assertFalse(e.chapters[1].read); assertTrue(e.chapters[1].bookmark)
        assertEquals(1f, e.chapters[0].number); assertFalse(e.isComic)
    }

    @Test fun lnReaderMalformed() {
        try { parseForeignBackup(zip("Version.json" to "{}", "NovelAndChapters/1.json" to "[[")); fail() } catch (_: ImportFormatException) {}
        val z = lnZip()
        try { LnReaderBackup.parse(z.copyOf(z.size / 2)); fail() } catch (_: ImportFormatException) {}
    }

    @Test fun zipBombIsCapped() {
        try { readZipEntries(zip("a" to "x".repeat(5000)), limit = 1000); fail() } catch (e: ImportFormatException) {
            assertTrue(e.message!!.contains("too large"))
        }
    }

    // ---- SourceMatcher ----
    private val cands = listOf(
        SourceCandidate("royalroad", "Royal Road", "https://www.royalroad.com"),
        SourceCandidate("md", "MangaDex", "https://mangadex.org", listOf("https://md.mirror.net")),
        SourceCandidate("ar", "Asura Scans", "https://asura.example")
    )
    private fun e(name: String? = null, host: String? = null, hint: String? = null, url: String = "/x") = ForeignEntry(
        "T", null, null, null, name, host, hint, url, emptyList(), emptyList(), null, null, null, false
    )

    @Test fun normalizeNames() {
        assertEquals(normalizeSourceName("MANGADEX"), normalizeSourceName("MangaDex"))
        assertEquals("mangadex", normalizeSourceName("Manga Dex (EN)"))
        assertEquals("asurascans", normalizeSourceName("Asura-Scans"))
    }

    @Test fun matchOrder() {
        // plugin id beats host and name
        assertEquals(SourceMatch.Matched("royalroad"), matchSource(e(hint = "royalroad", host = "mangadex.org", name = "MangaDex"), cands))
        // host beats name
        assertEquals(SourceMatch.Matched("md"), matchSource(e(host = "www.mangadex.org", name = "Asura Scans"), cands))
        assertEquals(SourceMatch.Matched("md"), matchSource(e(url = "https://md.mirror.net/t/1"), cands))
        // name
        assertEquals(SourceMatch.Matched("md"), matchSource(e(name = "MANGADEX"), cands))
        assertEquals(SourceMatch.Matched("ar"), matchSource(e(name = "Asura Scans (EN)"), cands))
        // none
        assertTrue(matchSource(e(name = "Nope"), cands) is SourceMatch.Unmatched)
        assertTrue(matchSource(e(), cands) is SourceMatch.Unmatched)
        assertNull(hostOf("/relative/path"))
    }

    @Test fun matchAllKeepsOrder() {
        val b = parseForeignBackup(mihonFixture())
        val r = matchAll(b, cands)
        assertEquals(b.entries, r.map { it.first })
        assertEquals(SourceMatch.Matched("md"), r[0].second)
        assertEquals(2, r.size)
    }

    // ---- importPointer ----
    private val chapters = (1..5).map { ch("c$it", it, "https://s.example/n/ch-$it") }
    private fun fc(n: Int, read: Boolean = false, page: Int? = null, url: String? = "/n/ch-$n", bookmark: Boolean = false) =
        ForeignChapter(url, null, n.toFloat(), read, bookmark, page)
    private fun entry(chs: List<ForeignChapter>, pct: Float? = null) =
        e().copy(chapters = chs, progressPercent = pct)

    @Test fun pointerContiguous() {
        val p = importPointer(entry(listOf(fc(1, true), fc(2, true), fc(3), fc(4))), chapters)!!
        assertEquals("c3", p.chapter.id); assertEquals(0, p.pageIndex); assertFalse(p.completed)
    }

    @Test fun pointerGapsUseHighestRead() {
        val p = importPointer(entry(listOf(fc(1, true), fc(4, true))), chapters)!!
        assertEquals("c5", p.chapter.id)
    }

    @Test fun pointerAllRead() {
        val p = importPointer(entry(listOf(fc(4, true), fc(5, true))), chapters)!!
        assertTrue(p.completed); assertEquals("c5", p.chapter.id)
    }

    @Test fun pointerInProgressPage() {
        val p = importPointer(entry(listOf(fc(1, true), fc(2, false, page = 7))), chapters)!!
        assertEquals("c2", p.chapter.id); assertEquals(7, p.pageIndex); assertFalse(p.completed)
    }

    @Test fun pointerNumberFallbackWhenUrlDiffers() {
        val p = importPointer(entry(listOf(fc(2, true, url = "/totally/other/2"))), chapters)!!
        assertEquals("c3", p.chapter.id)
    }

    @Test fun pointerPercent() {
        assertEquals("c3", importPointer(entry(emptyList(), 0.5f), chapters)!!.chapter.id)
        assertEquals("c1", importPointer(entry(emptyList(), 0f), chapters)!!.chapter.id)
        assertTrue(importPointer(entry(emptyList(), 1f), chapters)!!.completed)
        assertNull(importPointer(entry(emptyList(), null), chapters))
        assertNull(importPointer(entry(emptyList(), 1.5f), chapters))
    }

    @Test fun pointerNoMatchOrNoData() {
        assertNull(importPointer(entry(listOf(fc(1, false), fc(2, false))), chapters))
        assertNull(importPointer(entry(listOf(fc(99, true, url = "/zzz"))), chapters))
        assertNull(importPointer(entry(listOf(fc(1, true))), emptyList()))
    }

    @Test fun bookmarksMapped() {
        val r = importBookmarks(entry(listOf(fc(2, bookmark = true), fc(3), fc(99, bookmark = true, url = "/q"))), chapters)
        assertEquals(listOf("c2"), r.map { it.id })
    }
}
