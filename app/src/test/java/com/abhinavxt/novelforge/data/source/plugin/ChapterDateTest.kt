package com.abhinavxt.novelforge.data.source.plugin

import android.app.Application
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ChapterDateTest {

    private val may2024 = 1_714_694_400_000L // 2024-05-03T00:00:00Z
    private val now = 1_800_000_000_000L

    private fun parse(raw: Any?) = parseChapterDate(raw, now)

    @Test
    fun `numbers are milliseconds, small numbers are seconds`() {
        assertEquals(may2024, parse(may2024.toDouble()))
        assertEquals(may2024, parse(may2024 / 1000))
        assertEquals(may2024, parse((may2024 / 1000).toDouble()))
    }

    @Test
    fun `numeric strings behave like numbers`() {
        assertEquals(may2024, parse(" ${may2024} "))
        assertEquals(may2024, parse("${may2024 / 1000}"))
    }

    @Test
    fun `iso strings`() {
        assertEquals(may2024, parse("2024-05-03"))
        assertEquals(may2024, parse("2024-05-03T00:00:00Z"))
        assertEquals(may2024, parse("2024-05-03T00:00"))
        assertEquals(may2024, parse("2024-05-03T00:00:00"))
        assertEquals(may2024 + 123, parse("2024-05-03T00:00:00.123Z"))
        assertEquals(may2024, parse("2024-05-03T02:00:00+02:00"))
        assertEquals(may2024, parse("2024-05-02T19:00:00-05:00"))
    }

    @Test
    fun `garbage is ignored`() {
        assertNull(parse(null))
        assertNull(parse(""))
        assertNull(parse("2 days ago"))
        assertNull(parse("May 3, 2024"))
        assertNull(parse(true))
        assertNull(parse(Double.NaN))
        assertNull(parse(-5.0))
        assertNull(parse(mapOf("a" to 1)))
    }

    @Test
    fun `future and pre-1990 dates are dropped`() {
        assertNull(parse("1980-01-01"))
        assertNull(parse(315_532_800_000.0))
        assertNull(parse(now + 2 * 86_400_000L))
        assertEquals(now + 1000, parse(now + 1000))
    }

    @Test
    fun `chapter numbers`() {
        assertEquals(12.5, parseChapterNumber("12.5")!!, 0.0)
        assertEquals(12.0, parseChapterNumber(" 12 ")!!, 0.0)
        assertEquals(3.0, parseChapterNumber(3)!!, 0.0)
        assertNull(parseChapterNumber(-1.0))
        assertNull(parseChapterNumber(Double.POSITIVE_INFINITY))
        assertNull(parseChapterNumber("Chapter 3"))
        assertNull(parseChapterNumber(null))
    }

    private fun source(type: String?, chapters: String): JsPluginSource {
        val script = """
            module.exports = {
              id: "m", name: "M", version: "1", site: "https://x.test", api: 3,
              ${if (type != null) "contentType: \"$type\"," else ""}
              popularNovels: function () { return []; },
              searchNovels: function () { return []; },
              parseNovel: function () { return { name: "T", chapters: $chapters }; },
              parseChapter: function (url) { return ""; }
            };
        """.trimIndent()
        val file = File.createTempFile("plugin", ".js").apply { writeText(script); deleteOnExit() }
        val installed = InstalledPlugin("m", "M", "1", "https://x.test", "en", null, null)
        return JsPluginSource(installed, file, { PluginResponse(200, it.url, "", emptyMap()) })
    }

    private fun chapters(type: String?, js: String) =
        runBlocking { source(type, js).getNovelDetails("u") }!!.chapters

    private fun list(vararg numbers: String) = numbers.withIndex().joinToString(prefix = "[", postfix = "]") { (i, n) ->
        "{ name: 'c$i', url: 'https://x.test/$i', number: $n }"
    }

    @Test
    fun `fractional chapter switches the list to positions and keeps declared numbers`() {
        val c = chapters("novel", list("1", "1.5", "2"))
        assertEquals(listOf(1, 2, 3), c.map { it.number })
        assertEquals(listOf(1.0, 1.5, 2.0), c.map { it.chapterNumber })
    }

    @Test
    fun `distinct integer numbers keep gaps`() {
        val c = chapters("novel", list("0", "5", "423"))
        assertEquals(listOf(0, 5, 423), c.map { it.number })
        assertEquals(listOf(0.0, 5.0, 423.0), c.map { it.chapterNumber })
    }

    @Test
    fun `numeric string numbers are accepted`() {
        val c = chapters("novel", list("'12'", "' 13.0 '"))
        assertEquals(listOf(12, 13), c.map { it.number })
        assertEquals(listOf(12.0, 13.0), c.map { it.chapterNumber })
    }

    @Test
    fun `missing numbers fall back to position unless that collides`() {
        val ok = chapters("novel", "[{ name: 'a', url: 'https://x.test/a', number: 10 }, { name: 'b', url: 'https://x.test/b' }]")
        assertEquals(listOf(10, 2), ok.map { it.number })
        assertNull(ok[1].chapterNumber)
        val clash = chapters("novel", "[{ name: 'a', url: 'https://x.test/a', number: 2 }, { name: 'b', url: 'https://x.test/b' }]")
        assertEquals(listOf(1, 2), clash.map { it.number })
    }

    @Test
    fun `manga stays positional but keeps the decimal number`() {
        val c = chapters("manga", list("10", "10.5", "11"))
        assertEquals(listOf(1, 2, 3), c.map { it.number })
        assertEquals(listOf(10.0, 10.5, 11.0), c.map { it.chapterNumber })
    }

    @Test
    fun `dates from a Date object, a string and a number reach the chapter`() {
        val c = chapters(
            "novel",
            """[
              { name: 'a', url: 'https://x.test/a', date: new Date(1714694400000) },
              { name: 'b', url: 'https://x.test/b', date: '2024-05-03' },
              { name: 'c', url: 'https://x.test/c', date: 1714694400 },
              { name: 'd', url: 'https://x.test/d', date: '3 days ago' },
              { name: 'e', url: 'https://x.test/e', date: new Date(NaN) }
            ]"""
        )
        assertEquals(listOf(may2024, may2024, may2024, null, null), c.map { it.uploadDate })
    }
}
