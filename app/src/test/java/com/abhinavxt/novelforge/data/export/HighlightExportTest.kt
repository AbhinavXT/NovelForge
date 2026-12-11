package com.abhinavxt.novelforge.data.export

import com.abhinavxt.novelforge.data.database.HighlightEntity
import com.abhinavxt.novelforge.data.database.HighlightWithBook
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class HighlightExportTest {
    private fun hl(ch: Int, p: Int, o: Int, text: String, note: String? = null, color: String = "YELLOW") =
        HighlightEntity(novelId = "n", chapterId = "c$ch", chapterNumber = ch, chapterTitle = "Chapter $ch",
            paragraphIndex = p, startOffset = o, endOffset = o + 1, selectedText = text, note = note, color = color,
            createdAt = 1_700_000_000_000)

    @Test fun ordersByChapterThenOffsetAndGroupsHeadings() {
        val md = HighlightMarkdown.format("B", "A", "s", "2026-01-01",
            listOf(hl(2, 0, 0, "third"), hl(1, 5, 0, "second"), hl(1, 0, 3, "first")))
        assertTrue(md.indexOf("first") < md.indexOf("second") && md.indexOf("second") < md.indexOf("third"))
        assertEquals(1, Regex("## Chapter 1").findAll(md).count())
    }

    @Test fun escapesFrontMatterAndLeadingQuote() {
        val md = HighlightMarkdown.format("Say \"hi\"", "A\\B", "s", "d", listOf(hl(1, 0, 0, "> nested", "# not heading")))
        assertTrue(md.contains("title: \"Say \\\"hi\\\"\""))
        assertTrue(md.contains("author: \"A\\\\B\""))
        assertTrue(md.contains("> \\> nested"))
        assertTrue(md.contains("\\# not heading"))
    }

    @Test fun multiParagraphQuoteAndEmptyNote() {
        val md = HighlightMarkdown.format("B", "A", "s", "d", listOf(hl(1, 0, 0, "one\n\ntwo", note = "  ", color = "PINK")))
        assertTrue(md.contains("> one\n>\n> two\n"))
        assertTrue(md.contains("#highlight/pink"))
        assertTrue(md.contains("> two\n\n#highlight/pink"))
    }

    @Test fun escapesMarkdownLookalikeLines() {
        val md = HighlightMarkdown.format("B", "A", "s", "d",
            listOf(hl(1, 0, 0, "---\n***\n===\n- item\n* star\n+ plus\n1. one\n[[link]]\nplain")))
        for (l in listOf("> \\---", "> \\***", "> \\===", "> \\- item", "> \\* star", "> \\+ plus", "> 1\\. one", "> \\[[link]]", "> plain"))
            assertTrue(l, md.lines().contains(l))
    }

    @Test fun fileNameDotsAndSurrogates() {
        assertEquals("hidden.md", HighlightMarkdown.fileName("..hidden"))
        val name = HighlightMarkdown.fileName("a".repeat(99) + "\uD83D\uDE00")
        assertEquals("a".repeat(99) + ".md", name)
    }

    @Test fun failurePartwayReportsHowManyWereSent() = runBlocking {
        val r = rw(Fake(mutableListOf(200, 500))).send("t", (1..250).map(::item))
        assertEquals("Sent 100 of 250, then: Readwise returned an error (500).", (r as ReadwiseResult.Failed).message)
    }

    @Test fun forbiddenGivesTokenMessage() = runBlocking {
        assertTrue((rw(Fake(mutableListOf(403))).send("t", listOf(item(1))) as ReadwiseResult.Failed).message.contains("token"))
    }

    @Test fun fileNameStripsIllegalChars() {
        assertEquals("a b.md", HighlightMarkdown.fileName("a/b:"))
        assertEquals("Highlights.md", HighlightMarkdown.fileName("///"))
    }

    private fun item(i: Int) = HighlightWithBook(hl(i, 0, 0, "t$i", "n"), "Title", null, "Auth")

    private class Fake(
        val codes: MutableList<Int>,
        val bodies: MutableList<String> = mutableListOf(),
        val urls: MutableList<String> = mutableListOf(),
        val auth: MutableList<String?> = mutableListOf(),
    ) : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val req = chain.request()
            urls += req.url.toString(); auth += req.header("Authorization")
            bodies += req.body?.let { Buffer().also { b -> it.writeTo(b) }.readUtf8() }.orEmpty()
            val code = codes.removeAt(0)
            if (code == -1) throw IOException("down")
            return Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(code).message("m")
                .header("Retry-After", "2").body("".toResponseBody("application/json".toMediaType())).build()
        }
    }

    private fun rw(f: Fake, waits: MutableList<Long> = mutableListOf()) =
        ReadwiseClient(OkHttpClient.Builder().addInterceptor(f).build(), "http://x.test") { waits += it }

    @Test fun batchesOf100WithAuthHeaderAndFields() = runBlocking {
        val f = Fake(mutableListOf(200, 200))
        val r = rw(f).send("tok", (1..150).map(::item))
        assertEquals(ReadwiseResult.Ok(150), r)
        assertEquals(listOf("Token tok", "Token tok"), f.auth)
        assertEquals("http://x.test/api/v2/highlights/", f.urls[0])
        assertEquals(100, Regex("\"source_type\"").findAll(f.bodies[0]).count())
        assertEquals(50, Regex("\"source_type\"").findAll(f.bodies[1]).count())
        assertTrue(f.bodies[0].contains("\"location_type\":\"order\"") && f.bodies[0].contains("\"highlighted_at\":\"2023-"))
    }

    @Test fun retriesOnceOn429ThenGivesUp() = runBlocking {
        val waits = mutableListOf<Long>()
        assertEquals(ReadwiseResult.Ok(1), rw(Fake(mutableListOf(429, 200)), waits).send("t", listOf(item(1))))
        assertEquals(listOf(2000L), waits)
        assertTrue(rw(Fake(mutableListOf(429, 429))).send("t", listOf(item(1))) is ReadwiseResult.Failed)
    }

    @Test fun reports401AndNetworkFailureAndChecksToken() = runBlocking {
        assertTrue((rw(Fake(mutableListOf(401))).send("t", listOf(item(1))) as ReadwiseResult.Failed).message.contains("token"))
        assertTrue((rw(Fake(mutableListOf(-1))).send("t", listOf(item(1))) as ReadwiseResult.Failed).message.contains("reach"))
        val f = Fake(mutableListOf(204))
        assertTrue(rw(f).checkToken("t") is ReadwiseResult.Ok)
        assertEquals("http://x.test/api/v2/auth/", f.urls[0])
    }
}
