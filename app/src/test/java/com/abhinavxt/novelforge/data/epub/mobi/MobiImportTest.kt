package com.abhinavxt.novelforge.data.epub.mobi

import android.app.Application
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.epub.DocumentFormat
import com.abhinavxt.novelforge.data.epub.EpubBook
import com.abhinavxt.novelforge.data.epub.EpubChapter
import com.abhinavxt.novelforge.data.epub.EpubImporter
import com.abhinavxt.novelforge.data.epub.EpubImporter.ImportResult
import com.abhinavxt.novelforge.data.epub.LibraryFolderScan
import com.abhinavxt.novelforge.data.epub.LocalBookArchive
import com.abhinavxt.novelforge.data.epub.LocalBookArchive.ArchiveResult
import com.abhinavxt.novelforge.data.epub.LocalBookArchive.RestoreResult
import com.abhinavxt.novelforge.data.epub.TocEntry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Import-level tests over the Calibre-generated fixtures in src/test/resources/mobi (see the
 * README there). The golden files freeze the chapter text: archive restore re-parses the file and
 * compares fingerprints, so a change to the output must be deliberate. To regenerate them after
 * such a change run with UPDATE_GOLDEN=1 in the environment and review the diff.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MobiImportTest {

    private lateinit var context: Application
    private lateinit var db: AppDatabase
    private lateinit var importer: EpubImporter
    private lateinit var archive: LocalBookArchive
    private lateinit var dir: File

    private val fixtures = listOf("out.azw3", "big.azw3", "combo.mobi", "old.mobi")

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries().build()
        importer = EpubImporter(context, db)
        archive = LocalBookArchive(context, db, importer)
        dir = File(context.cacheDir, "mobi-import-test").apply { deleteRecursively(); mkdirs() }
    }

    @After
    fun tearDown() {
        db.close()
        dir.deleteRecursively()
    }

    private fun fixtureBytes(name: String): ByteArray =
        javaClass.getResourceAsStream("/mobi/$name")!!.use { it.readBytes() }

    private fun fixtureUri(name: String, saveAs: String = name): Uri =
        Uri.fromFile(File(dir, saveAs).apply { writeBytes(fixtureBytes(name)) })

    private fun parseBlocking(uri: Uri) = runBlocking { importer.parseDocument(uri) }

    private fun parse(uri: Uri): EpubBook =
        (parseBlocking(uri) as EpubImporter.ParseResult.Parsed).book

    private fun render(book: EpubBook): String = buildString {
        append("title=${book.title}\nauthor=${book.author}\nlanguage=${book.language}\n")
        append("cover=${book.coverImage != null}\nimages=${book.images.size}\n")
        for (c in book.chapters) {
            append("=== ${c.order} | ${c.title} | ${c.tocTitle}\n")
            if (c.content.length <= 2000) append(c.content).append('\n')
            else {
                // Long chapters are stored as length, SHA-256 and both ends to keep the file small.
                val sha = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(c.content.toByteArray()).joinToString("") { "%02x".format(it) }
                append("length=${c.content.length} sha256=$sha\n")
                append(c.content.take(200)).append("\n...\n").append(c.content.takeLast(200)).append('\n')
            }
        }
        for (t in book.toc) append("toc ${t.depth} ${t.chapter} ${t.paragraph} ${t.title}\n")
    }

    // ---- format detection ----

    @Test
    fun `kindle extensions map to MOBI`() {
        for (n in listOf("a.mobi", "a.AZW3", "a.azw", "a.prc", "a.kfx")) {
            assertEquals(n, DocumentFormat.MOBI, DocumentFormat.fromFileName(n))
        }
        assertEquals(DocumentFormat.UNSUPPORTED, DocumentFormat.fromFileName("a.pdb"))
        for (m in listOf(
            "application/x-mobipocket-ebook", "application/vnd.amazon.ebook",
            "application/vnd.amazon.mobi8-ebook"
        )) assertTrue(m, m in DocumentFormat.PICKER_MIME_TYPES)
    }

    @Test
    fun `folder scan takes kindle files but not kfx`() {
        fun scan(n: String) = LibraryFolderScan.isScannableMobi(n, DocumentFormat.fromFileName(n))
        for (n in listOf("a.mobi", "a.azw3", "a.azw", "a.prc")) assertTrue(n, scan(n))
        assertFalse(scan("a.kfx"))
        assertFalse(scan("a.epub"))
    }

    // ---- golden text ----

    @Test
    fun `chapter text matches the golden files`() {
        val update = System.getenv("UPDATE_GOLDEN") == "1"
        for (name in fixtures) {
            val actual = render(parse(fixtureUri(name)))
            if (update) File("src/test/resources/mobi/$name.golden.txt").writeText(actual)
            val expected = javaClass.getResourceAsStream("/mobi/$name.golden.txt")
                ?.use { it.readBytes().toString(Charsets.UTF_8) }
            assertEquals(name, expected, actual)
        }
    }

    @Test
    fun `calibre table of contents page is dropped`() {
        for (name in listOf("out.azw3", "combo.mobi")) {
            val titles = parse(fixtureUri(name)).chapters.map { it.title }
            assertFalse(name, "Table of Contents" in titles)
            assertEquals(name, 4, titles.size)
        }
    }

    @Test
    fun `table of contents page rule leaves ordinary chapters alone`() {
        fun ch(order: Int, text: String, tocTitle: String? = null) =
            EpubChapter("c$order", text, order, null, tocTitle)
        val toc = listOf(TocEntry("One", 0, 1, 0), TocEntry("Two", 0, 2, 0))
        val real = EpubBook(
            "t", "a", "", null,
            listOf(ch(1, "x", "One"), ch(2, "y", "Two"), ch(3, "One\n\nTwo\n\nand more prose")), toc
        )
        assertEquals(3, MobiTocPage.dropGeneratedTocPage(real).chapters.size)
        val page = real.copy(
            chapters = listOf(ch(1, "x", "One"), ch(2, "y", "Two"), ch(3, "One\n\nTwo"))
        )
        assertEquals(2, MobiTocPage.dropGeneratedTocPage(page).chapters.size)
    }

    // ---- import, duplicates ----

    @Test
    fun `import stores the book and a second copy is a duplicate`() = runBlocking {
        val first = importer.importDocument(fixtureUri("out.azw3"))
        assertTrue(first is ImportResult.Success)
        assertEquals(4, (first as ImportResult.Success).chapterCount)
        assertEquals("Lantern Tales", first.title)
        val second = importer.importDocument(fixtureUri("out.azw3", saveAs = "copy.azw3"))
        assertTrue(second is ImportResult.Duplicate)
    }

    // ---- refusals and mutation ----

    @Test
    fun `drm flagged file is refused with the drm message`() {
        val bytes = fixtureBytes("out.azw3")
        // Record 0's offset is the first record-list entry (the PDB header is 78 bytes); the
        // PalmDOC header's encryption type is a big-endian u16 at offset 12 of the record.
        val rec0 = ((bytes[78].toInt() and 0xFF) shl 24) or ((bytes[79].toInt() and 0xFF) shl 16) or
            ((bytes[80].toInt() and 0xFF) shl 8) or (bytes[81].toInt() and 0xFF)
        bytes[rec0 + 12] = 0
        bytes[rec0 + 13] = 2
        val uri = Uri.fromFile(File(dir, "drm.azw3").apply { writeBytes(bytes) })
        val r = parseBlocking(uri)
        assertEquals(MobiParseException.DRM, (r as EpubImporter.ParseResult.Failed).message)
        val imp = runBlocking { importer.importDocument(uri) }
        assertEquals(MobiParseException.DRM, (imp as ImportResult.Error).message)
    }

    @Test
    fun `truncated and corrupted files fail cleanly`() {
        val parser = MobiParser(context)
        val f = File(dir, "mutant.bin")
        for (name in fixtures) {
            val bytes = fixtureBytes(name)
            val mutants = ArrayList<ByteArray>()
            for (cut in listOf(0, 10, 60, 78, 200, bytes.size / 4, bytes.size / 2, bytes.size - 1)) {
                mutants.add(bytes.copyOf(cut))
            }
            // Flip one byte at regular steps through the file (headers, indexes and text alike).
            val step = maxOf(1, bytes.size / 60)
            for (pos in 0 until bytes.size step step) {
                mutants.add(bytes.copyOf().also { it[pos] = (it[pos].toInt() xor 0xFF).toByte() })
            }
            for (m in mutants) {
                f.writeBytes(m)
                try {
                    parser.parse(f, name) // a flip inside text may still parse; that is fine
                } catch (e: MobiParseException) {
                    assertTrue(e.userMessage.isNotBlank())
                }
            }
        }
        // Through the importer a truncated file is a plain failure message.
        val cut = File(dir, "cut.mobi").apply { writeBytes(fixtureBytes("old.mobi").copyOf(5000)) }
        val r = parseBlocking(Uri.fromFile(cut))
        assertTrue((r as EpubImporter.ParseResult.Failed).message.isNotBlank())
    }

    @Test
    fun `random bytes are not a mobi file`() {
        val f = File(dir, "x.mobi").apply { writeBytes(ByteArray(500) { (it * 7).toByte() }) }
        val r = parseBlocking(Uri.fromFile(f)) as EpubImporter.ParseResult.Failed
        assertEquals(MobiParseException.NOT_MOBI, r.message)
    }

    // ---- archive round trip ----

    @Test
    fun `archive and restore of a mobi keeps the fingerprint`() = runBlocking {
        for (name in listOf("out.azw3", "old.mobi")) {
            db.clearAllTables() // the fixtures are one book, which title matching would call a duplicate
            val uri = fixtureUri(name)
            val id = (importer.importDocument(uri, rememberSource = true) as ImportResult.Success).novelId
            suspend fun texts() = db.chapterDao().getChaptersForNovelOnce(id)
                .map { db.chapterDao().getChapterById(it.id)?.content }
            val before = texts()
            assertTrue(archive.archive(id) is ArchiveResult.Archived)
            assertTrue(texts().all { it == null })
            assertEquals(RestoreResult.Restored(before.size), archive.restore(id))
            assertEquals(name, before, texts())
            assertNull(db.novelDao().getNovelById(id)!!.archivedAt)
        }
    }

    // ---- header sniffing and linear-time helpers ----

    private fun head(name: String, type: String) =
        ByteArray(68).also {
            name.toByteArray(Charsets.ISO_8859_1).copyInto(it)
            type.toByteArray(Charsets.ISO_8859_1).copyInto(it, 60)
        }

    @Test
    fun `a book whose name starts with CONT is not mistaken for KFX`() {
        MobiHeader.sniffFile(head("CONTACT", "BOOKMOBI"))
        val e = runCatching { MobiHeader.sniffFile(head("CONT", "\u0000\u0000\u0000\u0000\u0000\u0000\u0000\u0000")) }
            .exceptionOrNull() as MobiParseException
        assertEquals(MobiParseException.KFX, e.userMessage)
    }

    @Test
    fun `head stripping and tag lookup stay fast on hostile input`() {
        assertEquals("a<p>b</p>", Mobi6Converter.stripHead("a<HEAD x=1><title>t</title></head ><p>b</p>"))
        assertEquals("<header>x</header>", Mobi6Converter.stripHead("<header>x</header>"))
        val hostile = "<head".repeat(1_000_000)
        val t0 = System.nanoTime()
        assertEquals(hostile, Mobi6Converter.stripHead(hostile))
        val idx = TagIndex(hostile)
        var sum = 0L
        for (p in 0 until hostile.length step 5) sum += idx.outsideTag(p)
        assertTrue(sum > 0)
        assertTrue("took ${(System.nanoTime() - t0) / 1_000_000} ms", (System.nanoTime() - t0) < 2_000_000_000L)
        val tiny = TagIndex("ab<cd>ef")
        assertEquals(1, tiny.outsideTag(1))
        assertEquals(6, tiny.outsideTag(4))
        assertEquals(0, tiny.outsideTag(0))
    }
}
